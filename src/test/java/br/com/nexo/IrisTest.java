package br.com.nexo;

import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static br.com.nexo.RadarTest.*;
import static br.com.nexo.TestMain.*;

/** Íris: contrato em Word copiado com trocas exatas, abordagem, pesquisa, reunião; agenda no calendário; contato pelo WhatsApp do usuário. */
public class IrisTest {
    static String p(String... runs) { StringBuilder b = new StringBuilder("<w:p w:rsidR=\"1\"><w:pPr><w:jc w:val=\"both\"/></w:pPr>"); for (String r : runs) b.append("<w:r><w:rPr><w:b/></w:rPr><w:t>").append(r).append("</w:t></w:r>"); return b + "</w:p>"; }
    static byte[] word(String body, String header) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(b)) {
            for (var e : Map.of("word/document.xml", "<w:document><w:body>" + body + "</w:body></w:document>", "word/header1.xml", "<w:hdr>" + header + "</w:hdr>", "word/media/logo.png", "PNG-ORIGINAL", "[Content_Types].xml", "<Types/>").entrySet()) { z.putNextEntry(new ZipEntry(e.getKey())); z.write(e.getValue().getBytes(StandardCharsets.UTF_8)); z.closeEntry(); }
        }
        return b.toByteArray();
    }
    static Map<String, Object> ask(String t, String company, String msg, List<String> docs) throws Exception {
        Map<String, Object> b = new HashMap<>(Map.of("message", msg, "docs", docs)); if (company != null) b.put("companyId", company);
        eq("Íris aceita: " + msg, call("POST", "/api/iris/chat", t, b).status(), 202);
        String q = "/api/iris/chat" + (company == null ? "" : "?empresa=" + company);
        waitFor(() -> { try { return Boolean.FALSE.equals(call("GET", q, t, null).o().get("working")); } catch (Exception e) { return false; } });
        List<Object> l = l(call("GET", q, t, null).o().get("msgs")); return m(l.get(l.size() - 1));
    }
    static Map<String, Object> tool(String name, Map<String, Object> in) { return Map.of("type", "tool_use", "id", "t" + System.nanoTime(), "name", name, "input", in); }

    public static void main(String[] args) throws Exception {
        System.out.println("Word");
        byte[] w = word(p("CONTRATANTE: ", "Padaria ", "Sol Ltda", ", CNPJ 11.222.333/0001-81.") + "<w:p/>" + p("O valor é de R$ 500 &amp; a multa é de R$ 50.") + p("Cláusula final."), p("Padaria Sol Ltda"));
        check("lê frase partida em vários pedaços: " + Docx.text(w), Docx.text(w).startsWith("CONTRATANTE: Padaria Sol Ltda, CNPJ 11.222.333/0001-81.") && Docx.text(w).contains("R$ 500 & a multa"));
        Docx.Replaced r = Docx.replace(w, List.of(new String[]{"Padaria Sol Ltda", "Lua & Cia"}, new String[]{"R$ 50.", "R$ 80."}, new String[]{"não existe", "x"}, new String[]{"Cláusula final.", "Cláusula final.\nNova cláusula."}));
        String x = Docx.text(r.file());
        check("troca exata: " + x, x.startsWith("CONTRATANTE: Lua & Cia, CNPJ 11.222.333/0001-81.") && x.contains("R$ 500 & a multa é de R$ 80.") && x.endsWith("Cláusula final.\nNova cláusula."));
        eq("conta as trocas, com o cabeçalho", Arrays.toString(r.counts()), "[2, 1, 0, 1]");
        Map<String, byte[]> z = Docx.unzip(r.file());
        check("formatação e imagens intactas", new String(z.get("word/media/logo.png")).equals("PNG-ORIGINAL") && new String(z.get("word/document.xml"), StandardCharsets.UTF_8).split("<w:b/>").length == 7 && new String(z.get("word/document.xml"), StandardCharsets.UTF_8).contains("<w:p/>"));
        eq("uma troca não mexe na outra", Docx.replaceText("A e B", List.of(new String[]{"A", "B"}, new String[]{"B", "A"}), new int[2]), "B e A");
        check("documento criado abre como Word", Docx.text(Docx.create("Proposta", "# Preço\nR$ 10 <a>")).equals("Proposta\nPreço\nR$ 10 <a>"));
        try { Docx.text("texto".getBytes()); check("arquivo inválido", false); } catch (IllegalArgumentException e) { check("arquivo inválido recusado", true); }

        System.out.println("Íris com IA falsa");
        List<String> reqs = new CopyOnWriteArrayList<>(); List<List<Object>> script = new CopyOnWriteArrayList<>();
        HttpServer ai = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ai.createContext("/v1/messages", ex -> {
            String req = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8); reqs.add(req);
            if (req.contains("web_search_20250305")) { PedidoTest.send(ex, 200, Json.write(Map.of("usage", Map.of("input_tokens", 1, "output_tokens", 1), "stop_reason", "end_turn", "content", List.of(Map.of("type", "text", "text", "Fundada em 2010.", "citations", List.of(Map.of("url", "https://jornal.example/x"))))))); return; }
            List<Object> step = script.isEmpty() ? List.of(Map.of("type", "text", "text", "Feito.")) : script.remove(0);
            boolean tools = step.stream().anyMatch(o -> "tool_use".equals(m(o).get("type")));
            PedidoTest.send(ex, 200, Json.write(Map.of("usage", Map.of("input_tokens", 1, "output_tokens", 1), "stop_reason", tools ? "tool_use" : "end_turn", "content", step)));
        });
        ai.start();
        Map<String, String> env = new HashMap<>(Map.of("PUBLIC_URL", "http://127.0.0.1:1", "RADAR_PROVIDER", "simulated", "DEFAULT_PLAN", "basico", "ANTHROPIC_API_KEY", "sk-teste", "ANTHROPIC_BASE_URL", "http://127.0.0.1:" + ai.getAddress().getPort()));
        App app = start(env);
        String t = (String) call("POST", "/api/auth/register", null, reg(cpf(961), "iris@exemplo.com", "senha1234")).o().get("token"), t2 = (String) call("POST", "/api/auth/register", null, reg(cpf(962), "iris2@exemplo.com", "senha1234")).o().get("token");
        call("POST", "/api/radar/search", t, Map.of("cidade", "Curitiba", "nicho", "academia"));
        waitFor(() -> { try { return "done".equals(m(l(call("GET", "/api/radar", t, null).o().get("searches")).get(0)).get("status")); } catch (Exception e) { return false; } });
        List<Map<String, Object>> cos = l(call("GET", "/api/radar", t, null).o().get("prospects")).stream().map(RadarTest::m).filter(o -> o.get("whatsapp") != null).toList();
        String co = (String) cos.get(0).get("id"), coName = (String) cos.get(0).get("name");

        eq("PDF recusado com orientação", call("POST", "/api/iris/docs", t, Map.of("name", "c.pdf", "base64", Base64.getEncoder().encodeToString("%PDF-1.4 abc".getBytes()))).status(), 400);
        R up = call("POST", "/api/iris/docs", t, Map.of("name", "Contrato Sol.docx", "base64", Base64.getEncoder().encodeToString(w)));
        eq("contrato enviado", up.status(), 201); String model = (String) up.o().get("id"); eq("título sem extensão", up.o().get("title"), "Contrato Sol");
        eq("outra conta não vê o contrato", call("GET", "/api/iris/docs/" + model, t2, null).status(), 404);
        eq("outra conta não anexa o contrato", call("POST", "/api/iris/chat", t2, Map.of("message", "leia", "docs", List.of(model))).status(), 404);
        eq("outra conta não conversa sobre a empresa", call("POST", "/api/iris/chat", t2, Map.of("message", "oi", "companyId", co)).status(), 404);

        script.add(List.of(tool("read_document", Map.of("document_id", model))));
        script.add(List.of(tool("edit_document", Map.of("document_id", model, "replacements", List.of(Map.of("find", "Padaria Sol Ltda", "replace", "X"))))));
        script.add(List.of(tool("copy_document", Map.of("document_id", model, "title", "Contrato " + coName, "replacements", List.of(Map.of("find", "Padaria Sol Ltda", "replace", coName), Map.of("find", "inexistente", "replace", "y"))))));
        script.add(List.of(Map.of("type", "text", "text", "Pronto. Falta o CNPJ.")));
        Map<String, Object> ans = ask(t, co, "Faça um igual para esta empresa", List.of(model));
        check("a IA recebeu o anexo e o texto do contrato", reqs.get(0).contains(model) && reqs.get(1).contains("CNPJ 11.222.333/0001-81"));
        check("o original não pode ser editado", reqs.get(2).contains("arquivo original da pessoa"));
        check("avisa o trecho não encontrado", reqs.get(3).contains("NÃO ENCONTRADAS") && reqs.get(3).contains("inexistente"));
        Map<String, Object> lk = m(l(ans.get("links")).get(0)); eq("resposta traz o documento", lk.get("type"), "doc");
        Map<String, Object> cp = call("GET", "/api/iris/docs/" + lk.get("id"), t, null).o();
        eq("cópia só muda o que foi pedido", cp.get("content"), Docx.text(w).replace("Padaria Sol Ltda", coName));
        eq("ligada à empresa e ao modelo", cp.get("company") + "|" + cp.get("source"), coName + "|Contrato Sol");
        eq("lista de trocas para conferir", l(cp.get("changes")).size(), 1);
        HttpResponse<byte[]> dl = http.send(HttpRequest.newBuilder(URI.create(base + "/api/iris/docs/" + lk.get("id") + "/docx")).header("Authorization", "Bearer " + t).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        check("baixa em Word com a logo original", dl.statusCode() == 200 && new String(Docx.unzip(dl.body()).get("word/media/logo.png")).equals("PNG-ORIGINAL"));
        eq("modelo intacto", call("GET", "/api/iris/docs/" + model, t, null).o().get("content"), Docx.text(w));

        script.add(List.of(tool("company_data", Map.of()), tool("research_site", Map.of()), tool("web_search", Map.of("question", "história"))));
        script.add(List.of(tool("save_approach", Map.of("message", "Oi! Vi que vocês atendem o bairro. Posso contar uma ideia?"))));
        ans = ask(t, co, "Estude e crie uma abordagem", List.of());
        check("pesquisa com fonte", reqs.stream().anyMatch(q -> q.contains("Fontes: https://jornal.example/x")));
        Map<String, Object> pr = call("GET", "/api/radar/prospects/" + co, t, null).o();
        check("abordagem gravada na empresa, com saída educada: " + pr.get("message"), "pronto".equals(pr.get("status")) && String.valueOf(pr.get("message")).startsWith("Oi! Vi") && String.valueOf(pr.get("message")).contains("não receber mensagens"));
        check("resposta aponta a empresa", "empresa".equals(m(l(ans.get("links")).get(0)).get("type")));

        String day = LocalDate.now().plusDays(3).toString();
        script.add(List.of(tool("schedule_meeting", Map.of("title", "Apresentação", "date", "2020-01-01", "time", "10:00"))));
        script.add(List.of(tool("schedule_meeting", Map.of("title", "Apresentação; proposta", "date", day, "time", "14:30", "duration_min", 45, "place", "Rua A, 10"))));
        ans = ask(t, co, "Marque reunião", List.of());
        check("data passada recusada", reqs.stream().anyMatch(q -> q.contains("Confira a data")));
        List<Object> mt = call("GET", "/api/meetings", t, null).l(); eq("uma reunião", mt.size(), 1);
        eq("com a empresa e a duração", m(mt.get(0)).get("company") + "|" + m(mt.get(0)).get("durationMin"), coName + "|45");
        eq("outra conta não vê", call("GET", "/api/meetings", t2, null).l().size(), 0);

        System.out.println("agenda");
        long s = System.currentTimeMillis() + 86_400_000L;
        eq("sem assunto", call("POST", "/api/meetings", t, Map.of("start", s)).status(), 400);
        eq("empresa de outra conta", call("POST", "/api/meetings", t2, Map.of("title", "X", "start", s, "companyId", co)).status(), 404);
        String mid = (String) call("POST", "/api/meetings", t, Map.of("title", "Visita", "start", s, "durationMin", 30)).o().get("id");
        eq("remarca", ((Number) call("PUT", "/api/meetings/" + mid, t, Map.of("start", s + 3_600_000L)).o().get("start")).longValue(), s + 3_600_000L);
        eq("edição inválida", call("PUT", "/api/meetings/" + mid, t, Map.of("title", "Outro", "durationMin", 1)).status(), 400);
        check("edição recusada não muda nada", call("GET", "/api/meetings", t, null).l().stream().anyMatch(o -> "Visita".equals(m(o).get("title"))));
        eq("outra conta não edita", call("PUT", "/api/meetings/" + mid, t2, Map.of("title", "Z")).status(), 404);
        String ics = (String) call("GET", "/api/calendar/ics-link", t, null).o().get("url");
        String cal = get(ics.substring(ics.indexOf("/calendar/"))).body().replace("\r\n ", "");
        check("calendário do celular recebe as reuniões, com lembrete", cal.contains("SUMMARY:Apresentação\\; proposta - " + coName) && cal.contains("LOCATION:Rua A\\, 10") && cal.contains("SUMMARY:Visita") && cal.contains("TRIGGER:-PT30M"));
        call("PUT", "/api/meetings/" + mid, t, Map.of("status", "cancelada"));
        check("cancelada sai como cancelada", get(ics.substring(ics.indexOf("/calendar/"))).body().contains("STATUS:CANCELLED"));

        System.out.println("contato pelo WhatsApp do usuário e limites");
        eq("abriu o WhatsApp", call("POST", "/api/radar/prospects/" + co + "/contacted", t, Map.of("message", "Oi, tudo bem?")).o().get("status"), "enviado");
        eq("não conta duas vezes", call("POST", "/api/radar/prospects/" + co + "/contacted", t, Map.of()).status(), 409);
        eq("desfaz se não enviou", call("DELETE", "/api/radar/prospects/" + co + "/contacted", t, null).o().get("status"), "pronto");
        for (int i = 1; i <= 5; i++) eq("contato " + i, call("POST", "/api/radar/prospects/" + cos.get(i).get("id") + "/contacted", t, Map.of()).status(), 200);
        eq("limite do plano: 5 por dia", call("POST", "/api/radar/prospects/" + co + "/contacted", t, Map.of()).status(), 429);
        app.db.tx(() -> { app.db.s().users.get(cpf(961)).usage.replies = 100; });
        R lim = call("POST", "/api/iris/chat", t, Map.of("message", "oi")); check("limite de mensagens da Íris: " + lim.json(), lim.status() == 429 && String.valueOf(lim.o().get("error")).contains("100"));
        eq("exportação inclui a Íris", l(call("GET", "/api/account/export", t, null).o().get("irisDocuments")).size(), 2);
        call("DELETE", "/api/auth/account", t, Map.of("password", "senha1234"));
        check("apagar a conta apaga conversas, documentos e reuniões", app.db.read(() -> app.db.s().irisChats.isEmpty() && app.db.s().irisDocs.isEmpty() && app.db.s().meetings.isEmpty()));
        app.stop(); ai.stop(0);

        env.remove("ANTHROPIC_API_KEY"); App bare = start(env);
        String t3 = (String) call("POST", "/api/auth/register", null, reg(cpf(963), "iris3@exemplo.com", "senha1234")).o().get("token");
        eq("sem IA avisa", call("POST", "/api/iris/chat", t3, Map.of("message", "oi")).status(), 503);
        bare.stop();
        System.out.println(TestMain.pass + " ok, " + TestMain.fail + " falhas");
        System.exit(TestMain.fail == 0 ? 0 : 1);
    }
}
