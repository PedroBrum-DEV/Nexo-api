package br.com.nexo;

import br.com.nexo.Models.Agent;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.*;

/**
 * Link de videochamada das reuniões. Com GOOGLE_* configurado, cria um evento no Google Agenda com Google Meet (e convida o cliente,
 * se ele deu o e-mail). Sem isso, usa a sala fixa do agente (meetings.link) ou MEET_FALLBACK_LINK. Sem nenhum dos dois, não há link:
 * a IA nunca inventa um.
 */
public final class Meet {
    public record Result(String url, String eventId, String via) {}

    private final Config cfg;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
    private volatile String accessToken = "";
    private volatile long tokenUntil;

    public Meet(Config cfg) { this.cfg = cfg; }

    public boolean google() { return cfg.googleOn(); }

    /** Link fixo configurado (do agente ou global), ou null. */
    public String fixedLink(Agent a) {
        String l = a.meetings != null && a.meetings.link != null && !a.meetings.link.isBlank() ? a.meetings.link : cfg.meetFallbackLink();
        return l == null || l.isBlank() ? null : l;
    }

    /** Cria o link. Nunca lança: em falha do Google cai na sala fixa; sem nada, devolve null. */
    public Result create(Agent a, String title, String description, long startMs, int durMin, String attendeeEmail, ZoneId zone) {
        if (google()) {
            try { return createGoogle(title, description, startMs, durMin, attendeeEmail, zone); }
            catch (Exception e) { System.err.println("[meet] Google Agenda falhou: " + e.getMessage()); }
        }
        String fixed = fixedLink(a);
        return fixed == null ? null : new Result(fixed, null, "link-fixo");
    }

    /** Muda o horário do evento (melhor esforço; quem chama não espera). */
    public void move(String eventId, long startMs, int durMin, ZoneId zone) {
        if (eventId == null || !google()) return;
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("start", when(startMs, zone)); body.put("end", when(startMs + durMin * 60_000L, zone));
            call("PATCH", "/calendars/" + enc(cfg.googleCalendarId()) + "/events/" + enc(eventId) + "?sendUpdates=all", body);
        } catch (Exception e) { System.err.println("[meet] não consegui mover o evento " + eventId + ": " + e.getMessage()); }
    }

    /** Apaga o evento (melhor esforço). */
    public void cancel(String eventId) {
        if (eventId == null || !google()) return;
        try { call("DELETE", "/calendars/" + enc(cfg.googleCalendarId()) + "/events/" + enc(eventId) + "?sendUpdates=all", null); }
        catch (Exception e) { System.err.println("[meet] não consegui apagar o evento " + eventId + ": " + e.getMessage()); }
    }

    // ------------------------------------------------------------------ Google
    @SuppressWarnings("unchecked")
    private Result createGoogle(String title, String description, long startMs, int durMin, String email, ZoneId zone) throws Exception {
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("summary", title); ev.put("description", description);
        ev.put("start", when(startMs, zone)); ev.put("end", when(startMs + durMin * 60_000L, zone));
        if (email != null) ev.put("attendees", List.of(Map.of("email", email)));
        ev.put("conferenceData", Map.of("createRequest", Map.of("requestId", Security.uuid(), "conferenceSolutionKey", Map.of("type", "hangoutsMeet"))));
        String path = "/calendars/" + enc(cfg.googleCalendarId()) + "/events?conferenceDataVersion=1&sendUpdates=" + (email != null ? "all" : "none");
        Map<String, Object> out = (Map<String, Object>) Json.parse(call("POST", path, ev));
        String url = out.get("hangoutLink") instanceof String s ? s : null;
        if (url == null && out.get("conferenceData") instanceof Map<?, ?> cd && cd.get("entryPoints") instanceof List<?> eps)
            for (Object o : eps) if (o instanceof Map<?, ?> ep && "video".equals(ep.get("entryPointType")) && ep.get("uri") instanceof String u) { url = u; break; }
        if (url == null || !url.startsWith("https://")) throw new IllegalStateException("o Google não devolveu o link do Meet");
        return new Result(url, out.get("id") instanceof String id ? id : null, "google");
    }

    private static Map<String, Object> when(long ms, ZoneId z) {
        // RFC 3339 com segundos (OffsetDateTime.toString() corta ":00", e o Google Agenda pede o horário completo)
        return Map.of("dateTime", Instant.ofEpochMilli(ms).atZone(z).toOffsetDateTime().format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME), "timeZone", z.getId());
    }
    private static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20"); }

    private String token() throws Exception {
        long now = System.currentTimeMillis();
        if (!accessToken.isEmpty() && now < tokenUntil - 60_000) return accessToken;
        String form = "client_id=" + enc(cfg.googleClientId()) + "&client_secret=" + enc(cfg.googleClientSecret()) + "&refresh_token=" + enc(cfg.googleRefreshToken()) + "&grant_type=refresh_token";
        HttpRequest rq = HttpRequest.newBuilder(URI.create(cfg.googleTokenUrl())).timeout(Duration.ofSeconds(15)).header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(form)).build();
        HttpResponse<String> res = http.send(rq, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() >= 300) throw new IllegalStateException("o Google recusou o token (" + res.statusCode() + "): confira GOOGLE_REFRESH_TOKEN");
        Map<?, ?> m = (Map<?, ?>) Json.parse(res.body());
        if (!(m.get("access_token") instanceof String t)) throw new IllegalStateException("resposta do Google sem access_token");
        accessToken = t; tokenUntil = now + (m.get("expires_in") instanceof Number n ? n.longValue() : 3000) * 1000L;
        return t;
    }

    private String call(String method, String path, Object body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(cfg.googleApiBase().replaceAll("/+$", "") + path)).timeout(Duration.ofSeconds(20))
            .header("Authorization", "Bearer " + token()).header("Content-Type", "application/json");
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(Json.write(body)));
        HttpResponse<String> res = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() == 401) accessToken = "";
        if (res.statusCode() >= 300 && !(method.equals("DELETE") && res.statusCode() == 410)) throw new IllegalStateException("Google Agenda respondeu " + res.statusCode());
        return res.body();
    }
}
