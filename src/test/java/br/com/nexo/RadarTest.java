package br.com.nexo;

import com.sun.net.httpserver.HttpServer;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import br.com.nexo.Models.*;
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

        // política de negociação
        eq("desconto acima de 50% recusado", call("PUT", "/api/radar/config", tok, Map.of("maxDiscountPct", 80)).status(), 400);
        eq("parcelas acima de 12 recusadas", call("PUT", "/api/radar/config", tok, Map.of("installments", 24)).status(), 400);
        Map<String, Object> ncfg = m(call("PUT", "/api/radar/config", tok, Map.of("installments", 3, "maxDiscountPct", 10, "bonuses", List.of("1 mês de manutenção grátis"), "deliveryDays", 10, "offerValidDays", 3)).o().get("config"));
        check("política salva: " + ncfg, ((Number) ncfg.get("maxDiscountPct")).intValue() == 10 && ((Number) ncfg.get("installments")).intValue() == 3 && Boolean.TRUE.equals(ncfg.get("discountCashOnly")) && l(ncfg.get("bonuses")).size() == 1);

        // a empresa responde: vira conversa de venda (sem IA, negocia o básico por regras)
        R rep = call("POST", "/api/agents/" + ag + "/simulate-incoming", tok, Map.of("from", wa, "name", "Dono", "text", "Oi, quanto fica um site desses?"));
        check("sem IA, responde o preço da tabela com parcelas: " + rep.json(), String.valueOf(rep.o().get("parts")).contains("R$ 1.500,00") && String.valueOf(rep.o().get("parts")).contains("3x de R$ 500,00") && String.valueOf(rep.o().get("parts")).contains("10 dias"));
        Map<String, Object> afterReply = call("GET", "/api/radar/prospects/" + pid, tok, null).o();
        eq("situação respondeu", afterReply.get("status"), "respondeu");
        check("conversa aparece na empresa", l(m(afterReply.get("conversation")).get("msgs")).size() >= 3);
        check("aviso de resposta", l(call("GET", "/api/notifications", tok, null).o().get("items")).stream().anyMatch(o -> "Empresa respondeu".equals(m(o).get("title"))));
        eq("continua com a IA", m(afterReply.get("conversation")).get("handoff"), false);
        java.util.function.Function<String, String> say = (t) -> { try { return String.valueOf(call("POST", "/api/agents/" + ag + "/simulate-incoming", tok, Map.of("from", wa, "text", t)).o().get("parts")); } catch (Exception e) { throw new RuntimeException(e); } };
        String n1 = say.apply("achei meio caro");
        check("1ª concessão: parcelamento: " + n1, n1.contains("3x"));
        String n2 = say.apply("ainda tá caro");
        check("2ª concessão: bônus da lista: " + n2, n2.contains("manutenção grátis") && n2.contains("R$ 1.500,00"));
        eq("situação negociando", call("GET", "/api/radar/prospects/" + pid, tok, null).o().get("status"), "negociando");
        String n3 = say.apply("consegue fazer por menos?");
        check("3ª concessão: metade do desconto, à vista: " + n3, n3.contains("R$ 1.425,00") && n3.contains("à vista") && n3.contains("manutenção"));
        String n4 = say.apply("ainda acho caro");
        check("4ª: desconto máximo, avisando que é o limite: " + n4, n4.contains("R$ 1.350,00") && n4.contains("melhor condição"));
        eq("chave Pix inválida recusada", call("PUT", "/api/radar/config", tok, Map.of("pixKey", "abc")).status(), 400);
        call("PUT", "/api/radar/config", tok, Map.of("pixKey", "41 99999-8888", "pixName", "Brum Sites", "pixCity", "Curitiba"));
        String n5 = say.apply("fechado então");
        check("fechou pela última oferta e já manda o Pix (única forma de pagamento): " + n5, n5.contains("fechado") && n5.contains("R$ 1.350,00") && n5.contains("no Pix"));
        String n6 = n5;
        check("gera o Pix com link, copia e cola e pede o comprovante: " + n6, n6.contains("Pix de R$ 1.350,00") && n6.contains("/pagar/") && n6.contains("000201") && n6.contains("54071350.00") && n6.contains("comprovante"));
        String n6b = say.apply("pix");
        check("pedir o Pix de novo reenvia o mesmo: " + n6b, n6b.contains(n6.replaceAll("(?s).*?(http\\S+/pagar/[\\w-]+).*", "$1")));
        String payUrl = n6.replaceAll("(?s).*?(http\\S+/pagar/[\\w-]+).*", "$1");
        HttpResponse<String> pp = get(payUrl.replaceAll("^https?://[^/]+", ""));
        check("página do Pix com código, valor e QR: " + pp.statusCode(), pp.statusCode() == 200 && pp.body().contains("R$ 1.350,00") && pp.body().contains("000201") && pp.body().contains("qrcode.min.js") && pp.headers().firstValue("content-security-policy").orElse("").contains("nonce-"));
        eq("página de cobrança inexistente", get("/pagar/naoexiste12345").statusCode(), 404);
        check("cobrança enviada aparece nos avisos", l(call("GET", "/api/notifications", tok, null).o().get("items")).stream().anyMatch(o -> "Cobrança enviada".equals(m(o).get("title"))));
        String n7 = say.apply("paguei");
        check("\"paguei\" sem comprovante: pede o comprovante: " + n7, n7.contains("comprovante") && n7.contains("foto ou PDF"));
        R rc = call("POST", "/api/agents/" + ag + "/simulate-incoming", tok, Map.of("from", wa, "kind", "document", "text", "comprovante.pdf"));
        check("comprovante em PDF recebido e agradecido (sem confirmar sozinho): " + rc.json(), String.valueOf(rc.o().get("parts")).contains("Recebi o comprovante") && !String.valueOf(rc.o().get("parts")).contains("confirmado"));
        check("aviso de comprovante para você conferir", l(call("GET", "/api/notifications", tok, null).o().get("items")).stream().anyMatch(o -> "Comprovante recebido".equals(m(o).get("title"))));
        Map<String, Object> rd = m(call("GET", "/api/radar/prospects/" + pid, tok, null).o().get("deal"));
        check("comprovante registrado e ainda não pago: " + rd, rd.get("receiptAt") != null && "PDF".equals(rd.get("receiptKind")) && rd.get("paidAt") == null);
        check("comprovante aparece na conversa", String.valueOf(call("GET", "/api/radar/prospects/" + pid, tok, null).o().get("conversation")).contains("📎 Comprovante (PDF)"));
        eq("confirma o pagamento", call("PUT", "/api/radar/prospects/" + pid, tok, Map.of("paid", true)).status(), 200);
        check("empresa recebe a confirmação no WhatsApp", sim.outbox.stream().anyMatch(x -> x.to().equals(wa) && x.text().contains("Pagamento de R$ 1.350,00 confirmado")));
        check("pago registrado", m(call("GET", "/api/radar/prospects/" + pid, tok, null).o().get("deal")).get("paidAt") != null);
        check("página mostra pago", get(payUrl.replaceAll("^https?://[^/]+", "")).body().contains("Pagamento confirmado"));
        Map<String, Object> closed = call("GET", "/api/radar/prospects/" + pid, tok, null).o();
        eq("situação fechou", closed.get("status"), "fechou");
        check("negociação guardada: " + closed.get("deal"), m(closed.get("deal")).get("acceptedAt") != null && ((Number) m(closed.get("deal")).get("cents")).longValue() == 135000 && ((Number) m(closed.get("deal")).get("discountPct")).intValue() == 10);
        check("aviso de venda fechada", l(call("GET", "/api/notifications", tok, null).o().get("items")).stream().anyMatch(o -> "Venda fechada pelo Radar".equals(m(o).get("title"))));
        eq("com Pix configurado, a IA segue com a cobrança (sem passar para a equipe)", m(closed.get("conversation")).get("handoff"), false);
        // só empresas do Radar: qualquer outro número fica sem resposta
        R stranger = call("POST", "/api/agents/" + ag + "/simulate-incoming", tok, Map.of("from", "5541911112222", "name", "Fulano", "text", "Oi, quanto custa um corte?"));
        check("número fora do Radar: a IA não responde: " + stranger.json(), stranger.status() == 200 && l(stranger.o().get("parts")).isEmpty());
        call("PUT", "/api/radar/config", tok, Map.of("onlyRadar", false));
        R stranger2 = call("POST", "/api/agents/" + ag + "/simulate-incoming", tok, Map.of("from", "5541911112222", "text", "Oi"));
        check("modo desligado: responde todo mundo: " + stranger2.json(), !l(stranger2.o().get("parts")).isEmpty());
        eq("modo volta a ligar", m(call("PUT", "/api/radar/config", tok, Map.of("onlyRadar", true)).o().get("config")).get("onlyRadar"), true);

        // vendas do mês: negócios fechados e valores
        Map<String, Object> vendas = call("GET", "/api/radar/sales", tok, null).o();
        Map<String, Object> svt = m(vendas.get("totals"));
        check("vendas: 1 fechada e paga de R$ 1.350: " + svt, ((Number) m(svt.get("fechado")).get("n")).intValue() == 1 && ((Number) m(svt.get("fechado")).get("cents")).longValue() == 135000 && ((Number) m(svt.get("pago")).get("cents")).longValue() == 135000);
        check("item da venda com situação", "pago".equals(m(l(vendas.get("items")).get(0)).get("state")) && "Site institucional".equals(m(l(vendas.get("items")).get(0)).get("item")));
        check("funil do mês: " + vendas.get("funnel"), ((Number) m(vendas.get("funnel")).get("sent")).intValue() >= 1 && ((Number) m(vendas.get("funnel")).get("won")).intValue() == 1);
        eq("últimos 6 meses", l(vendas.get("months")).size(), 6);
        HttpResponse<String> svc = http.send(HttpRequest.newBuilder(URI.create(base + "/api/radar/sales?format=csv")).header("Authorization", "Bearer " + tok).GET().build(), HttpResponse.BodyHandlers.ofString());
        check("planilha das vendas: " + svc.body(), svc.body().contains("empresa;servico;valor") && svc.body().contains("1350,00;Pago"));
        eq("mês inválido", call("GET", "/api/radar/sales?month=2026-13", tok, null).status(), 400);
        eq("mês sem vendas", ((Number) m(m(call("GET", "/api/radar/sales?month=2020-01", tok, null).o().get("totals")).get("fechado")).get("n")).intValue(), 0);

        // treino: você faz o papel da empresa (não mexe na negociação de verdade)
        R tr1 = call("POST", "/api/radar/prospects/" + other + "/practice", tok, Map.of("text", "quanto custa?"));
        check("treino responde o preço: " + tr1.json(), tr1.status() == 200 && String.valueOf(tr1.o().get("reply")).contains("R$ 1.500,00"));
        R tr2 = call("POST", "/api/radar/prospects/" + other + "/practice", tok, Map.of("text", "caro"));
        check("treino lembra a conversa: " + tr2.json(), String.valueOf(tr2.o().get("reply")).contains("3x"));
        call("POST", "/api/radar/prospects/" + other + "/practice", tok, Map.of("text", "caro demais"));
        R tr3 = call("POST", "/api/radar/prospects/" + other + "/practice", tok, Map.of("text", "faz por menos?"));
        check("oferta do treino aparece: " + tr3.json(), tr3.o().get("deal") instanceof Map<?, ?> dm && ((Number) dm.get("offers")).intValue() >= 1);
        check("treino não grava oferta na empresa", call("GET", "/api/radar/prospects/" + other, tok, null).o().get("deal") == null);
        eq("treino recomeça", call("POST", "/api/radar/prospects/" + other + "/practice", tok, Map.of("reset", true)).status(), 200);
        R tr4 = call("POST", "/api/radar/prospects/" + other + "/practice", tok, Map.of("text", "caro"));
        check("depois de recomeçar, volta à 1ª concessão: " + tr4.json(), String.valueOf(tr4.o().get("reply")).contains("3x"));
        eq("treino de empresa de outra conta", call("POST", "/api/radar/prospects/" + other + "/practice", tokB, Map.of("text", "oi")).status(), 404);

        // política padrão: cada serviço R$ 450, fechando hoje R$ 400, Pix ou boleto; a IA conduz para a pessoa perceber a necessidade
        String tc = (String) call("POST", "/api/auth/register", null, reg(cpf(941), "padrao@exemplo.com", "senha1234")).o().get("token");
        Map<String, Object> dcfg = m(call("GET", "/api/radar", tc, null).o().get("config"));
        check("tabela padrão: site e automação a R$ 450, hoje R$ 400: " + dcfg.get("prices"), l(dcfg.get("prices")).size() == 2 && l(dcfg.get("prices")).stream().allMatch(o -> "R$ 450,00".equals(m(o).get("price")) && "R$ 400,00".equals(m(o).get("todayPrice")))
            && String.valueOf(dcfg.get("prices")).contains("Automação"));
        eq("pagamento padrão: só Pix", dcfg.get("paymentMethods"), List.of("Pix"));
        eq("preço de hoje maior que o normal recusado", call("PUT", "/api/radar/config", tc, Map.of("prices", List.of(Map.of("name", "Site", "price", "450", "todayPrice", "500")))).status(), 400);
        eq("sem forma de pagamento recusado", call("PUT", "/api/radar/config", tc, Map.of("paymentMethods", List.of())).status(), 400);
        call("POST", "/api/radar/search", tc, Map.of("cidade", "Curitiba", "bairro", "Batel", "nicho", "barbearia"));
        waitFor(() -> { try { return "done".equals(m(l(call("GET", "/api/radar", tc, null).o().get("searches")).get(0)).get("status")); } catch (Exception e) { return false; } });
        String cpid = (String) m(l(call("GET", "/api/radar", tc, null).o().get("prospects")).get(0)).get("id");
        java.util.function.Function<String, Map<String, Object>> pr = (t) -> { try { return call("POST", "/api/radar/prospects/" + cpid + "/practice", tc, Map.of("text", t)).o(); } catch (Exception e) { throw new RuntimeException(e); } };
        String q1 = String.valueOf(pr.apply("oi").get("reply"));
        check("começa perguntando como os clientes chegam: " + q1, q1.contains("Google") && q1.endsWith("?"));
        String q2 = String.valueOf(pr.apply("não preciso de site").get("reply"));
        check("\"não preciso\": uma pergunta para a pessoa perceber a necessidade: " + q2, q2.contains("procura barbearia no Batel no Google") && q2.contains("?"));
        String q3 = String.valueOf(pr.apply("quanto custa?").get("reply"));
        check("preço dos dois serviços e pagamento: " + q3, q3.contains("Site profissional sai por R$ 450,00") && q3.contains("Automação de atendimento no WhatsApp sai por R$ 450,00") && q3.contains("Pagamento no Pix") && !q3.contains("400"));
        Map<String, Object> q4 = pr.apply("achei caro");
        check("\"caro\": valor + condição para fechar hoje: " + q4.get("reply"), String.valueOf(q4.get("reply")).contains("R$ 400,00") && String.valueOf(q4.get("reply")).contains("o normal é R$ 450,00") && String.valueOf(q4.get("reply")).contains("Já te mando o Pix aqui"));
        check("oferta de hoje registrada: " + q4.get("deal"), String.valueOf(m(q4.get("deal")).get("text")).contains("válida só hoje") && ((Number) m(q4.get("deal")).get("cents")).longValue() == 40000);
        Map<String, Object> q5 = pr.apply("pix");
        check("escolheu Pix: fechou: " + q5.get("reply"), String.valueOf(q5.get("reply")).contains("fechado") && String.valueOf(q5.get("reply")).contains("no Pix") && m(q5.get("deal")).get("acceptedAt") != null);
        call("POST", "/api/radar/prospects/" + cpid + "/practice", tc, Map.of("reset", true));
        String a1 = String.valueOf(pr.apply("eu demoro muito pra responder no whats").get("reply"));
        check("dor de atendimento → automação, com a própria conversa como prova: " + a1, a1.contains("A Automação de atendimento") && a1.contains("esta conversa") && a1.contains("R$ 400,00"));
        Map<String, Object> a1d = m(call("POST", "/api/radar/prospects/" + cpid + "/practice", tc, Map.of("text", "sim")).o().get("deal"));
        check("\"sim\" depois da oferta da automação fecha por R$ 400 (o preço citado): " + a1d, ((Number) a1d.get("cents")).longValue() == 40000 && a1d.get("acceptedAt") != null);
        call("POST", "/api/radar/prospects/" + cpid + "/practice", tc, Map.of("reset", true));
        pr.apply("eu demoro muito pra responder no whats");
        String a2 = String.valueOf(pr.apply("vou pensar").get("reply"));
        check("\"vou pensar\": lembra a condição de hoje e pergunta a dúvida: " + a2, a2.contains("fechando hoje") && a2.contains("R$ 400,00") && a2.contains("dúvida"));
        String a3 = String.valueOf(pr.apply("quero sim, pode mandar o pix").get("reply"));
        check("fecha a automação no Pix: " + a3, a3.contains("Automação de atendimento no WhatsApp por R$ 400,00") && a3.contains("Pix"));
        call("POST", "/api/radar/prospects/" + cpid + "/practice", tc, Map.of("reset", true));
        pr.apply("quero o site");
        String bo = String.valueOf(pr.apply("pode ser no boleto?").get("reply"));
        check("pediu boleto: explica que é só Pix: " + bo, bo.contains("só no Pix"));
        call("POST", "/api/radar/prospects/" + cpid + "/practice", tc, Map.of("reset", true));
        String b1 = String.valueOf(pr.apply("quero o site").get("reply"));
        check("\"quero o site\": condição de hoje e forma de pagamento: " + b1, b1.contains("Site profissional sai por R$ 400,00") && b1.contains("Já te mando o Pix"));
        call("POST", "/api/radar/prospects/" + cpid + "/practice", tc, Map.of("reset", true));
        pr.apply("não preciso de site");
        String c2 = String.valueOf(pr.apply("não quero, obrigado").get("reply"));
        check("segundo não: respeita e encerra: " + c2, c2.contains("obrigado pela sinceridade"));

        // regras da negociação (o servidor confere cada oferta da IA)
        RadarConfig pc = new RadarConfig();
        PriceItem pi = new PriceItem(); pi.name = "Site Profissional"; pi.cents = 150000; pc.prices.clear(); pc.prices.add(pi);
        pc.maxDiscountPct = 10; pc.installments = 3; pc.bonuses.add("Domínio grátis por 1 ano");
        java.time.ZoneId zz = java.time.ZoneId.of("America/Sao_Paulo");
        Deal dd0 = new Deal();
        check("tabela com parcelas calculadas", Negotiation.sheet(pc).contains("3x de R$ 500,00"));
        check("política não revela o limite", !Negotiation.policy(pc).contains("10"));
        check("desconto acima do limite recusado", Negotiation.offer(dd0, pc, Map.of("item", "site profissional", "discount_pct", 15), zz).startsWith("Recusado"));
        check("desconto parcelado recusado (só à vista)", Negotiation.offer(dd0, pc, Map.of("item", "Site Profissional", "discount_pct", 5, "installments", 3), zz).startsWith("Recusado"));
        check("bônus fora da lista recusado", Negotiation.offer(dd0, pc, Map.of("item", "Site Profissional", "bonus", "logo grátis"), zz).startsWith("Recusado"));
        check("pacote inexistente recusado", Negotiation.offer(dd0, pc, Map.of("item", "Loja virtual"), zz).startsWith("Recusado"));
        String o5 = Negotiation.offer(dd0, pc, Map.of("item", "Site Profissional", "discount_pct", 5), zz);
        check("5% calculado pelo servidor: " + o5, o5.contains("R$ 1.425,00") && o5.contains("válida até"));
        check("não piora oferta feita", Negotiation.offer(dd0, pc, Map.of("item", "Site Profissional", "discount_pct", 0), zz).startsWith("Recusado"));
        check("melhora a oferta", Negotiation.offer(dd0, pc, Map.of("item", "Site Profissional", "discount_pct", 10, "bonus", "domínio grátis por 1 ano"), zz).contains("R$ 1.350,00 à vista (10% de desconto sobre R$ 1.500,00) + Domínio grátis por 1 ano"));
        PriceItem tdi = new PriceItem(); tdi.name = "Automação"; tdi.cents = 45000; tdi.todayCents = 40000; pc.prices.add(tdi);
        String tdo = Negotiation.offer(new Deal(), pc, Map.of("item", "Automação", "today", true, "discount_pct", 40), zz);
        check("condição de hoje ignora desconto pedido e vale só hoje: " + tdo, tdo.contains("R$ 400,00 à vista (condição para fechar hoje; o normal é R$ 450,00), válida só hoje"));
        check("pacote sem condição de hoje recusa", Negotiation.offer(new Deal(), pc, Map.of("item", "Site Profissional", "today", true), zz).startsWith("Recusado"));
        check("prompt mostra a condição de hoje como argumento de fechamento", Negotiation.sheet(pc).contains("Condição para fechar hoje: R$ 400,00"));
        check("parcelado sem desconto", Negotiation.offer(new Deal(), pc, Map.of("item", "Site Profissional", "installments", 3), zz).contains("3x de R$ 500,00"));
        String cl = Negotiation.close(dd0, pc, Map.of("item", "Site Profissional", "buyer", "Zé"), zz);
        check("fechamento usa a última oferta e manda gerar a cobrança: " + cl, cl.contains("R$ 1.350,00") && cl.contains("create_payment"));
        // Pix copia e cola (BR Code do Banco Central)
        eq("CRC16 do padrão", Payments.crc16("123456789"), "29B1");
        String brc = Payments.pixCode("41 99999-8888", "Brum Sites Ltda", "Curitiba", 40000, "NEXO-123");
        check("BR Code com chave, valor, nome e cidade: " + brc, brc.startsWith("000201") && brc.contains("0014br.gov.bcb.pix0114+5541999998888") && brc.contains("5406400.00") && brc.contains("5802BR") && brc.contains("5915BRUM SITES LTDA") && brc.contains("6008CURITIBA") && brc.contains("62110507NEXO123"));
        eq("CRC confere", brc.substring(brc.length() - 4), Payments.crc16(brc.substring(0, brc.length() - 4)));
        eq("chave CPF", Payments.normalizeKey("529.982.247-25"), "52998224725");
        eq("chave e-mail", Payments.normalizeKey("Pix@Empresa.com"), "pix@empresa.com");
        eq("chave inválida", Payments.normalizeKey("123"), null);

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
            if (req.contains("Teste de oferta")) {
                boolean after = req.contains("tool_result");
                Object content = after ? List.of(Map.of("type", "text", "text", req.contains("Recusado") ? "O servidor recusou a oferta." : "O servidor aceitou a oferta."))
                    : List.of(Map.of("type", "tool_use", "id", "tu1", "name", "make_offer", "input", Map.of("item", "Site institucional", "discount_pct", req.contains("Teste de oferta boa") ? 10 : 50)));
                String resp = Json.write(Map.of("usage", Map.of("input_tokens", 10, "output_tokens", 10), "stop_reason", after ? "end_turn" : "tool_use", "content", content));
                byte[] b = resp.getBytes(java.nio.charset.StandardCharsets.UTF_8); ex.getResponseHeaders().add("content-type", "application/json"); ex.sendResponseHeaders(200, b.length); ex.getResponseBody().write(b); ex.close();
                return;
            }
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
        // treino com IA: o prompt leva o roteiro de negociação e a IA só oferece o que o servidor aprovar
        call("PUT", "/api/radar/config", tg, Map.of("prices", List.of(Map.of("name", "Site institucional", "price", "1.500,00")), "maxDiscountPct", 10, "installments", 3));
        R ai1 = call("POST", "/api/radar/prospects/" + gid + "/practice", tg, Map.of("text", "Teste de oferta: faz 50%?"));
        check("IA tentou desconto acima do limite e o servidor recusou: " + ai1.json(), String.valueOf(ai1.o().get("reply")).contains("recusou") && ai1.o().get("deal") == null);
        String lastSys = aiBodies.get(aiBodies.size() - 1);
        check("prompt de venda com roteiro, tabela calculada e ferramentas", lastSys.contains("Como conduzir") && lastSys.contains("PERCEBER") && lastSys.contains("3x de R$ 500,00") && lastSys.contains("make_offer") && lastSys.contains("close_deal") && !lastSys.contains("10%"));
        R ai2 = call("POST", "/api/radar/prospects/" + gid + "/practice", tg, Map.of("text", "Teste de oferta boa"));
        check("oferta dentro da política aceita e guardada no treino: " + ai2.json(), String.valueOf(ai2.o().get("reply")).contains("aceitou") && ai2.o().get("deal") instanceof Map<?, ?> dm2 && ((Number) dm2.get("cents")).longValue() == 135000);
        check("anotação da oferta no treino", String.valueOf(ai2.o().get("notes")).contains("R$ 1.350,00"));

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

        // ------------------------------------------------------------ OpenStreetMap (grátis, sem chave) com servidores falsos
        System.out.println("openstreetmap (falso)");
        eq("horário do mapa no formato do Google", Osm.hours("Mo-Fr 8:00-12:00,14:00-18:00; Sa 08:00-12:00; Su off"),
            "segunda-feira: 08:00–12:00, 14:00–18:00; terça-feira: 08:00–12:00, 14:00–18:00; quarta-feira: 08:00–12:00, 14:00–18:00; quinta-feira: 08:00–12:00, 14:00–18:00; sexta-feira: 08:00–12:00, 14:00–18:00; sábado: 08:00–12:00; domingo: Fechado");
        eq("horário que não entendo fica de fora", Osm.hours("Mo-Fr sunrise-sunset"), null);
        eq("celular do mapa vira WhatsApp", Osm.phone(Map.of("phone", "+55 41 3333-4444;+55 41 99876-5432"))[0], "(41) 99876-5432");
        check("barbearia vira etiqueta do mapa e nome sem acento: " + Osm.overpass("barbearia", new double[]{-25.45, -49.30, -25.43, -49.28}),
            Osm.overpass("barbearia", new double[]{-25.45, -49.30, -25.43, -49.28}).contains("[\"shop\"=\"hairdresser\"][\"name\"](-25.450000,-49.300000,-25.430000,-49.280000)")
            && Osm.overpass("barbearia", new double[]{0, 0, 0.05, 0.05}).contains("b(a|á|à|â|ã)rb(e|é|ê)(a|á|à|â|ã)r|b(a|á|à|â|ã)rb(e|é|ê)r"));
        check("lavanderia não vira lava-jato", Osm.overpass("lavanderia", new double[]{0, 0, 1, 1}).contains("shop\"=\"laundry"));
        check("cidade inteira: só pelas etiquetas (busca por nome pesa no servidor do mapa)", !Osm.overpass("barbearia", new double[]{0, 0, 0.3, 0.3}).contains("name\"~") && Osm.overpass("barbearia", new double[]{0, 0, 0.3, 0.3}).contains("[timeout:25]"));
        check("nicho desconhecido procura pelo nome", Osm.overpass("vidraçaria", new double[]{0, 0, 1, 1}).contains("v(i|í)dr(a|á|à|â|ã)(c|ç)(a|á|à|â|ã)r(i|í)(a|á|à|â|ã)"));
        List<String[]> oReq = new CopyOnWriteArrayList<>();
        HttpServer os = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int[] osite = new int[1];
        os.createContext("/", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8), path = ex.getRequestURI().toString();
            oReq.add(new String[]{ex.getRequestMethod(), path, java.net.URLDecoder.decode(body, java.nio.charset.StandardCharsets.UTF_8), String.valueOf(ex.getRequestHeaders().getFirst("User-Agent"))});
            String resp; int code = 200;
            if (path.startsWith("/nominatim/search") && (path.contains("Fallback") || path.contains("Caiu"))) { code = 503; resp = "busy"; }
            else if (path.startsWith("/photon/api")) { if (path.contains("Caiu")) { code = 503; resp = "busy"; } else resp = "{\"features\":[{\"geometry\":{\"coordinates\":[-49.29,-25.44]},\"properties\":{\"extent\":[-49.30,-25.43,-49.28,-25.45]}}]}"; }
            else if (path.startsWith("/nominatim/search")) resp = path.contains("Inexistente") ? "[]" : "[{\"lat\":\"-25.4410\",\"lon\":\"-49.2900\",\"boundingbox\":[\"-25.4500\",\"-25.4300\",\"-49.3000\",\"-49.2800\"]}]";
            else if (path.startsWith("/ocupado")) { code = 429; resp = "too many"; }
            else resp = "{\"elements\":["
                + "{\"type\":\"node\",\"id\":1,\"lat\":-25.44,\"lon\":-49.29,\"tags\":{\"name\":\"Barbearia do Zé\",\"shop\":\"hairdresser\",\"phone\":\"+55 41 99911-2233\",\"addr:street\":\"Rua Bispo Dom José\",\"addr:housenumber\":\"100\",\"opening_hours\":\"Tu-Sa 09:00-19:00\"}},"
                + "{\"type\":\"way\",\"id\":2,\"center\":{\"lat\":-25.441,\"lon\":-49.291},\"tags\":{\"name\":\"Barbearia do Zé\",\"shop\":\"hairdresser\",\"addr:street\":\"Rua Bispo Dom José\"}},"
                + "{\"type\":\"node\",\"id\":3,\"lat\":-25.442,\"lon\":-49.292,\"tags\":{\"name\":\"Barber Old School\",\"shop\":\"hairdresser\",\"website\":\"127.0.0.1:" + osite[0] + "\"}},"
                + "{\"type\":\"node\",\"id\":4,\"lat\":-25.443,\"lon\":-49.293,\"tags\":{\"name\":\"Barbearia Insta\",\"shop\":\"hairdresser\",\"contact:instagram\":\"@barbinsta\",\"addr:suburb\":\"Água Verde\"}},"
                + "{\"type\":\"node\",\"id\":5,\"lat\":-25.444,\"lon\":-49.294,\"tags\":{\"name\":\"Barbearia Fechada\",\"disused:shop\":\"hairdresser\"}},"
                + "{\"type\":\"node\",\"id\":6,\"lat\":-25.445,\"lon\":-49.295,\"tags\":{\"shop\":\"hairdresser\"}}]}";
            byte[] b = resp.getBytes(java.nio.charset.StandardCharsets.UTF_8); ex.getResponseHeaders().add("content-type", "application/json"); ex.sendResponseHeaders(code, b.length); ex.getResponseBody().write(b); ex.close();
        });
        os.start();
        HttpServer osSite = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        osSite.createContext("/", ex -> {
            String html = "<html><head><title>Barber Old School</title></head><body><table><tr><td><font>Barber Old School</font></td></tr></table><p>Cortes clássicos, barba na toalha quente e cerveja gelada enquanto você espera. Atendemos de terça a sábado no Batel.</p><a href=\"https://wa.me/5541988776655\">Chame no Zap</a><p>© 2014 Barber Old School</p></body></html>";
            byte[] b = html.getBytes(java.nio.charset.StandardCharsets.UTF_8); ex.getResponseHeaders().add("content-type", "text/html; charset=utf-8"); ex.sendResponseHeaders(200, b.length); ex.getResponseBody().write(b); ex.close();
        });
        osSite.start(); osite[0] = osSite.getAddress().getPort();
        String ob = "http://127.0.0.1:" + os.getAddress().getPort();
        app = start(Map.of("RADAR_PROVIDER", "openstreetmap", "OSM_NOMINATIM_URL", ob + "/nominatim", "OSM_PHOTON_URL", ob + "/photon", "OSM_OVERPASS_URL", ob + "/ocupado," + ob + "/overpass", "RADAR_ALLOW_PRIVATE", "true"));
        String to = (String) call("POST", "/api/auth/register", null, reg(cpf(925), "osm@exemplo.com", "senha1234")).o().get("token");
        Map<String, Object> oprov = m(call("GET", "/api/radar", to, null).o().get("provider"));
        eq("provedor openstreetmap", oprov.get("search"), "openstreetmap");
        check("não é simulado e não mostra cota do Google", Boolean.FALSE.equals(oprov.get("simulated")) && !oprov.containsKey("googleUsage"));
        call("POST", "/api/radar/search", to, Map.of("cidade", "Curitiba", "bairro", "Batel", "nicho", "barbearia"));
        waitFor(() -> { try { return !"running".equals(m(l(call("GET", "/api/radar", to, null).o().get("searches")).get(0)).get("status")); } catch (Exception e) { return false; } });
        Map<String, Object> ors = m(l(call("GET", "/api/radar", to, null).o().get("searches")).get(0));
        eq("busca no mapa concluída: " + ors, ors.get("status"), "done");
        String[] nom = oReq.stream().filter(x -> x[1].startsWith("/nominatim")).findFirst().orElseThrow();
        check("acha o bairro no Nominatim: " + nom[1], nom[1].contains("Batel") && nom[1].contains("Curitiba") && nom[1].contains("countrycodes=br"));
        check("identifica o app (regra de uso do OpenStreetMap)", nom[3].startsWith("Nexo-Radar"));
        check("servidor Overpass ocupado: tenta o próximo", oReq.stream().anyMatch(x -> x[1].startsWith("/ocupado")) && oReq.stream().anyMatch(x -> x[1].startsWith("/overpass") && x[2].contains("hairdresser")));
        List<Object> ops = l(call("GET", "/api/radar", to, null).o().get("prospects"));
        eq("3 empresas (sem repetida, sem fechada, sem nome): " + ops.stream().map(o -> m(o).get("name")).toList(), ops.size(), 3);
        Map<String, Object> ze = m(ops.stream().filter(o -> "Barbearia do Zé".equals(m(o).get("name"))).findFirst().orElseThrow());
        eq("WhatsApp do mapa", ze.get("whatsapp"), "5541999112233");
        eq("sem site", ze.get("siteStatus"), "sem_site");
        check("no bairro buscado", Boolean.TRUE.equals(ze.get("inBairro")));
        Map<String, Object> zd = call("GET", "/api/radar/prospects/" + ze.get("id"), to, null).o();
        check("endereço montado: " + zd.get("address"), "Rua Bispo Dom José, 100 - Batel, Curitiba".equals(zd.get("address")));
        check("horário do mapa: " + zd.get("hours"), String.valueOf(zd.get("hours")).startsWith("segunda-feira: Fechado; terça-feira: 09:00–19:00"));
        check("link do Google Maps sem chave", String.valueOf(zd.get("mapsUrl")).startsWith("https://www.google.com/maps/search/?api=1&query="));
        Map<String, Object> insta = m(ops.stream().filter(o -> "Barbearia Insta".equals(m(o).get("name"))).findFirst().orElseThrow());
        eq("só Instagram", insta.get("siteStatus"), "so_redes");
        check("Água Verde fica fora do bairro buscado", Boolean.FALSE.equals(insta.get("inBairro")));
        Map<String, Object> oldS = m(ops.stream().filter(o -> "Barber Old School".equals(m(o).get("name"))).findFirst().orElseThrow());
        eq("site antigo pelo mapa", oldS.get("siteStatus"), "ultrapassado");
        eq("sem telefone no mapa", oldS.get("whatsapp"), null);
        String oid = (String) oldS.get("id");
        call("POST", "/api/radar/prospects/" + oid + "/prepare", to, null);
        waitFor(() -> { try { return !"preparando".equals(call("GET", "/api/radar/prospects/" + oid, to, null).o().get("status")); } catch (Exception e) { return false; } });
        Map<String, Object> od = call("GET", "/api/radar/prospects/" + oid, to, null).o();
        eq("WhatsApp achado no site da empresa", od.get("whatsapp"), "5541988776655");
        String oslug = ((String) od.get("prototypeUrl")).replaceAll(".*/p/", "");
        HttpResponse<String> op = get("/p/" + oslug);
        check("protótipo sem fotos abre bonito", op.statusCode() == 200 && op.body().contains("Barber Old School") && !op.body().contains("/foto/0"));
        call("POST", "/api/radar/search", to, Map.of("cidade", "Cidade Inexistente", "nicho", "barbearia"));
        waitFor(() -> { try { return !"running".equals(m(l(call("GET", "/api/radar", to, null).o().get("searches")).get(0)).get("status")); } catch (Exception e) { return false; } });
        Map<String, Object> bad1 = m(l(call("GET", "/api/radar", to, null).o().get("searches")).get(0));
        check("cidade fora do mapa explicada: " + bad1.get("error"), "error".equals(bad1.get("status")) && String.valueOf(bad1.get("error")).contains("Não achei Cidade Inexistente"));
        call("POST", "/api/radar/search", to, Map.of("cidade", "Fallback", "nicho", "barbearia"));
        waitFor(() -> { try { return !"running".equals(m(l(call("GET", "/api/radar", to, null).o().get("searches")).get(0)).get("status")); } catch (Exception e) { return false; } });
        Map<String, Object> fb = m(l(call("GET", "/api/radar", to, null).o().get("searches")).get(0));
        check("Nominatim fora do ar: acha a cidade pelo Photon: " + fb, "done".equals(fb.get("status")));
        call("POST", "/api/radar/search", to, Map.of("cidade", "Caiu", "nicho", "barbearia"));
        waitFor(() -> { try { return !"running".equals(m(l(call("GET", "/api/radar", to, null).o().get("searches")).get(0)).get("status")); } catch (Exception e) { return false; } });
        Map<String, Object> dn = m(l(call("GET", "/api/radar", to, null).o().get("searches")).get(0));
        check("mapa todo fora: explica e pede para tentar de novo: " + dn.get("error"), "error".equals(dn.get("status")) && String.valueOf(dn.get("error")).contains("servidores do mapa não responderam"));
        app.stop(); os.stop(0); osSite.stop(0);

        // ------------------------------------------------------------ correções do teste ao vivo
        System.out.println("correções do teste ao vivo");
        Path dataFile = Files.createTempFile("nexo-radar-test", ".json");
        Files.delete(dataFile);
        app = start(Map.of("DATA_FILE", dataFile.toString()));
        String tk = (String) call("POST", "/api/auth/register", null, reg(cpf(931), "vivo@exemplo.com", "senha1234")).o().get("token");
        String agt = (String) call("POST", "/api/agents", tk, Map.of("name", "Bia", "area", "agendamento", "company", "Clínica", "prompt", "Clínica Sorriso.\n- Limpeza: R$ 150, dura 1 hora.\nAceitamos Pix e cartão.",
            "slots", Map.of("days", List.of(0, 1, 2, 3, 4, 5, 6), "start", 8, "end", 18, "step", 60))).o().get("id");
        check("reuniões vêm desligadas", !(boolean) m(m(call("GET", "/api/agents", tk, null).l().get(0)).get("settings")).get("meetings").equals(Map.of("enabled", true)));
        java.time.LocalDate alvo = java.time.LocalDate.now(java.time.ZoneId.of("America/Sao_Paulo")).plusDays(2);
        while (Holidays.name(alvo) != null) alvo = alvo.plusDays(1);      // em feriado o agente recusa, e o teste é sobre outra coisa
        String dd = String.format("%02d/%02d", alvo.getDayOfMonth(), alvo.getMonthValue());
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

        // ------------------------------------------------------------ painel particular: só a sua conta
        System.out.println("painel particular");
        app = start(Map.of("SIGNUP_OPEN", "false", "RADAR_ACCOUNTS", cpf(963)));
        eq("primeira conta (a sua) entra", call("POST", "/api/auth/register", null, reg(cpf(961), "dono@exemplo.com", "senha1234")).status(), 201);
        R closedReg = call("POST", "/api/auth/register", null, reg(cpf(962), "estranho@exemplo.com", "senha1234"));
        check("outra pessoa não cria conta: " + closedReg.json(), closedReg.status() == 403 && String.valueOf(closedReg.o().get("error")).contains("uso particular"));
        eq("documento liberado em RADAR_ACCOUNTS entra", call("POST", "/api/auth/register", null, reg(cpf(963), "socio@exemplo.com", "senha1234")).status(), 201);
        app.stop();

        // ------------------------------------------------------------ cobrança pelo Asaas (boleto) com servidor falso
        System.out.println("asaas (falso)");
        List<String[]> asReq = new CopyOnWriteArrayList<>();
        HttpServer as = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        as.createContext("/", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8), path = ex.getRequestURI().toString();
            asReq.add(new String[]{ex.getRequestMethod(), path, body, String.valueOf(ex.getRequestHeaders().getFirst("access_token"))});
            String resp;
            if (path.startsWith("/customers?")) resp = "{\"data\":[]}";
            else if (path.equals("/customers")) resp = "{\"id\":\"cus_1\"}";
            else if (path.equals("/payments")) resp = body.contains("BOLETO") ? "{\"id\":\"pay_1\",\"invoiceUrl\":\"https://sandbox.asaas.com/i/pay_1\",\"bankSlipUrl\":\"https://sandbox.asaas.com/b/pdf/pay_1\"}" : "{\"id\":\"pay_2\",\"invoiceUrl\":\"https://sandbox.asaas.com/i/pay_2\"}";
            else if (path.endsWith("/identificationField")) resp = "{\"identificationField\":\"00190000090275928800021932978170187890000040000\"}";
            else if (path.endsWith("/pixQrCode")) resp = "{\"payload\":\"00020126580014br.gov.bcb.pix-asaas\"}";
            else resp = "{}";
            byte[] b = resp.getBytes(java.nio.charset.StandardCharsets.UTF_8); ex.getResponseHeaders().add("content-type", "application/json"); ex.sendResponseHeaders(200, b.length); ex.getResponseBody().write(b); ex.close();
        });
        as.start();
        String hookTok = "token-do-webhook-com-mais-de-32-caracteres-1234";
        app = start(Map.of("ASAAS_API_KEY", "$aact_hmlg_teste", "ASAAS_BASE_URL", "http://127.0.0.1:" + as.getAddress().getPort(), "ASAAS_WEBHOOK_TOKEN", hookTok, "PUBLIC_URL", "http://127.0.0.1:1"));
        String ta = (String) call("POST", "/api/auth/register", null, reg(cpf(951), "asaas@exemplo.com", "senha1234")).o().get("token");
        String aga = (String) call("POST", "/api/agents", ta, Map.of("name", "Vendas", "area", "vendas", "prompt", "Vendemos sites.")).o().get("id");
        call("POST", "/api/agents/" + aga + "/connect", ta, null); call("GET", "/api/agents/" + aga + "/connection", ta, null);
        call("POST", "/api/agents/" + aga + "/status", ta, Map.of("status", "active"));
        Map<String, Object> acfg = m(call("PUT", "/api/radar/config", ta, Map.of("agentId", aga, "agency", "Brum Sites", "sender", "Pedro", "startHour", 0, "endHour", 24, "days", List.of(0, 1, 2, 3, 4, 5, 6), "paymentMethods", List.of("Pix", "Boleto"))).o().get("config"));
        check("Asaas ligado (sandbox) com Pix e boleto: " + acfg.get("charging"), Boolean.TRUE.equals(m(acfg.get("charging")).get("boleto")) && Boolean.TRUE.equals(m(acfg.get("charging")).get("sandbox")));
        call("POST", "/api/radar/search", ta, Map.of("cidade", "Curitiba", "bairro", "Batel", "nicho", "barbearia"));
        waitFor(() -> { try { return "done".equals(m(l(call("GET", "/api/radar", ta, null).o().get("searches")).get(0)).get("status")); } catch (Exception e) { return false; } });
        String apid = (String) l(call("GET", "/api/radar", ta, null).o().get("prospects")).stream().map(RadarTest::m).filter(x -> x.get("whatsapp") != null).findFirst().orElseThrow().get("id");
        call("POST", "/api/radar/prospects/" + apid + "/prepare", ta, null);
        waitFor(() -> { try { return "pronto".equals(call("GET", "/api/radar/prospects/" + apid, ta, null).o().get("status")); } catch (Exception e) { return false; } });
        R asent = call("POST", "/api/radar/prospects/" + apid + "/send", ta, null);
        eq("mensagem enviada", asent.status(), 200);
        String awa = (String) asent.o().get("whatsapp");
        java.util.function.Function<String, String> sayA = (t) -> { try { return String.valueOf(call("POST", "/api/agents/" + aga + "/simulate-incoming", ta, Map.of("from", awa, "text", t)).o().get("parts")); } catch (Exception e) { throw new RuntimeException(e); } };
        String ab1 = sayA.apply("quero o site");
        check("oferta de hoje: " + ab1, ab1.contains("R$ 400,00"));
        String ab2 = sayA.apply("boleto");
        check("fecha e pede nome e CPF/CNPJ para o boleto: " + ab2, ab2.contains("fechado") && ab2.contains("CPF ou CNPJ"));
        String ab3 = sayA.apply("Pedro Brum 529.982.247-25");
        check("boleto gerado com link e linha digitável: " + ab3, ab3.contains("boleto de R$ 400,00") && ab3.contains("https://sandbox.asaas.com/b/pdf/pay_1") && ab3.contains("00190000090275928800021932978170187890000040000"));
        String[] cus = asReq.stream().filter(x -> x[1].equals("/customers")).findFirst().orElseThrow();
        check("cliente criado com nome e CPF: " + cus[2], cus[2].contains("\"cpfCnpj\":\"52998224725\"") && cus[2].contains("Pedro Brum") && cus[3].equals("$aact_hmlg_teste"));
        String[] pay = asReq.stream().filter(x -> x[1].equals("/payments")).findFirst().orElseThrow();
        check("cobrança do valor FECHADO, boleto, com referência: " + pay[2], pay[2].contains("\"billingType\":\"BOLETO\"") && pay[2].contains("\"value\":400") && pay[2].contains("radar:" + apid));
        eq("webhook sem token", call("POST", "/api/webhooks/asaas", null, Map.of("event", "PAYMENT_RECEIVED")).status(), 401);
        HttpResponse<String> hk = http.send(HttpRequest.newBuilder(URI.create(base + "/api/webhooks/asaas")).header("Content-Type", "application/json").header("asaas-access-token", hookTok)
            .POST(HttpRequest.BodyPublishers.ofString(Json.write(Map.of("event", "PAYMENT_RECEIVED", "payment", Map.of("id", "pay_1", "externalReference", "radar:" + apid, "value", 400))))).build(), HttpResponse.BodyHandlers.ofString());
        eq("webhook aceito", hk.statusCode(), 200);
        Map<String, Object> adeal = m(call("GET", "/api/radar/prospects/" + apid, ta, null).o().get("deal"));
        check("pagamento confirmado pelo Asaas: " + adeal, adeal.get("paidAt") != null);
        Whatsapp.Simulated simA = (Whatsapp.Simulated) app.wa;
        check("empresa recebe a confirmação no WhatsApp", simA.outbox.stream().anyMatch(x -> x.to().equals(awa) && x.text().contains("Pagamento de R$ 400,00 confirmado")));
        check("aviso de pagamento recebido", l(call("GET", "/api/notifications", ta, null).o().get("items")).stream().anyMatch(o -> "Pagamento recebido".equals(m(o).get("title"))));
        // treino com Asaas: nunca cria cobrança de verdade
        long beforeA = asReq.stream().filter(x -> x[1].equals("/payments")).count();
        call("POST", "/api/radar/prospects/" + apid + "/practice", ta, Map.of("text", "quero a automação"));
        call("POST", "/api/radar/prospects/" + apid + "/practice", ta, Map.of("text", "pix"));
        R pt = call("POST", "/api/radar/prospects/" + apid + "/practice", ta, Map.of("text", "Maria Souza 529.982.247-25"));
        check("treino mostra a cobrança sem criar no Asaas: " + pt.json(), String.valueOf(pt.o().get("reply")).contains("Pix de R$ 400,00") && asReq.stream().filter(x -> x[1].equals("/payments")).count() == beforeA);
        app.stop(); as.stop(0);

        System.out.println(pass + " ok, " + fail + " falhas");
        System.exit(fail == 0 ? 0 : 1);
    }
}
