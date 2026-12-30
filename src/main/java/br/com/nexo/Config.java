package br.com.nexo;

import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Configuração por variáveis de ambiente. Os testes passam um mapa próprio. */
public final class Config {
    private final Map<String, String> env;
    public Config(Map<String, String> env) { this.env = env; }
    public static Config fromEnv() { return new Config(System.getenv()); }

    public String str(String k, String def) { String v = env.get(k); return v == null || v.isBlank() ? def : v.trim(); }
    public int num(String k, int def) { try { return Integer.parseInt(str(k, "")); } catch (NumberFormatException e) { return def; } }
    public boolean flag(String k) { return "true".equalsIgnoreCase(str(k, "")); }
    public List<String> list(String k) { String v = str(k, ""); return v.isEmpty() ? List.of() : Arrays.stream(v.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList(); }

    public int port() { return num("PORT", 3000); }
    public String dataFile() { return str("DATA_FILE", "data/nexo.json"); }
    public String jwtSecret() { return str("JWT_SECRET", ""); }
    public int tokenTtlDays() { return num("TOKEN_TTL_DAYS", 7); }
    public int pbkdf2Iterations() { return num("PBKDF2_ITERATIONS", 600_000); }
    public List<String> corsOrigins() { return list("CORS_ORIGINS"); }
    /** Endereço público da API (links de webhook e calendário). No Render, cai em RENDER_EXTERNAL_URL se PUBLIC_URL não estiver definida. */
    public String publicUrl() { return str("PUBLIC_URL", str("RENDER_EXTERNAL_URL", "http://localhost:" + port())); }
    public boolean trustProxy() { return flag("TRUST_PROXY"); }
    public ZoneId zone() { return ZoneId.of(str("TZ_NAME", "America/Sao_Paulo")); }
    public int maxAgents() { return num("MAX_AGENTS", 20); }
    public int maxBodyBytes() { return num("MAX_BODY_BYTES", 1_000_000); }

    public String aiProvider() { return str("AI_PROVIDER", "").toLowerCase(); }
    public String groqKey() { return str("GROQ_API_KEY", ""); }
    public String groqModel() { return str("GROQ_MODEL", "llama-3.3-70b-versatile"); }
    /** Limite de tokens por minuto do plano da Groq (gratuito: 8000). Em plano pago, aumente. 0 = sem limite. */
    public int groqTpm() { return Integer.parseInt(str("GROQ_TPM", "8000")); }
    /** Modelo usado quando o principal chega ao limite (cada modelo tem o seu). "nenhum" desliga. */
    public String groqSpareModel() { String m = str("GROQ_SPARE_MODEL", groqModel().endsWith("gpt-oss-120b") ? "openai/gpt-oss-20b" : ""); return m.equals("nenhum") ? "" : m; }
    public String groqVisionModel() { return str("GROQ_VISION_MODEL", "meta-llama/llama-4-scout-17b-16e-instruct"); }
    public String groqBase() { return str("GROQ_BASE_URL", "https://api.groq.com/openai/v1"); }
    public String anthropicKey() { return str("ANTHROPIC_API_KEY", ""); }
    public String anthropicModel() { return str("ANTHROPIC_MODEL", "claude-sonnet-5-5"); }
    public String anthropicBase() { return str("ANTHROPIC_BASE_URL", "https://api.anthropic.com"); }

    public String resendKey() { return str("RESEND_API_KEY", ""); }
    public String resendBase() { return str("RESEND_BASE_URL", "https://api.resend.com"); }
    public String mailFrom() { return str("MAIL_FROM", "Nexo <nao-responda@localhost>"); }

    /** Google Agenda: cria o evento com Google Meet. Precisa dos três primeiros; a conta é a da sua equipe. */
    public String googleClientId() { return str("GOOGLE_CLIENT_ID", ""); }
    public String googleClientSecret() { return str("GOOGLE_CLIENT_SECRET", ""); }
    public String googleRefreshToken() { return str("GOOGLE_REFRESH_TOKEN", ""); }
    public String googleCalendarId() { return str("GOOGLE_CALENDAR_ID", "primary"); }
    public String googleTokenUrl() { return str("GOOGLE_TOKEN_URL", "https://oauth2.googleapis.com/token"); }
    public String googleApiBase() { return str("GOOGLE_API_BASE", "https://www.googleapis.com/calendar/v3"); }
    /** Página de permissão do Google, usada quando cada pessoa conecta a própria agenda (só precisa de GOOGLE_CLIENT_ID e GOOGLE_CLIENT_SECRET). */
    public String googleAuthUrl() { return str("GOOGLE_AUTH_URL", "https://accounts.google.com/o/oauth2/v2/auth"); }
    public String googleRevokeUrl() { return str("GOOGLE_REVOKE_URL", "https://oauth2.googleapis.com/revoke"); }
    public boolean googleOn() { return !googleClientId().isEmpty() && !googleClientSecret().isEmpty() && !googleRefreshToken().isEmpty(); }
    /** Sala fixa (https) usada quando o Google Agenda não está ligado ou falha e o agente não tem link próprio. */
    public String meetFallbackLink() { return str("MEET_FALLBACK_LINK", ""); }

    public String expoPushUrl() { return str("EXPO_PUSH_URL", "https://exp.host/--/api/v2/push/send"); }

    public String transcribeUrl() { return str("TRANSCRIBE_URL", ""); }
    public String transcribeKey() { return str("TRANSCRIBE_KEY", ""); }
    public String transcribeModel() { return str("TRANSCRIBE_MODEL", "whisper-1"); }
    public boolean allowPrivateHooks() { return flag("ALLOW_PRIVATE_WEBHOOKS"); }
    public int hookRetryMs() { return num("HOOK_RETRY_MS", 1000); }

    /** Supabase: SUPABASE_URL pode ser a do projeto (https://xxxx.supabase.co) ou a da API (…/rest/v1/); SUPABASE_SERVICE_KEY é a chave secreta (service_role), só no servidor. */
    public String supabaseUrl() { String u = str("SUPABASE_URL", "").replaceAll("/+$", ""); return u.endsWith("/rest/v1") ? u.substring(0, u.length() - 8) : u; }
    public String supabaseKey() { return str("SUPABASE_SERVICE_KEY", ""); }
    public boolean supabaseOn() { return !supabaseUrl().isEmpty() && !supabaseKey().isEmpty(); }

    public String dataKey() { return str("DATA_KEY", ""); }
    public String backupDir() { return str("BACKUP_DIR", "data/backups"); }
    public int backupEveryMin() { return num("BACKUP_EVERY_MIN", 360); }
    public int backupKeep() { return num("BACKUP_KEEP", 28); }
    /** Plano das contas antigas, criadas antes de existir plano por conta. As novas começam no SIGNUP_PLAN. */
    public String defaultPlan() { return str("DEFAULT_PLAN", "basico"); }
    /** Plano com que toda conta nova começa. Vazio = o Free. */
    public String signupPlan() { return str("SIGNUP_PLAN", ""); }
    /** Cobrança dos planos do Nexo pelo Asaas. É separada da ASAAS_API_KEY, que cobra os clientes de quem usa o Radar. Chave $aact_hmlg_… usa o sandbox. */
    public String billingKey() { return str("BILLING_ASAAS_KEY", ""); }
    public String billingBase() { return str("BILLING_ASAAS_BASE_URL", ""); }
    public String billingWebhookToken() { return str("BILLING_WEBHOOK_TOKEN", ""); }
    /** Quem recebe os pedidos de upgrade enquanto a cobrança automática não está ligada. */
    public String billingEmail() { return str("BILLING_EMAIL", ""); }
    public String plansFile() { return str("PLANS_FILE", ""); }
    public String adminToken() { return str("ADMIN_TOKEN", ""); }
    /** admin = só você troca para plano maior (use enquanto não há cobrança); self = o próprio cliente troca. Reduzir o plano é sempre permitido. */
    public String planChangeMode() { return str("PLAN_CHANGE_MODE", "admin").toLowerCase(); }
    public String metricsToken() { return str("METRICS_TOKEN", ""); }
    public String alertWebhook() { return str("ALERT_WEBHOOK_URL", ""); }
    public boolean jsonLogs() { return "json".equalsIgnoreCase(str("LOG_FORMAT", "")); }
    public int aiMaxConcurrent() { return num("AI_MAX_CONCURRENT", 8); }
    public int aiMaxPerAccount() { return num("AI_MAX_PER_ACCOUNT", 3); }
    public long monthlyTokenLimit() { try { return Long.parseLong(str("MONTHLY_AI_TOKEN_LIMIT", "0")); } catch (NumberFormatException e) { return 0; } }
    public double priceInPerMillion() { try { return Double.parseDouble(str("AI_PRICE_IN_PER_MTOK", "0")); } catch (NumberFormatException e) { return 0; } }
    public double priceOutPerMillion() { try { return Double.parseDouble(str("AI_PRICE_OUT_PER_MTOK", "0")); } catch (NumberFormatException e) { return 0; } }
    public int contactBurst() { return num("CONTACT_MAX_PER_10MIN", 30); }

    public boolean logRequests() { return !"false".equalsIgnoreCase(str("LOG_REQUESTS", "true")); }

    /** false = painel particular: só a primeira conta (ou as de RADAR_ACCOUNTS) pode se cadastrar. */
    public boolean signupOpen() { return !"false".equalsIgnoreCase(str("SIGNUP_OPEN", "true")); }
    public int registerPerHour() { return num("REGISTER_PER_HOUR", 20); }

    public String waProvider() { return str("WA_PROVIDER", "simulated"); }
    public String evolutionUrl() { return str("EVOLUTION_URL", ""); }
    public String evolutionKey() { return str("EVOLUTION_KEY", ""); }
    /**
     * Radar: openstreetmap (grátis, sem chave e sem cartão), google (com GOOGLE_PLACES_API_KEY) ou simulated.
     * Vazio = google se houver a chave, senão simulado.
     */
    public String radarProvider() { return str("RADAR_PROVIDER", "").toLowerCase(); }
    /** OpenStreetMap: servidores Overpass (separados por vírgula; tenta o próximo se um estiver ocupado) e Nominatim (acha o bairro no mapa). */
    public List<String> osmOverpass() { List<String> l = list("OSM_OVERPASS_URL"); return l.isEmpty() ? List.of("https://overpass-api.de/api/interpreter", "https://maps.mail.ru/osm/tools/overpass/api/interpreter", "https://overpass.private.coffee/api/interpreter", "https://overpass.kumi.systems/api/interpreter") : l; }
    public String osmNominatim() { return str("OSM_NOMINATIM_URL", "https://nominatim.openstreetmap.org"); }
    public String osmPhoton() { return str("OSM_PHOTON_URL", "https://photon.komoot.io"); }
    /** Asaas (boleto e Pix com confirmação automática). Chave $aact_hmlg_… usa o sandbox. */
    public String asaasKey() { return str("ASAAS_API_KEY", ""); }
    public String asaasBase() { return str("ASAAS_BASE_URL", ""); }
    public String asaasWebhookToken() { return str("ASAAS_WEBHOOK_TOKEN", ""); }
    // Instagram pela API oficial da Meta (Business Discovery): data do último post das empresas do Radar
    public String instagramUserId() { return str("INSTAGRAM_USER_ID", ""); }
    public String instagramToken() { return str("INSTAGRAM_TOKEN", ""); }
    public String instagramBase() { return str("INSTAGRAM_BASE_URL", "https://graph.facebook.com/v25.0"); }
    public String googlePlacesKey() { return str("GOOGLE_PLACES_API_KEY", ""); }
    public String googlePlacesBase() { return str("GOOGLE_PLACES_BASE_URL", "https://places.googleapis.com"); }
    /** CPF/CNPJ (só números) das contas que usam o Radar, separados por vírgula. Vazio = todas as contas. */
    public List<String> radarAccounts() { return list("RADAR_ACCOUNTS").stream().map(x -> x.replaceAll("\\D", "")).toList(); }
    /**
     * Teto mensal de chamadas ao Google Places, abaixo da cota gratuita de cada tipo (Text Search Enterprise e Place Photos: 1.000;
     * Place Details Pro: 5.000). Chegou no teto, o Radar para de chamar o Google até o dia 1º. 0 = sem teto (vai cobrar).
     */
    public int googleFreeText() { return num("GOOGLE_FREE_TEXT", 900); }
    public int googleFreePhotos() { return num("GOOGLE_FREE_PHOTOS", 900); }
    public int googleFreeDetails() { return num("GOOGLE_FREE_DETAILS", 4500); }
    /** Só para testes locais: deixa o Radar ler sites em endereços da rede interna. */
    public boolean radarAllowPrivate() { return flag("RADAR_ALLOW_PRIVATE"); }

    public int waSimOpenSeconds() { return num("WA_SIM_OPEN_SECONDS", 12); }
}
