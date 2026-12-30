package br.com.nexo;

import com.sun.net.httpserver.HttpServer;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/** Testes ponta a ponta sem biblioteca: sobe o servidor de verdade e conversa por HTTP. Rodar: java -cp out:out-test br.com.nexo.TestMain */
public class TestMain {
    static int pass, fail;
    static HttpClient http = HttpClient.newHttpClient();
    static String base;

    record R(int status, Map<String, Object> obj, Object json) {
        @SuppressWarnings("unchecked") Map<String, Object> o() { return (Map<String, Object>) json; }
        @SuppressWarnings("unchecked") List<Object> l() { return (List<Object>) json; }
    }

    /** O teste do painel roda em sandbox: aqui os testes pedem efeito real e confirmam as propostas de horário ("sim"), como um cliente faria. */
    @SuppressWarnings("unchecked")
    static R call(String method, String path, String token, Object body, String... headers) throws Exception {
        if ("/api/chat".equals(path) && body instanceof Map<?, ?> m && !m.containsKey("sandbox")) {
            Map<String, Object> b2 = new LinkedHashMap<>((Map<String, Object>) m); b2.put("sandbox", false);
            R r = call0(method, path, token, b2, headers);
            if (r.status == 200 && String.valueOf(r.o().get("parts")).contains("É só responder sim")) { b2.put("message", "sim"); return call0(method, path, token, b2, headers); }
            return r;
        }
        if (path.endsWith("/simulate-incoming") && body instanceof Map<?, ?> m && m.get("text") instanceof String) {
            R r = call0(method, path, token, body, headers);
            if (r.status == 200 && String.valueOf(r.o().get("parts")).contains("É só responder sim")) {
                Map<String, Object> b2 = new LinkedHashMap<>((Map<String, Object>) m); b2.put("text", "sim");
                return call0(method, path, token, b2, headers);
            }
            return r;
        }
        return call0(method, path, token, body, headers);
    }

    static R call0(String method, String path, String token, Object body, String... headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).header("Content-Type", "application/json");
        if (token != null) b.header("Authorization", "Bearer " + token);
        for (int i = 0; i + 1 < headers.length; i += 2) b.header(headers[i], headers[i + 1]);
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body instanceof String s ? s : Json.write(body)));
        HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        Object j = r.body().isBlank() ? null : Json.parse(r.body());
        return new R(r.statusCode(), null, j);
    }

    static HttpResponse<String> raw(String path, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path));
        if (token != null) b.header("Authorization", "Bearer " + token);
        return http.send(b.GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    static Map<String, String> envOf(String... kv) { Map<String, String> m = new HashMap<>(); m.put("DEFAULT_PLAN", "empresa"); for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]); m.putIfAbsent("SIGNUP_PLAN", m.get("DEFAULT_PLAN")); return m; }

    /** Cria conta, agente de suporte já conectado e ativo no servidor atual; devolve { token, agentId }. */
    static String[] quickAgent(String email, int seed) throws Exception {
        String t = (String) call("POST", "/api/auth/register", null, reg(cpf(seed), email, "senha1234")).o().get("token");
        String ag = (String) call("POST", "/api/agents", t, Map.of("name", "Lia", "area", "suporte", "prompt", "Horário 8h às 18h.", "contact", "suporte@x.com")).o().get("id");
        call("POST", "/api/agents/" + ag + "/connect", t, null);
        call("GET", "/api/agents/" + ag + "/connection", t, null);
        eq("agente ativo", call("POST", "/api/agents/" + ag + "/status", t, Map.of("status", "active")).status, 200);
        return new String[]{t, ag};
    }

    static int calls0(AtomicReference<String> r) { return System.identityHashCode(r.get()); }

    static void check(String name, boolean ok) { if (ok) pass++; else { fail++; System.out.println("  FALHOU: " + name); } }
    static void eq(String name, Object got, Object want) { boolean ok = Objects.equals(got, want); if (!ok) System.out.println("  esperava " + want + " mas veio " + got); check(name, ok); }

    // CPFs válidos gerados para teste
    static String cpf(int seed) {
        int[] d = new int[11];
        long x = seed * 2654435761L + 12345;
        for (int i = 0; i < 9; i++) { x = x * 6364136223846793005L + 1442695040888963407L; d[i] = (int) ((x >>> 33) % 10); }
        for (int n = 9; n < 11; n++) { int t = 0; for (int i = 0; i < n; i++) t += d[i] * (n + 1 - i); int r = (t * 10) % 11; d[n] = r == 10 ? 0 : r; }
        StringBuilder sb = new StringBuilder(); for (int dg : d) sb.append(dg); return sb.toString();
    }

    static Map<String, Object> reg(String doc, String email, String pw) {
        return new LinkedHashMap<>(Map.of("type", "cpf", "document", doc, "name", "Maria Souza", "email", email, "birthDate", "1990-05-10", "password", pw));
    }

    static String login(String doc, String pw) throws Exception {
        R r = call("POST", "/api/auth/login", null, Map.of("document", doc, "password", pw));
        eq("login " + doc, r.status, 200);
        return (String) r.o().get("token");
    }

    public static void main(String[] a) throws Exception {
        // IA falsa (Anthropic) para provar o laço de ferramentas
        AtomicReference<String> lastBody = new AtomicReference<>();
        int[] calls = {0};
        HttpServer fake = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        fake.createContext("/v1/messages", ex -> {
            String req = new String(ex.getRequestBody().readAllBytes());
            lastBody.set(req);
            String resp;
            if (calls[0]++ % 2 == 0) resp = "{\"usage\":{\"input_tokens\":30,\"output_tokens\":10},\"stop_reason\":\"tool_use\",\"content\":[{\"type\":\"text\",\"text\":\"vou ver\"},{\"type\":\"tool_use\",\"id\":\"tu_1\",\"name\":\"log_request\",\"input\":{\"kind\":\"pergunta\",\"title\":\"Aceita cartão corporativo\",\"text\":\"Aceitam cartão corporativo?\"}}]}";
            else resp = "{\"usage\":{\"input_tokens\":30,\"output_tokens\":10},\"stop_reason\":\"end_turn\",\"content\":[{\"type\":\"text\",\"text\":\"Essa eu não sei te dizer por aqui.\\n\\nA recepção confirma.\"}]}";
            byte[] b = resp.getBytes();
            ex.getResponseHeaders().add("content-type", "application/json");
            ex.sendResponseHeaders(200, b.length); ex.getResponseBody().write(b); ex.close();
        });
        fake.start();
        List<String> pushes = new java.util.concurrent.CopyOnWriteArrayList<>();
        HttpServer expo = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        expo.createContext("/push", ex -> {
            pushes.add(new String(ex.getRequestBody().readAllBytes()));
            byte[] b = "{\"data\":[{\"status\":\"ok\"}]}".getBytes();
            ex.sendResponseHeaders(200, b.length); ex.getResponseBody().write(b); ex.close();
        });
        expo.start();
        List<String> sttBodies = new java.util.concurrent.CopyOnWriteArrayList<>();
        HttpServer stt = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stt.createContext("/stt", ex -> {
            sttBodies.add(new String(ex.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.ISO_8859_1) + "|auth=" + ex.getRequestHeaders().getFirst("Authorization"));
            byte[] b = "{\"text\":\"quero marcar uma consulta\"}".getBytes();
            ex.sendResponseHeaders(200, b.length); ex.getResponseBody().write(b); ex.close();
        });
        stt.start();
        List<String[]> hookHits = new java.util.concurrent.CopyOnWriteArrayList<>();
        HttpServer crm = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        crm.createContext("/", ex -> {
            hookHits.add(new String[]{ex.getRequestURI().getPath(), new String(ex.getRequestBody().readAllBytes()), String.valueOf(ex.getRequestHeaders().getFirst("X-Nexo-Signature")), String.valueOf(ex.getRequestHeaders().getFirst("X-Nexo-Event"))});
            int code = ex.getRequestURI().getPath().equals("/fail") ? 500 : 200;
            ex.sendResponseHeaders(code, -1); ex.close();
        });
        crm.start();

        Map<String, String> env = envOf("PORT", "0", "DATA_FILE", ":memory:", "JWT_SECRET", "segredo-de-teste-com-mais-de-32-caracteres", "PBKDF2_ITERATIONS", "1000", "WA_SIM_OPEN_SECONDS", "0", "PUBLIC_URL", "http://localhost", "DISABLE_SCHEDULER", "true", "TRANSCRIBE_URL", "http://127.0.0.1:" + stt.getAddress().getPort() + "/stt", "TRANSCRIBE_KEY", "k-teste", "ALLOW_PRIVATE_WEBHOOKS", "true", "HOOK_RETRY_MS", "30", "EXPO_PUSH_URL", "http://127.0.0.1:" + expo.getAddress().getPort() + "/push");
        App app = new App(new Config(env));
        int port = app.start();
        base = "http://localhost:" + port;
        try {
            suite(app, fake.getAddress().getPort(), lastBody, pushes, sttBodies, hookHits, crm.getAddress().getPort());
        } finally { app.stop(); fake.stop(0); expo.stop(0); stt.stop(0); crm.stop(0); }
        System.out.println(pass + " ok, " + fail + " falhas");
        System.exit(fail == 0 ? 0 : 1);
    }

    @SuppressWarnings("unchecked")
    static void suite(App app, int fakePort, AtomicReference<String> lastBody, List<String> pushes, List<String> sttBodies, List<String[]> hookHits, int crmPort) throws Exception {
        System.out.println("conta");
        String docA = cpf(1), docB = cpf(2);
        eq("cpf A válido", Validators.isCPF(docA), true);
        eq("registro sem e-mail", call("POST", "/api/auth/register", null, new LinkedHashMap<>(Map.of("type", "cpf", "document", docA, "name", "Maria Souza", "birthDate", "1990-05-10", "password", "senha1234"))).status, 400);
        eq("menor de idade", call("POST", "/api/auth/register", null, new LinkedHashMap<>(Map.of("type", "cpf", "document", docA, "name", "Maria Souza", "email", "m@x.com", "birthDate", LocalDate.now().minusYears(10).toString(), "password", "senha1234"))).status, 400);
        eq("senha fraca", call("POST", "/api/auth/register", null, reg(docA, "m@x.com", "abcdefgh")).status, 400);
        R ra = call("POST", "/api/auth/register", null, reg(docA, "maria@exemplo.com", "senha1234"));
        eq("registro A", ra.status, 201);
        String tokA = (String) ra.o().get("token");
        check("hash não vaza", !Json.write(ra.json).contains("pbkdf2"));
        eq("documento repetido", call("POST", "/api/auth/register", null, reg(docA, "outra@exemplo.com", "senha1234")).status, 409);
        eq("e-mail repetido", call("POST", "/api/auth/register", null, reg(docB, "MARIA@exemplo.com", "senha1234")).status, 409);
        R rb = call("POST", "/api/auth/register", null, reg(docB, "joao@exemplo.com", "senha1234"));
        eq("registro B", rb.status, 201);
        String tokB = (String) rb.o().get("token");
        eq("sem token", call("GET", "/api/me", null, null).status, 401);
        eq("token adulterado", call("GET", "/api/me", tokA + "x", null).status, 401);
        eq("/api/me", call("GET", "/api/me", tokA, null).o().get("email"), "maria@exemplo.com");
        eq("login errado", call("POST", "/api/auth/login", null, Map.of("document", docA, "password", "errada123")).status, 401);
        eq("login inexistente", call("POST", "/api/auth/login", null, Map.of("document", cpf(9), "password", "errada123")).status, 401);

        System.out.println("bloqueio por conta");
        String docL = cpf(3);
        call("POST", "/api/auth/register", null, reg(docL, "lock@exemplo.com", "senha1234"));
        for (int i = 0; i < 5; i++) call("POST", "/api/auth/login", null, Map.of("document", docL, "password", "errada123"));
        eq("conta bloqueada mesmo com a senha certa", call("POST", "/api/auth/login", null, Map.of("document", docL, "password", "senha1234")).status, 429);

        System.out.println("senha, sessões, recuperação");
        eq("trocar senha com atual errada = 403", call("PUT", "/api/auth/password", tokA, Map.of("currentPassword", "x", "newPassword", "novasenha1")).status, 403);
        String tok2 = login(docA, "senha1234");
        eq("sessões listadas", call("GET", "/api/auth/sessions", tokA, null).l().size(), 2);
        eq("troca de senha", call("PUT", "/api/auth/password", tokA, Map.of("currentPassword", "senha1234", "newPassword", "novasenha1")).status, 204);
        eq("outra sessão caiu", call("GET", "/api/me", tok2, null).status, 401);
        eq("sessão atual segue", call("GET", "/api/me", tokA, null).status, 200);
        check("e-mail de aviso enviado", app.mailer.outbox.stream().anyMatch(m -> m.subject().contains("alterada") && m.to().equals("maria@exemplo.com")));
        eq("forgot conta inexistente igual", call("POST", "/api/auth/forgot", null, Map.of("email", "ninguem@exemplo.com")).status, 200);
        eq("forgot conta existente", call("POST", "/api/auth/forgot", null, Map.of("email", "maria@exemplo.com")).status, 200);
        String code = app.mailer.outbox.stream().filter(m -> m.to().equals("maria@exemplo.com") && m.subject().contains("código")).reduce((x, y) -> y).get().subject().substring(0, 6);
        eq("código errado", call("POST", "/api/auth/forgot/verify", null, Map.of("email", "maria@exemplo.com", "code", "000000")).status, 400);
        R vr = call("POST", "/api/auth/forgot/verify", null, Map.of("email", "maria@exemplo.com", "code", code));
        eq("código certo", vr.status, 200);
        String rt = (String) vr.o().get("resetToken");
        eq("reset fraco", call("POST", "/api/auth/reset", null, Map.of("resetToken", rt, "newPassword", "abc")).status, 400);
        eq("reset", call("POST", "/api/auth/reset", null, Map.of("resetToken", rt, "newPassword", "terceira123")).status, 204);
        eq("token de reset é de uso único", call("POST", "/api/auth/reset", null, Map.of("resetToken", rt, "newPassword", "quarta1234")).status, 400);
        eq("reset derrubou sessões", call("GET", "/api/me", tokA, null).status, 401);
        tokA = login(docA, "terceira123");

        System.out.println("avatar e onboarding");
        eq("avatar inválido", call("PUT", "/api/auth/avatar", tokA, Map.of("kind", "photo", "uri", "javascript:alert(1)")).status, 400);
        eq("avatar preset", call("PUT", "/api/auth/avatar", tokA, Map.of("kind", "preset", "id", "coral")).status, 200);
        eq("avatar em /me", ((Map<String, Object>) call("GET", "/api/me", tokA, null).o().get("avatar")).get("id"), "coral");
        eq("onboarding", call("PUT", "/api/me/onboarding", tokA, Map.of("dismissed", true)).status, 200);
        eq("onboarding lido", call("GET", "/api/me/onboarding", tokA, null).o().get("dismissed"), true);

        System.out.println("agentes");
        eq("áreas públicas", call("GET", "/api/areas", null, null).status, 200);
        Map<String, Object> body = new LinkedHashMap<>(Map.of("name", "Sofia", "area", "agendamento", "company", "Clínica Vida Plena", "prompt", "Atendemos de segunda a sexta. Consulta dermatologia particular R$ 300.", "contact", "Recepção (11) 0000-1000", "closeHolidays", false));
        eq("agendamento sem horários", call("POST", "/api/agents", tokA, body).status, 400);
        body.put("slots", Map.of("days", List.of(0, 1, 2, 3, 4, 5, 6), "start", 8, "end", 17, "step", 30));
        R cr = call("POST", "/api/agents", tokA, body);
        eq("criar agente", cr.status, 201);
        String agA = (String) cr.o().get("id");
        eq("área inválida", call("POST", "/api/agents", tokA, new LinkedHashMap<>(Map.of("name", "X", "area", "inexistente", "prompt", "p"))).status, 400);
        eq("lista só os meus", call("GET", "/api/agents", tokA, null).l().size(), 1);
        eq("B não vê agentes de A", call("GET", "/api/agents", tokB, null).l().size(), 0);
        eq("B não edita agente de A", call("PUT", "/api/agents/" + agA, tokB, Map.of("name", "Hack")).status, 404);
        eq("B não apaga agente de A", call("DELETE", "/api/agents/" + agA, tokB, null).status, 404);
        eq("B não conecta agente de A", call("POST", "/api/agents/" + agA + "/connect", tokB, null).status, 404);
        eq("B não conversa com agente de A", call("POST", "/api/chat", tokB, Map.of("tenantId", agA, "conversationId", "x", "message", "oi")).status, 404);
        eq("B não vê conversas de A", call("GET", "/api/agents/" + agA + "/conversations", tokB, null).status, 404);
        eq("não ativa sem WhatsApp", call("POST", "/api/agents/" + agA + "/status", tokA, Map.of("status", "active")).status, 409);
        R up = call("PUT", "/api/agents/" + agA, tokA, Map.of("prompt", "Novo texto. Aceitamos Pix.", "note", "Adicionei Pix"));
        eq("editar", up.status, 200);
        List<Object> vs = call("GET", "/api/agents/" + agA + "/versions", tokA, null).l();
        eq("duas versões", vs.size(), 2);
        eq("nota da versão", ((Map<String, Object>) vs.get(0)).get("note"), "Adicionei Pix");
        String firstVer = (String) ((Map<String, Object>) vs.get(1)).get("id");
        eq("restaurar versão", call("POST", "/api/agents/" + agA + "/versions/" + firstVer + "/restore", tokA, null).o().get("prompt"), body.get("prompt"));
        eq("números ignorados", call("PUT", "/api/agents/" + agA, tokA, Map.of("ignoreNumbers", List.of("+55 (11) 98888-7777"))).status, 200);

        System.out.println("whatsapp");
        R cn = call("POST", "/api/agents/" + agA + "/connect", tokA, null);
        eq("connect", cn.status, 200);
        check("QR é imagem", String.valueOf(cn.o().get("qr")).startsWith("data:image/"));
        R cs = call("GET", "/api/agents/" + agA + "/connection", tokA, null);
        eq("conexão abriu", cs.o().get("state"), "open");
        check("telefone presente", cs.o().get("phone") != null);
        eq("ativar", call("POST", "/api/agents/" + agA + "/status", tokA, Map.of("status", "active")).o().get("status"), "active");

        System.out.println("conversa (regras simples)");
        LocalDate nextMon = LocalDate.now(ZoneId.of("America/Sao_Paulo")).plusDays(1);
        R c1 = call("POST", "/api/chat", tokA, Map.of("tenantId", agA, "conversationId", "t1", "message", "Oi, queria marcar uma consulta para " + String.format("%02d/%02d", nextMon.getDayOfMonth(), nextMon.getMonthValue())));
        eq("chat", c1.status, 200);
        check("oferece horários", String.valueOf(c1.o().get("parts")).contains("08:00"));
        R c2 = call("POST", "/api/chat", tokA, Map.of("tenantId", agA, "conversationId", "t1", "message", "10h30 está ótimo"));
        check("agendou: " + c2.json, String.valueOf(c2.o().get("parts")).contains("Agendado"));
        R c3 = call("POST", "/api/chat", tokA, Map.of("tenantId", agA, "conversationId", "t2", "message", "quero marcar " + String.format("%02d/%02d", nextMon.getDayOfMonth(), nextMon.getMonthValue()) + " às 10:30"));
        check("horário ocupado não duplica", !String.valueOf(c3.o().get("parts")).contains("Agendado"));
        R c4 = call("POST", "/api/chat", tokA, Map.of("tenantId", agA, "conversationId", "t1", "message", "quero remarcar para " + String.format("%02d/%02d", nextMon.getDayOfMonth(), nextMon.getMonthValue()) + " às 14:00"));
        check("remarcou: " + c4.json, String.valueOf(c4.o().get("parts")).contains("Remarcado"));
        eq("cancelar", call("POST", "/api/chat", tokA, Map.of("tenantId", agA, "conversationId", "t1", "message", "pode cancelar")).status, 200);
        eq("mensagem vazia", call("POST", "/api/chat", tokA, Map.of("tenantId", agA, "conversationId", "t1", "message", " ")).status, 400);

        System.out.println("webhook e mensagens do WhatsApp");
        Models.Agent raw = app.db.read(() -> app.db.s().agents.get(agA));
        String hook = "/webhook/whatsapp/" + agA;
        String evt = Json.write(Map.of("event", "messages.upsert", "data", Map.of("key", Map.of("remoteJid", "5511977776666@s.whatsapp.net", "fromMe", false, "id", "MSG1"), "pushName", "Ana Paula", "message", Map.of("conversation", "Vocês aceitam cartão corporativo?"))));
        eq("webhook sem segredo = 404", call("POST", hook, null, evt).status, 404);
        eq("webhook segredo errado = 404", call("POST", hook, null, evt, "x-webhook-secret", "errado").status, 404);
        eq("webhook ok", call("POST", hook, null, evt, "x-webhook-secret", raw.webhookSecret).status, 200);
        Thread.sleep(600);
        List<Object> convs = call("GET", "/api/agents/" + agA + "/conversations", tokA, null).l();
        eq("conversa do WhatsApp aparece (teste fica de fora)", convs.size(), 1);
        eq("nome do contato", ((Map<String, Object>) convs.get(0)).get("name"), "Ana Paula");
        Map<String, Object> det = call("GET", "/api/conversations/" + ((Map<String, Object>) convs.get(0)).get("id"), tokA, null).o();
        check("mensagens gravadas", ((List<Object>) det.get("msgs")).size() >= 2);
        eq("B não lê a conversa de A", call("GET", "/api/conversations/" + det.get("id"), tokB, null).status, 404);
        call("POST", hook, null, evt, "x-webhook-secret", raw.webhookSecret);
        Thread.sleep(300);
        eq("mensagem repetida é ignorada", ((List<Object>) call("GET", "/api/conversations/" + det.get("id"), tokA, null).o().get("msgs")).size(), ((List<Object>) det.get("msgs")).size());
        Whatsapp.Simulated sim = (Whatsapp.Simulated) app.wa;
        check("resposta saiu pelo WhatsApp", sim.outbox.stream().anyMatch(s -> s.to().equals("5511977776666")));
        String grp = Json.write(Map.of("event", "messages.upsert", "data", Map.of("key", Map.of("remoteJid", "1203@g.us", "fromMe", false, "id", "G1"), "message", Map.of("conversation", "oi grupo"))));
        int before = sim.outbox.size();
        call("POST", hook, null, grp, "x-webhook-secret", raw.webhookSecret); Thread.sleep(200);
        eq("grupo ignorado", sim.outbox.size(), before);
        String ign = Json.write(Map.of("event", "messages.upsert", "data", Map.of("key", Map.of("remoteJid", "5511988887777@s.whatsapp.net", "fromMe", false, "id", "I1"), "message", Map.of("conversation", "oi quero marcar"))));
        call("POST", hook, null, ign, "x-webhook-secret", raw.webhookSecret); Thread.sleep(300);
        eq("número ignorado não recebe resposta", sim.outbox.stream().filter(s -> s.to().equals("5511988887777")).count(), 0L);
        call("POST", "/api/agents/" + agA + "/status", tokA, Map.of("status", "paused"));
        String paused = Json.write(Map.of("event", "messages.upsert", "data", Map.of("key", Map.of("remoteJid", "5511911112222@s.whatsapp.net", "fromMe", false, "id", "P1"), "message", Map.of("conversation", "oi"))));
        call("POST", hook, null, paused, "x-webhook-secret", raw.webhookSecret); Thread.sleep(300);
        eq("pausado não responde", sim.outbox.stream().filter(s -> s.to().equals("5511911112222")).count(), 0L);
        call("POST", "/api/agents/" + agA + "/status", tokA, Map.of("status", "active"));

        System.out.println("registros e estatísticas");
        R rq = call("GET", "/api/requests?status=open", tokA, null);
        check("pergunta virou registro", rq.l().size() >= 1);
        String rid = (String) ((Map<String, Object>) rq.l().get(0)).get("id");
        eq("B não vê registros de A", call("GET", "/api/requests", tokB, null).l().size(), 0);
        eq("B não altera registro de A", call("PATCH", "/api/requests/" + rid, tokB, Map.of("status", "done")).status, 404);
        eq("resolver", call("PATCH", "/api/requests/" + rid, tokA, Map.of("status", "done")).o().get("status"), "done");
        eq("status inválido", call("PATCH", "/api/requests/" + rid, tokA, Map.of("status", "xis")).status, 400);
        Map<String, Object> st = call("GET", "/api/stats/weekly?weeks=4", tokA, null).o();
        eq("4 semanas", ((List<Object>) st.get("weeks")).size(), 4);
        Map<String, Object> tot = (Map<String, Object>) st.get("totals");
        check("estatísticas contam agendamento", ((Number) tot.get("booked")).intValue() >= 1 && ((Number) tot.get("cancelled")).intValue() >= 1);
        Map<String, Object> stB = call("GET", "/api/stats/weekly", tokB, null).o();
        eq("estatísticas de B vazias", ((Number) ((Map<String, Object>) stB.get("totals")).get("booked")).intValue(), 0);

        System.out.println("IA (Anthropic simulada) e laço de ferramentas");
        Map<String, String> env = envOf("PORT", "0", "DATA_FILE", ":memory:", "JWT_SECRET", "outro-segredo-de-teste-com-32-caracteres", "PBKDF2_ITERATIONS", "1000", "ANTHROPIC_API_KEY", "sk-teste", "ANTHROPIC_BASE_URL", "http://127.0.0.1:" + fakePort, "WA_SIM_OPEN_SECONDS", "0", "DISABLE_SCHEDULER", "true");
        App app2 = new App(new Config(env));
        int p2 = app2.start();
        String saved = base; base = "http://localhost:" + p2;
        try {
            String t = (String) call("POST", "/api/auth/register", null, reg(cpf(5), "ia@exemplo.com", "senha1234")).o().get("token");
            String ag = (String) call("POST", "/api/agents", t, Map.of("name", "Lia", "area", "suporte", "prompt", "Horário 8h às 18h.", "contact", "suporte@x.com")).o().get("id");
            R r = call("POST", "/api/chat", t, Map.of("tenantId", ag, "conversationId", "c1", "message", "Aceitam cartão corporativo?"));
            eq("IA respondeu", r.status, 200);
            eq("resposta dividida em partes", r.o().get("parts"), List.of("Essa eu não sei te dizer por aqui.", "A recepção confirma."));
            check("prompt do negócio vai no system", lastBody.get().contains("Horário 8h às 18h."));
            check("ferramentas da área enviadas", lastBody.get().contains("log_request") && !lastBody.get().contains("book_appointment"));
            R reqs = call("GET", "/api/requests", t, null);
            eq("ferramenta gravou o registro", reqs.l().size(), 1);
            Map<String, Object> cv = call("GET", "/api/conversations/" + ((Map<String, Object>) call("GET", "/api/agents/" + ag + "/conversations?channel=all", t, null).l().get(0)).get("id"), t, null).o();
            List<Object> ms = (List<Object>) cv.get("msgs");
            call("POST", "/api/agents/" + ag + "/connect", t, null);
            call("GET", "/api/agents/" + ag + "/connection", t, null);
            call("POST", "/api/agents/" + ag + "/status", t, Map.of("status", "active"));
            call("POST", "/api/agents/" + ag + "/simulate-incoming", t, Map.of("from", "5511977770000", "name", "Foto", "kind", "image", "mime", "image/png", "base64", "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==", "text", "essa mancha"));
            check("imagem vai ao Claude como bloco de imagem", lastBody.get().contains("\"type\":\"image\"") && lastBody.get().contains("image/png") && lastBody.get().contains("essa mancha"));
            R aud = call("POST", "/api/agents/" + ag + "/simulate-incoming", t, Map.of("from", "5511977770001", "kind", "audio", "mime", "audio/ogg", "base64", "T2dnUw=="));
            check("sem serviço de transcrição o áudio é recusado com educação", String.valueOf(aud.o().get("parts")).contains("só consigo ler texto e fotos"));
            check("ação da IA gravada na mensagem", ((Map<String, Object>) ms.get(ms.size() - 1)).get("note") != null);
        } finally { base = saved; app2.stop(); }

        System.out.println("feriados, exceções, atendente, lembretes, avisos");
        eq("Natal", Holidays.name(LocalDate.of(2026, 12, 25)), "Natal");
        eq("Páscoa 2026", Holidays.easter(2026), LocalDate.of(2026, 4, 5));
        eq("Carnaval 2026", Holidays.name(LocalDate.of(2026, 2, 17)), "Carnaval");
        eq("Sexta Santa 2026", Holidays.name(LocalDate.of(2026, 4, 3)), "Sexta-feira Santa");
        eq("Corpus Christi 2026", Holidays.name(LocalDate.of(2026, 6, 4)), "Corpus Christi");
        eq("dia comum", Holidays.name(LocalDate.of(2026, 11, 18)), null);
        LocalDate xmas = LocalDate.of(LocalDate.now().getYear() + 1, 12, 25), special = LocalDate.of(LocalDate.now().getYear() + 1, 3, 10), shut = LocalDate.of(LocalDate.now().getYear() + 1, 3, 11);
        Models.Agent ag0 = app.db.read(() -> app.db.s().agents.get(agA));
        Tools tl = new Tools(app, ag0, "x");
        check("feriado aberto por padrão no teste (closeHolidays=false)", !tl.free(xmas).isEmpty());
        eq("exceção duplicada", call("PUT", "/api/agents/" + agA, tokA, Map.of("exceptions", List.of(Map.of("date", shut.toString()), Map.of("date", shut.toString())))).status, 400);
        eq("exceção com data ruim", call("PUT", "/api/agents/" + agA, tokA, Map.of("exceptions", List.of(Map.of("date", "31/12")))).status, 400);
        eq("horário especial inválido", call("PUT", "/api/agents/" + agA, tokA, Map.of("exceptions", List.of(Map.of("date", special.toString(), "closed", false, "start", 12, "end", 10)))).status, 400);
        R exr = call("PUT", "/api/agents/" + agA, tokA, Map.of("closeHolidays", true, "exceptions", List.of(Map.of("date", shut.toString(), "note", "Inventário"), Map.of("date", special.toString(), "closed", false, "start", 10, "end", 12))));
        eq("salvou exceções", exr.status, 200);
        Models.Agent ag1 = app.db.read(() -> app.db.s().agents.get(agA));
        tl = new Tools(app, ag1, "x");
        eq("feriado fechado", tl.free(xmas), List.of());
        eq("dia fechado por exceção", tl.free(shut), List.of());
        eq("horário especial", tl.free(special), List.of("10:00", "10:30", "11:00", "11:30"));
        check("motivo do fechamento", String.valueOf(tl.run("check_availability", Map.of("date", shut.toString()))).contains("Inventário"));
        check("motivo feriado", String.valueOf(tl.run("check_availability", Map.of("date", xmas.toString()))).contains("Natal"));
        eq("B não vê exceções de A", call("GET", "/api/agents", tokB, null).l().size(), 0);

        // atendente humano (conversa pelo WhatsApp)
        Whatsapp.Simulated sim2 = (Whatsapp.Simulated) app.wa;
        R hi = call("POST", "/api/agents/" + agA + "/simulate-incoming", tokA, Map.of("from", "5511955554444", "name", "Pedro Lima", "text", "Quero falar com uma pessoa, por favor"));
        eq("agente chama atendente", hi.status, 200);
        String hconv = (String) ((Map<String, Object>) call("GET", "/api/agents/" + agA + "/conversations", tokA, null).l().stream().map(x -> (Map<String, Object>) x).filter(x -> "Pedro Lima".equals(x.get("name"))).findFirst().get()).get("id");
        eq("conversa em atendimento humano", call("GET", "/api/conversations/" + hconv, tokA, null).o().get("handoff"), true);
        int outBefore = sim2.outbox.size();
        R silent = call("POST", "/api/agents/" + agA + "/simulate-incoming", tokA, Map.of("from", "5511955554444", "text", "Alguém aí?"));
        eq("agente não responde durante o atendimento", ((List<Object>) silent.o().get("parts")).size(), 0);
        eq("nada foi enviado", sim2.outbox.size(), outBefore);
        eq("aguardando atendente", call("GET", "/api/conversations/" + hconv, tokA, null).o().get("awaitingHuman"), true);
        eq("B não assume conversa de A", call("POST", "/api/conversations/" + hconv + "/handoff", tokB, Map.of("on", false)).status, 404);
        eq("B não responde por A", call("POST", "/api/conversations/" + hconv + "/reply", tokB, Map.of("text", "oi")).status, 404);
        eq("atendente responde", call("POST", "/api/conversations/" + hconv + "/reply", tokA, Map.of("text", "Oi Pedro, aqui é a recepção.")).status, 200);
        check("resposta humana saiu pelo WhatsApp", sim2.outbox.stream().anyMatch(s -> s.to().equals("5511955554444") && s.text().contains("recepção")));
        List<Object> hmsgs = (List<Object>) call("GET", "/api/conversations/" + hconv, tokA, null).o().get("msgs");
        eq("mensagem marcada como humana", ((Map<String, Object>) hmsgs.get(hmsgs.size() - 1)).get("w"), "h");
        eq("sem resposta vazia", call("POST", "/api/conversations/" + hconv, tokA, Map.of("text", " ")).status, 405);
        eq("texto vazio", call("POST", "/api/conversations/" + hconv + "/reply", tokA, Map.of("text", " ")).status, 400);
        eq("devolve ao agente", call("POST", "/api/conversations/" + hconv + "/handoff", tokA, Map.of("on", false)).o().get("handoff"), false);
        eq("responder sem assumir = 409", call("POST", "/api/conversations/" + hconv + "/reply", tokA, Map.of("text", "oi")).status, 409);
        R back = call("POST", "/api/agents/" + agA + "/simulate-incoming", tokA, Map.of("from", "5511955554444", "text", "Obrigado! Quero marcar uma consulta"));
        check("agente volta a responder", ((List<Object>) back.o().get("parts")).size() >= 1);

        // lembretes e confirmação
        LocalDate day = LocalDate.now(ZoneId.of("America/Sao_Paulo")).plusDays(3);
        String dm = String.format("%02d/%02d", day.getDayOfMonth(), day.getMonthValue());
        call("POST", "/api/agents/" + agA + "/simulate-incoming", tokA, Map.of("from", "5511944443333", "name", "Lúcia Prado", "text", "quero marcar " + dm + " às 09:00"));
        call("POST", "/api/agents/" + agA + "/simulate-incoming", tokA, Map.of("from", "5511933332222", "name", "Rui Alves", "text", "quero marcar " + dm + " às 15:00"));
        long start9 = day.atTime(9, 0).atZone(ZoneId.of("America/Sao_Paulo")).toInstant().toEpochMilli();
        eq("lembrete fora da janela não envia", app.scheduler.reminders(start9 - 48 * 3_600_000L), 0);
        eq("envia os 2 lembretes dentro de 24h", app.scheduler.reminders(start9 - 3_600_000L), 2);
        check("texto do lembrete", sim2.outbox.stream().anyMatch(s -> s.to().equals("5511944443333") && s.text().contains("Responda 1 para confirmar")));
        eq("não repete lembrete", app.scheduler.reminders(start9 - 1_800_000L), 0);
        R yes = call("POST", "/api/agents/" + agA + "/simulate-incoming", tokA, Map.of("from", "5511944443333", "text", "1"));
        check("confirmou", String.valueOf(yes.o().get("parts")).contains("Confirmado"));
        eq("evento de confirmação", app.db.read(() -> app.db.s().events.stream().filter(e -> e.type.equals("confirmed")).count()), 1L);
        R no = call("POST", "/api/agents/" + agA + "/simulate-incoming", tokA, Map.of("from", "5511933332222", "text", "2"));
        check("cancelou pelo lembrete", String.valueOf(no.o().get("parts")).contains("cancelei"));
        eq("agendamento do Rui cancelado", app.db.read(() -> app.db.s().appts.values().stream().filter(x -> "Rui Alves".equals(x.name) && x.status.equals("cancelled")).count()), 1L);
        Map<String, Object> st2 = call("GET", "/api/stats/weekly?weeks=1", tokA, null).o();
        eq("estatística de confirmados", ((Number) ((Map<String, Object>) st2.get("totals")).get("confirmed")).intValue(), 1);

        // avisos
        eq("push token inválido", call("POST", "/api/me/push-token", tokA, Map.of("token", "abc")).status, 400);
        eq("push token", call("POST", "/api/me/push-token", tokA, Map.of("token", "ExponentPushToken[abcdefghijklmnop]")).status, 204);
        call("POST", "/api/agents/" + agA + "/simulate-incoming", tokA, Map.of("from", "5511922221111", "name", "Zé", "text", "Quero falar com o atendente"));
        Thread.sleep(500);
        check("push enviado ao Expo", pushes.stream().anyMatch(p -> p.contains("ExponentPushToken[abcdefghijklmnop]") && p.contains("atendente")));
        R nt = call("GET", "/api/notifications", tokA, null);
        check("avisos de A", ((List<Object>) nt.o().get("items")).size() >= 3 && ((Number) nt.o().get("unread")).intValue() >= 3);
        eq("B sem avisos", ((List<Object>) call("GET", "/api/notifications", tokB, null).o().get("items")).size(), 0);
        check("e-mail de aviso ao dono", app.mailer.outbox.stream().anyMatch(m -> m.to().equals("maria@exemplo.com") && m.subject().contains("atendente")));
        eq("marcar lidos", call("POST", "/api/notifications/read", tokA, Map.of()).status, 204);
        eq("nenhum não lido", ((Number) call("GET", "/api/notifications?unread=1", tokA, null).o().get("unread")).intValue(), 0);
        eq("desligar e-mail", call("PUT", "/api/me/notifications", tokA, Map.of("email", false)).o().get("email"), false);
        eq("B não afeta os avisos de A", call("POST", "/api/notifications/read", tokB, Map.of("ids", List.of("x"))).status, 204);

        System.out.println("áudio, imagem, calendário, webhooks, busca e CSV");
        String png = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==";
        R au = call("POST", "/api/agents/" + agA + "/simulate-incoming", tokA, Map.of("from", "5511900001111", "name", "Marta Dias", "kind", "audio", "mime", "audio/ogg; codecs=opus", "base64", "T2dnUw=="));
        eq("áudio responde", au.status, 200);
        check("áudio foi para a transcrição com a chave", sttBodies.size() == 1 && sttBodies.get(0).contains("audio.ogg") && sttBodies.get(0).contains("whisper-1") && sttBodies.get(0).contains("auth=Bearer k-teste"));
        String mconv = (String) ((Map<String, Object>) call("GET", "/api/conversations?q=marta", tokA, null).l().get(0)).get("id");
        List<Object> mm = (List<Object>) call("GET", "/api/conversations/" + mconv, tokA, null).o().get("msgs");
        eq("texto do áudio gravado", ((Map<String, Object>) mm.get(0)).get("text"), "Áudio: quero marcar uma consulta");
        R im = call("POST", "/api/agents/" + agA + "/simulate-incoming", tokA, Map.of("from", "5511900002222", "name", "Nina", "kind", "image", "mime", "image/png", "base64", png, "text", "olha essa receita"));
        eq("imagem responde", im.status, 200);
        check("imagem registrada com legenda", call("GET", "/api/conversations?q=receita", tokA, null).l().size() == 1);
        R svg = call("POST", "/api/agents/" + agA + "/simulate-incoming", tokA, Map.of("from", "5511900003333", "kind", "image", "mime", "image/svg+xml", "base64", png));
        check("tipo não aceito recusa com educação", String.valueOf(svg.o().get("parts")).contains("não consigo abrir"));
        eq("mídia sem base64", call("POST", "/api/agents/" + agA + "/simulate-incoming", tokA, Map.of("from", "5511900003333", "kind", "audio")).status, 400);

        // calendário ICS
        R link = call("GET", "/api/calendar/ics-link", tokA, null);
        String icsPath = java.net.URI.create((String) link.o().get("url")).getPath();
        HttpResponse<String> ics = raw(icsPath, null);
        eq("ICS", ics.statusCode(), 200);
        check("tipo calendário", ics.headers().firstValue("content-type").orElse("").startsWith("text/calendar"));
        check("ICS com os agendamentos", ics.body().contains("BEGIN:VCALENDAR") && ics.body().contains("L\u00facia Prado") && ics.body().contains("STATUS:CANCELLED") && ics.body().contains("DTSTART:"));
        check("linhas do ICS terminam em CRLF e cabem em 75 bytes", ics.body().split("\r\n").length > 5 && java.util.Arrays.stream(ics.body().split("\r\n")).allMatch(l -> l.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 75));
        eq("token inválido", raw("/calendar/abcdef.ics", null).statusCode(), 404);
        eq("sem sufixo", raw("/calendar/abcdef", null).statusCode(), 404);
        String linkB = java.net.URI.create((String) call("GET", "/api/calendar/ics-link", tokB, null).o().get("url")).getPath();
        check("calendário de B não tem os dados de A", !raw(linkB, null).body().contains("L\u00facia"));
        String newLink = java.net.URI.create((String) call("POST", "/api/calendar/ics-link/rotate", tokA, null).o().get("url")).getPath();
        eq("link antigo morre ao girar", raw(icsPath, null).statusCode(), 404);
        eq("link novo vale", raw(newLink, null).statusCode(), 200);

        // webhook de saída
        eq("url ftp", call("PUT", "/api/integrations/webhook", tokA, Map.of("url", "ftp://x.com/h")).status, 400);
        for (String bad : List.of("http://127.0.0.1/x", "https://127.0.0.1/x", "https://10.1.2.3/x", "https://169.254.169.254/latest", "https://[::1]/x", "https://100.64.0.1/x", "https://u:p@8.8.8.8/x", "https://0.0.0.0/x", "https://192.168.0.5/x", "https://[fd00::1]/x")) {
            boolean blocked = false; try { Hooks.checkUrl(bad, false); } catch (Http.ApiException e) { blocked = true; }
            check("bloqueia " + bad, blocked);
        }
        R hp = call("PUT", "/api/integrations/webhook", tokA, Map.of("url", "http://127.0.0.1:" + crmPort + "/ok"));
        eq("webhook salvo", hp.status, 200);
        String hsec = (String) hp.o().get("secret");
        check("segredo aparece uma vez", hsec != null && hsec.startsWith("whsec_") && call("GET", "/api/integrations/webhook", tokA, null).o().get("secret") == null);
        R tst = call("POST", "/api/integrations/webhook/test", tokA, null);
        eq("teste do webhook", tst.o().get("ok"), true);
        String[] ping = hookHits.get(hookHits.size() - 1);
        eq("evento ping", ping[3], "ping");
        eq("assinatura HMAC confere", ping[2], "sha256=" + Security.hmacSha256Hex(hsec, ping[1]));
        eq("B não vê o webhook de A", call("GET", "/api/integrations/webhook", tokB, null).o().get("url"), null);
        int hb = hookHits.size();
        LocalDate d4 = LocalDate.now(ZoneId.of("America/Sao_Paulo")).plusDays(4);
        call("POST", "/api/agents/" + agA + "/simulate-incoming", tokA, Map.of("from", "5511900004444", "name", "Caio Nunes", "text", "quero marcar " + String.format("%02d/%02d", d4.getDayOfMonth(), d4.getMonthValue()) + " às 11:00"));
        Thread.sleep(400);
        check("evento de agendamento chegou ao CRM", hookHits.stream().skip(hb).anyMatch(h -> h[3].equals("appointment.booked") && h[1].contains("Caio Nunes")));
        call("PUT", "/api/integrations/webhook", tokA, Map.of("url", "http://127.0.0.1:" + crmPort + "/fail"));
        int fb = (int) hookHits.stream().filter(h -> h[0].equals("/fail")).count();
        call("POST", "/api/agents/" + agA + "/simulate-incoming", tokA, Map.of("from", "5511900005555", "name", "Bia Torres", "text", "quero marcar " + String.format("%02d/%02d", d4.getDayOfMonth(), d4.getMonthValue()) + " às 11:30"));
        Thread.sleep(800);
        eq("3 tentativas quando o CRM falha", (int) hookHits.stream().filter(h -> h[0].equals("/fail")).count() - fb, 3);
        eq("último resultado registrado", call("GET", "/api/integrations/webhook", tokA, null).o().get("lastResult"), "500");
        eq("desligar webhook", call("PUT", "/api/integrations/webhook", tokA, Map.of("url", "")).o().get("active"), false);

        // busca e filtros
        eq("busca sem acento", call("GET", "/api/conversations?q=PEDRO", tokA, null).l().size(), 1);
        eq("busca no texto das mensagens", call("GET", "/api/conversations?q=corporativo", tokA, null).l().size() >= 1 ? 1 : 0, 1);
        eq("filtro por resultado", call("GET", "/api/conversations?outcome=agendou", tokA, null).l().stream().allMatch(x -> "agendou".equals(((Map<String, Object>) x).get("outcome"))), true);
        check("filtro de atendimento humano", call("GET", "/api/conversations?handoff=1", tokA, null).l().size() >= 1);
        eq("resultado inválido", call("GET", "/api/conversations?outcome=xis", tokA, null).status, 400);
        eq("data inválida", call("GET", "/api/conversations?from=ontem", tokA, null).status, 400);
        eq("fora do período", call("GET", "/api/conversations?to=2000-01-01", tokA, null).l().size(), 0);
        eq("B não encontra conversas de A", call("GET", "/api/conversations?q=pedro", tokB, null).l().size(), 0);
        eq("busca por agente de outro = 404", call("GET", "/api/agents/" + agA + "/conversations?q=a", tokB, null).status, 404);

        // CSV
        call("POST", "/api/agents/" + agA + "/simulate-incoming", tokA, Map.of("from", "5511900006666", "name", "=HYPERLINK(\"http://x\")", "text", "oi"));
        HttpResponse<String> csv = raw("/api/export/appointments.csv", tokA);
        eq("CSV de agendamentos", csv.statusCode(), 200);
        check("CSV com BOM, cabeçalho e dados", csv.body().startsWith("\uFEFF\"id\";\"agente\"") && csv.body().contains("L\u00facia Prado") && csv.body().contains("cancelado"));
        check("download com nome de arquivo", csv.headers().firstValue("content-disposition").orElse("").contains("nexo-appointments.csv"));
        String cvs = raw("/api/export/conversations.csv", tokA).body();
        check("proteção contra fórmula no Excel", cvs.contains("\"'=HYPERLINK") && !cvs.contains(";\"=HYPERLINK"));
        check("CSV de leads, registros", raw("/api/export/leads.csv", tokA).statusCode() == 200 && raw("/api/export/requests.csv", tokA).body().contains("ocorrencias"));
        eq("B só recebe o cabeçalho", raw("/api/export/appointments.csv", tokB).body().split("\r\n").length, 1);
        eq("exportação desconhecida", raw("/api/export/senhas.csv", tokA).statusCode(), 404);
        eq("exportação sem login", raw("/api/export/leads.csv", null).statusCode(), 401);
        eq("período inválido", raw("/api/export/leads.csv?from=x", tokA).statusCode(), 400);

        System.out.println("operação: backup, métricas, limites, vigia, alerta");
        // --- backup criptografado e restauração
        java.nio.file.Path tmp = java.nio.file.Files.createTempDirectory("nexo-test");
        String dataKey = "frase-secreta-de-teste-longa";
        Map<String, String> be = envOf("PORT", "0", "DATA_FILE", tmp.resolve("d.json").toString(), "DATA_KEY", dataKey, "BACKUP_DIR", tmp.resolve("bk").toString(), "BACKUP_KEEP", "2", "JWT_SECRET", "segredo-de-teste-com-mais-de-32-caracteres", "PBKDF2_ITERATIONS", "1000", "DISABLE_SCHEDULER", "true");
        App b1 = new App(new Config(be));
        String saved1 = base; base = "http://localhost:" + b1.start();
        String docR = cpf(7);
        check("registro no banco criptografado", call("POST", "/api/auth/register", null, reg(docR, "restaura@exemplo.com", "senha1234")).status == 201);
        java.nio.file.Path bk = b1.backup.run(true);
        check("backup criado e criptografado", bk != null && bk.toString().endsWith(".json.gz.enc"));
        b1.db.flush();
        byte[] rawDb = java.nio.file.Files.readAllBytes(tmp.resolve("d.json")), rawBk = java.nio.file.Files.readAllBytes(bk);
        check("dados não ficam em texto puro", !new String(rawDb, java.nio.charset.StandardCharsets.ISO_8859_1).contains("restaura@exemplo.com") && !new String(rawBk, java.nio.charset.StandardCharsets.ISO_8859_1).contains("restaura@exemplo.com") && Crypt.isEncrypted(rawDb));
        eq("sem mudança, sem backup novo", b1.backup.run(false), null);
        for (int i = 0; i < 3; i++) b1.backup.run(true);
        eq("só os 2 mais recentes ficam", b1.backup.list().size(), 2);
        java.nio.file.Path last = b1.backup.list().get(1);
        b1.stop(); base = saved1;
        boolean needsKey = false; try { new Db(tmp.resolve("d.json")); } catch (IllegalStateException e) { needsKey = e.getMessage().contains("DATA_KEY"); }
        check("banco criptografado exige a chave", needsKey);
        java.nio.file.Files.delete(tmp.resolve("d.json"));                                  // "desastre"
        boolean wrong = false; try { Restore.restore(last, tmp.resolve("d.json"), "outra-frase-secreta-errada"); } catch (IllegalStateException e) { wrong = true; }
        check("chave errada não restaura", wrong && !java.nio.file.Files.exists(tmp.resolve("d.json")));
        java.nio.file.Path bad = tmp.resolve("lixo.json.gz"); java.nio.file.Files.write(bad, "isto não é um banco".getBytes());
        boolean corrupt = false; try { Restore.restore(bad, tmp.resolve("d.json"), null); } catch (Exception e) { corrupt = true; }
        check("arquivo corrompido não restaura", corrupt && !java.nio.file.Files.exists(tmp.resolve("d.json")));
        Restore.restore(last, tmp.resolve("d.json"), dataKey);
        App b2 = new App(new Config(be));
        base = "http://localhost:" + b2.start();
        eq("login depois de restaurar", call("POST", "/api/auth/login", null, Map.of("document", docR, "password", "senha1234")).status, 200);
        b2.stop(); base = saved1;

        // --- troca de chave
        java.nio.file.Path rk = tmp.resolve("rk.json");
        java.nio.file.Files.copy(tmp.resolve("d.json"), rk);
        Rekey.rekey(rk, dataKey, "nova-frase-secreta-longa-123");
        boolean oldDead = false; try { new Db(rk, Crypt.key(dataKey)).close(); } catch (IllegalStateException e) { oldDead = true; }
        check("chave antiga não abre mais", oldDead);
        Db rdb = new Db(rk, Crypt.key("nova-frase-secreta-longa-123"));
        check("chave nova abre e os dados continuam", rdb.read(() -> rdb.s().users.containsKey(docR)));
        rdb.close();
        boolean noOld = false; try { Rekey.rekey(rk, "", "outra-frase-secreta-longa-9"); } catch (IllegalStateException e) { noOld = true; }
        check("exige a chave antiga", noOld);

        // --- métricas e saúde
        eq("métricas desligadas sem token", raw("/metrics", null).statusCode(), 404);
        Map<String, String> me = envOf("PORT", "0", "DATA_FILE", ":memory:", "METRICS_TOKEN", "token-de-metricas-123", "JWT_SECRET", "segredo-de-teste-com-mais-de-32-caracteres", "PBKDF2_ITERATIONS", "1000", "DISABLE_SCHEDULER", "true");
        App m1 = new App(new Config(me));
        base = "http://localhost:" + m1.start();
        call("POST", "/api/auth/login", null, Map.of("document", cpf(9), "password", "x1234567"));
        eq("métricas sem token = 404", raw("/metrics", null).statusCode(), 404);
        eq("métricas com token errado = 404", raw("/metrics", "errado").statusCode(), 404);
        HttpResponse<String> mt = raw("/metrics", "token-de-metricas-123");
        eq("métricas", mt.statusCode(), 200);
        check("métricas com requisições e histograma", mt.body().contains("nexo_http_requests_total{method=\"POST\",route=\"/api/auth/login\",status=\"401\"} 1") && mt.body().contains("nexo_http_request_duration_seconds_bucket") && mt.body().contains("nexo_uptime_seconds"));
        check("rota na métrica é o padrão, não o endereço real", !mt.body().contains("/api/agents/ag-"));
        HttpResponse<String> rd = raw("/health/ready", null);
        eq("pronto", rd.statusCode(), 200);
        check("id de requisição no cabeçalho", rd.headers().firstValue("x-request-id").isPresent());
        base = saved1; m1.stop();

        // --- alerta para quem opera
        Map<String, String> ae = envOf("PORT", "0", "DATA_FILE", ":memory:", "ALERT_WEBHOOK_URL", "http://127.0.0.1:" + crmPort + "/alert", "JWT_SECRET", "segredo-de-teste-com-mais-de-32-caracteres", "PBKDF2_ITERATIONS", "1000", "DISABLE_SCHEDULER", "true");
        App al = new App(new Config(ae));
        int ab = hookHits.size();
        al.alert("banco cheio"); al.alert("segundo alerta no mesmo minuto"); Thread.sleep(400);
        eq("alerta enviado uma vez por minuto", hookHits.stream().skip(ab).filter(h -> h[0].equals("/alert")).count(), 1L);
        check("texto do alerta", hookHits.stream().anyMatch(h -> h[0].equals("/alert") && h[1].contains("[Nexo] banco cheio")));
        al.stop();

        // --- planos: limites, recursos por plano, troca de plano, avisos
        java.nio.file.Path pf = java.nio.file.Files.createTempFile("plans", ".json");
        java.nio.file.Files.writeString(pf, "{\"plans\":[{\"id\":\"mini\",\"name\":\"Mini\",\"priceCents\":1000,\"agents\":1,\"conversations\":5,\"features\":[]},{\"id\":\"maxi\",\"name\":\"Maxi\",\"priceCents\":5000,\"agents\":3,\"conversations\":100,\"features\":[\"export\",\"audio\",\"image\",\"calendar\",\"webhooks\"]}]}");
        Map<String, String> penv = envOf("PORT", "0", "DATA_FILE", ":memory:", "JWT_SECRET", "quarto-segredo-de-teste-com-32-caracteres", "PBKDF2_ITERATIONS", "1000", "WA_SIM_OPEN_SECONDS", "0", "DISABLE_SCHEDULER", "true", "DEFAULT_PLAN", "mini", "PLANS_FILE", pf.toString(), "ADMIN_TOKEN", "admin-teste-123");
        App papp = new App(new Config(penv));
        int pp = papp.start(); String psaved = base; base = "http://localhost:" + pp;
        try {
            eq("catálogo público", call("GET", "/api/plans", null, null).l().size(), 2);
            String pt = (String) call("POST", "/api/auth/register", null, reg(cpf(8), "plano@exemplo.com", "senha1234")).o().get("token");
            Map<String, Object> pv = call("GET", "/api/plan", pt, null).o();
            eq("plano padrão da conta nova", pv.get("id"), "mini");
            eq("sem uso no começo", ((Number) pv.get("conversationsUsed")).intValue(), 0);
            String pag = (String) call("POST", "/api/agents", pt, Map.of("name", "Pia", "area", "suporte", "prompt", "Atendemos das 8h às 18h.", "contact", "s@x.com")).o().get("id");
            R seg = call("POST", "/api/agents", pt, Map.of("name", "Dois", "area", "suporte", "prompt", "Atendemos das 8h às 18h.", "contact", "s@x.com"));
            eq("limite de agentes do plano", seg.status, 403);
            check("mensagem de limite cita o plano", String.valueOf(seg.o().get("error")).contains("Mini"));
            eq("CSV bloqueado no plano", call("GET", "/api/export/conversations.csv", pt, null).status, 403);
            eq("ICS bloqueado no plano", call("GET", "/api/calendar/ics-link", pt, null).status, 403);
            eq("webhook bloqueado no plano", call("PUT", "/api/integrations/webhook", pt, Map.of("url", "https://exemplo.com/x")).status, 403);
            call("POST", "/api/agents/" + pag + "/connect", pt, null); call("GET", "/api/agents/" + pag + "/connection", pt, null);
            call("POST", "/api/agents/" + pag + "/status", pt, Map.of("status", "active"));
            R aud = call("POST", "/api/agents/" + pag + "/simulate-incoming", pt, Map.of("from", "5511900000001", "name", "A", "kind", "audio", "mime", "audio/ogg", "base64", "AAAA"));
            check("áudio recusado no plano sem áudio", aud.o().get("parts") instanceof List<?> ap && ap.size() == 1 && String.valueOf(ap.get(0)).contains("só consigo ler texto"));
            for (int i = 0; i < 4; i++) call("POST", "/api/agents/" + pag + "/simulate-incoming", pt, Map.of("from", "551190000010" + i, "name", "C" + i, "text", "Oi, tudo bem?"));
            Map<String, Object> p4 = call("GET", "/api/plan", pt, null).o();
            eq("conversas contadas (recusa de áudio não conta)", ((Number) p4.get("conversationsUsed")).intValue(), 4);
            eq("status no limite de 80% ou mais", p4.get("status"), "warning");
            call("POST", "/api/agents/" + pag + "/simulate-incoming", pt, Map.of("from", "5511900000200", "name", "Extra", "text", "Oi"));
            eq("no limite exato ainda é aviso", call("GET", "/api/plan", pt, null).o().get("status"), "warning");
            R cont = call("POST", "/api/agents/" + pag + "/simulate-incoming", pt, Map.of("from", "5511900000201", "name", "Extra2", "text", "Oi"));
            eq("atendimento continua passado o limite", cont.status, 200);
            eq("passou do limite", call("GET", "/api/plan", pt, null).o().get("status"), "over");
            List<Object> notes = (List<Object>) call("GET", "/api/notifications", pt, null).o().get("items");
            long planNotes = notes.stream().filter(n -> "plan".equals(((Map<?, ?>) n).get("type"))).count();
            eq("avisos de plano enviados uma vez cada (80% e limite)", planNotes, 2L);
            eq("subir de plano pelo cliente é negado no modo admin", call("POST", "/api/plan", pt, Map.of("plan", "maxi")).status, 403);
            eq("admin sem token = 404", call("POST", "/api/admin/plan", null, Map.of("document", cpf(8), "plan", "maxi")).status, 404);
            eq("admin com token errado = 404", call("POST", "/api/admin/plan", null, Map.of("document", cpf(8), "plan", "maxi"), "x-admin-token", "errado").status, 404);
            R upl = call("POST", "/api/admin/plan", null, Map.of("document", cpf(8), "plan", "maxi"), "x-admin-token", "admin-teste-123");
            eq("admin sobe o plano", upl.status, 200);
            eq("plano novo vale", call("GET", "/api/plan", pt, null).o().get("id"), "maxi");
            eq("agora cria o segundo agente", call("POST", "/api/agents", pt, Map.of("name", "Dois", "area", "suporte", "prompt", "Atendemos das 8h às 18h.", "contact", "s@x.com")).status, 201);
            eq("CSV liberado", raw("/api/export/conversations.csv", pt).statusCode(), 200);
            eq("mesmo plano = 409", call("POST", "/api/plan", pt, Map.of("plan", "maxi")).status, 409);
            eq("plano inexistente = 400", call("POST", "/api/plan", pt, Map.of("plan", "ouro")).status, 400);
            R down = call("POST", "/api/plan", pt, Map.of("plan", "mini"));
            eq("não reduz com agentes demais", down.status, 409);
            check("explica quantos excluir", String.valueOf(down.o().get("error")).contains("Exclua 1"));
            String second = (String) ((Map<?, ?>) call("GET", "/api/agents", pt, null).l().stream().filter(x -> !((Map<?, ?>) x).get("id").equals(pag)).findFirst().get()).get("id");
            call("DELETE", "/api/agents/" + second, pt, null);
            eq("reduz o plano quando o uso cabe", call("POST", "/api/plan", pt, Map.of("plan", "mini")).status, 200);
            check("conta de outro cliente não vê o plano alheio", ((Number) call("GET", "/api/plan", (String) call("POST", "/api/auth/register", null, reg(cpf(9), "outro-plano@exemplo.com", "senha1234")).o().get("token"), null).o().get("conversationsUsed")).intValue() == 0);
        } finally { base = psaved; papp.stop(); }

        // --- conta só com e-mail, login por e-mail e planos de fábrica
        Map<String, String> eenv = envOf("PORT", "0", "DATA_FILE", ":memory:", "JWT_SECRET", "quinto-segredo-de-teste-com-32-caracteres", "PBKDF2_ITERATIONS", "1000", "DISABLE_SCHEDULER", "true", "DEFAULT_PLAN", "basico", "SIGNUP_OPEN", "false");
        App eapp = new App(new Config(eenv));
        int ep = eapp.start(); String esaved = base; base = "http://localhost:" + ep;
        try {
            eq("cadastro aberto para a primeira conta", call("GET", "/api/signup", null, null).o().get("open"), true);
            Map<String, Object> er = new HashMap<>(Map.of("type", "email", "name", "Bia", "email", "Bia@Exemplo.com", "password", "senha1234"));
            eq("sem confirmar 18 anos é recusado", call("POST", "/api/auth/register", null, er).status, 400);
            er.put("adult", true);
            R ec = call("POST", "/api/auth/register", null, er);
            eq("cria conta só com e-mail", ec.status, 201);
            check("identificador interno não é CPF nem CNPJ", String.valueOf(((Map<?, ?>) ec.o().get("user")).get("document")).matches("U[0-9A-F]{23}"));
            eq("cadastro fecha depois da primeira conta", call("GET", "/api/signup", null, null).o().get("open"), false);
            er.put("email", "outra@exemplo.com");
            eq("cadastro fechado recusa conta por e-mail", call("POST", "/api/auth/register", null, er).status, 403);
            eq("entra pelo e-mail", call("POST", "/api/auth/login", null, Map.of("document", " bia@exemplo.com ", "password", "senha1234")).status, 200);
            eq("senha errada pelo e-mail", call("POST", "/api/auth/login", null, Map.of("document", "bia@exemplo.com", "password", "errada123")).status, 401);
            eq("e-mail sem conta", call("POST", "/api/auth/login", null, Map.of("document", "x@exemplo.com", "password", "senha1234")).status, 401);
            Map<String, Object> ev = call("GET", "/api/plan", (String) ec.o().get("token"), null).o();
            eq("plano Essencial", ev.get("name"), "Essencial");
            eq("preço de entrada", ((Number) ev.get("introCents")).intValue(), 5000);
            eq("preço anual", ((Number) ev.get("yearCents")).intValue(), 90000);
            eq("contatos por dia: vale o limite do plano", ((Number) ((Map<?, ?>) call("GET", "/api/radar", (String) ec.o().get("token"), null).o().get("limits")).get("perDay")).intValue(), 5);
        } finally { base = esaved; eapp.stop(); }

        // --- Groq (formato OpenAI): ferramenta, resposta final, 429 com nova tentativa, imagem
        AtomicReference<String> gBody = new AtomicReference<>();
        int[] gCalls = {0};
        HttpServer groq = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        groq.createContext("/chat/completions", ex -> {
            String req = new String(ex.getRequestBody().readAllBytes());
            gBody.set(req);
            int n = gCalls[0]++;
            String resp; int gcode = 200;
            if (n == 0) { gcode = 429; resp = "{\"error\":\"limite\"}"; ex.getResponseHeaders().add("retry-after", "0.6"); }
            else if (n == 1) resp = "{\"usage\":{\"prompt_tokens\":40,\"completion_tokens\":8},\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":null,\"tool_calls\":[{\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"log_request\",\"arguments\":\"{\\\"kind\\\":\\\"pergunta\\\",\\\"title\\\":\\\"Aceita pix\\\",\\\"text\\\":\\\"Aceitam pix?\\\"}\"}}]}}]}";
            else resp = "{\"usage\":{\"prompt_tokens\":50,\"completion_tokens\":9},\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"Vou confirmar com a equipe.\"}}]}";
            byte[] b = resp.getBytes();
            ex.getResponseHeaders().add("content-type", "application/json");
            ex.sendResponseHeaders(gcode, b.length); ex.getResponseBody().write(b); ex.close();
        });
        groq.start();
        Map<String, String> genv = envOf("PORT", "0", "DATA_FILE", ":memory:", "JWT_SECRET", "terceiro-segredo-de-teste-com-32-caracteres", "PBKDF2_ITERATIONS", "1000", "GROQ_API_KEY", "gsk-teste", "GROQ_BASE_URL", "http://127.0.0.1:" + groq.getAddress().getPort() + "/", "WA_SIM_OPEN_SECONDS", "0", "DISABLE_SCHEDULER", "true");
        App gapp = new App(new Config(genv));
        check("Groq escolhido pela chave", gapp.ai.name().startsWith("Groq"));
        int gp = gapp.start(); String gsaved = base; base = "http://localhost:" + gp;
        try {
            String gt = (String) call("POST", "/api/auth/register", null, reg(cpf(7), "groq@exemplo.com", "senha1234")).o().get("token");
            String gag = (String) call("POST", "/api/agents", gt, Map.of("name", "Gal", "area", "suporte", "prompt", "Atendemos das 8h às 18h.", "contact", "s@x.com")).o().get("id");
            R gr = call("POST", "/api/chat", gt, Map.of("tenantId", gag, "conversationId", "g1", "message", "Aceitam pix?"));
            eq("Groq respondeu", gr.status, 200);
            eq("resposta do Groq", gr.o().get("parts"), List.of("Vou confirmar com a equipe."));
            eq("429 tentou de novo e a ferramenta rodou", call("GET", "/api/requests", gt, null).l().size(), 1);
            check("prompt vai como mensagem system", gBody.get().contains("\"role\":\"system\"") && gBody.get().contains("Atendemos das 8h"));
            check("ferramenta no formato function", gBody.get().contains("\"type\":\"function\"") && gBody.get().contains("log_request"));
            check("resultado da ferramenta volta como role tool", gBody.get().contains("\"role\":\"tool\"") && gBody.get().contains("call_1"));
        } finally { base = gsaved; gapp.stop(); groq.stop(0); }

        // --- limite de IA por conta (fila e orçamento)
        AiGate g = new AiGate(2, 1, 150);
        java.util.concurrent.atomic.AtomicInteger busy = new java.util.concurrent.atomic.AtomicInteger(), done = new java.util.concurrent.atomic.AtomicInteger();
        List<Thread> ths = new ArrayList<>();
        for (String who : List.of("A", "A", "B")) { Thread th = Thread.startVirtualThread(() -> { try { g.run(who, () -> { Thread.sleep(400); return 1; }); done.incrementAndGet(); } catch (AiGate.Busy e) { busy.incrementAndGet(); } catch (Exception e) { } }); ths.add(th); }
        for (Thread th : ths) th.join();
        eq("a mesma conta não passa de 1 por vez; outra conta passa", new int[]{done.get(), busy.get()}[0] + 10 * busy.get(), 2 + 10);
        Map<String, String> ge = envOf("PORT", "0", "DATA_FILE", ":memory:", "JWT_SECRET", "segredo-de-teste-com-mais-de-32-caracteres", "PBKDF2_ITERATIONS", "1000", "DISABLE_SCHEDULER", "true", "ANTHROPIC_API_KEY", "sk-teste", "ANTHROPIC_BASE_URL", "http://127.0.0.1:" + fakePort, "WA_SIM_OPEN_SECONDS", "0", "MONTHLY_AI_TOKEN_LIMIT", "100", "AI_PRICE_IN_PER_MTOK", "3", "AI_PRICE_OUT_PER_MTOK", "15");
        App bu = new App(new Config(ge));
        base = "http://localhost:" + bu.start();
        String[] qa = quickAgent("orcamento@exemplo.com", 11);
        int guard = 0; boolean blocked = false;
        while (!blocked && guard++ < 6) { call("POST", "/api/chat", qa[0], Map.of("tenantId", qa[1], "conversationId", "u" + guard, "message", "Aceitam cartão?")); blocked = (boolean) call("GET", "/api/usage", qa[0], null).o().get("blocked"); }
        check("IA bloqueada ao estourar o limite", blocked);
        Map<String, Object> us = call("GET", "/api/usage", qa[0], null).o();
        check("consumo medido", ((Number) us.get("inTokens")).intValue() >= 30 && ((Number) us.get("outTokens")).intValue() >= 10 && ((Number) us.get("replies")).intValue() >= 1 && ((Number) us.get("limit")).intValue() == 100 && ((Number) us.get("percent")).intValue() == 100);
        check("custo estimado", ((Number) us.get("estimatedUsd")).doubleValue() >= 0.0);
        int callsBefore = calls0(lastBody);
        R lim = call("POST", "/api/chat", qa[0], Map.of("tenantId", qa[1], "conversationId", "depois", "message", "Oi, tudo bem?"));
        check("depois do limite não chama a IA e avisa com educação", String.valueOf(lim.o().get("parts")).contains("indisponível") && calls0(lastBody) == callsBefore);
        List<Object> bn = (List<Object>) call("GET", "/api/notifications", qa[0], null).o().get("items");
        check("dono avisado dos 80% e do limite", bn.stream().anyMatch(x -> ((Map<String, Object>) x).get("type").equals("budget") && String.valueOf(((Map<String, Object>) x).get("title")).contains("80%")) || bn.stream().anyMatch(x -> String.valueOf(((Map<String, Object>) x).get("title")).contains("Limite")));
        R wl = call("POST", "/api/agents/" + qa[1] + "/simulate-incoming", qa[0], Map.of("from", "5511966660000", "name", "Cliente do limite", "text", "preciso de ajuda com meu pedido"));
        eq("cliente do WhatsApp recebe aviso", wl.status, 200);
        eq("conversa passa para a equipe quando a IA bloqueia", call("GET", "/api/conversations?handoff=1", qa[0], null).l().size(), 1);
        base = saved1; bu.stop();

        // --- rajada de um mesmo contato
        Map<String, String> ce = envOf("PORT", "0", "DATA_FILE", ":memory:", "JWT_SECRET", "segredo-de-teste-com-mais-de-32-caracteres", "PBKDF2_ITERATIONS", "1000", "DISABLE_SCHEDULER", "true", "WA_SIM_OPEN_SECONDS", "0", "CONTACT_MAX_PER_10MIN", "3");
        App ct = new App(new Config(ce));
        base = "http://localhost:" + ct.start();
        String[] ca = quickAgent("rajada@exemplo.com", 12);
        Whatsapp.Simulated simc = (Whatsapp.Simulated) ct.wa;
        List<R> rs = new ArrayList<>();
        for (int i = 0; i < 6; i++) rs.add(call("POST", "/api/agents/" + ca[1] + "/simulate-incoming", ca[0], Map.of("from", "5511999990001", "text", "mensagem número " + i + " do spam")));
        eq("as 3 primeiras são atendidas", rs.stream().limit(3).filter(r -> ((List<Object>) r.o().get("parts")).size() > 0).count(), 3L);
        eq("as seguintes são ignoradas", rs.stream().skip(3).filter(r -> ((List<Object>) r.o().get("parts")).size() > 0).count(), 0L);
        eq("um único aviso de rajada", simc.outbox.stream().filter(m -> m.text().contains("muitas mensagens seguidas")).count(), 1L);
        check("outro número não é afetado", ((List<Object>) call("POST", "/api/agents/" + ca[1] + "/simulate-incoming", ca[0], Map.of("from", "5511999990002", "text", "oi, tudo bem com vocês?")).o().get("parts")).size() > 0);
        base = saved1; ct.stop();

        // --- vigia da conexão do WhatsApp
        Whatsapp.Gateway real = app.wa;
        int[] mode = {0};   // 0 = provedor normal, 1 = fora do ar, 2 = diz que a conexão fechou
        app.wa = new Whatsapp.Gateway() {
            public String name() { return "falso"; }
            public String connect(Models.Agent a, String u) throws Exception { return real.connect(a, u); }
            public String[] state(Models.Agent a) throws Exception { if (mode[0] == 0) return real.state(a); if (mode[0] == 1) throw new java.io.IOException("fora do ar"); return new String[]{"close", null}; }
            public void logout(Models.Agent a) throws Exception { real.logout(a); }
            public void remove(Models.Agent a) throws Exception { real.remove(a); }
            public void send(Models.Agent a, String to, String t) throws Exception { real.send(a, to, t); }
            public String[] media(Models.Agent a, String id) throws Exception { return real.media(a, id); }
        };
        call("POST", "/api/agents/" + agA + "/status", tokA, Map.of("status", "active"));
        eq("tudo conectado: nada cai", app.scheduler.watchConnections(), 0);
        mode[0] = 1;
        eq("provedor fora do ar não derruba o agente", app.scheduler.watchConnections(), 0);
        eq("agente segue conectado", call("GET", "/api/agents", tokA, null).l().stream().map(x -> ((Map<String, Object>) x).get("connection")).findFirst().get(), "open");
        mode[0] = 2;
        eq("conexão caiu", app.scheduler.watchConnections(), 1);
        Map<String, Object> dropped = (Map<String, Object>) call("GET", "/api/agents", tokA, null).l().get(0);
        check("agente fica pausado e desconectado", dropped.get("connection").equals("close") && dropped.get("status").equals("paused"));
        check("dono é avisado da queda", ((List<Object>) call("GET", "/api/notifications", tokA, null).o().get("items")).stream().anyMatch(x -> String.valueOf(((Map<String, Object>) x).get("title")).contains("desconectou")));
        eq("não avisa duas vezes", app.scheduler.watchConnections(), 0);
        app.wa = real;

        System.out.println("documentação da API");
        Map<String, Object> spec = (Map<String, Object>) Json.parse(new String(TestMain.class.getResourceAsStream("/openapi.json").readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        java.util.Set<String> documented = new java.util.TreeSet<>();
        for (Map.Entry<String, Object> pe : ((Map<String, Object>) spec.get("paths")).entrySet())
            for (String m : ((Map<String, Object>) pe.getValue()).keySet()) documented.add(m.toUpperCase() + " " + pe.getKey().replaceAll("\\{(\\w+)\\}", ":$1"));
        java.util.Set<String> routesNow = new java.util.TreeSet<>(app.routeList());
        java.util.Set<String> missing = new java.util.TreeSet<>(routesNow); missing.removeAll(documented);
        java.util.Set<String> extra = new java.util.TreeSet<>(documented); extra.removeAll(routesNow);
        if (!missing.isEmpty()) System.out.println("  rotas sem documentação: " + missing);
        if (!extra.isEmpty()) System.out.println("  documentadas mas inexistentes: " + extra);
        check("OpenAPI cobre exatamente as rotas do servidor (" + routesNow.size() + ")", missing.isEmpty() && extra.isEmpty());
        eq("servida em /openapi.json", raw("/openapi.json", null).statusCode(), 200);

        System.out.println("exportar e apagar conta (LGPD)");
        R ex = call("GET", "/api/account/export", tokA, null);
        eq("exportação", ex.status, 200);
        check("exportação sem senha nem segredo do webhook", !Json.write(ex.json).contains("pbkdf2") && !Json.write(ex.json).contains(raw.webhookSecret));
        eq("apagar com senha errada = 403", call("DELETE", "/api/auth/account", tokA, Map.of("password", "errada123")).status, 403);
        eq("apagar", call("DELETE", "/api/auth/account", tokA, Map.of("password", "terceira123")).status, 204);
        eq("token da conta apagada", call("GET", "/api/me", tokA, null).status, 401);
        check("dados de A sumiram", app.db.read(() -> app.db.s().agents.isEmpty() && app.db.s().conversations.isEmpty() && app.db.s().requests.isEmpty() && app.db.s().appts.isEmpty()));
        eq("B continua", call("GET", "/api/me", tokB, null).status, 200);

        System.out.println("borda");
        eq("rota inexistente", call("GET", "/nada", null, null).status, 404);
        eq("método errado", call("PATCH", "/api/me", tokB, null).status, 405);
        eq("JSON inválido", call("POST", "/api/auth/login", null, "{oops").status, 400);
        eq("corpo não é objeto", call("POST", "/api/auth/login", null, "[1]").status, 400);
        eq("health", call("GET", "/health", null, null).status, 200);
    }
}
