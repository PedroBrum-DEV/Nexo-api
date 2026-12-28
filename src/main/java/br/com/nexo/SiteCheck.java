package br.com.nexo;

import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Confere o site de uma empresa (existe? abre? é antigo?) e extrai o que serve para a pesquisa e o protótipo. */
public final class SiteCheck {
    private SiteCheck() {}

    public record Page(int status, String url, String html, long ms, int bytes) {
        boolean https() { return url.startsWith("https://"); }
    }
    public interface Fetcher { Page get(String url) throws Exception; }

    /** logo = endereço da imagem que representa a empresa (null = não achou). */
    public record Analysis(String status, int score, List<String> issues, String logo) {
        Analysis(String status, int score, List<String> issues) { this(status, score, issues, null); }
    }

    /** O que a pesquisa achou no site (tudo tirado do próprio site; nada inventado). */
    public static final class Found {
        public String title, description, logo, color, instagram, facebook, email, whatsapp;   // whatsapp = 55 + DDD + celular
        public final List<String> images = new ArrayList<>();
        public final List<String[]> prices = new ArrayList<>();   // {serviço, preço como aparece}
        public final StringBuilder text = new StringBuilder();
    }

    private static final Pattern WA_LINK = Pattern.compile("(?:wa\\.me/|whatsapp\\.com/send/?\\?(?:[^\"']*&)?phone=|tel:)\\+?([\\d ()-]{10,20})", Pattern.CASE_INSENSITIVE);
    private static final Set<String> SOCIAL = Set.of("instagram.com", "facebook.com", "fb.com", "linktr.ee", "wa.me", "api.whatsapp.com", "whatsapp.com", "tiktok.com", "youtube.com", "bio.site", "linkme.bio", "beacons.ai", "taplink.cc", "goo.gl", "g.page", "business.site");
    private static final Pattern PARKED = Pattern.compile("dom[ií]nio (est[aá] )?(à|a) venda|this domain (is|may be) for sale|buy this domain|site em constru[cç][aã]o|em manuten[cç][aã]o|under construction|coming soon|p[aá]gina padr[aã]o|default (web )?page|index of /|it works!|parked (free|domain)|hostgator|locaweb.com.br/hospedagem|account suspended|conta suspensa", Pattern.CASE_INSENSITIVE);

    static String host(String url) {
        try { String h = URI.create(url.strip()).getHost(); return h == null ? "" : h.toLowerCase().replaceFirst("^www\\.", ""); } catch (RuntimeException e) { return ""; }
    }
    static boolean social(String url) { String h = host(url); return SOCIAL.stream().anyMatch(s -> h.equals(s) || h.endsWith("." + s)); }

    public static Fetcher create(Config cfg, boolean simulated) { return simulated ? new Simulated(cfg) : new Real(cfg.radarAllowPrivate()); }

    // ------------------------------------------------------------------ análise
    public static Analysis analyze(String website, Fetcher f) {
        if (website == null || website.isBlank()) return new Analysis("sem_site", 100, List.of("Não tem site: quem procura no Google não acha uma página da empresa"));
        if (social(website)) {
            String h = host(website);
            String rede = h.contains("instagram") ? "Instagram" : h.contains("facebook") || h.equals("fb.com") ? "Facebook" : h.contains("whatsapp") || h.equals("wa.me") ? "WhatsApp" : "um link de redes sociais";
            return new Analysis("so_redes", 90, List.of("Não tem site próprio: o Google leva para " + rede));
        }
        Page p;
        try { p = f.get(website); }
        catch (Exception e) { return new Analysis("fora_do_ar", 95, List.of("O site não abre (" + reason(e) + ")")); }
        if (p.status() >= 400) return new Analysis("fora_do_ar", 95, List.of("O site não abre (erro " + p.status() + ")"));
        String html = p.html(), low = html.toLowerCase(Locale.ROOT);
        String visible = visibleText(html);
        if (PARKED.matcher(visible.length() > 4000 ? visible.substring(0, 4000) : visible).find() || visible.length() < 60)
            return new Analysis("sem_site", 92, List.of("O endereço existe, mas mostra uma página vazia, parada ou \"em construção\""));
        int score = 0; List<String> issues = new ArrayList<>();
        if (!p.https()) { score += 25; issues.add("Sem HTTPS: o navegador mostra \"não seguro\""); }
        if (!low.contains("name=\"viewport\"") && !low.contains("name='viewport'") && !low.contains("name=viewport")) { score += 25; issues.add("Não se adapta ao celular"); }
        int year = LocalDate.now().getYear(), copy = copyrightYear(visible);
        if (copy > 1990 && copy <= year - 2) { score += 15; issues.add("Rodapé com © " + copy + ": sem atualização há " + (year - copy) + " anos"); }
        if (low.contains("<frameset") || low.contains("<marquee") || low.contains("<font ") || low.contains(".swf") || low.contains("<center>")) { score += 20; issues.add("Usa tecnologia antiga (Flash, frames ou tags de 2000)"); }
        else if (count(low, "<table") >= 4 && !low.contains("display:flex") && !low.contains("display: flex") && !low.contains("grid")) { score += 10; issues.add("Layout montado com tabelas (jeito antigo)"); }
        Matcher jq = Pattern.compile("jquery[-.]?(1\\.[0-9]+)").matcher(low);
        if (jq.find()) { score += 8; issues.add("Bibliotecas desatualizadas (jQuery " + jq.group(1) + ")"); }
        if (!low.contains("name=\"description\"") && !low.contains("name='description'")) { score += 5; issues.add("Sem descrição para o Google"); }
        if (p.ms() > 4000) { score += 10; issues.add("Demora para abrir (" + (p.ms() / 1000) + " s)"); }
        if (p.bytes() > 3_000_000) { score += 5; issues.add("Página pesada para o celular"); }
        if (!low.contains("wa.me") && !low.contains("api.whatsapp.com") && !low.contains("whatsapp")) { score += 5; issues.add("Sem botão de WhatsApp"); }
        if (visible.length() < 400) { score += 8; issues.add("Quase não tem conteúdo"); }
        score = Math.min(score, 89);
        return new Analysis(score >= 35 ? "ultrapassado" : "ok", score, issues, logo(p));
    }

    private static final Pattern LINK = Pattern.compile("<link\\b[^>]*>", Pattern.CASE_INSENSITIVE), LOGO_IMG = Pattern.compile("<img\\b[^>]*logo[^>]*>", Pattern.CASE_INSENSITIVE),
        LOGO_LD = Pattern.compile("\"logo\"\\s*:\\s*(?:\\{[^{}]{0,400}?\"(?:url|contentUrl)\"\\s*:\\s*)?\"(https?:[^\"]{5,500})\"", Pattern.CASE_INSENSITIVE);
    private static String attr(String tag, String name) {
        Matcher m = Pattern.compile("(?:^|\\s)" + name + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>\"']+))", Pattern.CASE_INSENSITIVE).matcher(tag);
        return m.find() ? m.group(1) != null ? m.group(1) : m.group(2) != null ? m.group(2) : m.group(3) : null;
    }
    /** Ícone padrão do construtor de sites não é logo da empresa. */
    private static boolean stock(String u) { return u.toLowerCase(Locale.ROOT).matches(".*(parastorage\\.com/client/pfavico|w-logo-|wp-includes/images|squarespace\\.com/universal/default|/default[-_]?favicon|wix\\.com/favicon|weebly\\.com/favicon).*"); }

    /**
     * Logo da empresa, tirado do próprio site: o ícone que ela escolheu para o celular (quadrado e nítido), o logo do cabeçalho,
     * o logo informado ao Google ou, por último, o ícone da aba. Nenhuma imagem é inventada.
     */
    static String logo(Page p) {
        String html = p.html(); String best = null; int top = 0;
        List<Object[]> all = new ArrayList<>();
        Matcher l = LINK.matcher(html);
        while (l.find()) {
            String rel = attr(l.group(), "rel"), href = attr(l.group(), "href"), sizes = attr(l.group(), "sizes");
            if (rel == null || href == null || !rel.toLowerCase(Locale.ROOT).contains("icon") || rel.toLowerCase(Locale.ROOT).contains("mask")) continue;
            Matcher n = Pattern.compile("(\\d{2,4})x").matcher(sizes == null ? "" : sizes.toLowerCase(Locale.ROOT));
            int px = 0; while (n.find()) px = Math.max(px, Integer.parseInt(n.group(1)));
            all.add(new Object[]{href, rel.toLowerCase(Locale.ROOT).contains("apple") ? 90 : px >= 96 ? 85 : px >= 48 ? 40 : 30});
        }
        Matcher i = LOGO_IMG.matcher(html);
        for (int k = 0; k < 4 && i.find(); k++) {
            String tag = i.group(), src = attr(tag, "data-src") != null ? attr(tag, "data-src") : attr(tag, "data-lazy-src") != null ? attr(tag, "data-lazy-src") : attr(tag, "src");
            // logo de parceiro, bandeira de cartão ou rede social no rodapé não serve
            if (src != null && !tag.toLowerCase(Locale.ROOT).matches("(?s).*(partner|parceir|cliente|client|visa|master|pagamento|payment|whatsapp|instagram|facebook|google|gov\\.br).*")) all.add(new Object[]{src, 70 - k});
        }
        Matcher j = LOGO_LD.matcher(html);
        if (j.find()) all.add(new Object[]{j.group(1).replace("\\/", "/"), 60});
        for (Object[] o : all) {
            String u = abs(p.url(), (String) o[0]);
            if (u == null || u.length() > 600 || stock(u)) continue;
            int s = (int) o[1]; String path = u.toLowerCase(Locale.ROOT).replaceAll("[?#].*$", "");
            if (path.endsWith(".svg")) s -= 25;                  // o app do celular não abre svg nem ico
            if (path.endsWith(".ico")) s -= 25;
            if (s > top) { top = s; best = u; }
        }
        return best == null ? null : best.replaceFirst("(?i)^http://", "https://");
    }

    private static String reason(Exception e) {
        String m = String.valueOf(e.getMessage()).toLowerCase();
        if (e instanceof java.net.UnknownHostException || m.contains("unknownhost") || m.contains("nodename")) return "o endereço não existe mais";
        if (m.contains("ssl") || m.contains("certificate") || m.contains("handshake")) return "certificado de segurança com problema";
        if (e instanceof java.net.http.HttpTimeoutException || m.contains("timed out") || m.contains("timeout")) return "não respondeu a tempo";
        return "falha ao conectar";
    }

    static int count(String s, String sub) { int n = 0, i = 0; while ((i = s.indexOf(sub, i)) >= 0) { n++; i += sub.length(); } return n; }

    static int copyrightYear(String text) {
        Matcher m = Pattern.compile("(?:©|&copy;|\\(c\\)|copyright|todos os direitos)[^0-9]{0,30}((?:19|20)\\d{2})(?:\\s*[-–]\\s*((?:19|20)\\d{2}))?", Pattern.CASE_INSENSITIVE).matcher(text);
        int best = 0;
        while (m.find()) { int y = Integer.parseInt(m.group(2) != null ? m.group(2) : m.group(1)); best = Math.max(best, y); }
        return best;
    }

    static String visibleText(String html) {
        String t = html.replaceAll("(?is)<(script|style|noscript|svg|template)[^>]*>.*?</\\1>", " ").replaceAll("(?s)<!--.*?-->", " ").replaceAll("<[^>]+>", " ");
        t = t.replace("&nbsp;", " ").replace("&amp;", "&").replace("&copy;", "©").replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")
             .replace("&aacute;", "á").replace("&eacute;", "é").replace("&iacute;", "í").replace("&oacute;", "ó").replace("&uacute;", "ú").replace("&atilde;", "ã").replace("&otilde;", "õ").replace("&ccedil;", "ç").replace("&ecirc;", "ê").replace("&ocirc;", "ô").replace("&acirc;", "â");
        return t.replaceAll("[ \\t\\x0B\\f\\r]+", " ").replaceAll("\\s*\\n\\s*", "\n").replaceAll("\\n{2,}", "\n").strip();
    }

    // ------------------------------------------------------------------ pesquisa (extração)
    private static final Pattern IMG = Pattern.compile("<img[^>]+(?:data-src|src)\\s*=\\s*[\"']([^\"'>\\s]+)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern META = Pattern.compile("<meta[^>]+(?:name|property)\\s*=\\s*[\"']([^\"']+)[\"'][^>]*content\\s*=\\s*[\"']([^\"']*)[\"']|<meta[^>]+content\\s*=\\s*[\"']([^\"']*)[\"'][^>]*(?:name|property)\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern HREF = Pattern.compile("<a[^>]+href\\s*=\\s*[\"']([^\"'#>]+)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern PRICE = Pattern.compile("(?m)^\\s*[-•*·]?\\s*([^\\n:–—|]{3,60}?)\\s*(?:[:–—|-]|\\.{2,})\\s*(?:a partir de\\s*)?(R\\$\\s?\\d{1,3}(?:\\.\\d{3})*(?:,\\d{2})?)", Pattern.CASE_INSENSITIVE);
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern INNER = Pattern.compile("servi[cç]o|pre[cç]o|tabela|valores|card[aá]pio|menu|tratamento|procedimento|sobre|quem-somos|planos|produtos", Pattern.CASE_INSENSITIVE);

    static String abs(String base, String href) {
        try {
            String h = href.strip().replace("&amp;", "&");
            if (h.startsWith("data:") || h.startsWith("javascript:") || h.startsWith("mailto:") || h.startsWith("tel:")) return null;
            URI u = URI.create(base).resolve(h.replace(" ", "%20"));
            return u.getScheme() != null && u.getScheme().startsWith("http") ? u.toString() : null;
        } catch (RuntimeException e) { return null; }
    }

    /** Lê a página inicial e até 2 páginas internas (serviços, preços, cardápio…). */
    public static Found research(String website, Fetcher f) {
        Found out = new Found();
        if (website == null || website.isBlank() || social(website)) return out;
        Page home;
        try { home = f.get(website); } catch (Exception e) { return out; }
        if (home.status() >= 400) return out;
        read(home, out);
        Set<String> seen = new HashSet<>(List.of(home.url()));
        int extra = 0;
        Matcher a = HREF.matcher(home.html());
        while (a.find() && extra < 2) {
            String u = abs(home.url(), a.group(1));
            if (u == null || !host(u).equals(host(home.url())) || !seen.add(u.replaceAll("/+$", "")) || !INNER.matcher(u).find()) continue;
            try { Page p = f.get(u); if (p.status() < 400) { read(p, out); extra++; } } catch (Exception ignored) { }
        }
        if (out.text.length() > 9000) out.text.setLength(9000);
        return out;
    }

    private static void read(Page p, Found out) {
        String html = p.html();
        Matcher m = META.matcher(html);
        while (m.find()) {
            String k = (m.group(1) != null ? m.group(1) : m.group(4)).toLowerCase(), v = m.group(1) != null ? m.group(2) : m.group(3);
            if (v == null || v.isBlank()) continue;
            if (k.equals("theme-color") && out.color == null && v.matches("#[0-9a-fA-F]{6}")) out.color = v.toLowerCase();
            if ((k.equals("description") || k.equals("og:description")) && out.description == null) out.description = v.strip();
            if (k.equals("og:image") && out.images.size() < 10) { String u = abs(p.url(), v); if (u != null && !out.images.contains(u)) out.images.add(0, u); }
        }
        Matcher t = Pattern.compile("(?is)<title[^>]*>(.*?)</title>").matcher(html);
        if (t.find() && out.title == null) out.title = visibleText(t.group(1));
        Matcher logo = Pattern.compile("<img[^>]+(?:class|id|alt|src)\\s*=\\s*[\"'][^\"']*logo[^\"']*[\"'][^>]*>", Pattern.CASE_INSENSITIVE).matcher(html);
        if (logo.find() && out.logo == null) { Matcher s = Pattern.compile("src\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE).matcher(logo.group()); if (s.find()) out.logo = abs(p.url(), s.group(1)); }
        Matcher im = IMG.matcher(html);
        while (im.find() && out.images.size() < 10) {
            String u = abs(p.url(), im.group(1));
            if (u == null || out.images.contains(u) || u.equals(out.logo)) continue;
            String l = u.toLowerCase();
            boolean sim = l.contains("/p/sim-foto/");           // ilustração do modo simulado
            if (!sim && (l.matches(".*(logo|icon|sprite|pixel|spacer|blank|avatar|loading|seta|arrow|btn|bot[aã]o|whatsapp|facebook|instagram|badge|selo).*") || l.endsWith(".svg") || l.endsWith(".gif"))) continue;
            if (!sim && !l.matches(".*\\.(jpe?g|png|webp)(\\?.*)?$")) continue;
            out.images.add(u);
        }
        Matcher h = HREF.matcher(html);
        while (h.find()) {
            String u = h.group(1);
            if (out.instagram == null && u.contains("instagram.com/") && !u.contains("/p/")) out.instagram = u.split("\\?")[0];
            if (out.facebook == null && (u.contains("facebook.com/") || u.contains("fb.com/"))) out.facebook = u.split("\\?")[0];
            if (out.whatsapp == null) {
                Matcher w = WA_LINK.matcher(u);
                if (w.find()) {
                    String dg = w.group(1).replaceAll("\\D", "");
                    if (!dg.startsWith("55")) dg = "55" + dg;
                    if (dg.matches("55\\d{2}9\\d{8}")) out.whatsapp = dg;
                }
            }
        }
        String vis = visibleText(html);
        Matcher e = EMAIL.matcher(vis);
        if (out.email == null && e.find() && !e.group().endsWith(".png") && !e.group().endsWith(".jpg")) out.email = e.group().toLowerCase();
        Matcher pr = PRICE.matcher(vis);
        while (pr.find() && out.prices.size() < 20) {
            String name = pr.group(1).strip().replaceAll("^[-•*·\\s]+", ""), price = pr.group(2).replaceAll("\\s+", " ");
            if (name.length() < 3 || name.matches("(?i).*(total|frete|parcela|desconto|cupom|pix|cart[aã]o).*")) continue;
            if (out.prices.stream().noneMatch(x -> x[0].equalsIgnoreCase(name))) out.prices.add(new String[]{name, price});
        }
        if (out.text.length() < 9000) out.text.append(vis, 0, Math.min(vis.length(), 9000 - out.text.length())).append('\n');
    }

    // ------------------------------------------------------------------ busca real, com proteção
    static final class Real implements Fetcher {
        private final boolean allowPrivate;
        private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).followRedirects(HttpClient.Redirect.NEVER).build();
        Real(boolean allowPrivate) { this.allowPrivate = allowPrivate; }

        public Page get(String url) throws Exception {
            String cur = url.strip();
            if (!cur.matches("(?i)https?://.*")) cur = "http://" + cur;
            long t0 = System.currentTimeMillis();
            for (int hop = 0; hop < 5; hop++) {
                URI u = URI.create(cur);
                String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase();
                if (!scheme.equals("http") && !scheme.equals("https") || u.getHost() == null || u.getUserInfo() != null) throw new IllegalArgumentException("endereço inválido");
                if (!allowPrivate) guard(u.getHost());
                HttpRequest rq = HttpRequest.newBuilder(u).timeout(Duration.ofSeconds(10)).header("User-Agent", "Mozilla/5.0 (compatible; NexoRadar/1.0)").header("Accept", "text/html,*/*;q=0.5").header("Accept-Language", "pt-BR,pt;q=0.9").GET().build();
                HttpResponse<InputStream> r = http.send(rq, HttpResponse.BodyHandlers.ofInputStream());
                if (r.statusCode() >= 300 && r.statusCode() < 400) {
                    String loc = r.headers().firstValue("location").orElse(null);
                    r.body().close();
                    if (loc == null) throw new IllegalStateException("redirecionamento sem destino");
                    cur = u.resolve(loc).toString();
                    continue;
                }
                byte[] b;
                try (InputStream in = r.body()) { b = in.readNBytes(1_500_000); }
                String ct = r.headers().firstValue("content-type").orElse("");
                String html = new String(b, ct.toLowerCase().contains("iso-8859-1") || ct.toLowerCase().contains("windows-1252") ? StandardCharsets.ISO_8859_1 : StandardCharsets.UTF_8);
                return new Page(r.statusCode(), cur, html, System.currentTimeMillis() - t0, b.length);
            }
            throw new IllegalStateException("redirecionamentos demais");
        }

        static void guard(String host) throws Exception {
            for (InetAddress a : InetAddress.getAllByName(host)) {
                byte[] b = a.getAddress();
                boolean cgnat = b.length == 4 && (b[0] & 0xff) == 100 && (b[1] & 0xc0) == 64, ula = b.length == 16 && (b[0] & 0xfe) == 0xfc, zero = b.length == 4 && b[0] == 0;
                if (a.isLoopbackAddress() || a.isAnyLocalAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress() || a.isMulticastAddress() || cgnat || ula || zero)
                    throw new SecurityException("endereço de rede interna");
            }
        }
    }

    // ------------------------------------------------------------------ simulado (para os testes e para o modo demonstração)
    static final class Simulated implements Fetcher {
        private final Config cfg;
        Simulated(Config cfg) { this.cfg = cfg; }
        public Page get(String url) throws Exception {
            String h = host(url), base = cfg.publicUrl().replaceAll("/+$", "");
            String name = h.replaceAll("\\.sim-.*$", "").replaceAll("-\\d+$", "").replace('-', ' ');
            name = Arrays.stream(name.split(" ")).filter(w -> !w.isEmpty()).map(w -> Character.toUpperCase(w.charAt(0)) + w.substring(1)).reduce((a, b) -> a + " " + b).orElse("Empresa");
            int n = Math.abs(h.hashCode());
            if (h.endsWith(".sim-fora.test")) throw new java.net.UnknownHostException(h);
            if (h.endsWith(".sim-antigo.test")) {
                String html = "<html><head><title>" + name + " - Bem vindo</title><script src=\"/js/jquery-1.7.2.min.js\"></script></head><body bgcolor=\"#ffffff\"><center>"
                    + "<table width=\"760\"><tr><td><img src=\"/imagens/logo.gif\"></td></tr><tr><td><font face=\"Verdana\" size=\"2\"><marquee>Seja bem vindo ao site da " + name + "!</marquee></font></td></tr>"
                    + "<tr><td><img src=\"" + base + "/p/sim-foto/" + (n % 12) + ".svg\" width=\"300\"><img src=\"" + base + "/p/sim-foto/" + ((n + 5) % 12) + ".svg\" width=\"300\"></td></tr>"
                    + "<tr><td><table><tr><td><b>Nossos serviços</b></td></tr></table><table><tr><td>\nAtendimento completo - R$ 120,00\nAvaliação inicial - R$ 60,00\nPacote mensal - R$ 350,00\n</td></tr></table>"
                    + "<p>Atendemos com qualidade há mais de 20 anos no bairro. Venha nos conhecer! Contato: contato@" + h.replace(".sim-antigo.test", "") + ".com.br</p>"
                    + "<a href=\"servicos.html\">Serviços</a> <a href=\"https://www.instagram.com/" + h.replaceAll("[^a-z]", "") + "\">Instagram</a></td></tr>"
                    + "<tr><td><font size=\"1\">© 2016 " + name + " - Todos os direitos reservados</font></td></tr></table></center></body></html>";
                if (url.endsWith("servicos.html")) html = "<html><body><table><tr><td>Serviços da " + name + "\nConsulta de retorno - R$ 80,00\nAtendimento domiciliar - R$ 200,00\n</td></tr></table></body></html>";
                return new Page(200, url.startsWith("http") ? url : "http://" + url, html, 2200, html.length());
            }
            String html = "<!doctype html><html><head><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><meta name=\"description\" content=\"" + name + "\"><meta name=\"theme-color\" content=\"#0f766e\">"
                + "<title>" + name + "</title></head><body><main style=\"display:grid\"><h1>" + name + "</h1><p>Agende pelo <a href=\"https://wa.me/5511999999999\">WhatsApp</a>. Atendimento de segunda a sábado, com equipe especializada e estrutura moderna para você.</p>"
                + "<img src=\"" + base + "/p/sim-foto/" + (n % 12) + ".svg\"><p>Conheça nossos serviços, nossa equipe e nossa história. Estamos no bairro há 10 anos, sempre atualizados.</p></main><footer>© " + LocalDate.now().getYear() + " " + name + "</footer></body></html>";
            return new Page(200, url, html, 600, html.length());
        }
    }
}
