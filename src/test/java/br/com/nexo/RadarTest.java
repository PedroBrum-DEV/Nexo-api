package br.com.nexo;

import com.sun.net.httpserver.HttpServer;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

import static br.com.nexo.TestMain.*;

/**
 * Radar de ponta a ponta (busca simulada, pesquisa, protótipo, aprovação, envio, resposta e descadastro), Google Places e IA falsos,
 * e as correções do teste ao vivo: painel em sandbox, sair encerra a sessão, GET não regrava o banco, exclusão apaga avisos.
 * Rodar: java -cp out:out-test br.com.nexo.RadarTest
 */
public class RadarTest {
    static App start(Map<String, String> extra) throws Exception {
        List<String> kv = new ArrayList<>(List.of("PORT", "0", "DATA_FILE", ":memory:", "JWT_SECRET", "segredo-de-teste-com-mais-de-32-caracteres", "PBKDF2_ITERATIONS", "1000",
            "WA_SIM_OPEN_SECONDS", "0", "DISABLE_SCHEDULER", "true", "LOG_REQUESTS", "false"));
        for (var e : extra.entrySet()) { kv.add(e.getKey()); kv.add(e.getValue()); }
        App app = new App(new Config(envOf(kv.toArray(new String[0]))));
        int port = app.start();
        base = "http://localhost:" + port;
        return app;
    }
    static HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base + path)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }
    static boolean waitFor(java.util.function.BooleanSupplier c) throws Exception { for (int i = 0; i < 200; i++) { if (c.getAsBoolean()) return true; Thread.sleep(50); } return false; }
    @SuppressWarnings("unchecked") static Map<String, Object> m(Object o) { return (Map<String, Object>) o; }
    @SuppressWarnings("unchecked") static List<Object> l(Object o) { return (List<Object>) o; }

    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        // ------------------------------------------------------------ Radar simulado, de ponta a ponta
        System.out.println("radar simulado");
        App app = start(Map.of("PUBLIC_URL", "http://127.0.0.1:1"));       // PUBLIC_URL só aparece nos links
        String tok = (String) call("POST", "/api/auth/register", null, reg(cpf(901), "radar@exemplo.com", "senha1234")).o().get("token");
        String tokB = (String) call("POST", "/api/auth/register", null, reg(cpf(902), "outro@exemplo.com", "senha1234")).o().get("token");
        Map<String, Object> me = call("GET", "/api/me", tok, null).o();
        eq("radar liberado (sem RADAR_ACCOUNTS)", m(me.get("features")).get("radar"), true);
        Map<String, Object> ov = call("GET", "/api/radar", tok, null).o();
        eq("modo simulado", m(ov.get("provider")).get("simulated"), true);
        eq("sem empresas ainda", l(ov.get("prospects")).size(), 0);

        eq("busca sem cidade", call("POST", "/api/radar/search", tok, Map.of("nicho", "barbearia")).status(), 400);
        eq("busca sem nicho", call("POST", "/api/radar/search", tok, Map.of("cidade", "Curitiba")).status(), 400);
        R s1 = call("POST", "/api/radar/search", tok, Map.of("cidade", "Curitiba", "bairro", "Batel", "nicho", "barbearia"));
        eq("busca aceita", s1.status(), 202);
        check("busca termina", waitFor(() -> { try { return "done".equals(m(l(call("GET", "/api/radar", tok, null).o().get("searches")).get(0)).get("status")); } catch (Exception e) { return false; } }));
        ov = call("GET", "/api/radar", tok, null).o();
        Map<String, Object> srch = m(l(ov.get("searches")).get(0));
        List<Object> ps = l(ov.get("prospects"));
        check("achou empresas: " + srch, ((Number) srch.get("added")).intValue() >= 10);
        eq("empresa fechada fica de fora", ((Number) srch.get("skipped")).intValue(), 1);
        Set<String> kinds = new HashSet<>(); for (Object o : ps) kinds.add((String) m(o).get("siteStatus"));
        check("classifica sem site, só redes, ultrapassado, fora do ar e ok: " + kinds, kinds.containsAll(List.of("sem_site", "so_redes", "ultrapassado", "fora_do_ar", "ok")));
        Map<String, Object> old = (Map<String, Object>) ps.stream().filter(o -> "ultrapassado".equals(m(o).get("siteStatus")) && m(o).get("whatsapp") != null).findFirst().orElseThrow();
        check("motivos do site antigo: " + old.get("siteIssues"), String.valueOf(old.get("siteIssues")).contains("celular") || String.valueOf(old.get("siteIssues")).contains("HTTPS"));
        Map<String, Object> fixo = (Map<String, Object>) ps.stream().filter(o -> m(o).get("whatsapp") == null).findFirst().orElse(null);
        check("telefone fixo fica sem WhatsApp", fixo != null);
        check("fora do bairro marcado", ps.stream().anyMatch(o -> Boolean.FALSE.equals(m(o).get("inBairro"))));
        check("ordem: piores sites primeiro", ((Number) m(ps.get(0)).get("siteScore")).intValue() >= ((Number) m(ps.get(ps.size() - 1)).get("siteScore")).intValue());
        int before = ps.size();
        call("POST", "/api/radar/search", tok, Map.of("cidade", "Curitiba", "bairro", "Batel", "nicho", "barbearia"));
        waitFor(() -> { try { return "done".equals(m(l(call("GET", "/api/radar", tok, null).o().get("searches")).get(0)).get("status")); } catch (Exception e) { return false; } });
        eq("repetir a busca não duplica", l(call("GET", "/api/radar", tok, null).o().get("prospects")).size(), before);

        String pid = (String) old.get("id");
        eq("outra conta não vê a empresa", call("GET", "/api/radar/prospects/" + pid, tokB, null).status(), 404);
        eq("outra conta não manda para a IA", call("POST", "/api/radar/prospects/" + pid + "/prepare", tokB, null).status(), 404);
        eq("enviar antes de pesquisar = 409", call("POST", "/api/radar/prospects/" + pid + "/send", tok, null).status(), 409);
        eq("protótipo antes da pesquisa = 404", get("/p/" + "x".repeat(22)).statusCode(), 404);

        // pesquisa + protótipo + rascunho
        eq("manda para a IA de vendas", call("POST", "/api/radar/prospects/" + pid + "/prepare", tok, null).status(), 202);
        check("pesquisa termina", waitFor(() -> { try { return "pronto".equals(call("GET", "/api/radar/prospects/" + pid, tok, null).o().get("status")); } catch (Exception e) { return false; } }));
        Map<String, Object> det = call("GET", "/api/radar/prospects/" + pid, tok, null).o();
        List<Object> sv = l(det.get("services"));
        check("serviços com preço real do site: " + sv, sv.stream().anyMatch(o -> "R$ 120,00".equals(m(o).get("price"))) && sv.stream().anyMatch(o -> "R$ 80,00".equals(m(o).get("price"))));
        check("fotos reais do site e do Google", l(det.get("photos")).size() >= 3 && "site".equals(m(l(det.get("photos")).get(0)).get("source")));
        String msg = (String) det.get("message"), proto = (String) det.get("prototypeUrl");
        check("mensagem tem o link do protótipo: " + msg, proto != null && msg.contains(proto));
        check("mensagem tem como sair", msg.contains("SAIR"));
        check("mensagem não inventa preço", !msg.contains("R$"));
        check("resumo para a equipe", String.valueOf(det.get("summary")).contains("ultrapassado"));
        String slug = proto.substring(proto.lastIndexOf('/') + 1);
        HttpResponse<String> page = get("/p/" + slug);
        eq("protótipo público", page.statusCode(), 200);
        check("protótipo com o nome e o preço real", page.body().contains((String) det.get("name")) && page.body().contains("R$ 120,00"));
        check("protótipo não indexado", page.body().contains("noindex") && page.headers().firstValue("x-robots-tag").orElse("").contains("noindex"));
        check("protótipo pode abrir num quadro do painel", page.headers().firstValue("x-frame-options").isEmpty());
        check("protótipo só roda o próprio script (nonce na CSP)", page.body().split("<script").length == 3 && page.headers().firstValue("content-security-policy").orElse("").contains("script-src 'nonce-"));
        check("protótipo com carrossel, menu de celular e animações", page.body().contains("class=\"hero\"") && page.body().contains("class=\"burger\"") && page.body().contains("class=\"intro\"") && page.body().contains("rv"));
        HttpResponse<String> ph = http.send(HttpRequest.newBuilder(URI.create(base + "/p/" + slug + "/foto/0")).GET().build(), HttpResponse.BodyHandlers.ofString());
        eq("foto redireciona", ph.statusCode(), 302);
        eq("foto inexistente", get("/p/" + slug + "/foto/99").statusCode(), 404);
        eq("ilustração simulada", get("/p/sim-foto/3.svg").headers().firstValue("content-type").orElse(""), "image/svg+xml");

        // edição
        eq("preço inválido no serviço", call("PUT", "/api/radar/prospects/" + pid, tok, Map.of("services", List.of(Map.of("name", "Corte", "price", "barato")))).status(), 400);
        eq("edita a mensagem", call("PUT", "/api/radar/prospects/" + pid, tok, Map.of("message", msg + " Abraço!")).o().get("message"), msg + " Abraço!");

        // configuração
        eq("preço inválido na tabela", call("PUT", "/api/radar/config", tok, Map.of("prices", List.of(Map.of("name", "Site", "price", "abc")))).status(), 400);
        eq("limite diário alto demais", call("PUT", "/api/radar/config", tok, Map.of("dailyLimit", 500)).status(), 400);
        eq("agente de outra conta", call("PUT", "/api/radar/config", tok, Map.of("agentId", "ag-xxxx")).status(), 404);
        String agB = (String) call("POST", "/api/agents", tokB, Map.of("name", "Lia", "area", "suporte", "prompt", "Horário 8h às 18h.")).o().get("id");
        eq("não usa agente de outra conta", call("PUT", "/api/radar/config", tok, Map.of("agentId", agB)).status(), 404);
        eq("sem agente configurado = 409", call("POST", "/api/radar/prospects/" + pid + "/send", tok, null).status(), 409);
        String ag = (String) call("POST", "/api/agents", tok, Map.of("name", "Comercial", "area", "vendas", "prompt", "Vendemos sites para pequenas empresas.")).o().get("id");
        Map<String, Object> cfgOut = call("PUT", "/api/radar/config", tok, Map.of("agentId", ag, "agency", "Brum Sites", "sender", "Pedro", "dailyLimit", 2, "startHour", 0, "endHour", 24, "days", List.of(0, 1, 2, 3, 4, 5, 6),
            "prices", List.of(Map.of("name", "Site institucional", "price", "1.500,00", "description", "até 5 páginas"), Map.of("name", "Página única", "price", "900")))).o();
        eq("tabela formatada", m(l(m(cfgOut.get("config")).get("prices")).get(0)).get("price"), "R$ 1.500,00");
        eq("agente desconectado = 409", call("POST", "/api/radar/prospects/" + pid + "/send", tok, null).status(), 409);
        call("POST", "/api/agents/" + ag + "/connect", tok, null); call("GET", "/api/agents/" + ag + "/connection", tok, null);
        R notActive = call("POST", "/api/radar/prospects/" + pid + "/send", tok, null);
        check("agente sem atendimento iniciado = 409: " + notActive.json(), notActive.status() == 409 && String.valueOf(notActive.o().get("error")).contains("Inicie"));
        call("POST", "/api/agents/" + ag + "/status", tok, Map.of("status", "active"));

        // envio aprovado
        Whatsapp.Simulated sim = (Whatsapp.Simulated) app.wa;
        R sent = call("POST", "/api/radar/prospects/" + pid + "/send", tok, null);
        eq("enviado", sent.status(), 200);
        eq("situação enviado", sent.o().get("status"), "enviado");
        String wa = (String) sent.o().get("whatsapp");
        check("mensagem saiu pelo WhatsApp do agente", sim.outbox.stream().anyMatch(x -> x.to().equals(wa) && x.agentId().equals(ag) && x.text().contains(slug)));
        eq("não envia duas vezes", call("POST", "/api/radar/prospects/" + pid + "/send", tok, null).status(), 409);
        String other = (String) l(call("GET", "/api/radar", tok, null).o().get("prospects")).stream().map(RadarTest::m).filter(x -> x.get("whatsapp") != null && "novo".equals(x.get("status"))).findFirst().orElseThrow().get("id");
        call("POST", "/api/radar/prospects/" + other + "/prepare", tok, null);
        waitFor(() -> { try { return "pronto".equals(call("GET", "/api/radar/prospects/" + other, tok, null).o().get("status")); } catch (Exception e) { return false; } });
        eq("intervalo entre envios = 429", call("POST", "/api/radar/prospects/" + other + "/send", tok, null).status(), 429);
        Map<String, Object> lim = m(call("GET", "/api/radar", tok, null).o().get("limits"));
        eq("conta o envio do dia", ((Number) lim.get("sentToday")).intValue(), 1);
        if (fixo != null) {
            String fid = (String) fixo.get("id");
            call("POST", "/api/radar/prospects/" + fid + "/prepare", tok, null);
            waitFor(() -> { try { return "pronto".equals(call("GET", "/api/radar/prospects/" + fid, tok, null).o().get("status")); } catch (Exception e) { return false; } });
            R noWa = call("POST", "/api/radar/prospects/" + fid + "/send", tok, null);
            check("sem WhatsApp = 409: " + noWa.json(), noWa.status() == 409 && String.valueOf(noWa.o().get("error")).contains("WhatsApp"));
            eq("WhatsApp à mão inválido", call("PUT", "/api/radar/prospects/" + fid, tok, Map.of("whatsapp", "123")).status(), 400);
        }

        // a empresa responde: vira conversa de venda (sem IA, passa para a equipe)
        R rep = call("POST", "/api/agents/" + ag + "/simulate-incoming", tok, Map.of("from", wa, "name", "Dono", "text", "Oi, quanto fica um site desses?"));
        check("sem IA, chama a equipe: " + rep.json(), String.valueOf(rep.o().get("parts")).contains("Pedro"));
        Map<String, Object> afterReply = call("GET", "/api/radar/prospects/" + pid, tok, null).o();
        eq("situação respondeu", afterReply.get("status"), "respondeu");
        check("conversa aparece na empresa", l(m(afterReply.get("conversation")).get("msgs")).size() >= 3);
        check("aviso de resposta", l(call("GET", "/api/notifications", tok, null).o().get("items")).stream().anyMatch(o -> "Empresa respondeu".equals(m(o).get("title"))));
        eq("conversa assumida pela equipe", m(afterReply.get("conversation")).get("handoff"), true);
        call("POST", "/api/conversations/" + m(afterReply.get("conversation")).get("id") + "/handoff", tok, Map.of("on", false));
        R out = call("POST", "/api/agents/" + ag + "/simulate-incoming", tok, Map.of("from", wa, "text", "SAIR"));
        check("descadastro confirmado: " + out.json(), String.valueOf(out.o().get("parts")).contains("não vou mais enviar"));
        eq("não contatar", call("GET", "/api/radar/prospects/" + pid, tok, null).o().get("status"), "nao_contatar");
        eq("não volta para o início", call("PUT", "/api/radar/prospects/" + pid, tok, Map.of("status", "novo")).status(), 409);
        eq("marca fechou", call("PUT", "/api/radar/prospects/" + other, tok, Map.of("status", "fechou")).o().get("status"), "fechou");

        // acesso restrito por RADAR_ACCOUNTS
        app.stop();
        app = start(Map.of("RADAR_ACCOUNTS", cpf(911)));
        String t1 = (String) call("POST", "/api/auth/register", null, reg(cpf(911), "dono@exemplo.com", "senha1234")).o().get("token");
        String t2 = (String) call("POST", "/api/auth/register", null, reg(cpf(912), "cliente@exemplo.com", "senha1234")).o().get("token");
        eq("conta liberada vê o Radar", call("GET", "/api/radar", t1, null).status(), 200);
        eq("outra conta não vê o Radar", call("GET", "/api/radar", t2, null).status(), 403);
        eq("o app sabe esconder o menu", m(call("GET", "/api/me", t2, null).o().get("features")).get("radar"), false);
        app.stop();

        // ------------------------------------------------------------ Google Places e IA falsos
        System.out.println("google places e IA (falsos)");
        List<String[]> gReq = new CopyOnWriteArrayList<>();
        HttpServer gs = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int[] sitePort = new int[1];
        gs.createContext("/", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes()), path = ex.getRequestURI().toString();
            gReq.add(new String[]{ex.getRequestMethod(), path, body, String.valueOf(ex.getRequestHeaders().getFirst("X-Goog-FieldMask")), String.valueOf(ex.getRequestHeaders().getFirst("X-Goog-Api-Key"))});
            String resp;
            if (path.startsWith("/v1/places:searchText")) {
                boolean second = body.contains("pageToken");
                resp = second ? "{\"places\":[{\"id\":\"g2\",\"displayName\":{\"text\":\"Pizzaria Sem Site\"},\"formattedAddress\":\"Rua B, 2 - Centro, Curitiba\",\"nationalPhoneNumber\":\"(41) 98888-1111\",\"rating\":4.9,\"userRatingCount\":321}]}"
                    : "{\"places\":[{\"id\":\"g1\",\"displayName\":{\"text\":\"Pizzaria Antiga\"},\"formattedAddress\":\"Rua A, 1 - Centro, Curitiba\",\"nationalPhoneNumber\":\"(41) 99999-0000\",\"websiteUri\":\"http://127.0.0.1:" + sitePort[0] + "/\","
                      + "\"rating\":4.5,\"userRatingCount\":88,\"googleMapsUri\":\"https://maps.google.com/?cid=1\",\"primaryType\":\"pizza_restaurant\",\"businessStatus\":\"OPERATIONAL\",\"regularOpeningHours\":{\"weekdayDescriptions\":[\"segunda-feira: 18:00–23:00\"]},"
                      + "\"photos\":[{\"name\":\"places/g1/photos/AAA\",\"authorAttributions\":[{\"displayName\":\"Pizzaria Antiga\",\"uri\":\"https://maps.google.com/u/1\"}]},{\"name\":\"places/g1/photos/BBB\",\"authorAttributions\":[{\"displayName\":\"Cliente Feliz\"}]}]}],\"nextPageToken\":\"pg2\"}";
            } else if (path.contains("/media")) resp = "{\"name\":\"x\",\"photoUri\":\"https://lh3.googleusercontent.com/foto-real\"}";
            else resp = "{}";
            byte[] b = resp.getBytes(); ex.getResponseHeaders().add("content-type", "application/json"); ex.sendResponseHeaders(200, b.length); ex.getResponseBody().write(b); ex.close();
        });
        gs.start();
        HttpServer site = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        site.createContext("/", ex -> {
            String html = "<html><head><title>Pizzaria Antiga</title></head><body><table><tr><td><font>Pizzaria Antiga desde 1998</font></td></tr><tr><td>\nPizza calabresa - R$ 49,90\nPizza margherita - R$ 52,00\n</td></tr></table>"
                + "<img src=\"/fotos/forno.jpg\"><p>Massa de fermentação natural, forno a lenha e entrega no bairro todo. Peça já!</p><p>© 2017 Pizzaria Antiga</p></body></html>";
            byte[] b = html.getBytes(java.nio.charset.StandardCharsets.UTF_8); ex.getResponseHeaders().add("content-type", "text/html; charset=utf-8"); ex.sendResponseHeaders(200, b.length); ex.getResponseBody().write(b); ex.close();
        });
        site.start(); sitePort[0] = site.getAddress().getPort();
        List<String> aiBodies = new CopyOnWriteArrayList<>();
        HttpServer ai = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ai.createContext("/v1/messages", ex -> {
            String req = new String(ex.getRequestBody().readAllBytes());
            aiBodies.add(req);
            String text = req.contains("Devolva este JSON")
                ? "Claro! {\"resumo\":\"Pizzaria com site antigo.\",\"angulo\":\"Pedidos pelo celular\",\"headline\":\"Pizza de forno a lenha\",\"subheadline\":\"Massa de fermentação natural no Centro\",\"sobre\":\"Massa de fermentação natural e forno a lenha, desde 1998.\",\"destaques\":[\"Forno a lenha\",\"Premiada em 2015\"],\"servicos\":[{\"nome\":\"Pizza calabresa\",\"preco\":\"R$ 49,90\"},{\"nome\":\"Pizza margherita\",\"preco\":\"R$ 999,00\"},{\"nome\":\"Sushi especial\",\"preco\":\"R$ 80,00\"}]}"
                : "Oi! Aqui é a Brum Sites. Vi o site da Pizzaria Antiga e fiz uma prévia nova. Quer ver?";       // sem link e sem SAIR: o servidor usa o modelo
            String resp = Json.write(Map.of("usage", Map.of("input_tokens", 10, "output_tokens", 10), "stop_reason", "end_turn", "content", List.of(Map.of("type", "text", "text", text))));
            byte[] b = resp.getBytes(java.nio.charset.StandardCharsets.UTF_8); ex.getResponseHeaders().add("content-type", "application/json"); ex.sendResponseHeaders(200, b.length); ex.getResponseBody().write(b); ex.close();
        });
        ai.start();
        app = start(Map.of("GOOGLE_PLACES_API_KEY", "gk-test", "GOOGLE_PLACES_BASE_URL", "http://127.0.0.1:" + gs.getAddress().getPort(), "RADAR_ALLOW_PRIVATE", "true",
            "ANTHROPIC_API_KEY", "sk-teste", "ANTHROPIC_BASE_URL", "http://127.0.0.1:" + ai.getAddress().getPort(),
            "GOOGLE_FREE_TEXT", "3", "GOOGLE_FREE_PHOTOS", "1"));
        String tg = (String) call("POST", "/api/auth/register", null, reg(cpf(921), "g@exemplo.com", "senha1234")).o().get("token");
        eq("provedor google", m(call("GET", "/api/radar", tg, null).o().get("provider")).get("search"), "google");
        call("POST", "/api/radar/search", tg, Map.of("cidade", "Curitiba", "bairro", "Centro", "nicho", "pizzaria"));
        waitFor(() -> { try { return "done".equals(m(l(call("GET", "/api/radar", tg, null).o().get("searches")).get(0)).get("status")); } catch (Exception e) { return false; } });
        String[] first = gReq.stream().filter(x -> x[1].startsWith("/v1/places:searchText")).findFirst().orElseThrow();
        check("consulta em português com bairro e cidade: " + first[2], first[2].contains("pizzaria em Centro, Curitiba") && first[2].contains("pt-BR") && first[2].contains("\"regionCode\":\"BR\""));
        check("pede só os campos necessários", first[3].contains("places.websiteUri") && first[3].contains("places.photos") && first[3].contains("nextPageToken") && !first[3].contains("*"));
        eq("chave no cabeçalho", first[4], "gk-test");
        eq("pega a segunda página", gReq.stream().filter(x -> x[1].startsWith("/v1/places:searchText")).count(), 2L);
        List<Object> gps = l(call("GET", "/api/radar", tg, null).o().get("prospects"));
        eq("duas empresas", gps.size(), 2);
        Map<String, Object> antiga = (Map<String, Object>) gps.stream().filter(o -> "Pizzaria Antiga".equals(m(o).get("name"))).findFirst().orElseThrow();
        eq("site antigo detectado", antiga.get("siteStatus"), "ultrapassado");
        eq("sem site detectado", m(gps.stream().filter(o -> "Pizzaria Sem Site".equals(m(o).get("name"))).findFirst().orElseThrow()).get("siteStatus"), "sem_site");
        String gid = (String) antiga.get("id");
        call("POST", "/api/radar/prospects/" + gid + "/prepare", tg, null);
        waitFor(() -> { try { return "pronto".equals(call("GET", "/api/radar/prospects/" + gid, tg, null).o().get("status")); } catch (Exception e) { return false; } });
        Map<String, Object> gd = call("GET", "/api/radar/prospects/" + gid, tg, null).o();
        List<Object> gsv = l(gd.get("services"));
        check("preço real mantido", gsv.stream().anyMatch(o -> "Pizza calabresa".equals(m(o).get("name")) && "R$ 49,90".equals(m(o).get("price"))));
        check("preço inventado pela IA descartado", gsv.stream().noneMatch(o -> "R$ 999,00".equals(m(o).get("price"))));
        check("serviço que não está no site descartado", gsv.stream().noneMatch(o -> String.valueOf(m(o).get("name")).contains("Sushi")));
        check("destaque com número inventado descartado", !String.valueOf(gd.get("highlights")).contains("2015"));
        eq("título escrito pela IA", gd.get("headline"), "Pizza de forno a lenha");
        check("mensagem da IA sem link/SAIR trocada pelo modelo", String.valueOf(gd.get("message")).contains("SAIR") && String.valueOf(gd.get("message")).contains((String) gd.get("prototypeUrl")));
        List<Object> gph = l(gd.get("photos"));
        check("foto do site primeiro, depois a da empresa no Google, depois a de cliente", gph.size() == 3 && "site".equals(m(gph.get(0)).get("source")) && "google-empresa".equals(m(gph.get(1)).get("source")) && "google".equals(m(gph.get(2)).get("source")));
        String gslug = ((String) gd.get("prototypeUrl")).replaceAll(".*/p/", "");
        HttpResponse<String> gp = http.send(HttpRequest.newBuilder(URI.create(base + "/p/" + gslug + "/foto/1")).GET().build(), HttpResponse.BodyHandlers.ofString());
        eq("foto do Google redireciona para o endereço temporário", gp.headers().firstValue("location").orElse(""), "https://lh3.googleusercontent.com/foto-real");
        check("pediu a foto com a chave e sem guardar o nome", gReq.stream().anyMatch(x -> x[1].startsWith("/v1/places/g1/photos/AAA/media") && x[1].contains("skipHttpRedirect=true")));
        check("protótipo mostra a autoria da foto de cliente", get("/p/" + gslug).body().contains("Cliente Feliz"));
        // cota gratuita: o servidor conta e para antes de o Google cobrar
        Map<String, Object> gu = m(m(call("GET", "/api/radar", tg, null).o().get("provider")).get("googleUsage"));
        eq("contou as 2 páginas de busca", ((Number) m(gu.get("text")).get("used")).intValue(), 2);
        eq("contou 1 foto", ((Number) m(gu.get("photo")).get("used")).intValue(), 1);
        eq("miniatura da lista sem foto do Google", m(l(call("GET", "/api/radar", tg, null).o().get("prospects")).stream().filter(o -> "Pizzaria Sem Site".equals(m(o).get("name"))).findFirst().orElseThrow()).get("photo"), null);
        HttpResponse<String> over = http.send(HttpRequest.newBuilder(URI.create(base + "/p/" + gslug + "/foto/2")).GET().build(), HttpResponse.BodyHandlers.ofString());
        check("sem cota de fotos: imagem neutra, sem chamar o Google: " + over.headers().firstValue("location"), over.statusCode() == 302 && over.headers().firstValue("location").orElse("").contains("sim-foto") && gReq.stream().filter(x -> x[1].contains("/media")).count() == 1);
        long before2 = gReq.stream().filter(x -> x[1].startsWith("/v1/places:searchText")).count();
        call("POST", "/api/radar/search", tg, Map.of("cidade", "Curitiba", "nicho", "lanchonete"));
        waitFor(() -> { try { return !"running".equals(m(l(call("GET", "/api/radar", tg, null).o().get("searches")).get(0)).get("status")); } catch (Exception e) { return false; } });
        eq("última página da cota: busca só 1 página", gReq.stream().filter(x -> x[1].startsWith("/v1/places:searchText")).count() - before2, 1L);
        R overS = call("POST", "/api/radar/search", tg, Map.of("cidade", "Curitiba", "nicho", "padaria"));
        check("cota esgotada: recusa a busca sem chamar o Google: " + overS.json(), overS.status() == 429 && String.valueOf(overS.o().get("error")).contains("cota gratuita"));
        eq("nenhuma chamada a mais", gReq.stream().filter(x -> x[1].startsWith("/v1/places:searchText")).count() - before2, 1L);
        app.stop(); gs.stop(0); site.stop(0); ai.stop(0);

        // ------------------------------------------------------------ correções do teste ao vivo
        System.out.println("correções do teste ao vivo");
        Path dataFile = Files.createTempFile("nexo-radar-test", ".json");
        Files.delete(dataFile);
        app = start(Map.of("DATA_FILE", dataFile.toString()));
        String tk = (String) call("POST", "/api/auth/register", null, reg(cpf(931), "vivo@exemplo.com", "senha1234")).o().get("token");
        String agt = (String) call("POST", "/api/agents", tk, Map.of("name", "Bia", "area", "agendamento", "company", "Clínica", "prompt", "Clínica Sorriso.\n- Limpeza: R$ 150, dura 1 hora.\nAceitamos Pix e cartão.",
            "slots", Map.of("days", List.of(0, 1, 2, 3, 4, 5, 6), "start", 8, "end", 18, "step", 60))).o().get("id");
        check("reuniões vêm desligadas", !(boolean) m(m(call("GET", "/api/agents", tk, null).l().get(0)).get("settings")).get("meetings").equals(Map.of("enabled", true)));
        String dd = String.format("%02d/%02d", java.time.LocalDate.now(java.time.ZoneId.of("America/Sao_Paulo")).plusDays(2).getDayOfMonth(), java.time.LocalDate.now(java.time.ZoneId.of("America/Sao_Paulo")).plusDays(2).getMonthValue());
        R pr1 = call("POST", "/api/chat", tk, Map.of("tenantId", agt, "conversationId", "p1", "message", "quero marcar " + dd + " às 10:00", "sandbox", true));
        check("pede confirmação antes de marcar: " + pr1.json(), String.valueOf(pr1.o().get("parts")).contains("É só responder sim"));
        R pr2 = call("POST", "/api/chat", tk, Map.of("tenantId", agt, "conversationId", "p1", "message", "sim", "sandbox", true));
        check("frase de agendamento correta: " + pr2.json(), String.valueOf(pr2.o().get("parts")).matches(".*Agendado para [^,]+, \\d\\d/\\d\\d às 10:00\\..*") && !String.valueOf(pr2.o().get("parts")).contains("  "));
        eq("teste do painel não vai para a Agenda", ((Number) call("GET", "/api/appointments", tk, null).o().get("total")).intValue(), 0);
        eq("teste do painel não gera aviso", l(call("GET", "/api/notifications", tk, null).o().get("items")).size(), 0);
        eq("histórico do teste", l(call("GET", "/api/agents/" + agt + "/test/p1", tk, null).o().get("msgs")).size(), 4);
        eq("apaga o teste", call("DELETE", "/api/agents/" + agt + "/test/p1", tk, null).status(), 204);
        eq("teste apagado", l(call("GET", "/api/agents/" + agt + "/test/p1", tk, null).o().get("msgs")).size(), 0);
        R price = call("POST", "/api/chat", tk, Map.of("tenantId", agt, "conversationId", "p2", "message", "Quanto custa a limpeza?", "sandbox", true));
        check("sem IA, responde o preço das instruções: " + price.json(), String.valueOf(price.o().get("parts")).contains("R$ 150"));
        R comp = call("POST", "/api/chat", tk, Map.of("tenantId", agt, "conversationId", "p3", "message", "Péssimo atendimento, quero reclamar!", "sandbox", true));
        check("reclamação tratada como reclamação: " + comp.json(), String.valueOf(comp.o().get("parts")).contains("Sinto muito"));
        R bad = call("POST", "/api/chat", tk, Map.of("tenantId", agt, "conversationId", "p4", "message", "quero marcar 31/02 às 10h", "sandbox", true));
        check("data impossível explicada: " + bad.json(), String.valueOf(bad.o().get("parts")).contains("31/02"));
        R past = call("POST", "/api/chat", tk, Map.of("tenantId", agt, "conversationId", "p5", "message", "quero marcar ontem às 10h", "sandbox", true));
        check("data passada explicada: " + past.json(), String.valueOf(past.o().get("parts")).contains("já passou"));
        Thread.sleep(1200);
        long t0 = Files.getLastModifiedTime(dataFile).toMillis();
        for (int i = 0; i < 3; i++) call("GET", "/api/me", tk, null);
        Thread.sleep(1200);
        eq("GET autenticado não regrava o banco", Files.getLastModifiedTime(dataFile).toMillis(), t0);
        eq("sair", call("POST", "/api/auth/logout", tk, null).status(), 204);
        eq("token de quem saiu não vale mais", call("GET", "/api/me", tk, null).status(), 401);
        String tk2 = login(cpf(931), "senha1234");
        call("POST", "/api/agents/" + agt + "/connect", tk2, null); call("GET", "/api/agents/" + agt + "/connection", tk2, null);
        call("POST", "/api/agents/" + agt + "/status", tk2, Map.of("status", "active"));
        call("POST", "/api/agents/" + agt + "/simulate-incoming", tk2, Map.of("from", "5541977776666", "name", "Ana", "text", "Vocês aceitam Unimed Odonto?"));
        List<Object> nts = l(call("GET", "/api/notifications", tk2, null).o().get("items"));
        check("aviso sem texto repetido: " + nts, !nts.isEmpty() && !String.valueOf(m(nts.get(0)).get("text")).contains("?: "));
        eq("excluir conta", call("DELETE", "/api/auth/account", tk2, Map.of("password", "senha1234")).status(), 204);
        Thread.sleep(1200);
        app.stop();
        String saved = Files.readString(dataFile);
        check("exclusão apagou os avisos (nada de Ana no banco)", !saved.contains("Ana") && !saved.contains("Unimed"));
        Files.deleteIfExists(dataFile);

        System.out.println(pass + " ok, " + fail + " falhas");
        System.exit(fail == 0 ? 0 : 1);
    }
}
