package br.com.nexo;

import br.com.nexo.Http.Ctx;
import br.com.nexo.Models.*;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

import static br.com.nexo.Http.*;

/**
 * Google Agenda de cada usuário. A pessoa conecta a conta uma vez e, a partir daí:
 * - reunião criada, mudada ou cancelada no Nexo (inclusive pela Íris) vai para a agenda do Google na hora;
 * - reunião do Nexo mudada ou apagada no Google muda aqui também;
 * - os outros compromissos do Google aparecem no calendário do Nexo, só para ver. Eles não são gravados.
 * O evento guarda o horário que o Nexo escreveu: se o horário atual é outro, foi a pessoa que mexeu no Google.
 */
public final class GoogleCal {
    static final String SCOPE = "https://www.googleapis.com/auth/calendar.events";
    private record State(String owner, String redirect, long until) {}
    private record Access(String token, long until) {}
    /** O acesso foi retirado ou venceu: só a pessoa resolve, conectando de novo. */
    private static final class Expired extends RuntimeException { Expired() { super("acesso ao Google retirado ou vencido"); } }
    private static final class Status extends RuntimeException { final int code; Status(int code) { super("Google Agenda respondeu " + code); this.code = code; } }

    private final App app;
    private final Db db;
    private final Config cfg;
    private final byte[] key;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
    private final Map<String, State> states = new ConcurrentHashMap<>();
    private final Map<String, Access> access = new ConcurrentHashMap<>();
    private final Set<String> dirty = ConcurrentHashMap.newKeySet();              // reuniões ainda não confirmadas no Google
    private final Map<String, ReentrantLock> locks = new ConcurrentHashMap<>();   // um envio por conta de cada vez

    GoogleCal(App app) {
        this.app = app; this.db = app.db; this.cfg = app.cfg;
        try { key = MessageDigest.getInstance("SHA-256").digest(("nexo-google-v1:" + cfg.jwtSecret()).getBytes(StandardCharsets.UTF_8)); } catch (java.security.GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    public void routes(Server s) {
        s.post("/api/google/connect", true, this::connect);
        s.post("/api/google/finish", true, this::finish);
        s.delete("/api/google", true, c -> { unlink(c.user.document); c.empty(204); });
    }
    boolean available() { return !cfg.googleClientId().isEmpty() && !cfg.googleClientSecret().isEmpty(); }
    private GoogleLink link(String owner) { return db.read(() -> db.s().googleLinks.get(owner)); }
    Map<String, Object> status(String owner) {
        GoogleLink l = link(owner); Map<String, Object> m = new LinkedHashMap<>();
        m.put("available", available()); m.put("connected", l != null && !l.broken); m.put("broken", l != null && l.broken); m.put("email", l == null ? null : l.email);
        return m;
    }

    // ------------------------------------------------------------------ conectar
    private void connect(Ctx c) {
        if (!available()) throw new ApiException(503, "A ligação com o Google ainda não foi configurada no servidor.");
        String origin = c.header("Origin");
        // o Google devolve a pessoa para o site do Nexo; a volta só vale para quem começou, na mesma conta
        if (origin == null || !origin.matches("https?://[^/\\s]+") || !(cfg.corsOrigins().contains(origin) || cfg.corsOrigins().isEmpty() || cfg.corsOrigins().contains("*"))) throw bad("Conecte pelo site do Nexo, no navegador.");
        long now = System.currentTimeMillis();
        states.values().removeIf(s -> s.until < now);
        if (app.limiter.limited("google:" + c.user.document, 20, 3_600_000)) throw new ApiException(429, "Muitas tentativas. Espere um pouco.");
        String state = Security.token(), redirect = origin + "/google";
        states.put(state, new State(c.user.document, redirect, now + 15 * 60_000));
        Map<String, String> q = new LinkedHashMap<>();
        q.put("client_id", cfg.googleClientId()); q.put("redirect_uri", redirect); q.put("response_type", "code"); q.put("scope", SCOPE);
        q.put("access_type", "offline"); q.put("prompt", "consent"); q.put("state", state);
        if (c.user.email != null) q.put("login_hint", c.user.email);
        c.json(200, Map.of("url", cfg.googleAuthUrl() + "?" + form(q)));
    }

    private void finish(Ctx c) {
        String code = c.str("code"), state = c.str("state"), owner = c.user.document;
        State s = state == null ? null : states.remove(state);
        if (s == null || code == null || !s.owner.equals(owner) || s.until < System.currentTimeMillis()) throw bad("Esta ligação venceu ou começou em outra conta. Tente conectar de novo.");
        Map<String, Object> t;
        try { t = token(Map.of("code", code, "grant_type", "authorization_code", "redirect_uri", s.redirect)); }
        catch (Expired e) { throw bad("O Google não aceitou a ligação. Tente conectar de novo."); }
        catch (Exception e) { System.err.println("[google] conectar: " + e.getMessage()); throw new ApiException(502, "O Google não respondeu agora. Tente de novo em instantes."); }
        if (!Arrays.asList(String.valueOf(t.get("scope")).split(" ")).contains(SCOPE)) throw bad("Falta a permissão do calendário. Conecte de novo e deixe marcada a opção de ver e editar eventos.");
        if (!(t.get("refresh_token") instanceof String refresh)) throw bad("O Google não liberou o acesso contínuo. Tente conectar de novo.");
        GoogleLink l = new GoogleLink(); l.owner = owner; l.at = System.currentTimeMillis(); l.token = Base64.getEncoder().encodeToString(Crypt.encrypt(key, refresh.getBytes(StandardCharsets.UTF_8)));
        keep(owner, t);
        // o nome da agenda principal é o e-mail da conta: mostra qual foi conectada, sem pedir outra permissão
        try { l.email = call(owner, "GET", "/events?maxResults=1&fields=summary", null).get("summary") instanceof String e ? e : null; }
        catch (Exception e) { access.remove(owner); System.err.println("[google] conferir a conta: " + e.getMessage()); throw new ApiException(502, "Conectei, mas o Google Agenda não respondeu. Confira se a API do Google Agenda está ativada e tente de novo."); }
        db.tx(() -> { db.s().googleLinks.put(owner, l); });
        Thread.startVirtualThread(() -> pushAll(owner));
        c.json(200, status(owner));
    }

    /** Desliga e retira a permissão no Google. As reuniões que já estão lá continuam. */
    void unlink(String owner) {
        GoogleLink l = link(owner); access.remove(owner);
        if (l == null) return;
        db.tx(() -> { db.s().googleLinks.remove(owner); });
        Thread.startVirtualThread(() -> {
            try { http.send(HttpRequest.newBuilder(URI.create(cfg.googleRevokeUrl())).timeout(Duration.ofSeconds(10)).header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(form(Map.of("token", open(l))))).build(), HttpResponse.BodyHandlers.discarding()); }
            catch (Exception e) { System.err.println("[google] retirar a permissão: " + e.getMessage()); }
        });
    }

    // ------------------------------------------------------------------ Nexo -> Google
    /** Chamado a cada mudança de reunião. Não segura a tela; se falhar, a próxima abertura da agenda tenta de novo. */
    void push(String owner, String id) {
        GoogleLink l = link(owner);
        if (l == null || l.broken) return;
        dirty.add(id);
        Thread.startVirtualThread(() -> send(owner, id));
    }
    void drop(String owner, String id) {
        GoogleLink l = link(owner);
        if (l == null || l.broken) return;
        Thread.startVirtualThread(() -> { try { erase(owner, id); } catch (Exception e) { fail(owner, e); } });
    }
    private void pushAll(String owner) {
        long now = System.currentTimeMillis();
        List<String> ids = db.read(() -> db.s().meetings.values().stream().filter(m -> m.owner.equals(owner) && m.status.equals("marcada") && m.startAt + m.durMin * 60_000L > now).sorted(Comparator.comparingLong(m -> m.startAt)).limit(100).map(m -> m.id).toList());
        for (String id : ids) if (!send(owner, id)) return;
    }
    private boolean send(String owner, String id) {
        ReentrantLock lock = locks.computeIfAbsent(owner, k -> new ReentrantLock()); lock.lock();
        try {
            Meeting m = db.read(() -> { Meeting x = db.s().meetings.get(id); return x == null ? null : x.copy(); });
            if (m == null || !m.status.equals("marcada")) erase(owner, id);
            else {
                Map<String, Object> ev = event(m);
                try { call(owner, "PUT", "/events/" + eventId(id), ev); }
                catch (Status e) {
                    if (e.code != 404 && e.code != 410) throw e;
                    ev.put("id", eventId(id)); call(owner, "POST", "/events", ev);
                }
            }
            // mudou de novo enquanto enviava: o próximo envio, que está na fila, cuida
            if (db.read(() -> { Meeting x = db.s().meetings.get(id); return x == null || m == null || x.updatedAt == m.updatedAt; })) dirty.remove(id);
            return true;
        } catch (Exception e) { fail(owner, e); return false; }
        finally { lock.unlock(); }
    }
    private void erase(String owner, String id) throws Exception {
        try { call(owner, "DELETE", "/events/" + eventId(id), null); } catch (Status e) { if (e.code != 404 && e.code != 410) throw e; }
    }
    private void fail(String owner, Exception e) {
        System.err.println("[google] " + e.getMessage());
        if (e instanceof Expired) { access.remove(owner); db.tx(() -> { GoogleLink l = db.s().googleLinks.get(owner); if (l != null) l.broken = true; }); }
    }

    /** O id do evento sai do id da reunião (o Google aceita de 0 a 9 e de a a v). Assim nunca nasce evento repetido. */
    static String eventId(String meeting) { return "nego" + HexFormat.of().formatHex(meeting.getBytes(StandardCharsets.UTF_8)); }
    private static String meetingId(String event) {
        if (event == null || !event.matches("nego(?:[0-9a-f]{2})+")) return null;
        return new String(HexFormat.of().parseHex(event.substring(4)), StandardCharsets.UTF_8);
    }
    private Map<String, Object> event(Meeting m) {
        Prospect p = m.prospectId == null ? null : db.read(() -> db.s().prospects.get(m.prospectId));
        String title = p != null && !m.title.contains(p.name) ? m.title + " - " + p.name : m.title;
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("status", "confirmed"); e.put("summary", title); e.put("location", m.place == null ? "" : m.place); e.put("description", m.notes == null ? "" : m.notes);
        e.put("start", when(m.startAt)); e.put("end", when(m.startAt + m.durMin * 60_000L)); e.put("reminders", Map.of("useDefault", true));
        e.put("extendedProperties", Map.of("private", Map.of("nexoStart", "" + m.startAt, "nexoMin", "" + m.durMin, "nexoTitle", title)));
        return e;
    }
    private Map<String, Object> when(long ms) { return Map.of("dateTime", Instant.ofEpochMilli(ms).atZone(app.zone).toOffsetDateTime().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME), "timeZone", app.zone.getId()); }

    // ------------------------------------------------------------------ Google -> Nexo
    /** Lê o período no Google, acerta as reuniões do Nexo que mudaram lá e devolve os outros compromissos. Nunca lança: sem Google, a agenda do Nexo segue valendo. */
    @SuppressWarnings("unchecked")
    List<Map<String, Object>> pull(String owner, long from, long to, Map<String, Object> status) {
        GoogleLink l = link(owner);
        if (l == null || l.broken || !available()) return List.of();
        List<Map<String, Object>> out = new ArrayList<>(); Set<String> seen = new HashSet<>();
        try {
            String page = null;
            for (int i = 0; i < 4; i++) {
                Map<String, String> q = new LinkedHashMap<>();
                q.put("timeMin", Instant.ofEpochMilli(from).toString()); q.put("timeMax", Instant.ofEpochMilli(to).toString()); q.put("singleEvents", "true"); q.put("showDeleted", "true"); q.put("maxResults", "250");
                q.put("fields", "nextPageToken,items(id,status,summary,location,htmlLink,hangoutLink,start,end,attendees(self,responseStatus),extendedProperties/private)");
                if (page != null) q.put("pageToken", page);
                Map<String, Object> r = call(owner, "GET", "/events?" + form(q), null);
                for (Object o : r.get("items") instanceof List<?> x ? x : List.of()) {
                    Map<String, Object> ev = (Map<String, Object>) o; String id = meetingId((String) ev.get("id"));
                    Meeting m = id == null ? null : db.read(() -> { Meeting x = db.s().meetings.get(id); return x == null || !x.owner.equals(owner) ? null : x.copy(); });
                    if (m != null) { seen.add(id); settle(owner, m, ev); continue; }
                    Map<String, Object> v = view(ev);
                    if (v != null) out.add(v);
                }
                page = r.get("nextPageToken") instanceof String p ? p : null;
                if (page == null) break;
            }
            // reuniões do Nexo que não vieram: ou nunca foram enviadas, ou foram para outro período
            long now = System.currentTimeMillis();
            List<Meeting> rest = page != null ? List.of() : db.read(() -> db.s().meetings.values().stream().filter(m -> m.owner.equals(owner) && m.status.equals("marcada") && !seen.contains(m.id) && m.startAt >= from && m.startAt < to && m.startAt + m.durMin * 60_000L > now).limit(30).map(Meeting::copy).toList());
            for (Meeting m : rest) {
                if (dirty.contains(m.id)) { send(owner, m.id); continue; }
                try { settle(owner, m, call(owner, "GET", "/events/" + eventId(m.id), null)); }
                catch (Status e) { if (e.code != 404) throw e; send(owner, m.id); }
            }
        } catch (Exception e) {
            fail(owner, e);
            status.putAll(status(owner));
            if (!(e instanceof Expired)) status.put("error", "O Google Agenda não respondeu agora. Mostrando só as reuniões do Nexo.");
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private void settle(String owner, Meeting m, Map<String, Object> ev) {
        boolean gone = "cancelled".equals(ev.get("status"));
        if (dirty.contains(m.id)) { send(owner, m.id); return; }
        if (m.status.equals("cancelada")) { if (!gone) { dirty.add(m.id); send(owner, m.id); } return; }
        if (gone) { change(m, x -> x.status = "cancelada"); return; }
        Map<String, Object> mine = ev.get("extendedProperties") instanceof Map<?, ?> x && x.get("private") instanceof Map<?, ?> p ? (Map<String, Object>) p : Map.of();
        Long start = millis(ev.get("start")), end = millis(ev.get("end")); String title = ev.get("summary") instanceof String t && !t.isBlank() ? t.strip() : m.title;
        Map<String, Object> want = event(m); Map<String, Object> last = (Map<String, Object>) ((Map<String, Object>) want.get("extendedProperties")).get("private");
        if (!last.equals(mine)) { dirty.add(m.id); send(owner, m.id); return; }                       // o Nexo mudou e o Google não soube
        if (start == null || end == null) return;                                                     // virou evento de dia inteiro no Google: mantém o horário daqui
        int min = (int) Math.max(5, Math.min(1440, (end - start) / 60_000));
        boolean moved = start != m.startAt || min != m.durMin, renamed = !title.equals(mine.get("nexoTitle"));
        if (!moved && !renamed) return;
        change(m, x -> { x.startAt = start; x.durMin = min; if (renamed) x.title = title.length() > 120 ? title.substring(0, 120) : title; });
        push(owner, m.id);                                                                            // regrava o horário escrito pelo Nexo
    }
    /** Só aplica se a reunião não mudou aqui no meio do caminho. */
    private void change(Meeting seen, java.util.function.Consumer<Meeting> f) {
        db.tx(() -> {
            Meeting now = db.s().meetings.get(seen.id);
            if (now == null || now.updatedAt != seen.updatedAt) return;
            Meeting x = now.copy(); f.accept(x); x.updatedAt = Math.max(System.currentTimeMillis(), now.updatedAt + 1); db.s().meetings.put(x.id, x);
        });
    }
    private static Long millis(Object t) { try { return t instanceof Map<?, ?> m && m.get("dateTime") instanceof String s ? OffsetDateTime.parse(s).toInstant().toEpochMilli() : null; } catch (RuntimeException e) { return null; } }

    /** Compromisso do Google para mostrar no calendário. Recusado ou apagado não aparece. */
    private static Map<String, Object> view(Map<String, Object> ev) {
        if ("cancelled".equals(ev.get("status"))) return null;
        if (ev.get("attendees") instanceof List<?> l) for (Object a : l) if (a instanceof Map<?, ?> p && Boolean.TRUE.equals(p.get("self")) && "declined".equals(p.get("responseStatus"))) return null;
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", ev.get("id")); v.put("title", ev.get("summary") instanceof String s && !s.isBlank() ? s : "Sem título"); v.put("place", ev.get("location")); v.put("url", https(ev.get("htmlLink"))); v.put("meet", https(ev.get("hangoutLink")));
        Long a = millis(ev.get("start")), b = millis(ev.get("end"));
        if (a != null && b != null) { v.put("start", a); v.put("end", b); return v; }
        if (ev.get("start") instanceof Map<?, ?> s && s.get("date") instanceof String d && ev.get("end") instanceof Map<?, ?> e && e.get("date") instanceof String f) { v.put("day", d); v.put("until", f); return v; }   // dia inteiro; until não entra
        return null;
    }
    private static String https(Object o) { return o instanceof String s && s.startsWith("https://") ? s : null; }

    // ------------------------------------------------------------------ chamadas
    private String open(GoogleLink l) {
        try { return new String(Crypt.decrypt(key, Base64.getDecoder().decode(l.token)), StandardCharsets.UTF_8); } catch (RuntimeException e) { throw new Expired(); }   // JWT_SECRET trocado
    }
    private void keep(String owner, Map<String, Object> t) { access.put(owner, new Access((String) t.get("access_token"), System.currentTimeMillis() + (t.get("expires_in") instanceof Number n ? n.longValue() : 3000) * 1000L)); }
    private String bearer(String owner) throws Exception {
        Access a = access.get(owner);
        if (a != null && a.until - 60_000 > System.currentTimeMillis()) return a.token;
        GoogleLink l = link(owner);
        if (l == null) throw new Expired();
        keep(owner, token(Map.of("refresh_token", open(l), "grant_type", "refresh_token")));
        return access.get(owner).token;
    }
    @SuppressWarnings("unchecked")
    private Map<String, Object> token(Map<String, String> p) throws Exception {
        Map<String, String> f = new LinkedHashMap<>(p); f.put("client_id", cfg.googleClientId()); f.put("client_secret", cfg.googleClientSecret());
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(cfg.googleTokenUrl())).timeout(Duration.ofSeconds(12)).header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(form(f))).build(), HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() == 400 && r.body().contains("invalid_grant")) throw new Expired();
        if (r.statusCode() >= 300) throw new IllegalStateException("o Google recusou o pedido de acesso (" + r.statusCode() + "). Confira GOOGLE_CLIENT_ID e GOOGLE_CLIENT_SECRET");
        Map<String, Object> m = (Map<String, Object>) Json.parse(r.body());
        if (!(m.get("access_token") instanceof String)) throw new IllegalStateException("resposta do Google sem access_token");
        return m;
    }
    @SuppressWarnings("unchecked")
    private Map<String, Object> call(String owner, String method, String path, Object body) throws Exception {
        for (int i = 0; ; i++) {
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(cfg.googleApiBase().replaceAll("/+$", "") + "/calendars/primary" + path)).timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + bearer(owner)).header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(Json.write(body))).build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() == 401 && i == 0) { access.remove(owner); continue; }
            if (r.statusCode() == 401) throw new Expired();
            if (r.statusCode() >= 300) throw new Status(r.statusCode());
            return r.body() == null || r.body().isBlank() ? Map.of() : (Map<String, Object>) Json.parse(r.body());
        }
    }
    private static String form(Map<String, String> m) { StringBuilder b = new StringBuilder(); m.forEach((k, v) -> b.append(b.isEmpty() ? "" : "&").append(k).append('=').append(URLEncoder.encode(v, StandardCharsets.UTF_8).replace("+", "%20"))); return b.toString(); }
}
