package br.com.nexo;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.zip.GZIPInputStream;

/** Restaura um backup: java -cp out br.com.nexo.Restore ARQUIVO_DO_BACKUP ARQUIVO_DE_DADOS (use DATA_KEY se os dados são criptografados). Pare o servidor antes. */
public final class Restore {
    private Restore() {}

    public static void restore(Path backup, Path target, String dataKey) throws Exception {
        byte[] raw = Files.readAllBytes(backup);
        byte[] key = dataKey == null || dataKey.isBlank() ? null : Crypt.key(dataKey);
        if (Crypt.isEncrypted(raw)) {
            if (key == null) throw new IllegalStateException("O backup é criptografado: defina DATA_KEY.");
            raw = Crypt.decrypt(key, raw);
        }
        byte[] json = raw.length > 2 && (raw[0] & 0xff) == 0x1f && (raw[1] & 0xff) == 0x8b ? new GZIPInputStream(new ByteArrayInputStream(raw)).readAllBytes() : raw;
        Json.read(new String(json, StandardCharsets.UTF_8), Db.State.class);      // confere que é um banco válido antes de gravar
        Path parent = target.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        if (Files.exists(target)) Files.copy(target, target.resolveSibling(target.getFileName() + ".antes-da-restauracao"), StandardCopyOption.REPLACE_EXISTING);
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.write(tmp, key == null ? json : Crypt.encrypt(key, json));
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    public static void main(String[] a) throws Exception {
        if (a.length != 2) { System.err.println("Uso: java -cp out br.com.nexo.Restore ARQUIVO_DO_BACKUP ARQUIVO_DE_DADOS"); System.exit(2); }
        restore(Path.of(a[0]), Path.of(a[1]), System.getenv("DATA_KEY"));
        System.out.println("Restaurado em " + a[1] + ". Suba o servidor de novo.");
    }
}
