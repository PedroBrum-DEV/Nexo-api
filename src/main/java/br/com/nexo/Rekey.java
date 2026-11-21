package br.com.nexo;

import java.nio.file.*;

/** Troca a chave de criptografia do banco: OLD_DATA_KEY=… DATA_KEY=… java -cp out br.com.nexo.Rekey ARQUIVO. Pare o servidor antes. Vazio em OLD_DATA_KEY = arquivo hoje sem criptografia. */
public final class Rekey {
    private Rekey() {}

    public static void rekey(Path file, String oldKey, String newKey) throws Exception {
        byte[] raw = Files.readAllBytes(file);
        if (Crypt.isEncrypted(raw)) {
            if (oldKey == null || oldKey.isBlank()) throw new IllegalStateException("O arquivo é criptografado: informe OLD_DATA_KEY.");
            raw = Crypt.decrypt(Crypt.key(oldKey), raw);
        }
        Json.read(new String(raw, java.nio.charset.StandardCharsets.UTF_8), Db.State.class);       // só segue se for um banco válido
        Files.copy(file, file.resolveSibling(file.getFileName() + ".antes-da-troca-de-chave"), StandardCopyOption.REPLACE_EXISTING);
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.write(tmp, newKey == null || newKey.isBlank() ? raw : Crypt.encrypt(Crypt.key(newKey), raw));
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    public static void main(String[] a) throws Exception {
        if (a.length != 1) { System.err.println("Uso: OLD_DATA_KEY=… DATA_KEY=… java -cp out br.com.nexo.Rekey ARQUIVO_DE_DADOS"); System.exit(2); }
        rekey(Path.of(a[0]), System.getenv("OLD_DATA_KEY"), System.getenv("DATA_KEY"));
        System.out.println("Chave trocada em " + a[0] + ". Use a nova DATA_KEY ao subir o servidor.");
    }
}
