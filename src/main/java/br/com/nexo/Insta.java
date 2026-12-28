package br.com.nexo;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Data do último post de um perfil do Instagram, pela API oficial da Meta (Business Discovery). Só responde sobre contas
 * profissionais (empresa ou criador). Sem INSTAGRAM_USER_ID e INSTAGRAM_TOKEN fica desligado: o Radar diz "confira" em vez de adivinhar.
 */
public interface Insta {
    /** lastPost = 0: o perfil não tem nenhum post. */
    record Info(long lastPost, int followers, int posts) {}
    String mode();                                  // oficial | simulado | desligado
    /** null = não deu para saber (conta pessoal, perfil inexistente ou restrito). Lança Unavailable se a API parou de responder. */
    Info check(String user) throws Exception;

    final class Unavailable extends Exception { Unavailable(String m) { super(m); } }

    static Insta create(Config cfg, boolean simulated) {
        if (!cfg.instagramUserId().isEmpty() && !cfg.instagramToken().isEmpty()) return new Meta(cfg);
        return simulated ? new Simulated() : new Off();
    }

    /** Perfil de prefeitura ou governo aparece no site de academias e postos públicos, mas não é da empresa. */
    java.util.regex.Pattern PUBLIC = java.util.regex.Pattern.compile("prefeitura.*|pref(sp|rio|bh|poa|[._].*)|governo.*|gov(br|sp|rj|mg|pr|[._].*)|cidadede.*");

    /** "https://www.instagram.com/fulano/?hl=pt" → "fulano"; null se não for endereço de perfil. */
    static String user(String url) {
        if (url == null) return null;
        var m = java.util.regex.Pattern.compile("(?i)instagram\\.com/(?:#!/)?@?([a-z0-9._]{1,30})(?:[/?#]|$)").matcher(url.strip());
        if (!m.find()) return null;
        String u = m.group(1).toLowerCase(Locale.ROOT);
        return Set.of("p", "reel", "reels", "explore", "stories", "accounts", "tv", "direct", "about", "legal").contains(u) || PUBLIC.matcher(u).matches() ? null : u;
    }

    final class Off implements Insta {
        public String mode() { return "desligado"; }
        public Info check(String user) { return null; }
    }

    /** Fictício e sempre igual para o mesmo perfil: metade parada há meses, metade em dia. */
    final class Simulated implements Insta {
        public String mode() { return "simulado"; }
        public Info check(String user) {
            int n = Math.abs(user.hashCode() % 1000);
            return new Info(System.currentTimeMillis() - (n % 2 == 0 ? 120L + n % 90 : 1L + n % 9) * 86_400_000L, 200 + n, 40);
        }
    }

    final class Meta implements Insta {
        private record Cached(Info info, long at) {}
        private final Config cfg;
        private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
        private final Map<String, Cached> cache = new ConcurrentHashMap<>();
        Meta(Config cfg) { this.cfg = cfg; }
        public String mode() { return "oficial"; }

        public Info check(String user) throws Exception {
            Cached c = cache.get(user);
            if (c != null && System.currentTimeMillis() - c.at() < 86_400_000L) return c.info();
            String fields = "business_discovery.username(" + user + "){followers_count,media_count,media.limit(5){timestamp}}";
            // o endereço leva o token: nunca registrar no log
            String url = cfg.instagramBase().replaceAll("/+$", "") + "/" + URLEncoder.encode(cfg.instagramUserId(), StandardCharsets.UTF_8)
                + "?fields=" + URLEncoder.encode(fields, StandardCharsets.UTF_8) + "&access_token=" + URLEncoder.encode(cfg.instagramToken(), StandardCharsets.UTF_8);
            HttpResponse<String> r;
            try { r = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(12)).GET().build(), HttpResponse.BodyHandlers.ofString()); }
            catch (java.io.IOException e) { throw new Unavailable("sem resposta do Instagram"); }
            Object j;
            try { j = Json.parse(r.body()); } catch (RuntimeException e) { throw new Unavailable("resposta inesperada (" + r.statusCode() + ")"); }
            if (r.statusCode() >= 300) {
                int code = j instanceof Map<?, ?> m && m.get("error") instanceof Map<?, ?> er && er.get("code") instanceof Number n ? n.intValue() : 0;
                // 4, 17, 32, 613 = limite de uso; 10, 102, 190, 200 = token ou permissão
                if (r.statusCode() >= 500 || Set.of(4, 10, 17, 32, 102, 190, 200, 613).contains(code)) throw new Unavailable("código " + code);
                return keep(user, null);                 // perfil pessoal, privado ou que não existe
            }
            if (!(j instanceof Map<?, ?> m) || !(m.get("business_discovery") instanceof Map<?, ?> d)) return keep(user, null);
            long last = 0;                               // maior data entre os primeiros: um post fixado pode vir antes
            if (d.get("media") instanceof Map<?, ?> md && md.get("data") instanceof List<?> l)
                for (Object o : l) if (o instanceof Map<?, ?> p && p.get("timestamp") instanceof String ts) last = Math.max(last, time(ts));
            int posts = d.get("media_count") instanceof Number n ? n.intValue() : 0;
            if (last == 0 && posts > 0) return keep(user, null);
            return keep(user, new Info(last, d.get("followers_count") instanceof Number n ? n.intValue() : 0, posts));
        }
        private Info keep(String user, Info i) { if (cache.size() > 5000) cache.clear(); cache.put(user, new Cached(i, System.currentTimeMillis())); return i; }
        static long time(String ts) {
            try { return OffsetDateTime.parse(ts, DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss[XXX][XX]")).toInstant().toEpochMilli(); } catch (RuntimeException e) { return 0; }
        }
    }
}
