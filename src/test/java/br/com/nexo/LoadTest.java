package br.com.nexo;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Carga: muitas contas e conversas ao mesmo tempo, rajada na mesma conversa e disputa pelo mesmo horário. Rodar: java -cp out:out-test br.com.nexo.LoadTest */
public class LoadTest {
    static int fail;
    static void check(String n, boolean ok) { if (!ok) { fail++; System.out.println("  FALHOU: " + n); } }

    @SuppressWarnings("unchecked")
    public static void main(String[] a) throws Exception {
        Map<String, String> env = TestMain.envOf("PORT", "0", "DATA_FILE", ":memory:", "JWT_SECRET", "segredo-de-teste-com-mais-de-32-caracteres", "PBKDF2_ITERATIONS", "1000", "DISABLE_SCHEDULER", "true", "WA_SIM_OPEN_SECONDS", "0", "LOG_REQUESTS", "false", "CONTACT_MAX_PER_10MIN", "100000", "REGISTER_PER_HOUR", "1000");
        App app = new App(new Config(env));
        TestMain.base = "http://localhost:" + app.start();
        try {
            long t0 = System.nanoTime();
            new Security("x".repeat(32), 600_000).hashPassword("senha1234");
            double pbk = (System.nanoTime() - t0) / 1e6;
            System.out.printf("custo de 1 login com 600 000 voltas de PBKDF2: %.0f ms de CPU%n", pbk);

            int accounts = 30, convsPer = 4, msgsPer = 5;
            List<String[]> acc = new ArrayList<>();
            for (int i = 0; i < accounts; i++) acc.add(TestMain.quickAgent("carga" + i + "@exemplo.com", 100 + i));

            ExecutorService ex = Executors.newVirtualThreadPerTaskExecutor();
            Semaphore inflight = new Semaphore(64);
            List<Future<Long>> fs = new ArrayList<>();
            AtomicInteger bad = new AtomicInteger();
            long start = System.nanoTime();
            for (String[] ac : acc) for (int c = 0; c < convsPer; c++) for (int m = 0; m < msgsPer; m++) {
                final int cc = c, mm = m;
                fs.add(ex.submit(() -> {
                    inflight.acquire();
                    try {
                        long s = System.nanoTime();
                        TestMain.R r = TestMain.call("POST", "/api/chat", ac[0], Map.of("tenantId", ac[1], "conversationId", "c" + cc, "message", "Mensagem " + mm + " da conversa " + cc + "? Preciso de ajuda"));
                        if (r.status() != 200) bad.incrementAndGet();
                        return (System.nanoTime() - s) / 1_000_000;
                    } finally { inflight.release(); }
                }));
            }
            List<Long> lat = new ArrayList<>();
            for (Future<Long> f : fs) lat.add(f.get());
            double secs = (System.nanoTime() - start) / 1e9;
            Collections.sort(lat);
            System.out.printf("%d mensagens em %.1f s: %.0f msg/s, p50 %d ms, p95 %d ms, máx %d ms%n", lat.size(), secs, lat.size() / secs, lat.get(lat.size() / 2), lat.get((int) (lat.size() * 0.95)), lat.get(lat.size() - 1));
            check("todas as respostas 200", bad.get() == 0);
            int[] per = {0};
            app.db.read(() -> { for (Models.Conversation c : app.db.s().conversations.values()) { long cl = c.msgs.stream().filter(x -> x.w.equals("c")).count(); if (cl != msgsPer) per[0]++; } return null; });
            check("nenhuma mensagem perdida (cada conversa tem " + msgsPer + " do cliente)", per[0] == 0);
            check("uma conversa por (agente, conversa): " + accounts * convsPer, app.db.read(() -> app.db.s().conversations.size()) == accounts * convsPer);

            // rajada: 25 mensagens ao mesmo tempo na mesma conversa
            String[] b = acc.get(0);
            List<Future<Integer>> burst = new ArrayList<>();
            for (int i = 0; i < 25; i++) { final int n = i; burst.add(ex.submit(() -> TestMain.call("POST", "/api/chat", b[0], Map.of("tenantId", b[1], "conversationId", "rajada", "message", "rajada " + n + "?")).status())); }
            boolean allOk = true; for (Future<Integer> f : burst) allOk &= f.get() == 200;
            check("rajada: todas atendidas", allOk);
            check("rajada: 25 mensagens do cliente gravadas e respostas intercaladas sem erro", app.db.read(() -> app.db.s().conversations.values().stream().filter(c -> c.key.equals("teste:rajada") && c.owner.equals(TestMain.cpf(100))).findFirst().map(c -> c.msgs.stream().filter(x -> x.w.equals("c")).count() == 25 && c.msgs.stream().filter(x -> x.w.equals("s")).count() >= 25).orElse(false)));

            // disputa pelo mesmo horário
            String tok = (String) TestMain.call("POST", "/api/auth/register", null, TestMain.reg(TestMain.cpf(300), "disputa@exemplo.com", "senha1234")).o().get("token");
            String ag = (String) TestMain.call("POST", "/api/agents", tok, Map.of("name", "Sofia", "area", "agendamento", "prompt", "Atendemos todos os dias.", "closeHolidays", false, "slots", Map.of("days", List.of(0, 1, 2, 3, 4, 5, 6), "start", 8, "end", 17, "step", 30))).o().get("id");
            TestMain.call("POST", "/api/agents/" + ag + "/connect", tok, null);
            TestMain.call("GET", "/api/agents/" + ag + "/connection", tok, null);
            TestMain.call("POST", "/api/agents/" + ag + "/status", tok, Map.of("status", "active"));
            LocalDate day = LocalDate.now(ZoneId.of("America/Sao_Paulo")).plusDays(2);
            String dm = String.format("%02d/%02d", day.getDayOfMonth(), day.getMonthValue());
            List<Future<Integer>> race = new ArrayList<>();
            for (int i = 0; i < 20; i++) { final int n = i; race.add(ex.submit(() -> TestMain.call("POST", "/api/agents/" + ag + "/simulate-incoming", tok, Map.of("from", "551190000" + String.format("%04d", n), "name", "Cliente " + n, "text", "quero marcar " + dm + " às 10:00")).status())); }
            for (Future<Integer> f : race) f.get();
            long booked = app.db.read(() -> app.db.s().appts.values().stream().filter(x -> x.agentId.equals(ag) && x.status.equals("booked")).count());
            check("20 clientes disputam o mesmo horário: só 1 agenda (agendou " + booked + ")", booked == 1);
            ex.shutdown();
        } finally { app.stop(); }
        System.out.println(fail == 0 ? "carga: ok" : "carga: " + fail + " falhas");
        System.exit(fail == 0 ? 0 : 1);
    }
}
