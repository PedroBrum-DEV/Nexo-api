package br.com.nexo;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/** Senhas (PBKDF2), tokens assinados (HS256), códigos e limite de tentativas. */
public final class Security {
    private static final SecureRandom RNG = new SecureRandom();
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64D = Base64.getUrlDecoder();

    private final byte[] secret;
    private final int iterations;

    public Security(String jwtSecret, int iterations) {
        if (jwtSecret == null || jwtSecret.isBlank()) {
            System.err.println("[aviso] JWT_SECRET não definido: usando um segredo temporário (as sessões caem ao reiniciar).");
            byte[] b = new byte[32]; RNG.nextBytes(b); this.secret = b;
        } else {
            if (jwtSecret.length() < 24) System.err.println("[aviso] JWT_SECRET curto: use pelo menos 32 caracteres aleatórios.");
            this.secret = jwtSecret.getBytes(StandardCharsets.UTF_8);
        }
        this.iterations = iterations;
    }

    // ---------------------------------------------------------------- senhas
    public String hashPassword(String pw) {
        byte[] salt = new byte[16]; RNG.nextBytes(salt);
        return "pbkdf2$" + iterations + "$" + B64.encodeToString(salt) + "$" + B64.encodeToString(pbkdf2(pw, salt, iterations));
    }

    public boolean checkPassword(String pw, String stored) {
        if (pw == null || stored == null) return false;
        String[] p = stored.split("\\$");
        if (p.length != 4 || !p[0].equals("pbkdf2")) return false;
        try {
            byte[] want = B64D.decode(p[3]);
            byte[] got = pbkdf2(pw, B64D.decode(p[2]), Integer.parseInt(p[1]));
            return MessageDigest.isEqual(want, got);
        } catch (IllegalArgumentException e) { return false; }
    }

    /** Gasta o mesmo tempo de uma conferência real (para não revelar se a conta existe pelo tempo de resposta). */
    public void burn(String pw) { pbkdf2(pw == null ? "" : pw, new byte[16], iterations); }

    private static byte[] pbkdf2(String pw, byte[] salt, int iters) {
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(new PBEKeySpec(pw.toCharArray(), salt, iters, 256)).getEncoded();
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    // ---------------------------------------------------------------- tokens
    public String sign(String sub, String sid, long ttlMillis) {
        long now = System.currentTimeMillis() / 1000;
        String h = B64.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        String p = B64.encodeToString(Json.write(Map.of("sub", sub, "sid", sid, "iat", now, "exp", now + ttlMillis / 1000)).getBytes(StandardCharsets.UTF_8));
        return h + "." + p + "." + B64.encodeToString(hmac(h + "." + p));
    }

    /** Devolve as declarações se a assinatura e a validade conferem; senão, null. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> verify(String token) {
        if (token == null) return null;
        String[] p = token.split("\\.");
        if (p.length != 3) return null;
        try {
            if (!MessageDigest.isEqual(B64D.decode(p[2]), hmac(p[0] + "." + p[1]))) return null;
            Map<String, Object> c = (Map<String, Object>) Json.parse(new String(B64D.decode(p[1]), StandardCharsets.UTF_8));
            Object exp = c.get("exp");
            if (!(exp instanceof Number n) || n.longValue() < System.currentTimeMillis() / 1000) return null;
            return c;
        } catch (RuntimeException e) { return null; }
    }

    private byte[] hmac(String data) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(secret, "HmacSHA256"));
            return m.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    public static String hmacSha256Hex(String key, String data) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return java.util.HexFormat.of().formatHex(m.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    // ---------------------------------------------------------------- aleatórios e hashes
    public static String uuid() { return java.util.UUID.randomUUID().toString(); }
    public static String shortId() { byte[] b = new byte[9]; RNG.nextBytes(b); return B64.encodeToString(b); }
    public static String token() { byte[] b = new byte[32]; RNG.nextBytes(b); return B64.encodeToString(b); }
    public static String salt() { byte[] b = new byte[16]; RNG.nextBytes(b); return B64.encodeToString(b); }
    public static String code6() { return String.valueOf(100000 + RNG.nextInt(900000)); }
    public static String sha256(String s) {
        try { return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))); }
        catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }
    public static boolean safeEquals(String a, String b) {
        return a != null && b != null && MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    // ---------------------------------------------------------------- limite de tentativas (em memória)
    public static final class RateLimiter {
        private final Map<String, List<Long>> hits = new ConcurrentHashMap<>();

        /** Registra uma tentativa e diz se passou do limite na janela. */
        public boolean limited(String key, int max, long windowMs) {
            long now = System.currentTimeMillis();
            List<Long> arr = hits.compute(key, (k, v) -> {
                List<Long> l = v == null ? new ArrayList<>() : new ArrayList<>(v);
                l.removeIf(t -> now - t >= windowMs);
                l.add(now);
                return l;
            });
            return arr.size() > max;
        }

        public void sweep(long windowMs) {
            long now = System.currentTimeMillis();
            hits.entrySet().removeIf(e -> e.getValue().stream().noneMatch(t -> now - t < windowMs));
        }
    }
}
