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
        public String plan;                // id do plano; null = conta antiga, segue o DEFAULT_PLAN
        public long planSince;
        public List<PlanEvent> planHistory = new ArrayList<>();
        public PlanAlerts planAlerts = new PlanAlerts();
    }

    public static class PlanEvent { public long at; public String from, to, by; }
    /** Situação do plano (coluna plan_alerts): avisos já enviados no mês, assinatura em vigor e o upgrade que espera pagamento ou resposta da equipe. */
    public static class PlanAlerts { public String month; public boolean warned, over; public PlanSub sub, pending; public int intro; }   // intro = mensalidades já pagas (o preço de entrada vale só para as primeiras)
    /** Assinatura de um plano pago. id null = combinada com a equipe (sem cobrança automática). */
    public static class PlanSub {
        public String id, customer, plan, billing, payUrl;      // id e cliente no Asaas; billing: mensal | anual; payUrl: fatura em aberto
        public String next;                                     // plano menor que passa a valer no próximo pagamento
        public long at, until, cents;                           // criada em; paga até; valor de cada renovação
        public long firstCents, cycleCents;                     // primeira cobrança, já com o desconto do plano anterior; valor cheio do ciclo atual
        public boolean cancelled, late;                         // não renova (vale até o fim do período pago); renovação vencida
        public List<String> payments = new ArrayList<>();       // cobranças já contadas (o webhook pode repetir)
    }

    public static class Notify { public boolean email = true, push = true; }

    /** Consumo de IA do mês corrente (tokens), para limite e custo. */
    public static class Usage { public String month; public long inTokens, outTokens; public int replies, searches; public boolean warned, blocked; }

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
    public static class Meetings { public boolean enabled = false; public String link; }   // desligado até o dono ligar (sem Google Agenda nem sala fixa a reunião sairia sem link)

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
        public Appt sandboxAppt;                 // teste do painel: horário de mentira, fora da Agenda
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

    // ------------------------------------------------------------------ Íris (assistente fixa) e reuniões
    public static class IrisLink { public String type, id, label; public IrisLink() {} IrisLink(String type, String id, String label) { this.type = type; this.id = id; this.label = label; } }   // type: doc | empresa | reuniao
    public static class IrisMsg {
        public long at; public String w, text;                 // w: u = usuário, i = Íris
        public boolean failed;                                 // a Íris não conseguiu responder: a tela oferece tentar de novo
        public List<IrisLink> links = new ArrayList<>();
        public IrisMsg() {} IrisMsg(long at, String w, String text) { this.at = at; this.w = w; this.text = text; }
    }
    /** Uma conversa por empresa, mais a geral (prospectId null). */
    public static class IrisChat { public String id, owner, prospectId; public List<IrisMsg> msgs = new ArrayList<>(); public long updatedAt; }
    /** kind: modelo (arquivo enviado, nunca alterado) | documento. file = .docx em base64, quando o original é Word. */
    public static class IrisDoc { public String id, owner, prospectId, sourceId, title, kind, content, file; public List<String> changes = new ArrayList<>(); public long at, updatedAt; }
    /** Reunião marcada pelo usuário ou pela Íris. */
    /** Google Agenda conectado pela pessoa. token = acesso contínuo, criptografado. */
    public static class GoogleLink { public String owner, email, token; public boolean broken; public long at; }
    public static class Meeting { public String id, owner, prospectId, title, place, notes, status = "marcada"; public long startAt, createdAt, updatedAt; public int durMin = 60;
        Meeting copy() { Meeting m = new Meeting(); m.id = id; m.owner = owner; m.prospectId = prospectId; m.title = title; m.place = place; m.notes = notes; m.status = status; m.startAt = startAt; m.createdAt = createdAt; m.updatedAt = updatedAt; m.durMin = durMin; return m; } }

    // ------------------------------------------------------------------ Radar: empresas para vender sites
    /** Um pacote da nossa tabela de preços (a IA de vendas só usa estes valores). */
    public static class PriceItem {
        public String name, description; public long cents;
        public long todayCents;                      // preço para fechar hoje (0 = sem condição do dia)
        public PriceItem() {}
        PriceItem(String name, long cents, long todayCents, String description) { this.name = name; this.cents = cents; this.todayCents = todayCents; this.description = description; }
    }

    public static class RadarConfig {
        public String agentId;                       // agente (número de WhatsApp) que faz a venda
        public String agency = "", sender = "";      // nome da nossa empresa e de quem assina a mensagem
        // tabela inicial (você muda na configuração do Radar): cada serviço R$ 450, fechando no dia R$ 400
        public List<PriceItem> prices = new ArrayList<>(List.of(
            new PriceItem("Site profissional", 45000, 40000, "site moderno para celular e computador, com fotos, serviços, mapa e botão de WhatsApp"),
            new PriceItem("Automação de atendimento no WhatsApp", 45000, 40000, "assistente virtual que responde os clientes na hora, 24 horas, tira dúvidas e agenda horários")));
        public List<String> paymentMethods = new ArrayList<>(List.of("Pix"));
        public boolean onlyRadar = true;             // o agente de vendas só responde empresas que o Radar contatou
        public String pixKey, pixName, pixCity;      // Pix direto na sua chave (sem intermediário), quando não há Asaas
        public String offer = "";                    // o que você vende (última oferta usada na busca)
        public String pitch = "";                    // prazo, forma de pagamento, portfólio, garantia…
        public boolean priceInFirstMessage;          // mostrar o "a partir de" já na primeira mensagem
        public int dailyLimit = 20;                  // primeiras mensagens por dia
        public int startHour = 9, endHour = 18;      // horário comercial para o primeiro contato
        public List<Integer> days = new ArrayList<>(List.of(1, 2, 3, 4, 5));
        // negociação: o que a IA de vendas pode conceder (ela nunca passa disso; o servidor confere cada oferta)
        public int maxDiscountPct;                   // 0 = sem desconto
        public boolean discountCashOnly = true;      // desconto só à vista
        public int installments = 1;                 // parcelas sem juros (1 = só à vista)
        public int deliveryDays;                     // prazo de entrega em dias úteis (0 = não informar)
        public List<String> bonuses = new ArrayList<>();   // concessões no lugar de desconto (ex.: "1 mês de manutenção grátis")
        public int offerValidDays = 3;               // validade das ofertas especiais
    }

    /** Negociação com uma empresa do Radar: a melhor oferta feita e o fechamento. */
    public static class Deal {
        public String item, bonus, buyer, email, payment;
        public long cents, fullCents, at, validUntil, acceptedAt;
        public int discountPct, installments = 1, offers, rulesStep, concessions, noNeed;
        public boolean today;                       // condição "fechando hoje" (vale até 23:59 do dia)
        // cobrança gerada pela IA
        public String payMethod, payToken, payId, payLink, payCode, payLine, buyerDoc;   // pix | boleto; token da página /pagar; id no Asaas; link; copia e cola; linha digitável
        public long payCents, payAt, paidAt, receiptAt;   // receiptAt: a empresa mandou o comprovante (você confere e confirma)
        public String receiptKind;
    }

    public static class RadarSearch {
        public String id, cidade, bairro, nicho, status = "running", error;   // running | done | error
        public int found, added, noSite, outdated, ok, skipped;
        // busca por pedido em texto livre
        public String pedido, oferta, igMode;
        public List<String> criterios = new ArrayList<>(), avisos = new ArrayList<>();
        public int match, maybe, no;
        public long at, doneAt;
    }

    /** Estado do Radar de uma conta. */
    public static class RadarState {
        public String owner;
        public RadarConfig config = new RadarConfig();
        public List<RadarSearch> searches = new ArrayList<>();
        public List<String> optOuts = new ArrayList<>();      // números que pediram para não receber mais mensagens
        public List<Long> sentLog = new ArrayList<>();        // horários dos primeiros contatos (limite diário)
    }

    /** Chamadas ao Google Places no mês (chave "2026-12|text"), para ficar dentro da cota gratuita. */
    public static class UsageRow { public String key; public int n; }

    /** Foto real: do site da empresa ou do Google (com autoria, exibida junto da foto). */
    public static class Photo { public String src, url, ref, author, authorUri; public boolean own; }
    public static class Service { public String name, price; }     // price exatamente como apareceu na fonte (ex.: "R$ 150"); null = sem preço

    /** O quanto a empresa combina com o pedido da busca. match: sim | conferir | nao. offer: o que será oferecido a ela. */
    public static class Fit { public String match, pedido, offer; public int score; public List<String> reasons = new ArrayList<>(); }

    public static class Prospect {
        public String id, owner, searchId, placeId;
        public String name, nicho, cidade, bairro, address, phone, whatsapp, website, mapsUrl, primaryType, hours;
        public Double rating; public int reviews;
        public boolean inBairro = true;
        public String siteStatus = "pendente";      // pendente | sem_site | so_redes | fora_do_ar | ultrapassado | ok
        public int siteScore;                       // 0–100: quanto maior, mais o site precisa de um novo
        public List<String> siteIssues = new ArrayList<>();
        public List<Photo> photos = new ArrayList<>();
        public long photosAt;
        // pesquisa feita pela IA de vendas
        public String summary, headline, subheadline, about, logo, color, instagram, facebook, email;
        public List<Service> services = new ArrayList<>();
        public List<String> highlights = new ArrayList<>();
        public long researchedAt;
        public String slug;                         // endereço público do protótipo: /p/{slug}
        public String message;                      // primeira mensagem (rascunho que você aprova)
        public String status = "novo";              // novo | preparando | pronto | enviado | respondeu | negociando | fechou | perdido | descartado | nao_contatar
        public String agentId, convId, notes, error;
        public long createdAt, updatedAt, sentAt, repliedAt;
        public Fit fit;                             // null = busca antiga, só por site
        public Deal deal;                           // negociação (ofertas feitas pela IA de vendas e fechamento)
        boolean optOut() { return "nao_contatar".equals(status); }
    }
}
