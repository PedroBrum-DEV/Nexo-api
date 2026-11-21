package br.com.nexo;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/** Áreas de trabalho (rótulos, regras e ferramentas), lidas de areas.json (cópia do arquivo do app). */
public final class Areas {
    private final Map<String, Object> all;

    @SuppressWarnings("unchecked")
    public Areas() {
        try (InputStream in = Areas.class.getResourceAsStream("/areas.json")) {
            if (in == null) throw new IllegalStateException("areas.json não encontrado");
            all = (Map<String, Object>) Json.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) { throw new IllegalStateException(e); }
    }

    public Map<String, Object> all() { return all; }
    public boolean has(String id) { return id != null && all.containsKey(id); }
    @SuppressWarnings("unchecked") public Map<String, Object> get(String id) { return (Map<String, Object>) all.get(id); }
    public boolean needsSchedule(String id) { return has(id) && Boolean.TRUE.equals(get(id).get("needsSchedule")); }
    @SuppressWarnings("unchecked") public List<String> list(String id, String key) { return has(id) ? (List<String>) get(id).get(key) : List.of(); }
    public String text(String id, String key) { return has(id) ? String.valueOf(get(id).get(key)) : ""; }
}
