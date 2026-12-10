package br.com.nexo;

import br.com.nexo.Models.*;

import java.time.Year;
import java.util.*;

/** Protótipo do site que oferecemos à empresa: uma página moderna com as fotos, os serviços e os dados reais dela. */
public final class Prototype {
    private Prototype() {}

    /** Estilo por tipo de negócio: cor, fonte de título, nomes das seções e textos de apoio (sem afirmar nada sobre a empresa). */
    record Family(String id, String color, String accent, String servicesTitle, String cta, String lead, String[] steps,
                  String font, String fontQuery, int weight, boolean upper, String icon) {}

    private static final String I_SPARK = "<path d='M12 3v4M12 17v4M3 12h4M17 12h4M5.6 5.6l2.8 2.8M15.6 15.6l2.8 2.8M5.6 18.4l2.8-2.8M15.6 8.4l2.8-2.8'/>";
    private static final List<Map.Entry<String, Family>> FAMILIES = List.of(
        Map.entry("dent|odonto|clinic|clínic|médic|medic|fisio|psic|nutri|saúde|saude|laborat|derma|oftalm|pediatr|ortoped|fono", new Family("saude", "#0e7490", "#67e8f9", "Tratamentos", "Agendar consulta", "Cuidado de verdade, perto de você.", new String[]{"Chame no WhatsApp e escolha o melhor horário", "Venha até nós no dia marcado", "Receba o acompanhamento de que precisa"},
            "'Plus Jakarta Sans'", "Plus+Jakarta+Sans:wght@700;800", 800, false, "<path d='M12 21s-7-4.4-7-10a4 4 0 0 1 7-2.6A4 4 0 0 1 19 11c0 5.6-7 10-7 10z'/>")),
        Map.entry("salão|salao|barbear|estétic|estetic|manicure|cabele|spa|sobrancel|cílio|cilio|depila|maquia|beleza|nail", new Family("beleza", "#9d174d", "#f9a8d4", "Serviços", "Agendar horário", "O seu momento de cuidar de você.", new String[]{"Escolha o serviço", "Agende pelo WhatsApp em um minuto", "É só chegar e aproveitar"},
            "'Playfair Display'", "Playfair+Display:wght@700;800", 800, false, "<circle cx='6' cy='6' r='3'/><circle cx='6' cy='18' r='3'/><path d='M20 4 8.1 15.9M14.5 14.5 20 20M8.1 8.1 12 12'/>")),
        Map.entry("restaur|pizz|lanch|hamburg|burger|padar|confeit|cafeter|café|cafe|bar |boteco|açaí|acai|sorvet|doce|marmit|churrasc|sushi|comida|food|bistr", new Family("comida", "#c2410c", "#fdba74", "Cardápio", "Pedir pelo WhatsApp", "Feito com carinho, servido com sabor.", new String[]{"Veja o cardápio", "Peça pelo WhatsApp", "Retire ou receba em casa"},
            "'Bricolage Grotesque'", "Bricolage+Grotesque:wght@700;800", 800, false, "<path d='M3 11h18M5 11a7 7 0 0 1 14 0M4 15h16l-1.5 4h-13z'/>")),
        Map.entry("academ|crossfit|pilates|yoga|personal|dança|danca|luta|muay|jiu|funcional|box", new Family("fitness", "#111827", "#a3e635", "Modalidades", "Agendar aula experimental", "Seu treino, do seu jeito.", new String[]{"Fale com a gente no WhatsApp", "Faça uma aula experimental", "Comece a treinar"},
            "'Anton'", "Anton", 400, true, "<path d='M6 7v10M18 7v10M3 9v6M21 9v6M6 12h12'/>")),
        Map.entry("oficina|mecânic|mecanic|auto ?cent|funilar|lava|autope|borrach|retífica|retifica|elétrica automotiva|pneu|moto", new Family("auto", "#1f2937", "#f59e0b", "Serviços", "Pedir orçamento", "Seu veículo em boas mãos.", new String[]{"Mande o modelo e o problema no WhatsApp", "Receba o orçamento", "Agende o serviço"},
            "'Archivo Black'", "Archivo+Black", 400, true, "<path d='M14.7 6.3a4 4 0 0 0-5.4 5.4L3 18l3 3 6.3-6.3a4 4 0 0 0 5.4-5.4l-2.5 2.5-2.5-.5-.5-2.5z'/>")),
        Map.entry("pet|veterin|banho e tosa|tosa|agropec", new Family("pet", "#6d28d9", "#c4b5fd", "Serviços", "Agendar pelo WhatsApp", "Carinho e cuidado para quem você ama.", new String[]{"Agende pelo WhatsApp", "Traga o seu pet", "Ele volta feliz para casa"},
            "'Fredoka'", "Fredoka:wght@600;700", 700, false, "<circle cx='5' cy='10' r='2'/><circle cx='9' cy='6' r='2'/><circle cx='15' cy='6' r='2'/><circle cx='19' cy='10' r='2'/><path d='M8 17c0-3 2-5 4-5s4 2 4 5-2 3-4 3-4 0-4-3z'/>")),
        Map.entry("advog|advoc|contab|contador|imobili|corretor|arquitet|engenh|consult|despach|seguro|financ", new Family("profissional", "#1e3a8a", "#93c5fd", "Áreas de atuação", "Falar com um especialista", "Atendimento próximo e resolutivo.", new String[]{"Conte o seu caso pelo WhatsApp", "Receba a orientação inicial", "Siga com tranquilidade"},
            "'Fraunces'", "Fraunces:wght@700;800", 800, false, "<path d='M12 3v18M5 7h14M7 7l-3 7a3 3 0 0 0 6 0zM17 7l-3 7a3 3 0 0 0 6 0z'/>")),
        Map.entry("constru|reforma|eletric|encanad|marcenar|vidra|serralh|pintor|pintura|material|gesso|telhad|climatiz|ar condicionado|dedetiz|limpeza", new Family("casa", "#92400e", "#fcd34d", "Serviços", "Pedir orçamento", "Serviço bem feito, do começo ao fim.", new String[]{"Mande fotos e detalhes pelo WhatsApp", "Receba o orçamento", "Agendamos o serviço"},
            "'Archivo Black'", "Archivo+Black", 400, true, "<path d='M3 11 12 4l9 7M5 10v10h14V10M10 20v-6h4v6'/>")),
        Map.entry("escola|curso|idioma|inglês|ingles|reforço|reforco|autoescola|colégio|colegio|creche|música|musica", new Family("educacao", "#1d4ed8", "#93c5fd", "Cursos", "Falar com a secretaria", "Aprender pode ser leve.", new String[]{"Fale com a gente pelo WhatsApp", "Conheça a turma ideal", "Comece as aulas"},
            "'Nunito'", "Nunito:wght@800;900", 900, false, "<path d='M2 9 12 4l10 5-10 5zM6 11v5c3 2 9 2 12 0v-5'/>")));
    private static final Family DEFAULT = new Family("geral", "#0f766e", "#5eead4", "Serviços", "Falar no WhatsApp", "Qualidade e atendimento de perto.", new String[]{"Fale com a gente no WhatsApp", "Tire suas dúvidas", "Venha nos visitar"},
        "'Plus Jakarta Sans'", "Plus+Jakarta+Sans:wght@700;800", 800, false, I_SPARK);

    static Family family(String nicho, String type) {
        String n = (nicho == null ? "" : nicho.toLowerCase()) + " " + (type == null ? "" : type.toLowerCase().replace('_', ' '));
        for (var e : FAMILIES) if (java.util.regex.Pattern.compile(e.getKey()).matcher(n).find()) return e.getValue();
        return DEFAULT;
    }

    static String esc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length());
        for (char c : s.toCharArray()) switch (c) { case '<' -> b.append("&lt;"); case '>' -> b.append("&gt;"); case '&' -> b.append("&amp;"); case '"' -> b.append("&quot;"); case '\'' -> b.append("&#39;"); default -> b.append(c); }
        return b.toString();
    }
    private static String url(String s) { return s == null || !s.matches("(?i)https?://[^\\s\"'<>]+") ? "#" : esc(s); }

    /** Cor da marca da empresa, se for escura o bastante para texto branco; senão, a do tipo de negócio. */
    static String brand(String c, Family f) {
        if (c == null || !c.matches("#[0-9a-fA-F]{6}")) return f.color();
        int r = Integer.parseInt(c.substring(1, 3), 16), g = Integer.parseInt(c.substring(3, 5), 16), b = Integer.parseInt(c.substring(5, 7), 16);
        double lum = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255;
        return lum > 0.6 ? f.color() : c;
    }
    /** Mistura a cor com branco (k = 0..1): o segundo tom dos degradês. */
    static String lighten(String c, double k) {
        int r = Integer.parseInt(c.substring(1, 3), 16), g = Integer.parseInt(c.substring(3, 5), 16), b = Integer.parseInt(c.substring(5, 7), 16);
        return String.format("#%02x%02x%02x", (int) (r + (255 - r) * k), (int) (g + (255 - g) * k), (int) (b + (255 - b) * k));
    }

    static String initials(String name) {
        String[] w = name.replaceAll("[^\\p{L}\\s]", " ").strip().split("\\s+");
        return (w.length == 0 || w[0].isEmpty() ? "N" : (w[0].substring(0, 1) + (w.length > 1 && !w[w.length - 1].isEmpty() ? w[w.length - 1].substring(0, 1) : ""))).toUpperCase();
    }

    /** Fotos na ordem em que entram no protótipo: do site da empresa, depois as do Google enviadas pela própria empresa, depois as demais do Google. */
    static List<Photo> ordered(Prospect p) {
        List<Photo> out = new ArrayList<>();
        p.photos.stream().filter(x -> "site".equals(x.src)).forEach(out::add);
        // fotos do Google gastam a cota gratuita (1.000 por mês): no máximo 4 por protótipo
        p.photos.stream().filter(x -> "google".equals(x.src)).sorted(Comparator.comparing((Photo x) -> !x.own)).limit(4).forEach(out::add);
        return out.size() > 9 ? out.subList(0, 9) : out;
    }

    /** "Ter a sáb · 09:00–19:00" quando os dias abertos têm o mesmo horário e são seguidos; senão null. */
    static String hrsOpen(String hours) {
        List<String[]> h = hours(hours);
        if (h.size() != 7) return null;
        int a = -1, z = -1; String val = null;
        for (int i = 0; i < 7; i++) {
            String v = h.get(i)[1];
            if (v.equalsIgnoreCase("Fechado")) { if (a >= 0 && z < 0) z = i - 1; continue; }
            if (z >= 0) return null;                       // aberto de novo depois de um dia fechado
            if (a < 0) { a = i; val = v; } else if (!v.equals(val)) return null;
        }
        if (a < 0) return null;
        if (z < 0) z = 6;
        String[] ab = {"Seg", "Ter", "Qua", "Qui", "Sex", "Sáb", "Dom"};
        return (a == z ? ab[a] : ab[a] + " a " + ab[z].toLowerCase(Locale.ROOT)) + " · " + val;
    }

    private static String cap(String s) { s = s.strip(); return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1); }
    private static String icon(String paths, int size) { return "<svg width=\"" + size + "\" height=\"" + size + "\" viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"1.8\" stroke-linecap=\"round\" stroke-linejoin=\"round\" aria-hidden=\"true\">" + paths + "</svg>"; }
    private static final String P_STAR = "<path d='m12 3 2.7 5.6 6.1.9-4.4 4.3 1 6.1L12 17l-5.4 2.9 1-6.1-4.4-4.3 6.1-.9z'/>";
    private static final String P_PIN = "<path d='M12 21s-7-6.2-7-11.5A7 7 0 0 1 19 9.5C19 14.8 12 21 12 21z'/><circle cx='12' cy='9.5' r='2.5'/>";
    private static final String P_CHAT = "<path d='M21 12a8.5 8.5 0 0 1-12.6 7.4L3 21l1.6-5.2A8.5 8.5 0 1 1 21 12z'/>";
    private static final String P_CLOCK = "<circle cx='12' cy='12' r='9'/><path d='M12 7v5l3 2'/>";
    private static final String P_CHECK = "<circle cx='12' cy='12' r='9'/><path d='m8 12 3 3 5-6'/>";
    private static final String P_PHONE = "<path d='M5 4h4l2 5-2.5 1.5a11 11 0 0 0 5 5L15 13l5 2v4a2 2 0 0 1-2 2A16 16 0 0 1 3 6a2 2 0 0 1 2-2z'/>";
    private static final String P_MAIL = "<rect x='3' y='5' width='18' height='14' rx='2'/><path d='m3 7 9 6 9-6'/>";
    private static final String P_IG = "<rect x='3' y='3' width='18' height='18' rx='5'/><circle cx='12' cy='12' r='4'/><circle cx='17.5' cy='6.5' r='.6' fill='currentColor'/>";
    private static final String P_MAP = "<path d='m9 4-6 2v14l6-2 6 2 6-2V4l-6 2z'/><path d='M9 4v14M15 6v14'/>";
    private static final String P_LEFT = "<path d='m15 6-6 6 6 6'/>", P_RIGHT = "<path d='m9 6 6 6-6 6'/>";
    private static final String WA = "<svg width=\"20\" height=\"20\" viewBox=\"0 0 24 24\" fill=\"currentColor\" aria-hidden=\"true\"><path d=\"M12.04 2C6.58 2 2.13 6.45 2.13 11.91c0 1.75.46 3.45 1.32 4.95L2.05 22l5.25-1.38c1.45.79 3.08 1.21 4.74 1.21 5.46 0 9.91-4.45 9.91-9.91C21.95 6.45 17.5 2 12.04 2zm5.8 14.03c-.24.68-1.41 1.3-1.95 1.38-.5.07-1.13.1-1.82-.11-.42-.13-.96-.31-1.65-.61-2.9-1.25-4.79-4.17-4.94-4.36-.14-.19-1.18-1.57-1.18-3s.75-2.13 1.02-2.42c.27-.29.58-.36.78-.36h.56c.18 0 .42-.07.65.5.24.58.82 2.01.89 2.15.07.15.12.32.02.51-.1.19-.15.31-.29.48-.15.17-.31.38-.44.51-.15.15-.3.31-.13.6.17.29.75 1.24 1.61 2.01 1.11.99 2.04 1.3 2.33 1.44.29.15.46.12.63-.07.17-.19.73-.85.92-1.14.19-.29.39-.24.65-.15.27.1 1.68.79 1.97.94.29.15.48.22.55.34.07.12.07.7-.17 1.38z\"/></svg>";

    private static String TEMPLATE;
    private static synchronized String template() {
        if (TEMPLATE == null) try (var in = Prototype.class.getResourceAsStream("/prototype.html")) { TEMPLATE = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8); }
        catch (Exception e) { throw new IllegalStateException("prototype.html não encontrado", e); }
        return TEMPLATE;
    }

    static String wa(Prospect p, String text) {
        if (p.whatsapp == null) return null;
        return "https://wa.me/" + p.whatsapp + "?text=" + java.net.URLEncoder.encode(text, java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20");
    }
    private static String fmt1(double v) { return String.format(Locale.ROOT, "%.1f", v).replace('.', ','); }
    /** "segunda-feira: 08:00–18:00; …" → [["Segunda", "08:00–18:00"], …] */
    static List<String[]> hours(String h) {
        List<String[]> out = new ArrayList<>();
        if (h == null || h.isBlank()) return out;
        for (String d : h.split(";\\s*")) { int k = d.indexOf(':'); if (k > 0) out.add(new String[]{cap(d.substring(0, k).replace("-feira", "")), d.substring(k + 1).strip()}); }
        return out;
    }

    /** Monta o protótipo completo (página única, com animações, celular e computador) a partir só dos dados reais da empresa. */
    public static String html(Prospect p, RadarConfig cfg, String publicBase) { return html(p, cfg, publicBase, ""); }

    public static String html(Prospect p, RadarConfig cfg, String publicBase, String nonce) {
        Family f = family(p.nicho, p.primaryType);
        String color = brand(p.color, f), name = esc(p.name), base = publicBase.replaceAll("/+$", "");
        String agency = cfg.agency == null || cfg.agency.isBlank() ? "Nexo" : cfg.agency;
        String waMain = wa(p, "Olá! Vi o site da " + p.name + " e queria mais informações.");
        List<Photo> photos = ordered(p);
        java.util.function.IntFunction<String> ph = i -> base + "/p/" + p.slug + "/foto/" + i;
        String headline = p.headline != null && !p.headline.isBlank() ? p.headline : p.name;
        String place = p.bairro != null && !p.bairro.isBlank() && p.inBairro ? p.bairro + (p.cidade != null ? ", " + p.cidade : "") : p.cidade;
        String sub = p.subheadline != null && !p.subheadline.isBlank() ? p.subheadline : f.lead() + (place != null ? " Em " + place + "." : "");
        boolean rated = p.rating != null && p.reviews >= 5;
        List<String[]> hrs = hours(p.hours);
        boolean hasServices = !p.services.isEmpty();
        String servicesAnchor = hasServices ? "#servicos" : "#como";
        Map<String, String> v = new LinkedHashMap<>();
        v.put("TITLE", name + " · prévia do novo site");
        v.put("DESC", esc(sub));
        v.put("OG_IMAGE", photos.isEmpty() ? "" : "<meta property=\"og:image\" content=\"" + esc(ph.apply(0)) + "\">");
        v.put("COLOR", color); v.put("COLOR2", lighten(color, 0.28)); v.put("ACCENT", f.accent());
        v.put("FONTS", "https://fonts.googleapis.com/css2?family=Inter:wght@400;500;600;700;800&family=" + f.fontQuery() + "&display=swap");
        v.put("FONT_DISPLAY", f.font() + ",system-ui,sans-serif"); v.put("FW", String.valueOf(f.weight())); v.put("TT", f.upper() ? "uppercase" : "none");
        v.put("NONCE", esc(nonce));

        // abertura: as iniciais desenhadas em traço, depois acesas (igual ao site de referência)
        String ini = esc(initials(p.name));
        boolean longName = p.name.length() > 18;
        v.put("INTRO", "<div class=\"intro\" aria-hidden=\"true\"><svg viewBox=\"0 0 600 240\"><text x=\"300\" y=\"150\" text-anchor=\"middle\">" + ini + "</text>"
            + "<text class=\"sub\" x=\"300\" y=\"210\" text-anchor=\"middle\"" + (longName ? " textLength=\"560\" lengthAdjust=\"spacingAndGlyphs\"" : "") + ">" + esc(p.name.toUpperCase(Locale.ROOT)) + "</text></svg></div>");

        // avisos que trocam sozinhos (só fatos)
        List<String> ann = new ArrayList<>();
        if (p.whatsapp != null) ann.add("Atendimento direto pelo WhatsApp");
        if (rated) ann.add("Nota " + fmt1(p.rating) + " no Google · " + p.reviews + " avaliações");
        if (place != null) ann.add("No " + place);
        if (ann.isEmpty()) ann.add(f.lead());
        StringBuilder an = new StringBuilder("<div class=\"ann\" role=\"marquee\" aria-live=\"off\">");
        for (int i = 0; i < ann.size(); i++) an.append("<span").append(i == 0 ? " class=\"on\"" : "").append(">").append(esc(ann.get(i))).append("</span>");
        v.put("ANNOUNCE", an.append("</div>").toString());

        // cabeçalho + menu do celular
        List<String[]> nav = new ArrayList<>();
        nav.add(new String[]{servicesAnchor, hasServices ? f.servicesTitle() : "Como funciona"});
        if (photos.size() >= 3) nav.add(new String[]{"#fotos", "Fotos"});
        if (rated) nav.add(new String[]{"#avaliacoes", "Avaliações"});
        nav.add(new String[]{"#contato", "Contato"});
        StringBuilder hd = new StringBuilder("<header><div class=\"w hb\"><a class=\"brand\" href=\"#\" aria-label=\"" + name + ", início\">");
        if (p.logo != null && p.logo.matches("(?i)https?://.*")) hd.append("<img src=\"").append(url(p.logo)).append("\" alt=\"\">");
        else hd.append("<span class=\"mark\">").append(ini).append("</span>");
        hd.append("<span class=\"bname\">").append(name).append("</span></a><nav class=\"main\" aria-label=\"Seções\">");
        for (String[] n : nav) hd.append("<a href=\"").append(n[0]).append("\">").append(esc(n[1])).append("</a>");
        hd.append("</nav>");
        if (waMain != null) hd.append("<a class=\"btn pri hcta\" href=\"").append(esc(waMain)).append("\">").append(esc(f.cta())).append("</a>");
        hd.append("<button class=\"burger\" type=\"button\" aria-label=\"Abrir menu\" aria-expanded=\"false\"><i></i></button></div></header><div class=\"drawer\">");
        for (String[] n : nav) hd.append("<a href=\"").append(n[0]).append("\">").append(esc(n[1])).append("</a>");
        if (waMain != null) hd.append("<a class=\"btn wa\" href=\"").append(esc(waMain)).append("\">").append(WA).append(esc(f.cta())).append("</a>");
        v.put("HEADER", hd.append("</div>").toString());

        // carrossel: uma tela por foto (até 3), cada uma com um recado verdadeiro
        int nSlides = Math.max(1, Math.min(3, photos.size()));
        StringBuilder hero = new StringBuilder("<section class=\"hero" + (photos.isEmpty() ? " noimg" : "") + "\" aria-roledescription=\"carrossel\" aria-label=\"Destaques\">");
        for (int i = 0; i < nSlides; i++) {
            hero.append("<div class=\"slide").append(i == 0 ? " on" : "").append("\" role=\"group\" aria-roledescription=\"slide\" aria-label=\"").append(i + 1).append(" de ").append(nSlides).append("\">");
            hero.append(photos.size() > i ? "<img class=\"bg\" src=\"" + esc(ph.apply(i)) + "\" alt=\"\"" + (i > 0 ? " loading=\"lazy\"" : "") + ">" : "<div class=\"grad\"></div>");
            if (photos.isEmpty()) {
                // sem fotos (empresa achada no mapa, sem site): arte animada com o ícone do nicho no lugar da foto
                String open = hrsOpen(p.hours);
                hero.append("<div class=\"art\" aria-hidden=\"true\"><span class=\"ring\"></span><span class=\"ring r2\"></span><span class=\"ring r3\"></span><span class=\"ico\">").append(icon(f.icon(), 120)).append("</span>");
                hero.append("<span class=\"chip c1\">").append(icon(p.whatsapp != null ? P_CHAT : P_PIN, 20)).append(p.whatsapp != null ? "Resposta pelo WhatsApp" : esc(p.bairro != null ? p.bairro : p.cidade == null ? "Perto de você" : p.cidade)).append("</span>");
                hero.append("<span class=\"chip c2\">").append(icon(P_CLOCK, 20)).append(open != null ? esc(open) : esc(f.cta()) + " online").append("</span></div>");
            }
            hero.append("<div class=\"w\">");
            String kick = cap(p.nicho == null ? "" : p.nicho) + (place != null && p.bairro != null && p.inBairro ? " · " + p.bairro : "");
            if (i == 0) {
                hero.append("<span class=\"kick\"><b></b>").append(esc(kick.isBlank() ? p.name : kick)).append("</span>");
                hero.append("<h1 class=\"disp\">").append(esc(headline)).append("</h1><p>").append(esc(sub)).append("</p><div class=\"acts\">");
                if (waMain != null) hero.append("<a class=\"btn wa\" href=\"").append(esc(waMain)).append("\">").append(WA).append(esc(f.cta())).append("</a>");
                hero.append("<a class=\"btn ghost\" href=\"").append(servicesAnchor).append("\">").append(hasServices ? "Ver " + esc(f.servicesTitle().toLowerCase(Locale.ROOT)) : "Como funciona").append("</a></div>");
            } else if (i == 1) {
                hero.append("<span class=\"kick\"><b></b>").append(rated ? "Avaliações no Google" : "Conheça").append("</span>");
                hero.append("<h2 class=\"disp\">").append(rated ? "Nota " + fmt1(p.rating) + " de quem já foi atendido" : "Conheça a " + name).append("</h2>");
                hero.append("<p>").append(rated ? p.reviews + " avaliações no Google. Venha conferir por que os clientes voltam." : esc(f.lead())).append("</p><div class=\"acts\">");
                if (p.mapsUrl != null) hero.append("<a class=\"btn ghost\" href=\"").append(url(p.mapsUrl)).append("\">").append(rated ? "Ver avaliações" : "Ver no mapa").append("</a>");
                if (waMain != null) hero.append("<a class=\"btn wa\" href=\"").append(esc(waMain)).append("\">").append(WA).append("WhatsApp</a>");
                hero.append("</div>");
            } else {
                hero.append("<span class=\"kick\"><b></b>Fale com a gente</span><h2 class=\"disp\">").append(esc(f.cta())).append(" em poucos cliques</h2>");
                hero.append("<p>").append(p.address != null ? esc(p.address) : esc(f.lead())).append("</p><div class=\"acts\">");
                if (waMain != null) hero.append("<a class=\"btn wa\" href=\"").append(esc(waMain)).append("\">").append(WA).append("Chamar no WhatsApp</a>");
                if (p.mapsUrl != null) hero.append("<a class=\"btn ghost\" href=\"").append(url(p.mapsUrl)).append("\">Como chegar</a>");
                hero.append("</div>");
            }
            hero.append("</div></div>");
        }
        if (nSlides > 1) {
            hero.append("<button class=\"arr prev\" type=\"button\" aria-label=\"Slide anterior\">").append(icon(P_LEFT, 22)).append("</button><button class=\"arr next\" type=\"button\" aria-label=\"Próximo slide\">").append(icon(P_RIGHT, 22)).append("</button><div class=\"dots\" role=\"tablist\">");
            for (int i = 0; i < nSlides; i++) hero.append("<button type=\"button\" role=\"tab\" aria-label=\"Slide ").append(i + 1).append("\" aria-selected=\"").append(i == 0).append("\"></button>");
            hero.append("</div>");
        }
        v.put("HERO", hero.append("</section>").toString());

        // faixa de confiança: 4 itens, verdadeiros primeiro
        List<String[]> tr = new ArrayList<>();
        if (rated) tr.add(new String[]{P_STAR, "Nota " + fmt1(p.rating) + " no Google", p.reviews + " avaliações de clientes"});
        if (place != null) tr.add(new String[]{P_PIN, "No " + (p.bairro != null && p.inBairro ? p.bairro : p.cidade), p.address != null ? p.address.replaceAll(" - .*$", "") : place});
        if (p.whatsapp != null) tr.add(new String[]{P_CHAT, "Atendimento pelo WhatsApp", "Fale direto com a gente"});
        String[] firstOpen = hrs.stream().filter(x -> !x[1].equalsIgnoreCase("Fechado")).findFirst().orElse(null);
        if (firstOpen != null) tr.add(new String[]{P_CLOCK, "Horário de atendimento", hrsOpen(p.hours) != null ? hrsOpen(p.hours) : firstOpen[0] + ": " + firstOpen[1]});
        for (String st : f.steps()) { if (tr.size() >= 4) break; tr.add(new String[]{P_CHECK, st, f.lead()}); }
        StringBuilder t = new StringBuilder("<div class=\"trust\"><div class=\"w st\">");
        for (String[] x : tr.subList(0, Math.min(4, tr.size()))) t.append("<div class=\"ti rv\">").append(icon(x[0], 30)).append("<div><b>").append(esc(x[1])).append("</b><small>").append(esc(x[2])).append("</small></div></div>");
        v.put("TRUST", t.append("</div></div>").toString());

        // atalhos em círculo (serviços com foto)
        if (p.services.size() >= 3 && !photos.isEmpty()) {
            StringBuilder c = new StringBuilder("<section class=\"s\" style=\"padding-bottom:0\" aria-label=\"Atalhos\"><div class=\"w head rv\" style=\"justify-content:center;text-align:center\"><h2 class=\"disp\">" + esc(f.servicesTitle()) + " em destaque</h2></div><div class=\"circles st\">");
            for (int i = 0; i < Math.min(8, p.services.size()); i++) c.append("<a class=\"circ rv\" href=\"#servicos\"><i><img src=\"").append(esc(ph.apply(i % photos.size()))).append("\" alt=\"\" loading=\"lazy\"></i>").append(esc(p.services.get(i).name)).append("</a>");
            v.put("CIRCLES", c.append("</div></section>").toString());
        } else v.put("CIRCLES", "");

        // cartão de chamada
        v.put("CTA_CARD", waMain == null ? "" : "<div class=\"w\" style=\"margin-top:32px\"><a class=\"cta-card rv\" href=\"" + esc(waMain) + "\"><span class=\"q\">?</span><span><b>Não sabe por onde começar?</b><small>Conte pelo WhatsApp o que você precisa e a gente indica o melhor caminho.</small></span><em>Chamar agora →</em></a></div>");

        // serviços (só o que está no site; preço só quando escrito lá)
        StringBuilder sv = new StringBuilder();
        if (hasServices) {
            sv.append("<section class=\"s\" id=\"servicos\"><div class=\"w\"><div class=\"head rv\"><div><span class=\"eyebrow\">O que fazemos</span><h2 class=\"disp\">").append(esc(f.servicesTitle())).append("</h2></div>");
            if (waMain != null) sv.append("<a href=\"").append(esc(waMain)).append("\">Tirar dúvidas</a>");
            sv.append("</div><div class=\"grid st\">");
            for (int i = 0; i < Math.min(12, p.services.size()); i++) {
                Service s = p.services.get(i);
                String w = wa(p, "Olá! Tenho interesse em " + s.name + ".");
                sv.append("<article class=\"card rv\"><div class=\"ph\">");
                if (!photos.isEmpty()) sv.append("<img src=\"").append(esc(ph.apply((i + 1) % photos.size()))).append("\" alt=\"\" loading=\"lazy\">");
                else sv.append("<div class=\"ic\">").append(icon(f.icon(), 56)).append("</div>");
                sv.append("</div><div class=\"bd\"><h3>").append(esc(s.name)).append("</h3>");
                if (s.price != null && !s.price.isBlank()) sv.append("<div class=\"pr\">").append(esc(s.price)).append("</div>"); else sv.append("<div class=\"ask\">Consulte pelo WhatsApp</div>");
                if (w != null) sv.append("<a class=\"btn dark-btn go\" href=\"").append(esc(w)).append("\">Quero este</a>");
                sv.append("</div></article>");
            }
            sv.append("</div></div></section>");
        } else {
            sv.append("<section class=\"s\" id=\"como\"><div class=\"w\"><div class=\"head rv\"><div><span class=\"eyebrow\">Simples assim</span><h2 class=\"disp\">Como funciona</h2></div></div><div class=\"grid st\" style=\"grid-template-columns:repeat(auto-fit,minmax(240px,1fr))\">");
            int k = 1;
            for (String st : f.steps()) sv.append("<article class=\"card rv\"><div class=\"bd\" style=\"padding:28px\"><span class=\"mark\" style=\"align-self:flex-start;background:var(--c)\">").append(k++).append("</span><h3 style=\"font-size:20px;margin-top:14px\">").append(esc(st)).append("</h3></div></article>");
            sv.append("</div></div></section>");
        }
        v.put("SERVICES", sv.toString());

        // sobre
        if ((p.about != null && !p.about.isBlank()) || !p.highlights.isEmpty()) {
            StringBuilder ab = new StringBuilder("<section class=\"s alt\"><div class=\"w about\"><div class=\"rv\"><span class=\"eyebrow\">Quem somos</span><h2 class=\"disp\">Sobre a " + name + "</h2>");
            if (p.about != null && !p.about.isBlank()) ab.append("<p>").append(esc(p.about)).append("</p>");
            if (!p.highlights.isEmpty()) { ab.append("<ul class=\"hl\">"); for (String x : p.highlights) ab.append("<li>").append(icon(P_CHECK, 24)).append(esc(x)).append("</li>"); ab.append("</ul>"); }
            ab.append("</div>");
            if (!photos.isEmpty()) {
                ab.append("<div class=\"pic rv\"><img src=\"").append(esc(ph.apply(photos.size() > 1 ? 1 : 0))).append("\" alt=\"\" loading=\"lazy\">");
                if (rated) ab.append("<div class=\"badge\"><strong>").append(fmt1(p.rating)).append("</strong><small>nota no Google<br>").append(p.reviews).append(" avaliações</small></div>");
                ab.append("</div>");
            }
            v.put("ABOUT", ab.append("</div></section>").toString());
        } else v.put("ABOUT", "");

        // galeria com fotos reais
        if (photos.size() >= 3) {
            StringBuilder g = new StringBuilder("<section class=\"s\" id=\"fotos\"><div class=\"w\"><div class=\"head rv\"><div><span class=\"eyebrow\">Por dentro</span><h2 class=\"disp\">Fotos</h2></div></div><div class=\"gal st");
            // quantidade que fecha linhas inteiras: 1 grande + 4 ou 8 menores; com 3-4 fotos, todas do mesmo tamanho
            int n = photos.size() >= 9 ? 9 : photos.size() >= 5 ? 5 : photos.size();
            if (n < 5) g.append(" eq ").append(n % 2 == 1 ? "odd" : "even").append("\" style=\"grid-template-columns:repeat(").append(n).append(",1fr)");
            g.append("\">");
            for (int i = 0; i < n; i++) {
                Photo x = photos.get(i);
                g.append("<figure class=\"rv\"><img src=\"").append(esc(ph.apply(i))).append("\" alt=\"Foto da ").append(name).append("\" loading=\"lazy\">");
                if ("google".equals(x.src) && !x.own && x.author != null) {
                    g.append("<figcaption>Foto: ");
                    if (x.authorUri != null) g.append("<a href=\"").append(url(x.authorUri)).append("\">").append(esc(x.author)).append("</a>"); else g.append(esc(x.author));
                    g.append(" · Google</figcaption>");
                }
                g.append("</figure>");
            }
            v.put("GALLERY", g.append("</div></div></section>").toString());
        } else v.put("GALLERY", "");

        // avaliações (nota real do Google)
        v.put("REVIEWS", !rated ? "" : "<section class=\"s\" id=\"avaliacoes\" style=\"padding-top:0\"><div class=\"w\"><div class=\"rev rv\"><div><div class=\"big\" data-count=\"" + String.format(Locale.ROOT, "%.1f", p.rating) + "\">" + fmt1(p.rating) + "</div>"
            + "<div class=\"stars\" aria-label=\"" + fmt1(p.rating) + " de 5 estrelas\">" + "★".repeat((int) Math.round(p.rating)) + "<span style=\"opacity:.3\">" + "★".repeat(5 - (int) Math.round(p.rating)) + "</span></div></div>"
            + "<div><h2 class=\"disp\" style=\"font-size:clamp(26px,3.4vw,40px);margin-bottom:10px\">" + p.reviews + " avaliações no Google</h2><p>Quem já foi atendido pela " + name + " conta como foi. Veja as opiniões e venha conhecer.</p>"
            + (p.mapsUrl != null ? "<a class=\"btn\" style=\"background:#fff;color:var(--ink)\" href=\"" + url(p.mapsUrl) + "\">Ver avaliações no Google</a>" : "") + "</div></div></div></section>");

        // contato e horário
        StringBuilder ct = new StringBuilder("<section class=\"s alt\" id=\"contato\"><div class=\"w\"><div class=\"head rv\"><div><span class=\"eyebrow\">Contato</span><h2 class=\"disp\">Visite ou chame a gente</h2></div></div><div class=\"info st\"><div class=\"box rv\"><h3>Onde estamos</h3>");
        if (p.address != null) ct.append("<div class=\"row\">").append(icon(P_PIN, 22)).append("<span>").append(esc(p.address)).append("</span></div>");
        if (p.phone != null) ct.append("<div class=\"row\">").append(icon(P_PHONE, 22)).append("<span>").append(esc(p.phone)).append("</span></div>");
        if (p.email != null) ct.append("<div class=\"row\">").append(icon(P_MAIL, 22)).append("<span>").append(esc(p.email)).append("</span></div>");
        if (p.instagram != null) ct.append("<div class=\"row\">").append(icon(P_IG, 22)).append("<a href=\"").append(url(p.instagram)).append("\">Instagram</a></div>");
        ct.append("<div class=\"acts\">");
        if (waMain != null) ct.append("<a class=\"btn wa\" href=\"").append(esc(waMain)).append("\">").append(WA).append("WhatsApp</a>");
        if (p.mapsUrl != null) ct.append("<a class=\"btn pri\" href=\"").append(url(p.mapsUrl)).append("\">").append(icon(P_MAP, 20)).append("Como chegar</a>");
        ct.append("</div></div><div class=\"box rv\"><h3>Horário de atendimento</h3>");
        if (!hrs.isEmpty()) { ct.append("<ul class=\"hours\">"); for (String[] h : hrs) ct.append("<li><span>").append(esc(h[0])).append("</span><b>").append(esc(h[1])).append("</b></li>"); ct.append("</ul>"); }
        else ct.append("<p style=\"color:var(--mut)\">Fale com a gente pelo WhatsApp para saber os horários.</p>");
        v.put("CONTACT", ct.append("</div></div></div></section>").toString());

        // chamada final
        v.put("FINAL", "<section class=\"s\" style=\"padding-bottom:0\"><div class=\"w\"><div class=\"final rv\"><h2 class=\"disp\">Vamos conversar?</h2><p>" + esc(f.lead()) + " Fale agora com a " + name + ".</p>"
            + (waMain != null ? "<a class=\"btn\" href=\"" + esc(waMain) + "\">" + WA + esc(f.cta()) + "</a>" : "") + "</div></div></section>");

        // rodapé escuro em colunas
        StringBuilder ft = new StringBuilder("<footer><div class=\"w\"><div class=\"fg\"><div><span class=\"mark\">" + ini + "</span><p><b style=\"color:#fff\">" + name + "</b><br>" + esc(sub) + "</p>");
        List<String> pills = new ArrayList<>();
        if (p.nicho != null) pills.add(cap(p.nicho)); if (p.bairro != null && p.inBairro) pills.add(p.bairro); if (rated) pills.add("★ " + fmt1(p.rating));
        if (!pills.isEmpty()) { ft.append("<div class=\"pills\">"); for (String x : pills) ft.append("<span>").append(esc(x)).append("</span>"); ft.append("</div>"); }
        ft.append("</div><div><h4>Navegação</h4>");
        for (String[] n : nav) ft.append("<a href=\"").append(n[0]).append("\">").append(esc(n[1])).append("</a>");
        ft.append("</div><div><h4>Contato</h4>");
        if (waMain != null) ft.append("<a href=\"").append(esc(waMain)).append("\">WhatsApp</a>");
        if (p.phone != null) ft.append("<p>").append(esc(p.phone)).append("</p>");
        if (p.email != null) ft.append("<p>").append(esc(p.email)).append("</p>");
        if (p.instagram != null) ft.append("<a href=\"").append(url(p.instagram)).append("\">Instagram</a>");
        if (p.mapsUrl != null) ft.append("<a href=\"").append(url(p.mapsUrl)).append("\">Google Maps</a>");
        ft.append("</div><div><h4>Atendimento</h4>");
        if (!hrs.isEmpty()) for (String[] h : hrs.subList(0, Math.min(7, hrs.size()))) ft.append("<p>").append(esc(h[0])).append(": ").append(esc(h[1])).append("</p>");
        else ft.append("<p>Pelo WhatsApp</p>");
        ft.append("</div></div><div class=\"legal\"><span>© ").append(Year.now().getValue()).append(" ").append(name).append("</span><span>Prévia feita por ").append(esc(agency)).append(" · ainda não publicada</span></div></div></footer>");
        v.put("FOOTER", ft.toString());

        v.put("FLOATING", (waMain != null ? "<a class=\"fwa\" href=\"" + esc(waMain) + "\" aria-label=\"Falar no WhatsApp\">" + WA.replace("width=\"20\" height=\"20\"", "width=\"30\" height=\"30\"").replace("fill=\"currentColor\"", "fill=\"#fff\"") + "</a>" : "")
            + "<div class=\"preview\">Prévia<span class=\"lg\"> do novo site da <b>" + name + "</b>, feita por " + esc(agency) + "</span></div>");

        // uma passada só: texto da empresa que contenha "{{...}}" não é trocado de novo
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\{\\{([A-Z_0-9]+)}}").matcher(template());
        StringBuilder out = new StringBuilder();
        while (m.find()) m.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(v.getOrDefault(m.group(1), "")));
        m.appendTail(out);
        return out.toString();
    }

    /** Ilustração do modo simulado (no lugar de uma foto real). */
    public static String simPhoto(int n) { return simPhoto(n, false); }
    /** neutra = sem o texto "foto simulada" (usada quando a cota gratuita de fotos do Google do mês acabou). */
    public static String simPhoto(int n, boolean neutral) {
        String[][] pal = {{"#0e7490", "#67e8f9"}, {"#be185d", "#f9a8d4"}, {"#c2410c", "#fdba74"}, {"#1e3a8a", "#93c5fd"}, {"#15803d", "#86efac"}, {"#7c3aed", "#c4b5fd"}, {"#92400e", "#fcd34d"}, {"#0f766e", "#5eead4"}, {"#1f2937", "#9ca3af"}, {"#b91c1c", "#fca5a5"}, {"#4338ca", "#a5b4fc"}, {"#a16207", "#fde047"}};
        String[] c = pal[Math.floorMod(n, pal.length)];
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 800 600\"><defs><linearGradient id=\"g\" x1=\"0\" y1=\"0\" x2=\"1\" y2=\"1\"><stop offset=\"0\" stop-color=\"" + c[0] + "\"/><stop offset=\"1\" stop-color=\"" + c[1] + "\"/></linearGradient></defs>"
            + "<rect width=\"800\" height=\"600\" fill=\"url(#g)\"/><circle cx=\"" + (180 + n * 37 % 400) + "\" cy=\"" + (160 + n * 53 % 260) + "\" r=\"140\" fill=\"#fff\" opacity=\".12\"/><circle cx=\"620\" cy=\"470\" r=\"220\" fill=\"#000\" opacity=\".08\"/>"
            + (neutral ? "" : "<text x=\"400\" y=\"112\" text-anchor=\"middle\" font-family=\"system-ui,sans-serif\" font-size=\"16\" letter-spacing=\"2\" fill=\"#fff\" opacity=\".45\">foto simulada " + (n + 1) + "</text>") + "</svg>";
    }
}
