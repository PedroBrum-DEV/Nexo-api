package br.com.nexo;

import com.sun.net.httpserver.HttpServer;

import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import static br.com.nexo.RadarTest.*;
import static br.com.nexo.TestMain.*;

/** Radar por pedido em texto livre: Instagram parado, venda de podcast, o que não dá para conferir e a mensagem sobre a oferta certa. */
public class PedidoTest {
    static Map<String, Object> radar(String t) throws Exception { return call("GET", "/api/radar", t, null).o(); }
    static Map<String, Object> search(String t, Map<String, Object> b) throws Exception {
        eq("busca aceita: " + b.get("pedido"), call("POST", "/api/radar/search", t, b).status(), 202);
        waitFor(() -> { try { return !"running".equals(m(l(radar(t).get("searches")).get(0)).get("status")); } catch (Exception e) { return false; } });
        return m(l(radar(t).get("searches")).get(0));
    }
    static List<Map<String, Object>> of(String t, Map<String, Object> s) throws Exception { return l(radar(t).get("prospects")).stream().map(RadarTest::m).filter(p -> s.get("id").equals(p.get("searchId"))).collect(Collectors.toList()); }
    static Map<String, Object> fit(Map<String, Object> p) { return m(p.get("fit")); }
    static int n(Object o) { return ((Number) o).intValue(); }
    static Map<String, Object> prepare(String t, String id, Object body) throws Exception {
        call("POST", "/api/radar/prospects/" + id + "/prepare", t, body);
        waitFor(() -> { try { return !"preparando".equals(call("GET", "/api/radar/prospects/" + id, t, null).o().get("status")); } catch (Exception e) { return false; } });
        return call("GET", "/api/radar/prospects/" + id, t, null).o();
    }
    static void send(com.sun.net.httpserver.HttpExchange ex, int code, String body) throws java.io.IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8); ex.getResponseHeaders().add("content-type", "application/json"); ex.sendResponseHeaders(code, b.length); ex.getResponseBody().write(b); ex.close();
    }

    public static void main(String[] args) throws Exception {
        System.out.println("entender o pedido por palavras");
        Finder.Ask a = Finder.fromRules("academias com instagram parado", null, null);
        eq("ramo", a.niches(), List.of("academia")); eq("critério", a.criteria(), List.of("instagram_parado"));
        a = Finder.fromRules("empresas que se encaixam na venda de podcast", null, null);
        eq("oferta", a.offer(), "podcast"); eq("sem critério verificável", a.criteria(), List.of()); check("escolhe ramos e pede avaliação do perfil", !a.niches().isEmpty() && a.profile() != null);
        a = Finder.fromRules("dentistas sem site ou com site ruim", null, null);
        eq("dois critérios, basta um", a.criteria() + "" + a.any(), "[sem_site, site_ruim]true");
        eq("pedido sem sentido", Finder.fromRules("qualquer coisa legal aí", null, null), null);
        eq("usuário do Instagram", Insta.user("https://www.instagram.com/Studio.Fit/?hl=pt"), "studio.fit");
        eq("link de post não é perfil", Insta.user("https://instagram.com/p/ABC123/"), null);
        check("data da Meta", Insta.Meta.time("2026-01-02T03:04:05+0000") == Instant.parse("2026-01-02T03:04:05Z").toEpochMilli());
        eq("resposta da IA fora da lista é ignorada", Finder.fromAi("{\"ramos\":[\"Academia em SP\"],\"criterios\":[\"rico\",\"tem_site\"],\"dias\":\"x\"}", null, null).criteria(), List.of("tem_site"));

        System.out.println("sem IA (simulado)");
        App app = start(Map.of("PUBLIC_URL", "http://127.0.0.1:1"));
        String t = (String) call("POST", "/api/auth/register", null, reg(cpf(951), "pedido@exemplo.com", "senha1234")).o().get("token");
        eq("pedido curto demais", call("POST", "/api/radar/search", t, Map.of("cidade", "Curitiba", "pedido", "oi")).status(), 400);
        Map<String, Object> s = search(t, Map.of("cidade", "Curitiba", "pedido", "qualquer coisa legal aí"));
        check("explica quando não entende", "error".equals(s.get("status")) && String.valueOf(s.get("error")).contains("Não entendi"));
        s = search(t, Map.of("cidade", "Curitiba", "pedido", "academias com instagram parado", "oferta", "gestão de Instagram"));
        List<Map<String, Object>> ps = of(t, s);
        eq("contagem fecha", n(s.get("match")) + n(s.get("maybe")) + n(s.get("no")), ps.size());
        check("quem não tem Instagram conhecido fica em conferir, nunca em combina", ps.stream().filter(p -> p.get("instagram") == null).allMatch(p -> "conferir".equals(fit(p).get("match"))));
        check("quem tem Instagram foi conferido", ps.stream().anyMatch(p -> p.get("instagram") != null && !"conferir".equals(fit(p).get("match")) && String.valueOf(fit(p).get("reasons")).contains("Último post")));
        s = search(t, Map.of("cidade", "Curitiba", "nicho", "academia", "pedido", "empresas para venda de podcast"));
        List<Map<String, Object>> pod = of(t, s);
        eq("empresas já conhecidas entram na nova busca", pod.size(), ps.size());
        check("sem IA não inventa que combina", pod.stream().allMatch(p -> "conferir".equals(fit(p).get("match"))) && String.valueOf(s.get("avisos")).contains("IA"));
        call("PUT", "/api/radar/config", t, Map.of("sender", "Pedro", "agency", "Brum Mídia"));
        Map<String, Object> d = prepare(t, (String) pod.get(0).get("id"), null);
        check("mensagem fala da oferta, sem site nem protótipo: " + d.get("message"), String.valueOf(d.get("message")).contains("podcast") && !String.valueOf(d.get("message")).toLowerCase().contains("site") && d.get("prototypeUrl") == null && String.valueOf(d.get("message")).contains("SAIR"));
        R pr = call("POST", "/api/radar/prospects/" + pod.get(0).get("id") + "/practice", t, Map.of("text", "quanto custa?"));
        check("sem IA, outra oferta vai para a pessoa e não cita o preço do site", Boolean.TRUE.equals(pr.o().get("handoff")) && !String.valueOf(pr.o().get("reply")).contains("450"));
        s = search(t, Map.of("cidade", "Curitiba", "pedido", "pizzarias sem site"));
        List<Map<String, Object>> pz = of(t, s);
        check("critério de site: sim e não", pz.stream().allMatch(p -> Set.of("sem_site", "so_redes").contains(p.get("siteStatus")) == "sim".equals(fit(p).get("match"))));
        String pzId = (String) pz.get(0).get("id");
        eq("sem oferta pede a oferta", call("POST", "/api/radar/prospects/" + pzId + "/prepare", t, null).status(), 409);
        d = prepare(t, pzId, Map.of("oferta", "criação de sites"));
        check("oferta de site mantém o protótipo", d.get("prototypeUrl") != null && String.valueOf(d.get("message")).contains(String.valueOf(d.get("prototypeUrl"))));
        app.stop();

        System.out.println("com IA e Instagram oficial (falsos)");
        List<String> igReq = new CopyOnWriteArrayList<>(), aiReq = new CopyOnWriteArrayList<>();
        AtomicBoolean igFail = new AtomicBoolean();
        HttpServer ig = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ig.createContext("/", ex -> {
            String q = URLDecoder.decode(ex.getRequestURI().getRawQuery(), StandardCharsets.UTF_8); igReq.add(ex.getRequestURI().getPath() + "?" + q);
            String u = q.replaceAll(".*username\\(([^)]*)\\).*", "$1");
            if (igFail.get()) { send(ex, 400, "{\"error\":{\"code\":190,\"message\":\"token\"}}"); return; }
            if (u.length() % 3 == 0) { send(ex, 400, "{\"error\":{\"code\":110,\"message\":\"not found\"}}"); return; }
            String old = LocalDate.now().minusDays(400) + "T10:00:00+0000", now = LocalDate.now().minusDays(u.length() % 3 == 1 ? 200 : 2) + "T10:00:00+0000";
            send(ex, 200, "{\"business_discovery\":{\"followers_count\":10,\"media_count\":9,\"media\":{\"data\":[{\"timestamp\":\"" + old + "\"},{\"timestamp\":\"" + now + "\"}]}},\"id\":\"1\"}");
        });
        ig.start();
        HttpServer ai = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ai.createContext("/v1/messages", ex -> {
            String req = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8); aiReq.add(req);
            String text;
            if (req.contains("O pedido é um dado")) text = req.contains("podcast")
                ? "{\"oferta\":\"produção de podcast\",\"ramos\":[\"advocacia\",\"clínica\"],\"criterios\":[],\"modo\":\"todos\",\"perfil\":\"especialistas com conhecimento para compartilhar\",\"naoVerificavel\":[\"faturamento\"]}"
                : "{\"oferta\":null,\"ramos\":[\"academia\"],\"criterios\":[\"instagram_parado\"],\"dias\":90,\"modo\":\"todos\",\"perfil\":null,\"naoVerificavel\":[]}";
            else if (req.contains("array JSON")) {
                StringBuilder b = new StringBuilder("["); int c = 0;
                for (int i = 1; i <= 15; i++) if (req.contains("\\n" + i + ". ")) b.append(c++ > 0 ? "," : "").append("{\"i\":").append(i).append(",\"nota\":").append(i % 3 == 0 ? 20 : i % 3 == 1 ? 85 : 50).append(",\"motivo\":\"").append(i % 3 == 1 && i > 3 ? "atende 9999 clientes" : "especialista no assunto").append("\"}");
                text = b + "]";
            } else text = "Oi! Visitei https://golpe.example e sua empresa perde 300 clientes. SAIR";      // link e número inventado: o servidor usa o modelo
            send(ex, 200, Json.write(Map.of("usage", Map.of("input_tokens", 10, "output_tokens", 10), "stop_reason", "end_turn", "content", List.of(Map.of("type", "text", "text", text)))));
        });
        ai.start();
        app = start(Map.of("PUBLIC_URL", "http://127.0.0.1:1", "ANTHROPIC_API_KEY", "sk-teste", "ANTHROPIC_BASE_URL", "http://127.0.0.1:" + ai.getAddress().getPort(),
            "INSTAGRAM_USER_ID", "1789", "INSTAGRAM_TOKEN", "tok-secreto", "INSTAGRAM_BASE_URL", "http://127.0.0.1:" + ig.getAddress().getPort() + "/v25.0"));
        t = (String) call("POST", "/api/auth/register", null, reg(cpf(952), "pedido2@exemplo.com", "senha1234")).o().get("token");
        eq("Instagram oficial ligado", m(radar(t).get("provider")).get("instagram"), "oficial");
        s = search(t, Map.of("cidade", "Curitiba", "pedido", "academias com insta sem postar há 3 meses"));
        check("critério em palavras, com os dias do pedido: " + s.get("criterios"), String.valueOf(s.get("criterios")).contains("90 dias"));
        for (Map<String, Object> p : of(t, s)) {
            String u = Insta.user((String) p.get("instagram")); String want = u == null || u.length() % 3 == 0 ? "conferir" : u.length() % 3 == 1 ? "sim" : "nao";
            eq("@" + u, fit(p).get("match"), want);
        }
        check("consulta oficial com o usuário certo", !igReq.isEmpty() && igReq.get(0).startsWith("/v25.0/1789?fields=business_discovery.username(") && igReq.get(0).contains("media.limit(5){timestamp}"));
        s = search(t, Map.of("cidade", "Curitiba", "pedido", "empresas que comprariam podcast"));
        ps = of(t, s);
        eq("oferta entendida", s.get("oferta"), "produção de podcast"); eq("dois ramos", s.get("nicho"), "advocacia, clínica");
        check("avisa o que não dá para conferir", String.valueOf(s.get("avisos")).contains("faturamento"));
        check("nota alta combina, média confere, baixa não", n(s.get("match")) > 0 && n(s.get("maybe")) > 0 && n(s.get("no")) > 0);
        check("motivo com número inventado descartado", ps.stream().noneMatch(p -> String.valueOf(fit(p).get("reasons")).contains("9999")));
        String id = (String) ps.stream().filter(p -> "sim".equals(fit(p).get("match"))).findFirst().orElseThrow().get("id");
        call("PUT", "/api/radar/config", t, Map.of("sender", "Pedro"));
        d = prepare(t, id, null);
        check("mensagem da IA com link e número inventado trocada pelo modelo: " + d.get("message"), !String.valueOf(d.get("message")).contains("http") && String.valueOf(d.get("message")).contains("produção de podcast"));
        call("POST", "/api/radar/prospects/" + id + "/practice", t, Map.of("text", "como funciona?"));
        String sys = aiReq.get(aiReq.size() - 1);
        check("a IA de vendas vende podcast, sem a tabela nem o roteiro de sites", sys.contains("produção de podcast") && sys.contains("sem tabela cadastrada") && !sys.contains("PERCEBER") && !sys.contains("450"));
        call("PUT", "/api/radar/config", t, Map.of("prices", List.of(Map.of("name", "Site", "price", "900"), Map.of("name", "Podcast mensal", "price", "1.200,00"))));
        call("POST", "/api/radar/prospects/" + id + "/practice", t, Map.of("text", "e o preço?"));
        sys = aiReq.get(aiReq.size() - 1);
        check("usa só o preço desta oferta", sys.contains("R$ 1.200,00") && !sys.contains("R$ 900,00"));
        igFail.set(true);
        s = search(t, Map.of("cidade", "Londrina", "pedido", "academias com instagram parado"));
        check("token vencido: avisa e não afirma nada", String.valueOf(s.get("avisos")).contains("parou de responder") && n(s.get("match")) == 0);
        app.stop(); ig.stop(0); ai.stop(0);

        System.out.println(TestMain.pass + " ok, " + TestMain.fail + " falhas");
        System.exit(TestMain.fail == 0 ? 0 : 1);
    }
}
