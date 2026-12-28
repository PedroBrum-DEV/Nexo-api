package br.com.nexo;

import br.com.nexo.Http.Ctx;
import br.com.nexo.Models.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.YearMonth;
import java.util.*;

import static br.com.nexo.Http.*;

/** Planos: limites de agentes e de conversas por mês, recursos liberados por plano e troca de plano. A cobrança em si (Pix/cartão) não está aqui. */
public final class Plans {
    public record Plan(String id, String name, long priceCents, int agents, int conversations, Set<String> features,
                       long introCents, int introMonths, long yearCents, int contactsPerDay, int irisPerMonth) { }
    private static long num(Map<String, Object> p, String k) { return p.get(k) instanceof Number n ? n.longValue() : 0; } // campos opcionais do plans.json

    private final App app;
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
            plans.put((String) p.get("id"), new Plan((String) p.get("id"), (String) p.get("name"), ((Number) p.get("priceCents")).longValue(), ((Number) p.get("agents")).intValue(), ((Number) p.get("conversations")).intValue(), f, num(p, "introCents"), (int) num(p, "introMonths"), num(p, "yearCents"), (int) num(p, "contactsPerDay"), (int) num(p, "irisPerMonth")));
        }
        if (plans.isEmpty()) throw new IllegalStateException("plans.json sem planos.");
        if (!plans.containsKey(app.cfg.defaultPlan())) throw new IllegalStateException("DEFAULT_PLAN inválido: " + app.cfg.defaultPlan() + " (use um destes: " + plans.keySet() + ")");
    }

    public Collection<Plan> all() { return plans.values(); }
    public Plan of(User u) { Plan p = u.plan == null ? null : plans.get(u.plan); return p != null ? p : plans.get(app.cfg.defaultPlan()); }
    public boolean has(User u, String feature) { return of(u).features().contains(feature); }

    private static final Map<String, String> FEATURE_NAMES = Map.of("audio", "áudio", "image", "imagens", "calendar", "agenda externa (ICS)", "webhooks", "integração por webhook", "export", "exportação em CSV");

    /** Lança 403 se o plano da conta não inclui o recurso. */
    public void require(User u, String feature) {
        if (!has(u, feature)) throw new ApiException(403, "O plano " + of(u).name() + " não inclui " + FEATURE_NAMES.getOrDefault(feature, feature) + ". Troque de plano para liberar.");
    }

    /** Respostas de IA dadas neste mês. */
    public int irisUsed(User u) { return YearMonth.now(app.zone).toString().equals(u.usage.month) ? u.usage.replies : 0; }
    /** Chamar dentro de tx: barra a mensagem à Íris quando o plano do mês acabou (0 = sem limite). */
    public void checkIris(User u) {
        int max = of(u).irisPerMonth();
        if (max > 0 && irisUsed(u) >= max) throw new ApiException(429, "Você usou as " + max + " mensagens da Íris deste mês. O limite volta no dia 1º.");
    }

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
            if (!ym.equals(u.planAlerts.month)) { u.planAlerts = new PlanAlerts(); u.planAlerts.month = ym; }
            Plan p = of(u); long n = conversationsThisMonth(owner);
            if (n > p.conversations() && !u.planAlerts.over) { u.planAlerts.over = true; msg[0] = "Você passou do limite de conversas do mês"; msg[1] = "O plano " + p.name() + " inclui " + p.conversations() + " conversas por mês. O atendimento continua, mas vale trocar para um plano maior."; }
            else if (n >= p.conversations() * 0.8 && !u.planAlerts.warned) { u.planAlerts.warned = true; msg[0] = "Você usou 80% das conversas do mês"; msg[1] = "O plano " + p.name() + " inclui " + p.conversations() + " conversas por mês."; }
        });
        if (msg[0] != null) app.notifier.notify(owner, "plan", msg[0], msg[1], null, true);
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
        m.put("changeMode", app.cfg.planChangeMode());
        return m;
    }

    private Map<String, Object> summary(Plan p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", p.id()); m.put("name", p.name()); m.put("priceCents", p.priceCents()); m.put("agents", p.agents()); m.put("conversations", p.conversations()); m.put("features", p.features());
        m.put("introCents", p.introCents()); m.put("introMonths", p.introMonths()); m.put("yearCents", p.yearCents()); m.put("contactsPerDay", p.contactsPerDay()); m.put("irisPerMonth", p.irisPerMonth());
        return m;
    }

    public void routes(Server s) {
        s.get("/api/plans", false, c -> c.json(200, all().stream().map(this::summary).toList()));
        s.get("/api/plan", true, c -> c.json(200, app.db.read(() -> view(c.user))));
        s.post("/api/plan", true, this::change);
        s.post("/api/admin/plan", false, this::adminChange);
    }

    private void change(Ctx c) {
        String to = c.str("plan");
        Map<String, Object> out = app.db.tx(() -> apply(c.user, to, "cliente", false));
        c.json(200, out);
    }

    private void adminChange(Ctx c) {
        String tok = app.cfg.adminToken();
        String got = c.header("x-admin-token");
        if (tok.isEmpty() || got == null || !Security.safeEquals(tok, got)) throw notFound("Rota não encontrada.");
        String doc = c.str("document") == null ? "" : Validators.clean(c.str("document"));
        Map<String, Object> out = app.db.tx(() -> {
            User u = app.db.s().users.get(doc);
            if (u == null) throw notFound("Conta não encontrada.");
            return apply(u, c.str("plan"), "admin", true);
        });
        c.json(200, out);
    }

    /** Dentro de tx. Aumentar o plano só pelo cliente se PLAN_CHANGE_MODE=self; reduzir é sempre permitido, desde que o uso caiba no plano novo. */
    private Map<String, Object> apply(User u, String to, String by, boolean admin) {
        Plan np = to == null ? null : plans.get(to);
        if (np == null) throw bad("Plano desconhecido. Use um destes: " + String.join(", ", plans.keySet()) + ".");
        Plan cur = of(u);
        if (cur.id().equals(np.id())) throw new ApiException(409, "Você já está no plano " + cur.name() + ".");
        boolean upgrade = np.priceCents() > cur.priceCents();
        if (upgrade && !admin && !app.cfg.planChangeMode().equals("self")) throw new ApiException(403, "Para subir de plano, fale com a equipe do Nexo.");
        long agents = app.db.s().agents.values().stream().filter(a -> a.owner.equals(u.document)).count();
        if (agents > np.agents()) throw new ApiException(409, "O plano " + np.name() + " permite " + np.agents() + " agente(s) e você tem " + agents + ". Exclua " + (agents - np.agents()) + " antes de trocar.");
        PlanEvent e = new PlanEvent(); e.at = System.currentTimeMillis(); e.from = cur.id(); e.to = np.id(); e.by = by;
        u.planHistory.add(e); if (u.planHistory.size() > 50) u.planHistory.remove(0);
        u.plan = np.id(); u.planSince = e.at; u.planAlerts = new PlanAlerts();
        return view(u);
    }
}
