package br.com.nexo;

import br.com.nexo.Models.*;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Avisos para o dono da conta: dentro do app, por e-mail (com intervalo mínimo) e push (Expo). */
public final class Notifier {
    private static final long MAIL_GAP = 10 * 60_000L;
    private final App app;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
    private final Map<String, Long> lastMail = new ConcurrentHashMap<>();

    public Notifier(App app) { this.app = app; }

    /** mail = este tipo de aviso também pode virar e-mail (respeitando o intervalo). */
    public void notify(String owner, String type, String title, String text, String ref, boolean mail) {
        String[] to = new String[1]; List<String> tokens = new ArrayList<>(); boolean[] wantMail = {false};
        app.db.tx(() -> {
            User u = app.db.s().users.get(owner);
            if (u == null) return;
            Notif n = new Notif();
            n.id = "nt-" + Security.shortId(); n.owner = owner; n.type = type; n.title = title; n.text = text; n.ref = ref; n.at = System.currentTimeMillis();
            List<Notif> all = app.db.s().notifications;
            all.add(n);
            long mine = all.stream().filter(x -> x.owner.equals(owner)).count();
            for (int i = 0; mine > 200 && i < all.size(); ) { if (all.get(i).owner.equals(owner)) { all.remove(i); mine--; } else i++; }
            to[0] = u.email;
            if (u.notify.push) tokens.addAll(u.pushTokens);
            wantMail[0] = mail && u.notify.email;
        });
        if (to[0] == null) return;
        if (wantMail[0]) {
            long now = System.currentTimeMillis();
            Long last = lastMail.get(owner + "|" + type);
            if (last == null || now - last >= MAIL_GAP) {
                lastMail.put(owner + "|" + type, now);
                app.mailer.send(to[0], title, text + "\n\nAbra o Nexo para ver os detalhes.");
            }
        }
        if (!tokens.isEmpty()) push(owner, tokens, title, text, type, ref);
    }

    private void push(String owner, List<String> tokens, String title, String text, String type, String ref) {
        Thread.startVirtualThread(() -> {
            try {
                List<Object> msgs = new ArrayList<>();
                for (String t : tokens) msgs.add(Map.of("to", t, "title", title, "body", text.length() > 140 ? text.substring(0, 140) : text, "sound", "default", "data", Map.of("type", type, "ref", ref == null ? "" : ref)));
                HttpRequest r = HttpRequest.newBuilder(URI.create(app.cfg.expoPushUrl())).timeout(Duration.ofSeconds(15)).header("Content-Type", "application/json").header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(Json.write(msgs))).build();
                HttpResponse<String> res = http.send(r, HttpResponse.BodyHandlers.ofString());
                if (res.statusCode() >= 300) { System.err.println("[push] o Expo respondeu " + res.statusCode()); return; }
                Object o = Json.parse(res.body());
                if (o instanceof Map<?, ?> m && m.get("data") instanceof List<?> l) {
                    List<String> dead = new ArrayList<>();
                    for (int i = 0; i < l.size() && i < tokens.size(); i++)
                        if (l.get(i) instanceof Map<?, ?> it && "error".equals(it.get("status")) && it.get("details") instanceof Map<?, ?> d && "DeviceNotRegistered".equals(d.get("error"))) dead.add(tokens.get(i));
                    if (!dead.isEmpty()) app.db.tx(() -> { User u = app.db.s().users.get(owner); if (u != null) u.pushTokens.removeAll(dead); });
                }
            } catch (Exception e) { System.err.println("[push] " + e.getMessage()); }
        });
    }
}
