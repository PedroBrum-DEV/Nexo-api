package br.com.nexo;

import br.com.nexo.Models.Session;
import br.com.nexo.Models.User;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

/** Servidor HTTP (JDK) com roteador, CORS, limites e erros no formato { error }. */
public final class Http {
    private Http() {}

    public static final class ApiException extends RuntimeException {
        public final int status;
        public final String code;                               // para o app reagir sem ler o texto (ex.: plan_limit)
        public ApiException(int status, String message) { this(status, message, null); }
        public ApiException(int status, String message, String code) { super(message); this.status = status; this.code = code; }
    }
    public static ApiException bad(String m) { return new ApiException(400, m); }
    public static ApiException notFound(String m) { return new ApiException(404, m); }
    public static ApiException forbidden(String m) { return new ApiException(403, m); }
    public static ApiException conflict(String m) { return new ApiException(409, m); }
    public static ApiException unauthorized() { return new ApiException(401, "Sessão expirada. Entre de novo."); }

    public interface Handler { void handle(Ctx c) throws Exception; }
    /** Resolve o usuário a partir do token; lança 401 se a sessão não vale. */
    public interface Authenticator { void authenticate(Ctx c); }

    public static final class Ctx {
        public final HttpExchange ex;
        public final Map<String, String> params = new LinkedHashMap<>();
        public final Map<String, String> query = new LinkedHashMap<>();
        public final String method, path, ip;
        public User user;
        public Session session;
        private final int maxBody;
        private Object body;
        private boolean bodyRead;

        Ctx(HttpExchange ex, String ip, int maxBody) {
            this.ex = ex; this.ip = ip; this.maxBody = maxBody;
            this.method = ex.getRequestMethod();
            this.path = ex.getRequestURI().getRawPath();
            String q = ex.getRequestURI().getRawQuery();
            if (q != null) for (String kv : q.split("&")) {
                if (kv.isEmpty()) continue;
                int i = kv.indexOf('=');
                String k = dec(i < 0 ? kv : kv.substring(0, i)), v = i < 0 ? "" : dec(kv.substring(i + 1));
                query.put(k, v);
            }
        }

        public String header(String k) { return ex.getRequestHeaders().getFirst(k); }
        public String bearer() { String h = header("Authorization"); return h != null && h.startsWith("Bearer ") ? h.substring(7).trim() : null; }

        /** Corpo JSON (objeto). Vazio vira mapa vazio. */
        @SuppressWarnings("unchecked")
        public Map<String, Object> obj() {
            if (!bodyRead) {
                bodyRead = true;
                try {
                    byte[] raw = ex.getRequestBody().readNBytes(maxBody + 1);
                    if (raw.length > maxBody) throw new ApiException(413, "Corpo grande demais.");
                    String t = new String(raw, StandardCharsets.UTF_8).trim();
                    body = t.isEmpty() ? new LinkedHashMap<String, Object>() : Json.parse(t);
                } catch (IOException e) { throw bad("Não consegui ler o corpo da requisição."); }
                catch (Json.JsonException e) { throw bad("JSON inválido."); }
            }
            if (!(body instanceof Map)) throw bad("Esperava um objeto JSON.");
            return (Map<String, Object>) body;
        }

        /** Texto do corpo; null se ausente ou se não for texto. */
        public String str(String k) { Object v = obj().get(k); return v instanceof String s ? s : null; }

        public void json(int status, Object o) {
            byte[] b = Json.write(o).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            send(status, b);
        }
        public void html(int status, String s) {
            ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            ex.getResponseHeaders().set("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'");
            send(status, s.getBytes(StandardCharsets.UTF_8));
        }
        public void empty(int status) { send(status, null); }
        /** Resposta com tipo e cabeçalhos próprios (arquivos para baixar, calendário). */
        public void raw(int status, String contentType, byte[] body, Map<String, String> headers) {
            ex.getResponseHeaders().set("Content-Type", contentType);
            if (headers != null) headers.forEach((k, v) -> ex.getResponseHeaders().set(k, v));
            send(status, body);
        }

        private void send(int status, byte[] b) {
            try {
                if (b == null || status == 204) { ex.sendResponseHeaders(status, -1); }
                else { ex.sendResponseHeaders(status, b.length); try (OutputStream o = ex.getResponseBody()) { o.write(b); } }
            } catch (IOException e) { /* o cliente saiu */ }
            finally { ex.close(); }
        }
    }

    static String dec(String s) { return URLDecoder.decode(s, StandardCharsets.UTF_8); }

    private record Route(String method, String[] segs, Handler h, boolean auth, String pattern) {}

    /** Chamado ao fim de cada requisição (métricas, log, alertas). */
    public interface Listener { void done(String method, String route, int status, long ms, String requestId, Throwable error); }

    public static final class Server {
        private final List<Route> routes = new ArrayList<>();
        private final Config cfg;
        private final Authenticator authenticator;
        private HttpServer http;
        public volatile Listener listener = (m, r, st, ms, id, e) -> {};

        public Server(Config cfg, Authenticator a) { this.cfg = cfg; this.authenticator = a; }

        /** "MÉTODO /caminho" de todas as rotas registradas (usado para conferir a documentação). */
        public List<String> routeList() { return routes.stream().map(r -> r.method + " " + r.pattern).toList(); }

        public void add(String method, String pattern, boolean auth, Handler h) { routes.add(new Route(method, split(pattern), h, auth, pattern)); }
        public void get(String p, boolean auth, Handler h) { add("GET", p, auth, h); }
        public void post(String p, boolean auth, Handler h) { add("POST", p, auth, h); }
        public void put(String p, boolean auth, Handler h) { add("PUT", p, auth, h); }
        public void patch(String p, boolean auth, Handler h) { add("PATCH", p, auth, h); }
        public void delete(String p, boolean auth, Handler h) { add("DELETE", p, auth, h); }

        private static String[] split(String p) { return p.replaceAll("^/+|/+$", "").isEmpty() ? new String[0] : p.replaceAll("^/+|/+$", "").split("/"); }

        public int start(int port) throws IOException {
            http = HttpServer.create(new InetSocketAddress(port), 256);
            http.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            http.createContext("/", this::dispatch);
            http.start();
            return http.getAddress().getPort();
        }
        public void stop() { if (http != null) http.stop(0); }

        private String clientIp(HttpExchange ex) {
            if (cfg.trustProxy()) {
                String f = ex.getRequestHeaders().getFirst("X-Forwarded-For");
                if (f != null && !f.isBlank()) return f.split(",")[0].trim();
            }
            return ex.getRemoteAddress().getAddress().getHostAddress();
        }

        private void dispatch(HttpExchange ex) {
            long t0 = System.nanoTime();
            Ctx c = new Ctx(ex, clientIp(ex), ex.getRequestURI().getPath().equals("/api/iris/docs") ? Math.max(cfg.maxBodyBytes(), 3_000_000) : cfg.maxBodyBytes());
            int status = 500;
            String route = "unmatched", reqId = Security.shortId();
            Throwable failure = null;
            try {
                security(ex);
                ex.getResponseHeaders().set("X-Request-Id", reqId);
                String origin = ex.getRequestHeaders().getFirst("Origin");
                List<String> allowed = cfg.corsOrigins();
                if (origin != null && (allowed.isEmpty() || allowed.contains(origin))) {
                    ex.getResponseHeaders().set("Access-Control-Allow-Origin", allowed.isEmpty() ? "*" : origin);
                    if (!allowed.isEmpty()) ex.getResponseHeaders().add("Vary", "Origin");
                    ex.getResponseHeaders().set("Access-Control-Allow-Methods", "GET,POST,PUT,PATCH,DELETE,OPTIONS");
                    ex.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type, Authorization");
                    ex.getResponseHeaders().set("Access-Control-Max-Age", "600");
                }
                if (c.method.equals("OPTIONS")) { c.empty(204); status = 204; return; }

                String[] segs = split(c.path);
                Route hit = null; boolean pathMatched = false;
                for (Route r : routes) {
                    Map<String, String> params = match(r.segs, segs);
                    if (params == null) continue;
                    pathMatched = true;
                    if (!r.method.equals(c.method)) continue;
                    c.params.putAll(params); hit = r; route = r.pattern; break;
                }
                if (hit == null) throw pathMatched ? new ApiException(405, "Método não permitido.") : notFound("Rota não encontrada.");
                if (hit.auth) authenticator.authenticate(c);
                hit.h.handle(c);
                status = c.ex.getResponseCode();
                if (status == -1) throw new IllegalStateException("handler sem resposta");
            } catch (ApiException e) {
                status = e.status;
                if (e.status == 429) ex.getResponseHeaders().set("Retry-After", "60");
                c.json(e.status, e.code == null ? Map.of("error", e.getMessage()) : Map.of("error", e.getMessage(), "code", e.code));
            } catch (Exception e) {
                failure = e;
                System.err.println("[erro " + reqId + "] " + c.method + " " + c.path + ": " + e);
                e.printStackTrace();
                c.json(500, Map.of("error", "Erro interno. Tente de novo em instantes."));
            } finally {
                long ms = (System.nanoTime() - t0) / 1_000_000;
                try { listener.done(c.method, route, failure != null && !(failure instanceof ApiException) ? 500 : status, ms, reqId, failure); } catch (RuntimeException ignore) {}
            }
        }

        private static void security(HttpExchange ex) {
            var h = ex.getResponseHeaders();
            h.set("X-Content-Type-Options", "nosniff");
            h.set("Cache-Control", "no-store");
            h.set("Referrer-Policy", "no-referrer");
            h.set("X-Frame-Options", "DENY");
            h.set("Strict-Transport-Security", "max-age=31536000");
        }

        private static Map<String, String> match(String[] pat, String[] segs) {
            if (pat.length != segs.length) return null;
            Map<String, String> m = new LinkedHashMap<>();
            for (int i = 0; i < pat.length; i++) {
                if (pat[i].startsWith(":")) m.put(pat[i].substring(1), dec(segs[i]));
                else if (!pat[i].equals(segs[i])) return null;
            }
            return m;
        }
    }
}
