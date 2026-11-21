package br.com.nexo;

import br.com.nexo.Http.Ctx;
import br.com.nexo.Models.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static br.com.nexo.Http.*;

/** Agentes: criar, editar, apagar, versões das instruções, conexão com o WhatsApp e pausa/início. */
public final class AgentApi {
    private final App app;
    private final Db db;

    public AgentApi(App app) { this.app = app; this.db = app.db; }

    public void routes(Server s) {
        s.get("/api/agents", true, c -> c.json(200, db.read(() -> db.s().agents.values().stream().filter(a -> a.owner.equals(c.user.document)).map(AgentApi::view).toList())));
        s.post("/api/agents", true, this::create);
        s.put("/api/agents/:id", true, this::update);
        s.delete("/api/agents/:id", true, this::remove);
        s.post("/api/agents/:id/connect", true, this::connect);
        s.get("/api/agents/:id/connection", true, this::connection);
        s.post("/api/agents/:id/disconnect", true, this::disconnect);
        s.post("/api/agents/:id/status", true, this::status);
        s.get("/api/agents/:id/versions", true, this::versions);
        s.post("/api/agents/:id/versions/:vid/restore", true, this::restore);
    }

    /** Agente do usuário logado ou 404 (outro dono também dá 404, para não revelar que existe). Chamar dentro de tx/read. */
    public static Agent own(Db db, Ctx c, String id) {
        Agent a = db.s().agents.get(id);
        if (a == null || !a.owner.equals(c.user.document)) throw notFound("Agente não encontrado.");
        return a;
    }

    public static Map<String, Object> view(Agent a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", a.id); m.put("name", a.name); m.put("area", a.area); m.put("status", a.status);
        m.put("connection", a.connection); m.put("phone", a.phone); m.put("prompt", a.prompt);
        Map<String, Object> st = new LinkedHashMap<>();
        st.put("role", a.role == null ? "" : a.role); st.put("company", a.company == null ? "" : a.company); st.put("contact", a.contact == null ? "" : a.contact);
        if (a.slots != null) st.put("slots", a.slots);
        st.put("ignoreNumbers", a.ignoreNumbers);
        st.put("closeHolidays", a.closeHolidays); st.put("exceptions", a.exceptions); st.put("reminders", a.reminders);
        st.put("meetings", Map.of("enabled", a.meetings.enabled, "link", a.meetings.link == null ? "" : a.meetings.link));
        m.put("settings", st);
        return m;
    }

    private static String text(Object o, String field, int max, boolean required) {
        if (o == null) { if (required) throw bad("Informe " + field + "."); return null; }
        if (!(o instanceof String s)) throw bad("Valor inválido em " + field + ".");
        String t = s.strip();
        if (required && t.isEmpty()) throw bad("Informe " + field + ".");
        if (t.length() > max) throw bad("Texto grande demais em " + field + " (máximo " + max + " caracteres).");
        return t;
    }

    private static Meetings meetings(Object o) {
        if (!(o instanceof Map<?, ?> m)) throw bad("Configuração de reuniões inválida.");
        Meetings r = new Meetings();
        if (m.containsKey("enabled")) { if (!(m.get("enabled") instanceof Boolean e)) throw bad("Use true ou false em reuniões."); r.enabled = e; }
        Object l = m.get("link");
        if (l != null) {
            if (!(l instanceof String ls)) throw bad("Link de reunião inválido.");
            String t = ls.strip();
            if (!t.isEmpty()) {
                if (t.length() > 300 || !t.startsWith("https://") || t.matches(".*[\\s<>\"'].*")) throw bad("O link da reunião precisa começar com https:// e não ter espaços.");
                r.link = t;
            }
        }
        return r;
    }

    private static Slots slots(Object o) {
        if (!(o instanceof Map<?, ?> m)) throw bad("Horários inválidos.");
        Slots s = new Slots();
        if (!(m.get("days") instanceof List<?> d) || d.isEmpty()) throw bad("Escolha pelo menos um dia de atendimento.");
        for (Object x : d) {
            if (!(x instanceof Number n) || n.intValue() != n.doubleValue() || n.intValue() < 0 || n.intValue() > 6) throw bad("Dia da semana inválido.");
            if (!s.days.contains(n.intValue())) s.days.add(n.intValue());
        }
        java.util.Collections.sort(s.days);
        if (!(m.get("start") instanceof Number a) || !(m.get("end") instanceof Number b) || !(m.get("step") instanceof Number p)) throw bad("Informe início, fim e duração dos horários.");
        s.start = a.intValue(); s.end = b.intValue(); s.step = p.intValue();
        if (s.start < 0 || s.end > 24 || s.start >= s.end) throw bad("O horário de início precisa ser antes do fim (0 a 24h).");
        if (s.step < 10 || s.step > 240) throw bad("A duração de cada horário deve ficar entre 10 e 240 minutos.");
        return s;
    }

    private static List<Exc> exceptions(Object o) {
        if (!(o instanceof List<?> l)) throw bad("Lista de exceções inválida.");
        if (l.size() > 120) throw bad("Exceções demais (máximo 120).");
        List<Exc> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Object x : l) {
            if (!(x instanceof Map<?, ?> m)) throw bad("Exceção inválida.");
            Exc e = new Exc();
            try { e.date = java.time.LocalDate.parse(String.valueOf(m.get("date"))).toString(); } catch (RuntimeException ex) { throw bad("Data inválida em uma exceção (use AAAA-MM-DD)."); }
            if (!seen.add(e.date)) throw bad("Há duas exceções para " + e.date + ".");
            e.closed = !(m.get("closed") instanceof Boolean b) || b;
            Object note = m.get("note");
            if (note != null) { if (!(note instanceof String ns) || ns.length() > 80) throw bad("Nota da exceção inválida (máximo 80 caracteres)."); e.note = ns.strip(); }
            if (!e.closed) {
                if (!(m.get("start") instanceof Number a) || !(m.get("end") instanceof Number z) || a.intValue() < 0 || z.intValue() > 24 || a.intValue() >= z.intValue()) throw bad("Horário especial inválido em " + e.date + ".");
                e.start = a.intValue(); e.end = z.intValue();
            }
            out.add(e);
        }
        out.sort(java.util.Comparator.comparing(e -> e.date));
        return out;
    }

    private static Reminders reminders(Object o) {
        if (!(o instanceof Map<?, ?> m)) throw bad("Lembretes inválidos.");
        Reminders r = new Reminders();
        r.enabled = !(m.get("enabled") instanceof Boolean b) || b;
        if (m.get("hoursBefore") != null) {
            if (!(m.get("hoursBefore") instanceof Number n) || n.intValue() < 1 || n.intValue() > 72) throw bad("Antecedência do lembrete: de 1 a 72 horas.");
            r.hoursBefore = n.intValue();
        }
        return r;
    }

    private static List<String> numbers(Object o) {
        if (!(o instanceof List<?> l)) throw bad("Lista de números inválida.");
        if (l.size() > 200) throw bad("Números demais na lista de ignorados.");
        List<String> out = new ArrayList<>();
        for (Object x : l) {
            String d = String.valueOf(x).replaceAll("\\D", "");
            if (d.length() < 8 || d.length() > 15) throw bad("Número inválido na lista de ignorados: " + x);
            if (!out.contains(d)) out.add(d);
        }
        return out;
    }

    private void create(Ctx c) {
        Map<String, Object> b = c.obj();
        String name = text(b.get("name"), "o nome do agente", 40, true);
        String area = text(b.get("area"), "a área de trabalho", 30, true);
        if (!app.areas.has(area)) throw bad("Área de trabalho desconhecida.");
        String prompt = text(b.get("prompt"), "as instruções do agente", 20_000, true);
        String company = text(b.get("company"), "o nome da empresa", 80, false);
        String contact = text(b.get("contact"), "o contato para casos que o agente não resolve", 120, false);
        String role = text(b.get("role"), "a função do agente", 60, false);
        Slots sl = null;
        if (b.get("slots") != null) sl = slots(b.get("slots"));
        else if (app.areas.needsSchedule(area)) throw bad("Defina os dias e horários de atendimento.");
        Slots slots = sl;
        List<Exc> exc = b.get("exceptions") != null ? exceptions(b.get("exceptions")) : new ArrayList<>();
        Reminders rem = b.get("reminders") != null ? reminders(b.get("reminders")) : new Reminders();
        Meetings meet = b.get("meetings") != null ? meetings(b.get("meetings")) : new Meetings();
        Map<String, Object> out = db.tx(() -> {
            long n = db.s().agents.values().stream().filter(a -> a.owner.equals(c.user.document)).count();
            Plans.Plan pl = app.plans.of(c.user);
            if (n >= pl.agents()) throw new ApiException(403, "O plano " + pl.name() + " permite " + pl.agents() + " agente(s). Troque de plano para criar mais.");
            if (n >= app.cfg.maxAgents()) throw new ApiException(409, "Você chegou ao limite de " + app.cfg.maxAgents() + " agentes.");
            Agent a = new Agent();
            a.id = "ag-" + Security.shortId().replace('_', 'x').replace('-', 'y').toLowerCase();
            a.owner = c.user.document; a.name = name; a.area = area; a.prompt = prompt; a.company = company == null ? "" : company; a.contact = contact == null ? "" : contact; a.role = role == null || role.isEmpty() ? null : role;
            a.exceptions = exc; a.reminders = rem; a.meetings = meet; if (b.get("closeHolidays") instanceof Boolean ch) a.closeHolidays = ch;
            a.slots = slots; a.instance = "nexo-" + a.id; a.webhookSecret = Security.token();
            a.createdAt = a.updatedAt = System.currentTimeMillis();
            db.s().agents.put(a.id, a);
            addVersion(a, prompt, "Versão inicial");
            return view(a);
        });
        c.json(201, out);
    }

    private void addVersion(Agent a, String text, String note) {
        Version v = new Version();
        v.id = "v-" + Security.shortId(); v.agentId = a.id; v.owner = a.owner; v.text = text; v.note = note; v.at = System.currentTimeMillis();
        db.s().versions.put(v.id, v);
        // guarda no máximo 50 versões por agente
        List<Version> mine = db.s().versions.values().stream().filter(x -> x.agentId.equals(a.id)).toList();
        for (int i = 0; i < mine.size() - 50; i++) db.s().versions.remove(mine.get(i).id);
    }

    private void update(Ctx c) {
        Map<String, Object> b = c.obj();
        String name = b.containsKey("name") ? text(b.get("name"), "o nome do agente", 40, true) : null;
        String prompt = b.containsKey("prompt") ? text(b.get("prompt"), "as instruções do agente", 20_000, true) : null;
        String company = b.containsKey("company") ? text(b.get("company"), "o nome da empresa", 80, false) : null;
        String contact = b.containsKey("contact") ? text(b.get("contact"), "o contato", 120, false) : null;
        String role = b.containsKey("role") ? text(b.get("role"), "a função do agente", 60, false) : null;
        String note = b.containsKey("note") ? text(b.get("note"), "a nota", 120, false) : null;
        Slots sl = b.get("slots") != null ? slots(b.get("slots")) : null;
        List<String> ign = b.containsKey("ignoreNumbers") ? numbers(b.get("ignoreNumbers")) : null;
        List<Exc> exc = b.containsKey("exceptions") ? exceptions(b.get("exceptions")) : null;
        Reminders rem = b.containsKey("reminders") ? reminders(b.get("reminders")) : null;
        Meetings meet = b.containsKey("meetings") ? meetings(b.get("meetings")) : null;
        if (b.containsKey("closeHolidays") && !(b.get("closeHolidays") instanceof Boolean)) throw bad("Valor inválido em closeHolidays.");
        Boolean closeH = (Boolean) b.get("closeHolidays");
        Map<String, Object> out = db.tx(() -> {
            Agent a = own(db, c, c.params.get("id"));
            if (exc != null) a.exceptions = exc;
            if (rem != null) a.reminders = rem;
            if (meet != null) a.meetings = meet;
            if (closeH != null) a.closeHolidays = closeH;
            if (name != null) a.name = name;
            if (company != null) a.company = company;
            if (contact != null) a.contact = contact;
            if (role != null) a.role = role.isEmpty() ? null : role;
            if (sl != null) a.slots = sl;
            if (ign != null) a.ignoreNumbers = ign;
            if (prompt != null && !prompt.equals(a.prompt)) {
                a.prompt = prompt;
                addVersion(a, prompt, note == null || note.isEmpty() ? "Instruções editadas" : note);
            }
            a.updatedAt = System.currentTimeMillis();
            return view(a);
        });
        c.json(200, out);
    }

    private void remove(Ctx c) {
        Agent a = db.read(() -> own(db, c, c.params.get("id")));
        try { app.wa.remove(a); } catch (Exception e) { System.err.println("[whatsapp] não removi a instância de " + a.id + ": " + e.getMessage()); }
        db.tx(() -> {
            var s = db.s(); String id = a.id;
            s.agents.remove(id);
            s.versions.values().removeIf(x -> x.agentId.equals(id));
            s.conversations.values().removeIf(x -> x.agentId.equals(id));
            s.requests.values().removeIf(x -> x.agentId.equals(id));
            s.appts.values().removeIf(x -> x.agentId.equals(id));
            s.leads.values().removeIf(x -> x.agentId.equals(id));
            s.docs.values().removeIf(x -> x.agentId.equals(id));
            s.events.removeIf(x -> id.equals(x.agentId));
            c.user.onboarding.tested.remove(id);
        });
        c.empty(204);
    }

    private ApiException gatewayDown(Exception e) {
        System.err.println("[whatsapp] " + e);
        return new ApiException(502, "Não consegui falar com o WhatsApp agora. Tente de novo em instantes.");
    }

    private void connect(Ctx c) {
        if (app.limiter.limited("connect:" + c.user.document, 30, 3_600_000)) throw new ApiException(429, "Muitos pedidos de QR. Tente mais tarde.");
        Agent a = db.read(() -> own(db, c, c.params.get("id")));
        String qr;
        try { qr = app.wa.connect(a, app.cfg.publicUrl() + "/webhook/whatsapp/" + a.id); } catch (Exception e) { throw gatewayDown(e); }
        db.tx(() -> { a.connection = "connecting"; a.connectingAt = System.currentTimeMillis(); });
        c.json(200, Map.of("qr", qr));
    }

    private void connection(Ctx c) {
        Agent a = db.read(() -> own(db, c, c.params.get("id")));
        String[] st;
        try { st = app.wa.state(a); } catch (Exception e) { throw gatewayDown(e); }
        db.tx(() -> {
            a.connection = st[0];
            if (st[1] != null) a.phone = st[1];
            if (st[0].equals("close") && a.status.equals("active")) a.status = "paused";
        });
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("state", st[0]); m.put("phone", st[1]);
        c.json(200, m);
    }

    private void disconnect(Ctx c) {
        Agent a = db.read(() -> own(db, c, c.params.get("id")));
        try { app.wa.logout(a); } catch (Exception e) { throw gatewayDown(e); }
        db.tx(() -> { a.connection = "close"; a.status = "paused"; a.phone = null; a.connectingAt = 0; });
        c.json(200, Map.of("ok", true));
    }

    private void status(Ctx c) {
        String st = c.str("status");
        if (!"active".equals(st) && !"paused".equals(st)) throw bad("Status inválido. Use active ou paused.");
        Map<String, Object> out = db.tx(() -> {
            Agent a = own(db, c, c.params.get("id"));
            if (st.equals("active") && !a.connection.equals("open")) throw conflict("Conecte o WhatsApp antes de iniciar o atendimento.");
            a.status = st; a.updatedAt = System.currentTimeMillis();
            return view(a);
        });
        c.json(200, out);
    }

    private void versions(Ctx c) {
        List<Version> l = db.read(() -> {
            own(db, c, c.params.get("id"));
            List<Version> r = new ArrayList<>(db.s().versions.values().stream().filter(v -> v.agentId.equals(c.params.get("id"))).toList());
            java.util.Collections.reverse(r);
            return r;
        });
        List<Map<String, Object>> out = new ArrayList<>();
        for (Version v : l) { Map<String, Object> m = new LinkedHashMap<>(); m.put("id", v.id); m.put("at", v.at); m.put("note", v.note); m.put("text", v.text); out.add(m); }
        c.json(200, out);
    }

    private void restore(Ctx c) {
        Map<String, Object> out = db.tx(() -> {
            Agent a = own(db, c, c.params.get("id"));
            Version v = db.s().versions.get(c.params.get("vid"));
            if (v == null || !v.agentId.equals(a.id)) throw notFound("Versão não encontrada.");
            a.prompt = v.text; a.updatedAt = System.currentTimeMillis();
            addVersion(a, v.text, "Restaurada a versão de " + java.time.Instant.ofEpochMilli(v.at).atZone(app.zone).format(java.time.format.DateTimeFormatter.ofPattern("dd/MM HH:mm")));
            return view(a);
        });
        c.json(200, out);
    }
}
