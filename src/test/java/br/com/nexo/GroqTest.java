package br.com.nexo;

import com.sun.net.httpserver.HttpServer;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

import static br.com.nexo.RadarTest.*;
import static br.com.nexo.TestMain.*;

/** Íris com um serviço no formato da Groq que cobra o limite por minuto como o plano gratuito: pergunta + tamanho máximo da resposta. */
public class GroqTest {
    static Map<String, Object> call(String name, Object args) { return Map.of("message", Map.of("role", "assistant", "content", "", "reasoning", "pensando ".repeat(50), "tool_calls", List.of(Map.of("id", "c1", "type", "function", "function", Map.of("name", name, "arguments", Json.write(args))))), "finish_reason", "tool_calls"); }
    static Map<String, Object> text(String t) { return Map.of("message", Map.of("role", "assistant", "content", t), "finish_reason", "stop"); }
    record Fail(int status, String retry, String body) {}

    static Map<String, Object> ask(String t, String msg, String co, List<String> docs) throws Exception {
        Map<String, Object> b = new HashMap<>(Map.of("message", msg, "docs", docs)); if (co != null) b.put("companyId", co);
        R r = TestMain.call("POST", "/api/iris/chat", t, b); eq("mensagem aceita", r.status(), 202);
        String q = co == null ? "" : "?empresa=" + co;
        waitFor(() -> { try { return !Boolean.TRUE.equals(TestMain.call("GET", "/api/iris/chat" + q, t, null).o().get("working")); } catch (Exception e) { return false; } });
        List<Object> ms = l(TestMain.call("GET", "/api/iris/chat" + q, t, null).o().get("msgs"));
        return m(ms.get(ms.size() - 1));
    }

    public static void main(String[] a) throws Exception {
        System.out.println("logo");
        eq("ícone do celular ganha do logo do cabeçalho", SiteCheck.logo(new SiteCheck.Page(200, "https://x.com.br/a/", "<link rel=\"icon\" href=\"/f.ico\"><link href='img/apple.png' rel='apple-touch-icon' sizes='180x180'><img class=logo src=/l.png>", 1, 1)), "https://x.com.br/a/img/apple.png");
        eq("sem ícone grande, vale o logo do cabeçalho", SiteCheck.logo(new SiteCheck.Page(200, "http://x.com.br", "<link rel=\"shortcut icon\" href=\"/f.ico\"><img alt=\"Logo da Academia\" src=\"/l.png\">", 1, 1)), "https://x.com.br/l.png");
        eq("logo informado ao Google", SiteCheck.logo(new SiteCheck.Page(200, "https://x.com.br", "<script type=\"application/ld+json\">{\"logo\":{\"@type\":\"ImageObject\",\"url\":\"https:\\/\\/x.com.br\\/g.png\"}}</script>", 1, 1)), "https://x.com.br/g.png");
        eq("ícone padrão do construtor não é logo", SiteCheck.logo(new SiteCheck.Page(200, "https://x.com.br", "<link rel=\"icon\" href=\"https://www.wix.com/favicon.ico\"><img src=\"/selo.png\" alt=\"Logo Visa\">", 1, 1)), null);
        eq("perfil da prefeitura não é da empresa", Insta.user("https://instagram.com/prefsp"), null);
        eq("perfil da empresa continua valendo", Insta.user("https://instagram.com/preferidafit"), "preferidafit");

        List<Map<String, Object>> reqs = new CopyOnWriteArrayList<>(); List<Object> script = new CopyOnWriteArrayList<>(); int[] over = {0};
        HttpServer ai = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ai.createContext("/chat/completions", ex -> {
            String req = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8); Map<String, Object> o = m(Json.parse(req)); reqs.add(o);
            int asked = (int) (req.length() / 2.7) + ((Number) o.get("max_tokens")).intValue();
            Object step;
            if (asked > 8000) { over[0]++; step = new Fail(413, null, "{\"error\":{\"message\":\"Request too large for model `x` on tokens per minute (TPM): Limit 8000, Requested " + asked + "\"}}"); }
            else step = script.isEmpty() ? text("Feito.") : script.remove(0);
            if (step instanceof Fail f) { if (f.retry() != null) ex.getResponseHeaders().add("retry-after", f.retry()); PedidoTest.send(ex, f.status(), f.body()); }
            else PedidoTest.send(ex, 200, Json.write(Map.of("usage", Map.of("prompt_tokens", 1, "completion_tokens", 1), "choices", List.of(step))));
        });
        ai.start();
        App app = start(new HashMap<>(Map.of("PUBLIC_URL", "http://127.0.0.1:1", "RADAR_PROVIDER", "simulated", "DEFAULT_PLAN", "empresa", "GROQ_API_KEY", "gsk-teste", "GROQ_MODEL", "openai/gpt-oss-120b", "GROQ_BASE_URL", "http://127.0.0.1:" + ai.getAddress().getPort())));
        String t = (String) TestMain.call("POST", "/api/auth/register", null, reg(cpf(971), "groq2@exemplo.com", "senha1234")).o().get("token");
        TestMain.call("POST", "/api/radar/search", t, Map.of("cidade", "Curitiba", "nicho", "academia"));
        waitFor(() -> { try { return "done".equals(m(l(TestMain.call("GET", "/api/radar", t, null).o().get("searches")).get(0)).get("status")); } catch (Exception e) { return false; } });

        System.out.println("Íris no plano gratuito da Groq");
        script.add(call("list_companies", Map.of())); script.add(text("Comece pela primeira."));
        Map<String, Object> r = ask(t, "Quais empresas do Radar devo abordar primeiro?", null, List.of());
        eq("responde a pergunta que falhava", r.get("text"), "Comece pela primeira."); eq("não marcou falha", r.get("failed"), false);
        eq("nenhum pedido passou do limite", over[0], 0);
        Map<String, Object> last = reqs.get(reqs.size() - 1);
        check("não devolve o raciocínio ao serviço", !Json.write(last).contains("pensando")); eq("raciocínio curto", last.get("reasoning_effort"), "low");
        System.out.println("   uma pergunta usa cerca de " + Json.write(reqs.get(0)).length() / 3 + " tokens, mais " + reqs.get(0).get("max_tokens") + " de resposta");

        String big = ("Cláusula. As partes combinam o seguinte, com valor e prazo definidos. ").repeat(420);
        String doc = (String) TestMain.call("POST", "/api/iris/docs", t, Map.of("name", "Contrato.txt", "text", big)).o().get("id");
        script.add(call("read_document", Map.of("document_id", doc))); script.add(text("Li."));
        r = ask(t, "Resuma o contrato", null, List.of(doc));
        eq("documento grande é cortado para caber", r.get("text"), "Li."); check("avisa que o texto foi cortado", Json.write(reqs.get(reqs.size() - 1)).contains("texto cortado aqui"));

        script.add(new Fail(429, "1", "{\"error\":\"tpm\"}")); script.add(text("Voltei."));
        eq("espera curta e tenta de novo", ask(t, "oi", null, List.of()).get("text"), "Voltei.");
        script.add(new Fail(429, "40", "{\"error\":\"tpm\"}")); script.add(text("Pelo reserva."));
        eq("espera longa: usa o modelo reserva", ask(t, "oi", null, List.of()).get("text"), "Pelo reserva."); eq("modelo", reqs.get(reqs.size() - 1).get("model"), "openai/gpt-oss-20b");
        Map<String, Object> half = new HashMap<>(text("")); half.put("finish_reason", "length"); script.add(half); script.add(text("Inteira."));
        eq("resposta cortada: pede com mais espaço", ask(t, "oi", null, List.of()).get("text"), "Inteira."); check("mais espaço", ((Number) reqs.get(reqs.size() - 1).get("max_tokens")).intValue() > 1800);
        script.add(new Fail(400, null, "{\"error\":{\"code\":\"tool_use_failed\"}}")); script.add(text("Certo."));
        eq("ação malformada: tenta de novo", ask(t, "oi", null, List.of()).get("text"), "Certo.");

        script.add(new Fail(429, "18000", "{\"error\":\"tpd\"}")); script.add(new Fail(429, "18000", "{\"error\":\"tpd\"}"));
        r = ask(t, "pergunta repetida", null, List.of());
        check("limite do dia explicado: " + r.get("text"), String.valueOf(r.get("text")).contains("limite de hoje") && String.valueOf(r.get("text")).contains("5 h")); eq("marcada como falha", r.get("failed"), true);
        r = ask(t, "pergunta repetida", null, List.of());
        eq("tentar de novo funciona", r.get("text"), "Feito.");
        List<Object> ms = l(TestMain.call("GET", "/api/iris/chat", t, null).o().get("msgs"));
        eq("e não repete a pergunta", ms.stream().filter(o -> "pergunta repetida".equals(m(o).get("text"))).count(), 1L);
        script.add(new Fail(401, null, "{\"error\":{\"message\":\"Invalid API Key gsk_abc\"}}"));
        r = ask(t, "oi", null, List.of());
        check("chave recusada explicada, sem vazar detalhe: " + r.get("text"), String.valueOf(r.get("text")).contains("Render") && !String.valueOf(r.get("text")).contains("gsk"));
        Map<String, Object> ch = m(TestMain.call("GET", "/api/iris/chats", t, null).l().get(0));
        eq("lista de conversas diz quem falou por último", ch.get("who"), "i"); eq("e se está respondendo", ch.get("working"), false);
        app.stop(); ai.stop(0);
        System.out.println("\n" + TestMain.pass + " ok, " + TestMain.fail + " com erro");
        System.exit(TestMain.fail == 0 ? 0 : 1);
    }
}
