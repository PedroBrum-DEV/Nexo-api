package br.com.nexo;

import br.com.nexo.Models.*;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Como a IA de vendas negocia com a empresa que respondeu ao Radar.
 *
 * A política (desconto máximo, parcelas, bônus, validade) é sua, na configuração do Radar. A IA nunca escreve um valor
 * com desconto por conta própria: ela chama make_offer, o servidor confere a política, faz a conta e devolve o texto exato.
 * Cada oferta fica guardada na empresa (Prospect.deal), então a IA sabe o que já ofereceu e nunca piora uma oferta feita.
 * Sem modelo de IA, {@link #rules} negocia o básico (preço, "tá caro", "vou pensar", prazo, fechamento) e passa o resto para você.
 */
final class Negotiation {
    private Negotiation() {}

    private static final String[] DOW = {"segunda", "terça", "quarta", "quinta", "sexta", "sábado", "domingo"};

    static String money(long c) { return RadarApi.money(c); }

    /** Parcela com centavos arredondados para cima (a soma nunca fica abaixo do preço). */
    static long parcel(long cents, int n) { return (cents + n - 1) / n; }

    static long discounted(long cents, int pct) { return Math.round(cents * (100 - pct) / 100.0 / 100.0) * 100; }   // arredonda para reais inteiros

    static PriceItem item(RadarConfig cf, String name) {
        if (cf.prices.isEmpty()) return null;
        if (name == null || name.isBlank()) return cf.prices.get(0);
        String n = InsightsApi.fold(name).replaceAll("[^a-z0-9 ]", " ").strip();
        for (PriceItem x : cf.prices) if (InsightsApi.fold(x.name).equals(n)) return x;
        for (PriceItem x : cf.prices) { String f = InsightsApi.fold(x.name); if (f.contains(n) || n.contains(f)) return x; }
        return null;
    }

    static String validUntil(long ms, ZoneId z) {
        LocalDate d = java.time.Instant.ofEpochMilli(ms).atZone(z).toLocalDate();
        return DOW[d.getDayOfWeek().getValue() - 1] + ", " + d.format(DateTimeFormatter.ofPattern("dd/MM"));
    }

    /** Tabela com as contas já feitas, para a IA não errar a matemática. */
    static String sheet(RadarConfig cf) {
        StringBuilder b = new StringBuilder();
        for (PriceItem x : cf.prices) {
            b.append("- ").append(x.name).append(": ").append(money(x.cents));
            if (cf.installments > 1) b.append(" (ou ").append(cf.installments).append("x de ").append(money(parcel(x.cents, cf.installments))).append(" sem juros)");
            if (x.description != null && !x.description.isBlank()) b.append(" — o que é: ").append(x.description);
            if (x.todayCents > 0) b.append(". Condição para fechar hoje: ").append(money(x.todayCents)).append(" (só via make_offer com today=true, como argumento de fechamento; não abra a conversa com ela)");
            b.append("\n");
        }
        return b.toString();
    }

    static String payments(RadarConfig cf) {
        List<String> l = (cf.paymentMethods == null || cf.paymentMethods.isEmpty() ? List.of("Pix") : cf.paymentMethods).stream()
            .map(x -> x.equalsIgnoreCase("pix") ? "Pix" : x.toLowerCase(Locale.ROOT)).toList();
        String j = l.size() == 1 ? l.get(0) : String.join(", ", l.subList(0, l.size() - 1)) + " ou " + l.get(l.size() - 1);
        return j;
    }

    /** O que a IA pode conceder, sem revelar números-limite. */
    static String policy(RadarConfig cf) {
        StringBuilder b = new StringBuilder();
        b.append("Formas de pagamento aceitas: ").append(payments(cf)).append(cf.installments > 1 ? "; à vista ou em até " + cf.installments + "x sem juros" : ", à vista").append(". Não ofereça outras.\n");
        if (cf.deliveryDays > 0) b.append("Prazo de entrega: ").append(cf.deliveryDays).append(" dias úteis depois da aprovação do conteúdo.\n");
        if (!cf.bonuses.isEmpty()) b.append("Bônus que você pode oferecer (um de cada vez, no lugar de desconto): ").append(String.join("; ", cf.bonuses)).append(".\n");
        if (cf.maxDiscountPct > 0) b.append("Desconto: existe uma margem pequena").append(cf.discountCashOnly ? ", só para pagamento à vista" : "")
            .append(". Nunca diga o tamanho da margem nem que existe um limite. Desconto só pela ferramenta make_offer.\n");
        else b.append("Desconto: não damos desconto. Negocie com parcelamento e bônus.\n");
        b.append("Ofertas valem ").append(cf.offerValidDays).append(cf.offerValidDays == 1 ? " dia" : " dias").append(" (validade real: pode citar).\n");
        return b.toString();
    }

    static String state(Deal d, ZoneId z) {
        if (d == null || d.offers == 0 && d.acceptedAt == 0) return "Nenhuma oferta especial feita até agora.";
        StringBuilder b = new StringBuilder("Oferta já feita (não piore e não repita como se fosse nova): ").append(describe(d, z)).append(".");
        if (d.acceptedAt > 0) b.append(" A empresa ACEITOU: a equipe está cuidando do contrato e do pagamento.");
        return b.toString();
    }

    static String describe(Deal d, ZoneId z) {
        StringBuilder b = new StringBuilder(d.item).append(" por ").append(money(d.cents));
        if (d.installments > 1) b.append(" em ").append(d.installments).append("x de ").append(money(parcel(d.cents, d.installments)));
        else b.append(" à vista");
        if (d.today) b.append(" (condição para fechar hoje; o normal é ").append(money(d.fullCents)).append(")");
        else if (d.discountPct > 0) b.append(" (").append(d.discountPct).append("% de desconto sobre ").append(money(d.fullCents)).append(")");
        if (d.bonus != null) b.append(" + ").append(d.bonus);
        if (d.today && d.acceptedAt == 0) b.append(", válida só hoje");
        else if (d.validUntil > 0 && d.acceptedAt == 0) b.append(", válida até ").append(validUntil(d.validUntil, z));
        return b.toString();
    }

    /** O roteiro de negociação que vai no prompt. */
    static final String PLAYBOOK = """
        Seu trabalho é fazer a empresa PERCEBER que precisa do site ou da automação. Quem percebe a necessidade compra sozinho; quem é empurrado some. Por isso, pergunte mais do que afirma, e deixe a pessoa chegar à conclusão.

        Como conduzir (uma etapa por mensagem, sem pular para o preço):
        1. Situação: entenda como é hoje. "Hoje os clientes chegam mais por indicação, Instagram ou Google?" "Quem responde o WhatsApp quando você está atendendo?"
        2. Problema: ajude a pessoa a enxergar o que escapa. "Quando alguém procura [nicho] no [bairro] no Google, quem aparece?" "E as mensagens que chegam à noite ou enquanto você está com cliente, quanto tempo esperam?"
        3. Consequência: faça ela dimensionar a perda com os números DELA (nunca invente números): "Se um ou dois clientes por semana desistem porque não acharam você ou não tiveram resposta, quanto isso dá no mês?" Se ela disser, por exemplo, que um cliente vale R$ 60, faça a conta junto: 2 por semana são uns R$ 480 por mês, mais do que o serviço custa uma vez só.
        4. Necessidade: deixe ela dizer o benefício ("então ajudaria aparecer no Google", "seria bom não perder quem chama à noite"). Concorde e só então apresente a solução.
        5. Solução certa para a dor certa:
           - Não é achada / site antigo / só Instagram → Site profissional. Use a prévia como prova: "o site que você viu já está pronto, é só aprovar".
           - Perde mensagens / demora para responder / agenda tudo na mão → Automação de atendimento no WhatsApp. Prova viva: esta própria conversa é feita pela nossa automação (diga isso com naturalidade quando falar dela).
           - As duas dores → ofereça os dois serviços, cada um com o seu preço.
        6. Preço com confiança, depois do valor: diga o preço normal e o que inclui. A condição para fechar hoje é o seu argumento de fechamento: use-a quando a pessoa demonstrar interesse e hesitar, ou quando pedir desconto.
        7. Objeções (acolha, pergunte, responda com o que ela mesma disse):
           - "Não preciso" / "está bom assim": uma pergunta só, sem insistir: "Entendo! Só por curiosidade, quando alguém procura [nicho] no [bairro] pelo Google, você sabe se te encontra?" Se repetir que não quer, agradeça e encerre.
           - "Tá caro": compare com o que ela perde por mês (números dela) ou com o valor de 1 ou 2 clientes. Depois use a condição de hoje.
           - "Vou pensar": "Claro! O que ficou de dúvida: o valor, como funciona ou o prazo?" Resolva a dúvida e lembre que a condição de hoje vale só hoje.
           - "Já tenho Instagram": o Instagram fala com quem já segue; o site aparece para quem ainda não conhece e está procurando no Google agora.
           - "Já tenho site": cite um problema real que encontramos nele.
           - "Um conhecido faz / eu mesmo faço": a prévia já está pronta, com prazo e suporte; ela não precisa gastar o tempo dela.
           - "Sem tempo": justamente: a gente faz tudo e a automação devolve tempo; ela só aprova.
           - "Manda proposta": resuma ali mesmo (serviço, valor, forma de pagamento) e pergunte se pode seguir.
        8. Concessões em degraus, uma por mensagem, sempre pedindo o fechamento em troca. Qualquer valor diferente da tabela (condição de hoje, desconto, bônus, parcelas) só existe depois de make_offer: use exatamente o texto que a ferramenta devolver. Se ela recusar, não ofereça.
        9. Fechamento: diante de sinal de compra, proponha fechar e diga que já manda a cobrança (ex.: "Fechamos? Já te mando o Pix aqui."). Se houver mais de uma forma de pagamento, ofereça as duas. Quando aceitar, use close_deal e, em seguida, create_payment. Se a ferramenta pedir nome e CPF/CNPJ de quem paga, peça e chame de novo. Envie o link e o código exatamente como a ferramenta devolver e peça o comprovante aqui na conversa (foto ou PDF). Se a empresa disser que pagou sem mandar o comprovante, peça o comprovante. Nunca diga que o pagamento foi confirmado: quem confirma é a equipe, depois de conferir. Nunca escreva chave Pix, código ou linha digitável por conta própria, nunca peça dados de cartão.
        10. Estilo e ética: 1 a 3 frases por mensagem, tom de conversa de WhatsApp, uma pergunta por vez, espelhe o jeito da pessoa. Persuasão honesta: nada de inventar números, clientes, depoimentos ou escassez; a única urgência é a condição real de hoje. Se a pessoa disser não com clareza, respeite.
        """;

    /** Roteiro para qualquer oferta que não seja site ou automação. */
    static final String PLAYBOOK_GENERIC = """
        Como conduzir (uma etapa por mensagem, uma pergunta por vez):
        1. Entenda como a empresa faz hoje e se existe um problema que a nossa oferta resolve.
        2. Se existir, ajude a pessoa a dizer com as palavras dela o que ganharia. Use só os números que ela contar.
        3. Explique a oferta em 1 ou 2 frases, ligada ao que ela disse. Não prometa resultado.
        4. Preço: só o que está na tabela. Sem tabela para esta oferta, diga que a equipe envia a proposta e use request_human.
        5. Objeções: acolha, tire a dúvida e não insista. Se a oferta não servir para a empresa, diga isso com honestidade.
        6. Desconto, bônus, parcelas ou condição de hoje só existem depois de make_offer: use exatamente o texto devolvido.
        7. Quando ela aceitar, use close_deal e depois create_payment. Envie o link e o código como a ferramenta devolver e peça o comprovante. Quem confirma o pagamento é a equipe. Nunca escreva chave Pix por conta própria nem peça dados de cartão.
        8. Estilo: 1 a 3 frases, tom de conversa. Nada de números, clientes, depoimentos ou urgência inventados. Se a pessoa disser não, agradeça e encerre.
        """;

    // ------------------------------------------------------------------ ferramentas
    static Map<String, Object> offerDef() {
        return Map.of("name", "make_offer", "description",
            "Registra uma condição especial para a empresa (desconto, bônus ou parcelamento) e devolve o texto exato com o valor calculado. Use antes de citar qualquer valor diferente da tabela. O servidor recusa o que estiver fora da política.",
            "input_schema", Map.of("type", "object", "required", List.of("item"), "properties", Map.of(
                "item", Map.of("type", "string", "description", "Nome do pacote da tabela"),
                "discount_pct", Map.of("type", "integer", "description", "Desconto em % (0 se não houver)"),
                "bonus", Map.of("type", "string", "description", "Um dos bônus permitidos, exatamente como está na lista (opcional)"),
                "installments", Map.of("type", "integer", "description", "Número de parcelas (1 = à vista)"),
                "today", Map.of("type", "boolean", "description", "true = condição para fechar hoje (preço do dia da tabela, vale até 23:59)"))));
    }

    static Map<String, Object> payDef() {
        return Map.of("name", "create_payment", "description",
            "Gera a cobrança do valor fechado (Pix ou boleto) e devolve o link e o código para enviar à empresa. Use depois de close_deal. O valor vem da negociação, não de você.",
            "input_schema", Map.of("type", "object", "required", List.of("method"), "properties", Map.of(
                "method", Map.of("type", "string", "enum", List.of("pix", "boleto")),
                "buyer_name", Map.of("type", "string", "description", "Nome de quem paga (pessoa ou empresa)"),
                "cpf_cnpj", Map.of("type", "string", "description", "CPF ou CNPJ de quem paga (obrigatório para boleto)"),
                "email", Map.of("type", "string", "description", "E-mail (opcional)"))));
    }

    static Map<String, Object> closeDef() {
        return Map.of("name", "close_deal", "description",
            "A empresa aceitou fechar. Registra o fechamento com a última oferta (ou o preço da tabela), avisa a equipe e passa a conversa para ela enviar contrato e pagamento.",
            "input_schema", Map.of("type", "object", "required", List.of("item"), "properties", Map.of(
                "item", Map.of("type", "string", "description", "Pacote escolhido"),
                "buyer", Map.of("type", "string", "description", "Nome do responsável, se já informou"),
                "email", Map.of("type", "string", "description", "E-mail para o contrato, se já informou"))));
    }

    /** Executa make_offer sobre a negociação (deal pode ser de verdade ou do treino). */
    static String offer(Deal d, RadarConfig cf, Map<String, Object> in, ZoneId z) {
        PriceItem it = item(cf, in.get("item") instanceof String s ? s : null);
        if (it == null) return "Recusado: pacote não está na tabela. Pacotes: " + String.join(", ", cf.prices.stream().map(x -> x.name).toList()) + ".";
        int pct = in.get("discount_pct") instanceof Number n ? n.intValue() : 0;
        int inst = in.get("installments") instanceof Number n ? Math.max(1, n.intValue()) : 1;
        String bonus = in.get("bonus") instanceof String s && !s.isBlank() ? s.strip() : null;
        if (pct < 0 || Boolean.TRUE.equals(in.get("today"))) pct = 0;
        if (pct > cf.maxDiscountPct) return cf.maxDiscountPct == 0 ? "Recusado: não damos desconto. Ofereça parcelamento ou um bônus." : "Recusado: esse desconto não é possível. Não ofereça. Tente um valor menor, parcelamento ou bônus.";
        if (pct > 0 && cf.discountCashOnly && inst > 1) return "Recusado: desconto só vale à vista. Ofereça o desconto à vista OU o parcelamento sem desconto.";
        if (inst > Math.max(1, cf.installments)) return "Recusado: parcelamos em no máximo " + Math.max(1, cf.installments) + "x.";
        if (bonus != null) {
            String fb = InsightsApi.fold(bonus);
            String ok = cf.bonuses.stream().filter(x -> InsightsApi.fold(x).equals(fb) || InsightsApi.fold(x).contains(fb) || fb.contains(InsightsApi.fold(x))).findFirst().orElse(null);
            if (ok == null) return cf.bonuses.isEmpty() ? "Recusado: não há bônus para oferecer." : "Recusado: bônus fora da lista. Permitidos: " + String.join("; ", cf.bonuses) + ".";
            bonus = ok;
        }
        boolean today = Boolean.TRUE.equals(in.get("today"));
        if (today && it.todayCents <= 0) return "Recusado: " + it.name + " não tem condição para fechar hoje.";
        long price = today ? Math.min(it.todayCents, discounted(it.cents, pct)) : discounted(it.cents, pct);
        if (today) pct = (int) Math.round((it.cents - price) * 100.0 / it.cents);
        // nunca piora uma oferta ainda válida para o mesmo pacote (preço maior ou bônus retirado)
        boolean valid = d.validUntil == 0 || d.validUntil > System.currentTimeMillis();
        if (d.offers > 0 && valid && it.name.equals(d.item) && (price > d.cents || (d.bonus != null && bonus == null && price >= d.cents))) {
            return "Recusado: a empresa já recebeu uma oferta melhor (" + describe(d, z) + "). Mantenha essa.";
        }
        d.item = it.name; d.fullCents = it.cents; d.cents = price; d.discountPct = pct; d.installments = inst; d.bonus = bonus; d.offers++; d.today = today;
        d.at = System.currentTimeMillis();
        d.validUntil = (today ? LocalDate.now(z) : LocalDate.now(z).plusDays(Math.max(1, cf.offerValidDays))).atTime(23, 59).atZone(z).toInstant().toEpochMilli();
        return "Oferta registrada. Diga à empresa exatamente estes valores: " + describe(d, z) + ".";
    }

    static String close(Deal d, RadarConfig cf, Map<String, Object> in, ZoneId z) {
        PriceItem it = item(cf, in.get("item") instanceof String s ? s : null);
        if (it == null && d.offers == 0) return "Recusado: pacote não está na tabela.";
        boolean expired = d.validUntil > 0 && d.validUntil < System.currentTimeMillis();
        if (it != null && (d.offers == 0 || !it.name.equals(d.item) || expired)) { d.item = it.name; d.fullCents = d.cents = it.cents; d.discountPct = 0; d.installments = 1; d.bonus = null; d.today = false; }
        if (in.get("buyer") instanceof String s && !s.isBlank()) d.buyer = s.strip().length() > 80 ? s.strip().substring(0, 80) : s.strip();
        if (in.get("email") instanceof String s && s.strip().matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) d.email = s.strip();
        if (d.acceptedAt == 0) d.acceptedAt = System.currentTimeMillis();
        return "Fechamento registrado: " + describe(d, z) + ". Formas de pagamento: " + payments(cf) + ". Agora confirme a forma de pagamento (se ainda não disse) e gere a cobrança com create_payment. Não peça cartão.";
    }

    // ------------------------------------------------------------------ sem IA: negociação por regras
    private static final Pattern PRICE = Pattern.compile("quanto|valor|pre[cç]o|custa|or[cç]amento|investimento|tabela", Pattern.CASE_INSENSITIVE);
    private static final Pattern EXPENSIVE = Pattern.compile("caro|salgado|puxado|desconto|abaix|menos|melhor(ar)? (o )?(pre[cç]o|valor)|n[aã]o tenho (esse )?dinheiro|fora do (meu )?or[cç]amento|consegue (fazer )?por|faz por", Pattern.CASE_INSENSITIVE);
    private static final Pattern THINK = Pattern.compile("vou pensar|pensar (melhor|direito)|depois (eu )?(vejo|falo|te chamo)|mais pra frente|outra hora|ver com (meu|minha|o|a) (s[oó]ci|espos|marid|mulher)", Pattern.CASE_INSENSITIVE);
    private static final Pattern INSTA = Pattern.compile("j[aá] tenho (o )?(insta|instagram|facebook|rede)|s[oó] (uso|tenho) (o )?insta", Pattern.CASE_INSENSITIVE);
    private static final Pattern DEADLINE = Pattern.compile("prazo|quanto tempo|quando fica pronto|demora|em quantos dias", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAY = Pattern.compile("parcel|cart[aã]o|pix|boleto|como (eu )?pago|forma de pagamento|pagamento", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAY_CHOICE = Pattern.compile("\\b(pix|boleto|cart[aã]o|transfer[eê]ncia)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern YES = Pattern.compile("^(sim|bora|vamos|fechado|fechamos|pode (fazer|seguir|mandar)|quero( sim)?|aceito|combinado|manda (o )?contrato|vamos fechar|topo|ok|beleza|show)\\b|\\b(quero fechar|vamos fechar|pode fazer|fechado|aceito|topo|quero (o|a|os|as) )", Pattern.CASE_INSENSITIVE);
    private static final Pattern NO_INTEREST = Pattern.compile("n[aã]o (preciso|quero|tenho interesse)|agora n[aã]o|sem interesse|t[aá] bom assim|est[aá] bom assim|n[aã]o vejo necessidade", Pattern.CASE_INSENSITIVE);
    private static final Pattern AUTOMATION = Pattern.compile("automa|rob[oô]|\\bbot\\b|chatbot|atendimento autom|responde sozinh|intelig[eê]ncia artificial|\\bia\\b|assistente virtual", Pattern.CASE_INSENSITIVE);
    private static final Pattern LOSS = Pattern.compile("demor|n[aã]o (consigo|dou conta de) responder|perco|perdi|muita mensagem|fico sem responder|esque[cç]o de responder|[aà] noite|fim de semana", Pattern.CASE_INSENSITIVE);
    private static final Pattern GREETING = Pattern.compile("^(oi|ol[aá]|bom dia|boa tarde|boa noite|opa|e a[ií])\\W*$|gostei|legal|bonito|ficou (bom|top|show|lindo)|interessante", Pattern.CASE_INSENSITIVE);

    /** Resultado do modo sem IA: a resposta e se a conversa deve ir para você. */
    record RuleReply(String text, boolean handoff, boolean closed) {}

    /** O serviço de que a mensagem fala (site ou automação), ou o da negociação em curso. */
    static PriceItem mentioned(RadarConfig cf, Deal d, String t) {
        String f = InsightsApi.fold(t);
        if (AUTOMATION.matcher(t).find() || f.contains("whats") || f.contains("atendimento")) for (PriceItem x : cf.prices) if (InsightsApi.fold(x.name).matches(".*(automa|atendimento|whats).*")) return x;
        if (f.contains("site") || f.contains("pagina")) for (PriceItem x : cf.prices) if (InsightsApi.fold(x.name).matches(".*(site|pagina).*")) return x;
        if (d.item != null) for (PriceItem x : cf.prices) if (x.name.equals(d.item)) return x;
        return cf.prices.isEmpty() ? null : cf.prices.get(0);
    }

    /** "o Site profissional" / "a Automação de atendimento" */
    static String art(String name) {
        String f = InsightsApi.fold(name);
        return (f.matches("(automacao|pagina|loja|landing|consultoria|gestao|identidade|campanha|assessoria|manutencao).*") ? "a " : "o ") + name;
    }

    private static String cap(String x) { return x.isEmpty() ? x : Character.toUpperCase(x.charAt(0)) + x.substring(1); }

    private static String where(Prospect p) {
        String n = p.nicho == null ? "o seu serviço" : p.nicho.toLowerCase(Locale.ROOT);
        return n + (p.bairro != null ? " no " + p.bairro : p.cidade != null ? " em " + p.cidade : " na região");
    }

    static RuleReply rules(Deal d, RadarConfig cf, Prospect p, String text, ZoneId z) { return rules(d, cf, p, text, z, null); }

    /** Mensagem para a empresa com a cobrança gerada (link e código vindos do servidor). */
    static String chargeMessage(Deal d) {
        StringBuilder b = new StringBuilder();
        if ("boleto".equals(d.payMethod)) {
            b.append("Aqui está o boleto de ").append(money(d.payCents)).append(" (vence em 3 dias)");
            b.append(d.payLink != null ? ": " + d.payLink : ".");
            if (d.payLine != null) b.append("\n\nLinha digitável:\n").append(d.payLine);
        } else {
            b.append("Aqui está o Pix de ").append(money(d.payCents));
            b.append(d.payLink != null ? ": " + d.payLink : ".");
            if (d.payCode != null) b.append("\n\nOu use o Pix copia e cola:\n").append(d.payCode);
        }
        b.append("boleto".equals(d.payMethod) || d.payLink != null && d.payLink.contains("asaas") ? "\n\nAssim que o pagamento cair, eu te aviso por aqui." : "\n\nDepois de pagar, me manda o comprovante aqui (foto ou PDF) que eu confirmo pra você.");
        return b.toString();
    }

    private static final Pattern PAID_SAY = Pattern.compile("paguei|pago|j[aá] (fiz|mandei|transferi)|pronto|comprovante|feito", Pattern.CASE_INSENSITIVE);

    /** Gera a cobrança (charger = create_payment) e monta a resposta. */
    private static RuleReply charge(Deal d, String lead, String text, java.util.function.Function<Map<String, Object>, String> charger, boolean closedNow) {
        String method = d.payment == null ? null : InsightsApi.fold(d.payment);
        if (method == null) { d.rulesStep = 3; return new RuleReply(lead + "Qual forma de pagamento fica melhor pra você?", false, closedNow); }
        Map<String, Object> in = new HashMap<>(Map.of("method", method));
        String dg = text == null ? "" : text.replaceAll("[^0-9]", "");
        java.util.regex.Matcher dm = Pattern.compile("\\d[\\d./-]{9,19}\\d").matcher(text == null ? "" : text);
        if (dm.find()) { String x = dm.group().replaceAll("\\D", ""); if (x.length() == 11 || x.length() == 14) in.put("cpf_cnpj", x); }
        else if (dg.length() == 11 || dg.length() == 14) in.put("cpf_cnpj", dg);
        if (text != null) {
            String name = text.replaceAll("\\d[\\d./-]*", " ").replaceAll("(?i)\\b(cpf|cnpj|meu|minha|nome|é|e|o|a|do|da|de|respons[aá]vel|pix|boleto|pode ser|no)\\b", " ").replaceAll("[^\\p{L} ]", " ").replaceAll("\\s+", " ").strip();
            if (name.length() >= 3 && name.split(" ").length <= 8) in.put("buyer_name", name);
        }
        String r = charger.apply(in);
        if (r.startsWith("Cobrança gerada") || r.startsWith("Cobrança já gerada")) { d.rulesStep = 4; return new RuleReply(lead + chargeMessage(d), false, closedNow); }
        if (r.startsWith("Falta:")) { d.rulesStep = 3; return new RuleReply(lead + "Pra gerar o " + ("boleto".equals(method) ? "boleto" : "Pix") + ", me passa o nome e o CPF ou CNPJ de quem vai pagar?", false, closedNow); }
        if (r.contains("CPF/CNPJ inválido")) { d.rulesStep = 3; return new RuleReply("Esse CPF/CNPJ não confere. Pode mandar de novo, só os números?", false, closedNow); }
        return new RuleReply(lead + "Vou pedir pra equipe te enviar " + ("boleto".equals(method) ? "o boleto" : "os dados do Pix") + " em instantes.", true, closedNow);
    }

    /** charger: gera a cobrança (null = sem Pix/boleto configurado: a equipe cobra). */
    static RuleReply rules(Deal d, RadarConfig cf, Prospect p, String text, ZoneId z, java.util.function.Function<Map<String, Object>, String> charger) {
        String t = text.strip();
        PriceItem it = mentioned(cf, d, t);
        String pays = payments(cf);
        String payQ = cf.paymentMethods != null && cf.paymentMethods.size() >= 2 ? "Prefere " + pays + "?" : "Fechamos? Já te mando o " + pays + " aqui.";
        if (d.payment == null && cf.paymentMethods != null && cf.paymentMethods.size() == 1) d.payment = cf.paymentMethods.get(0).equalsIgnoreCase("pix") ? "Pix" : cf.paymentMethods.get(0).toLowerCase(Locale.ROOT);
        // pediu uma forma de pagamento que não aceitamos (ex.: boleto, cartão): explica e oferece a que temos
        java.util.regex.Matcher asked = PAY_CHOICE.matcher(t);
        if (asked.find() && cf.paymentMethods != null && cf.paymentMethods.stream().noneMatch(x -> InsightsApi.fold(x).startsWith(InsightsApi.fold(asked.group(1)).substring(0, 3)))) {
            if (d.rulesStep < 2 && d.acceptedAt == 0) d.rulesStep = 2;
            return new RuleReply("Por enquanto o pagamento é só no " + pays + ", e cai na hora. " + (d.acceptedAt > 0 ? "Quer que eu te mande de novo?" : "Posso te mandar pra fechar?"), false, false);
        }

        // depois de fechar: forma de pagamento, dados de quem paga e "já paguei"
        if (d.acceptedAt > 0 && charger != null) {
            java.util.regex.Matcher pm = PAY_CHOICE.matcher(t);
            if (pm.find()) d.payment = pm.group(1).equalsIgnoreCase("pix") ? "Pix" : pm.group(1).toLowerCase(Locale.ROOT);
            if (d.rulesStep == 3) return charge(d, "", t, charger, false);
            if (d.rulesStep == 4 && PAID_SAY.matcher(t).find()) return new RuleReply(d.receiptAt > 0 ? "Obrigado! Já recebi o comprovante e te confirmo assim que conferir." : "Que ótimo, obrigado! Me manda o comprovante aqui (foto ou PDF), por favor, que eu confirmo pra você.", false, false);
            if (d.rulesStep == 4 && pm.find(0)) return charge(d, "", t, charger, false);
            return new RuleReply(null, true, false);
        }
        // fechamento: "sim/fechado/pix/boleto" depois de uma pergunta de fechamento
        if (it != null && d.acceptedAt == 0 && (d.rulesStep == 2 || PAY_CHOICE.matcher(t).find() && YES.matcher(t).find()) && !EXPENSIVE.matcher(t).find() && !PRICE.matcher(t).find() && !NO_INTEREST.matcher(t).find()
            && (YES.matcher(t).find() || PAY_CHOICE.matcher(t).find())) {
            java.util.regex.Matcher pm = PAY_CHOICE.matcher(t);
            if (pm.find()) d.payment = pm.group(1).equalsIgnoreCase("pix") ? "Pix" : pm.group(1).toLowerCase(Locale.ROOT);
            close(d, cf, Map.of("item", d.item != null ? d.item : it.name), z);
            String lead = "Perfeito, fechado! " + describe(d, z) + (d.payment != null ? ", no " + d.payment : "") + ".";
            if (charger != null) return charge(d, lead + "\n\n", t, charger, true);
            return new RuleReply(lead + " Vou passar para a equipe te enviar o contrato e o pagamento. Me passa o nome do responsável e um e-mail?", true, true);
        }
        // sinal de compra antes da pergunta de fechamento ("quero o site"): condição de hoje + forma de pagamento
        if (it != null && d.acceptedAt == 0 && d.rulesStep < 2 && YES.matcher(t).find() && !NO_INTEREST.matcher(t).find() && !PRICE.matcher(t).find() && !Pattern.compile("^(sim|ok|beleza|show)\\W*$", Pattern.CASE_INSENSITIVE).matcher(t).find()) {
            d.rulesStep = 2;
            if (it.todayCents > 0 && offer(d, cf, Map.of("item", it.name, "today", true), z).startsWith("Oferta"))
                return new RuleReply("Ótimo! Fechando hoje, " + art(it.name) + " sai por " + money(it.todayCents) + " (o normal é " + money(it.cents) + "). " + payQ, false, false);
            d.item = it.name; d.fullCents = d.cents = it.cents;
            return new RuleReply("Ótimo! " + cap(art(it.name)) + " sai por " + money(it.cents) + ". " + payQ, false, false);
        }
        if (NO_INTEREST.matcher(t).find() && !PRICE.matcher(t).find()) {
            d.noNeed++;
            if (d.noNeed == 1 && d.rulesStep < 2) {
                d.rulesStep = 1;
                return new RuleReply("Entendo, sem problema! Só por curiosidade: quando alguém procura " + where(p) + " no Google, você sabe se te encontra? É aí que a maioria dos clientes novos decide.", false, false);
            }
            return new RuleReply("Tudo bem, obrigado pela sinceridade! A prévia fica no ar mais uns dias; se mudar de ideia, é só chamar por aqui.", false, false);
        }
        if (EXPENSIVE.matcher(t).find() && it != null) {
            d.rulesStep = 2;
            d.concessions++;
            if (d.concessions == 1 && cf.installments > 1)
                return new RuleReply("Entendo! Pensa assim: se trouxer um ou dois clientes a mais por mês, ele já se paga. E dá pra fazer em " + cf.installments + "x de " + money(parcel(d.offers > 0 ? d.cents : it.cents, cf.installments)) + " sem juros. Assim cabe melhor?", false, false);
            if (!cf.bonuses.isEmpty() && d.bonus == null && d.concessions <= 2) {
                String r = offer(d, cf, Map.of("item", it.name, "bonus", cf.bonuses.get(0), "installments", Math.max(1, cf.installments)), z);
                if (r.startsWith("Oferta")) return new RuleReply("Consigo melhorar assim: " + describe(d, z) + ". " + payQ, false, false);
            }
            if (it.todayCents > 0 && !(d.today && d.validUntil > System.currentTimeMillis())) {
                Map<String, Object> in = new HashMap<>(Map.of("item", it.name, "today", true));
                if (d.bonus != null) in.put("bonus", d.bonus);
                String r = offer(d, cf, in, z);
                if (r.startsWith("Oferta")) return new RuleReply("Entendo! Pensa que um ou dois clientes a mais por mês já pagam o investimento. E pra fechar hoje eu consigo " + art(it.name) + " por " + money(it.todayCents) + " (o normal é " + money(it.cents) + "). " + payQ, false, false);
            }
            if (cf.maxDiscountPct > 0 && d.discountPct < cf.maxDiscountPct && !d.today) {
                int pct = d.discountPct == 0 ? Math.max(1, cf.maxDiscountPct / 2) : cf.maxDiscountPct;
                Map<String, Object> in = new HashMap<>(Map.of("item", it.name, "discount_pct", pct, "installments", cf.discountCashOnly ? 1 : Math.max(1, d.installments)));
                if (d.bonus != null) in.put("bonus", d.bonus);
                String r = offer(d, cf, in, z);
                if (r.startsWith("Oferta")) return new RuleReply((pct == cf.maxDiscountPct ? "Essa é a melhor condição que consigo: " : "Pra fechar hoje, consigo ") + describe(d, z) + ". " + payQ, false, false);
            }
            return new RuleReply("Essa já é a melhor condição que eu tenho. Vou chamar alguém da equipe pra conversar com você sobre isso, tudo bem?", true, false);
        }
        if (PRICE.matcher(t).find() && it != null) {
            d.rulesStep = 1;
            if (d.offers > 0 && d.validUntil > System.currentTimeMillis()) { d.rulesStep = 2; return new RuleReply("A condição que separei pra você: " + describe(d, z) + ". " + payQ, false, false); }
            StringBuilder b = new StringBuilder();
            boolean specific = AUTOMATION.matcher(t).find() || InsightsApi.fold(t).contains("site");
            List<PriceItem> show = specific ? List.of(it) : cf.prices.subList(0, Math.min(3, cf.prices.size()));
            for (PriceItem x : show) {
                b.append(b.isEmpty() ? "" : " ").append(cap(art(x.name))).append(" sai por ").append(money(x.cents));
                if (cf.installments > 1) b.append(" (ou ").append(cf.installments).append("x de ").append(money(parcel(x.cents, cf.installments))).append(" sem juros)");
                if (x.description != null && !x.description.isBlank()) b.append(": ").append(x.description.replaceAll("[.]$", ""));
                b.append(".");
            }
            if (cf.deliveryDays > 0) b.append(" Fica pronto em ").append(cf.deliveryDays).append(" dias úteis.");
            b.append(" Pagamento no ").append(pays).append(".");
            b.append(show.size() > 1 ? " Pra você, o que pesa mais hoje: aparecer pra quem procura no Google ou não perder quem chama no WhatsApp?" : " Quer que eu já deixe o seu no jeito da prévia?");
            if (show.size() == 1) d.rulesStep = 2;
            if (show.size() == 1 && d.item == null) d.item = it.name;
            return new RuleReply(b.toString(), false, false);
        }
        if (THINK.matcher(t).find()) {
            d.rulesStep = 1;
            if (it != null && it.todayCents > 0 && !(d.today && d.validUntil > System.currentTimeMillis())) {
                Map<String, Object> in = new HashMap<>(Map.of("item", it.name, "today", true));
                if (d.bonus != null) in.put("bonus", d.bonus);
                if (offer(d, cf, in, z).startsWith("Oferta"))
                    return new RuleReply("Claro, sem pressa! Só te aviso que, fechando hoje, " + art(it.name) + " sai por " + money(it.todayCents) + " em vez de " + money(it.cents) + ". O que ficou de dúvida: o valor, como funciona ou o prazo?", false, false);
            }
            if (d.today && d.validUntil > System.currentTimeMillis() && d.item != null)
                return new RuleReply("Claro, sem pressa! Só lembrando que, fechando hoje, " + art(d.item) + " sai por " + money(d.cents) + " em vez de " + money(d.fullCents) + ". O que ficou de dúvida: o valor, como funciona ou o prazo?", false, false);
            String until = d.offers > 0 && d.validUntil > 0 ? " A condição vale até " + validUntil(d.validUntil, z) + "." : "";
            return new RuleReply("Claro, sem pressa!" + until + " O que ficou de dúvida: o valor, como funciona ou o prazo?", false, false);
        }
        if (INSTA.matcher(t).find()) {
            d.rulesStep = 1;
            return new RuleReply("O Instagram é ótimo pra quem já te segue. Mas quem ainda não te conhece e procura " + where(p) + " no Google não acha o Instagram. O site aparece nessa busca e leva a pessoa direto pro seu WhatsApp. Hoje, quantos clientes novos chegam por semana sem ser por indicação?", false, false);
        }
        if (LOSS.matcher(t).find()) {
            PriceItem auto = cf.prices.stream().filter(x -> InsightsApi.fold(x.name).matches(".*(automa|atendimento|whats).*")).findFirst().orElse(null);
            if (auto != null) {
                d.rulesStep = 2; d.item = d.item == null ? auto.name : d.item;
                if (auto.todayCents > 0) offer(d, cf, Map.of("item", auto.name, "today", true), z);   // o "fechando hoje" citado vale no fechamento
                return new RuleReply("Isso é muito comum, e cada mensagem sem resposta costuma ser um cliente que vai pro concorrente. " + cap(art(auto.name)) + " responde na hora, 24 horas, tira dúvidas e agenda sozinha. Aliás, esta conversa aqui é feita pela nossa automação. Sai por " + money(auto.cents) + (auto.todayCents > 0 ? ", e fechando hoje por " + money(auto.todayCents) : "") + ". Quer pra você também?", false, false);
            }
        }
        if (AUTOMATION.matcher(t).find() && it != null) {
            d.rulesStep = 1;
            return new RuleReply("A automação atende seus clientes no WhatsApp na hora, 24 horas: responde dúvidas, passa preços e agenda horários, e você assume quando quiser. Esta conversa, inclusive, é feita por ela. Hoje, quem responde as mensagens quando você está ocupado?", false, false);
        }
        if (DEADLINE.matcher(t).find() && cf.deliveryDays > 0) {
            d.rulesStep = 2;
            return new RuleReply("Fica pronto em " + cf.deliveryDays + " dias úteis depois que você aprovar textos e fotos. A gente faz tudo, você só aprova. Quer começar?", false, false);
        }
        if (PAY.matcher(t).find() && it != null) {
            d.rulesStep = 2;
            return new RuleReply("Aceitamos " + pays + (cf.installments > 1 ? ", à vista ou em até " + cf.installments + "x sem juros" : "") + ". A equipe manda o contrato e o pagamento certinho. " + payQ, false, false);
        }
        if (GREETING.matcher(t).find() && d.rulesStep == 0) {
            d.rulesStep = 1;
            return new RuleReply("Que bom que você viu! Me conta: hoje os clientes novos chegam mais por indicação, pelo Instagram ou pelo Google?", false, false);
        }
        if (d.rulesStep == 1 && t.length() <= 80 && Pattern.compile("indica|insta|boca a boca|google|ningu[eé]m|poucos|quase nada|n[aã]o sei", Pattern.CASE_INSENSITIVE).matcher(t).find()) {
            d.rulesStep = 1;
            return new RuleReply("Entendi. E quando alguém que ainda não te conhece procura " + where(p) + " no Google, quem aparece é você ou o concorrente? O site que eu te mandei é justamente pra essa pessoa te achar e chamar no WhatsApp. Quer saber quanto fica?", false, false);
        }
        return new RuleReply(null, true, false);
    }
}
