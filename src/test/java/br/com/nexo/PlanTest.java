package br.com.nexo;

import com.sun.net.httpserver.HttpServer;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

import br.com.nexo.Models.User;

import static br.com.nexo.RadarTest.*;
import static br.com.nexo.TestMain.*;

/** Planos por conta: Free no cadastro, limites, uso em %, upgrade pago (Asaas falso com estado), renovação, redução, cancelamento e devolução. */
public class PlanTest {
    // ------------------------------------------------------------------ Asaas de mentira
    static final class Fake {
        final HttpServer srv; final List<String> log = new CopyOnWriteArrayList<>();
        final Map<String, Map<String, Object>> subs = new LinkedHashMap<>(), pays = new LinkedHashMap<>();
        volatile boolean down; int seq = 0;
        Fake() throws Exception {
            srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            srv.createContext("/", ex -> {
                String path = ex.getRequestURI().getPath(), mt = ex.getRequestMethod(), body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                log.add(mt + " " + path + " " + body);
                Object out; int code = 200;
                synchronized (this) {
                    Map<String, Object> b = body.isBlank() ? Map.of() : m(Json.parse(body)); String[] s = path.split("/");
                    if (down) { code = 500; out = Map.of(); }
                    else if (path.equals("/customers")) out = mt.equals("GET") ? Map.of("data", List.of()) : Map.of("id", "cus_1");
                    else if (path.equals("/subscriptions")) {
                        String id = "sub_" + (++seq); Map<String, Object> x = new HashMap<>(b); x.put("id", id); subs.put(id, x); bill(id, (String) b.get("nextDueDate"), b.get("value")); out = x;
                    } else if (path.endsWith("/payments") && s[1].equals("subscriptions")) { String id = s[2]; out = Map.of("data", pays.values().stream().filter(p -> id.equals(p.get("subscription"))).toList()); }
                    else if (s[1].equals("subscriptions") && mt.equals("PUT")) { subs.get(s[2]).put("value", b.get("value")); pays.values().stream().filter(p -> s[2].equals(p.get("subscription")) && p.get("status").equals("PENDING")).forEach(p -> p.put("value", b.get("value"))); out = subs.get(s[2]); }
                    else if (s[1].equals("subscriptions") && mt.equals("DELETE")) { subs.remove(s[2]); pays.values().removeIf(p -> s[2].equals(p.get("subscription")) && p.get("status").equals("PENDING")); out = Map.of("deleted", true); }
                    else if (s[1].equals("payments") && mt.equals("PUT")) { pays.get(s[2]).put("value", b.get("value")); out = pays.get(s[2]); }
                    else if (s[1].equals("payments")) out = pays.get(s[2]);
                    else { code = 404; out = Map.of(); }
                }
                PedidoTest.send(ex, code, Json.write(out == null ? Map.of() : out));
            });
            srv.start();
        }
        String url() { return "http://127.0.0.1:" + srv.getAddress().getPort(); }
        synchronized String bill(String sub, String due, Object value) {
            String id = "pay_" + (++seq); Map<String, Object> p = new HashMap<>(Map.of("id", id, "subscription", sub, "dueDate", due, "value", value, "status", "PENDING", "invoiceUrl", "https://asaas.example/i/" + id)); pays.put(id, p); return id;
        }
        synchronized String open(String sub) { return pays.values().stream().filter(p -> sub.equals(p.get("subscription")) && "PENDING".equals(p.get("status"))).map(p -> (String) p.get("id")).findFirst().orElse(null); }
        synchronized void status(String pay, String st) { pays.get(pay).put("status", st); }
        synchronized double value(String pay) { return ((Number) pays.get(pay).get("value")).doubleValue(); }
        String last() { synchronized (this) { return new ArrayList<>(subs.keySet()).get(subs.size() - 1); } }
        long count(String start) { return log.stream().filter(x -> x.startsWith(start)).count(); }
    }
    static final String TOK = "token-do-webhook-com-mais-de-32-letras";
    static int hook(String token, String ev, String pay, String sub) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + "/api/webhooks/plan")).header("Content-Type", "application/json");
        if (token != null) b.header("asaas-access-token", token);
        Object body = ev.startsWith("SUB") ? Map.of("event", ev, "subscription", Map.of("id", sub)) : Map.of("event", ev, "payment", Map.of("id", pay, "subscription", sub));
        return http.send(b.POST(HttpRequest.BodyPublishers.ofString(Json.write(body))).build(), HttpResponse.BodyHandlers.ofString()).statusCode();
    }
    static Map<String, Object> plan(String t) throws Exception { return call("GET", "/api/plan", t, null).o(); }
    static Map<String, Object> meter(Map<String, Object> plan, String key) { return l(plan.get("usage")).stream().map(RadarTest::m).filter(x -> key.equals(x.get("key"))).findFirst().orElse(null); }
    static int n(Object o) { return ((Number) o).intValue(); }
    static String mail(String email) throws Exception { return (String) call("POST", "/api/auth/register", null, Map.of("type", "email", "name", "Pessoa Teste", "email", email, "password", "senha1234", "adult", true)).o().get("token"); }
    static User user(App app, String email) { return app.db.read(() -> app.db.s().users.values().stream().filter(u -> email.equals(u.email)).findFirst().orElseThrow()); }

    public static void main(String[] args) throws Exception {
        System.out.println("conta nova no Free, limites e porcentagem");
        App app = start(Map.of("DEFAULT_PLAN", "empresa", "SIGNUP_PLAN", "", "RADAR_PROVIDER", "simulated", "PUBLIC_URL", "http://127.0.0.1:1", "BILLING_EMAIL", "dono@nexo.com", "ADMIN_TOKEN", "adm-123"));
        List<Object> cat = call("GET", "/api/plans", null, null).l();
        eq("catálogo com o Free primeiro", m(cat.get(0)).get("id") + "|" + m(cat.get(0)).get("priceCents") + "|" + cat.size(), "free|0|4");
        String t = mail("free@exemplo.com"); Map<String, Object> p = plan(t);
        eq("conta nova começa no Free mesmo com DEFAULT_PLAN=empresa", p.get("name") + "|" + p.get("free"), "Free|true");
        eq("três medidores zerados", l(p.get("usage")).stream().map(x -> m(x).get("key") + ":" + m(x).get("percent")).toList().toString(), "[contatos:0, iris:0, buscas:0]");
        LocalDate hoje = LocalDate.now(app.zone);
        eq("contatos voltam à meia-noite", ((Number) meter(p, "contatos").get("resetsAt")).longValue(), hoje.plusDays(1).atStartOfDay(app.zone).toInstant().toEpochMilli());
        eq("buscas voltam no dia 1º", ((Number) meter(p, "buscas").get("resetsAt")).longValue(), hoje.withDayOfMonth(1).plusMonths(1).atStartOfDay(app.zone).toInstant().toEpochMilli());
        for (int i = 0; i < 5; i++) {
            eq("busca " + (i + 1) + " de 5", call("POST", "/api/radar/search", t, Map.of("cidade", "Curitiba", "nicho", "academia")).status(), 202);
            waitFor(() -> { try { return !"running".equals(m(l(call("GET", "/api/radar", t, null).o().get("searches")).get(0)).get("status")); } catch (Exception e) { return false; } });
            if (i == 1) eq("2 de 5 buscas = 40%", n(meter(plan(t), "buscas").get("percent")), 40);
        }
        R over = call("POST", "/api/radar/search", t, Map.of("cidade", "Curitiba", "nicho", "academia"));
        eq("sexta busca barrada, com código para o app", over.status() + "|" + over.o().get("code"), "429|plan_limit");
        check("explica o plano e quando volta: " + over.o().get("error"), String.valueOf(over.o().get("error")).contains("plano Free") && String.valueOf(over.o().get("error")).contains("dia 1º"));
        eq("100% usado", n(meter(plan(t), "buscas").get("percent")), 100);
        app.db.tx(() -> app.plans.refundSearch(user(app, "free@exemplo.com").document));
        eq("busca que falha é devolvida", n(meter(plan(t), "buscas").get("used")), 4);
        List<String> ids = l(call("GET", "/api/radar", t, null).o().get("prospects")).stream().map(RadarTest::m).filter(o -> o.get("whatsapp") != null).map(o -> (String) o.get("id")).limit(3).toList();
        for (int i = 0; i < 2; i++) eq("contato " + (i + 1), call("POST", "/api/radar/prospects/" + ids.get(i) + "/contacted", t, Map.of()).status(), 200);
        R c3 = call("POST", "/api/radar/prospects/" + ids.get(2) + "/contacted", t, Map.of());
        eq("terceiro contato do dia barrado", c3.status() + "|" + c3.o().get("code"), "429|plan_limit");
        app.db.tx(() -> { Uso.replies(app, "free@exemplo.com", 15); });
        try { app.db.tx(() -> app.plans.checkIris(user(app, "free@exemplo.com"), 0)); check("Íris barrada no limite", false); } catch (Http.ApiException e) { eq("Íris barrada no limite", e.status + "|" + e.code, "429|plan_limit"); }
        app.db.tx(() -> { Uso.replies(app, "free@exemplo.com", 14); });
        try { app.db.tx(() -> app.plans.checkIris(user(app, "free@exemplo.com"), 1)); check("resposta em andamento também conta", false); } catch (Http.ApiException e) { check("resposta em andamento também conta", true); }
        app.db.tx(() -> { user(app, "free@exemplo.com").usage.month = "2020-01"; });
        eq("o mês vira e o uso zera", n(meter(plan(t), "iris").get("used")) + "|" + n(meter(plan(t), "buscas").get("used")), "0|0");

        System.out.println("conta antiga, burlas e pedido sem cobrança automática");
        String old = mail("antiga@exemplo.com"); app.db.tx(() -> { user(app, "antiga@exemplo.com").plan = null; });
        eq("conta antiga segue o DEFAULT_PLAN", plan(old).get("id"), "empresa");
        eq("não dá para subir sozinho sem pagar", call("POST", "/api/plan", t, Map.of("plan", "empresa")).status(), 403);
        eq("plano grátis não tem pagamento", call("POST", "/api/plan/checkout", t, Map.of("plan", "free")).status(), 400);
        R ask = call("POST", "/api/plan/checkout", t, Map.of("plan", "profissional", "billing", "mensal"));
        eq("pedido de upgrade guardado", ask.status() + "|" + m(ask.o().get("pending")).get("plan") + "|" + ask.o().get("id"), "200|profissional|free");
        eq("equipe avisada por e-mail", app.mailer.outbox.stream().filter(x -> x.to().equals("dono@nexo.com") && x.text().contains("free@exemplo.com") && x.text().contains("R$ 100,00")).count(), 1L);
        call("POST", "/api/plan/checkout", t, Map.of("plan", "profissional", "billing", "mensal"));
        eq("repetir não manda outro e-mail", app.mailer.outbox.stream().filter(x -> x.to().equals("dono@nexo.com")).count(), 1L);
        eq("lista de pedidos exige o token", call("GET", "/api/admin/plan-requests", t, null).status(), 404);
        eq("lista de pedidos", call("GET", "/api/admin/plan-requests", null, null, "x-admin-token", "adm-123").l().size(), 1);
        eq("meses inválidos", call("POST", "/api/admin/plan", null, Map.of("email", "free@exemplo.com", "plan", "profissional", "months", 0), "x-admin-token", "adm-123").status(), 400);
        eq("equipe libera pelo e-mail, por 1 mês", call("POST", "/api/admin/plan", null, Map.of("email", "free@exemplo.com", "plan", "profissional", "months", 1), "x-admin-token", "adm-123").status(), 200);
        p = plan(t); eq("plano liberado, pedido atendido", p.get("id") + "|" + p.get("pending") + "|" + m(p.get("subscription")).get("auto"), "profissional|null|false");
        long until = ((Number) m(p.get("subscription")).get("until")).longValue();
        call("POST", "/api/admin/plan", null, Map.of("email", "free@exemplo.com", "plan", "profissional", "months", 2), "x-admin-token", "adm-123");
        check("renovar soma ao que falta", ((Number) m(plan(t).get("subscription")).get("until")).longValue() > until + 55 * 86_400_000L);
        app.db.tx(() -> { user(app, "free@exemplo.com").planAlerts.sub.until = System.currentTimeMillis() - 1000; });
        eq("acabou o prazo: volta ao Free sozinho", plan(t).get("id"), "free");
        eq("e não consegue voltar ao plano sem pagar", call("POST", "/api/plan", t, Map.of("plan", "profissional")).status(), 403);
        app.stop();

        System.out.println("upgrade pago (Asaas falso)");
        Fake as = new Fake(); Path file = Files.createTempFile("nexo-plan", ".json"); Files.delete(file);
        Map<String, String> env = new HashMap<>(Map.of("SIGNUP_PLAN", "", "DEFAULT_PLAN", "empresa", "BILLING_ASAAS_KEY", "$aact_hmlg_x", "BILLING_ASAAS_BASE_URL", as.url(), "BILLING_WEBHOOK_TOKEN", TOK, "PLAN_CHANGE_MODE", "self", "PUBLIC_URL", "http://127.0.0.1:1", "DATA_FILE", file.toString()));
        App pay = start(env);
        String b = mail("paga@exemplo.com"); p = plan(b);
        eq("app sabe que há pagamento e que falta o documento", p.get("changeMode") + "|" + p.get("needsDocument"), "checkout|true");
        eq("com cobrança ligada, nem o modo self sobe de graça", call("POST", "/api/plan", b, Map.of("plan", "basico")).status(), 403);
        R nd = call("POST", "/api/plan/checkout", b, Map.of("plan", "basico", "billing", "mensal"));
        eq("pede CPF ou CNPJ", nd.status() + "|" + nd.o().get("code"), "400|document"); eq("nada criado no Asaas", as.count("POST /subscriptions"), 0L);
        as.down = true; eq("Asaas fora do ar", call("POST", "/api/plan/checkout", b, Map.of("plan", "basico", "document", cpf(41))).status(), 502); as.down = false;
        eq("nada ficou pendente", plan(b).get("pending"), null);
        R co = call("POST", "/api/plan/checkout", b, Map.of("plan", "basico", "billing", "mensal", "document", cpf(41)));
        Map<String, Object> pd = m(co.o().get("pending")); String s1 = as.last(), p1 = as.open(s1);
        eq("link de pagamento, com o preço de entrada", pd.get("url") + "|" + n(pd.get("cents")), "https://asaas.example/i/" + p1 + "|5000");
        eq("ainda no Free até pagar", co.o().get("id"), "free");
        check("o cliente escolhe Pix, boleto ou cartão", as.log.stream().anyMatch(x -> x.startsWith("POST /subscriptions") && x.contains("\"billingType\":\"UNDEFINED\"") && x.contains("\"cycle\":\"MONTHLY\"")));
        call("POST", "/api/plan/checkout", b, Map.of("plan", "basico", "billing", "mensal", "document", cpf(41))); eq("tocar de novo reaproveita a mesma cobrança", as.count("POST /subscriptions"), 1L);
        eq("webhook sem token", hook(null, "PAYMENT_CONFIRMED", p1, s1), 401); eq("webhook com token errado", hook("x", "PAYMENT_CONFIRMED", p1, s1), 401);
        eq("webhook mentiroso: a cobrança segue em aberto no Asaas", hook(TOK, "PAYMENT_CONFIRMED", p1, s1) + "|" + plan(b).get("id"), "200|free");
        as.status(p1, "CONFIRMED"); eq("webhook de pagamento", hook(TOK, "PAYMENT_CONFIRMED", p1, s1), 200);
        p = plan(b); eq("plano muda sozinho", p.get("id") + "|" + p.get("pending"), "basico|null");
        LocalDate due = LocalDate.now(pay.zone).plusDays(2);
        long u1 = ((Number) m(p.get("subscription")).get("until")).longValue(); eq("pago por um mês a partir do vencimento", Instant.ofEpochMilli(u1).atZone(pay.zone).toLocalDate(), due.plusMonths(1));
        hook(TOK, "PAYMENT_RECEIVED", p1, s1); eq("o mesmo pagamento não conta duas vezes", ((Number) m(plan(b).get("subscription")).get("until")).longValue(), u1);
        eq("limites novos valem na hora", n(meter(plan(b), "iris").get("limit")), 100); check("busca sem limite nos pagos", meter(plan(b), "buscas") == null);

        System.out.println("renovação e fim do preço de entrada");
        for (int i = 1; i <= 2; i++) { String x = as.bill(s1, due.plusMonths(i).toString(), as.subs.get(s1).get("value")); as.status(x, "RECEIVED"); hook(TOK, "PAYMENT_RECEIVED", x, s1); }
        eq("três pagamentos: próximo já sai no preço normal", ((Number) as.subs.get(s1).get("value")).doubleValue(), 100.0);
        eq("pago até o quarto mês", Instant.ofEpochMilli(((Number) m(plan(b).get("subscription")).get("until")).longValue()).atZone(pay.zone).toLocalDate(), due.plusMonths(3));
        String x4 = as.bill(s1, due.plusMonths(3).toString(), 100.0); as.status(x4, "OVERDUE"); hook(TOK, "PAYMENT_OVERDUE", x4, s1);
        p = plan(b); eq("renovação vencida mostra o link", m(p.get("subscription")).get("late") + "|" + m(p.get("subscription")).get("payUrl"), "true|https://asaas.example/i/" + x4);
        hook(TOK, "PAYMENT_OVERDUE", x4, s1); eq("avisa uma vez só", l(call("GET", "/api/notifications", b, null).o().get("items")).stream().filter(q -> String.valueOf(m(q).get("title")).contains("não foi paga")).count(), 1L);
        User bu = user(pay, "paga@exemplo.com"); long keep = bu.planAlerts.sub.until;
        pay.db.tx(() -> { bu.planAlerts.sub.until = System.currentTimeMillis() - 86_400_000L; }); eq("um dia de atraso: ainda vale", plan(b).get("id"), "basico");
        pay.db.tx(() -> { bu.planAlerts.sub.until = System.currentTimeMillis() - 6 * 86_400_000L; }); eq("passou da tolerância: Free", plan(b).get("id"), "free");
        as.status(x4, "RECEIVED"); hook(TOK, "PAYMENT_RECEIVED", x4, s1); eq("pagou atrasado: o plano volta", plan(b).get("id"), "basico");
        pay.db.tx(() -> { bu.planAlerts.sub.until = keep; });

        System.out.println("subir de novo, com desconto do que já foi pago");
        long mid = LocalDate.now(pay.zone).plusDays(15).atStartOfDay(pay.zone).toInstant().toEpochMilli(); pay.db.tx(() -> { bu.planAlerts.sub.until = mid; });
        R up = call("POST", "/api/plan/checkout", b, Map.of("plan", "profissional", "billing", "mensal", "document", cpf(41)));
        String s2 = as.last(), p2 = as.open(s2); int first = n(m(up.o().get("pending")).get("firstCents"));
        eq("sem repetir o preço de entrada", n(m(up.o().get("pending")).get("cents")), 20000);
        check("primeira cobrança com desconto dos 15 dias que sobram: " + first, first > 14500 && first < 15700 && Math.round(as.value(p2) * 100) == first);
        eq("assinatura antiga continua até pagar", as.subs.containsKey(s1), true);
        as.status(p2, "RECEIVED"); eq("sem webhook: abrir a tela sincroniza", call("POST", "/api/plan/sync", b, null).o().get("id"), "profissional");
        eq("assinatura antiga cancelada no Asaas", as.subs.containsKey(s1), false);

        System.out.println("reduzir, desistir e cancelar");
        R r1 = call("POST", "/api/plan", b, Map.of("plan", "basico"));
        eq("redução só no fim do período", r1.o().get("id") + "|" + m(r1.o().get("subscription")).get("nextName") + "|" + ((Number) as.subs.get(s2).get("value")).intValue(), "profissional|Essencial|100");
        R r2 = call("POST", "/api/plan", b, Map.of("plan", "profissional")); eq("desfazer a redução", m(r2.o().get("subscription")).get("next") + "|" + ((Number) as.subs.get(s2).get("value")).intValue(), "null|200");
        call("POST", "/api/plan", b, Map.of("plan", "basico")); String x5 = as.bill(s2, due.plusMonths(1).toString(), 100.0); as.status(x5, "RECEIVED"); hook(TOK, "PAYMENT_RECEIVED", x5, s2);
        eq("no pagamento seguinte passa ao plano menor", plan(b).get("id"), "basico");
        call("POST", "/api/plan/checkout", b, Map.of("plan", "empresa", "billing", "anual", "document", cpf(41))); String s3 = as.last();
        eq("desistir apaga a cobrança em aberto", call("DELETE", "/api/plan/checkout", b, null).o().get("pending") + "|" + as.subs.containsKey(s3), "null|false");
        pay.stop(); pay = start(env); final App pay2 = pay;
        eq("assinatura sobrevive ao reinício do servidor", plan(b).get("id") + "|" + m(plan(b).get("subscription")).get("auto"), "basico|true");
        R can = call("POST", "/api/plan", b, Map.of("plan", "free"));
        eq("cancelar: vale até o fim do período", can.status() + "|" + can.o().get("id") + "|" + m(can.o().get("subscription")).get("cancelled") + "|" + as.subs.containsKey(s2), "200|basico|true|false");
        eq("cancelar de novo explica a data", call("POST", "/api/plan", b, Map.of("plan", "free")).status(), 409);
        eq("quem cancelou pode voltar", call("POST", "/api/plan/checkout", b, Map.of("plan", "basico", "billing", "mensal", "document", cpf(41))).status(), 200); call("DELETE", "/api/plan/checkout", b, null);
        pay2.db.tx(() -> { user(pay2, "paga@exemplo.com").planAlerts.sub.until = System.currentTimeMillis() - 1000; });
        eq("fim do período cancelado: Free, sem tolerância", plan(b).get("id"), "free");

        System.out.println("anual, devolução e exclusão da conta");
        String a = mail("anual@exemplo.com");
        call("POST", "/api/plan/checkout", a, Map.of("plan", "profissional", "billing", "anual", "document", cpf(42))); String s4 = as.last(), p4 = as.open(s4);
        check("anual cobra o ano, uma vez", as.value(p4) == 1800.0 && "YEARLY".equals(as.subs.get(s4).get("cycle"))); as.status(p4, "CONFIRMED"); hook(TOK, "PAYMENT_CONFIRMED", p4, s4);
        eq("pago por um ano", Instant.ofEpochMilli(((Number) m(plan(a).get("subscription")).get("until")).longValue()).atZone(pay.zone).toLocalDate(), due.plusYears(1));
        eq("anual só sobe para anual", call("POST", "/api/plan/checkout", a, Map.of("plan", "empresa", "billing", "mensal", "document", cpf(42))).status(), 409);
        as.status(p4, "REFUNDED"); hook(TOK, "PAYMENT_REFUNDED", p4, s4); eq("dinheiro devolvido: Free e assinatura encerrada", plan(a).get("id") + "|" + as.subs.containsKey(s4), "free|false");
        call("POST", "/api/plan/checkout", a, Map.of("plan", "basico", "billing", "mensal", "document", cpf(42))); String s5 = as.last(); as.status(as.open(s5), "RECEIVED"); call("POST", "/api/plan/sync", a, null);
        as.down = true; eq("sem confirmar o fim da assinatura, a conta não é apagada", call("DELETE", "/api/auth/account", a, Map.of("password", "senha1234")).status(), 502); as.down = false;
        eq("conta apagada", call("DELETE", "/api/auth/account", a, Map.of("password", "senha1234")).status(), 204); eq("e a assinatura junto", as.subs.containsKey(s5), false);
        pay.stop(); as.srv.stop(0); Files.deleteIfExists(file);
        System.out.println(TestMain.pass + " ok, " + TestMain.fail + " falhas");
        System.exit(TestMain.fail == 0 ? 0 : 1);
    }
    static final class Uso { static void replies(App app, String email, int n) { User u = user(app, email); u.usage.month = YearMonth.now(app.zone).toString(); u.usage.replies = n; } }
}
