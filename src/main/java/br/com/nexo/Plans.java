package br.com.nexo;

import br.com.nexo.Http.Ctx;
import br.com.nexo.Models.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;

import static br.com.nexo.Http.*;

/** Planos: o que cada conta pode usar, quanto já usou e a troca de plano. Toda conta nova começa no Free. A cobrança está em Billing. */
public final class Plans {
    public record Plan(String id, String name, long priceCents, int agents, int conversations, Set<String> features,
                       long introCents, int introMonths, long yearCents, int contactsPerDay, int irisPerMonth, int searchesPerMonth) { }
    private static long num(Map<String, Object> p, String k) { return p.get(k) instanceof Number n ? n.longValue() : 0; } // campos opcionais do plans.json

    /** Dias de tolerância para o pagamento da renovação cair antes de a conta voltar ao Free. */
    static final long GRACE = 5 * 86_400_000L;
    private final App app;
    private final String signup, free;
    private final Map<String, Plan> plans = new LinkedHashMap<>();

    @SuppressWarnings("unchecked")
    public Plans(App app) throws Exception {
        this.app = app;
        String json;
        if (!app.cfg.plansFile().isEmpty()) json = Files.readString(Path.of(app.cfg.plansFile()), StandardCharsets.UTF_8);
        else try (var in = Plans.class.getResourceAsStream("/plans.json")) { json = new String(in.readAllBytes(), StandardCharsets.UTF_8); }
        for (Object o : (List<Object>) ((Map<String, Object>) Json.parse(json)).get("plans")) {
            Map<String, Object> p = (Map<String, Object>) o;
            Set<String> f = new LinkedHashSet<>();
            for (Object x : (List<Object>) p.get("features")) f.add((String) x);
            plans.put((String) p.get("id"), new Plan((String) p.get("id"), (String) p.get("name"), ((Number) p.get("priceCents")).longValue(), ((Number) p.get("agents")).intValue(), ((Number) p.get("conversations")).intValue(), f, num(p, "introCents"), (int) num(p, "introMonths"), num(p, "yearCents"), (int) num(p, "contactsPerDay"), (int) num(p, "irisPerMonth"), (int) num(p, "searchesPerMonth")));
        }
        if (plans.isEmpty()) throw new IllegalStateException("plans.json sem planos.");
        if (!plans.containsKey(app.cfg.defaultPlan())) throw new IllegalStateException("DEFAULT_PLAN inválido: " + app.cfg.defaultPlan() + " (use um destes: " + plans.keySet() + ")");
        free = plans.values().stream().filter(p -> p.priceCents() == 0).map(Plan::id).findFirst().orElse(app.cfg.defaultPlan());
        signup = app.cfg.signupPlan().isEmpty() ? free : app.cfg.signupPlan();
        if (!plans.containsKey(signup)) throw new IllegalStateException("SIGNUP_PLAN inválido: " + signup + " (use um destes: " + plans.keySet() + ")");
    }

    public Collection<Plan> all() { return plans.values(); }
    public Plan get(String id) { return id == null ? null : plans.get(id); }
    /** Plano que vale agora. Assinatura vencida (com a tolerância) ou cancelada e já no fim do período: volta ao Free sozinha. */
    public Plan of(User u) {
        PlanSub s = u.planAlerts.sub;
        if (s != null && s.until > 0 && System.currentTimeMillis() > s.until + (s.cancelled ? 0 : GRACE)) return plans.get(free);
        Plan p = get(u.plan);
        return p != null ? p : plans.get(app.cfg.defaultPlan());
    }
    /** Conta nova: começa no plano de entrada. */
    void start(User u) { u.plan = signup; u.planSince = u.createdAt; }
    /** Limite do plano atingido: 429 com um código, para o app oferecer o upgrade. */
    static ApiException limit(String m) { return new ApiException(429, m, "plan_limit"); }
    public boolean has(User u, String feature) { return of(u).features().contains(feature); }

    private static final Map<String, String> FEATURE_NAMES = Map.of("audio", "áudio", "image", "imagens", "calendar", "agenda externa (ICS)", "webhooks", "integração por webhook", "export", "exportação em CSV");

    /** Lança 403 se o plano da conta não inclui o recurso. */
    public void require(User u, String feature) {
        if (!has(u, feature)) throw new ApiException(403, "O plano " + of(u).name() + " não inclui " + FEATURE_NAMES.getOrDefault(feature, feature) + ". Troque de plano para liberar.");
    }

    /** Respostas de IA dadas neste mês. */
    public int irisUsed(User u) { return YearMonth.now(app.zone).toString().equals(u.usage.month) ? u.usage.replies : 0; }
    /** Chamar dentro de tx: barra a mensagem à Íris quando o plano do mês acabou (0 = sem limite). waiting = respostas ainda em andamento, que também contam. */
    public void checkIris(User u, int waiting) {
        int max = of(u).irisPerMonth();
        if (max > 0 && irisUsed(u) + waiting >= max) throw limit("Você usou as " + max + " mensagens da Íris deste mês do plano " + of(u).name() + ". O limite volta no dia 1º.");
    }
    public int searchesUsed(User u) { return YearMonth.now(app.zone).toString().equals(u.usage.month) ? u.usage.searches : 0; }
    /** Chamar dentro de tx: conta uma busca do Radar ou barra, se o plano do mês acabou (0 = sem limite). */
    public void countSearch(User u) {
        int max = of(u).searchesPerMonth();
        if (max > 0 && searchesUsed(u) >= max) throw limit("Você usou as " + max + " buscas deste mês do plano " + of(u).name() + ". O limite volta no dia 1º.");
        app.budget.roll(u).searches++;
    }
    /** A busca falhou: devolve. Chamar dentro de tx. */
    public void refundSearch(String owner) { User u = app.db.s().users.get(owner); if (u != null && searchesUsed(u) > 0) u.usage.searches--; }

    /** Primeiros contatos do Radar por dia: o menor entre a configuração da conta e o plano (0 no plano = sem limite). */
    public int contactsPerDay(User u, int configured) { int p = u == null ? 0 : of(u).contactsPerDay(); return p > 0 ? Math.min(p, configured) : configured; }

    /** Conversas de clientes (fora as de teste) iniciadas no mês corrente. Chamar dentro de db.read/tx. */
    long conversationsThisMonth(String owner) {
        String ym = YearMonth.now(app.zone).toString();
        return app.db.s().conversations.values().stream().filter(c -> c.owner.equals(owner) && !"teste".equals(c.channel)
            && YearMonth.from(java.time.Instant.ofEpochMilli(c.startedAt).atZone(app.zone)).toString().equals(ym)).count();
    }

    /** Depois de abrir uma conversa nova: avisa o dono aos 80% e ao passar de 100%. Não bloqueia o atendimento. */
    public void conversationOpened(String owner) {
        String[] msg = new String[2];
        app.db.tx(() -> {
            User u = app.db.s().users.get(owner);
            if (u == null) return;
            String ym = YearMonth.now(app.zone).toString();
            if (!ym.equals(u.planAlerts.month)) { u.planAlerts.month = ym; u.planAlerts.warned = u.planAlerts.over = false; }
            Plan p = of(u); long n = conversationsThisMonth(owner);
            if (n > p.conversations() && !u.planAlerts.over) { u.planAlerts.over = true; msg[0] = "Você passou do limite de conversas do mês"; msg[1] = "O plano " + p.name() + " inclui " + p.conversations() + " conversas por mês. O atendimento continua, mas vale trocar para um plano maior."; }
            else if (n >= p.conversations() * 0.8 && !u.planAlerts.warned) { u.planAlerts.warned = true; msg[0] = "Você usou 80% das conversas do mês"; msg[1] = "O plano " + p.name() + " inclui " + p.conversations() + " conversas por mês."; }
        });
        if (msg[0] != null) app.notifier.notify(owner, "plan", msg[0], msg[1], null, true);
    }

    private static Map<String, Object> meter(String key, long used, int limit, String period, long resetsAt) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key); m.put("used", used); m.put("limit", limit); m.put("percent", Math.min(100, Math.round(used * 100.0 / limit))); m.put("period", period); m.put("resetsAt", resetsAt);
        return m;
    }
    private long midnight(LocalDate d) { return d.atStartOfDay(app.zone).toInstant().toEpochMilli(); }

    /** Uso de cada limite do plano, com a porcentagem e quando volta. Limite 0 = sem limite, não aparece. */
    List<Map<String, Object>> meters(User u) {
        Plan p = of(u); LocalDate today = LocalDate.now(app.zone); long month = midnight(today.withDayOfMonth(1).plusMonths(1));
        List<Map<String, Object>> l = new ArrayList<>();
        if (p.contactsPerDay() > 0) l.add(meter("contatos", app.radar.sentToday(u.document), p.contactsPerDay(), "dia", midnight(today.plusDays(1))));
        if (p.irisPerMonth() > 0) l.add(meter("iris", irisUsed(u), p.irisPerMonth(), "mes", month));
        if (p.searchesPerMonth() > 0) l.add(meter("buscas", searchesUsed(u), p.searchesPerMonth(), "mes", month));
        return l;
    }

    public Map<String, Object> view(User u) {
        Plan p = of(u);
        long agents = app.db.s().agents.values().stream().filter(a -> a.owner.equals(u.document)).count();
        long conv = conversationsThisMonth(u.document);
        Map<String, Object> m = new LinkedHashMap<>(summary(p));
        m.put("since", u.planSince == 0 ? null : u.planSince);
        m.put("agentsUsed", agents); m.put("irisUsed", irisUsed(u));
        m.put("conversationsUsed", conv);
        m.put("percent", Math.round(conv * 100.0 / Math.max(1, p.conversations())));
        m.put("status", conv > p.conversations() ? "over" : conv >= p.conversations() * 0.8 ? "warning" : "ok");
        m.put("free", p.priceCents() == 0);
        m.put("usage", meters(u));
        // checkout = paga e o plano muda sozinho; self = muda na hora (sem cobrança); admin = o pedido vai para a equipe
        m.put("changeMode", app.billing.on() ? "checkout" : app.cfg.planChangeMode());
        PlanSub s = u.planAlerts.sub, w = u.planAlerts.pending;
        Map<String, Object> sv = null;
        if (s != null && p.id().equals(u.plan) && p.id().equals(s.plan)) {
            sv = new LinkedHashMap<>(); Plan nx = get(s.next);
            sv.put("billing", s.billing); sv.put("until", s.until == 0 ? null : s.until); sv.put("cents", s.cents); sv.put("cancelled", s.cancelled); sv.put("payUrl", s.payUrl); sv.put("late", s.late && s.payUrl != null); sv.put("auto", s.id != null); sv.put("nextName", nx == null ? null : nx.name()); sv.put("next", s.next);
        }
        m.put("subscription", sv);
        Plan wp = w == null ? null : get(w.plan);
        m.put("pending", wp == null ? null : new LinkedHashMap<>(Map.of("plan", wp.id(), "name", wp.name(), "billing", w.billing, "at", w.at, "cents", w.cents, "firstCents", w.firstCents == 0 ? w.cents : w.firstCents, "url", w.payUrl == null ? "" : w.payUrl)));
        m.put("introUsed", u.planAlerts.intro);
        m.put("needsDocument", app.billing.on() && "email".equals(u.type));
        return m;
    }

    private Map<String, Object> summary(Plan p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", p.id()); m.put("name", p.name()); m.put("priceCents", p.priceCents()); m.put("agents", p.agents()); m.put("conversations", p.conversations()); m.put("features", p.features());
        m.put("introCents", p.introCents()); m.put("introMonths", p.introMonths()); m.put("yearCents", p.yearCents()); m.put("contactsPerDay", p.contactsPerDay()); m.put("irisPerMonth", p.irisPerMonth()); m.put("searchesPerMonth", p.searchesPerMonth());
        return m;
    }

    public void routes(Server s) {
        s.get("/api/plans", false, c -> c.json(200, all().stream().map(this::summary).toList()));
        s.get("/api/plan", true, c -> c.json(200, app.db.read(() -> view(c.user))));
        s.post("/api/plan", true, this::change);
        s.post("/api/admin/plan", false, this::adminChange);
        s.get("/api/admin/plan-requests", false, this::adminRequests);
    }

    private void change(Ctx c) {
        String to = c.str("plan");
        if (app.billing.reduce(c.user, to)) { c.json(200, app.db.read(() -> view(c.user))); return; }      // assinatura paga: muda no fim do período
        Map<String, Object> out = app.db.tx(() -> { apply(c.user, to, "cliente", false); return view(c.user); });
        c.json(200, out);
    }

    private void admin(Ctx c) {
        String tok = app.cfg.adminToken(), got = c.header("x-admin-token");
        if (tok.isEmpty() || got == null || !Security.safeEquals(tok, got)) throw notFound("Rota não encontrada.");
    }

    /** Define o plano de uma conta, pelo documento ou pelo e-mail. months = por quantos meses foi pago (vazio = sem prazo). */
    private void adminChange(Ctx c) {
        admin(c);
        String doc = c.str("document") == null ? "" : Validators.clean(c.str("document")), mail = c.str("email") == null ? "" : c.str("email").trim().toLowerCase(Locale.ROOT);
        Object mo = c.obj().get("months");
        if (mo != null && !(mo instanceof Number n && n.intValue() >= 1 && n.intValue() <= 36)) throw bad("months: de 1 a 36.");
        Map<String, Object> out = app.db.tx(() -> {
            User u = !mail.isEmpty() ? app.db.s().users.values().stream().filter(x -> mail.equals(x.email)).findFirst().orElse(null) : app.db.s().users.get(doc);
            if (u == null) throw notFound("Conta não encontrada.");
            PlanSub s = u.planAlerts.sub;
            if (s != null && s.id != null && !s.cancelled && of(u).id().equals(s.plan)) throw conflict("A conta tem uma assinatura ativa no Asaas. Cancele a assinatura antes de mudar o plano por aqui.");
            Plan np = get(c.str("plan"));
            boolean renew = mo != null && np != null && np.id().equals(of(u).id());
            if (!renew) apply(u, c.str("plan"), "admin", true);
            u.planAlerts.sub = null; u.planAlerts.pending = null;
            if (mo instanceof Number n && np != null && np.priceCents() > 0) {
                PlanSub x = new PlanSub(); x.plan = np.id(); x.billing = n.intValue() >= 12 ? "anual" : "mensal"; x.at = System.currentTimeMillis(); x.cancelled = true;
                long from = renew && s != null && s.until > x.at ? s.until : x.at;
                x.until = java.time.Instant.ofEpochMilli(from).atZone(app.zone).plusMonths(n.intValue()).toInstant().toEpochMilli(); u.planAlerts.sub = x;
            }
            return view(u);
        });
        c.json(200, out);
    }

    /** Pedidos de upgrade esperando a equipe (sem cobrança automática). */
    private void adminRequests(Ctx c) {
        admin(c);
        c.json(200, app.db.read(() -> app.db.s().users.values().stream().filter(u -> u.planAlerts.pending != null && u.planAlerts.pending.id == null).map(u -> {
            PlanSub w = u.planAlerts.pending; Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", u.name); m.put("email", u.email); m.put("from", of(u).id()); m.put("plan", w.plan); m.put("billing", w.billing); m.put("cents", w.cents); m.put("at", w.at);
            return m;
        }).toList()));
    }

    /** Dentro de tx. Aumentar o plano só pelo cliente se PLAN_CHANGE_MODE=self; reduzir é sempre permitido, desde que o uso caiba no plano novo. */
    private void apply(User u, String to, String by, boolean admin) {
        Plan np = get(to);
        if (np == null) throw bad("Plano desconhecido. Use um destes: " + String.join(", ", plans.keySet()) + ".");
        Plan cur = of(u);
        if (cur.id().equals(np.id())) throw new ApiException(409, "Você já está no plano " + cur.name() + ".");
        boolean upgrade = np.priceCents() > cur.priceCents();
        if (upgrade && !admin && (app.billing.on() || !app.cfg.planChangeMode().equals("self"))) throw new ApiException(403, app.billing.on() ? "Para subir de plano, escolha a forma de pagamento em Plano e uso." : "Para subir de plano, fale com a equipe do Nexo.");
        fits(u, np);
        set(u, np, by);
        u.planAlerts.sub = null;
    }

    /** Lança 409 se a conta tem mais agentes do que o plano permite. Chamar dentro de db.read/tx. */
    void fits(User u, Plan np) {
        long agents = app.db.s().agents.values().stream().filter(a -> a.owner.equals(u.document)).count();
        if (agents > np.agents()) throw new ApiException(409, "O plano " + np.name() + " permite " + np.agents() + " agente(s) e você tem " + agents + ". Exclua " + (agents - np.agents()) + " antes de trocar.");
    }

    /** Dentro de tx: grava a troca e o histórico. */
    void set(User u, Plan np, String by) {
        PlanEvent e = new PlanEvent(); e.at = System.currentTimeMillis(); e.from = of(u).id(); e.to = np.id(); e.by = by;
        u.planHistory.add(e); if (u.planHistory.size() > 50) u.planHistory.remove(0);
        u.plan = np.id(); u.planSince = e.at; u.planAlerts.warned = u.planAlerts.over = false;
    }
}
