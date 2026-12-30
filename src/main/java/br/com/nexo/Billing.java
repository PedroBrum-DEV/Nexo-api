package br.com.nexo;

import br.com.nexo.Http.Ctx;
import br.com.nexo.Models.*;
import br.com.nexo.Payments.Asaas.Bill;
import br.com.nexo.Plans.Plan;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import static br.com.nexo.Http.*;
import static br.com.nexo.Validators.*;

/**
 * Cobrança dos planos do Nexo: assinatura no Asaas (Pix, boleto ou cartão), renovação, troca e cancelamento.
 * O plano só muda quando o Asaas confirma o pagamento. Sem BILLING_ASAAS_KEY, o upgrade vira um pedido para a equipe.
 */
public final class Billing {
    private static final long MIN_CENTS = 500;                      // menor cobrança que o Asaas aceita
    private static final DateTimeFormatter BR = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private final App app;
    private final Db db;
    private final Payments.Asaas asaas;
    private final Set<String> busy = ConcurrentHashMap.newKeySet(); // contas com uma operação de cobrança em andamento
    private final Map<String, Long> synced = new ConcurrentHashMap<>();

    public Billing(App app) { this.app = app; this.db = app.db; this.asaas = new Payments.Asaas(app.cfg.billingKey(), app.cfg.billingBase()); }

    boolean on() { return asaas.on(); }

    public void routes(Server s) {
        s.post("/api/plan/checkout", true, this::checkout);
        s.delete("/api/plan/checkout", true, this::giveUp);
        s.post("/api/plan/sync", true, c -> { refresh(c.user, 10_000); c.json(200, view(c.user)); });
        s.post("/api/webhooks/plan", false, this::hook);
    }

    private Map<String, Object> view(User u) { return db.read(() -> app.plans.view(u)); }
    private static ApiException down() { return new ApiException(502, "Não consegui falar com o serviço de pagamento agora. Tente de novo em instantes."); }
    private String day(long ms) { return Instant.ofEpochMilli(ms).atZone(app.zone).format(BR); }

    /** Preço do próximo ciclo. O preço de entrada vale por introMonths pagamentos mensais da conta, somando todas as assinaturas. */
    static long price(Plan p, String billing, int introUsed) {
        if (billing.equals("anual")) return p.yearCents();
        return p.introCents() > 0 && introUsed < p.introMonths() ? p.introCents() : p.priceCents();
    }

    /** Assinatura que está valendo agora (paga ou combinada com a equipe); null se não há. Chamar dentro de db.read/tx. */
    private PlanSub active(User u) {
        PlanSub s = u.planAlerts.sub;
        return s != null && s.until > System.currentTimeMillis() && app.plans.of(u).id().equals(s.plan) ? s : null;
    }

    /** O que sobrou do período já pago, para descontar na primeira cobrança do plano novo. */
    private long credit(PlanSub s) {
        if (s == null || s.id == null || s.cycleCents <= 0) return 0;
        LocalDate end = Instant.ofEpochMilli(s.until).atZone(app.zone).toLocalDate(), start = s.billing.equals("anual") ? end.minusYears(1) : end.minusMonths(1);
        long total = java.time.temporal.ChronoUnit.DAYS.between(start, end), left = Math.min(total, Math.max(0, java.time.temporal.ChronoUnit.DAYS.between(LocalDate.now(app.zone), end)));
        return s.cycleCents * left / Math.max(1, total);
    }

    // ------------------------------------------------------------------ subir de plano
    private void checkout(Ctx c) {
        User u = c.user; String owner = u.document;
        Plan np = app.plans.get(c.str("plan"));
        String billing = "anual".equals(c.str("billing")) ? "anual" : "mensal";
        if (np == null || np.priceCents() == 0) throw bad("Escolha um plano pago.");
        if (app.limiter.limited("checkout:" + owner, 12, 3_600_000)) throw new ApiException(429, "Muitas tentativas. Aguarde alguns minutos.");
        if (!busy.add(owner)) throw conflict("Já estou abrindo o pagamento. Aguarde um instante.");
        try {
            if (on() && db.read(() -> u.planAlerts.pending != null && u.planAlerts.pending.id != null)) sync(owner);   // pode ter acabado de pagar
            long[] v = new long[2];
            PlanSub reuse = db.read(() -> {
                Plan cur = app.plans.of(u); PlanSub s = active(u);
                boolean again = s != null && s.cancelled && cur.id().equals(np.id());              // cancelou e quer voltar
                if (cur.id().equals(np.id()) && !again) throw conflict("Você já está no plano " + cur.name() + ".");
                if (np.priceCents() < cur.priceCents()) throw conflict("O plano " + np.name() + " é menor que o seu. Use a opção de mudar para um plano menor.");
                if (s != null && s.id != null && s.billing.equals("anual") && billing.equals("mensal")) throw conflict("Seu plano atual é anual. Escolha o " + np.name() + " anual para aproveitar o que você já pagou.");
                app.plans.fits(u, np);
                v[0] = price(np, billing, u.planAlerts.intro); v[1] = credit(s);
                PlanSub w = u.planAlerts.pending;
                return w != null && w.plan.equals(np.id()) && w.billing.equals(billing) && (on() ? w.id != null && w.payUrl != null && System.currentTimeMillis() - w.at < 20 * 3_600_000L : w.id == null) ? w : null;
            });
            if (reuse != null) { c.json(200, view(u)); return; }
            if (on()) open(c, u, np, billing, v[0], v[1]); else ask(u, np, billing, v[0]);
            c.json(200, view(u));
        } finally { busy.remove(owner); }
    }

    /** Sem cobrança automática: guarda o pedido e avisa a equipe. */
    private void ask(User u, Plan np, String billing, long cents) {
        String[] who = db.tx(() -> {
            PlanSub w = new PlanSub(); w.plan = np.id(); w.billing = billing; w.cents = cents; w.at = System.currentTimeMillis();
            u.planAlerts.pending = w;
            return new String[]{u.name, u.email};
        });
        String text = who[0] + " (" + who[1] + ") pediu o plano " + np.name() + " " + billing + ", R$ " + String.format(Locale.forLanguageTag("pt-BR"), "%.2f", cents / 100.0) + ".";
        System.out.println("[planos] pedido de upgrade: " + np.id() + " " + billing);
        if (!app.cfg.billingEmail().isEmpty()) app.mailer.send(app.cfg.billingEmail(), "Pedido de upgrade: " + np.name(), text + "\n\nDepois de receber, libere com POST /api/admin/plan (veja o RUNBOOK).");
    }

    private void open(Ctx c, User u, Plan np, String billing, long cents, long credit) {
        String owner = u.document, raw = c.str("document");
        String doc = "email".equals(u.type) ? clean(raw == null ? "" : raw) : owner;
        if (!isCPF(doc) && !isCNPJ(doc)) throw new ApiException(400, "Informe um CPF ou CNPJ válido para emitir a cobrança.", "document");
        drop(owner);
        String id = null; boolean yearly = billing.equals("anual");
        try {
            String cus = asaas.customer(u.type.equals("cnpj") && u.company != null ? u.company : u.name, doc, u.email, "conta:" + owner, true);
            id = asaas.subscribe(cus, cents, yearly, LocalDate.now(app.zone).plusDays(2), "Nexo, plano " + np.name() + " (" + billing + ")", "plano:" + owner);
            Bill b = asaas.openBill(id);
            if (b == null || b.url() == null) throw new IllegalStateException("assinatura sem cobrança");
            long now = Math.max(MIN_CENTS, cents - credit);
            if (now < cents) asaas.billValue(b, now);
            PlanSub w = new PlanSub(); w.id = id; w.customer = cus; w.plan = np.id(); w.billing = billing; w.cents = cents; w.firstCents = now; w.payUrl = b.url(); w.at = System.currentTimeMillis();
            db.tx(() -> { u.planAlerts.pending = w; });
        } catch (Exception e) {
            System.err.println("[planos] não abri a cobrança: " + e.getMessage());
            if (id != null) try { asaas.unsubscribe(id); } catch (Exception x) { System.err.println("[planos] assinatura " + id + " ficou aberta no Asaas: " + x.getMessage()); }
            throw down();
        }
    }

    /** Desfaz o upgrade que ainda não foi pago. */
    private void drop(String owner) {
        PlanSub w = db.read(() -> db.s().users.get(owner).planAlerts.pending);
        if (w == null) return;
        if (w.id != null) try { asaas.unsubscribe(w.id); } catch (Exception e) { System.err.println("[planos] não cancelei a cobrança anterior: " + e.getMessage()); throw down(); }
        db.tx(() -> { PlanAlerts a = db.s().users.get(owner).planAlerts; if (a.pending == w) a.pending = null; });
    }

    private void giveUp(Ctx c) {
        String owner = c.user.document;
        if (!busy.add(owner)) throw conflict("Aguarde um instante.");
        try { if (on()) sync(owner); drop(owner); } finally { busy.remove(owner); }
        c.json(200, view(c.user));
    }

    // ------------------------------------------------------------------ mudar para menos ou cancelar
    /**
     * Conta com período pago que quer um plano menor (ou o Free): nada muda até o fim do que já foi pago.
     * Escolher o próprio plano desfaz a redução. Devolve false se não é um caso daqui.
     */
    boolean reduce(User u, String to) {
        Plan np = app.plans.get(to);
        if (np == null) return false;
        PlanSub s = db.read(() -> active(u)); Plan cur = db.read(() -> app.plans.of(u));
        if (s == null || np.priceCents() > cur.priceCents()) return false;
        boolean same = np.id().equals(cur.id());
        if (s.cancelled) { if (same) return false; throw conflict("Seu plano " + cur.name() + " vale até " + day(s.until) + " e não renova. Depois dessa data a conta passa para o Free."); }
        if (same && s.next == null) return false;
        if (s.id == null) return false;
        db.read(() -> { app.plans.fits(u, np); return null; });
        long cents = db.read(() -> price(np, s.billing, u.planAlerts.intro));
        try { if (np.priceCents() == 0) asaas.unsubscribe(s.id); else asaas.subscriptionValue(s.id, cents); }
        catch (Exception e) { System.err.println("[planos] redução: " + e.getMessage()); throw down(); }
        db.tx(() -> { s.next = same || np.priceCents() == 0 ? null : np.id(); if (np.priceCents() == 0) { s.cancelled = true; s.payUrl = null; } else s.cents = cents; });
        return true;
    }

    /** A conta vai ser apagada: encerra as assinaturas antes. Sem confirmação do Asaas, a exclusão não segue. */
    void close(User u) {
        if (!on()) return;
        List<String> ids = db.read(() -> { List<String> l = new ArrayList<>(); PlanSub s = u.planAlerts.sub, w = u.planAlerts.pending; if (s != null && s.id != null && !s.cancelled) l.add(s.id); if (w != null && w.id != null) l.add(w.id); return l; });
        for (String id : ids) try { asaas.unsubscribe(id); } catch (Exception e) { System.err.println("[planos] exclusão da conta: " + e.getMessage()); throw new ApiException(502, "Não consegui encerrar a sua assinatura agora, e por isso não apaguei a conta. Tente de novo em instantes."); }
        db.tx(() -> { if (u.planAlerts.sub != null) u.planAlerts.sub.cancelled = true; u.planAlerts.pending = null; });
    }

    // ------------------------------------------------------------------ pagamentos
    /** Webhook do Asaas. O aviso só diz onde olhar: o estado da cobrança é sempre lido na API antes de mudar o plano. */
    private void hook(Ctx c) {
        String want = app.cfg.billingWebhookToken(), got = c.header("asaas-access-token");
        if (want.isEmpty() || got == null || !Security.safeEquals(want, got)) throw new ApiException(401, "Token inválido.");
        String ev = String.valueOf(c.obj().get("event"));
        if (on() && ev.startsWith("PAYMENT_") && c.obj().get("payment") instanceof Map<?, ?> p && p.get("id") instanceof String id && p.get("subscription") instanceof String sid && owner(sid) != null) {
            Bill b;
            try { b = asaas.bill(id); } catch (Exception e) { System.err.println("[planos] webhook: " + e.getMessage()); throw down(); }     // o Asaas tenta de novo
            if (sid.equals(b.subscription())) apply(owner(sid), b);
        } else if ((ev.equals("PAYMENT_CONFIRMED") || ev.equals("PAYMENT_RECEIVED")) && c.obj().get("payment") instanceof Map<?, ?> p && String.valueOf(p.get("externalReference")).startsWith("plano:")) {
            app.alert("Pagamento de plano sem assinatura na conta (cobrança " + p.get("id") + "). Confira no Asaas e devolva se for o caso.");   // pagou depois de desistir
        } else if ((ev.equals("SUBSCRIPTION_DELETED") || ev.equals("SUBSCRIPTION_INACTIVATED")) && c.obj().get("subscription") instanceof Map<?, ?> s && s.get("id") instanceof String sid && owner(sid) != null) {
            String o = owner(sid);
            db.tx(() -> { PlanAlerts a = db.s().users.get(o).planAlerts; if (a.sub != null && sid.equals(a.sub.id)) { a.sub.cancelled = true; a.sub.next = null; a.sub.payUrl = null; } if (a.pending != null && sid.equals(a.pending.id)) a.pending = null; });
        }
        c.json(200, Map.of("ok", true));
    }

    private String owner(String sub) {
        return db.read(() -> db.s().users.values().stream().filter(u -> { PlanAlerts a = u.planAlerts; return a.sub != null && sub.equals(a.sub.id) || a.pending != null && sub.equals(a.pending.id); }).map(u -> u.document).findFirst().orElse(null));
    }

    /** Aplica o estado de uma cobrança: paga (muda ou renova o plano), devolvida (encerra) ou em aberto (guarda o link para pagar). */
    private void apply(String owner, Bill b) {
        String[] old = {null}, note = {null, null}, stop = {null};
        db.tx(() -> {
            User u = db.s().users.get(owner);
            if (u == null) return;
            PlanAlerts a = u.planAlerts; boolean first = a.pending != null && b.subscription().equals(a.pending.id);
            PlanSub s = first ? a.pending : a.sub != null && b.subscription().equals(a.sub.id) ? a.sub : null;
            if (s == null) return;
            if (b.paid()) {
                if (s.payments.contains(b.id()) || b.due() == null) return;
                Plan p = app.plans.get(s.next != null ? s.next : s.plan);
                if (p == null) return;
                s.payments.add(b.id()); s.payUrl = null; s.cycleCents = s.cents;
                s.until = Math.max(s.until, (s.billing.equals("anual") ? b.due().plusYears(1) : b.due().plusMonths(1)).atStartOfDay(app.zone).toInstant().toEpochMilli());
                if (s.billing.equals("mensal")) a.intro++;
                if (first) {
                    if (a.sub != null && a.sub.id != null && !a.sub.cancelled) old[0] = a.sub.id;
                    app.plans.set(u, p, "pagamento"); a.sub = s; a.pending = null;
                    note[0] = "Plano " + p.name() + " ativo"; note[1] = "O pagamento foi confirmado e os limites novos já valem. O próximo vencimento é em " + day(s.until) + ".";
                } else if (s.next != null) {
                    app.plans.set(u, p, "pagamento"); s.plan = p.id(); s.next = null;
                    note[0] = "Agora você está no plano " + p.name(); note[1] = "O próximo vencimento é em " + day(s.until) + ".";
                }
            } else if (b.status() != null && (b.status().equals("REFUNDED") || b.status().startsWith("CHARGEBACK")) && s.payments.contains(b.id()) && !s.cancelled) {
                s.cancelled = true; s.next = null; s.until = System.currentTimeMillis() - 1; stop[0] = s.id;
                note[0] = "Assinatura encerrada"; note[1] = "O pagamento do plano foi devolvido e a conta voltou para o Free. Suas empresas, documentos e reuniões continuam salvos.";
            } else if (!first && b.url() != null && !s.payments.contains(b.id())) {
                boolean late = "OVERDUE".equals(b.status()), told = b.url().equals(s.payUrl) && s.late; s.payUrl = b.url(); s.late = late;
                if (late && !told) { note[0] = "A renovação do seu plano não foi paga"; note[1] = "Pague até " + day(s.until + Plans.GRACE) + " para não voltar ao Free: " + b.url(); }
            }
        });
        for (String id : new String[]{old[0], stop[0]}) if (id != null) try { asaas.unsubscribe(id); } catch (Exception e) { System.err.println("[planos] ATENÇÃO: cancele a assinatura " + id + " no Asaas: " + e.getMessage()); app.alert("Cancele no Asaas a assinatura antiga " + id + " (o upgrade já foi pago)."); }
        if (b.paid()) value(owner);
        if (note[0] != null) app.notifier.notify(owner, "plan", note[0], note[1], null, true);
    }

    /** Fim do preço de entrada: acerta o valor das próximas cobranças. Se falhar, tenta de novo na próxima sincronização. */
    private void value(String owner) {
        PlanSub s = db.read(() -> { User u = db.s().users.get(owner); return u == null ? null : u.planAlerts.sub; });
        if (s == null || s.id == null || s.cancelled) return;
        long want = db.read(() -> price(app.plans.get(s.next != null ? s.next : s.plan), s.billing, db.s().users.get(owner).planAlerts.intro));
        if (want == s.cents) return;
        try { asaas.subscriptionValue(s.id, want); db.tx(() -> { s.cents = want; }); } catch (Exception e) { System.err.println("[planos] valor novo da assinatura: " + e.getMessage()); }
    }

    /** Lê as cobranças no Asaas. Cobre o webhook que não chegou. */
    private void sync(String owner) {
        List<String> ids = db.read(() -> { User u = db.s().users.get(owner); List<String> l = new ArrayList<>(); if (u != null) for (PlanSub s : Arrays.asList(u.planAlerts.pending, u.planAlerts.sub)) if (s != null && s.id != null && !s.cancelled) l.add(s.id); return l; });
        for (String id : ids) try { List<Bill> l = new ArrayList<>(asaas.bills(id)); l.sort(Comparator.comparing(Bill::due, Comparator.nullsLast(Comparator.naturalOrder()))); for (Bill b : l) apply(owner, b); }
            catch (Exception e) { System.err.println("[planos] sincronização: " + e.getMessage()); }
        if (!ids.isEmpty()) value(owner);
    }
    private void refresh(User u, long every) {
        if (!on()) return;
        long now = System.currentTimeMillis(); Long last = synced.get(u.document);
        if (last != null && now - last < every) return;
        synced.put(u.document, now); sync(u.document);
    }
    /** De tempos em tempos: confere as assinaturas perto do vencimento e as que esperam o primeiro pagamento; esquece o que ninguém pagou. */
    void sweep() {
        if (!on()) return;
        long now = System.currentTimeMillis();
        List<User> l = db.read(() -> db.s().users.values().stream().filter(u -> { PlanSub s = u.planAlerts.sub, w = u.planAlerts.pending;
            return w != null && w.id != null || s != null && s.id != null && !s.cancelled && s.until < now + 2 * 86_400_000L && s.until > now - 15 * 86_400_000L; }).toList());
        for (User u : l) {
            refresh(u, 3 * 3_600_000L);
            if (db.read(() -> u.planAlerts.pending != null && u.planAlerts.pending.id != null && now - u.planAlerts.pending.at > 5 * 86_400_000L)) try { drop(u.document); } catch (ApiException e) { /* tenta na próxima volta */ }
        }
    }
}
