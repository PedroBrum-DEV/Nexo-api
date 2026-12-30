package br.com.nexo;

import br.com.nexo.Db.State;
import br.com.nexo.Models.*;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.function.Consumer;

/**
 * Guarda o estado no Supabase (PostgreSQL) pela API REST (PostgREST), sem biblioteca externa.
 * O estado continua em memória (rápido, e o resto do código não muda); aqui só carregamos tudo ao iniciar e
 * enviamos o que mudou: a cada rodada compara cada linha com a última versão enviada e manda só as diferentes (upsert),
 * as mensagens novas (insert) e as apagadas (delete). Esquema: db/supabase/001_schema.sql.
 * Uma instância só: a memória é a fonte da verdade, o Supabase é o armazenamento durável.
 */
public final class SupabaseStore {
    record Table(String name, String pk, List<String> cols, String order, boolean optional) {}
    private static Table t(String name, String pk, String cols, String order) { return new Table(name, pk, List.of(cols.split(",")), order, false); }
    /** Tabela nova (db/supabase/002_radar.sql): se ainda não existe, o servidor sobe assim mesmo e avisa; os dados dela ficam só na memória. */
    private static Table opt(String name, String pk, String cols, String order) { return new Table(name, pk, List.of(cols.split(",")), order, true); }

    /** Ordem segura para chaves estrangeiras: pais antes dos filhos. As colunas conferem com 001_schema.sql (o teste confere). */
    static final List<Table> TABLES = List.of(
        t("users", "document", "document,type,name,email,company,birth_date,hash,created_at,failed_logins,locked_until,avatar,onboarding,notify,push_tokens,ics_token,hook_url,hook_secret,hook_last,hook_last_at,usage,plan,plan_since,plan_history,plan_alerts", "document.asc"),
        t("sessions", "id", "id,document,device,created_at,last_seen,expires_at", "id.asc"),
        t("resets", "document", "document,salt,code_hash,token_hash,expires,tries", "document.asc"),
        t("agents", "id", "id,owner,name,role,company,area,prompt,contact,status,connection,phone,instance,webhook_secret,slots,close_holidays,exceptions,reminders,meetings,ignore_numbers,created_at,updated_at,connecting_at", "id.asc"),
        t("versions", "id", "id,agent_id,owner,text,note,at", "id.asc"),
        t("conversations", "id", "id,key,agent_id,owner,contact,name,channel,outcome,started_at,updated_at,handoff,awaiting_human", "id.asc"),
        t("requests", "id", "id,owner,agent_id,conv,kind,title,text,status,key,n,created_at,updated_at", "id.asc"),
        t("appts", "id", "id,owner,agent_id,conv,name,service,status,start_at,created_at,reminded_at,confirm,kind,meet_url,event_id,topic,email,phone,dur_min", "id.asc"),
        t("leads", "id", "id,owner,agent_id,conv,name,interest,temperature,notes,at", "id.asc"),
        t("docs", "id", "id,owner,agent_id,conv,title,content,at", "id.asc"),
        t("notifications", "id", "id,owner,type,title,text,ref,at,read", "at.asc,id.asc"),
        t("wa_seen", "id", "id,at", "at.asc,id.asc"),
        opt("radar", "owner", "owner,config,searches,opt_outs,sent_log", "owner.asc"),
        opt("radar_usage", "key", "key,n", "key.asc"),
        opt("prospects", "id", "id,owner,search_id,place_id,name,nicho,cidade,bairro,address,phone,whatsapp,website,maps_url,primary_type,hours,rating,reviews,in_bairro,site_status,site_score,site_issues,photos,photos_at,summary,headline,subheadline,about,logo,color,instagram,facebook,email,services,highlights,researched_at,slug,message,status,agent_id,conv_id,notes,error,created_at,updated_at,sent_at,replied_at,deal,fit", "id.asc"),
        opt("iris_chats", "id", "id,owner,prospect_id,msgs,updated_at", "id.asc"),
        opt("iris_docs", "id", "id,owner,prospect_id,source_id,title,kind,content,file,changes,at,updated_at", "id.asc"),
        opt("meetings", "id", "id,owner,prospect_id,title,place,notes,status,start_at,dur_min,created_at,updated_at", "id.asc"),
        opt("google_links", "owner", "owner,email,token,broken,at", "owner.asc"));
    /** Colunas de migrações novas: se ainda não existem no projeto, a linha é gravada sem elas (e o aviso sai uma vez). */
    private static final Map<String, String> NEW_COLS = Map.of("prospects.fit", "004_radar_pedido.sql");
    private final Set<String> dropped = Collections.synchronizedSet(new HashSet<>());
    /** Tabelas opcionais que não existem no projeto (falta rodar a migração). */
    final Set<String> missing = Collections.synchronizedSet(new HashSet<>());
    static final List<String> MSG_COLS = List.of("conv_id", "at", "who", "text", "note");
    static final List<String> EVENT_COLS = List.of("type", "owner", "agent_id", "service", "at", "when");

    private static final int PAGE = 1000, CHUNK = 200, DEL_CHUNK = 100;

    /** Operação pendente. commit atualiza o "último enviado" depois que o servidor confirmou. */
    private record Op(String table, String kind, List<Map<String, Object>> rows, String col, List<String> keys, Runnable commit) {}
    public static final class Plan { final List<Op> ops = new ArrayList<>(); public boolean empty() { return ops.isEmpty(); } }
    private static final class Transient extends Exception { Transient(String m) { super(m); } }

    private final String base, key;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
    private final Map<String, Map<String, String>> snaps = new HashMap<>();   // tabela -> chave -> assinatura da linha enviada
    private final Map<String, List<String>> msgSnap = new HashMap<>();        // conversa -> assinaturas das mensagens enviadas
    private final Set<Object> evSynced = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<String, Long> seenAt = new HashMap<>();
    private volatile int failStreak;
    private volatile long retryAt;
    public volatile Consumer<String> onError = m -> System.err.println(m);

    public SupabaseStore(Config cfg) {
        this.base = cfg.supabaseUrl() + "/rest/v1";
        this.key = cfg.supabaseKey();
    }

    public boolean healthy() { return failStreak < 5; }
    public boolean backingOff() { return System.currentTimeMillis() < retryAt; }

    // ------------------------------------------------------------------ HTTP
    private HttpResponse<String> send(String method, String path, String body, String prefer) throws IOException, InterruptedException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(30)).header("apikey", key)
            .header("Content-Type", "application/json").header("Accept", "application/json");
        if (key.startsWith("eyJ")) b.header("Authorization", "Bearer " + key);     // chave legada (JWT); a nova (sb_secret_) vai só em apikey
        if (prefer != null) b.header("Prefer", prefer);
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
    private static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20"); }
    private static String quote(String v) { return "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""; }
    private static boolean isTransient(int code) { return code >= 500 || code == 401 || code == 403 || code == 404 || code == 408 || code == 429; }

    // ------------------------------------------------------------------ nomes
    static String snake(String s) { StringBuilder b = new StringBuilder(); for (char c : s.toCharArray()) { if (Character.isUpperCase(c)) b.append('_').append(Character.toLowerCase(c)); else b.append(c); } return b.toString(); }
    static String camel(String s) { StringBuilder b = new StringBuilder(); boolean up = false; for (char c : s.toCharArray()) { if (c == '_') up = true; else { b.append(up ? Character.toUpperCase(c) : c); up = false; } } return b.toString(); }

    // ------------------------------------------------------------------ objeto <-> linha
    @SuppressWarnings("unchecked")
    private static Map<String, Object> row(Table t, Object o) {
        Map<String, Object> tree = (Map<String, Object>) Json.tree(o), snake = new LinkedHashMap<>();
        for (var e : tree.entrySet()) snake.put(snake(e.getKey()), e.getValue());
        if (t.name().equals("appts")) snake.put("start_at", snake.remove("start"));
        Map<String, Object> out = new LinkedHashMap<>();
        for (String c : t.cols()) out.put(c, snake.get(c));        // coluna ausente = null
        return out;
    }
    private static Map<String, Object> msgRow(String convId, Msg m) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("conv_id", convId); r.put("at", m.at); r.put("who", m.w); r.put("text", m.text); r.put("note", m.note);
        return r;
    }
    private static Map<String, Object> eventRow(Event e) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("type", e.type); r.put("owner", e.owner); r.put("agent_id", e.agentId); r.put("service", e.service); r.put("at", e.at); r.put("when", e.when);
        return r;
    }
    private static String msgSig(Msg m) { return m.at + "|" + m.w + "|" + (m.text == null ? 0 : m.text.hashCode()) + "|" + (m.note == null ? "" : m.note.toString()); }

    private static Collection<?> items(String table, State s) {
        return switch (table) {
            case "users" -> s.users.values(); case "sessions" -> s.sessions.values(); case "resets" -> s.resets.values();
            case "agents" -> s.agents.values(); case "versions" -> s.versions.values(); case "conversations" -> s.conversations.values();
            case "requests" -> s.requests.values(); case "appts" -> s.appts.values(); case "leads" -> s.leads.values(); case "docs" -> s.docs.values();
            case "notifications" -> s.notifications; case "wa_seen" -> s.seen;
            case "radar" -> s.radar.values(); case "prospects" -> s.prospects.values(); case "radar_usage" -> s.googleUsage.values();
            case "iris_chats" -> s.irisChats.values(); case "iris_docs" -> s.irisDocs.values(); case "meetings" -> s.meetings.values(); case "google_links" -> s.googleLinks.values();
            default -> throw new IllegalArgumentException(table);
        };
    }
    private static String docSig(IrisDoc d) { return d.updatedAt + "|" + d.title + "|" + d.changes.size(); }
    private Map<String, Object> rowOf(Table t, Object o) {
        if (t.name().equals("wa_seen")) { Map<String, Object> r = new LinkedHashMap<>(); r.put("id", o); r.put("at", seenAt.computeIfAbsent((String) o, k -> System.currentTimeMillis())); return r; }
        return row(t, o);
    }

    // ------------------------------------------------------------------ carregar
    private List<Map<String, Object>> fetchAll(String table, String order) {
        List<Map<String, Object>> all = new ArrayList<>();
        try {
            for (int off = 0; ; off += PAGE) {
                HttpResponse<String> r = send("GET", "/" + table + "?select=*&order=" + order + "&limit=" + PAGE + "&offset=" + off, null, null);
                if (r.statusCode() >= 300) {
                    String hint = r.statusCode() == 404 ? " (a tabela não existe: rode db/supabase/001_schema.sql no SQL Editor)" : r.statusCode() == 401 || r.statusCode() == 403 ? " (confira SUPABASE_SERVICE_KEY: use a chave secreta/service_role)" : "";
                    throw new IllegalStateException("Supabase respondeu " + r.statusCode() + " ao ler " + table + hint + ": " + r.body());
                }
                @SuppressWarnings("unchecked") List<Map<String, Object>> page = (List<Map<String, Object>>) Json.parse(r.body());
                all.addAll(page);
                if (page.size() < PAGE) return all;
            }
        } catch (IOException e) { throw new IllegalStateException("Não consegui falar com o Supabase: " + e.getMessage(), e);
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException("interrompido"); }
    }

    private static <T> T entity(Table t, Map<String, Object> row, Class<T> cls) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (var e : row.entrySet()) if (e.getValue() != null) m.put(camel(e.getKey()), e.getValue());
        if (t.name().equals("appts")) m.put("start", m.remove("startAt"));
        return Json.convert(m, cls);
    }

    /** Lê tudo do Supabase e já lembra o que está lá (para só enviar diferenças depois). */
    public State load() {
        State s = new State();
        for (Table t : TABLES) {
            List<Map<String, Object>> rows;
            try { rows = fetchAll(t.name(), t.order()); }
            catch (IllegalStateException e) {
                if (!t.optional() || !e.getMessage().contains(" 404 ")) throw e;
                missing.add(t.name());
                onError.accept("[banco] a tabela " + t.name() + " não existe no Supabase: rode db/supabase/" + (t.name().startsWith("iris") || t.name().equals("meetings") ? "005_iris_agenda.sql" : t.name().equals("google_links") ? "006_google_agenda.sql" : "002_radar.sql") + ". Até lá, esses dados ficam só na memória e somem ao reiniciar.");
                continue;
            }
            switch (t.name()) {
                case "users" -> rows.forEach(r -> { User u = entity(t, r, User.class); s.users.put(u.document, u); });
                case "sessions" -> rows.forEach(r -> { Session x = entity(t, r, Session.class); s.sessions.put(x.id, x); });
                case "resets" -> rows.forEach(r -> { Reset x = entity(t, r, Reset.class); s.resets.put(x.document, x); });
                case "agents" -> rows.forEach(r -> { Agent x = entity(t, r, Agent.class); s.agents.put(x.id, x); });
                case "versions" -> rows.forEach(r -> { Version x = entity(t, r, Version.class); s.versions.put(x.id, x); });
                case "conversations" -> rows.forEach(r -> { Conversation x = entity(t, r, Conversation.class); s.conversations.put(x.id, x); });
                case "requests" -> rows.forEach(r -> { Req x = entity(t, r, Req.class); s.requests.put(x.id, x); });
                case "appts" -> rows.forEach(r -> { Appt x = entity(t, r, Appt.class); s.appts.put(x.id, x); });
                case "leads" -> rows.forEach(r -> { Lead x = entity(t, r, Lead.class); s.leads.put(x.id, x); });
                case "docs" -> rows.forEach(r -> { Doc x = entity(t, r, Doc.class); s.docs.put(x.id, x); });
                case "notifications" -> rows.forEach(r -> s.notifications.add(entity(t, r, Notif.class)));
                case "wa_seen" -> rows.forEach(r -> { String id = (String) r.get("id"); s.seen.add(id); seenAt.put(id, ((Number) r.get("at")).longValue()); });
                case "radar" -> rows.forEach(r -> { RadarState x = entity(t, r, RadarState.class); s.radar.put(x.owner, x); });
                case "prospects" -> rows.forEach(r -> { Prospect x = entity(t, r, Prospect.class); s.prospects.put(x.id, x); });
                case "iris_chats" -> rows.forEach(r -> { IrisChat x = entity(t, r, IrisChat.class); s.irisChats.put(x.id, x); });
                case "iris_docs" -> rows.forEach(r -> { IrisDoc x = entity(t, r, IrisDoc.class); s.irisDocs.put(x.id, x); });
                case "meetings" -> rows.forEach(r -> { Meeting x = entity(t, r, Meeting.class); s.meetings.put(x.id, x); });
                case "google_links" -> rows.forEach(r -> { GoogleLink x = entity(t, r, GoogleLink.class); s.googleLinks.put(x.owner, x); });
                case "radar_usage" -> rows.forEach(r -> { UsageRow x = entity(t, r, UsageRow.class); s.googleUsage.put(x.key, x); });
                default -> { }
            }
        }
        for (Map<String, Object> r : fetchAll("messages", "id.asc")) {
            Conversation c = s.conversations.get((String) r.get("conv_id"));
            if (c == null) continue;
            Msg m = new Msg(((Number) r.get("at")).longValue(), (String) r.get("who"), (String) r.get("text"));
            if (r.get("note") instanceof List<?> l) m.note = l.stream().map(String::valueOf).toList();
            c.msgs.add(m);
        }
        List<Map<String, Object>> ev = fetchAll("events", "id.asc");
        for (Map<String, Object> r : ev.subList(Math.max(0, ev.size() - 20_000), ev.size())) { Event e = Json.convert(stripNulls(r, "id"), Event.class); e.agentId = (String) r.get("agent_id"); s.events.add(e); evSynced.add(e); }
        snaps.clear(); msgSnap.clear();
        for (Table t : TABLES) {
            if (missing.contains(t.name())) continue;
            Map<String, String> snap = snaps.computeIfAbsent(t.name(), k -> new HashMap<>());
            for (Object o : items(t.name(), s)) { if (o instanceof IrisDoc d) { snap.put(d.id, docSig(d)); continue; } Map<String, Object> r = rowOf(t, o); snap.put(String.valueOf(r.get(t.pk())), Json.write(r)); }
        }
        for (Conversation c : s.conversations.values()) msgSnap.put(c.id, c.msgs.stream().map(SupabaseStore::msgSig).toList());
        return s;
    }
    private static Map<String, Object> stripNulls(Map<String, Object> r, String... drop) {
        Map<String, Object> m = new LinkedHashMap<>(); Set<String> d = Set.of(drop);
        for (var e : r.entrySet()) if (e.getValue() != null && !d.contains(e.getKey())) m.put(camel(e.getKey()), e.getValue());
        return m;
    }

    // ------------------------------------------------------------------ planejar (chamar sob o trinco do Db)
    public Plan plan(State s) {
        Plan p = new Plan();
        List<Op> deletes = new ArrayList<>();
        for (Table t : TABLES) {
            if (missing.contains(t.name())) continue;
            Map<String, String> snap = snaps.computeIfAbsent(t.name(), k -> new HashMap<>());
            List<Map<String, Object>> up = new ArrayList<>(); Map<String, String> fresh = new LinkedHashMap<>(); Set<String> present = new HashSet<>();
            for (Object o : items(t.name(), s)) {
                // documento pode ter um Word de megabytes: só o texto muda junto com updated_at, então a data basta como assinatura
                if (o instanceof IrisDoc d && docSig(d).equals(snap.get(d.id))) { present.add(d.id); continue; }
                Map<String, Object> r = rowOf(t, o);
                String pk = String.valueOf(r.get(t.pk())), sig = o instanceof IrisDoc d ? docSig(d) : Json.write(r);
                present.add(pk);
                if (!sig.equals(snap.get(pk))) { up.add(r); fresh.put(pk, sig); }
            }
            List<String> gone = snap.keySet().stream().filter(k -> !present.contains(k)).toList();
            if (!up.isEmpty()) p.ops.add(new Op(t.name(), "upsert", up, t.pk(), null, () -> snap.putAll(fresh)));
            if (!gone.isEmpty()) deletes.add(0, new Op(t.name(), "delete", null, t.pk(), gone, () -> { gone.forEach(snap::remove); if (t.name().equals("wa_seen")) gone.forEach(seenAt::remove); }));
            if (t.name().equals("conversations")) messages(s, p);
        }
        events(s, p);
        p.ops.addAll(deletes);
        return p;
    }

    private void messages(State s, Plan p) {
        for (Conversation c : s.conversations.values()) {
            List<String> now = c.msgs.stream().map(SupabaseStore::msgSig).toList(), before = msgSnap.get(c.id);
            if (now.equals(before)) continue;
            boolean append = before != null && now.size() >= before.size() && now.subList(0, before.size()).equals(before);
            int from = append ? before.size() : 0;
            if (!append && before != null) p.ops.add(new Op("messages", "deleteWhere", null, "conv_id", List.of(c.id), () -> { }));
            List<Map<String, Object>> rows = new ArrayList<>();
            for (Msg m : c.msgs.subList(from, c.msgs.size())) rows.add(msgRow(c.id, m));
            String id = c.id;
            if (rows.isEmpty()) { p.ops.add(new Op("messages", "noop", null, null, null, () -> msgSnap.put(id, now))); continue; }
            p.ops.add(new Op("messages", "insert", rows, null, null, () -> msgSnap.put(id, now)));
        }
        msgSnap.keySet().removeIf(id -> !s.conversations.containsKey(id));
    }

    private void events(State s, Plan p) {
        List<Event> fresh = new ArrayList<>();
        for (Event e : s.events) if (!evSynced.contains(e)) fresh.add(e);
        Set<Object> current = Collections.newSetFromMap(new IdentityHashMap<>()); current.addAll(s.events);
        if (fresh.isEmpty()) { evSynced.retainAll(current); return; }
        List<Map<String, Object>> rows = new ArrayList<>(); fresh.forEach(e -> rows.add(eventRow(e)));
        p.ops.add(new Op("events", "insert", rows, null, null, () -> { evSynced.addAll(fresh); evSynced.retainAll(current); }));
    }

    // ------------------------------------------------------------------ enviar
    /** Envia o plano. Falha de rede ou do servidor: devolve false e tenta de novo depois (nada é marcado como enviado). */
    public boolean apply(Plan plan) {
        try {
            for (Op op : plan.ops) { run(op); op.commit().run(); }
            failStreak = 0; retryAt = 0;
            return true;
        } catch (Transient e) {
            failStreak++;
            retryAt = System.currentTimeMillis() + Math.min(60_000L, 1000L << Math.min(failStreak, 6));
            onError.accept("[banco] Supabase indisponível (" + failStreak + "ª tentativa): " + e.getMessage());
            return false;
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
    }

    private void run(Op op) throws Transient, InterruptedException {
        switch (op.kind()) {
            case "upsert", "insert" -> {
                for (int i = 0; i < op.rows().size(); i += CHUNK) {
                    List<Map<String, Object>> chunk = op.rows().subList(i, Math.min(op.rows().size(), i + CHUNK));
                    if (post(op, chunk)) continue;
                    for (Map<String, Object> r : chunk) {            // lote recusado por dado ruim: separa a linha problemática
                        if (!post(op, List.of(r))) onError.accept("[banco] linha recusada pelo Supabase e descartada: " + op.table() + " " + (op.col() != null ? r.get(op.col()) : r.get("conv_id")));
                    }
                }
            }
            case "delete", "deleteWhere" -> {
                for (int i = 0; i < op.keys().size(); i += DEL_CHUNK) {
                    List<String> ks = op.keys().subList(i, Math.min(op.keys().size(), i + DEL_CHUNK));
                    StringBuilder in = new StringBuilder();
                    for (String k : ks) in.append(in.length() == 0 ? "" : ",").append(quote(k));
                    try {
                        HttpResponse<String> r = send("DELETE", "/" + op.table() + "?" + op.col() + "=in.(" + enc(in.toString()) + ")", null, "return=minimal");
                        if (isTransient(r.statusCode())) throw new Transient("DELETE " + op.table() + " → " + r.statusCode() + " " + r.body());
                    } catch (IOException e) { throw new Transient(e.getMessage()); }
                }
            }
            default -> { }
        }
    }

    private static List<Map<String, Object>> without(List<Map<String, Object>> rows, String col) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) { Map<String, Object> x = new LinkedHashMap<>(r); x.remove(col); out.add(x); }
        return out;
    }

    /** true = gravou; false = o servidor recusou (400/409/422); lança Transient se for problema de rede/servidor/chave. */
    private boolean post(Op op, List<Map<String, Object>> rows) throws Transient, InterruptedException {
        boolean upsert = op.kind().equals("upsert");
        for (String c : dropped) if (c.startsWith(op.table() + ".")) rows = without(rows, c.substring(op.table().length() + 1));
        try {
            HttpResponse<String> r = send("POST", "/" + op.table() + (upsert ? "?on_conflict=" + enc(op.col()) : ""), Json.write(rows), (upsert ? "resolution=merge-duplicates," : "") + "return=minimal");
            if (r.statusCode() < 300) return true;
            if (isTransient(r.statusCode())) throw new Transient("POST " + op.table() + " → " + r.statusCode() + " " + r.body());
            if (r.statusCode() == 400) for (var nc : NEW_COLS.entrySet()) {
                String col = nc.getKey().substring(nc.getKey().indexOf('.') + 1);
                if (!nc.getKey().equals(op.table() + "." + col) || !r.body().contains("'" + col + "'") || !dropped.add(nc.getKey())) continue;
                onError.accept("[banco] falta a coluna " + nc.getKey() + " no Supabase: rode db/supabase/" + nc.getValue() + " e reinicie. Até lá, esse dado fica só na memória.");
                return post(op, rows);
            }
            if (rows.size() == 1) onError.accept("[banco] " + op.table() + " recusado (" + r.statusCode() + "): " + r.body());
            return false;
        } catch (IOException e) { throw new Transient(e.getMessage()); }
    }
}
