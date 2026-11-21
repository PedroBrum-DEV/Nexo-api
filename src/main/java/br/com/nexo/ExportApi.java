package br.com.nexo;

import br.com.nexo.Http.Ctx;
import br.com.nexo.Models.*;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;

import static br.com.nexo.Http.*;

/** Exportação em CSV (abre direto no Excel brasileiro: separador ponto e vírgula, UTF-8 com BOM). */
public final class ExportApi {
    private static final DateTimeFormatter F = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private final App app;
    private final Db db;

    public ExportApi(App app) { this.app = app; this.db = app.db; }

    public void routes(Server s) { s.get("/api/export/:file", true, this::export); }

    private String dt(long ms) { return ms == 0 ? "" : Instant.ofEpochMilli(ms).atZone(app.zone).format(F); }

    /** Escapa a célula e impede que o Excel execute fórmulas vindas de texto de clientes (=, +, -, @). */
    static String cell(Object o) {
        String v = o == null ? "" : String.valueOf(o).replace("\r", " ").replace("\n", " ");
        if (!v.isEmpty() && "=+-@\t".indexOf(v.charAt(0)) >= 0) v = "'" + v;
        return "\"" + v.replace("\"", "\"\"") + "\"";
    }
    private static void row(StringBuilder b, Object... cols) {
        for (int i = 0; i < cols.length; i++) b.append(i > 0 ? ";" : "").append(cell(cols[i]));
        b.append("\r\n");
    }

    private long ms(String iso, boolean end) {
        if (iso == null || iso.isEmpty()) return end ? Long.MAX_VALUE : 0;
        try { LocalDate d = LocalDate.parse(iso); return (end ? d.plusDays(1) : d).atStartOfDay(app.zone).toInstant().toEpochMilli() - (end ? 1 : 0); }
        catch (RuntimeException e) { throw bad("Data inválida. Use AAAA-MM-DD."); }
    }

    private void export(Ctx c) {
        String f = c.params.get("file");
        if (f == null || !f.endsWith(".csv")) throw notFound("Rota não encontrada.");
        app.plans.require(c.user, "export");
        String what = f.substring(0, f.length() - 4);
        long from = ms(c.query.get("from"), false), to = ms(c.query.get("to"), true);
        String d = c.user.document;
        if (app.limiter.limited("export:" + d, 30, 3_600_000)) throw new ApiException(429, "Muitas exportações. Tente mais tarde.");
        String csv = db.read(() -> {
            var s = db.s();
            StringBuilder b = new StringBuilder("﻿");
            Map<String, String> names = new HashMap<>();
            s.agents.values().stream().filter(a -> a.owner.equals(d)).forEach(a -> names.put(a.id, a.name));
            switch (what) {
                case "conversations" -> {
                    row(b, "id", "agente", "cliente", "telefone", "canal", "resultado", "atendente_humano", "inicio", "ultima_mensagem", "mensagens");
                    for (Conversation x : s.conversations.values()) if (x.owner.equals(d) && x.startedAt >= from && x.startedAt <= to)
                        row(b, x.id, names.get(x.agentId), x.name, x.contact, x.channel, x.outcome, x.handoff ? "sim" : "não", dt(x.startedAt), dt(x.updatedAt), x.msgs.size());
                }
                case "appointments" -> {
                    row(b, "id", "agente", "cliente", "servico", "horario", "status", "confirmacao");
                    for (Appt x : s.appts.values()) if (x.owner.equals(d) && x.start >= from && x.start <= to)
                        row(b, x.id, names.get(x.agentId), x.name, x.service, dt(x.start), x.status.equals("booked") ? "agendado" : "cancelado", "yes".equals(x.confirm) ? "confirmado" : "pending".equals(x.confirm) ? "aguardando" : "");
                }
                case "leads" -> {
                    row(b, "id", "agente", "nome", "interesse", "temperatura", "observacoes", "data");
                    for (Lead x : s.leads.values()) if (x.owner.equals(d) && x.at >= from && x.at <= to) row(b, x.id, names.get(x.agentId), x.name, x.interest, x.temperature, x.notes, dt(x.at));
                }
                case "requests" -> {
                    row(b, "id", "agente", "tipo", "titulo", "texto", "ocorrencias", "status", "data");
                    for (Req x : s.requests.values()) if (x.owner.equals(d) && x.updatedAt >= from && x.updatedAt <= to) row(b, x.id, names.get(x.agentId), x.kind, x.title, x.text, x.n, x.status.equals("open") ? "aberto" : "resolvido", dt(x.updatedAt));
                }
                default -> { return null; }
            }
            return b.toString();
        });
        if (csv == null) throw notFound("Exportação desconhecida. Use conversations, appointments, leads ou requests.");
        c.raw(200, "text/csv; charset=utf-8", csv.getBytes(StandardCharsets.UTF_8), Map.of("Content-Disposition", "attachment; filename=\"nexo-" + what + ".csv\""));
    }
}
