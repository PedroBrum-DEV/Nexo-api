package br.com.nexo;

import br.com.nexo.Models.Photo;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/**
 * Busca de empresas para o Radar: OpenStreetMap (grátis, sem chave; ver Osm), Google Places (Text Search, API nova) com GOOGLE_PLACES_API_KEY;
 * sem a chave, um provedor simulado (empresas fictícias) para desenvolver e testar.
 */
public final class Places {
    private Places() {}

    /** Conta e trava as chamadas pagas: devolve false quando a cota gratuita do mês (text, photo, details) acabou. */
    public interface Meter { boolean take(String kind); }
    /** A cota gratuita do Google deste mês acabou. */
    public static final class OverBudget extends RuntimeException { public final String kind; OverBudget(String kind) { super("cota gratuita do Google esgotada: " + kind); this.kind = kind; } }

    public record Place(String id, String name, String address, String phone, String intlPhone, String website, Double rating, int reviews,
                        String mapsUrl, String primaryType, String businessStatus, String hours, List<Photo> photos) {}

    public interface Provider {
        String name();
        boolean simulated();
        /** Até 60 empresas para a busca em texto (ex.: "barbearia em Batel, Curitiba"). */
        List<Place> search(String query) throws Exception;
        /** Fotos com nomes novos (os nomes do Google expiram e não podem ser guardados por muito tempo). */
        List<Photo> photos(String placeId) throws Exception;
        /** Endereço temporário da imagem de uma foto do Google. */
        String photoUri(String ref, int maxWidth) throws Exception;
    }

    public static Provider create(Config cfg) {
        String p = cfg.radarProvider();
        if (p.equals("google") || (p.isEmpty() && !cfg.googlePlacesKey().isEmpty())) {
            if (cfg.googlePlacesKey().isEmpty()) throw new IllegalStateException("RADAR_PROVIDER=google exige GOOGLE_PLACES_API_KEY.");
            return new Google(cfg);
        }
        if (p.equals("openstreetmap") || p.equals("osm")) return new Osm(cfg);
        if (!p.isEmpty() && !p.equals("simulated")) throw new IllegalStateException("RADAR_PROVIDER inválido: " + p + " (use openstreetmap, google ou simulated)");
        return new Simulated(cfg);
    }

    /** A foto foi enviada pela própria empresa? (o autor tem o nome do negócio) */
    static boolean ownPhoto(String author, String business) {
        String a = InsightsApi.fold(author).replaceAll("[^a-z0-9]", ""), b = InsightsApi.fold(business).replaceAll("[^a-z0-9]", "");
        return !a.isEmpty() && !b.isEmpty() && (a.contains(b) || b.contains(a));
    }

    // ------------------------------------------------------------------ Google Places (New)
    static final class Google implements Provider {
        private static final String FIELDS = "places.id,places.displayName,places.formattedAddress,places.nationalPhoneNumber,places.internationalPhoneNumber,places.websiteUri,"
            + "places.rating,places.userRatingCount,places.googleMapsUri,places.primaryType,places.businessStatus,places.regularOpeningHours.weekdayDescriptions,places.photos,nextPageToken";
        private final Config cfg;
        private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
        public volatile Meter meter = k -> true;
        Google(Config cfg) { this.cfg = cfg; }
        public String name() { return "google"; }
        public boolean simulated() { return false; }
        private String base() { return cfg.googlePlacesBase().replaceAll("/+$", ""); }

        @SuppressWarnings("unchecked")
        public List<Place> search(String query) throws Exception {
            List<Place> out = new ArrayList<>();
            String token = null;
            for (int page = 0; page < 3; page++) {
                // cada página (até 20 empresas) é uma chamada "Text Search Enterprise"
                if (!meter.take("text")) { if (page == 0) throw new OverBudget("text"); break; }
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("textQuery", query); body.put("languageCode", "pt-BR"); body.put("regionCode", "BR"); body.put("pageSize", 20);
                if (token != null) body.put("pageToken", token);
                HttpRequest rq = HttpRequest.newBuilder(URI.create(base() + "/v1/places:searchText")).timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json").header("X-Goog-Api-Key", cfg.googlePlacesKey()).header("X-Goog-FieldMask", FIELDS)
                    .POST(HttpRequest.BodyPublishers.ofString(Json.write(body))).build();
                HttpResponse<String> r = http.send(rq, HttpResponse.BodyHandlers.ofString());
                if (r.statusCode() >= 300) throw new IllegalStateException("Google Places respondeu " + r.statusCode() + ": " + r.body().substring(0, Math.min(300, r.body().length())));
                Map<String, Object> res = (Map<String, Object>) Json.parse(r.body());
                if (res.get("places") instanceof List<?> l) for (Object o : l) out.add(place((Map<String, Object>) o));
                token = res.get("nextPageToken") instanceof String t && !t.isBlank() ? t : null;
                if (token == null) break;
            }
            return out;
        }

        @SuppressWarnings("unchecked")
        private static Place place(Map<String, Object> p) {
            String name = p.get("displayName") instanceof Map<?, ?> d && d.get("text") instanceof String t ? t : "Empresa";
            String hours = null;
            if (p.get("regularOpeningHours") instanceof Map<?, ?> h && h.get("weekdayDescriptions") instanceof List<?> w) hours = String.join("; ", w.stream().map(String::valueOf).toList());
            return new Place((String) p.get("id"), name, (String) p.get("formattedAddress"), (String) p.get("nationalPhoneNumber"), (String) p.get("internationalPhoneNumber"),
                (String) p.get("websiteUri"), p.get("rating") instanceof Number n ? n.doubleValue() : null, p.get("userRatingCount") instanceof Number c ? c.intValue() : 0,
                (String) p.get("googleMapsUri"), (String) p.get("primaryType"), (String) p.get("businessStatus"), hours, photos(p.get("photos"), name));
        }

        @SuppressWarnings("unchecked")
        static List<Photo> photos(Object list, String business) {
            List<Photo> out = new ArrayList<>();
            if (!(list instanceof List<?> l)) return out;
            for (Object o : l) {
                if (!(o instanceof Map<?, ?> m) || !(m.get("name") instanceof String ref)) continue;
                Photo ph = new Photo(); ph.src = "google"; ph.ref = ref;
                if (m.get("authorAttributions") instanceof List<?> a && !a.isEmpty() && a.get(0) instanceof Map<?, ?> au) {
                    ph.author = au.get("displayName") instanceof String s ? s : null;
                    ph.authorUri = au.get("uri") instanceof String s ? s : null;
                }
                ph.own = ownPhoto(ph.author, business);
                out.add(ph);
                if (out.size() >= 10) break;
            }
            return out;
        }

        @SuppressWarnings("unchecked")
        public List<Photo> photos(String placeId) throws Exception {
            if (!meter.take("details")) throw new OverBudget("details");
            HttpRequest rq = HttpRequest.newBuilder(URI.create(base() + "/v1/places/" + URLEncoder.encode(placeId, StandardCharsets.UTF_8))).timeout(Duration.ofSeconds(15))
                .header("X-Goog-Api-Key", cfg.googlePlacesKey()).header("X-Goog-FieldMask", "displayName,photos").GET().build();
            HttpResponse<String> r = http.send(rq, HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() >= 300) throw new IllegalStateException("Google Places respondeu " + r.statusCode());
            Map<String, Object> p = (Map<String, Object>) Json.parse(r.body());
            String name = p.get("displayName") instanceof Map<?, ?> d && d.get("text") instanceof String t ? t : "";
            return photos(p.get("photos"), name);
        }

        @SuppressWarnings("unchecked")
        public String photoUri(String ref, int maxWidth) throws Exception {
            if (!ref.matches("places/[\\w-]+/photos/[\\w-]+")) throw new IllegalArgumentException("foto inválida");
            if (!meter.take("photo")) throw new OverBudget("photo");
            HttpRequest rq = HttpRequest.newBuilder(URI.create(base() + "/v1/" + ref + "/media?maxWidthPx=" + maxWidth + "&skipHttpRedirect=true&key=" + URLEncoder.encode(cfg.googlePlacesKey(), StandardCharsets.UTF_8)))
                .timeout(Duration.ofSeconds(15)).GET().build();
            HttpResponse<String> r = http.send(rq, HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() >= 300) throw new IllegalStateException("Google Places respondeu " + r.statusCode() + " ao pedir a foto");
            Object u = ((Map<String, Object>) Json.parse(r.body())).get("photoUri");
            if (!(u instanceof String s) || !s.startsWith("https://")) throw new IllegalStateException("o Google não devolveu a foto");
            return s;
        }
    }

    // ------------------------------------------------------------------ simulado
    /** Empresas fictícias, sempre as mesmas para a mesma busca. Sites em *.sim-*.test são servidos pelo SiteCheck simulado. */
    static final class Simulated implements Provider {
        private static final String[] SOBRENOMES = {"Silva", "Souza", "Oliveira", "Costa", "Pereira", "Almeida", "Ribeiro", "Martins", "Carvalho", "Gomes", "Rocha", "Lima", "Barbosa", "Teixeira", "Moura", "Freitas", "Cardoso", "Nunes"};
        private static final String[] RUAS = {"Rua das Flores", "Av. Brasil", "Rua XV de Novembro", "Rua Sete de Setembro", "Av. Paraná", "Rua Marechal Deodoro", "Rua da Paz", "Av. Getúlio Vargas"};
        private final Config cfg;
        Simulated(Config cfg) { this.cfg = cfg; }
        public String name() { return "simulado"; }
        public boolean simulated() { return true; }

        static String ddd(String cidade) {
            String c = InsightsApi.fold(cidade);
            if (c.contains("curitiba")) return "41"; if (c.contains("rio de janeiro")) return "21"; if (c.contains("belo horizonte")) return "31";
            if (c.contains("porto alegre")) return "51"; if (c.contains("florianopolis")) return "48"; if (c.contains("salvador")) return "71";
            if (c.contains("recife")) return "81"; if (c.contains("fortaleza")) return "85"; if (c.contains("brasilia")) return "61"; if (c.contains("goiania")) return "62";
            return "11";
        }

        public List<Place> search(String query) {
            // query = "nicho em bairro, cidade" ou "nicho em cidade"
            String nicho = query.contains(" em ") ? query.substring(0, query.indexOf(" em ")) : query;
            String rest = query.contains(" em ") ? query.substring(query.indexOf(" em ") + 4) : "São Paulo";
            String bairro = rest.contains(",") ? rest.substring(0, rest.indexOf(',')).strip() : "Centro";
            String cidade = rest.contains(",") ? rest.substring(rest.indexOf(',') + 1).strip() : rest.strip();
            Random rnd = new Random(query.toLowerCase().hashCode());
            String ddd = ddd(cidade), cap = nicho.isEmpty() ? "Empresa" : Character.toUpperCase(nicho.charAt(0)) + nicho.substring(1);
            List<Place> out = new ArrayList<>();
            int n = 12 + rnd.nextInt(6);
            for (int i = 0; i < n; i++) {
                String nome = cap + " " + SOBRENOMES[(i * 7 + rnd.nextInt(SOBRENOMES.length)) % SOBRENOMES.length] + (i % 5 == 4 ? " & Filhos" : "");
                String slug = InsightsApi.fold(nome).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "") + "-" + i;
                int kind = i % 6;     // 0,1 sem site · 2 só Instagram · 3 site antigo · 4 fora do ar · 5 site bom
                String site = switch (kind) {
                    case 2 -> "https://www.instagram.com/" + slug.replace("-", "");
                    case 3 -> "http://" + slug + ".sim-antigo.test";
                    case 4 -> "https://" + slug + ".sim-fora.test";
                    case 5 -> "https://" + slug + ".sim-moderno.test";
                    default -> null;
                };
                boolean mobile = i % 7 != 6;      // alguns têm só telefone fixo (sem WhatsApp)
                String num = mobile ? "9" + (8000 + rnd.nextInt(1999)) + "-" + (1000 + rnd.nextInt(8999)) : (3000 + rnd.nextInt(999)) + "-" + (1000 + rnd.nextInt(8999));
                String b = i % 8 == 7 ? "Bairro Vizinho" : bairro;
                List<Photo> ph = new ArrayList<>();
                for (int k = 0; k < 4; k++) {
                    Photo p = new Photo(); p.src = "google"; p.ref = "places/sim" + i + "/photos/f" + k; p.author = k < 2 ? nome : "Cliente " + SOBRENOMES[(i + k) % SOBRENOMES.length]; p.own = k < 2;
                    ph.add(p);
                }
                out.add(new Place("sim-" + Math.abs((query + i).hashCode()), nome, RUAS[i % RUAS.length] + ", " + (100 + i * 37) + " - " + b + ", " + cidade,
                    "(" + ddd + ") " + num, "+55 " + ddd + " " + num, site, 3.8 + rnd.nextInt(12) / 10.0, 8 + rnd.nextInt(240),
                    "https://maps.google.com/?cid=" + (100000 + i), "establishment", i == n - 1 ? "CLOSED_PERMANENTLY" : "OPERATIONAL",
                    "segunda-feira: 08:00–18:00; terça-feira: 08:00–18:00; quarta-feira: 08:00–18:00; quinta-feira: 08:00–18:00; sexta-feira: 08:00–18:00; sábado: 08:00–12:00; domingo: Fechado", ph));
            }
            return out;
        }

        public List<Photo> photos(String placeId) { return List.of(); }

        public String photoUri(String ref, int maxWidth) {
            // places/simN/photos/fK → ilustração servida pela própria API
            String id = ref.replaceAll("[^a-z0-9]", "");
            return cfg.publicUrl().replaceAll("/+$", "") + "/p/sim-foto/" + Math.abs(id.hashCode() % 12) + ".svg";
        }
    }
}
