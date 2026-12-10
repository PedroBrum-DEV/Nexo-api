package br.com.nexo;

import com.sun.net.httpserver.HttpServer;

import java.net.InetSocketAddress;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static br.com.nexo.TestMain.*;

/** Reuniões por vídeo (link do Meet), agenda e avisos. Usa um Google Agenda falso: nada sai para a internet. Rodar: java -cp out:out-test br.com.nexo.MeetTest */
public class MeetTest {
    static final ZoneId Z = ZoneId.of("America/Sao_Paulo");
    static final List<String[]> google = new CopyOnWriteArrayList<>();     // {método, caminho?consulta, corpo, Authorization}
    static final AtomicInteger postMode = new AtomicInteger();             // 0 = ok, 1 = o Google responde 500
    static final AtomicInteger events = new AtomicInteger();

    static App start(Map<String, String> extra) throws Exception {
        List<String> kv = new ArrayList<>(List.of("PORT", "0", "DATA_FILE", ":memory:", "JWT_SECRET", "segredo-de-teste-com-mais-de-32-caracteres", "PBKDF2_ITERATIONS", "1000",
            "WA_SIM_OPEN_SECONDS", "0", "DISABLE_SCHEDULER", "true", "PUBLIC_URL", "http://localhost"));
        for (var e : extra.entrySet()) { kv.add(e.getKey()); kv.add(e.getValue()); }
        App app = new App(new Config(envOf(kv.toArray(new String[0]))));
        base = "http://localhost:" + app.start();
        return app;
    }

    static String day(int plus) { return LocalDate.now(Z).plusDays(plus).toString(); }
    static String chat(String tok, String ag, String conv, String msg) throws Exception {
        R r = call("POST", "/api/chat", tok, Map.of("tenantId", ag, "conversationId", conv, "message", msg));
        eq("chat \"" + msg + "\"", r.status(), 200);
        return String.join("\n", r.o().get("parts") instanceof List<?> l ? l.stream().map(String::valueOf).toList() : List.of());
    }
    static String agendaAgent(String tok, Map<String, Object> extra) throws Exception {
        Map<String, Object> b = new LinkedHashMap<>(Map.of("name", "Sofia", "area", "agendamento", "company", "Nexo Dev", "prompt", "Somos uma software house. Atendemos de segunda a sexta.", "contact", "dev@nexo.com", "closeHolidays", false,
            "slots", Map.of("days", List.of(0, 1, 2, 3, 4, 5, 6), "start", 8, "end", 17, "step", 30)));
        b.put("meetings", Map.of("enabled", true));      // reuniões vêm desligadas por padrão; aqui o teste liga
        b.putAll(extra);
        R r = call("POST", "/api/agents", tok, b);
        eq("criar agente de agenda " + extra.keySet(), r.status(), 201);
        return (String) r.o().get("id");
    }
    static boolean waitFor(java.util.function.BooleanSupplier c) throws Exception { for (int i = 0; i < 60; i++) { if (c.getAsBoolean()) return true; Thread.sleep(50); } return false; }
    static String[] gcall(String method) { return google.stream().filter(g -> g[0].equals(method) && g[1].startsWith("/cal/")).reduce((a, b) -> b).orElse(null); }

    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        // ---- Google Agenda falso
        HttpServer gs = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        gs.createContext("/", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes());
            String path = ex.getRequestURI().getPath() + (ex.getRequestURI().getRawQuery() == null ? "" : "?" + ex.getRequestURI().getRawQuery());
            google.add(new String[]{ex.getRequestMethod(), path, body, String.valueOf(ex.getRequestHeaders().getFirst("Authorization"))});
            String m = ex.getRequestMethod(), resp; int code = 200;
            if (path.startsWith("/token")) resp = "{\"access_token\":\"tok-1\",\"expires_in\":3599}";
            else if (m.equals("POST")) {
                if (postMode.get() == 1) { code = 500; resp = "{\"error\":\"boom\"}"; }
                else { int n = events.incrementAndGet(); resp = "{\"id\":\"evt-" + n + "\",\"hangoutLink\":\"https://meet.google.com/lnk-" + n + "\"}"; }
            } else if (m.equals("DELETE")) { code = 204; resp = ""; }
            else resp = "{}";
            byte[] b = resp.getBytes();
            ex.getResponseHeaders().add("content-type", "application/json");
            ex.sendResponseHeaders(code, code == 204 ? -1 : b.length); if (code != 204) ex.getResponseBody().write(b); ex.close();
        });
        gs.start();
        String gp = "http://127.0.0.1:" + gs.getAddress().getPort();
        Map<String, String> gEnv = Map.of("GOOGLE_CLIENT_ID", "cid", "GOOGLE_CLIENT_SECRET", "csec", "GOOGLE_REFRESH_TOKEN", "rt-1", "GOOGLE_TOKEN_URL", gp + "/token", "GOOGLE_API_BASE", gp + "/cal");

        // ---- Anthropic falso: 1ª chamada pede schedule_meeting; 2ª responde SEM o link (o servidor tem de garantir que ele chegue)
        List<String> aiBodies = new CopyOnWriteArrayList<>();
        HttpServer ai = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ai.createContext("/v1/messages", ex -> {
            String req = new String(ex.getRequestBody().readAllBytes());
            aiBodies.add(req);
            String resp = req.contains("tool_result")
                ? "{\"usage\":{\"input_tokens\":10,\"output_tokens\":10},\"stop_reason\":\"end_turn\",\"content\":[{\"type\":\"text\",\"text\":\"Pronto, Carla! Marquei a nossa conversa. Qualquer coisa me chama por aqui.\"}]}"
                : "{\"usage\":{\"input_tokens\":10,\"output_tokens\":10},\"stop_reason\":\"tool_use\",\"content\":[{\"type\":\"tool_use\",\"id\":\"tu_9\",\"name\":\"schedule_meeting\",\"input\":{\"date\":\"" + day(1) + "\",\"time\":\"14:00\",\"name\":\"Carla Dias\",\"topic\":\"Integração da API\",\"email\":\"carla@exemplo.com\"}}]}";
            byte[] b = resp.getBytes();
            ex.getResponseHeaders().add("content-type", "application/json");
            ex.sendResponseHeaders(200, b.length); ex.getResponseBody().write(b); ex.close();
        });
        ai.start();

        App app = start(gEnv);
        try {
            System.out.println("reunião com link do Meet (IA por regras)");
            String tokA = (String) call("POST", "/api/auth/register", null, reg(cpf(21), "dev@exemplo.com", "senha1234")).o().get("token");
            String tokB = (String) call("POST", "/api/auth/register", null, reg(cpf(22), "outra@exemplo.com", "senha1234")).o().get("token");
            String ag = agendaAgent(tokA, Map.of());
            String r1 = chat(tokA, ag, "r1", "Quero marcar uma reunião com o time de desenvolvimento");
            check("oferece horários", r1.contains("Qual prefere"));
            String r2 = chat(tokA, ag, "r1", "amanhã às 10:00");
            check("responde com o link do Meet", r2.contains("https://meet.google.com/lnk-1"));
            check("diz o horário", r2.contains("10:00"));

            R ag1 = call("GET", "/api/appointments", tokA, null);
            eq("agenda: status", ag1.status(), 200);
            List<Object> items = (List<Object>) ag1.o().get("items");
            eq("agenda: 1 reunião", items.size(), 1);
            Map<String, Object> it = (Map<String, Object>) items.get(0);
            eq("tipo reunião", it.get("kind"), "reuniao");
            eq("link na agenda", it.get("meetUrl"), "https://meet.google.com/lnk-1");
            eq("agente na agenda", it.get("agentName"), "Sofia");
            eq("duração = horário do agente", ((Number) it.get("durationMin")).intValue(), 30);
            long want = LocalDate.now(Z).plusDays(1).atTime(10, 0).atZone(Z).toInstant().toEpochMilli();
            eq("dia e horário certos", ((Number) it.get("start")).longValue(), want);
            check("liga à conversa", it.get("conversationId") != null);
            eq("sem pendência de link", ((Number) ag1.o().get("withoutLink")).intValue(), 0);
            eq("filtro atendimento esvazia", ((List<Object>) call("GET", "/api/appointments?kind=atendimento", tokA, null).o().get("items")).size(), 0);
            eq("filtro reunião mantém", ((List<Object>) call("GET", "/api/appointments?kind=reuniao", tokA, null).o().get("items")).size(), 1);
            eq("status inválido", call("GET", "/api/appointments?status=x", tokA, null).status(), 400);
            eq("data inválida", call("GET", "/api/appointments?from=ontem", tokA, null).status(), 400);
            eq("sem token", call("GET", "/api/appointments", null, null).status(), 401);
            eq("outra conta não vê a agenda", ((List<Object>) call("GET", "/api/appointments", tokB, null).o().get("items")).size(), 0);

            String[] post = gcall("POST");
            check("Google: pediu o Meet", post != null && post[2].contains("hangoutsMeet") && post[1].contains("conferenceDataVersion=1"));
            check("Google: com a conta autorizada", post != null && post[3].equals("Bearer tok-1"));
            check("Google: horário e fuso", post != null && post[2].contains("America/Sao_Paulo") && post[2].contains("T10:00:00"));
            check("Google: sem e-mail não convida ninguém", post != null && !post[2].contains("attendees") && post[1].contains("sendUpdates=none"));

            R nt = call("GET", "/api/notifications", tokA, null);
            check("aviso de reunião nova, não lido", ((Number) nt.o().get("unread")).intValue() >= 1 && Json.write(nt.json()).contains("Nova reunião agendada"));
            call("POST", "/api/notifications/read", tokA, null);
            eq("avisos lidos", ((Number) call("GET", "/api/notifications", tokA, null).o().get("unread")).intValue(), 0);

            String icsUrl = (String) call("GET", "/api/calendar/ics-link", tokA, null).o().get("url");
            var ics = raw(icsUrl.substring("http://localhost".length()), null);
            check("ICS traz o link da chamada", ics.body().contains("LOCATION:https://meet.google.com/lnk-1") && ics.body().contains("URL:https://meet.google.com/lnk-1"));
            check("ICS: duração de 30 min", ics.body().contains("T130000Z") && ics.body().contains("T133000Z"));

            String dup = chat(tokA, ag, "r2", "quero uma reunião amanhã às 10:00");
            check("não marca por cima", dup.contains("livre") && !dup.contains("meet.google.com"));
            eq("continua 1 na agenda", ((List<Object>) call("GET", "/api/appointments", tokA, null).o().get("items")).size(), 1);

            System.out.println("remarcar e cancelar mexem no evento do Google");
            String rs = chat(tokA, ag, "r1", "quero remarcar a reunião para depois de amanhã às 11:00");
            check("remarcou e repetiu o link", rs.contains("https://meet.google.com/lnk-1"));
            long want2 = LocalDate.now(Z).plusDays(2).atTime(11, 0).atZone(Z).toInstant().toEpochMilli();
            Map<String, Object> moved = (Map<String, Object>) ((List<Object>) call("GET", "/api/appointments?to=" + day(3), tokA, null).o().get("items")).get(0);
            eq("agenda com o novo horário", ((Number) moved.get("start")).longValue(), want2);
            check("Google recebeu o PATCH", waitFor(() -> google.stream().anyMatch(g -> g[0].equals("PATCH") && g[1].startsWith("/cal/calendars/primary/events/evt-1") && g[2].contains("T11:00:00"))));
            chat(tokA, ag, "r1", "quero cancelar");
            check("Google recebeu o DELETE", waitFor(() -> google.stream().anyMatch(g -> g[0].equals("DELETE") && g[1].startsWith("/cal/calendars/primary/events/evt-1"))));
            eq("agenda sem a reunião cancelada", ((List<Object>) call("GET", "/api/appointments?to=" + day(3), tokA, null).o().get("items")).size(), 0);
            eq("cancelada aparece em status=cancelled", ((List<Object>) call("GET", "/api/appointments?status=cancelled&to=" + day(3), tokA, null).o().get("items")).size(), 1);
            check("o token do Google foi reaproveitado", google.stream().filter(g -> g[1].startsWith("/token")).count() == 1);

            System.out.println("WhatsApp: telefone, lembrete com link");
            call("POST", "/api/agents/" + ag + "/connect", tokA, null);
            call("GET", "/api/agents/" + ag + "/connection", tokA, null);
            eq("ativar", call("POST", "/api/agents/" + ag + "/status", tokA, Map.of("status", "active")).status(), 200);
            R sim = call("POST", "/api/agents/" + ag + "/simulate-incoming", tokA, Map.of("from", "5511999990000", "name", "João Pereira", "text", "oi, queria uma reunião com o time amanhã às 15:00"));
            eq("mensagem pelo WhatsApp", sim.status(), 200);
            check("o cliente recebeu o link", Json.write(sim.json()).contains("https://meet.google.com/lnk-2"));
            Map<String, Object> wa = (Map<String, Object>) ((List<Object>) call("GET", "/api/appointments", tokA, null).o().get("items")).get(0);
            eq("telefone do cliente na agenda", wa.get("phone"), "5511999990000");
            eq("nome do cliente", wa.get("name"), "João Pereira");
            long start = ((Number) wa.get("start")).longValue();
            eq("lembrete enviado", app.scheduler.reminders(start - 2 * 3_600_000L), 1);
            check("lembrete leva o link", Json.write(call("GET", "/api/conversations/" + wa.get("conversationId"), tokA, null).json()).contains("Link da chamada: https://meet.google.com/lnk-2"));

            System.out.println("configuração do agente");
            eq("função muito longa é recusada", call("PUT", "/api/agents/" + ag, tokA, Map.of("role", "x".repeat(61))).status(), 400);
            eq("função salva", ((Map<String, Object>) call("PUT", "/api/agents/" + ag, tokA, Map.of("role", "Atendente de suporte")).o().get("settings")).get("role"), "Atendente de suporte");
            String agB = agendaAgent(tokB, Map.of("meetings", Map.of("enabled", true, "link", "https://meet.example.com/sala-do-time")));
            Map<String, Object> st = (Map<String, Object>) call("GET", "/api/agents", tokB, null).l().stream().map(o -> (Map<String, Object>) o).filter(m -> agB.equals(m.get("id"))).findFirst().get().get("settings");
            eq("sala fixa guardada", ((Map<String, Object>) st.get("meetings")).get("link"), "https://meet.example.com/sala-do-time");
            eq("link http é recusado", call("PUT", "/api/agents/" + agB, tokB, Map.of("meetings", Map.of("link", "http://x.com/a"))).status(), 400);
            eq("link com espaço é recusado", call("PUT", "/api/agents/" + agB, tokB, Map.of("meetings", Map.of("link", "https://x.com/a b"))).status(), 400);
            eq("enabled precisa ser booleano", call("PUT", "/api/agents/" + agB, tokB, Map.of("meetings", Map.of("enabled", "sim"))).status(), 400);

            System.out.println("Google fora do ar: cai na sala fixa");
            postMode.set(1);
            String fb = chat(tokB, agB, "f1", "quero uma reunião amanhã às 09:00");
            check("usou a sala fixa", fb.contains("https://meet.example.com/sala-do-time"));
            Map<String, Object> fi = (Map<String, Object>) ((List<Object>) call("GET", "/api/appointments", tokB, null).o().get("items")).get(0);
            eq("link fixo na agenda", fi.get("meetUrl"), "https://meet.example.com/sala-do-time");
            postMode.set(0);

            System.out.println("reuniões desligadas");
            eq("desligar", call("PUT", "/api/agents/" + agB, tokB, Map.of("meetings", Map.of("enabled", false))).status(), 200);
            Tools off = new Tools(app, app.db.read(() -> app.db.s().agents.get(agB)), "x");
            check("sem a ferramenta quando desligado", off.defs().stream().noneMatch(d -> "schedule_meeting".equals(d.get("name"))));
            check("e a execução é recusada", off.run("schedule_meeting", Map.of("date", day(3), "time", "10:00", "name", "A")).contains("indisponível"));

            System.out.println("e-mail do convite");
            Tools on = new Tools(app, app.db.read(() -> app.db.s().agents.get(ag)), "y");
            check("e-mail inválido é recusado", on.run("schedule_meeting", Map.of("date", day(3), "time", "10:00", "name", "A", "email", "isso-nao-e-email")).contains("e-mail"));
            check("sem nome é recusado", on.run("schedule_meeting", Map.of("date", day(3), "time", "10:00")).contains("nome"));
        } finally { app.stop(); }

        System.out.println("sem Google e sem sala fixa: nunca inventa link");
        App app2 = start(Map.of());
        try {
            String t = (String) call("POST", "/api/auth/register", null, reg(cpf(23), "c@exemplo.com", "senha1234")).o().get("token");
            String a = agendaAgent(t, Map.of());
            String rr = chat(t, a, "s1", "quero uma reunião amanhã às 09:00");
            check("promete o link para antes do horário", rr.contains("antes do horário") && !rr.contains("http"));
            R ag2 = call("GET", "/api/appointments", t, null);
            eq("reunião marcada mesmo assim", ((List<Object>) ag2.o().get("items")).size(), 1);
            eq("avisa que falta link", ((Number) ag2.o().get("withoutLink")).intValue(), 1);
            check("dono é avisado para mandar o link", Json.write(call("GET", "/api/notifications", t, null).json()).contains("Reunião sem link"));
        } finally { app2.stop(); }

        System.out.println("IA de verdade: o link chega mesmo se o modelo esquecer");
        google.clear(); events.set(10);
        App app3 = start(merge(gEnv, Map.of("ANTHROPIC_API_KEY", "sk-teste", "ANTHROPIC_BASE_URL", "http://127.0.0.1:" + ai.getAddress().getPort())));
        try {
            String t = (String) call("POST", "/api/auth/register", null, reg(cpf(24), "d@exemplo.com", "senha1234")).o().get("token");
            String a = agendaAgent(t, Map.of("role", "Consultora de atendimento"));
            String out = chat(t, a, "ia1", "Oi, preciso falar com o time de desenvolvimento sobre a API");
            check("modelo não citou o link, mas o servidor mandou", out.contains("Segue o link da reunião") && out.contains("https://meet.google.com/lnk-11"));
            String[] post = gcall("POST");
            check("convite por e-mail pedido ao Google", post != null && post[1].contains("sendUpdates=all") && post[2].contains("carla@exemplo.com"));
            check("assunto no evento", post != null && post[2].contains("Integração da API"));
            String first = aiBodies.get(0);
            check("a ferramenta de reunião foi oferecida ao modelo", first.contains("schedule_meeting"));
            check("o prompt manda ser humano no tom", first.contains("Converse como alguém atencioso"));
            check("o prompt manda dizer a verdade se perguntarem se é robô", first.contains("Nunca afirme ser uma pessoa de verdade"));
            check("o prompt manda dizer nome e função se perguntarem se é pessoa", first.contains("você é Sofia, Consultora de atendimento, assistente virtual da empresa"));
            check("a função entra na apresentação do agente", first.contains("Você é Sofia, Consultora de atendimento (assistente virtual)"));
            check("o prompt proíbe link inventado", first.contains("Nunca escreva um link que não tenha vindo da ferramenta"));
        } finally { app3.stop(); }

        System.out.println("links de Meet inventados");
        String real = "https://meet.google.com/real-123";
        check("troca link inventado pelo real", Chat.fixMeetLinks("entra em https://meet.google.com/abc-fake-xyz agora", real, "").equals("entra em " + real + " agora"));
        check("sem link real, tira o inventado", Chat.fixMeetLinks("entra em https://meet.google.com/abc-fake-xyz", null, "").contains("antes do horário"));
        check("mantém o real", Chat.fixMeetLinks("link: " + real, real, "").equals("link: " + real));
        check("mantém link que o dono escreveu nas instruções", Chat.fixMeetLinks("link: https://meet.google.com/sala-fixa", null, "Use https://meet.google.com/sala-fixa").equals("link: https://meet.google.com/sala-fixa"));

        gs.stop(0); ai.stop(0);
        System.out.println(TestMain.pass + " ok, " + TestMain.fail + " falhas");
        System.exit(TestMain.fail == 0 ? 0 : 1);
    }

    static Map<String, String> merge(Map<String, String> a, Map<String, String> b) { Map<String, String> m = new HashMap<>(a); m.putAll(b); return m; }
}
