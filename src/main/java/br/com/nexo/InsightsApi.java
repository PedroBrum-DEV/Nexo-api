package br.com.nexo;

import br.com.nexo.Http.Ctx;
import br.com.nexo.Models.*;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

import static br.com.nexo.Http.*;

/** Leituras do painel: conversas, registros para a equipe e estatísticas semanais. */
public final class InsightsApi {
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm"), DM = DateTimeFormatter.ofPattern("dd/MM");
    private final App app;
    private final Db db;

    public InsightsApi(App app) { this.app = app; this.db = app.db; }

    public void routes(Server s) {
        s.get("/api/agents/:id/conversations", true, this::conversations);
        s.get("/api/conversations", true, this::conversationsAll);
        s.get("/api/conversations/:id", true, this::conversation);
        s.get("/api/requests", true, this::requests);
        s.patch("/api/requests/:id", true, this::patchRequest);
        s.get("/api/stats/weekly", true, this::weekly);
    }

    private String day(long ms) {
        LocalDate d = Instant.ofEpochMilli(ms).atZone(app.zone).toLocalDate(), t = LocalDate.now(app.zone);
        return d.equals(t) ? "Hoje" : d.equals(t.minusDays(1)) ? "Ontem" : d.format(DM);
    }
    private String time(long ms) { return Instant.ofEpochMilli(ms).atZone(app.zone).format(HM); }

    private Map<String, Object> summary(Conversation c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", c.id); m.put("agentId", c.agentId); m.put("name", c.name); m.put("contact", c.contact); m.put("channel", c.channel);
        m.put("outcome", c.outcome); m.put("startedAt", c.startedAt); m.put("updatedAt", c.updatedAt);
        m.put("handoff", c.handoff); m.put("awaitingHuman", c.awaitingHuman);
        m.put("last", c.msgs.isEmpty() ? "" : c.msgs.get(c.msgs.size() - 1).text);
        m.put("day", day(c.updatedAt)); m.put("time", time(c.updatedAt));
        return m;
    }

    private static int clamp(String v, int def, int min, int max) { try { return Math.max(min, Math.min(max, Integer.parseInt(v))); } catch (RuntimeException e) { return def; } }

    static String fold(String s) { return s == null ? "" : java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(); }

    private long dateMs(String iso, boolean endOfDay) {
        if (iso == null || iso.isEmpty()) return endOfDay ? Long.MAX_VALUE : 0;
        try { LocalDate d = LocalDate.parse(iso); return (endOfDay ? d.plusDays(1) : d).atStartOfDay(app.zone).toInstant().toEpochMilli() - (endOfDay ? 1 : 0); }
        catch (RuntimeException e) { throw bad("Data inválida. Use AAAA-MM-DD."); }
    }

    /** Conversas do usuário com busca (nome, telefone, texto das mensagens) e filtros. agentId nulo = todos os agentes. */
    private void conversations(Ctx c) { listConversations(c, c.params.get("id")); }
    private void conversationsAll(Ctx c) { listConversations(c, null); }

    private void listConversations(Ctx c, String agentId) {
        int limit = clamp(c.query.get("limit"), 50, 1, 200), offset = clamp(c.query.get("offset"), 0, 0, 1_000_000);
        boolean all = "all".equals(c.query.get("channel"));
        String q = fold(c.query.get("q")).strip(), outcome = c.query.get("outcome"), ag = agentId != null ? agentId : c.query.get("agentId");
        if (outcome != null && !List.of("andamento", "agendou", "registro", "resolvida").contains(outcome)) throw bad("Resultado inválido.");
        boolean human = "1".equals(c.query.get("handoff")) || "true".equals(c.query.get("handoff"));
        long from = dateMs(c.query.get("from"), false), to = dateMs(c.query.get("to"), true);
        if (q.length() > 80) throw bad("Busca longa demais.");
        Object out = db.read(() -> {
            if (agentId != null) AgentApi.own(db, c, agentId);
            var st = db.s().conversations.values().stream().filter(x -> x.owner.equals(c.user.document) && (ag == null || x.agentId.equals(ag)) && (all || !x.channel.equals("teste")))
                .filter(x -> outcome == null || x.outcome.equals(outcome)).filter(x -> !human || x.handoff || x.awaitingHuman)
                .filter(x -> x.updatedAt >= from && x.updatedAt <= to)
                .filter(x -> q.isEmpty() || fold(x.name).contains(q) || fold(x.contact).contains(q) || x.msgs.stream().anyMatch(m -> fold(m.text).contains(q)));
            return st.sorted((a, b) -> Long.compare(b.updatedAt, a.updatedAt)).skip(offset).limit(limit).map(this::summary).toList();
        });
        c.json(200, out);
    }

    private void conversation(Ctx c) {
        Object out = db.read(() -> {
            Conversation v = db.s().conversations.get(c.params.get("id"));
            if (v == null || !v.owner.equals(c.user.document)) throw notFound("Conversa não encontrada.");
            Map<String, Object> m = summary(v);
            List<Map<String, Object>> msgs = new ArrayList<>();
            for (Msg x : v.msgs) { Map<String, Object> o = new LinkedHashMap<>(); o.put("t", time(x.at)); o.put("at", x.at); o.put("w", x.w); o.put("text", x.text); if (x.note != null) o.put("note", x.note); msgs.add(o); }
            m.put("msgs", msgs);
            return m;
        });
        c.json(200, out);
    }

    private Map<String, Object> req(Req r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.id); m.put("kind", r.kind); m.put("title", r.title); m.put("text", r.text); m.put("n", r.n); m.put("conv", r.conv);
        m.put("when", day(r.updatedAt).toLowerCase() + ", " + time(r.updatedAt)); m.put("status", r.status); m.put("agentId", r.agentId); m.put("at", r.updatedAt);
        return m;
    }

    private void requests(Ctx c) {
        String st = c.query.get("status"), ag = c.query.get("agentId");
        if (st != null && !st.equals("open") && !st.equals("done")) throw bad("Status inválido. Use open ou done.");
        Object out = db.read(() -> db.s().requests.values().stream().filter(r -> r.owner.equals(c.user.document) && (st == null || r.status.equals(st)) && (ag == null || r.agentId.equals(ag)))
            .sorted((a, b) -> Long.compare(b.updatedAt, a.updatedAt)).map(this::req).toList());
        c.json(200, out);
    }

    private void patchRequest(Ctx c) {
        String st = c.str("status");
        if (!"open".equals(st) && !"done".equals(st)) throw bad("Status inválido. Use open ou done.");
        Object out = db.tx(() -> {
            Req r = db.s().requests.get(c.params.get("id"));
            if (r == null || !r.owner.equals(c.user.document)) throw notFound("Registro não encontrado.");
            r.status = st;
            return req(r);
        });
        c.json(200, out);
    }

    // heat: faixas 8–10, 10–12, 13–15, 15–17
    private static final int[][] BLOCKS = {{8, 10}, {10, 12}, {13, 15}, {15, 17}};

    private void weekly(Ctx c) {
        int weeks = clamp(c.query.get("weeks"), 8, 1, 26);
        String ag = c.query.get("agentId");
        ZoneId z = app.zone;
        LocalDate today = LocalDate.now(z), thisMonday = today.with(java.time.temporal.TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate first = thisMonday.minusWeeks(weeks - 1);
        Object out = db.read(() -> {
            int[][][] d = new int[weeks][7][3];
            int[] convs = new int[weeks];
            double[][][] heat = new double[weeks][4][7];
            Map<String, Integer> services = new LinkedHashMap<>();
            int[] tot = new int[3]; int confirmed = 0;
            for (Event e : db.s().events) {
                if (!e.owner.equals(c.user.document) || (ag != null && !ag.equals(e.agentId))) continue;
                LocalDate ld = Instant.ofEpochMilli(e.at).atZone(z).toLocalDate();
                if (ld.isBefore(first) || ld.isAfter(today)) continue;
                int w = (int) java.time.temporal.ChronoUnit.WEEKS.between(first, ld.with(java.time.temporal.TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)));
                if (e.type.equals("confirmed")) { confirmed++; continue; }
                int di = ld.getDayOfWeek().getValue() - 1, k = e.type.equals("booked") ? 0 : e.type.equals("rescheduled") ? 1 : 2;
                d[w][di][k]++; tot[k]++;
                if (k == 0) {
                    services.merge(e.service == null ? "Atendimento" : e.service, 1, Integer::sum);
                    ZonedDateTime when = Instant.ofEpochMilli(e.when).atZone(z);
                    for (int b = 0; b < BLOCKS.length; b++) if (when.getHour() >= BLOCKS[b][0] && when.getHour() < BLOCKS[b][1]) heat[w][b][when.getDayOfWeek().getValue() - 1]++;
                }
            }
            int convTotal = 0;
            for (Conversation cv : db.s().conversations.values()) {
                if (!cv.owner.equals(c.user.document) || cv.channel.equals("teste") || (ag != null && !ag.equals(cv.agentId))) continue;
                LocalDate ld = Instant.ofEpochMilli(cv.startedAt).atZone(z).toLocalDate();
                if (ld.isBefore(first) || ld.isAfter(today)) continue;
                convs[(int) java.time.temporal.ChronoUnit.WEEKS.between(first, ld.with(java.time.temporal.TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)))]++; convTotal++;
            }
            double max = 0;
            for (double[][] w : heat) for (double[] r : w) for (double v : r) max = Math.max(max, v);
            List<Map<String, Object>> ws = new ArrayList<>();
            for (int w = 0; w < weeks; w++) {
                LocalDate start = first.plusWeeks(w);
                List<Object> days = new ArrayList<>();
                for (int i = 0; i < 7; i++) days.add(start.plusDays(i).isAfter(today) ? null : List.of(d[w][i][0], d[w][i][1], d[w][i][2]));
                List<List<Double>> h = new ArrayList<>();
                for (double[] r : heat[w]) { List<Double> row = new ArrayList<>(); for (double v : r) row.add(max == 0 ? 0.0 : Math.round(v / max * 100) / 100.0); h.add(row); }
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("start", start.toString()); m.put("days", days); m.put("conversations", convs[w]); m.put("heat", h);
                ws.add(m);
            }
            List<List<Object>> sv = services.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(8).map(e -> List.<Object>of(e.getKey(), e.getValue())).toList();
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("weeks", ws); res.put("services", sv);
            res.put("totals", Map.of("booked", tot[0], "rescheduled", tot[1], "cancelled", tot[2], "confirmed", confirmed, "conversations", convTotal));
            return res;
        });
        c.json(200, out);
    }
}
