package br.com.nexo;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/** Criptografia do arquivo de dados e dos backups (AES-256-GCM). Formato: "NEXO1" + nonce(12) + texto cifrado com etiqueta. */
public final class Crypt {
    private Crypt() {}
    private static final byte[] MAGIC = "NEXO1".getBytes(StandardCharsets.US_ASCII);
    private static final SecureRandom RNG = new SecureRandom();

    /** Deriva a chave de 256 bits da frase em DATA_KEY. */
    public static byte[] key(String pass) {
        if (pass == null || pass.length() < 16) throw new IllegalArgumentException("DATA_KEY precisa ter pelo menos 16 caracteres.");
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(new PBEKeySpec(pass.toCharArray(), "nexo-data-v1".getBytes(StandardCharsets.UTF_8), 200_000, 256)).getEncoded();
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    public static boolean isEncrypted(byte[] d) { return d.length > MAGIC.length + 12 && Arrays.equals(Arrays.copyOf(d, MAGIC.length), MAGIC); }

    public static byte[] encrypt(byte[] key, byte[] plain) {
        try {
            byte[] nonce = new byte[12]; RNG.nextBytes(nonce);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            c.updateAAD(MAGIC);
            byte[] ct = c.doFinal(plain);
            byte[] out = new byte[MAGIC.length + 12 + ct.length];
            System.arraycopy(MAGIC, 0, out, 0, MAGIC.length); System.arraycopy(nonce, 0, out, MAGIC.length, 12); System.arraycopy(ct, 0, out, MAGIC.length + 12, ct.length);
            return out;
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    public static byte[] decrypt(byte[] key, byte[] data) {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, data, MAGIC.length, 12));
            c.updateAAD(MAGIC);
            return c.doFinal(data, MAGIC.length + 12, data.length - MAGIC.length - 12);
        } catch (GeneralSecurityException e) { throw new IllegalStateException("Não consegui abrir o arquivo criptografado: chave errada ou arquivo corrompido."); }
    }
}
