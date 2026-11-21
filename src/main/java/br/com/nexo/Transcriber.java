package br.com.nexo;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;

/** Áudio para texto, por qualquer serviço com a API de transcrição no formato da OpenAI (TRANSCRIBE_URL, ex.: https://api.openai.com/v1/audio/transcriptions). */
public final class Transcriber {
    private static final int MAX_BYTES = 10 * 1024 * 1024;
    private final Config cfg;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();

    public Transcriber(Config cfg) { this.cfg = cfg; }

    public boolean enabled() { return !cfg.transcribeUrl().isEmpty(); }

    /** Devolve o texto falado; lança exceção se o serviço falhar. */
    @SuppressWarnings("unchecked")
    public String transcribe(String mime, String base64) throws Exception {
        byte[] audio = Base64.getDecoder().decode(base64.replaceAll("\\s", ""));
        if (audio.length > MAX_BYTES) throw new IllegalArgumentException("Áudio grande demais.");
        String boundary = "----nexo" + Security.shortId();
        String ext = mime.contains("ogg") ? "ogg" : mime.contains("mp4") || mime.contains("m4a") ? "m4a" : mime.contains("mpeg") ? "mp3" : mime.contains("wav") ? "wav" : "ogg";
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        part(o, boundary, "model", cfg.transcribeModel());
        part(o, boundary, "language", "pt");
        o.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"audio." + ext + "\"\r\nContent-Type: " + mime.replaceAll("[\\r\\n;]", "") + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        o.write(audio);
        o.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(cfg.transcribeUrl())).timeout(Duration.ofSeconds(60)).header("Content-Type", "multipart/form-data; boundary=" + boundary);
        if (!cfg.transcribeKey().isEmpty()) b.header("Authorization", "Bearer " + cfg.transcribeKey());
        HttpResponse<String> r = http.send(b.POST(HttpRequest.BodyPublishers.ofByteArray(o.toByteArray())).build(), HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() >= 300) throw new IllegalStateException("A transcrição respondeu " + r.statusCode());
        Object j = Json.parse(r.body());
        String text = j instanceof Map<?, ?> m && m.get("text") instanceof String t ? t.strip() : "";
        if (text.isEmpty()) throw new IllegalStateException("Transcrição vazia.");
        return text;
    }

    private static void part(ByteArrayOutputStream o, String boundary, String name, String value) throws java.io.IOException {
        o.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n").getBytes(StandardCharsets.UTF_8));
    }
}
