package br.com.nexo;

import java.nio.file.Path;
import java.time.ZoneId;

/** Reúne as peças e liga as rotas. */
public final class App {
    public final Config cfg;
    private final byte[] dataKey;
    public final Db db;
    public final Backup backup;
    public final Security sec;
    public final Mailer mailer;
    public final Areas areas;
    public final Security.RateLimiter limiter = new Security.RateLimiter();
    public volatile Whatsapp.Gateway wa;          // não é final: os testes trocam por um provedor falso
    public final Metrics metrics = new Metrics();
    public final Budget budget;
    public final Plans plans;
    public final Billing billing;
    public final AiGate gate;
    public final Ai ai;
    public final Chat chat;
    public final Notifier notifier;
    public final Transcriber transcriber;
    public final Hooks hooks;
    public final Meet meet;
    public final Scheduler scheduler;
    public final RadarApi radar;
    public final AgendaApi agenda;
    public final GoogleCal google;
    public final Iris iris;
    public final ZoneId zone;
    private Http.Server server;
    private final long startedAt = System.currentTimeMillis();
    private final java.util.concurrent.atomic.AtomicLong lastAlert = new java.util.concurrent.atomic.AtomicLong();

    private final java.net.http.HttpClient alertHttp = java.net.http.HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(5)).build();

    public App(Config cfg) {
        this.cfg = cfg;
        this.zone = cfg.zone();
        this.dataKey = cfg.dataKey().isEmpty() ? null : Crypt.key(cfg.dataKey());
        this.db = new Db(cfg.dataFile().equals(":memory:") ? null : Path.of(cfg.dataFile()), dataKey, cfg.supabaseOn() ? new SupabaseStore(cfg) : null);
        this.db.onError = this::alert;
        this.backup = new Backup(this, dataKey);
        this.sec = new Security(cfg.jwtSecret(), cfg.pbkdf2Iterations());
        this.mailer = new Mailer(cfg);
        this.areas = new Areas();
        this.wa = Whatsapp.create(cfg);
        this.ai = Ai.create(cfg);
        this.budget = new Budget(this);
        try { this.plans = new Plans(this); } catch (RuntimeException e) { throw e; } catch (Exception e) { throw new IllegalStateException("plans.json: " + e.getMessage(), e); }
        this.billing = new Billing(this);
        this.gate = new AiGate(cfg.aiMaxConcurrent(), cfg.aiMaxPerAccount(), 20_000);
        this.notifier = new Notifier(this);
        this.transcriber = new Transcriber(cfg);
        this.hooks = new Hooks(this);
        this.meet = new Meet(cfg);
        this.chat = new Chat(this);
        this.scheduler = new Scheduler(this);
        this.radar = new RadarApi(this);
        this.google = new GoogleCal(this);
        this.agenda = new AgendaApi(this);
        this.iris = new Iris(this);
    }

    public java.util.List<String> routeList() { return server.routeList(); }

    public int start() throws java.io.IOException {
        AuthApi auth = new AuthApi(this);
        server = new Http.Server(cfg, auth::authenticate);
        server.listener = this::observe;
        server.get("/health", false, c -> c.json(200, java.util.Map.of("ok", true)));
        server.get("/health/ready", false, c -> {
            boolean ok = db.writable();
            c.json(ok ? 200 : 503, java.util.Map.of("ok", ok, "uptimeSeconds", (System.currentTimeMillis() - startedAt) / 1000, "whatsapp", wa.name(), "ia", ai.name().startsWith("Claude") ? "claude" : ai.name().startsWith("Groq") ? "groq" : "regras", "radar", radar.places.name()));
        });
        server.get("/openapi.json", false, c -> {
            try (var in = App.class.getResourceAsStream("/openapi.json")) { c.raw(200, "application/json; charset=utf-8", in.readAllBytes(), null); } catch (java.io.IOException e) { throw new IllegalStateException(e); }
        });
        server.get("/metrics", false, c -> {
            String t = cfg.metricsToken();
            if (t.isEmpty() || !Security.safeEquals(t, c.bearer())) throw Http.notFound("Rota não encontrada.");
            c.raw(200, "text/plain; version=0.0.4; charset=utf-8", metrics.render().getBytes(java.nio.charset.StandardCharsets.UTF_8), null);
        });
        server.get("/api/usage", true, c -> c.json(200, budget.view(c.user.document)));
        server.get("/api/areas", false, c -> c.json(200, areas.all()));
        auth.routes(server);
        new AgentApi(this).routes(server);
        new InsightsApi(this).routes(server);
        new ExtrasApi(this).routes(server);
        agenda.routes(server);
        google.routes(server);
        iris.routes(server);
        plans.routes(server);
        billing.routes(server);
        new ExportApi(this).routes(server);
        chat.routes(server);
        radar.routes(server);
        int port = server.start(cfg.port());
        if (!cfg.flag("DISABLE_SCHEDULER")) scheduler.start();
        Thread.ofPlatform().daemon().name("sweeper").start(() -> {
            while (true) {
                try { Thread.sleep(600_000); } catch (InterruptedException e) { return; }
                limiter.sweep(3_600_000);
                auth.sweep();
                try { billing.sweep(); } catch (RuntimeException e) { System.err.println("[planos] " + e); }
            }
        });
        return port;
    }

    private void observe(String method, String route, int status, long ms, String reqId, Throwable err) {
        metrics.http(method, route, status, ms);
        if (route.equals("/health") || !cfg.logRequests()) { if (status >= 500) alert("Erro " + status + " em " + method + " " + route + " [" + reqId + "]" + (err == null ? "" : ": " + err)); return; }
        if (cfg.jsonLogs()) System.out.println(Json.write(java.util.Map.of("t", java.time.Instant.now().toString(), "req", reqId, "method", method, "route", route, "status", status, "ms", ms)));
        else System.out.println(method + " " + route + " " + status + " " + ms + "ms [" + reqId + "]");
        if (status >= 500) alert("Erro " + status + " em " + method + " " + route + " [" + reqId + "]" + (err == null ? "" : ": " + err));
    }

    /** Avisa quem opera o serviço (Slack/Discord/Teams compatível com {"text": ...}) no máximo uma vez por minuto. */
    public void alert(String text) {
        System.err.println("[alerta] " + text);
        String url = cfg.alertWebhook();
        if (url.isEmpty()) return;
        long now = System.currentTimeMillis(), last = lastAlert.get();
        if (now - last < 60_000 || !lastAlert.compareAndSet(last, now)) return;
        Thread.startVirtualThread(() -> {
            try {
                alertHttp.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(url)).timeout(java.time.Duration.ofSeconds(8)).header("Content-Type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(Json.write(java.util.Map.of("text", "[Nexo] " + text)))).build(), java.net.http.HttpResponse.BodyHandlers.discarding());
            } catch (Exception e) { System.err.println("[alerta] não consegui enviar: " + e.getMessage()); }
        });
    }

    public void stop() { if (server != null) server.stop(); db.close(); }

    public static void main(String[] args) throws Exception {
        Config cfg = Config.fromEnv();
        App app = new App(cfg);
        int port = app.start();
        Runtime.getRuntime().addShutdownHook(new Thread(app::stop));
        System.out.println("Nexo API em http://localhost:" + port + " | WhatsApp: " + app.wa.name() + " | IA: " + app.ai.name() + " | banco: " + (cfg.supabaseOn() ? "Supabase " + cfg.supabaseUrl() : cfg.dataFile()));
    }
}
