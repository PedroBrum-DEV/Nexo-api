package br.com.nexo;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/** E-mail transacional pela API do Resend. Sem RESEND_API_KEY, escreve no console (desenvolvimento). */
public final class Mailer {
    public record Sent(String to, String subject, String text) {}

    private final Config cfg;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
    /** Últimos e-mails enviados (para testes e para o modo simulado). */
    public final List<Sent> outbox = new CopyOnWriteArrayList<>();

    public Mailer(Config cfg) { this.cfg = cfg; }

    public void send(String to, String subject, String text) {
        outbox.add(new Sent(to, subject, text));
        if (outbox.size() > 50) outbox.remove(0);
        if (cfg.resendKey().isEmpty()) {
            System.out.println("[e-mail simulado] para " + to + " | " + subject + "\n" + text);
            return;
        }
        Thread.startVirtualThread(() -> {
            try {
                HttpRequest r = HttpRequest.newBuilder(URI.create(cfg.resendBase() + "/emails"))
                    .timeout(Duration.ofSeconds(15))
                    .header("Authorization", "Bearer " + cfg.resendKey())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(Json.write(Map.of("from", cfg.mailFrom(), "to", List.of(to), "subject", subject, "text", text))))
                    .build();
                HttpResponse<String> res = http.send(r, HttpResponse.BodyHandlers.ofString());
                if (res.statusCode() >= 300) System.err.println("[e-mail] o provedor respondeu " + res.statusCode() + ": " + res.body());
            } catch (Exception e) { System.err.println("[e-mail] falha ao enviar: " + e.getMessage()); }
        });
    }
}
