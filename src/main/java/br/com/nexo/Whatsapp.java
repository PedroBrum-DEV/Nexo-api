package br.com.nexo;

import br.com.nexo.Models.Agent;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/** Ligação com o WhatsApp. Simulado (padrão, para desenvolver e testar) ou Evolution API (WA_PROVIDER=evolution). */
public final class Whatsapp {
    private Whatsapp() {}

    public record Sent(String agentId, String to, String text) {}

    public interface Gateway {
        String name();
        /** Prepara a conexão e devolve o QR como data URI (imagem). */
        String connect(Agent a, String webhookUrl) throws Exception;
        /** Estado atual: { "close" | "connecting" | "open", telefone ou null }. */
        String[] state(Agent a) throws Exception;
        void logout(Agent a) throws Exception;
        void remove(Agent a) throws Exception;
        void send(Agent a, String to, String text) throws Exception;
        /** Baixa a mídia de uma mensagem recebida: { tipo MIME, base64 }. */
        String[] media(Agent a, String messageId) throws Exception;
        /** O número tem WhatsApp? Devolve o número como o WhatsApp o conhece (o 9º dígito pode mudar) ou null. */
        default String exists(Agent a, String number) throws Exception { return number; }
    }

    public static Gateway create(Config cfg) {
        return switch (cfg.waProvider().toLowerCase()) {
            case "evolution" -> new Evolution(cfg);
            case "simulated" -> new Simulated(cfg);
            default -> throw new IllegalStateException("WA_PROVIDER inválido: " + cfg.waProvider() + " (use simulated ou evolution)");
        };
    }

    /** Sem WhatsApp real: o QR é ilustrativo e a conexão "abre" sozinha depois de alguns segundos. */
    public static final class Simulated implements Gateway {
        private final Config cfg;
        public final List<Sent> outbox = new CopyOnWriteArrayList<>();
        public Simulated(Config cfg) { this.cfg = cfg; }
        public String name() { return "simulado"; }

        public String connect(Agent a, String webhookUrl) {
            StringBuilder rects = new StringBuilder();
            long x = Math.abs(a.id.hashCode()) + System.nanoTime() % 1000 + 7;
            int n = 29;
            for (int r = 0; r < n; r++) for (int c = 0; c < n; c++) {
                boolean on;
                int[][] f = {{0, 0}, {0, n - 7}, {n - 7, 0}};
                int[] hit = null;
                for (int[] p : f) if (r >= p[0] && r < p[0] + 7 && c >= p[1] && c < p[1] + 7) hit = p;
                if (hit != null) { int dr = r - hit[0], dc = c - hit[1]; on = dr == 0 || dr == 6 || dc == 0 || dc == 6 || (dr > 1 && dr < 5 && dc > 1 && dc < 5); }
                else { x = (x * 1664525 + 1013904223) & 0xFFFFFFFFL; on = (x >> 8) % 2 == 0; }
                if (on) rects.append("<rect x=\"").append(c).append("\" y=\"").append(r).append("\" width=\"1\" height=\"1\"/>");
            }
            String svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"-2 -2 " + (n + 4) + " " + (n + 4) + "\"><rect x=\"-2\" y=\"-2\" width=\"" + (n + 4) + "\" height=\"" + (n + 4) + "\" fill=\"#fff\"/><g fill=\"#0A2A40\">" + rects + "</g></svg>";
            return "data:image/svg+xml;base64," + java.util.Base64.getEncoder().encodeToString(svg.getBytes(StandardCharsets.UTF_8));
        }

        public String[] state(Agent a) {
            if ("open".equals(a.connection)) return new String[]{"open", a.phone};
            if ("connecting".equals(a.connection) && System.currentTimeMillis() - a.connectingAt >= cfg.waSimOpenSeconds() * 1000L)
                return new String[]{"open", "55119" + String.format("%08d", Math.abs(a.id.hashCode()) % 100_000_000)};
            return new String[]{a.connection, a.phone};
        }
        public void logout(Agent a) {}
        public void remove(Agent a) {}
        public String[] media(Agent a, String messageId) { throw new UnsupportedOperationException("O modo simulado não guarda mídia."); }
        /** Simulado: celular brasileiro (DDD + 9 + 8 dígitos) tem WhatsApp; fixo não. */
        public String exists(Agent a, String number) { return number.matches("55\\d{2}9\\d{8}") ? number : null; }
        public void send(Agent a, String to, String text) { outbox.add(new Sent(a.id, to, text)); if (outbox.size() > 200) outbox.remove(0); }
    }

    /**
     * Evolution API v2. NÃO foi testado contra um servidor real neste ambiente: confira os caminhos e o formato do
     * webhook na versão que você instalar (ver README).
     */
    public static final class Evolution implements Gateway {
        private final Config cfg;
        private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
        public Evolution(Config cfg) {
            this.cfg = cfg;
            if (cfg.evolutionUrl().isEmpty() || cfg.evolutionKey().isEmpty()) throw new IllegalStateException("WA_PROVIDER=evolution exige EVOLUTION_URL e EVOLUTION_KEY.");
        }
        public String name() { return "evolution"; }

        @SuppressWarnings("unchecked")
        private Map<String, Object> call(String method, String path, Object body) throws Exception {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(cfg.evolutionUrl().replaceAll("/+$", "") + path)).timeout(Duration.ofSeconds(20)).header("apikey", cfg.evolutionKey()).header("Content-Type", "application/json");
            b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(Json.write(body)));
            HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() >= 300) throw new IllegalStateException("Evolution respondeu " + r.statusCode() + " em " + path);
            Object o = r.body().isBlank() ? Map.of() : Json.parse(r.body());
            return o instanceof Map ? (Map<String, Object>) o : Map.of("data", o);
        }

        private static String inst(Agent a) { return a.instance; }

        @SuppressWarnings("unchecked")
        public String connect(Agent a, String webhookUrl) throws Exception {
            try {
                call("POST", "/instance/create", Map.of("instanceName", inst(a), "qrcode", true, "integration", "WHATSAPP-BAILEYS",
                    "webhook", Map.of("url", webhookUrl, "byEvents", false, "base64", false, "headers", Map.of("x-webhook-secret", a.webhookSecret), "events", List.of("MESSAGES_UPSERT"))));
            } catch (IllegalStateException e) { /* já existe: segue para pedir o QR */ }
            Map<String, Object> r = call("GET", "/instance/connect/" + inst(a), null);
            Object qr = r.get("base64");
            if (!(qr instanceof String s) || s.isBlank()) throw new IllegalStateException("A Evolution não devolveu o QR. Tente de novo.");
            return s.startsWith("data:") ? s : "data:image/png;base64," + s;
        }

        @SuppressWarnings("unchecked")
        public String[] state(Agent a) throws Exception {
            Map<String, Object> r = call("GET", "/instance/connectionState/" + inst(a), null);
            String st = String.valueOf(((Map<String, Object>) r.getOrDefault("instance", Map.of())).get("state"));
            String state = st.equals("open") ? "open" : st.equals("connecting") ? "connecting" : "close";
            String phone = a.phone;
            if (state.equals("open") && phone == null) {
                try {
                    Object l = call("GET", "/instance/fetchInstances?instanceName=" + inst(a), null).get("data");
                    if (l instanceof List<?> li && !li.isEmpty() && li.get(0) instanceof Map<?, ?> m && m.get("ownerJid") instanceof String j) phone = j.replaceAll("\\D.*$", "");
                } catch (Exception ignore) {}
            }
            return new String[]{state, phone};
        }
        public void logout(Agent a) throws Exception { call("DELETE", "/instance/logout/" + inst(a), null); }
        public void remove(Agent a) throws Exception { if (a.instance != null) call("DELETE", "/instance/delete/" + inst(a), null); }
        @SuppressWarnings("unchecked")
        public String[] media(Agent a, String messageId) throws Exception {
            Map<String, Object> r = call("POST", "/chat/getBase64FromMediaMessage/" + inst(a), Map.of("message", Map.of("key", Map.of("id", messageId)), "convertToMp4", false));
            if (!(r.get("base64") instanceof String b) || b.isBlank()) throw new IllegalStateException("A Evolution não devolveu a mídia.");
            return new String[]{r.get("mimetype") instanceof String m ? m : "application/octet-stream", b.contains(",") ? b.substring(b.indexOf(',') + 1) : b};
        }
        @SuppressWarnings("unchecked")
        public String exists(Agent a, String number) throws Exception {
            Map<String, Object> r = call("POST", "/chat/whatsappNumbers/" + inst(a), Map.of("numbers", List.of(number)));
            Object d = r.get("data");
            if (d instanceof List<?> l) for (Object o : l) if (o instanceof Map<?, ?> m && Boolean.TRUE.equals(m.get("exists"))) {
                String jid = m.get("jid") instanceof String j ? j : number;
                return jid.replaceAll("\\D.*$", "").isEmpty() ? number : jid.replaceAll("@.*$", "").replaceAll("\\D", "");
            }
            return null;
        }
        public void send(Agent a, String to, String text) throws Exception { call("POST", "/message/sendText/" + inst(a), Map.of("number", to, "text", text)); }
    }
}
