package br.com.nexo;

import br.com.nexo.Models.User;
import br.com.nexo.Models.Usage;

import java.time.YearMonth;
import java.util.LinkedHashMap;
import java.util.Map;

/** Consumo de IA por conta no mês: limite (MONTHLY_AI_TOKEN_LIMIT), aviso aos 80% e bloqueio ao estourar. */
public final class Budget {
    private final App app;
    public Budget(App app) { this.app = app; }

    private String month() { return YearMonth.now(app.zone).toString(); }

    /** Chamar dentro de tx. */
    private Usage roll(User u) {
        if (!month().equals(u.usage.month)) { u.usage = new Usage(); u.usage.month = month(); }
        return u.usage;
    }

    public boolean exceeded(String owner) {
        long limit = app.cfg.monthlyTokenLimit();
        if (limit <= 0) return false;
        return app.db.tx(() -> { User u = app.db.s().users.get(owner); if (u == null) return false; Usage g = roll(u); return g.inTokens + g.outTokens >= limit; });
    }

    public void record(String owner, long in, long out) {
        long limit = app.cfg.monthlyTokenLimit();
        String[] alert = new String[2];
        app.db.tx(() -> {
            User u = app.db.s().users.get(owner);
            if (u == null) return;
            Usage g = roll(u);
            g.inTokens += in; g.outTokens += out;
            long total = g.inTokens + g.outTokens;
            if (limit > 0 && total >= limit && !g.blocked) { g.blocked = true; alert[0] = "Limite de IA do mês atingido"; alert[1] = "O atendimento automático foi pausado até o mês virar. As conversas novas vão para a equipe."; }
            else if (limit > 0 && total >= limit * 0.8 && !g.warned) { g.warned = true; alert[0] = "Você usou 80% da IA do mês"; alert[1] = "Se chegar ao limite, o atendimento automático pausa até o mês virar."; }
        });
        app.metrics.add("nexo_ai_tokens_total{dir=\"in\"}", in); app.metrics.add("nexo_ai_tokens_total{dir=\"out\"}", out);
        if (alert[0] != null) app.notifier.notify(owner, "budget", alert[0], alert[1], null, true);
    }

    public void countReply(String owner) { app.db.tx(() -> { User u = app.db.s().users.get(owner); if (u != null) roll(u).replies++; }); }

    public Map<String, Object> view(String owner) {
        long limit = app.cfg.monthlyTokenLimit();
        return app.db.tx(() -> {
            User u = app.db.s().users.get(owner);
            Usage g = roll(u);
            long total = g.inTokens + g.outTokens;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("month", g.month); m.put("inTokens", g.inTokens); m.put("outTokens", g.outTokens); m.put("replies", g.replies);
            m.put("limit", limit); m.put("percent", limit > 0 ? Math.min(100, Math.round(total * 100.0 / limit)) : null); m.put("blocked", g.blocked);
            double usd = g.inTokens / 1e6 * app.cfg.priceInPerMillion() + g.outTokens / 1e6 * app.cfg.priceOutPerMillion();
            m.put("estimatedUsd", Math.round(usd * 100) / 100.0);
            return m;
        });
    }
}
