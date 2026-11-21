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

    public void routes(Server s) { s.get("/api/appointments", true, this::list); }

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
