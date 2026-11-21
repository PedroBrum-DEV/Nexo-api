package br.com.nexo;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/** Contadores e tempos no formato do Prometheus (GET /metrics, protegido por METRICS_TOKEN). */
public final class Metrics {
    private static final double[] BUCKETS = {0.01, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10, 30};
    private final Map<String, LongAdder> counters = new ConcurrentHashMap<>();
    private final Map<String, long[]> hist = new ConcurrentHashMap<>();   // [buckets..., +Inf, soma em microssegundos]
    private final long started = System.currentTimeMillis();

    /** nome com etiquetas já formatadas, ex.: nexo_ai_tokens_total{dir="in"} */
    public void inc(String name) { add(name, 1); }
    public void add(String name, long n) { counters.computeIfAbsent(name, k -> new LongAdder()).add(n); }

    public void http(String method, String route, int status, long ms) {
        inc("nexo_http_requests_total{method=\"" + method + "\",route=\"" + esc(route) + "\",status=\"" + status + "\"}");
        double sec = ms / 1000.0;
        long[] h = hist.computeIfAbsent(method + " " + route, k -> new long[BUCKETS.length + 2]);
        synchronized (h) {
            for (int i = 0; i < BUCKETS.length; i++) if (sec <= BUCKETS[i]) h[i]++;
            h[BUCKETS.length]++; h[BUCKETS.length + 1] += ms * 1000;
        }
    }

    private static String esc(String s) { return s.replace("\\", "\\\\").replace("\"", "\\\""); }

    public String render() {
        StringBuilder b = new StringBuilder();
        b.append("# TYPE nexo_uptime_seconds gauge\nnexo_uptime_seconds ").append((System.currentTimeMillis() - started) / 1000).append('\n');
        Runtime rt = Runtime.getRuntime();
        b.append("# TYPE nexo_jvm_memory_used_bytes gauge\nnexo_jvm_memory_used_bytes ").append(rt.totalMemory() - rt.freeMemory()).append('\n');
        b.append("# TYPE nexo_jvm_threads gauge\nnexo_jvm_threads ").append(Thread.activeCount()).append('\n');
        for (Map.Entry<String, LongAdder> e : new TreeMap<>(counters).entrySet()) b.append(e.getKey()).append(' ').append(e.getValue().sum()).append('\n');
        b.append("# TYPE nexo_http_request_duration_seconds histogram\n");
        for (Map.Entry<String, long[]> e : new TreeMap<>(hist).entrySet()) {
            String[] mr = e.getKey().split(" ", 2);
            String lab = "method=\"" + mr[0] + "\",route=\"" + esc(mr[1]) + "\"";
            long[] h = e.getValue();
            synchronized (h) {
                for (int i = 0; i < BUCKETS.length; i++) b.append("nexo_http_request_duration_seconds_bucket{").append(lab).append(",le=\"").append(BUCKETS[i]).append("\"} ").append(h[i]).append('\n');
                b.append("nexo_http_request_duration_seconds_bucket{").append(lab).append(",le=\"+Inf\"} ").append(h[BUCKETS.length]).append('\n');
                b.append("nexo_http_request_duration_seconds_sum{").append(lab).append("} ").append(h[BUCKETS.length + 1] / 1_000_000.0).append('\n');
                b.append("nexo_http_request_duration_seconds_count{").append(lab).append("} ").append(h[BUCKETS.length]).append('\n');
            }
        }
        return b.toString();
    }
}
