package br.com.nexo;

import br.com.nexo.Models.Photo;
import br.com.nexo.Places.Place;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Busca de empresas no OpenStreetMap: grátis, sem chave, sem cadastro e sem cartão.
 * Nominatim acha o bairro (ou a cidade) no mapa; Overpass lista as empresas do nicho dentro dessa área.
 * Limites: o mapa é feito por voluntários, então nem toda empresa está lá e muitas não têm telefone; não há nota nem fotos.
 * Regras de uso: identificar o app (User-Agent), no máximo 1 consulta por segundo ao Nominatim e uso moderado do Overpass.
 */
final class Osm implements Places.Provider {
    private final Config cfg;
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(12)).followRedirects(HttpClient.Redirect.NORMAL).build();
    private final Map<String, double[]> areas = new ConcurrentHashMap<>();
    private static final Object NOMINATIM_LOCK = new Object();
    private static long lastNominatim;

    Osm(Config cfg) { this.cfg = cfg; }
    public String name() { return "openstreetmap"; }
    public boolean simulated() { return false; }
    public List<Photo> photos(String placeId) { return List.of(); }
    public String photoUri(String ref, int maxWidth) { throw new IllegalArgumentException("o OpenStreetMap não tem fotos"); }

    private String agent() { return "Nexo-Radar/1.0 (+" + cfg.publicUrl() + ")"; }

    // ------------------------------------------------------------------ nichos → etiquetas do mapa
    /** {palavras do nicho (sem acento), etiquetas do OpenStreetMap, trecho do nome} */
    private static final String[][] NICHOS = {
        {"barb", "shop=hairdresser", "barbear|barber"},
        {"salao|cabele|beleza|manicure|unha|sobrancel|cilio|maquia", "shop=hairdresser;shop=beauty;shop=cosmetics", "salao|cabele|beleza|nail|unha|studio"},
        {"lavanderia", "shop=laundry;shop=dry_cleaning", "lavanderia|lavagem"},
        {"lava ?jato|lava-jato|lava rapido|estetica automotiva|lavagem de carro|lava car", "amenity=car_wash", "lava|wash|jato"},
        {"estetica|depila|spa", "shop=beauty;leisure=spa;amenity=spa", "estetica|depila|spa"},
        {"dent|odonto", "amenity=dentist;healthcare=dentist", "odonto|dent|sorriso"},
        {"fisio", "healthcare=physiotherapist", "fisio"},
        {"psico", "healthcare=psychotherapist", "psico"},
        {"nutri", "healthcare=nutrition_counselling", "nutri"},
        {"clinica|medic|consultorio|saude|laborat", "amenity=clinic;amenity=doctors;healthcare=clinic;healthcare=doctor;healthcare=laboratory", "clinica|medic|saude|laborat"},
        {"pizz", "amenity=restaurant[cuisine~pizza];amenity=fast_food[cuisine~pizza]", "pizz"},
        {"hamburg|burger|lanch", "amenity=fast_food", "burg|lanch"},
        {"sushi|japon", "amenity=restaurant[cuisine~sushi|japanese]", "sushi|japon|temaki"},
        {"churrasc", "amenity=restaurant[cuisine~barbecue|steak_house|brazilian]", "churras|grill|espeto"},
        {"restaur|comida|marmit|almoco", "amenity=restaurant;amenity=food_court", "restaur|cozinha|marmit|sabor"},
        {"padaria|panific|confeit|doceria|bolo", "shop=bakery;shop=pastry;shop=confectionery", "padaria|panific|confeit|doce|bolo"},
        {"cafe|cafeteria", "amenity=cafe", "cafe"},
        {"sorvet|acai", "amenity=ice_cream;shop=ice_cream", "sorvet|acai|gelato"},
        {"bar|boteco|choper|cervej", "amenity=bar;amenity=pub;amenity=biergarten", "bar|boteco|chope|cervej"},
        {"academia|fitness|crossfit|pilates|muscul|lutas|yoga", "leisure=fitness_centre;leisure=sports_centre;sport=yoga", "academia|fit|cross|pilates|yoga|gym"},
        {"pet|banho e tosa", "shop=pet;shop=pet_grooming;amenity=animal_boarding", "pet|tosa|animal"},
        {"veterin", "amenity=veterinary", "veterin|vet "},
        {"oficina|mecanic|funilar|auto center|autopec", "shop=car_repair;shop=car_parts;shop=tyres", "auto|mecanic|oficina|funilar"},
        {"borrachar|pneu", "shop=tyres", "borrach|pneu"},
        {"advog|juridic", "office=lawyer", "advoc|advog|juridic"},
        {"contab|contador", "office=accountant", "contab|contador"},
        {"imobili|corretor", "office=estate_agent", "imobili|imoveis"},
        {"otica", "shop=optician", "otica"},
        {"farmac|drogar", "amenity=pharmacy", "farmac|droga"},
        {"mercad|mercearia|hortifruti|acougue", "shop=supermarket;shop=convenience;shop=greengrocer;shop=butcher", "mercad|hortifr|acougue|emporio"},
        {"floric|flores", "shop=florist", "flor"},
        {"autoescola|auto escola", "amenity=driving_school", "auto ?escola|cfc"},
        {"escola|curso|idioma|ingles|reforco", "amenity=language_school;amenity=school;amenity=college;amenity=prep_school;amenity=music_school", "escola|curso|idioma|ingles|colegio"},
        {"hotel|pousada|hostel", "tourism=hotel;tourism=guest_house;tourism=hostel;tourism=motel", "hotel|pousada|hostel"},
        {"roupa|moda|boutique", "shop=clothes;shop=boutique;shop=fashion_accessories", "moda|boutique|store"},
        {"calcad|sapat", "shop=shoes", "calcad|sapat|shoes"},
        {"movel|moveis|marcenar|planejad", "shop=furniture;craft=carpenter", "movei|marcenar|planejad"},
        {"eletric|encanad|construc|material|ferragem", "shop=hardware;shop=doityourself;craft=electrician;craft=plumber", "construc|eletric|ferrag|material"},
        {"tatu|tattoo|piercing", "shop=tattoo", "tattoo|tatu|ink"},
        {"fotograf", "craft=photographer;shop=photo", "foto"},
        {"grafica|impress", "shop=copyshop;craft=printer", "grafica|print|copia"},
        {"joia|relojo|semijoia", "shop=jewelry;shop=watches", "joia|relog|joalher"},
        {"celular|assistencia|informatica|computador", "shop=mobile_phone;shop=computer;shop=electronics", "celular|cell|info|tech"},
    };

    record Query(String nicho, String bairro, String cidade) {}

    /** "nicho em bairro, cidade" ou "nicho em cidade" (o mesmo texto que vai para o Google). */
    static Query parse(String q) {
        String nicho = q.contains(" em ") ? q.substring(0, q.indexOf(" em ")) : q;
        String rest = q.contains(" em ") ? q.substring(q.indexOf(" em ") + 4) : "";
        String bairro = rest.contains(",") ? rest.substring(0, rest.lastIndexOf(',')).strip() : null;
        String cidade = rest.contains(",") ? rest.substring(rest.lastIndexOf(',') + 1).strip() : rest.strip();
        return new Query(nicho.strip(), bairro == null || bairro.isEmpty() ? null : bairro, cidade);
    }

    /** Trecho do nome que aceita com e sem acento: "salao" → "s(a|á|à|â|ã)l(a|á|à|â|ã)(o|ó|ô|õ)". */
    static String accentless(String folded) {
        StringBuilder b = new StringBuilder();
        for (char ch : folded.toCharArray()) b.append(switch (ch) {
            // grupos em vez de [aá]: o Overpass pode comparar byte a byte, e "á" tem 2 bytes em UTF-8
            case 'a' -> "(a|á|à|â|ã)"; case 'e' -> "(e|é|ê)"; case 'i' -> "(i|í)"; case 'o' -> "(o|ó|ô|õ)"; case 'u' -> "(u|ú|ü)"; case 'c' -> "(c|ç)";
            case '"', '\\' -> ""; default -> String.valueOf(ch);
        });
        return b.toString();
    }

    /** Consulta Overpass para o nicho dentro da caixa (sul, oeste, norte, leste). */
    static String overpass(String nicho, double[] box) {
        String n = InsightsApi.fold(nicho).strip();
        String bb = String.format(Locale.ROOT, "(%.6f,%.6f,%.6f,%.6f)", box[0], box[1], box[2], box[3]);
        List<String> sel = new ArrayList<>();
        String names = null;
        for (String[] r : NICHOS) {
            if (!Pattern.compile("(^|\\s)(" + r[0] + ")").matcher(n).find()) continue;
            for (String t : r[1].split(";")) {
                String extra = "";
                int k = t.indexOf('[');
                if (k > 0) { String[] kv = t.substring(k + 1, t.length() - 1).split("~"); extra = "[\"" + kv[0] + "\"~\"" + kv[1] + "\",i]"; t = t.substring(0, k); }
                String[] kv = t.split("=");
                sel.add("nwr[\"" + kv[0] + "\"=\"" + kv[1] + "\"]" + extra + "[\"name\"]" + bb + ";");
            }
            names = r[2];
            break;
        }
        // procura também pelo nome (muita empresa está no mapa só com o nome, sem a etiqueta certa); busca por texto pesa
        // no servidor, então em área grande (cidade inteira) só entra quando o nicho não tem etiqueta conhecida
        boolean small = box[2] - box[0] < 0.08 && box[3] - box[1] < 0.08;
        if (!sel.isEmpty() && !small) return "[out:json][timeout:25][maxsize:67108864];(" + String.join("", sel) + ");out center tags 300;";
        String word = names != null ? names : Arrays.stream(n.split("\\s+")).filter(w -> w.length() >= 4).findFirst().orElse(n);
        String rx = Arrays.stream(word.split("\\|")).map(Osm::accentless).reduce((a, b) -> a + "|" + b).orElse(word);
        sel.add("nwr[\"name\"~\"" + rx + "\",i][!\"highway\"][!\"route\"][!\"railway\"][!\"place\"][!\"boundary\"][!\"public_transport\"]" + bb + ";");
        return "[out:json][timeout:25][maxsize:67108864];(" + String.join("", sel) + ");out center tags 300;";
    }

    // ------------------------------------------------------------------ busca
    public List<Place> search(String query) throws Exception {
        Query q = parse(query);
        if (q.cidade().isEmpty()) throw new IllegalArgumentException("cidade vazia");
        double[] box = null;
        String bairroUsado = null;
        if (q.bairro() != null) { box = area(q.bairro() + ", " + q.cidade()); if (box != null) bairroUsado = q.bairro(); }
        if (box == null) box = area(q.cidade());
        if (box == null) throw new NotFound("Não achei " + (q.bairro() != null ? q.bairro() + ", " : "") + q.cidade() + " no mapa. Confira o nome da cidade e do bairro.");
        String body = post(overpass(q.nicho(), box));
        return places(body, q, bairroUsado);
    }

    /** O lugar não existe no mapa (mensagem para a tela). */
    static final class NotFound extends RuntimeException { NotFound(String m) { super(m); } }
    /** Os servidores do mapa não responderam (mensagem para a tela; o detalhe vai para o log). */
    static final class Down extends RuntimeException { Down(String m, Throwable cause) { super(m, cause); } }

    /** Caixa do bairro/cidade no mapa: {sul, oeste, norte, leste}. Bairros que viram um ponto ganham ~1,2 km em volta. */
    @SuppressWarnings("unchecked")
    double[] area(String place) throws Exception {
        String key = InsightsApi.fold(place).strip();
        if (areas.containsKey(key)) { double[] a = areas.get(key); return a.length == 0 ? null : a; }
        double[] box = null;
        boolean answered = false;
        Exception fail = null;
        try { box = nominatim(place); answered = true; } catch (Exception e) { fail = e; System.err.println("[radar] Nominatim: " + e); }
        if (!answered) {
            // Nominatim fora do ar: Photon (outro localizador gratuito sobre o OpenStreetMap)
            try { box = photon(place); answered = true; } catch (Exception e) { if (fail == null) fail = e; System.err.println("[radar] Photon: " + e); }
        }
        if (box == null && !answered) throw new Down("Os servidores do mapa não responderam agora. Tente de novo em 1 minuto.", fail);
        areas.put(key, box == null ? new double[0] : box);
        if (areas.size() > 2000) areas.clear();
        return box;
    }

    /** Caixa com folga mínima (~1,2 km) e máxima (~40 km) em volta do centro. */
    private static double[] fit(double s, double n, double w, double e, double lat, double lon) {
        if (n - s < 0.01 || e - w < 0.01) { s = Math.min(s, lat - 0.011); n = Math.max(n, lat + 0.011); w = Math.min(w, lon - 0.012); e = Math.max(e, lon + 0.012); }
        if (n - s > 0.4) { s = Math.max(s, lat - 0.2); n = Math.min(n, lat + 0.2); }
        if (e - w > 0.4) { w = Math.max(w, lon - 0.2); e = Math.min(e, lon + 0.2); }
        return new double[]{s, w, n, e};
    }

    @SuppressWarnings("unchecked")
    private double[] nominatim(String place) throws Exception {
        synchronized (NOMINATIM_LOCK) {                       // regra do Nominatim: no máximo 1 consulta por segundo
            long wait = lastNominatim + 1100 - System.currentTimeMillis();
            if (wait > 0) Thread.sleep(wait);
            lastNominatim = System.currentTimeMillis();
        }
        String url = cfg.osmNominatim().replaceAll("/+$", "") + "/search?format=jsonv2&limit=1&countrycodes=br&accept-language=pt-BR&q=" + URLEncoder.encode(place + ", Brasil", StandardCharsets.UTF_8);
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20)).header("User-Agent", agent()).header("Accept", "application/json").GET().build(), HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() >= 300) throw new IllegalStateException("Nominatim respondeu " + r.statusCode());
        List<Object> l = (List<Object>) Json.parse(r.body());
        if (!l.isEmpty() && l.get(0) instanceof Map<?, ?> m && m.get("boundingbox") instanceof List<?> bb && bb.size() == 4)
            return fit(d(bb.get(0)), d(bb.get(1)), d(bb.get(2)), d(bb.get(3)), d(m.get("lat")), d(m.get("lon")));
        return null;
    }

    @SuppressWarnings("unchecked")
    private double[] photon(String place) throws Exception {
        String url = cfg.osmPhoton().replaceAll("/+$", "") + "/api/?limit=1&q=" + URLEncoder.encode(place + ", Brasil", StandardCharsets.UTF_8);
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20)).header("User-Agent", agent()).header("Accept", "application/json").GET().build(), HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() >= 300) throw new IllegalStateException("Photon respondeu " + r.statusCode());
        Map<String, Object> res = (Map<String, Object>) Json.parse(r.body());
        if (!(res.get("features") instanceof List<?> f) || f.isEmpty() || !(f.get(0) instanceof Map<?, ?> ft)) return null;
        if (!(ft.get("geometry") instanceof Map<?, ?> g) || !(g.get("coordinates") instanceof List<?> c) || c.size() < 2) return null;
        double lon = d(c.get(0)), lat = d(c.get(1));
        if (ft.get("properties") instanceof Map<?, ?> pr && pr.get("extent") instanceof List<?> ex && ex.size() == 4)   // [oeste, norte, leste, sul]
            return fit(d(ex.get(3)), d(ex.get(1)), d(ex.get(0)), d(ex.get(2)), lat, lon);
        return fit(lat, lat, lon, lon, lat, lon);
    }

    private static double d(Object o) { return o instanceof Number n ? n.doubleValue() : Double.parseDouble(String.valueOf(o)); }

    /** Tenta cada servidor Overpass (duas vezes cada); ocupado (429/504) ou fora do ar → próximo. */
    private String post(String ql) throws Exception {
        Exception last = null;
        List<String> why = new ArrayList<>();
        for (int round = 0; round < 2; round++) {
            for (String u : cfg.osmOverpass()) {
                String host = URI.create(u).getHost();
                try {
                    HttpRequest rq = HttpRequest.newBuilder(URI.create(u)).timeout(Duration.ofSeconds(45)).header("User-Agent", agent()).header("Accept", "application/json")
                        .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString("data=" + URLEncoder.encode(ql, StandardCharsets.UTF_8))).build();
                    HttpResponse<String> r = http.send(rq, HttpResponse.BodyHandlers.ofString());
                    if (r.statusCode() == 200 && r.body().stripLeading().startsWith("{")) return r.body();
                    last = new IllegalStateException(host + " respondeu " + r.statusCode() + ": " + r.body().substring(0, Math.min(200, r.body().length())).replaceAll("\\s+", " "));
                    why.add(host + " " + r.statusCode());
                } catch (java.net.http.HttpTimeoutException e) { last = e; why.add(host + " demorou"); }
                catch (Exception e) { last = e; why.add(host + " " + e.getClass().getSimpleName()); }
                System.err.println("[radar] Overpass: " + last);
            }
            if (round == 0) Thread.sleep(3000);
        }
        throw new Down("O mapa não respondeu agora (" + String.join(", ", new LinkedHashSet<>(why)) + "). Tente de novo em 1 minuto.", last);
    }

    @SuppressWarnings("unchecked")
    static List<Place> places(String json, Query q, String bairroUsado) {
        Map<String, Object> res = (Map<String, Object>) Json.parse(json);
        List<Place> withPhone = new ArrayList<>(), without = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (!(res.get("elements") instanceof List<?> els)) return List.of();
        for (Object o : els) {
            if (!(o instanceof Map<?, ?> e) || !(e.get("tags") instanceof Map<?, ?> tg)) continue;
            Map<String, String> t = new HashMap<>();
            tg.forEach((k, v) -> t.put(String.valueOf(k), String.valueOf(v)));
            String name = t.get("name");
            if (name == null || name.isBlank()) continue;
            if (t.keySet().stream().anyMatch(k -> k.startsWith("disused:") || k.startsWith("abandoned:") || k.startsWith("was:")) || "vacant".equals(t.get("shop"))) continue;
            String id = "osm:" + e.get("type") + "/" + e.get("id");
            // a mesma empresa às vezes aparece como ponto e como prédio
            String dup = InsightsApi.fold(name).replaceAll("[^a-z0-9]", "") + "|" + String.valueOf(t.get("addr:street"));
            if (!seen.add(id) || !seen.add(dup)) continue;
            Double lat = null, lon = null;
            if (e.get("lat") instanceof Number a && e.get("lon") instanceof Number b) { lat = a.doubleValue(); lon = b.doubleValue(); }
            else if (e.get("center") instanceof Map<?, ?> c && c.get("lat") instanceof Number a && c.get("lon") instanceof Number b) { lat = a.doubleValue(); lon = b.doubleValue(); }

            String[] phone = phone(t);
            String site = first(t, "website", "contact:website", "url", "brand:website");
            if (site != null && !site.matches("(?i)https?://.*")) site = "http://" + site.replaceFirst("^//", "");   // sem protocolo: http (quem tem https redireciona)
            if (site == null) {
                String ig = first(t, "contact:instagram", "instagram");
                if (ig != null) site = ig.matches("(?i)https?://.*") ? ig : "https://www.instagram.com/" + ig.replaceAll("^@", "").replaceAll(".*instagram\\.com/", "");
                else {
                    String fb = first(t, "contact:facebook", "facebook");
                    if (fb != null) site = fb.matches("(?i)https?://.*") ? fb : "https://www.facebook.com/" + fb.replaceAll(".*facebook\\.com/", "");
                }
            }
            String street = t.get("addr:street"), num = t.get("addr:housenumber");
            String bairro = first(t, "addr:suburb", "addr:neighbourhood", "addr:district");
            if (bairro == null) bairro = bairroUsado;
            String cidade = first(t, "addr:city");
            if (cidade == null) cidade = q.cidade();
            StringBuilder addr = new StringBuilder();
            if (street != null) addr.append(street).append(num != null ? ", " + num : "");
            if (bairro != null) addr.append(addr.isEmpty() ? "" : " - ").append(bairro);
            addr.append(addr.isEmpty() ? "" : ", ").append(cidade);
            String maps = "https://www.google.com/maps/search/?api=1&query=" + URLEncoder.encode(name + " " + addr, StandardCharsets.UTF_8);
            if (lat != null && street == null) maps = "https://www.google.com/maps/search/?api=1&query=" + String.format(Locale.ROOT, "%.6f,%.6f", lat, lon);
            String type = Arrays.stream(new String[]{"shop", "amenity", "healthcare", "office", "craft", "leisure", "tourism"}).filter(t::containsKey).findFirst().map(k -> k + "=" + t.get(k)).orElse("establishment");
            Place p = new Place(id, name.strip(), addr.toString(), phone[0], phone[1], site, null, 0, maps, type, "OPERATIONAL", hours(t.get("opening_hours")), List.of());
            (phone[0] != null ? withPhone : without).add(p);
        }
        // primeiro quem tem telefone (dá para chamar no WhatsApp); até 80 por busca
        List<Place> out = new ArrayList<>(withPhone);
        out.addAll(without);
        return out.size() > 80 ? new ArrayList<>(out.subList(0, 80)) : out;
    }

    private static String first(Map<String, String> t, String... keys) {
        for (String k : keys) { String v = t.get(k); if (v != null && !v.isBlank()) return v.split(";")[0].strip(); }
        return null;
    }

    /** {nacional "(41) 99999-0000", internacional "+55 41 99999-0000"}; celular/WhatsApp primeiro. */
    static String[] phone(Map<String, String> t) {
        String fallback = null;
        for (String k : new String[]{"contact:whatsapp", "whatsapp", "contact:mobile", "mobile", "phone", "contact:phone", "phone:mobile"}) {
            String v = t.get(k);
            if (v == null) continue;
            for (String one : v.split("[;/]")) {
                String dg = one.replaceAll("\\D", "");
                if (dg.startsWith("55") && dg.length() >= 12) dg = dg.substring(2);
                if (dg.startsWith("0")) dg = dg.replaceFirst("^0+", "");
                if (dg.length() == 10 || dg.length() == 11) {
                    if (dg.length() == 11 && dg.charAt(2) == '9') return fmt(dg);
                    if (fallback == null) fallback = dg;
                }
            }
        }
        return fallback == null ? new String[]{null, null} : fmt(fallback);
    }

    private static String[] fmt(String dg) {
        String ddd = dg.substring(0, 2), n = dg.substring(2), loc = n.substring(0, n.length() - 4) + "-" + n.substring(n.length() - 4);
        return new String[]{"(" + ddd + ") " + loc, "+55 " + ddd + " " + loc};
    }

    // ------------------------------------------------------------------ horário: "Mo-Fr 08:00-18:00; Sa 08:00-12:00" → formato do Google
    private static final String[] OSM_DAYS = {"Mo", "Tu", "We", "Th", "Fr", "Sa", "Su"};
    private static final String[] PT_DAYS = {"segunda-feira", "terça-feira", "quarta-feira", "quinta-feira", "sexta-feira", "sábado", "domingo"};
    private static final Pattern RULE = Pattern.compile("^((?:(?:Mo|Tu|We|Th|Fr|Sa|Su)(?:-(?:Mo|Tu|We|Th|Fr|Sa|Su))?,?)+)?\\s*(off|closed|\\d{1,2}:\\d\\d-\\d{1,2}:\\d\\d(?:\\s*,\\s*\\d{1,2}:\\d\\d-\\d{1,2}:\\d\\d)*)$");

    static String hours(String oh) {
        if (oh == null || oh.isBlank()) return null;
        String s = oh.strip();
        if (s.equals("24/7")) { StringBuilder b = new StringBuilder(); for (int i = 0; i < 7; i++) b.append(i > 0 ? "; " : "").append(PT_DAYS[i]).append(": Atendimento 24 horas"); return b.toString(); }
        String[] day = new String[7];
        for (String rule : s.split(";")) {
            rule = rule.strip();
            if (rule.isEmpty()) continue;
            if (rule.startsWith("PH")) continue;                       // feriados: ignora
            Matcher m = RULE.matcher(rule);
            if (!m.matches()) return null;                             // formato que não entendo: melhor não mostrar
            boolean[] on = new boolean[7];
            if (m.group(1) == null) Arrays.fill(on, true);
            else for (String part : m.group(1).split(",")) {
                if (part.isEmpty()) continue;
                String[] ab = part.split("-");
                int a = Arrays.asList(OSM_DAYS).indexOf(ab[0]), z = ab.length > 1 ? Arrays.asList(OSM_DAYS).indexOf(ab[1]) : a;
                for (int i = a; ; i = (i + 1) % 7) { on[i] = true; if (i == z) break; }
            }
            String val = m.group(2).matches("off|closed") ? "Fechado" : Arrays.stream(m.group(2).split(",")).map(x -> pad(x.strip()).replace("-", "–")).reduce((x, y) -> x + ", " + y).orElse("");
            for (int i = 0; i < 7; i++) if (on[i]) day[i] = val;
        }
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 7; i++) b.append(i > 0 ? "; " : "").append(PT_DAYS[i]).append(": ").append(day[i] == null ? "Fechado" : day[i]);
        return b.toString();
    }

    private static String pad(String range) {
        String[] ab = range.split("-");
        return Arrays.stream(ab).map(x -> x.length() == 4 ? "0" + x : x).reduce((x, y) -> x + "-" + y).orElse(range);
    }
}
