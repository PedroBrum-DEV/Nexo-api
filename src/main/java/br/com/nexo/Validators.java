package br.com.nexo;

import java.time.LocalDate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** As mesmas regras do app (CPF, CNPJ numérico e alfanumérico, 18 anos, senha, e-mail). O servidor sempre confere de novo. */
public final class Validators {
    private Validators() {}

    public static String clean(String s) { return s == null ? "" : s.toUpperCase().replaceAll("[^0-9A-Z]", ""); }
    private static boolean allSame(String s) { return s.matches("^(.)\\1+$"); }

    public static boolean isCPF(String v) {
        String s = v == null ? "" : v.replaceAll("\\D", "");
        if (s.length() != 11 || allSame(s)) return false;
        return dvCpf(s, 9) == s.charAt(9) - '0' && dvCpf(s, 10) == s.charAt(10) - '0';
    }
    private static int dvCpf(String s, int n) {
        int t = 0;
        for (int i = 0; i < n; i++) t += (s.charAt(i) - '0') * (n + 1 - i);
        int r = (t * 10) % 11;
        return r == 10 ? 0 : r;
    }

    public static boolean isCNPJ(String v) {
        String s = clean(v);
        if (!s.matches("^[0-9A-Z]{12}[0-9]{2}$") || allSame(s)) return false;
        return dvCnpj(s, 12) == s.charAt(12) - '0' && dvCnpj(s, 13) == s.charAt(13) - '0';
    }
    private static int dvCnpj(String s, int n) {
        int[] w = n == 12 ? new int[]{5, 4, 3, 2, 9, 8, 7, 6, 5, 4, 3, 2} : new int[]{6, 5, 4, 3, 2, 9, 8, 7, 6, 5, 4, 3, 2};
        int t = 0;
        for (int i = 0; i < n; i++) t += (s.charAt(i) - 48) * w[i];
        int r = t % 11;
        return r < 2 ? 0 : 11 - r;
    }

    public static boolean passOk(String p) { return p != null && p.length() >= 8 && p.length() <= 72 && p.matches(".*[A-Za-z].*") && p.matches(".*\\d.*"); }

    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]{2,}$");
    public static boolean emailOk(String e) { return e != null && e.length() <= 120 && EMAIL.matcher(e).matches(); }

    /** Idade completa hoje a partir de AAAA-MM-DD; null se a data não existe. */
    public static Integer age(String iso, LocalDate today) {
        if (iso == null) return null;
        Matcher m = Pattern.compile("^(\\d{4})-(\\d{2})-(\\d{2})$").matcher(iso);
        if (!m.matches()) return null;
        LocalDate d;
        try { d = LocalDate.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3))); } catch (RuntimeException e) { return null; }
        if (d.isAfter(today)) return null;
        return java.time.Period.between(d, today).getYears();
    }

    public static String maskEmail(String e) {
        int at = e.indexOf('@');
        if (at < 1) return e;
        String u = e.substring(0, at);
        return u.charAt(0) + "•".repeat(Math.max(2, Math.min(6, u.length() - 1))) + e.substring(at);
    }
}
