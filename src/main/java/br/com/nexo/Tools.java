package br.com.nexo;

import br.com.nexo.Models.*;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** Ferramentas que a IA pode chamar durante uma conversa. Tudo sempre dentro da conta (owner) e do agente. */
public final class Tools implements Ai.Toolbox {
    private static final String[] DOW = {"Dom", "Seg", "Ter", "Qua", "Qui", "Sex", "Sáb"};
    private final App app;
    public final Agent agent;
    public final String convId;
    public String convName;
    /** Reunião marcada ou remarcada nesta rodada: o Chat garante que o link chegue ao cliente, mesmo que o modelo esqueça. */
    public String meetLink, meetWhen;
    /** Ações feitas nesta rodada (viram a nota da mensagem do agente). */
    public final List<List<String>> notes = new ArrayList<>();
    /** Teste do painel: as ferramentas respondem como no WhatsApp, mas nada vai para a Agenda, Registros, Avisos ou integrações. */
    public boolean sandbox;
    /** Só estas ferramentas (conversa de venda do Radar); null = as da área do agente. */
    public Set<String> only;
    /** Negociação do Radar (make_offer / close_deal); com ela, as ferramentas são exatamente as de {@link #only}. */
    public interface Deals { String offer(Map<String, Object> in); String close(Map<String, Object> in); String pay(Map<String, Object> in); }
    public Deals deals;

    public Tools(App app, Agent agent, String convId) { this.app = app; this.agent = agent; this.convId = convId; }

    private Db db() { return app.db; }
    private ZoneId zone() { return app.zone; }

    // ------------------------------------------------------------ definições para a IA
    public List<Map<String, Object>> defs() {
        List<Map<String, Object>> out = new ArrayList<>();
        if (deals != null && only != null) {
            for (String t : new TreeSet<>(only)) {
                Map<String, Object> d = t.equals("make_offer") ? Negotiation.offerDef() : t.equals("close_deal") ? Negotiation.closeDef() : t.equals("create_payment") ? Negotiation.payDef() : def(t);
                if (d != null) out.add(d);
            }
            return out;
        }
        for (String t : app.areas.list(agent.area, "tools")) {
            Map<String, Object> d = def(t);
            if (d != null) out.add(d);
        }
        if (meetingsOn()) {
            Set<String> have = new HashSet<>();
            for (Map<String, Object> d : out) have.add((String) d.get("name"));
            for (String t : MEET_TOOLS) if (!have.contains(t)) out.add(def(t));
        }
        out.add(def("request_human"));
        if (only != null) out.removeIf(d -> !only.contains((String) d.get("name")));
        return out;
    }

    private static final List<String> MEET_TOOLS = List.of("check_availability", "schedule_meeting", "reschedule_appointment", "cancel_appointment");
    /** Reuniões por vídeo valem para agentes com horários e com a opção ligada. */
    boolean meetingsOn() { return agent.slots != null && agent.meetings != null && agent.meetings.enabled; }

    private static Map<String, Object> obj(String desc, String name, Map<String, Object> props, String... req) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object"); schema.put("properties", props); schema.put("required", List.of(req));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name); m.put("description", desc); m.put("input_schema", schema);
        return m;
    }
    private static Map<String, Object> s(String d) { return Map.of("type", "string", "description", d); }

    private Map<String, Object> def(String t) {
        return switch (t) {
            case "check_availability" -> obj("Lista os horários livres de um dia. Use antes de oferecer qualquer horário.", t, Map.of("date", s("Data AAAA-MM-DD")), "date");
            case "book_appointment" -> obj("Agenda um horário depois que o cliente confirmou dia e hora.", t, Map.of("date", s("Data AAAA-MM-DD"), "time", s("Hora HH:MM"), "name", s("Nome do cliente"), "service", s("Serviço ou motivo")), "date", "time", "name");
            case "reschedule_appointment" -> obj("Muda o horário já agendado nesta conversa.", t, Map.of("date", s("Nova data AAAA-MM-DD"), "time", s("Nova hora HH:MM")), "date", "time");
            case "cancel_appointment" -> obj("Cancela o agendamento desta conversa.", t, Map.of());
            case "schedule_meeting" -> obj("Agenda uma reunião por videochamada (Google Meet) com o time da empresa, por exemplo o time de desenvolvimento, quando o cliente pedir reunião, call ou conversa por vídeo. Use depois de confirmar dia, horário e nome com o cliente. O resultado traz o link da chamada: envie-o ao cliente exatamente como veio.", t,
                Map.of("date", s("Data AAAA-MM-DD"), "time", s("Hora HH:MM"), "name", s("Nome do cliente"), "topic", s("Assunto da reunião, em poucas palavras"), "email", s("E-mail do cliente, só se ele quiser receber o convite")), "date", "time", "name");
            case "save_lead" -> obj("Guarda os dados de quem demonstrou interesse.", t, Map.of("name", s("Nome"), "interest", s("O que procura"), "temperature", Map.of("type", "string", "enum", List.of("frio", "morno", "quente")), "notes", s("Observações")), "interest", "temperature");
            case "log_request" -> obj("Registra para a equipe algo que o agente não soube responder, uma reclamação ou um pedido especial.", t, Map.of("kind", Map.of("type", "string", "enum", List.of("pergunta", "reclamacao", "pedido")), "title", s("Título curto (até 6 palavras)"), "text", s("O que o cliente disse ou precisa")), "kind", "title", "text");
            case "request_human" -> obj("Passa a conversa para uma pessoa da equipe. Use quando o cliente pedir para falar com uma pessoa, estiver bravo ou o assunto fugir do que você pode resolver.", t, Map.of("reason", s("Motivo em poucas palavras")), "reason");
            case "generate_document" -> obj("Gera um documento (proposta, orçamento) com valores reais das instruções.", t, Map.of("title", s("Título"), "content", s("Texto completo")), "title", "content");
            case "generate_contract" -> obj("Gera a minuta de um contrato para revisão humana.", t, Map.of("title", s("Título"), "content", s("Texto completo")), "title", "content");
            case "generate_spreadsheet" -> obj("Gera uma planilha em CSV.", t, Map.of("title", s("Título"), "content", s("CSV com cabeçalho")), "title", "content");
            default -> null;
        };
    }

    // ------------------------------------------------------------ execução
    @SuppressWarnings("unchecked")
    public String run(String name, Map<String, Object> in) {
        try {
            boolean allowed = name.equals("request_human") || app.areas.list(agent.area, "tools").contains(name) || (meetingsOn() && MEET_TOOLS.contains(name));
            if (deals != null && only != null && only.contains(name)) {
                if (name.equals("make_offer")) { String r = deals.offer(in); note("Oferta", cut(r.replaceFirst("^Oferta registrada\\. Diga à empresa exatamente estes valores: ", ""), 90), null); return r; }
                if (name.equals("close_deal")) { String r = deals.close(in); note("Fechamento", cut(r, 90), null); return r; }
                if (name.equals("create_payment")) { String r = deals.pay(in); note("Cobrança", cut(r.replaceFirst("^Cobrança gerada\\. ", ""), 120), null); return r; }
                allowed = true;
            }
            if (only != null && !only.contains(name)) allowed = false;
            if (!allowed) return "Ferramenta indisponível para este agente.";
            return switch (name) {
                case "check_availability" -> check(str(in, "date"));
                case "book_appointment" -> book(str(in, "date"), str(in, "time"), str(in, "name"), str(in, "service"));
                case "reschedule_appointment" -> reschedule(str(in, "date"), str(in, "time"));
                case "cancel_appointment" -> cancel();
                case "schedule_meeting" -> meeting(str(in, "date"), str(in, "time"), str(in, "name"), str(in, "topic"), str(in, "email"));
                case "save_lead" -> lead(str(in, "name"), str(in, "interest"), str(in, "temperature"), str(in, "notes"));
                case "log_request" -> logRequest(str(in, "kind"), str(in, "title"), str(in, "text"));
                case "request_human" -> human(str(in, "reason"));
                case "generate_document" -> doc("Documento", str(in, "title"), str(in, "content"));
                case "generate_contract" -> doc("Minuta de contrato", str(in, "title"), str(in, "content"));
                case "generate_spreadsheet" -> doc("Planilha", str(in, "title"), str(in, "content"));
                default -> "Ferramenta desconhecida.";
            };
        } catch (Http.ApiException e) { return "Erro: " + e.getMessage(); }
        catch (RuntimeException e) { return "Erro ao executar a ferramenta: " + e.getMessage(); }
    }

    private static String str(Map<String, Object> m, String k) { Object v = m.get(k); return v instanceof String s ? s.strip() : null; }
    private static String cut(String s, int n) { return s == null ? null : s.length() > n ? s.substring(0, n) : s; }
    private void note(String label, String detail, Integer n) { notes.add(n == null ? List.of(label, detail) : List.of(label, detail, String.valueOf(n))); }
    private static String fmt(long ms, ZoneId z) { ZonedDateTime t = Instant.ofEpochMilli(ms).atZone(z); return DOW[t.getDayOfWeek().getValue() % 7] + " " + t.format(DateTimeFormatter.ofPattern("dd/MM HH:mm")); }

    private LocalDate date(String s) {
        try { return LocalDate.parse(s); } catch (Exception e) { throw Http.bad("Data inválida. Use AAAA-MM-DD."); }
    }
    private LocalTime time(String s) {
        try { return LocalTime.parse(s.length() == 4 ? "0" + s : s); } catch (Exception e) { throw Http.bad("Hora inválida. Use HH:MM."); }
    }

    /** Horários livres do dia, já descontando os marcados e os que passaram. Chamar dentro de tx/read. */
    List<String> freeLocked(LocalDate d) {
        Slots sl = agent.slots;
        if (sl == null) return List.of();
        int[] hours = hoursFor(d);
        if (hours == null) return List.of();
        long now = System.currentTimeMillis();
        List<String> out = new ArrayList<>();
        for (int m = hours[0] * 60; m + sl.step <= hours[1] * 60; m += sl.step) {
            LocalTime t = LocalTime.of(m / 60, m % 60);
            long start = d.atTime(t).atZone(zone()).toInstant().toEpochMilli();
            if (start <= now) continue;
            boolean busy = db().s().appts.values().stream().anyMatch(a -> a.agentId.equals(agent.id) && a.status.equals("booked") && Math.abs(a.start - start) < sl.step * 60_000L);
            if (!busy) out.add(t.format(DateTimeFormatter.ofPattern("HH:mm")));
        }
        return out;
    }

    /** {início, fim} em horas do atendimento naquele dia, ou null se fechado (dia fora da semana, feriado ou exceção). */
    int[] hoursFor(LocalDate d) {
        Slots sl = agent.slots;
        Exc ex = agent.exceptions.stream().filter(e -> d.toString().equals(e.date)).findFirst().orElse(null);
        if (ex != null) {
            if (ex.closed) return null;
            if (ex.start != null && ex.end != null && ex.start < ex.end) return new int[]{ex.start, ex.end};
        } else {
            if (!sl.days.contains(d.getDayOfWeek().getValue() % 7)) return null;
            if (agent.closeHolidays && Holidays.name(d) != null) return null;
        }
        return new int[]{sl.start, sl.end};
    }

    /** Por que o dia está fechado (para explicar ao cliente), ou null. */
    String closedReason(LocalDate d) {
        if (agent.slots == null || hoursFor(d) != null) return null;
        for (Exc e : agent.exceptions) if (d.toString().equals(e.date)) return e.note == null || e.note.isBlank() ? "fechado nesse dia" : e.note;
        String h = Holidays.name(d);
        if (agent.closeHolidays && h != null) return "feriado (" + h + ")";
        return "não atendemos nesse dia da semana";
    }
    public List<String> free(LocalDate d) { return db().read(() -> freeLocked(d)); }
    /** Motivo de o dia estar fechado (feriado, dia sem atendimento…) ou null. */
    public String whyClosed(LocalDate d) { return db().read(() -> closedReason(d)); }

    private String check(String date) {
        if (agent.slots == null) return "Este agente não tem horários configurados.";
        LocalDate d = date(date);
        List<String> f = free(d);
        note("Consultou horários", DOW[d.getDayOfWeek().getValue() % 7].toLowerCase() + " · " + f.size() + " livres", null);
        if (f.isEmpty()) { String why = db().read(() -> closedReason(d)); return "Sem horários livres em " + d + " (" + DOW[d.getDayOfWeek().getValue() % 7] + ")" + (why != null ? ": " + why : "") + ". Dias de atendimento: " + days() + "."; }
        return "Horários livres em " + d + " (" + DOW[d.getDayOfWeek().getValue() % 7] + "): " + String.join(", ", f);
    }
    private String days() { StringBuilder b = new StringBuilder(); for (int x : agent.slots.days) b.append(b.length() > 0 ? ", " : "").append(DOW[x]); return b.toString(); }

    private Conversation conv() { return db().s().conversations.get(convId); }
    private Appt current() {
        if (sandbox) { Conversation c = conv(); return c != null && c.sandboxAppt != null && "booked".equals(c.sandboxAppt.status) ? c.sandboxAppt : null; }
        return db().s().appts.values().stream().filter(a -> a.agentId.equals(agent.id) && convId.equals(a.conv) && a.status.equals("booked")).findFirst().orElse(null);
    }

    private String book(String date, String time, String name, String service) {
        if (agent.slots == null) return "Este agente não tem horários configurados.";
        if (name == null || name.isBlank()) return "Falta o nome do cliente.";
        LocalDate d = date(date); LocalTime t = time(time);
        String msg = db().tx(() -> {
            if (current() != null) return "Já existe um agendamento nesta conversa. Use reschedule_appointment para mudar ou cancel_appointment para cancelar.";
            if (!freeLocked(d).contains(t.format(DateTimeFormatter.ofPattern("HH:mm")))) return "Esse horário não está livre. Consulte os horários com check_availability e ofereça outro.";
            long start = d.atTime(t).atZone(zone()).toInstant().toEpochMilli();
            Appt a = new Appt();
            a.id = "ap-" + Security.shortId(); a.owner = agent.owner; a.agentId = agent.id; a.conv = convId; a.name = cut(name, 80);
            a.service = cut(service == null || service.isBlank() ? app.areas.text(agent.area, "label") : service, 80); a.start = start; a.createdAt = System.currentTimeMillis();
            Conversation c = conv();
            if (sandbox) {
                if (c != null) c.sandboxAppt = a;
                note("Agendou (teste)", fmt(start, zone()).substring(0, 3) + " " + t.format(DateTimeFormatter.ofPattern("HH:mm")) + " · nada foi salvo", 1);
                return "Agendado para " + fmt(start, zone()) + " (" + a.service + ") em nome de " + a.name + ".";
            }
            db().s().appts.put(a.id, a);
            event("booked", a);
            if (c != null) c.outcome = "agendou";
            note("Agendou", fmt(start, zone()).substring(0, 3) + " " + t.format(DateTimeFormatter.ofPattern("HH:mm")) + " · " + a.service, 1);
            app.notifier.notify(agent.owner, "appointment", "Novo agendamento", a.name + " · " + fmt(start, zone()) + " · " + a.service, a.id, false);
            hook("appointment.booked", apptData(a));
            return "Agendado para " + fmt(start, zone()) + " (" + a.service + ") em nome de " + a.name + ".";
        });
        return msg;
    }

    private void event(String type, Appt a) {
        if (sandbox) return;
        Event e = new Event();
        e.type = type; e.owner = a.owner; e.agentId = a.agentId; e.service = a.service; e.at = System.currentTimeMillis(); e.when = a.start;
        db().s().events.add(e);
        if (db().s().events.size() > 20_000) db().s().events.subList(0, 2_000).clear();
    }

    private String reschedule(String date, String time) {
        LocalDate d = date(date); LocalTime t = time(time);
        Object[] post = new Object[3];      // {eventId, início, duração}: o Google é avisado depois, fora da transação
        String msg = db().tx(() -> {
            Appt a = current();
            if (a == null) return "Não há agendamento nesta conversa para remarcar. Use book_appointment.";
            String hhmm = t.format(DateTimeFormatter.ofPattern("HH:mm"));
            if (!freeLocked(d).contains(hhmm)) return "Esse horário não está livre. Consulte os horários com check_availability.";
            a.start = d.atTime(t).atZone(zone()).toInstant().toEpochMilli();
            if (a.confirm != null) a.confirm = null;
            a.remindedAt = 0;
            event("rescheduled", a);
            note("Remarcou", fmt(a.start, zone()).substring(0, 3) + " " + hhmm + " · " + a.service, 1);
            hook("appointment.rescheduled", apptData(a));
            if ("reuniao".equals(a.kind)) {
                post[0] = a.eventId; post[1] = a.start; post[2] = durOf(a);
                if (a.meetUrl != null) { meetLink = a.meetUrl; meetWhen = fmt(a.start, zone()); return "Reunião remarcada para " + fmt(a.start, zone()) + ". O link da chamada continua o mesmo: " + a.meetUrl + " (envie ao cliente)."; }
            }
            return "Remarcado para " + fmt(a.start, zone()) + ".";
        });
        if (post[0] != null && !sandbox) { String ev = (String) post[0]; long st = (Long) post[1]; int dur = (Integer) post[2]; Thread.startVirtualThread(() -> app.meet.move(ev, st, dur, zone())); }
        return msg;
    }

    private String cancel() {
        String[] ev = new String[1];
        String msg = db().tx(() -> {
            Appt a = current();
            if (a == null) return "Não há agendamento nesta conversa para cancelar.";
            a.status = "cancelled";
            event("cancelled", a);
            Conversation c = db().s().conversations.get(convId);
            if (c != null && c.outcome.equals("agendou")) c.outcome = "resolvida";
            note("Cancelou", fmt(a.start, zone()) + " · " + a.service, 1);
            hook("appointment.cancelled", apptData(a));
            if ("reuniao".equals(a.kind)) ev[0] = a.eventId;
            return "Agendamento de " + fmt(a.start, zone()) + " cancelado.";
        });
        if (ev[0] != null && !sandbox) Thread.startVirtualThread(() -> app.meet.cancel(ev[0]));
        return msg;
    }

    private static final java.util.regex.Pattern EMAIL = java.util.regex.Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]{2,}$");
    private int durOf(Appt a) { return a.durMin > 0 ? a.durMin : agent.slots != null ? agent.slots.step : 30; }

    /** Marca a reunião (reserva o horário na hora), cria o link do Meet e devolve o texto com o link para a IA repassar ao cliente. */
    private String meeting(String date, String time, String name, String topic, String email) {
        if (!meetingsOn()) return "Reuniões por vídeo não estão ligadas para este agente.";
        if (name == null || name.isBlank()) return "Falta o nome do cliente.";
        String em = email == null || email.isBlank() ? null : email.strip().toLowerCase();
        if (em != null && (em.length() > 120 || !EMAIL.matcher(em).matches())) return "O e-mail informado parece inválido. Peça de novo ou siga sem e-mail.";
        LocalDate d = date(date); LocalTime t = time(time);
        String hhmm = t.format(DateTimeFormatter.ofPattern("HH:mm"));
        String about = topic == null || topic.isBlank() ? "Reunião com o time" : cut(topic, 80);
        Appt[] box = new Appt[1];
        String err = db().tx(() -> {
            if (current() != null) return "Já existe um agendamento nesta conversa. Use reschedule_appointment para mudar ou cancel_appointment para cancelar.";
            if (!freeLocked(d).contains(hhmm)) return "Esse horário não está livre. Consulte os horários com check_availability e ofereça outro.";
            Appt a = new Appt();
            a.id = "ap-" + Security.shortId(); a.owner = agent.owner; a.agentId = agent.id; a.conv = convId; a.name = cut(name, 80);
            a.service = about; a.topic = about; a.kind = "reuniao"; a.email = em; a.durMin = agent.slots.step;
            Conversation c = db().s().conversations.get(convId);
            if (c != null && "whatsapp".equals(c.channel)) a.phone = c.contact;
            a.start = d.atTime(t).atZone(zone()).toInstant().toEpochMilli(); a.createdAt = System.currentTimeMillis();
            if (sandbox) { if (c != null) c.sandboxAppt = a; box[0] = a; return null; }
            db().s().appts.put(a.id, a);
            event("booked", a);
            if (c != null) c.outcome = "agendou";
            box[0] = a;
            return null;
        });
        if (err != null) return err;
        Appt a = box[0];
        if (sandbox) {
            note("Agendou reunião (teste)", fmt(a.start, zone()).substring(0, 3) + " " + hhmm + " · nada foi salvo", 1);
            return "Reunião agendada para " + fmt(a.start, zone()) + " em nome de " + a.name + " (" + about + "). Isto é um teste: o link da chamada não é gerado agora. Diga ao cliente que o link chega por aqui antes do horário e NUNCA invente um link.";
        }
        String empresa = agent.company == null || agent.company.isBlank() ? agent.name : agent.company;
        String desc = "Reunião agendada pelo agente " + agent.name + " no Nexo.\nCliente: " + a.name + (a.phone != null ? " (WhatsApp " + a.phone + ")" : "") + "\nAssunto: " + about;
        // a chamada de rede acontece fora da transação: o horário já está reservado, então ninguém marca por cima
        Meet.Result r = app.meet.create(agent, "Reunião " + empresa + " · " + a.name, desc, a.start, a.durMin, em, zone());
        if (r != null) db().tx(() -> { a.meetUrl = r.url(); a.eventId = r.eventId(); });
        String when = fmt(a.start, zone());
        note("Agendou reunião", when.substring(0, 3) + " " + hhmm + (r != null ? " · link enviado" : " · sem link"), 1);
        hook("appointment.booked", apptData(a));
        app.notifier.notify(agent.owner, "appointment", r != null ? "Nova reunião agendada" : "Reunião sem link: envie você", a.name + " · " + when + " · " + about + (r == null ? ". O link não pôde ser gerado; mande-o ao cliente pela conversa." : ""), a.id, true);
        if (r == null) {
            app.metrics.inc("nexo_meet_without_link_total");
            return "Reunião agendada para " + when + " em nome de " + a.name + ", mas o link da chamada não pôde ser gerado agora. Diga ao cliente que o link chega por aqui antes do horário e NUNCA invente um link.";
        }
        meetLink = r.url(); meetWhen = when;
        return "Reunião agendada para " + when + " em nome de " + a.name + " (" + about + "). Link da chamada: " + r.url() + " . Envie ao cliente o dia, o horário e este link exatamente como está.";
    }

    private String lead(String name, String interest, String temp, String notes) {
        if (interest == null || interest.isBlank()) return "Falta o interesse do cliente.";
        String tt = List.of("frio", "morno", "quente").contains(temp) ? temp : "morno";
        if (sandbox) { note("Registrou lead (teste)", tt + " · " + cut(interest, 40), null); return "Lead registrado (" + tt + ")."; }
        String[] leadId = new String[1];
        db().tx(() -> {
            Lead l = db().s().leads.values().stream().filter(x -> convId.equals(x.conv)).findFirst().orElseGet(() -> {
                Lead n = new Lead(); n.id = "ld-" + Security.shortId(); n.owner = agent.owner; n.agentId = agent.id; n.conv = convId;
                db().s().leads.put(n.id, n); return n; });
            leadId[0] = l.id;
            l.name = cut(name, 80); l.interest = cut(interest, 300); l.temperature = tt; l.notes = cut(notes, 600); l.at = System.currentTimeMillis();
        });
        note("Registrou lead", tt + " · " + cut(interest, 40), null);
        hook("lead.saved", Map.of("id", leadId[0], "agentId", agent.id, "conversationId", convId, "name", name == null ? "" : name, "interest", cut(interest, 300), "temperature", tt));
        app.notifier.notify(agent.owner, "lead", tt.equals("quente") ? "Lead quente" : "Novo lead", (name == null ? "Cliente" : name) + " · " + cut(interest, 80), convId, tt.equals("quente"));
        return "Lead registrado (" + tt + ").";
    }

    private static final Set<String> KINDS = Set.of("pergunta", "reclamacao", "pedido");
    private String logRequest(String kind, String title, String text) {
        if (title == null || title.isBlank() || text == null || text.isBlank()) return "Falta título ou texto.";
        String k = KINDS.contains(kind) ? kind : "pergunta";
        if (sandbox) { note("Registrou " + k.replace("reclamacao", "reclamação") + " (teste)", cut(title, 40) + " · nada foi salvo", 1); return "Registrado para a equipe."; }
        String key = agent.id + "|" + k + "|" + title.toLowerCase().replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
        boolean[] fresh = {false};
        db().tx(() -> {
            Req r = db().s().requests.values().stream().filter(x -> key.equals(x.key) && x.status.equals("open")).findFirst().orElse(null);
            long now = System.currentTimeMillis();
            if (r != null) { if (!convId.equals(r.conv)) { r.n++; r.conv = convId; } r.updatedAt = now; }
            else {
                r = new Req(); r.id = "rq-" + Security.shortId(); r.owner = agent.owner; r.agentId = agent.id; r.conv = convId; r.kind = k;
                r.title = cut(title, 80); r.text = cut(text, 500); r.key = key; r.createdAt = r.updatedAt = now;
                db().s().requests.put(r.id, r);
                fresh[0] = true;
            }
            Conversation c = db().s().conversations.get(convId);
            if (c != null && c.outcome.equals("andamento")) c.outcome = "registro";
        });
        note("Registrou " + k.replace("reclamacao", "reclamação"), cut(title, 40), 1);
        if (fresh[0]) hook("request.created", Map.of("agentId", agent.id, "conversationId", convId, "kind", k, "title", cut(title, 80), "text", cut(text, 500)));
        if (fresh[0]) app.notifier.notify(agent.owner, "request", k.equals("reclamacao") ? "Nova reclamação" : "Novo registro para a equipe", text.strip().toLowerCase().startsWith(title.strip().toLowerCase()) ? cut(text, 160) : cut(title, 80) + ": " + cut(text, 120), convId, true);
        return "Registrado para a equipe.";
    }

    private String doc(String label, String title, String content) {
        if (title == null || content == null || content.isBlank()) return "Falta título ou conteúdo.";
        if (sandbox) { note("Gerou documento (teste)", cut(title, 40), 1); return label + " gerado. Diga ao cliente que a equipe vai enviá-lo."; }
        db().tx(() -> {
            Doc d = new Doc(); d.id = "dc-" + Security.shortId(); d.owner = agent.owner; d.agentId = agent.id; d.conv = convId;
            d.title = cut(label + ": " + title, 120); d.content = cut(content, 20_000); d.at = System.currentTimeMillis();
            db().s().docs.put(d.id, d);
        });
        note("Gerou documento", cut(title, 40), 1);
        return label + " gerado e guardado. Diga ao cliente que a equipe vai enviá-lo.";
    }

    /** Tokens gastos numa chamada da IA, somados ao consumo do mês da conta. */
    public void usage(long in, long out) { app.budget.record(agent.owner, in, out); }

    private void hook(String event, Map<String, Object> data) { if (sandbox) return; app.hooks.emit(agent.owner, event, data); }

    private Map<String, Object> apptData(Appt a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", a.id); m.put("agentId", a.agentId); m.put("conversationId", a.conv); m.put("name", a.name); m.put("service", a.service);
        m.put("start", Instant.ofEpochMilli(a.start).atZone(zone()).toOffsetDateTime().toString()); m.put("status", a.status); m.put("confirm", a.confirm == null ? "" : a.confirm);
        m.put("kind", a.kind == null ? "atendimento" : a.kind);
        if ("reuniao".equals(a.kind)) { m.put("topic", a.topic == null ? "" : a.topic); m.put("meetUrl", a.meetUrl == null ? "" : a.meetUrl); m.put("phone", a.phone == null ? "" : a.phone); m.put("email", a.email == null ? "" : a.email); }
        return m;
    }

    private String human(String reason) {
        Boolean test = db().tx(() -> {
            Conversation c = db().s().conversations.get(convId);
            if (c == null) return true;
            if (c.channel.equals("teste")) return true;     // no teste do painel a conversa segue com o agente
            c.handoff = true; c.awaitingHuman = true;
            return false;
        });
        note("Chamou atendente", cut(reason == null ? "pedido do cliente" : reason, 40), null);
        if (test) return "Atendente chamado (no teste, a conversa continua com você). Diga ao cliente que uma pessoa vai ajudar.";
        hook("handoff.requested", Map.of("agentId", agent.id, "conversationId", convId, "reason", reason == null ? "" : reason));
        app.notifier.notify(agent.owner, "handoff", "Cliente espera um atendente", cut(reason == null ? "O cliente pediu para falar com uma pessoa." : reason, 140), convId, true);
        return "Atendente chamado. Diga ao cliente que uma pessoa da equipe continua a conversa em breve e pare de responder por conta própria.";
    }

    /** Confirma (ou cancela) o horário que recebeu lembrete. */
    String confirmPending(boolean yes) {
        return db().tx(() -> {
            Appt a = current();
            if (a == null || !"pending".equals(a.confirm)) return null;
            if (yes) {
                a.confirm = "yes";
                if (!sandbox) { Event e = new Event(); e.type = "confirmed"; e.owner = a.owner; e.agentId = a.agentId; e.service = a.service; e.at = System.currentTimeMillis(); e.when = a.start; db().s().events.add(e); }
                note("Confirmou", fmt(a.start, zone()) + " · " + a.service, 1);
                hook("appointment.confirmed", apptData(a));
                if (!sandbox) app.notifier.notify(agent.owner, "appointment", "Presença confirmada", a.name + " · " + fmt(a.start, zone()), a.id, false);
                return "Confirmado";
            }
            return cancel();
        });
    }
}
