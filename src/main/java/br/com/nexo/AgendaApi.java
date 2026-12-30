package br.com.nexo;

import br.com.nexo.Http.Ctx;
import br.com.nexo.Models.*;

import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

import static br.com.nexo.Http.*;

/** Agenda da conta: atendimentos e reuniões marcados pelos agentes, com dia, horário e link da chamada. */
public final class AgendaApi {
    private final App app;
    private final Db db;

    public AgendaApi(App app) { this.app = app; this.db = app.db; }

    public void routes(Server s) {
        s.get("/api/appointments", true, this::list);
        s.get("/api/agenda", true, this::agenda);
        s.get("/api/meetings", true, this::meetings);
        s.post("/api/meetings", true, c -> { Meeting m = new Meeting(); fill(c, m, true); c.json(201, view(add(c.user.document, m, false))); });
        s.put("/api/meetings/:id", true, c -> { Object o = db.tx(() -> { Meeting m = own(c).copy(); fill(c, m, false); m.updatedAt = Math.max(System.currentTimeMillis(), m.updatedAt + 1); db.s().meetings.put(m.id, m); return view(m); }); app.google.push(c.user.document, c.params.get("id")); c.json(200, o); });
        s.delete("/api/meetings/:id", true, c -> { db.tx(() -> { db.s().meetings.remove(own(c).id); }); app.google.drop(c.user.document, c.params.get("id")); c.empty(204); });
    }

    // ------------------------------------------------------------------ reuniões do usuário
    private Meeting own(Ctx c) { Meeting m = db.s().meetings.get(c.params.get("id")); if (m == null || !m.owner.equals(c.user.document)) throw notFound("Reunião não encontrada."); return m; }
    private Map<String, Object> view(Meeting m) {
        return db.read(() -> {
            Map<String, Object> o = new LinkedHashMap<>(); Prospect p = m.prospectId == null ? null : db.s().prospects.get(m.prospectId);
            o.put("id", m.id); o.put("title", m.title); o.put("start", m.startAt); o.put("end", m.startAt + m.durMin * 60_000L); o.put("durationMin", m.durMin); o.put("place", m.place); o.put("notes", m.notes); o.put("status", m.status);
            o.put("companyId", p == null ? null : p.id); o.put("company", p == null ? null : p.name); o.put("updatedAt", m.updatedAt);
            return o;
        });
    }
    private static String text(Ctx c, String k, int max) { String v = c.str(k); if (v != null && v.length() > max) throw bad("Texto grande demais (máximo " + max + " caracteres)."); return v == null || v.isBlank() ? null : v.strip(); }
    private void fill(Ctx c, Meeting m, boolean create) {
        Map<String, Object> b = c.obj();
        if (create || b.containsKey("title")) m.title = text(c, "title", 120);
        if (create || b.containsKey("start")) { if (!(b.get("start") instanceof Number n)) throw bad("Informe o dia e a hora."); m.startAt = n.longValue(); }
        if (b.get("durationMin") instanceof Number n) m.durMin = n.intValue();
        if (b.containsKey("place")) m.place = text(c, "place", 300);
        if (b.containsKey("notes")) m.notes = text(c, "notes", 2000);
        if (b.containsKey("companyId")) {
            String id = c.str("companyId"); Prospect p = id == null ? null : db.read(() -> db.s().prospects.get(id));
            if (id != null && (p == null || !p.owner.equals(c.user.document))) throw notFound("Empresa não encontrada.");
            m.prospectId = id;
        }
        if (b.get("status") instanceof String s) { if (!List.of("marcada", "cancelada").contains(s)) throw bad("Situação inválida."); m.status = s; }
        check(m);
    }
    private static void check(Meeting m) {
        if (m.title == null || m.title.isBlank()) throw bad("Diga o assunto da reunião.");
        if (m.durMin < 5 || m.durMin > 1440) throw bad("A duração precisa ficar entre 5 minutos e 24 horas.");
        long now = System.currentTimeMillis();
        if (m.startAt < now - 366L * 86_400_000L || m.startAt > now + 5 * 366L * 86_400_000L) throw bad("Confira a data da reunião.");
    }
    /** future: só aceita horário que ainda não passou (a Íris errou o ano ou o dia). */
    Meeting add(String owner, Meeting m, boolean future) {
        check(m);
        if (future && m.startAt < System.currentTimeMillis()) throw bad("esse horário já passou. Confira a data com a pessoa.");
        if (m.title.length() > 120) m.title = m.title.substring(0, 120);
        m.id = "mt-" + Security.shortId(); m.owner = owner; m.createdAt = m.updatedAt = System.currentTimeMillis();
        db.tx(() -> {
            if (db.s().meetings.values().stream().filter(x -> x.owner.equals(owner)).count() >= 2000) throw conflict("Agenda cheia: apague reuniões antigas.");
            db.s().meetings.put(m.id, m);
        });
        app.google.push(owner, m.id);
        return m;
    }
    /** Calendário: reuniões do Nexo e, com o Google conectado, os outros compromissos da pessoa no período (até 62 dias). */
    private void agenda(Ctx c) {
        long today = LocalDate.now(app.zone).atStartOfDay(app.zone).toInstant().toEpochMilli();
        long from = day(c.query.get("from"), false, today), to = day(c.query.get("to"), true, from + 42L * 86_400_000L);
        if (to <= from || to - from > 63L * 86_400_000L) throw bad("Peça no máximo 62 dias por vez.");
        Map<String, Object> google = app.google.status(c.user.document);
        List<Map<String, Object>> events = app.google.pull(c.user.document, from, to, google);   // antes de ler: acerta o que mudou no Google
        Object mine = db.read(() -> db.s().meetings.values().stream().filter(m -> m.owner.equals(c.user.document) && m.startAt + m.durMin * 60_000L > from && m.startAt <= to).sorted(Comparator.comparingLong(m -> m.startAt)).limit(500).map(this::view).toList());
        c.json(200, Map.of("meetings", mine, "events", events, "google", google));
    }
    private void meetings(Ctx c) {
        long today = LocalDate.now(app.zone).atStartOfDay(app.zone).toInstant().toEpochMilli();
        long from = day(c.query.get("from"), false, today - 30L * 86_400_000L), to = day(c.query.get("to"), true, today + 366L * 86_400_000L);
        c.json(200, db.read(() -> db.s().meetings.values().stream().filter(m -> m.owner.equals(c.user.document) && m.startAt >= from && m.startAt <= to).sorted(Comparator.comparingLong(m -> m.startAt)).limit(500).map(this::view).toList()));
    }

    private long day(String iso, boolean end, long def) {
        if (iso == null || iso.isBlank()) return def;
        try { LocalDate d = LocalDate.parse(iso); return (end ? d.plusDays(1) : d).atStartOfDay(app.zone).toInstant().toEpochMilli() - (end ? 1 : 0); }
        catch (Exception e) { throw bad("Data inválida. Use AAAA-MM-DD."); }
    }

    private void list(Ctx c) {
        long today = LocalDate.now(app.zone).atStartOfDay(app.zone).toInstant().toEpochMilli();
        long from = day(c.query.get("from"), false, today), to = day(c.query.get("to"), true, today + 90L * 86_400_000L);
        String status = c.query.getOrDefault("status", "booked"), kind = c.query.get("kind"), agentId = c.query.get("agentId");
        if (!List.of("booked", "cancelled", "all").contains(status)) throw bad("status deve ser booked, cancelled ou all.");
        if (kind != null && !List.of("reuniao", "atendimento").contains(kind)) throw bad("kind deve ser reuniao ou atendimento.");
        Object out = db.read(() -> {
            List<Map<String, Object>> items = new ArrayList<>();
            int unlinked = 0;
            for (Appt a : db.s().appts.values()) {
                if (!a.owner.equals(c.user.document) || a.start < from || a.start > to) continue;
                if (!status.equals("all") && !a.status.equals(status)) continue;
                boolean meeting = "reuniao".equals(a.kind);
                if (kind != null && meeting != kind.equals("reuniao")) continue;
                if (agentId != null && !agentId.equals(a.agentId)) continue;
                Agent ag = db.s().agents.get(a.agentId);
                Conversation cv = a.conv == null ? null : db.s().conversations.get(a.conv);
                int dur = a.durMin > 0 ? a.durMin : ag != null && ag.slots != null ? ag.slots.step : 30;
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", a.id); m.put("kind", meeting ? "reuniao" : "atendimento"); m.put("status", a.status);
                m.put("start", a.start); m.put("end", a.start + dur * 60_000L); m.put("durationMin", dur);
                m.put("name", a.name); m.put("service", a.service); m.put("topic", a.topic);
                m.put("phone", a.phone != null ? a.phone : cv != null && "whatsapp".equals(cv.channel) ? cv.contact : null);
                m.put("email", a.email); m.put("meetUrl", a.meetUrl); m.put("confirm", a.confirm);
                m.put("agentId", a.agentId); m.put("agentName", ag == null ? null : ag.name); m.put("conversationId", a.conv);
                items.add(m);
                if (meeting && a.status.equals("booked") && a.meetUrl == null && a.start > System.currentTimeMillis()) unlinked++;
            }
            items.sort(Comparator.comparingLong(m -> (Long) m.get("start")));
            if (items.size() > 500) items = items.subList(0, 500);
            return Map.of("items", items, "total", items.size(), "withoutLink", unlinked, "from", Instant.ofEpochMilli(from).toString(), "to", Instant.ofEpochMilli(to).toString());
        });
        c.json(200, out);
    }
}
