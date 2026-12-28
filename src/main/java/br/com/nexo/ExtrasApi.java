package br.com.nexo;

import br.com.nexo.Http.Ctx;
import br.com.nexo.Models.*;

import java.util.*;

import static br.com.nexo.Http.*;

/** Avisos (dentro do app, e-mail, push), calendário (ICS) e webhooks de saída. */
public final class ExtrasApi {
    private final App app;
    private final Db db;

    public ExtrasApi(App app) { this.app = app; this.db = app.db; }

    public void routes(Server s) {
        s.get("/api/notifications", true, this::list);
        s.post("/api/notifications/read", true, this::read);
        s.get("/api/me/notifications", true, c -> c.json(200, db.read(() -> c.user.notify)));
        s.put("/api/me/notifications", true, this::prefs);
        s.post("/api/me/push-token", true, this::addToken);
        s.delete("/api/me/push-token", true, this::removeToken);
        s.get("/api/calendar/ics-link", true, c -> { app.plans.require(c.user, "calendar"); c.json(200, Map.of("url", icsUrl(icsToken(c.user, false)))); });
        s.post("/api/calendar/ics-link/rotate", true, c -> { app.plans.require(c.user, "calendar"); c.json(200, Map.of("url", icsUrl(icsToken(c.user, true)))); });
        s.get("/calendar/:file", false, this::ics);
        s.get("/api/integrations/webhook", true, this::hookGet);
        s.put("/api/integrations/webhook", true, this::hookPut);
        s.post("/api/integrations/webhook/rotate-secret", true, this::hookRotate);
        s.post("/api/integrations/webhook/test", true, this::hookTest);
    }

    // ---------------------------------------------------------------- calendário (ICS): o Google Agenda, o Outlook e o Apple Calendário assinam por link
    private String icsToken(User u, boolean rotate) {
        return db.tx(() -> { if (u.icsToken == null || rotate) u.icsToken = Security.token(); return u.icsToken; });
    }
    private String icsUrl(String token) { return app.cfg.publicUrl().replaceAll("/+$", "") + "/calendar/" + token + ".ics"; }

    private static String esc(String t) { return t == null ? "" : t.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace("\r", "").replace("\n", "\\n"); }
    /** Dobra linhas com mais de 75 bytes, como a RFC 5545 pede. */
    private static void line(StringBuilder b, String l) {
        byte[] raw = l.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (raw.length <= 75) { b.append(l).append("\r\n"); return; }
        StringBuilder cur = new StringBuilder(); int bytes = 0; boolean first = true;
        for (int i = 0; i < l.length(); ) {
            int cp = l.codePointAt(i); String ch = new String(Character.toChars(cp)); int n = ch.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            if (bytes + n > (first ? 75 : 74)) { b.append(first ? "" : " ").append(cur).append("\r\n"); cur.setLength(0); bytes = 0; first = false; }
            cur.append(ch); bytes += n; i += Character.charCount(cp);
        }
        if (cur.length() > 0) b.append(first ? "" : " ").append(cur).append("\r\n");
    }

    private void ics(Ctx c) {
        if (app.limiter.limited("ics:" + c.ip, 120, 60_000)) throw new ApiException(429, "Muitos pedidos.");
        String f = c.params.get("file");
        if (f == null || !f.endsWith(".ics")) throw notFound("Rota não encontrada.");
        String token = f.substring(0, f.length() - 4);
        String body = db.read(() -> {
            User u = db.s().users.values().stream().filter(x -> Security.safeEquals(x.icsToken, token)).findFirst().orElse(null);
            if (u == null || !app.plans.has(u, "calendar")) return null;
            StringBuilder b = new StringBuilder();
            line(b, "BEGIN:VCALENDAR"); line(b, "VERSION:2.0"); line(b, "PRODID:-//Nexo//Agenda//PT-BR"); line(b, "CALSCALE:GREGORIAN"); line(b, "METHOD:PUBLISH");
            line(b, "X-WR-CALNAME:Nexo"); line(b, "REFRESH-INTERVAL;VALUE=DURATION:PT1H"); line(b, "X-PUBLISHED-TTL:PT1H"); line(b, "X-WR-TIMEZONE:" + app.zone);
            java.time.format.DateTimeFormatter f2 = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(java.time.ZoneOffset.UTC);
            long now = System.currentTimeMillis(), cutoff = now - 30L * 86_400_000L;
            String stamp = f2.format(java.time.Instant.ofEpochMilli(now));
            for (Appt a : db.s().appts.values()) {
                if (!a.owner.equals(u.document)) continue;
                boolean booked = a.status.equals("booked");
                if (!booked && a.start < cutoff) continue;
                Agent ag = db.s().agents.get(a.agentId);
                int step = a.durMin > 0 ? a.durMin : ag != null && ag.slots != null ? ag.slots.step : 30;
                boolean meeting = "reuniao".equals(a.kind);
                line(b, "BEGIN:VEVENT"); line(b, "UID:" + a.id + "@nexo"); line(b, "DTSTAMP:" + stamp);
                line(b, "DTSTART:" + f2.format(java.time.Instant.ofEpochMilli(a.start))); line(b, "DTEND:" + f2.format(java.time.Instant.ofEpochMilli(a.start + step * 60_000L)));
                line(b, "SUMMARY:" + esc((meeting ? "Reunião - " : a.service + " - ") + a.name));
                line(b, "DESCRIPTION:" + esc("Agendado pelo agente " + (ag == null ? "" : ag.name) + (a.confirm != null && a.confirm.equals("yes") ? ". Presença confirmada." : "") + (meeting && a.topic != null ? " Assunto: " + a.topic + "." : "") + (meeting && a.meetUrl != null ? " Link da chamada: " + a.meetUrl : "")));
                if (meeting && a.meetUrl != null) { line(b, "LOCATION:" + esc(a.meetUrl)); line(b, "URL:" + a.meetUrl); }
                line(b, "STATUS:" + (booked ? "CONFIRMED" : "CANCELLED")); line(b, "END:VEVENT");
            }
            for (Meeting m : db.s().meetings.values()) {
                if (!m.owner.equals(u.document) || m.startAt < cutoff - 335L * 86_400_000L) continue;
                Prospect p = m.prospectId == null ? null : db.s().prospects.get(m.prospectId);
                line(b, "BEGIN:VEVENT"); line(b, "UID:" + m.id + "@nexo"); line(b, "DTSTAMP:" + stamp); line(b, "LAST-MODIFIED:" + f2.format(java.time.Instant.ofEpochMilli(m.updatedAt)));
                line(b, "DTSTART:" + f2.format(java.time.Instant.ofEpochMilli(m.startAt))); line(b, "DTEND:" + f2.format(java.time.Instant.ofEpochMilli(m.startAt + m.durMin * 60_000L)));
                line(b, "SUMMARY:" + esc(m.title + (p == null ? "" : " - " + p.name)));
                if (m.notes != null) line(b, "DESCRIPTION:" + esc(m.notes));
                if (m.place != null) line(b, "LOCATION:" + esc(m.place));
                line(b, "STATUS:" + (m.status.equals("marcada") ? "CONFIRMED" : "CANCELLED"));
                if (m.status.equals("marcada")) { line(b, "BEGIN:VALARM"); line(b, "ACTION:DISPLAY"); line(b, "DESCRIPTION:" + esc(m.title)); line(b, "TRIGGER:-PT30M"); line(b, "END:VALARM"); }
                line(b, "END:VEVENT");
            }
            line(b, "END:VCALENDAR");
            return b.toString();
        });
        if (body == null) throw notFound("Rota não encontrada.");
        c.raw(200, "text/calendar; charset=utf-8", body.getBytes(java.nio.charset.StandardCharsets.UTF_8), Map.of("Cache-Control", "private, max-age=300"));
    }

    // ---------------------------------------------------------------- webhook de saída
    private Map<String, Object> hookView(User u) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("url", u.hookUrl); m.put("active", u.hookUrl != null); m.put("lastResult", u.hookLast); m.put("lastAt", u.hookLastAt == 0 ? null : u.hookLastAt);
        m.put("events", List.of("appointment.booked", "appointment.rescheduled", "appointment.cancelled", "appointment.confirmed", "lead.saved", "request.created", "handoff.requested"));
        return m;
    }
    private void hookGet(Ctx c) { c.json(200, db.read(() -> hookView(c.user))); }

    private void hookPut(Ctx c) {
        app.plans.require(c.user, "webhooks");
        Object raw = c.obj().get("url");
        if (raw != null && !(raw instanceof String)) throw bad("Endereço inválido.");
        String url = raw == null ? "" : ((String) raw).strip();
        if (url.isEmpty()) { c.json(200, db.tx(() -> { c.user.hookUrl = null; c.user.hookSecret = null; c.user.hookLast = null; c.user.hookLastAt = 0; return hookView(c.user); })); return; }
        Hooks.checkUrl(url, app.cfg.allowPrivateHooks());
        String secret = Hooks.newSecret();
        Map<String, Object> out = db.tx(() -> {
            boolean same = url.equals(c.user.hookUrl) && c.user.hookSecret != null;
            c.user.hookUrl = url; if (!same) c.user.hookSecret = secret;
            Map<String, Object> v = hookView(c.user);
            if (!same) v.put("secret", secret);        // só aparece agora; guarde
            return v;
        });
        c.json(200, out);
    }

    private void hookRotate(Ctx c) {
        app.plans.require(c.user, "webhooks");
        if (c.user.hookUrl == null) throw conflict("Cadastre o endereço do webhook primeiro.");
        String secret = Hooks.newSecret();
        c.json(200, db.tx(() -> { c.user.hookSecret = secret; Map<String, Object> v = hookView(c.user); v.put("secret", secret); return v; }));
    }

    private void hookTest(Ctx c) {
        app.plans.require(c.user, "webhooks");
        if (app.limiter.limited("hooktest:" + c.user.document, 10, 60_000)) throw new ApiException(429, "Muitos testes. Aguarde um minuto.");
        String[] cfg = db.read(() -> c.user.hookUrl == null ? null : new String[]{c.user.hookUrl, c.user.hookSecret});
        if (cfg == null) throw conflict("Cadastre o endereço do webhook primeiro.");
        String r = app.hooks.deliver(cfg[0], cfg[1], "ping", Security.uuid(), Map.of("message", "Teste do Nexo"));
        db.tx(() -> { c.user.hookLast = r; c.user.hookLastAt = System.currentTimeMillis(); });
        c.json(200, Map.of("result", r, "ok", r.startsWith("2")));
    }

    private void list(Ctx c) {
        boolean unread = "1".equals(c.query.get("unread")) || "true".equals(c.query.get("unread"));
        Object out = db.read(() -> {
            List<Notif> mine = new ArrayList<>(db.s().notifications.stream().filter(n -> n.owner.equals(c.user.document) && (!unread || !n.read)).toList());
            Collections.reverse(mine);
            long open = db.s().notifications.stream().filter(n -> n.owner.equals(c.user.document) && !n.read).count();
            return Map.of("unread", open, "items", mine.stream().limit(100).map(n -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", n.id); m.put("type", n.type); m.put("title", n.title); m.put("text", n.text); m.put("ref", n.ref); m.put("at", n.at); m.put("read", n.read);
                return m;
            }).toList());
        });
        c.json(200, out);
    }

    private void read(Ctx c) {
        Object ids = c.obj().get("ids");
        if (ids != null && !(ids instanceof List)) throw bad("ids deve ser uma lista.");
        db.tx(() -> {
            for (Notif n : db.s().notifications) if (n.owner.equals(c.user.document) && (ids == null || ((List<?>) ids).contains(n.id))) n.read = true;
        });
        c.empty(204);
    }

    private void prefs(Ctx c) {
        Object e = c.obj().get("email"), p = c.obj().get("push");
        if ((e != null && !(e instanceof Boolean)) || (p != null && !(p instanceof Boolean))) throw bad("Use true ou false em email e push.");
        c.json(200, db.tx(() -> {
            if (e instanceof Boolean b) c.user.notify.email = b;
            if (p instanceof Boolean b) c.user.notify.push = b;
            return c.user.notify;
        }));
    }

    private static final java.util.regex.Pattern EXPO = java.util.regex.Pattern.compile("^(Expo|Exponent)PushToken\\[[A-Za-z0-9_-]{10,60}\\]$");

    private void addToken(Ctx c) {
        String t = c.str("token");
        if (t == null || !EXPO.matcher(t).matches()) throw bad("Token de notificação inválido.");
        db.tx(() -> {
            for (User u : db.s().users.values()) u.pushTokens.remove(t);    // um aparelho pertence a uma conta só
            c.user.pushTokens.add(t);
            if (c.user.pushTokens.size() > 10) c.user.pushTokens.remove(0);
        });
        c.empty(204);
    }

    private void removeToken(Ctx c) {
        String t = c.str("token");
        db.tx(() -> c.user.pushTokens.remove(t));
        c.empty(204);
    }
}
