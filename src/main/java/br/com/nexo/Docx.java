package br.com.nexo;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** Word (.docx) sem bibliotecas: lê o texto, troca trechos mantendo a formatação do original e cria um documento simples. */
final class Docx {
    private Docx() {}
    static final int MAX_ENTRY = 8_000_000, MAX_TOTAL = 24_000_000;
    record Replaced(byte[] file, int[] counts) {}

    private static final Pattern PARA = Pattern.compile("<w:p(?:\\s[^>]*[^/])?>.*?</w:p>", Pattern.DOTALL);
    private static final Pattern TEXT = Pattern.compile("<w:t(?:\\s[^>]*)?>([^<]*)</w:t>");
    private static final Pattern PIECE = Pattern.compile("<w:t(?:\\s[^>]*)?>([^<]*)</w:t>|<w:tab/>|<w:br(?:\\s[^>]*)?/>");

    static Map<String, byte[]> unzip(byte[] docx) {
        Map<String, byte[]> out = new LinkedHashMap<>(); long total = 0;
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(docx))) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                if (e.isDirectory()) continue;
                byte[] b = z.readNBytes(MAX_ENTRY + 1); total += b.length;
                if (b.length > MAX_ENTRY || total > MAX_TOTAL || out.size() > 2000) throw new IllegalArgumentException("arquivo grande demais");
                out.put(e.getName(), b);
            }
        } catch (IOException e) { throw new IllegalArgumentException("não é um arquivo do Word"); }
        if (!out.containsKey("word/document.xml")) throw new IllegalArgumentException("não é um arquivo do Word");
        return out;
    }
    private static byte[] zip(Map<String, byte[]> files) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(b)) { for (var e : files.entrySet()) { z.putNextEntry(new ZipEntry(e.getKey())); z.write(e.getValue()); z.closeEntry(); } }
        catch (IOException e) { throw new IllegalStateException(e); }
        return b.toByteArray();
    }
    static String unesc(String s) { return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&"); }
    static String esc(String s) { return s.replaceAll("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F]", "").replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"); }

    static String text(byte[] docx) {
        StringBuilder out = new StringBuilder();
        Matcher p = PARA.matcher(new String(unzip(docx).get("word/document.xml"), StandardCharsets.UTF_8));
        while (p.find()) {
            Matcher m = PIECE.matcher(p.group());
            while (m.find()) out.append(m.group(1) != null ? unesc(m.group(1)) : m.group().startsWith("<w:tab") ? "\t" : "\n");
            out.append('\n');
        }
        return out.toString().replaceAll("\\n{3,}", "\n\n").strip();
    }

    /** Troca trechos no corpo, cabeçalhos e rodapés. O Word parte frases em pedaços: a busca é no parágrafo inteiro. counts = trocas feitas por item. */
    static Replaced replace(byte[] docx, List<String[]> subs) {
        Map<String, byte[]> files = unzip(docx);
        int[] counts = new int[subs.size()];
        for (var e : files.entrySet()) {
            if (!e.getKey().matches("word/(document|header\\d*|footer\\d*|footnotes)\\.xml")) continue;
            StringBuilder out = new StringBuilder(); String xml = new String(e.getValue(), StandardCharsets.UTF_8);
            Matcher p = PARA.matcher(xml); int last = 0;
            while (p.find()) { out.append(xml, last, p.start()).append(paragraph(p.group(), subs, counts)); last = p.end(); }
            e.setValue(out.append(xml.substring(last)).toString().getBytes(StandardCharsets.UTF_8));
        }
        return new Replaced(zip(files), counts);
    }

    private static String paragraph(String para, List<String[]> subs, int[] counts) {
        List<int[]> spans = new ArrayList<>(); List<StringBuilder> segs = new ArrayList<>();
        Matcher m = TEXT.matcher(para);
        while (m.find()) { spans.add(new int[]{m.start(), m.end()}); segs.add(new StringBuilder(unesc(m.group(1)))); }
        if (segs.isEmpty()) return para;
        // todas as trocas são procuradas no texto ORIGINAL do parágrafo: uma troca nunca mexe no resultado de outra
        StringBuilder joined = new StringBuilder(); for (StringBuilder s : segs) joined.append(s);
        List<int[]> hits = hits(joined.toString(), subs);
        if (hits.isEmpty()) return para;
        for (int h = hits.size() - 1; h >= 0; h--) {
            int from = hits.get(h)[0], to = hits.get(h)[1], pos = 0; boolean put = false; String repl = subs.get(hits.get(h)[2])[1];
            for (StringBuilder s : segs) {
                int len = s.length(), a = Math.max(from - pos, 0), b = Math.min(to - pos, len);
                if (a < b) { s.replace(a, b, put ? "" : repl); if (!put) { put = true; pos += len; continue; } }
                pos += len;
            }
            counts[hits.get(h)[2]]++;
        }
        StringBuilder out = new StringBuilder(); int last = 0;
        for (int i = 0; i < segs.size(); i++) {
            out.append(para, last, spans.get(i)[0]).append(runs(segs.get(i).toString())); last = spans.get(i)[1];
        }
        return out.append(para.substring(last)).toString();
    }
    private static String runs(String s) { return "<w:t xml:space=\"preserve\">" + String.join("</w:t><w:br/><w:t xml:space=\"preserve\">", Arrays.stream(s.split("\n", -1)).map(Docx::esc).toList()) + "</w:t>"; }

    /** Ocorrências {início, fim, item}, em ordem e sem sobreposição; o trecho mais longo tem preferência. */
    private static List<int[]> hits(String text, List<String[]> subs) {
        List<int[]> all = new ArrayList<>();
        for (int k = 0; k < subs.size(); k++) { String f = subs.get(k)[0]; for (int i = text.indexOf(f); i >= 0; i = text.indexOf(f, i + f.length())) all.add(new int[]{i, i + f.length(), k}); }
        all.sort((a, b) -> Integer.compare(b[1] - b[0], a[1] - a[0]));
        List<int[]> ok = new ArrayList<>();
        for (int[] h : all) if (ok.stream().noneMatch(o -> h[0] < o[1] && o[0] < h[1])) ok.add(h);
        ok.sort(Comparator.comparingInt(a -> a[0]));
        return ok;
    }
    /** As mesmas trocas em texto simples. */
    static String replaceText(String text, List<String[]> subs, int[] counts) {
        StringBuilder out = new StringBuilder(text); List<int[]> hs = hits(text, subs);
        for (int i = hs.size() - 1; i >= 0; i--) { int[] h = hs.get(i); out.replace(h[0], h[1], subs.get(h[2])[1]); counts[h[2]]++; }
        return out.toString();
    }

    /** Documento novo a partir de texto: linhas com "# " viram título de seção. */
    static byte[] create(String title, String text) {
        StringBuilder b = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>");
        b.append(para(title, true, 32, "center"));
        for (String l : text.replace("\r", "").split("\n")) {
            String t = l.strip();
            if (t.equalsIgnoreCase(title) || t.equalsIgnoreCase("# " + title)) continue;
            boolean h = t.startsWith("#");
            b.append(para(t.replaceFirst("^#+\\s*", "").replace("**", ""), h, h ? 24 : 22, h ? "left" : "both"));
        }
        b.append("<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1418\" w:right=\"1418\" w:bottom=\"1418\" w:left=\"1418\" w:header=\"709\" w:footer=\"709\" w:gutter=\"0\"/></w:sectPr></w:body></w:document>");
        Map<String, byte[]> f = new LinkedHashMap<>();
        f.put("[Content_Types].xml", ("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/>"
            + "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/></Types>").getBytes(StandardCharsets.UTF_8));
        f.put("_rels/.rels", ("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>").getBytes(StandardCharsets.UTF_8));
        f.put("word/document.xml", b.toString().getBytes(StandardCharsets.UTF_8));
        return zip(f);
    }
    private static String para(String t, boolean bold, int size, String align) {
        return "<w:p><w:pPr><w:spacing w:after=\"120\" w:line=\"276\" w:lineRule=\"auto\"/><w:jc w:val=\"" + align + "\"/></w:pPr>" + (t.isEmpty() ? "" : "<w:r><w:rPr><w:rFonts w:ascii=\"Arial\" w:hAnsi=\"Arial\" w:cs=\"Arial\"/>" + (bold ? "<w:b/>" : "")
            + "<w:sz w:val=\"" + size + "\"/></w:rPr><w:t xml:space=\"preserve\">" + esc(t) + "</w:t></w:r>") + "</w:p>";
    }
}
