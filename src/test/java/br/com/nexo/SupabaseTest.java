package br.com.nexo;

import com.sun.net.httpserver.HttpServer;

import java.net.URLDecoder;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static br.com.nexo.TestMain.*;

/**
 * Teste do armazenamento no Supabase contra um PostgREST FALSO que lê db/supabase/001_schema.sql e recusa o que o banco real recusaria
 * (coluna inexistente, NOT NULL, chave estrangeira, check, apikey errada). Não prova nada sobre o Supabase de verdade, mas pega erro de mapeamento.
 * Rodar: java -cp out:out-test br.com.nexo.SupabaseTest (na pasta backend)
 */
public class SupabaseTest {
    static final String KEY = "sb_secret_teste";

    record Col(String name, boolean notNull, boolean hasDefault, String refTable, String refCol, boolean cascade, List<String> allowed) {}
    static final Map<String, List<Col>> schema = new LinkedHashMap<>();

    static void parseSchema() throws Exception {
        String cur = null;
        List<String> lines = new ArrayList<>();
        try (var files = Files.list(Path.of("db/supabase"))) { for (Path f : files.filter(x -> x.toString().endsWith(".sql")).sorted().toList()) lines.addAll(Files.readAllLines(f)); }
        for (String raw : lines) {
            String line = raw.replaceAll("--.*$", "").strip();
            Matcher m = Pattern.compile("^create table if not exists public\\.(\\w+) \\($").matcher(line);
            if (m.find()) { cur = m.group(1); schema.put(cur, new ArrayList<>()); continue; }
            if (cur == null) continue;
            if (line.startsWith(");")) { cur = null; continue; }
            if (line.isEmpty() || line.startsWith("unique") || line.startsWith("primary key")) continue;
            Matcher c = Pattern.compile("^(\"?\\w+\"?)\\s+(\\w+)(.*?),?$").matcher(line);
            if (!c.find()) continue;
            String name = c.group(1).replace("\"", ""), rest = c.group(3);
            boolean pk = rest.contains("primary key");
            Matcher ref = Pattern.compile("references public\\.(\\w+) \\((\\w+)\\)( on delete cascade)?").matcher(rest);
            Matcher chk = Pattern.compile("check \\(\\w+ in \\(([^)]*)\\)\\)").matcher(rest);
            List<String> allowed = null;
            if (chk.find()) { allowed = new ArrayList<>(); for (String v : chk.group(1).split(",")) allowed.add(v.strip().replace("'", "")); }
            boolean hasRef = ref.find();
            schema.get(cur).add(new Col(name, pk || rest.contains("not null"), rest.contains(" default ") || rest.contains("generated"), hasRef ? ref.group(1) : null, hasRef ? ref.group(2) : null, hasRef && ref.group(3) != null, allowed));
        }
    }

    // ---- PostgREST falso
    static final Map<String, List<Map<String, Object>>> tables = new LinkedHashMap<>();
    static final AtomicInteger identity = new AtomicInteger(), failNext = new AtomicInteger();
    static final List<String> reqLog = new CopyOnWriteArrayList<>(), headerLog = new CopyOnWriteArrayList<>();
    static final Map<String, Integer> inserted = new HashMap<>();

    static synchronized void reply(com.sun.net.httpserver.HttpExchange ex, int code, String body) throws java.io.IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("content-type", "application/json");
        ex.sendResponseHeaders(code, b.length == 0 ? -1 : b.length); if (b.length > 0) ex.getResponseBody().write(b); ex.close();
    }
    static String err(String code, String msg) { return Json.write(Map.of("code", code, "message", msg)); }

    static Map<String, String> query(String raw) {
        Map<String, String> q = new LinkedHashMap<>();
        if (raw != null) for (String kv : raw.split("&")) { int i = kv.indexOf('='); if (i > 0) q.put(URLDecoder.decode(kv.substring(0, i), StandardCharsets.UTF_8), URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8)); }
        return q;
    }

    static boolean exists(String table, String col, Object v) { return tables.getOrDefault(table, List.of()).stream().anyMatch(r -> Objects.equals(String.valueOf(r.get(col)), String.valueOf(v))); }

    static void cascade(String table, String col, Set<String> values) {
        for (var e : schema.entrySet()) for (Col c : e.getValue()) {
            if (c.cascade() && c.refTable().equals(table) && c.refCol().equals(col)) {
                Set<String> gone = new HashSet<>();
                tables.get(e.getKey()).removeIf(r -> { boolean hit = values.contains(String.valueOf(r.get(c.name()))); if (hit) gone.add(String.valueOf(r.get("id"))); return hit; });
                if (!gone.isEmpty()) cascade(e.getKey(), "id", gone);
            }
        }
    }

    @SuppressWarnings("unchecked")
    static synchronized void handle(com.sun.net.httpserver.HttpExchange ex) throws java.io.IOException {
        String path = ex.getRequestURI().getPath(), method = ex.getRequestMethod();
        reqLog.add(method + " " + path);
        headerLog.add("apikey=" + ex.getRequestHeaders().getFirst("apikey") + "|auth=" + ex.getRequestHeaders().getFirst("Authorization"));
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        if (!KEY.equals(ex.getRequestHeaders().getFirst("apikey"))) { reply(ex, 401, err("401", "Invalid API key")); return; }
        if (failNext.get() > 0 && !method.equals("GET")) { failNext.decrementAndGet(); reply(ex, 503, err("503", "indisponível")); return; }
        String table = path.substring("/rest/v1/".length());
        if (!schema.containsKey(table)) { reply(ex, 404, err("PGRST205", "Could not find the table 'public." + table + "'")); return; }
        List<Col> cols = schema.get(table);
        Map<String, String> q = query(ex.getRequestURI().getRawQuery());
        List<Map<String, Object>> rows = tables.computeIfAbsent(table, k -> new ArrayList<>());
        switch (method) {
            case "GET" -> {
                List<Map<String, Object>> out = new ArrayList<>(rows);
                String[] order = q.getOrDefault("order", "id.asc").split(",");
                out.sort((a, b) -> { for (String o : order) { String c = o.substring(0, o.indexOf('.')); Object x = a.get(c), y = b.get(c); int r = x instanceof Number n1 && y instanceof Number n2 ? Double.compare(n1.doubleValue(), n2.doubleValue()) : String.valueOf(x).compareTo(String.valueOf(y)); if (r != 0) return r; } return 0; });
                int limit = Integer.parseInt(q.getOrDefault("limit", "1000")), off = Integer.parseInt(q.getOrDefault("offset", "0"));
                reply(ex, 200, Json.write(out.subList(Math.min(off, out.size()), Math.min(out.size(), off + limit))));
            }
            case "POST" -> {
                List<Object> in = (List<Object>) Json.parse(body);
                List<Map<String, Object>> staged = new ArrayList<>();
                for (Object o : in) {
                    Map<String, Object> r = new LinkedHashMap<>((Map<String, Object>) o);
                    for (String k : r.keySet()) if (cols.stream().noneMatch(c -> c.name().equals(k))) { reply(ex, 400, err("PGRST204", "Could not find the '" + k + "' column of '" + table + "' in the schema cache")); return; }
                    for (Col c : cols) {
                        Object v = r.get(c.name());
                        if (v == null && c.notNull() && !c.hasDefault()) { reply(ex, 400, err("23502", "null value in column \"" + c.name() + "\" of relation \"" + table + "\" violates not-null constraint")); return; }
                        if (v == null && c.notNull() && c.hasDefault() && r.containsKey(c.name())) { reply(ex, 400, err("23502", "null value in column \"" + c.name() + "\" violates not-null constraint")); return; }
                        if (v != null && c.refTable() != null && !exists(c.refTable(), c.refCol(), v) && staged.stream().noneMatch(s -> false)) { reply(ex, 409, err("23503", "violates foreign key constraint: " + table + "." + c.name() + " -> " + c.refTable())); return; }
                        if (v != null && c.allowed() != null && !c.allowed().contains(String.valueOf(v))) { reply(ex, 400, err("23514", "violates check constraint on " + c.name() + ": " + v)); return; }
                    }
                    if (cols.stream().anyMatch(c -> c.name().equals("id") && c.hasDefault() && c.notNull() && c.name().equals("id") && !r.containsKey("id")) && (table.equals("messages") || table.equals("events"))) r.put("id", (long) identity.incrementAndGet());
                    staged.add(r);
                }
                String conflict = q.get("on_conflict");
                for (Map<String, Object> r : staged) {
                    if (conflict != null) { rows.removeIf(x -> Objects.equals(String.valueOf(x.get(conflict)), String.valueOf(r.get(conflict)))); }
                    else if (cols.stream().anyMatch(c -> c.name().equals("id") && !c.hasDefault()) && exists(table, "id", r.get("id"))) { reply(ex, 409, err("23505", "duplicate key")); return; }
                    rows.add(r);
                }
                inserted.merge(table, staged.size(), Integer::sum);
                reply(ex, 201, "");
            }
            case "DELETE" -> {
                String col = q.keySet().stream().filter(k -> q.get(k).startsWith("in.(")).findFirst().orElse(null);
                if (col == null) { reply(ex, 400, err("400", "filtro obrigatório")); return; }
                Set<String> vals = new HashSet<>();
                Matcher m = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(q.get(col));
                while (m.find()) vals.add(m.group(1).replace("\\\"", "\"").replace("\\\\", "\\"));
                Set<String> ids = new HashSet<>();
                rows.removeIf(r -> { boolean hit = vals.contains(String.valueOf(r.get(col))); if (hit) ids.add(String.valueOf(r.get(col))); return hit; });
                cascade(table, col, ids);
                reply(ex, 204, "");
            }
            default -> reply(ex, 405, err("405", "método"));
        }
    }

    static List<Map<String, Object>> rows(String t) { synchronized (SupabaseTest.class) { return new ArrayList<>(tables.getOrDefault(t, List.of())); } }
    static App start(String url, String key, String file) throws Exception {
        List<String> kv = new ArrayList<>(List.of("PORT", "0", "DATA_FILE", file == null ? ":memory:" : file, "JWT_SECRET", "segredo-de-teste-com-mais-de-32-caracteres", "PBKDF2_ITERATIONS", "1000",
            "WA_SIM_OPEN_SECONDS", "0", "DISABLE_SCHEDULER", "true", "PUBLIC_URL", "http://localhost", "SUPABASE_URL", url, "SUPABASE_SERVICE_KEY", key));
        App app = new App(new Config(envOf(kv.toArray(new String[0]))));
        base = "http://localhost:" + app.start();
        return app;
    }
    static void sync(App app) { app.db.tx(() -> { }); app.db.flush(); }

    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        parseSchema();
        System.out.println("esquema e mapeamento");
        for (var t : SupabaseStore.TABLES) {
            Set<String> sql = new HashSet<>(); schema.get(t.name()).forEach(c -> sql.add(c.name()));
            eq("colunas de " + t.name() + " iguais ao SQL", new HashSet<>(t.cols()), sql);
        }
        Set<String> mc = new HashSet<>(); schema.get("messages").forEach(c -> mc.add(c.name())); mc.remove("id");
        eq("colunas de messages", new HashSet<>(SupabaseStore.MSG_COLS), mc);
        Set<String> ec = new HashSet<>(); schema.get("events").forEach(c -> ec.add(c.name())); ec.remove("id");
        eq("colunas de events", new HashSet<>(SupabaseStore.EVENT_COLS), ec);
        eq("snake", SupabaseStore.snake("awaitingHuman"), "awaiting_human");
        eq("camel", SupabaseStore.camel("hook_last_at"), "hookLastAt");

        HttpServer pg = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        pg.createContext("/rest/v1/", ex -> { try { handle(ex); } catch (Throwable e) { e.printStackTrace(); reply(ex, 500, err("500", String.valueOf(e))); } });
        pg.start();
        String url = "http://127.0.0.1:" + pg.getAddress().getPort() + "/rest/v1/";    // com /rest/v1/ no fim, como o usuário colou

        System.out.println("falhas de configuração aparecem na partida");
        try { start(url, "chave-errada", null); check("chave errada derruba a partida", false); }
        catch (IllegalStateException e) { check("chave errada diz o que fazer", e.getMessage().contains("SUPABASE_SERVICE_KEY")); }
        Map<String, List<Col>> saved = new LinkedHashMap<>(schema); schema.remove("sessions");
        try { start(url, KEY, null); check("tabela ausente derruba a partida", false); }
        catch (IllegalStateException e) { check("tabela ausente manda rodar o SQL", e.getMessage().contains("001_schema.sql")); }
        schema.putAll(saved);
        eq("URL com /rest/v1/ é normalizada", new Config(Map.of("SUPABASE_URL", "https://x.supabase.co/rest/v1/", "SUPABASE_SERVICE_KEY", "k")).supabaseUrl(), "https://x.supabase.co");

        System.out.println("gravar no Supabase");
        App app = start(url, KEY, null);
        List<String> problems = new CopyOnWriteArrayList<>();
        app.db.onError = problems::add;
        String doc = cpf(31);
        String tok = (String) call("POST", "/api/auth/register", null, reg(doc, "supa@exemplo.com", "senha1234")).o().get("token");
        String ag = MeetTest.agendaAgent(tok, Map.of("role", "Consultora de atendimento"));
        String r1 = MeetTest.chat(tok, ag, "c1", "quero marcar amanhã às 10:00");
        check("IA agendou", r1.toLowerCase().contains("agendado") || r1.contains("10:00"));
        MeetTest.chat(tok, ag, "c1", "obrigado");
        sync(app);
        eq("sem erros de gravação", problems, List.of());
        eq("usuário gravado", rows("users").size(), 1);
        Map<String, Object> u = rows("users").get(0);
        eq("e-mail", u.get("email"), "supa@exemplo.com");
        check("senha só como hash", String.valueOf(u.get("hash")).startsWith("pbkdf2$") && !Json.write(u).contains("senha1234"));
        check("birth_date mapeado", "1990-05-10".equals(u.get("birth_date")));
        Map<String, Object> a = rows("agents").get(0);
        eq("função do agente", a.get("role"), "Consultora de atendimento");
        check("slots como objeto jsonb", a.get("slots") instanceof Map<?, ?>);
        check("meetings como objeto jsonb", a.get("meetings") instanceof Map<?, ?>);
        eq("conversa", rows("conversations").size(), 1);
        int msgs = rows("messages").size();
        check("mensagens gravadas (cliente e agente)", msgs >= 4);
        eq("agendamento", rows("appts").size(), 1);
        check("start_at em ms", rows("appts").get(0).get("start_at") instanceof Number n && n.longValue() > System.currentTimeMillis());
        check("sessão", rows("sessions").size() == 1);
        check("eventos e avisos", rows("events").size() >= 1 && rows("notifications").size() >= 1);
        check("chave nova vai só em apikey", headerLog.stream().allMatch(h -> h.contains("auth=null")));

        System.out.println("só o que mudou é enviado");
        int before = inserted.getOrDefault("messages", 0), reqs = reqLog.size();
        sync(app);
        eq("nada mudou: nenhum pedido", reqLog.size(), reqs);
        MeetTest.chat(tok, ag, "c1", "tudo certo, até lá");
        sync(app);
        int newMsgs = inserted.getOrDefault("messages", 0) - before;
        check("só mensagens novas foram inseridas", newMsgs >= 2 && newMsgs <= 4);
        eq("sem duplicar mensagens", rows("messages").size(), msgs + newMsgs);

        System.out.println("falha do Supabase não perde dado");
        failNext.set(1);
        eq("renomear agente", call("PUT", "/api/agents/" + ag, tok, Map.of("name", "Sofia Nova")).status(), 200);
        app.db.flush();
        eq("falhou: banco ainda tem o nome antigo", rows("agents").get(0).get("name"), "Sofia");
        check("alerta emitido", problems.stream().anyMatch(p -> p.contains("indisponível")));
        check("fica de fora do ar para o /health/ready só depois de várias falhas", app.db.writable());
        Thread.sleep(2300);
        app.db.flush();
        eq("tentou de novo e gravou", rows("agents").get(0).get("name"), "Sofia Nova");

        System.out.println("reiniciar carrega tudo de volta");
        int convBefore = rows("conversations").size(), msgsBefore = rows("messages").size();
        String convId = (String) rows("conversations").get(0).get("id");
        List<Object> mBefore = (List<Object>) ((Map<String, Object>) call("GET", "/api/conversations/" + convId, tok, null).o()).get("msgs");
        app.stop();
        App app2 = start(url, KEY, null);
        List<String> problems2 = new CopyOnWriteArrayList<>(); app2.db.onError = problems2::add;
        String tok2 = login(doc, "senha1234");
        check("login depois de reiniciar", tok2 != null);
        List<Object> agents = call("GET", "/api/agents", tok2, null).l();
        eq("agente voltou com o novo nome", ((Map<String, Object>) agents.get(0)).get("name"), "Sofia Nova");
        eq("e a função", ((Map<String, Object>) ((Map<String, Object>) agents.get(0)).get("settings")).get("role"), "Consultora de atendimento");
        List<Object> mAfter = (List<Object>) call("GET", "/api/conversations/" + convId, tok2, null).o().get("msgs");
        eq("mensagens na mesma ordem", Json.write(mAfter), Json.write(mBefore));
        eq("agenda voltou", ((List<Object>) call("GET", "/api/appointments", tok2, null).o().get("items")).size(), 1);
        int reqs2 = reqLog.size();
        sync(app2);
        check("reiniciar não reenvia nem duplica (no máximo ajustes de ordem de chaves)", rows("messages").size() == msgsBefore && rows("conversations").size() == convBefore);
        MeetTest.chat(tok2, ag, "c1", "mais uma dúvida");
        sync(app2);
        check("conversa segue e acrescenta", rows("messages").size() >= msgsBefore + 2);
        eq("sem erros depois de reiniciar", problems2, List.of());

        System.out.println("coluna nova ainda não migrada não perde a empresa");
        List<Col> pc = schema.get("prospects"); schema.put("prospects", new ArrayList<>(pc.stream().filter(c -> !c.name().equals("fit")).toList()));
        app2.db.tx(() -> { Models.Prospect p = new Models.Prospect(); p.id = "pr-x"; p.owner = doc; p.name = "Academia X"; p.fit = new Models.Fit(); p.fit.match = "sim"; app2.db.s().prospects.put(p.id, p); });
        sync(app2);
        eq("empresa gravada sem a coluna", rows("prospects").size(), 1);
        check("manda rodar a migração, uma vez", problems2.size() == 1 && problems2.get(0).contains("004_radar_pedido.sql"));
        problems2.clear(); schema.put("prospects", pc);

        System.out.println("apagar a conta apaga tudo em cascata");
        eq("apagar conta", call("DELETE", "/api/auth/account", tok2, Map.of("password", "senha1234")).status(), 204);
        sync(app2);
        check("nada da conta sobrou", rows("users").isEmpty() && rows("agents").isEmpty() && rows("conversations").isEmpty() && rows("messages").isEmpty() && rows("appts").isEmpty() && rows("sessions").isEmpty());
        eq("sem erros ao apagar", problems2, List.of());
        app2.stop();

        System.out.println("importar do arquivo JSON quando o Supabase está vazio");
        for (var l : tables.values()) l.clear();
        Path f = Files.createTempFile("nexo-import", ".json"); Files.delete(f);
        App old = new App(new Config(envOf("PORT", "0", "DATA_FILE", f.toString(), "JWT_SECRET", "segredo-de-teste-com-mais-de-32-caracteres", "PBKDF2_ITERATIONS", "1000", "WA_SIM_OPEN_SECONDS", "0", "DISABLE_SCHEDULER", "true")));
        base = "http://localhost:" + old.start();
        String d3 = cpf(32);
        String t3 = (String) call("POST", "/api/auth/register", null, reg(d3, "antigo@exemplo.com", "senha1234")).o().get("token");
        MeetTest.agendaAgent(t3, Map.of());
        old.stop();
        check("arquivo antigo existe", Files.exists(f));
        App imp = start(url, KEY, f.toString());
        List<String> pr3 = new CopyOnWriteArrayList<>(); imp.db.onError = pr3::add;
        sync(imp);
        eq("conta importada para o Supabase", rows("users").size(), 1);
        eq("agente importado", rows("agents").size(), 1);
        eq("sem erros na importação", pr3, List.of());
        eq("login com a senha antiga", call("POST", "/api/auth/login", null, Map.of("document", d3, "password", "senha1234")).status(), 200);
        imp.stop(); pg.stop(0); Files.deleteIfExists(f);

        System.out.println(TestMain.pass + " ok, " + TestMain.fail + " falhas");
        System.exit(TestMain.fail == 0 ? 0 : 1);
    }
}
