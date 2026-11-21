package br.com.nexo;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Entidades guardadas no banco. Campos públicos para o Json salvar e ler sem código extra. Horários em milissegundos (epoch). */
public final class Models {
    private Models() {}

    public static class Avatar { public String kind; public String uri; public String id; }

    public static class Onboarding {
        public boolean dismissed;
        public Map<String, Boolean> tested = new LinkedHashMap<>(); // agentes já testados no chat
    }

    public static class User {
        public String document, type, name, email, company, birthDate;
        public String hash;                // pbkdf2$iterações$sal$hash
        public long createdAt;
        public int failedLogins;
        public long lockedUntil;
        public Avatar avatar;
        public Onboarding onboarding = new Onboarding();
        public Notify notify = new Notify();
        public List<String> pushTokens = new ArrayList<>();
        public String icsToken;            // segredo do link do calendário (ICS)
        public String hookUrl, hookSecret; // webhook de saída para CRM
        public String hookLast;            // resultado da última entrega (ex.: "200" ou "falhou: ...")
        public long hookLastAt;
        public Usage usage = new Usage();
        public String plan;                // id do plano; null = plano padrão
        public long planSince;
        public List<PlanEvent> planHistory = new ArrayList<>();
        public PlanAlerts planAlerts = new PlanAlerts();
    }

    public static class PlanEvent { public long at; public String from, to, by; }
    /** Avisos de conversas já enviados neste mês (para não repetir). */
    public static class PlanAlerts { public String month; public boolean warned, over; }

    public static class Notify { public boolean email = true, push = true; }

    /** Consumo de IA do mês corrente (tokens), para limite e custo. */
    public static class Usage { public String month; public long inTokens, outTokens; public int replies; public boolean warned, blocked; }

    public static class Notif {
        public String id, owner, type, title, text, ref;
        public long at;
        public boolean read;
    }

    public static class Session {
        public String id, document, device;
        public long createdAt, lastSeen, expiresAt;
    }

    public static class Reset {
        public String document, salt, codeHash, tokenHash;
        public long expires;
        public int tries;
    }

    public static class Slots {
        public List<Integer> days = new ArrayList<>();
        public int start = 9, end = 18, step = 60;
    }

    /** Exceção de agenda: dia fechado ou com horário especial. */
    public static class Exc { public String date, note; public boolean closed = true; public Integer start, end; }
    public static class Reminders { public boolean enabled = true; public int hoursBefore = 24; }
    /** Reuniões por vídeo: a IA agenda quando o cliente pede. link = sala fixa usada quando não há Google Agenda ligado. */
    public static class Meetings { public boolean enabled = true; public String link; }

    public static class Agent {
        public String id, owner, name, company, area, prompt, contact;
        public String role;                   // função na empresa (ex.: "Atendente de suporte"), definida na criação
        public String status = "draft";       // draft | active | paused
        public String connection = "close";   // close | connecting | open
        public String phone;
        public String instance;               // nome da instância no provedor de WhatsApp
        public String webhookSecret;
        public Slots slots;
        public boolean closeHolidays = true;
        public List<Exc> exceptions = new ArrayList<>();
        public Reminders reminders = new Reminders();
        public Meetings meetings = new Meetings();
        public List<String> ignoreNumbers = new ArrayList<>();
        public long createdAt, updatedAt, connectingAt;
    }

    public static class Version { public String id, agentId, owner, text, note; public long at; }

    public static class Msg {
        public long at;
        public String w;                     // c = cliente, s = agente, h = atendente humano
        public String text;
        public List<String> note;            // ação da IA: [rótulo, detalhe, quantidade?]
        public Msg() {}
        public Msg(long at, String w, String text) { this.at = at; this.w = w; this.text = text; }
    }

    public static class Conversation {
        public String id, key, agentId, owner, contact, name, channel;   // channel: whatsapp | teste
        public String outcome = "andamento";                              // andamento | agendou | registro | resolvida
        public long startedAt, updatedAt;
        public boolean handoff, awaitingHuman;   // atendente humano assumiu / cliente escreveu e ninguém respondeu ainda
        public List<Msg> msgs = new ArrayList<>();
    }

    public static class Req {
        public String id, owner, agentId, conv, kind, title, text, status = "open", key;   // kind: pergunta | reclamacao | pedido
        public int n = 1;
        public long createdAt, updatedAt;
    }

    public static class Appt {
        public String id, owner, agentId, conv, name, service, status = "booked";    // booked | cancelled
        public long start, createdAt, remindedAt;
        public String confirm;               // null | pending | yes
        public String kind;                  // null/atendimento | reuniao
        public String meetUrl, eventId, topic, email, phone;   // reunião: link da chamada, evento no Google Agenda, assunto, contato do cliente
        public int durMin;                   // 0 = usa a duração do horário do agente
    }

    public static class Lead {
        public String id, owner, agentId, conv, name, interest, temperature, notes;
        public long at;
    }

    public static class Doc { public String id, owner, agentId, conv, title, content; public long at; }

    public static class Event {
        public String type, owner, agentId, service;   // booked | rescheduled | cancelled
        public long at, when;                          // at = quando aconteceu; when = horário do atendimento marcado
    }
}
