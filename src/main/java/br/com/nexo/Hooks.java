package br.com.nexo;

import br.com.nexo.Models.User;

import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/** Webhooks de saída: avisa o sistema do cliente (CRM, planilha, automação) quando algo acontece, com assinatura HMAC. */
public final class Hooks {
    private final App app;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).followRedirects(HttpClient.Redirect.NEVER).build();

    public Hooks(App app) { this.app = app; }

    /** Recusa endereços que levam à rede interna do servidor (SSRF). Lança ApiException 400. */
    public static void checkUrl(String url, boolean allowPrivate) {
        URI u;
        try { u = URI.create(url); } catch (RuntimeException e) { throw Http.bad("Endereço inválido."); }
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase();
        if (u.getHost() == null || u.getUserInfo() != null) throw Http.bad("Endereço inválido.");
        if (!scheme.equals("https") && !(allowPrivate && scheme.equals("http"))) throw Http.bad("Use um endereço https://.");
        if (url.length() > 500) throw Http.bad("Endereço longo demais.");
        if (allowPrivate) return;
        try {
            for (InetAddress a : InetAddress.getAllByName(u.getHost())) {
                byte[] b = a.getAddress();
                boolean cgnat = b.length == 4 && (b[0] & 0xff) == 100 && (b[1] & 0xc0) == 64;
                boolean ula = b.length == 16 && (b[0] & 0xfe) == 0xfc;
                boolean zero = b.length == 4 && b[0] == 0;
                if (a.isLoopbackAddress() || a.isAnyLocalAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress() || a.isMulticastAddress() || cgnat || ula || zero)
                    throw Http.bad("Esse endereço aponta para uma rede interna e não é permitido.");
            }
        } catch (java.net.UnknownHostException e) { throw Http.bad("Não encontrei esse endereço na internet."); }
    }

    public static String newSecret() { return "whsec_" + Security.token(); }

    /** Envia em segundo plano, com até 3 tentativas. */
    public void emit(String owner, String event, Map<String, Object> data) {
        String[] cfg = app.db.read(() -> { User u = app.db.s().users.get(owner); return u == null || u.hookUrl == null || !app.plans.has(u, "webhooks") ? null : new String[]{u.hookUrl, u.hookSecret}; });
        if (cfg == null) return;
        Thread.startVirtualThread(() -> {
            String result = "";
            String id = Security.uuid();
            for (int attempt = 1; attempt <= 3; attempt++) {
                result = deliver(cfg[0], cfg[1], event, id, data);
                if (result.startsWith("2")) break;
                if (attempt < 3) try { Thread.sleep((long) app.cfg.hookRetryMs() * attempt * attempt); } catch (InterruptedException e) { return; }
            }
            String r = result;
            app.metrics.inc("nexo_webhook_deliveries_total{result=\"" + (r.startsWith("2") ? "ok" : "fail") + "\"}");
            app.db.tx(() -> { User u = app.db.s().users.get(owner); if (u != null && cfg[0].equals(u.hookUrl)) { u.hookLast = r; u.hookLastAt = System.currentTimeMillis(); } });
        });
    }

    /** Uma entrega. Devolve o código HTTP ("200") ou "falhou: motivo". */
    public String deliver(String url, String secret, String event, String id, Map<String, Object> data) {
        try {
            checkUrl(url, app.cfg.allowPrivateHooks());
            Map<String, Object> env = new LinkedHashMap<>();
            env.put("id", id); env.put("event", event); env.put("at", java.time.Instant.now().toString()); env.put("data", data);
            String body = Json.write(env);
            HttpRequest r = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json").header("User-Agent", "Nexo-Webhooks/1")
                .header("X-Nexo-Event", event).header("X-Nexo-Delivery", id).header("X-Nexo-Signature", "sha256=" + Security.hmacSha256Hex(secret, body))
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            HttpResponse<Void> res = http.send(r, HttpResponse.BodyHandlers.discarding());
            return String.valueOf(res.statusCode());
        } catch (Http.ApiException e) { return "falhou: " + e.getMessage();
        } catch (Exception e) { return "falhou: " + e.getClass().getSimpleName(); }
    }
}
