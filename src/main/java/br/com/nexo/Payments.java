package br.com.nexo;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.*;

/**
 * Cobranças da IA de vendas.
 *
 * - Pix direto na sua chave (sem intermediário, sem taxa): o servidor gera o "Pix copia e cola" (BR Code do Banco Central)
 *   com o valor combinado. Não há confirmação automática: você marca como pago no app.
 * - Asaas (ASAAS_API_KEY): boleto e Pix com confirmação automática pelo webhook. Sem mensalidade; o Asaas cobra
 *   uma tarifa por cobrança RECEBIDA. Pede nome e CPF/CNPJ de quem paga.
 */
final class Payments {
    private Payments() {}

    // ------------------------------------------------------------------ Pix copia e cola (BR Code estático)
    static String emv(String id, String value) { return id + String.format("%02d", value.length()) + value; }

    /** Tira acento e caracteres fora do padrão do BR Code. */
    static String plain(String s, int max) {
        String t = java.text.Normalizer.normalize(s == null ? "" : s, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}", "").replaceAll("[^A-Za-z0-9 .,-]", "").strip().toUpperCase(Locale.ROOT);
        return t.length() > max ? t.substring(0, max).strip() : t;
    }

    /** Chave como o Banco Central espera: telefone com +55, CPF/CNPJ só números, e-mail em minúsculas, aleatória como está. */
    static String normalizeKey(String k) {
        if (k == null) return null;
        String t = k.strip();
        if (t.contains("@")) return t.toLowerCase(Locale.ROOT);
        if (t.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) return t.toLowerCase(Locale.ROOT);
        String d = t.replaceAll("\\D", "");
        if (t.startsWith("+")) return "+" + d;
        if (d.length() == 14 && Validators.isCNPJ(d)) return d;
        if (d.length() == 11 && Validators.isCPF(d)) return d;
        if (d.length() == 10 || d.length() == 11) return "+55" + d;           // celular com DDD
        if (d.length() == 12 || d.length() == 13) return "+" + d;
        return null;
    }

    static String pixCode(String key, String name, String city, long cents, String txid) {
        String k = normalizeKey(key);
        if (k == null) throw new IllegalArgumentException("chave Pix inválida");
        String tx = txid == null ? "***" : txid.replaceAll("[^A-Za-z0-9]", "");
        if (tx.length() > 25) tx = tx.substring(0, 25);
        if (tx.isEmpty()) tx = "***";
        String p = emv("00", "01")
            + emv("26", emv("00", "br.gov.bcb.pix") + emv("01", k))
            + emv("52", "0000") + emv("53", "986")
            + emv("54", String.format(Locale.ROOT, "%d.%02d", cents / 100, cents % 100))
            + emv("58", "BR") + emv("59", plain(name, 25).isEmpty() ? "RECEBEDOR" : plain(name, 25)) + emv("60", plain(city, 15).isEmpty() ? "BRASIL" : plain(city, 15))
            + emv("62", emv("05", tx)) + "6304";
        return p + crc16(p);
    }

    static String crc16(String s) {
        int crc = 0xFFFF;
        for (byte b : s.getBytes(StandardCharsets.UTF_8)) {
            crc ^= (b & 0xFF) << 8;
            for (int i = 0; i < 8; i++) crc = (crc & 0x8000) != 0 ? (crc << 1) ^ 0x1021 : crc << 1;
            crc &= 0xFFFF;
        }
        return String.format("%04X", crc);
    }

    // ------------------------------------------------------------------ Asaas
    record Charge(String id, String link, String code, String line) {}

    static final class Asaas {
        private final String key, url;
        private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        Asaas(String key, String url) { this.key = key; this.url = url; }

        boolean on() { return !key.isEmpty(); }
        boolean sandbox() { return key.startsWith("$aact_hmlg_"); }
        private String base() {
            if (!url.isEmpty()) return url.replaceAll("/+$", "");
            return sandbox() ? "https://api-sandbox.asaas.com/v3" : "https://api.asaas.com/v3";
        }

        @SuppressWarnings("unchecked")
        private Map<String, Object> call(String method, String path, Object body) throws Exception {
            HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(base() + path)).timeout(Duration.ofSeconds(25))
                .header("access_token", key).header("User-Agent", "Nexo/1.0").header("Content-Type", "application/json");
            rb = body == null ? rb.method(method, HttpRequest.BodyPublishers.noBody()) : rb.method(method, HttpRequest.BodyPublishers.ofString(Json.write(body)));
            HttpResponse<String> r = http.send(rb.build(), HttpResponse.BodyHandlers.ofString());
            Object o = r.body() == null || r.body().isBlank() ? Map.of() : Json.parse(r.body());
            if (r.statusCode() >= 300) {
                String msg = o instanceof Map<?, ?> m && m.get("errors") instanceof List<?> l && !l.isEmpty() && l.get(0) instanceof Map<?, ?> e ? String.valueOf(e.get("description")) : "HTTP " + r.statusCode();
                throw new IllegalStateException("Asaas: " + msg);
            }
            return (Map<String, Object>) o;
        }

        @SuppressWarnings("unchecked")
        String customer(String name, String doc, String email, String ref) throws Exception { return customer(name, doc, email, ref, false); }
        /** notify = o Asaas avisa o cliente das cobranças (usado na assinatura, que renova sozinha). */
        String customer(String name, String doc, String email, String ref, boolean notify) throws Exception {
            Map<String, Object> found = call("GET", "/customers?cpfCnpj=" + URLEncoder.encode(doc, StandardCharsets.UTF_8), null);
            if (found.get("data") instanceof List<?> l && !l.isEmpty() && l.get(0) instanceof Map<?, ?> c && c.get("id") instanceof String id) return id;
            Map<String, Object> b = new LinkedHashMap<>();
            b.put("name", name); b.put("cpfCnpj", doc); b.put("externalReference", ref); b.put("notificationDisabled", !notify);
            if (email != null) b.put("email", email);
            return (String) call("POST", "/customers", b).get("id");
        }

        // -------------------------------------------------------- assinatura (planos do Nexo)
        /** Cobrança de uma assinatura: a fatura (invoiceUrl) deixa a pessoa escolher Pix, boleto ou cartão. */
        record Bill(String id, String status, String subscription, LocalDate due, long cents, String url) {
            boolean paid() { return status != null && (status.equals("CONFIRMED") || status.equals("RECEIVED") || status.equals("RECEIVED_IN_CASH")); }
        }
        private static Bill bill(Map<?, ?> p) {
            return new Bill((String) p.get("id"), (String) p.get("status"), p.get("subscription") instanceof String s ? s : null, p.get("dueDate") instanceof String d ? LocalDate.parse(d.substring(0, 10)) : null,
                p.get("value") instanceof Number n ? Math.round(n.doubleValue() * 100) : 0, p.get("invoiceUrl") instanceof String u ? u : null);
        }
        String subscribe(String customer, long cents, boolean yearly, LocalDate first, String description, String ref) throws Exception {
            Map<String, Object> b = new LinkedHashMap<>();
            b.put("customer", customer); b.put("billingType", "UNDEFINED"); b.put("value", cents / 100.0); b.put("nextDueDate", first.toString());
            b.put("cycle", yearly ? "YEARLY" : "MONTHLY"); b.put("description", description); b.put("externalReference", ref);
            return (String) call("POST", "/subscriptions", b).get("id");
        }
        List<Bill> bills(String subscription) throws Exception {
            List<Bill> out = new ArrayList<>();
            if (call("GET", "/subscriptions/" + subscription + "/payments", null).get("data") instanceof List<?> l) for (Object o : l) if (o instanceof Map<?, ?> p) out.add(bill(p));
            return out;
        }
        /** Primeira cobrança em aberto da assinatura. */
        Bill openBill(String subscription) throws Exception { for (Bill b : bills(subscription)) if (!b.paid()) return b; return null; }
        Bill bill(String id) throws Exception { return bill(call("GET", "/payments/" + URLEncoder.encode(id, StandardCharsets.UTF_8), null)); }
        void billValue(Bill b, long cents) throws Exception { call("PUT", "/payments/" + b.id(), Map.of("billingType", "UNDEFINED", "value", cents / 100.0, "dueDate", b.due().toString())); }
        /** Valor novo, também nas cobranças que já foram geradas e ainda não foram pagas. */
        void subscriptionValue(String id, long cents) throws Exception { call("PUT", "/subscriptions/" + id, Map.of("value", cents / 100.0, "updatePendingPayments", true)); }
        void unsubscribe(String id) throws Exception { call("DELETE", "/subscriptions/" + id, null); }

        Charge create(String customer, String method, long cents, String description, String ref) throws Exception {
            boolean boleto = method.equals("boleto");
            Map<String, Object> b = new LinkedHashMap<>();
            b.put("customer", customer); b.put("billingType", boleto ? "BOLETO" : "PIX");
            b.put("value", cents / 100.0);
            b.put("dueDate", LocalDate.now(java.time.ZoneId.of("America/Sao_Paulo")).plusDays(boleto ? 3 : 1).toString());
            b.put("description", description); b.put("externalReference", ref);
            Map<String, Object> pay = call("POST", "/payments", b);
            String id = (String) pay.get("id");
            String link = pay.get("invoiceUrl") instanceof String s ? s : null;
            if (boleto) {
                String line = null;
                try { line = (String) call("GET", "/payments/" + id + "/identificationField", null).get("identificationField"); } catch (Exception e) { /* o link do boleto já basta */ }
                return new Charge(id, pay.get("bankSlipUrl") instanceof String s ? s : link, null, line);
            }
            String code = null;
            try { code = (String) call("GET", "/payments/" + id + "/pixQrCode", null).get("payload"); } catch (Exception e) { /* o link da fatura tem o QR Code */ }
            return new Charge(id, link, code, null);
        }
    }
}
