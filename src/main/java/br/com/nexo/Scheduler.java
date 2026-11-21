package br.com.nexo;

import br.com.nexo.Models.*;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/** Tarefas periódicas: lembretes de horário (com pedido de confirmação). */
public final class Scheduler {
    private static final String[] DOW = {"domingo", "segunda", "terça", "quarta", "quinta", "sexta", "sábado"};
    private final App app;
    private final Db db;
    private long tick;

    public Scheduler(App app) { this.app = app; this.db = app.db; }

    public void start() {
        Thread.ofPlatform().daemon().name("scheduler").start(() -> {
            while (true) {
                try { Thread.sleep(60_000); } catch (InterruptedException e) { return; }
                long now = System.currentTimeMillis();
                try { reminders(now); } catch (Exception e) { System.err.println("[lembretes] " + e); }
                if (tick % 2 == 0) { try { watchConnections(); } catch (Exception e) { System.err.println("[conexão] " + e); } }
                tick++;
                if (app.cfg.backupEveryMin() > 0 && tick % app.cfg.backupEveryMin() == 0) {
                    try { var f = app.backup.run(false); if (f != null) System.out.println("[backup] " + f); } catch (Exception e) { System.err.println("[backup] falhou: " + e); app.alert("Backup falhou: " + e.getMessage()); }
                }
            }
        });
    }

    /** Confere se os WhatsApps que estavam conectados continuam; se caiu, pausa o agente e avisa o dono (reconectar exige ler o QR de novo). Devolve quantos caíram. */
    public int watchConnections() {
        List<Agent> open = db.read(() -> db.s().agents.values().stream().filter(a -> a.connection.equals("open")).toList());
        int dropped = 0;
        for (Agent a : open) {
            String[] st;
            try { st = app.wa.state(a); } catch (Exception e) { continue; }       // o provedor ficou fora do ar: não conclui nada
            if (st[0].equals("open")) continue;
            boolean was = db.tx(() -> {
                Agent cur = db.s().agents.get(a.id);
                if (cur == null || !cur.connection.equals("open")) return false;
                cur.connection = "close"; if (cur.status.equals("active")) cur.status = "paused";
                return true;
            });
            if (!was) continue;
            dropped++;
            app.metrics.inc("nexo_whatsapp_disconnects_total");
            app.notifier.notify(a.owner, "connection", "O WhatsApp de " + a.name + " desconectou", "O atendimento foi pausado. Abra o agente e leia o QR code de novo para voltar.", a.id, true);
        }
        return dropped;
    }

    private record Job(Agent agent, Appt appt, Conversation conv) {}

    /** Envia os lembretes que já estão na hora. Público para os testes chamarem com um relógio próprio. */
    public int reminders(long now) {
        List<Job> jobs = new ArrayList<>();
        db.tx(() -> {
            for (Appt a : db.s().appts.values()) {
                if (!a.status.equals("booked") || a.remindedAt != 0 || a.start <= now) continue;
                Agent ag = db.s().agents.get(a.agentId);
                if (ag == null || !ag.status.equals("active") || !ag.connection.equals("open") || !ag.reminders.enabled) continue;
                if (a.start - now > ag.reminders.hoursBefore * 3_600_000L) continue;
                Conversation c = db.s().conversations.get(a.conv);
                if (c == null || !c.channel.equals("whatsapp") || ag.ignoreNumbers.contains(c.contact)) continue;
                a.remindedAt = now; a.confirm = "pending";     // marca antes de enviar: nunca manda duas vezes
                jobs.add(new Job(ag, a, c));
            }
        });
        int sent = 0;
        for (Job j : jobs) {
            ZonedDateTime t = Instant.ofEpochMilli(j.appt.start).atZone(app.zone);
            String first = j.appt.name == null ? "" : j.appt.name.split("\\s+")[0];
            boolean meeting = "reuniao".equals(j.appt.kind);
            String text = "Oi" + (first.isEmpty() ? "" : ", " + first) + "! Lembrete: " + (meeting ? "sua reunião (" + j.appt.service + ") é " : "você tem " + j.appt.service + " ") + DOW[t.getDayOfWeek().getValue() % 7] + " (" + t.format(DateTimeFormatter.ofPattern("dd/MM")) + ") às " + t.format(DateTimeFormatter.ofPattern("HH:mm")) + "." + (meeting && j.appt.meetUrl != null ? "\n\nLink da chamada: " + j.appt.meetUrl : "") + "\n\nResponda 1 para confirmar ou 2 para cancelar.";
            try {
                app.wa.send(j.agent, j.conv.contact, text);
                db.tx(() -> { j.conv.msgs.add(new Msg(System.currentTimeMillis(), "s", text)); j.conv.msgs.get(j.conv.msgs.size() - 1).note = List.of("Enviou lembrete", t.format(DateTimeFormatter.ofPattern("dd/MM HH:mm"))); j.conv.updatedAt = System.currentTimeMillis(); });
                sent++; app.metrics.inc("nexo_reminders_sent_total");
            } catch (Exception e) {
                System.err.println("[lembretes] falha ao enviar para " + j.conv.contact + ": " + e.getMessage());
                db.tx(() -> { j.appt.remindedAt = 0; j.appt.confirm = null; });   // tenta de novo no próximo minuto
            }
        }
        return sent;
    }
}
