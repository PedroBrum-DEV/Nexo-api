package br.com.nexo;

import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.Map;

/** Limita quantas respostas de IA rodam ao mesmo tempo, no total e por conta, para uma conta não tomar o serviço dos outros nem estourar a cota da Anthropic. */
public final class AiGate {
    public static final class Busy extends RuntimeException { public Busy() { super("fila cheia"); } }
    private final Semaphore global;
    private final int perAccount;
    private final Map<String, Semaphore> per = new ConcurrentHashMap<>();
    private final long waitMs;

    public AiGate(int global, int perAccount, long waitMs) { this.global = new Semaphore(Math.max(1, global)); this.perAccount = Math.max(1, perAccount); this.waitMs = waitMs; }

    public <T> T run(String owner, Callable<T> job) throws Exception {
        Semaphore mine = per.computeIfAbsent(owner, k -> new Semaphore(perAccount));
        long deadline = System.currentTimeMillis() + waitMs;
        if (!mine.tryAcquire(waitMs, TimeUnit.MILLISECONDS)) throw new Busy();
        try {
            if (!global.tryAcquire(Math.max(1, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS)) throw new Busy();
            try { return job.call(); } finally { global.release(); }
        } finally { mine.release(); }
    }
}
