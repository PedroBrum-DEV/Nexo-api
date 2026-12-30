package br.com.nexo;

import br.com.nexo.Models.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Banco em arquivo JSON, com um trinco só (simples e seguro para uma instância).
 * Gravação em segundo plano com arquivo temporário + renomeação (uma queda não corrompe o arquivo).
 * Para várias instâncias, troque por PostgreSQL mantendo a mesma interface (tx/read).
 */
public final class Db {
    public static final class State {
        public Map<String, User> users = new LinkedHashMap<>();               // por documento
        public Map<String, Session> sessions = new LinkedHashMap<>();
        public Map<String, Reset> resets = new LinkedHashMap<>();             // por documento
        public Map<String, Agent> agents = new LinkedHashMap<>();
        public Map<String, Version> versions = new LinkedHashMap<>();
        public Map<String, Conversation> conversations = new LinkedHashMap<>();
        public Map<String, Req> requests = new LinkedHashMap<>();
        public Map<String, Appt> appts = new LinkedHashMap<>();
        public Map<String, Lead> leads = new LinkedHashMap<>();
        public Map<String, Doc> docs = new LinkedHashMap<>();
        public List<Event> events = new ArrayList<>();
        public List<Notif> notifications = new ArrayList<>();
        public List<String> seen = new ArrayList<>();                          // ids de mensagens do WhatsApp já tratadas
        public Map<String, RadarState> radar = new LinkedHashMap<>();         // por documento (dono)
        public Map<String, Prospect> prospects = new LinkedHashMap<>();
        public Map<String, IrisChat> irisChats = new LinkedHashMap<>();
        public Map<String, IrisDoc> irisDocs = new LinkedHashMap<>();
        public Map<String, Meeting> meetings = new LinkedHashMap<>();
        public Map<String, GoogleLink> googleLinks = new LinkedHashMap<>();  // por documento (dono)
        public Map<String, UsageRow> googleUsage = new LinkedHashMap<>();    // chamadas ao Google Places por mês e tipo
    }

    private final ReentrantLock lock = new ReentrantLock();
    private final Path file;
    private final State s;
    private volatile boolean dirty;
    private final Thread saver;
    private volatile boolean closed;

    private final byte[] key;

    private final SupabaseStore store;
    private final ReentrantLock flushLock = new ReentrantLock();

    public Db(Path file) { this(file, null, null); }
    public Db(Path file, byte[] key) { this(file, key, null); }

    private static State readFile(Path file, byte[] key) {
        try {
            byte[] raw = Files.readAllBytes(file);
            if (Crypt.isEncrypted(raw)) {
                if (key == null) throw new IllegalStateException("O banco está criptografado: defina DATA_KEY.");
                raw = Crypt.decrypt(key, raw);
            }
            return Json.read(new String(raw, StandardCharsets.UTF_8), State.class);
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("Não consegui ler o banco " + file + ": " + e.getMessage(), e);
        }
    }

    /**
     * key != null: o arquivo é gravado criptografado (AES-GCM). Um arquivo antigo sem criptografia é lido e passa a ser gravado criptografado.
     * store != null: os dados vivem no Supabase (o arquivo só é lido uma vez, para importar, se o Supabase estiver vazio).
     */
    public Db(Path file, byte[] key, SupabaseStore store) {
        this.file = file; this.key = key; this.store = store;
        State loaded = new State();
        if (store != null) {
            loaded = store.load();
            if (loaded.users.isEmpty() && file != null && Files.exists(file)) {
                loaded = readFile(file, key);
                System.out.println("[banco] Supabase vazio: importando " + file + " (" + loaded.users.size() + " contas).");
            }
        } else if (file != null && Files.exists(file)) loaded = readFile(file, key);
        this.s = loaded;
        if (file == null && store == null) { saver = null; return; }
        saver = Thread.ofPlatform().daemon().name("db-saver").unstarted(() -> {
            while (!closed) {
                try { Thread.sleep(400); } catch (InterruptedException e) { return; }
                flush();
            }
        });
        saver.start();
    }

    /** Escrita: roda sob o trinco e agenda a gravação. */
    public <T> T tx(Supplier<T> f) {
        lock.lock();
        try { T r = f.get(); dirty = true; return r; } finally { lock.unlock(); }
    }
    public void tx(Runnable f) { tx(() -> { f.run(); return null; }); }

    /** Leitura: sob o trinco, sem agendar gravação. */
    public <T> T read(Supplier<T> f) {
        lock.lock();
        try { return f.get(); } finally { lock.unlock(); }
    }

    /** Estado cru; só use dentro de tx/read. */
    public State s() { return s; }

    /** Avisos de falha de gravação (o App liga isto ao alerta do servidor). */
    public volatile java.util.function.Consumer<String> onError = m -> System.err.println(m);

    private void flushStore() {
        flushLock.lock();                                // se outra gravação está no ar, espera ela terminar
        try {
            if (!dirty) return;
            if (store.backingOff() && !closed) return;   // o Supabase falhou há pouco: espera um pouco antes de tentar de novo
            SupabaseStore.Plan plan;
            lock.lock();
            try { dirty = false; plan = store.plan(s); } finally { lock.unlock(); }
            if (plan.empty()) return;
            store.onError = onError;
            if (!store.apply(plan)) dirty = true;
        } finally { flushLock.unlock(); }
    }

    public void flush() {
        if (store != null) { flushStore(); return; }
        if (file == null || !dirty) return;
        String out;
        lock.lock();
        try { dirty = false; out = Json.write(s); } finally { lock.unlock(); }
        try {
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            byte[] bytes = out.getBytes(StandardCharsets.UTF_8);
            Files.write(tmp, key == null ? bytes : Crypt.encrypt(key, bytes));
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            dirty = true;
            System.err.println("[banco] falha ao gravar: " + e.getMessage());
        }
    }

    /** Cópia consistente dos dados em JSON (para backup). */
    public byte[] snapshot() {
        lock.lock();
        try { return Json.write(s).getBytes(StandardCharsets.UTF_8); } finally { lock.unlock(); }
    }

    public boolean writable() {
        if (store != null) return store.healthy();
        if (file == null) return true;
        try { Path parent = file.toAbsolutePath().getParent(); return parent == null || Files.isWritable(parent); } catch (RuntimeException e) { return false; }
    }

    public void close() { closed = true; if (saver != null) saver.interrupt(); dirty = true; flush(); }
}
