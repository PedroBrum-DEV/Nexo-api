package br.com.nexo;

import com.sun.net.httpserver.HttpServer;

import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

import static br.com.nexo.RadarTest.*;
import static br.com.nexo.TestMain.*;

/** Google Agenda por conta: ligação, envio, volta e falhas, contra um Google falso que guarda os eventos. */
public class GoogleTest {
    static final Map<String, Map<String, Object>> cal = new ConcurrentHashMap<>();
    static final List<String> log = new CopyOnWriteArrayList<>();
    static volatile String scope = GoogleCal.SCOPE; static volatile boolean revoked, down; static volatile int tokens;
    static Map<String, String> q(String s) { Map<String, String> m = new HashMap<>(); if (s != null) for (String p : s.split("&")) { int i = p.indexOf('='); m.put(p.substring(0, i), URLDecoder.decode(p.substring(i + 1), StandardCharsets.UTF_8)); } return m; }
    static HttpServer google() throws Exception {
        HttpServer g = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0); g.setExecutor(Executors.newCachedThreadPool());
        g.createContext("/token", ex -> {
            Map<String, String> f = q(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            if (revoked || "ruim".equals(f.get("code"))) { PedidoTest.send(ex, 400, "{\"error\":\"invalid_grant\"}"); return; }
            Map<String, Object> o = new HashMap<>(Map.of("access_token", "at" + ++tokens, "expires_in", 3600, "scope", scope)); if (f.containsKey("code")) o.put("refresh_token", "rt-segredo");
            log.add("TOKEN " + f.get("grant_type") + " " + f.get("redirect_uri") + " " + f.get("refresh_token")); PedidoTest.send(ex, 200, Json.write(o));
        });
        g.createContext("/revoke", ex -> { log.add("REVOKE " + new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)); PedidoTest.send(ex, 200, "{}"); });
        g.createContext("/cal/calendars/primary/events", ex -> {
            String m = ex.getRequestMethod(), path = ex.getRequestURI().getPath().replace("/cal/calendars/primary/events", ""), body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String id = path.isEmpty() ? null : path.substring(1); log.add(m + " " + path);
            if (down) { PedidoTest.send(ex, 500, "{}"); return; }
            if (revoked) { PedidoTest.send(ex, 401, "{}"); return; }
            if (m.equals("GET") && id == null) {
                Map<String, String> p = q(ex.getRequestURI().getRawQuery());
                if (!p.containsKey("timeMin")) { PedidoTest.send(ex, 200, "{\"summary\":\"pedro@gmail.com\"}"); return; }
                long a = Instant.parse(p.get("timeMin")).toEpochMilli(), b = Instant.parse(p.get("timeMax")).toEpochMilli();
                List<Object> in = new ArrayList<>(); for (var e : cal.values()) { long s = at(e); if (s >= a && s < b) in.add(e); }
                PedidoTest.send(ex, 200, Json.write(Map.of("items", in))); return;
            }
            if (m.equals("POST")) { Map<String, Object> e = RadarTest.m(Json.parse(body)); if (!String.valueOf(e.get("id")).matches("[0-9a-v]{5,1024}")) { PedidoTest.send(ex, 400, "{}"); return; } if (cal.putIfAbsent((String) e.get("id"), e) != null) { PedidoTest.send(ex, 409, "{}"); return; } PedidoTest.send(ex, 200, body); return; }
            Map<String, Object> e = cal.get(id);
            if (e == null) { PedidoTest.send(ex, 404, "{}"); return; }
            if (m.equals("PUT")) { Map<String, Object> n = RadarTest.m(Json.parse(body)); n.put("id", id); cal.put(id, n); }
            if (m.equals("DELETE")) { if ("cancelled".equals(e.get("status"))) { PedidoTest.send(ex, 410, "{}"); return; } e = new HashMap<>(e); e.put("status", "cancelled"); cal.put(id, e); ex.sendResponseHeaders(204, -1); ex.close(); return; }
            PedidoTest.send(ex, 200, Json.write(cal.get(id)));
        });
        g.start(); return g;
    }
    static long at(Map<String, Object> e) { Map<String, Object> s = RadarTest.m(e.get("start")); return s.get("dateTime") instanceof String d ? OffsetDateTime.parse(d).toInstant().toEpochMilli() : LocalDate.parse((String) s.get("date")).atStartOfDay(ZoneId.of("America/Sao_Paulo")).toInstant().toEpochMilli(); }
    static Map<String, Object> dt(long ms) { return Map.of("dateTime", Instant.ofEpochMilli(ms).toString()); }
    static R post(String path, String tok, Object body, String origin) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).header("Authorization", "Bearer " + tok).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(Json.write(body)));
        if (origin != null) b.header("Origin", origin);
        HttpResponse<String> r = HttpClient.newHttpClient().send(b.build(), HttpResponse.BodyHandlers.ofString()); Object j = Json.parse(r.body()); return new R(r.statusCode(), j instanceof Map<?, ?> ? RadarTest.m(j) : null, j);
    }
    static String state(String tok) throws Exception { R r = post("/api/google/connect", tok, Map.of(), "https://nexo.app"); eq("abre a permissão", r.status(), 200); String u = (String) r.o().get("url"); check("volta para o site", u.contains("redirect_uri=https%3A%2F%2Fnexo.app%2Fgoogle") && u.contains("access_type=offline") && u.contains("calendar.events") && !u.contains("segredo")); return q(u.substring(u.indexOf('?') + 1)).get("state"); }
    static Map<String, Object> agenda(String tok) throws Exception { LocalDate d = LocalDate.now(); R r = call("GET", "/api/agenda?from=" + d.minusDays(5) + "&to=" + d.plusDays(35), tok, null); eq("agenda", r.status(), 200); return r.o(); }
    static Map<String, Object> only(Map<String, Object> a) { return RadarTest.m(l(a.get("meetings")).get(0)); }

    public static void main(String[] a) throws Exception {
        HttpServer g = google(); String b = "http://127.0.0.1:" + g.getAddress().getPort();
        final App first = start(new HashMap<>(Map.of("PUBLIC_URL", "http://127.0.0.1:1", "RADAR_PROVIDER", "simulated", "CORS_ORIGINS", "https://nexo.app", "GOOGLE_CLIENT_ID", "cid", "GOOGLE_CLIENT_SECRET", "segredo", "GOOGLE_TOKEN_URL", b + "/token", "GOOGLE_API_BASE", b + "/cal", "GOOGLE_REVOKE_URL", b + "/revoke")));
        String t = (String) call("POST", "/api/auth/register", null, reg(cpf(951), "g1@exemplo.com", "senha1234")).o().get("token"), t2 = (String) call("POST", "/api/auth/register", null, reg(cpf(952), "g2@exemplo.com", "senha1234")).o().get("token");
        long h = 3_600_000L, start = Instant.now().plus(Duration.ofDays(2)).truncatedTo(java.time.temporal.ChronoUnit.HOURS).toEpochMilli();
        System.out.println("conectar");
        String id = (String) call("POST", "/api/meetings", t, Map.of("title", "Proposta", "start", start)).o().get("id");
        eq("sem ligação: só o Nexo", RadarTest.m(agenda(t).get("google")).get("connected"), false); eq("nada foi ao Google", cal.size(), 0);
        eq("origem estranha recusada", post("/api/google/connect", t, Map.of(), "https://golpe.com").status(), 400);
        eq("a volta de um não serve para outro", post("/api/google/finish", t2, Map.of("code", "ok", "state", state(t)), null).status(), 400);
        eq("código recusado", post("/api/google/finish", t, Map.of("code", "ruim", "state", state(t)), null).status(), 400);
        scope = "openid"; R r = post("/api/google/finish", t, Map.of("code", "ok", "state", state(t)), null); check("sem a permissão do calendário, explica", r.status() == 400 && Json.write(r.json()).contains("permissão do calendário")); scope = GoogleCal.SCOPE;
        String st = state(t); r = post("/api/google/finish", t, Map.of("code", "ok", "state", st), null); eq("conecta e mostra a conta", r.o().get("email"), "pedro@gmail.com");
        eq("o mesmo código não vale duas vezes", post("/api/google/finish", t, Map.of("code", "ok", "state", st), null).status(), 400);
        waitFor(() -> cal.size() == 1); check("a reunião que já existia foi para o Google", cal.containsKey(GoogleCal.eventId(id)));
        check("acesso guardado criptografado", first.db.read(() -> first.db.s().googleLinks.values().stream().noneMatch(x -> x.token.contains("segredo") || new String(Base64.getDecoder().decode(x.token), StandardCharsets.ISO_8859_1).contains("rt-"))));
        check("exportação sem o acesso", !call("GET", "/api/account/export", t, null).json().toString().contains(first.db.read(() -> first.db.s().googleLinks.values().iterator().next().token)));

        System.out.println("Nexo -> Google");
        String ev = GoogleCal.eventId(id);
        call("PUT", "/api/meetings/" + id, t, Map.of("start", start + h, "place", "Sala 2")); waitFor(() -> at(cal.get(ev)) == start + h); eq("remarcou no Google", cal.get(ev).get("location"), "Sala 2");
        call("PUT", "/api/meetings/" + id, t, Map.of("status", "cancelada")); waitFor(() -> "cancelled".equals(cal.get(ev).get("status"))); check("cancelou no Google", true);
        call("PUT", "/api/meetings/" + id, t, Map.of("status", "marcada")); waitFor(() -> "confirmed".equals(cal.get(ev).get("status"))); check("desfazer traz de volta", true);

        System.out.println("Google -> Nexo");
        cal.put("abc12", new HashMap<>(Map.of("id", "abc12", "status", "confirmed", "summary", "Dentista", "htmlLink", "https://calendar.google.com/x", "start", dt(start + 3 * h), "end", dt(start + 4 * h))));
        cal.put("dia12", new HashMap<>(Map.of("id", "dia12", "status", "confirmed", "summary", "Feriado", "start", Map.of("date", LocalDate.now().plusDays(3).toString()), "end", Map.of("date", LocalDate.now().plusDays(4).toString()))));
        cal.put("nao12", new HashMap<>(Map.of("id", "nao12", "status", "confirmed", "summary", "Recusado", "start", dt(start), "end", dt(start + h), "attendees", List.of(Map.of("self", true, "responseStatus", "declined")))));
        Map<String, Object> ag = agenda(t); eq("mostra os outros compromissos, sem os recusados", l(ag.get("events")).size(), 2); check("a reunião do Nexo não aparece duas vezes", l(ag.get("meetings")).size() == 1 && !Json.write(ag.get("events")).contains("Proposta"));
        check("dia inteiro vem por data", Json.write(ag.get("events")).contains("\"day\":\"" + LocalDate.now().plusDays(3)));
        Map<String, Object> e = new HashMap<>(cal.get(ev)); e.put("start", dt(start + 5 * h)); e.put("end", dt(start + 5 * h + h / 2)); e.put("summary", "Reunião final"); cal.put(ev, e);
        ag = agenda(t); eq("mudou no Google, mudou aqui", only(ag).get("start"), start + 5 * h); eq("duração", only(ag).get("durationMin"), 30L); eq("assunto", only(ag).get("title"), "Reunião final");
        waitFor(() -> Json.write(cal.get(ev)).contains("\"nexoStart\":\"" + (start + 5 * h))); check("e o Google fica acertado", true);
        long far = start + 90 * 24 * h; e = new HashMap<>(cal.get(ev)); e.put("start", dt(far)); e.put("end", dt(far + h)); cal.put(ev, e);
        eq("movida para outro mês sai deste período", l(agenda(t).get("meetings")).size(), 0); eq("e fica no dia novo", l(call("GET", "/api/meetings", t, null).json()).stream().map(o -> RadarTest.m(o).get("start")).toList(), List.of(far));
        call("PUT", "/api/meetings/" + id, t, Map.of("start", start)); waitFor(() -> at(cal.get(ev)) == start); Thread.sleep(150);
        e = new HashMap<>(cal.get(ev)); e.put("status", "cancelled"); cal.put(ev, e); eq("apagada no Google, cancelada aqui", only(agenda(t)).get("status"), "cancelada");

        System.out.println("falhas");
        down = true; String id2 = (String) call("POST", "/api/meetings", t, Map.of("title", "Visita", "start", start + h)).o().get("id"); Thread.sleep(200);
        ag = agenda(t); check("Google fora do ar: a agenda do Nexo segue e avisa", l(ag.get("meetings")).size() == 2 && RadarTest.m(ag.get("google")).get("error") != null && Boolean.TRUE.equals(RadarTest.m(ag.get("google")).get("connected")));
        down = false; agenda(t); waitFor(() -> cal.containsKey(GoogleCal.eventId(id2))); check("voltou: a reunião pendente foi enviada", true);
        call("DELETE", "/api/meetings/" + id2, t, null); waitFor(() -> "cancelled".equals(cal.get(GoogleCal.eventId(id2)).get("status"))); check("apagar no Nexo apaga no Google", true);
        revoked = true; ag = agenda(t); check("permissão retirada: pede para conectar de novo", Boolean.TRUE.equals(RadarTest.m(ag.get("google")).get("broken")) && Boolean.FALSE.equals(RadarTest.m(ag.get("google")).get("connected"))); revoked = false;
        post("/api/google/finish", t, Map.of("code", "ok", "state", state(t)), null); eq("reconectar resolve", RadarTest.m(agenda(t).get("google")).get("connected"), true);
        eq("desligar", call("DELETE", "/api/google", t, null).status(), 204); waitFor(() -> log.stream().anyMatch(x -> x.equals("REVOKE token=rt-segredo"))); eq("desligado", RadarTest.m(agenda(t).get("google")).get("connected"), false); eq("a outra conta nunca viu nada", l(agenda(t2).get("events")).size(), 0);
        first.stop();
        App app = start(new HashMap<>(Map.of("PUBLIC_URL", "http://127.0.0.1:1", "RADAR_PROVIDER", "simulated")));
        t = (String) call("POST", "/api/auth/register", null, reg(cpf(953), "g3@exemplo.com", "senha1234")).o().get("token");
        eq("sem a chave no servidor, não oferece", RadarTest.m(agenda(t).get("google")).get("available"), false); app.stop(); g.stop(0);
        System.out.println("\n" + TestMain.pass + " ok, " + TestMain.fail + " com erro"); System.exit(TestMain.fail == 0 ? 0 : 1);
    }
}
