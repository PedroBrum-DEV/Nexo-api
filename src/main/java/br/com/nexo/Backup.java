package br.com.nexo;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;

/** Cópias de segurança do banco: compactadas, criptografadas quando há DATA_KEY, e só as N mais recentes ficam. */
public final class Backup {
    private final App app;
    private final Path dir;
    private final byte[] key;
    private volatile long lastDigest;

    public Backup(App app, byte[] key) { this.app = app; this.dir = Path.of(app.cfg.backupDir()); this.key = key; }

    /** Cria um backup agora e apaga os antigos. Devolve o arquivo, ou null se nada mudou desde o último. */
    public synchronized Path run(boolean force) throws IOException {
        byte[] snap = app.db.snapshot();
        long digest = java.util.Arrays.hashCode(snap) * 31L + snap.length;
        if (!force && digest == lastDigest) return null;
        Files.createDirectories(dir);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(bo)) { gz.write(snap); }
        byte[] out = key == null ? bo.toByteArray() : Crypt.encrypt(key, bo.toByteArray());
        String name = "nexo-" + LocalDateTime.now(app.zone).format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")) + ".json.gz" + (key == null ? "" : ".enc");
        Path tmp = dir.resolve(name + ".tmp"), dst = dir.resolve(name);
        Files.write(tmp, out);
        Files.move(tmp, dst, StandardCopyOption.ATOMIC_MOVE);
        lastDigest = digest;
        prune();
        return dst;
    }

    public List<Path> list() throws IOException {
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> s = Files.list(dir)) { return s.filter(p -> p.getFileName().toString().startsWith("nexo-") && !p.toString().endsWith(".tmp")).sorted().toList(); }
    }

    private void prune() throws IOException {
        List<Path> all = list();
        for (int i = 0; i < all.size() - app.cfg.backupKeep(); i++) Files.deleteIfExists(all.get(i));
    }
}
