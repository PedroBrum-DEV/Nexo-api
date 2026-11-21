package br.com.nexo;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Quem escreve as respostas: Claude (com ANTHROPIC_API_KEY) ou um respondedor simples por regras, só para testar o fluxo. */
public interface Ai {
    /** history: pares {papel, texto}, papel = "user" ou "assistant"; o último é a mensagem do cliente. */
    String reply(String system, List<String[]> history, Tools tools, String[] image) throws Exception;
    String name();

    /** AI_PROVIDER = anthropic | groq | rules; sem ele, vale a primeira chave encontrada (Anthropic, depois Groq), senão regras simples. */
    static Ai create(Config cfg) {
        String p = cfg.aiProvider();
        if (p.equals("rules")) return new Rules();
        if (p.equals("anthropic") || (p.isEmpty() && !cfg.anthropicKey().isEmpty())) {
            if (cfg.anthropicKey().isEmpty()) throw new IllegalStateException("AI_PROVIDER=anthropic exige ANTHROPIC_API_KEY.");
            return new Claude(cfg);
        }
        if (p.equals("groq") || (p.isEmpty() && !cfg.groqKey().isEmpty())) {
            if (cfg.groqKey().isEmpty()) throw new IllegalStateException("AI_PROVIDER=groq exige GROQ_API_KEY.");
            return new Compat(cfg);
        }
        if (!p.isEmpty()) throw new IllegalStateException("AI_PROVIDER inválido: " + p + " (use anthropic, groq ou rules)");
        return new Rules();
    }

    /** Qualquer serviço no formato "chat completions" da OpenAI; por padrão, o Groq (gratuito para começar). */
    final class Compat implements Ai {
        private final Config cfg;
        private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
        Compat(Config cfg) { this.cfg = cfg; }
        public String name() { return "Groq (" + cfg.groqModel() + ")"; }

        @SuppressWarnings("unchecked")
        public String reply(String system, List<String[]> history, Tools tools, String[] image) throws Exception {
            List<Object> msgs = new ArrayList<>();
            msgs.add(Map.of("role", "system", "content", system));
            for (int i = 0; i < history.size(); i++) {
                String[] h = history.get(i);
                if (image != null && i == history.size() - 1) msgs.add(Map.of("role", h[0], "content", List.of(
                    Map.of("type", "text", "text", h[1]), Map.of("type", "image_url", "image_url", Map.of("url", "data:" + image[0] + ";base64," + image[1])))));
                else msgs.add(Map.of("role", h[0], "content", h[1]));
            }
            List<Object> defs = new ArrayList<>();
            for (Map<String, Object> d : tools.defs())
                defs.add(Map.of("type", "function", "function", Map.of("name", d.get("name"), "description", d.get("description"), "parameters", d.get("input_schema"))));
            String model = image != null ? cfg.groqVisionModel() : cfg.groqModel();
            for (int round = 0; round < 6; round++) {
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("model", model); body.put("max_tokens", 1024); body.put("temperature", 0.3); body.put("messages", msgs);
                if (!defs.isEmpty() && image == null) { body.put("tools", defs); body.put("tool_choice", "auto"); }
                Map<String, Object> out = (Map<String, Object>) Json.parse(post(body));
                if (out.get("usage") instanceof Map<?, ?> u) tools.usage(u.get("prompt_tokens") instanceof Number a ? a.longValue() : 0, u.get("completion_tokens") instanceof Number b ? b.longValue() : 0);
                Map<String, Object> msg = (Map<String, Object>) ((Map<String, Object>) ((List<Object>) out.get("choices")).get(0)).get("message");
                List<Object> calls = msg.get("tool_calls") instanceof List<?> l ? (List<Object>) l : List.of();
                String text = msg.get("content") instanceof String t ? t : "";
                if (calls.isEmpty()) return text.strip();
                msgs.add(msg);
                for (Object o : calls) {
                    Map<String, Object> call = (Map<String, Object>) o, fn = (Map<String, Object>) call.get("function");
                    Map<String, Object> args = Map.of();
                    try { if (fn.get("arguments") instanceof String a && !a.isBlank()) args = (Map<String, Object>) Json.parse(a); } catch (Exception ignored) { }
                    String r = tools.run((String) fn.get("name"), args);
                    msgs.add(Map.of("role", "tool", "tool_call_id", String.valueOf(call.get("id")), "content", r));
                }
            }
            return "Desculpe, não consegui concluir isso agora. A equipe vai continuar com você.";
        }

        /** Envia; se o limite gratuito estourar (429), espera o tempo que o serviço pedir (até 8 s) e tenta de novo, no máximo 2 vezes. */
        private String post(Map<String, Object> body) throws Exception {
            String json = Json.write(body);
            for (int attempt = 0; ; attempt++) {
                HttpRequest rq = HttpRequest.newBuilder(URI.create(cfg.groqBase().replaceAll("/+$", "") + "/chat/completions")).timeout(Duration.ofSeconds(60))
                    .header("Authorization", "Bearer " + cfg.groqKey()).header("content-type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json)).build();
                HttpResponse<String> res = http.send(rq, HttpResponse.BodyHandlers.ofString());
                if (res.statusCode() == 429 && attempt < 2) {
                    long wait = res.headers().firstValue("retry-after").map(v -> { try { return (long) (Double.parseDouble(v) * 1000); } catch (Exception e) { return 2000L; } }).orElse(2000L);
                    if (wait > 8000) throw new IllegalStateException("Limite do serviço de IA atingido (espera de " + wait / 1000 + " s).");
                    Thread.sleep(Math.max(wait, 500));
                    continue;
                }
                if (res.statusCode() >= 300) throw new IllegalStateException("O serviço de IA respondeu " + res.statusCode() + ": " + res.body());
                return res.body();
            }
        }
    }

    final class Claude implements Ai {
        private final Config cfg;
        private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
        Claude(Config cfg) { this.cfg = cfg; }
        public String name() { return "Claude (" + cfg.anthropicModel() + ")"; }

        @SuppressWarnings("unchecked")
        public String reply(String system, List<String[]> history, Tools tools, String[] image) throws Exception {
            List<Object> msgs = new ArrayList<>();
            for (int i = 0; i < history.size(); i++) {
                String[] h = history.get(i);
                if (image != null && i == history.size() - 1) msgs.add(Map.of("role", h[0], "content", List.of(
                    Map.of("type", "image", "source", Map.of("type", "base64", "media_type", image[0], "data", image[1])), Map.of("type", "text", "text", h[1]))));
                else msgs.add(Map.of("role", h[0], "content", h[1]));
            }
            List<Map<String, Object>> defs = tools.defs();
            for (int round = 0; round < 6; round++) {
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("model", cfg.anthropicModel()); body.put("max_tokens", 1024); body.put("system", system); body.put("messages", msgs);
                if (!defs.isEmpty()) body.put("tools", defs);
                HttpRequest rq = HttpRequest.newBuilder(URI.create(cfg.anthropicBase().replaceAll("/+$", "") + "/v1/messages")).timeout(Duration.ofSeconds(60))
                    .header("x-api-key", cfg.anthropicKey()).header("anthropic-version", "2023-06-01").header("content-type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(Json.write(body))).build();
                HttpResponse<String> res = http.send(rq, HttpResponse.BodyHandlers.ofString());
                if (res.statusCode() >= 300) throw new IllegalStateException("Anthropic respondeu " + res.statusCode() + ": " + res.body());
                Map<String, Object> out = (Map<String, Object>) Json.parse(res.body());
                if (out.get("usage") instanceof Map<?, ?> u) tools.usage(u.get("input_tokens") instanceof Number a ? a.longValue() : 0, u.get("output_tokens") instanceof Number b ? b.longValue() : 0);
                List<Object> content = (List<Object>) out.get("content");
                StringBuilder text = new StringBuilder();
                List<Object> results = new ArrayList<>();
                for (Object o : content) {
                    Map<String, Object> blk = (Map<String, Object>) o;
                    if ("text".equals(blk.get("type"))) text.append(blk.get("text"));
                    else if ("tool_use".equals(blk.get("type"))) {
                        Object in = blk.get("input");
                        String r = tools.run((String) blk.get("name"), in instanceof Map ? (Map<String, Object>) in : Map.of());
                        results.add(Map.of("type", "tool_result", "tool_use_id", blk.get("id"), "content", r));
                    }
                }
                if (results.isEmpty() || !"tool_use".equals(out.get("stop_reason"))) return text.toString().strip();
                msgs.add(Map.of("role", "assistant", "content", content));
                msgs.add(Map.of("role", "user", "content", results));
            }
            return "Desculpe, não consegui concluir isso agora. A equipe vai continuar com você.";
        }
    }

    /** Sem chave de IA: entende poucos pedidos (agendar, remarcar, cancelar, perguntas) e usa as mesmas ferramentas. */
    final class Rules implements Ai {
        private static final Pattern TIME = Pattern.compile("(?<![\\d/])(\\d{1,2})\\s*(?:h|:)\\s*(\\d{2})?(?!\\d)");
        private static final Pattern DMY = Pattern.compile("(\\d{1,2})/(\\d{1,2})");
        private static final Pattern MEETING = Pattern.compile("reuni[aã]o|videochamada|chamada de v[ií]deo|\\bmeet\\b|\\bcall\\b|time de desenvolvimento|conversar com (o|a) (time|equipe)");
        private static final String[] WD = {"domingo", "segunda", "terça", "quarta", "quinta", "sexta", "sábado"};
        public String name() { return "regras simples (defina ANTHROPIC_API_KEY para usar a IA)"; }

        private static String norm(String s) { return s.toLowerCase(); }

        /** Procura uma data na frase; null se não achar. */
        static LocalDate findDate(String t, LocalDate today) {
            t = norm(t);
            if (t.contains("depois de amanhã") || t.contains("depois de amanha")) return today.plusDays(2);
            if (t.contains("amanhã") || t.contains("amanha")) return today.plusDays(1);
            if (t.contains("hoje")) return today;
            Matcher m = DMY.matcher(t);
            if (m.find()) { try { LocalDate d = LocalDate.of(today.getYear(), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(1))); return d.isBefore(today) ? d.plusYears(1) : d; } catch (RuntimeException e) { /* segue */ } }
            for (int i = 0; i < 7; i++) if (t.contains(WD[i])) {
                for (int k = 1; k <= 7; k++) { LocalDate d = today.plusDays(k); if (d.getDayOfWeek().getValue() % 7 == i) return d; }
            }
            return null;
        }
        static String findTime(String t) {
            Matcher m = TIME.matcher(norm(t));
            if (!m.find()) return null;
            int h = Integer.parseInt(m.group(1)), mi = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
            return h > 23 || mi > 59 ? null : String.format("%02d:%02d", h, mi);
        }

        public String reply(String system, List<String[]> history, Tools tools, String[] image) {
            if (image != null) return "Recebi a imagem, mas neste modo eu só consigo ler texto. Pode me contar o que você precisa?";
            ZoneId z = ZoneId.of(system.contains("ZONA=") ? system.replaceAll("(?s).*ZONA=(\\S+).*", "$1") : "America/Sao_Paulo");
            LocalDate today = LocalDate.now(z);
            String last = history.get(history.size() - 1)[1], l = norm(last);
            String contact = tools.agent.contact == null || tools.agent.contact.isBlank() ? "a equipe" : tools.agent.contact;
            boolean canMeet = tools.agent.slots != null && tools.defs().stream().anyMatch(d -> "schedule_meeting".equals(d.get("name")));
            boolean sched = tools.agent.slots != null && (canMeet || tools.defs().stream().anyMatch(d -> "book_appointment".equals(d.get("name"))));
            boolean meeting = canMeet && history.stream().anyMatch(h -> h[0].equals("user") && MEETING.matcher(norm(h[1])).find());
            if (l.matches(".*(atendente|falar com (uma )?(pessoa|alguém|alguem|humano)|quero um humano).*")) {
                tools.run("request_human", Map.of("reason", "O cliente pediu para falar com uma pessoa"));
                return "Claro, vou chamar alguém da equipe para continuar com você. Já já te respondem por aqui.";
            }
            if (sched) {
                String time = findTime(last);
                LocalDate date = findDate(last, today);
                if (date == null) for (int i = history.size() - 2; i >= 0 && date == null; i--) if (history.get(i)[0].equals("user")) date = findDate(history.get(i)[1], today);
                if (l.contains("cancel") ) return tools.run("cancel_appointment", Map.of()).startsWith("Agendamento") ? "Pronto, cancelei o seu horário. Se quiser marcar outro, é só falar." : "Não encontrei um horário marcado por aqui para cancelar.";
                boolean resched = l.contains("remarc") || l.contains("mudar") || l.contains("trocar");
                if (time != null && date != null) {
                    if (meeting && !resched) {
                        String r = tools.run("schedule_meeting", Map.of("date", date.toString(), "time", time, "name", convName(history, tools), "topic", "Reunião com o time"));
                        if (!r.startsWith("Reunião agendada")) return friendly(r, tools, date);
                        String first = convName(history, tools).split("\\s+")[0];
                        return "Combinado, " + first + "! Sua reunião ficou marcada para " + String.format("%02d/%02d", date.getDayOfMonth(), date.getMonthValue()) + " às " + time + "."
                            + (tools.meetLink != null ? "\n\nEsse é o link da chamada: " + tools.meetLink : "\n\nO link da chamada eu te envio por aqui antes do horário.");
                    }
                    String r = tools.run(resched ? "reschedule_appointment" : "book_appointment", resched ? Map.of("date", date.toString(), "time", time) : Map.of("date", date.toString(), "time", time, "name", convName(history, tools), "service", tools.agent.name.isEmpty() ? "Atendimento" : "Atendimento"));
                    if (resched && tools.meetLink != null && r.startsWith("Reunião remarcada")) return "Pronto, remarquei a reunião para " + String.format("%02d/%02d", date.getDayOfMonth(), date.getMonthValue()) + " às " + time + ". O link da chamada continua o mesmo: " + tools.meetLink;
                    return r.startsWith("Agendado") || r.startsWith("Remarcado") ? r.replaceFirst("^(Agendado|Remarcado)", "$1 — está tudo certo. ") + " Se precisar mudar, me avise." : friendly(r, tools, date);
                }
                if (date != null || l.contains("agendar") || l.contains("marcar") || MEETING.matcher(l).find() || l.contains("horário") || l.contains("horario") || l.contains("consulta") || resched) {
                    LocalDate d = date;
                    if (d == null) for (int k = 1; k <= 14 && d == null; k++) if (!tools.free(today.plusDays(k)).isEmpty()) d = today.plusDays(k);
                    if (d == null) return "No momento não tenho horários livres. " + contact + " pode ajudar.";
                    List<String> f = tools.free(d);
                    tools.run("check_availability", Map.of("date", d.toString()));
                    return f.isEmpty() ? "Nesse dia não tenho horários livres. Qual outro dia fica melhor?" : "Em " + String.format("%02d/%02d", d.getDayOfMonth(), d.getMonthValue()) + " tenho: " + String.join(", ", f.subList(0, Math.min(6, f.size()))) + ". Qual prefere?";
                }
            }
            if (l.matches(".*\\b(oi|olá|ola|bom dia|boa tarde|boa noite)\\b.*") && !last.contains("?"))
                return "Oi! Eu sou " + tools.agent.name + (sched ? ". Posso ajudar a marcar, remarcar ou cancelar um horário. O que você precisa?" : ". Como posso ajudar?");
            if (last.contains("?") || last.length() > 12) {
                String title = last.length() > 40 ? last.substring(0, 40) : last;
                if (tools.defs().stream().anyMatch(d -> "log_request".equals(d.get("name"))))
                    tools.run("log_request", Map.of("kind", "pergunta", "title", title, "text", last));
                return "Essa eu não sei te dizer por aqui. Deixei registrado para a equipe, e " + contact + " pode ajudar.";
            }
            return "Pode me contar um pouco mais? Assim eu te ajudo melhor.";
        }

        /** Em modo regras não há modelo para interpretar instruções internas: traduz o erro da ferramenta para o cliente. */
        private static String friendly(String r, Tools tools, LocalDate d) {
            if (r.contains("não está livre")) {
                List<String> f = tools.free(d);
                String dia = String.format("%02d/%02d", d.getDayOfMonth(), d.getMonthValue());
                return f.isEmpty() ? "Esse horário não está livre e " + dia + " não tem outros disponíveis. Qual outro dia fica melhor?"
                        : "Esse horário não está livre. Em " + dia + " tenho: " + String.join(", ", f.subList(0, Math.min(6, f.size()))) + ". Qual prefere?";
            }
            return r.replaceAll("\\s*Consulte[^.]*\\.", "").strip();
        }
        private static String convName(List<String[]> h, Tools t) { return t.convName == null || t.convName.isBlank() ? "Cliente" : t.convName; }
    }
}
