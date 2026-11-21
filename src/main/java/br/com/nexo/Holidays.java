package br.com.nexo;

import java.time.LocalDate;

/** Feriados nacionais e datas em que o comércio costuma fechar (Carnaval, Sexta-feira Santa, Corpus Christi). Feriados estaduais e municipais: use as exceções do agente. */
public final class Holidays {
    private Holidays() {}

    /** Domingo de Páscoa (algoritmo de Meeus/Jones/Butcher). */
    public static LocalDate easter(int y) {
        int a = y % 19, b = y / 100, c = y % 100, d = b / 4, e = b % 4, f = (b + 8) / 25, g = (b - f + 1) / 3;
        int h = (19 * a + b - d - g + 15) % 30, i = c / 4, k = c % 4, l = (32 + 2 * e + 2 * i - h - k) % 7, m = (a + 11 * h + 22 * l) / 451;
        int month = (h + l - 7 * m + 114) / 31, day = (h + l - 7 * m + 114) % 31 + 1;
        return LocalDate.of(y, month, day);
    }

    /** Nome do feriado, ou null se o dia não é feriado. */
    public static String name(LocalDate d) {
        String fixed = switch (d.getMonthValue() * 100 + d.getDayOfMonth()) {
            case 101 -> "Confraternização Universal";
            case 421 -> "Tiradentes";
            case 501 -> "Dia do Trabalho";
            case 907 -> "Independência";
            case 1012 -> "Nossa Senhora Aparecida";
            case 1102 -> "Finados";
            case 1115 -> "Proclamação da República";
            case 1120 -> d.getYear() >= 2024 ? "Consciência Negra" : null;
            case 1225 -> "Natal";
            default -> null;
        };
        if (fixed != null) return fixed;
        LocalDate e = easter(d.getYear());
        if (d.equals(e.minusDays(48))) return "Carnaval";
        if (d.equals(e.minusDays(47))) return "Carnaval";
        if (d.equals(e.minusDays(2))) return "Sexta-feira Santa";
        if (d.equals(e.plusDays(60))) return "Corpus Christi";
        return null;
    }
}
