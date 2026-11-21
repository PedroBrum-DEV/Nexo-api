package br.com.nexo;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** JSON sem dependências: lê para árvore (Map/List/String/Long/Double/Boolean/null), escreve e converte de/para classes com campos públicos. */
public final class Json {
    private Json() {}

    public static final class JsonException extends RuntimeException {
        public JsonException(String m) { super(m); }
    }

    // ---------------------------------------------------------------- leitura
    public static Object parse(String s) {
        P p = new P(s);
        p.ws();
        Object v = p.value(0);
        p.ws();
        if (p.i != s.length()) throw new JsonException("Texto depois do fim do JSON");
        return v;
    }

    private static final class P {
        final String s; int i;
        P(String s) { this.s = s; }
        void ws() { while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; }
        char peek() { if (i >= s.length()) throw new JsonException("JSON incompleto"); return s.charAt(i); }
        void expect(char c) { if (peek() != c) throw new JsonException("Esperava '" + c + "' na posição " + i); i++; }

        Object value(int depth) {
            if (depth > 64) throw new JsonException("JSON aninhado demais");
            char c = peek();
            switch (c) {
                case '{': return object(depth);
                case '[': return array(depth);
                case '"': return string();
                case 't': lit("true"); return Boolean.TRUE;
                case 'f': lit("false"); return Boolean.FALSE;
                case 'n': lit("null"); return null;
                default: return number();
            }
        }
        void lit(String w) { if (!s.startsWith(w, i)) throw new JsonException("Valor inválido na posição " + i); i += w.length(); }

        Map<String, Object> object(int depth) {
            Map<String, Object> m = new LinkedHashMap<>();
            expect('{'); ws();
            if (peek() == '}') { i++; return m; }
            while (true) {
                ws(); String k = string(); ws(); expect(':'); ws();
                m.put(k, value(depth + 1)); ws();
                char c = peek(); i++;
                if (c == '}') return m;
                if (c != ',') throw new JsonException("Esperava ',' ou '}' na posição " + (i - 1));
            }
        }
        List<Object> array(int depth) {
            List<Object> l = new ArrayList<>();
            expect('['); ws();
            if (peek() == ']') { i++; return l; }
            while (true) {
                ws(); l.add(value(depth + 1)); ws();
                char c = peek(); i++;
                if (c == ']') return l;
                if (c != ',') throw new JsonException("Esperava ',' ou ']' na posição " + (i - 1));
            }
        }
        String string() {
            expect('"');
            StringBuilder b = new StringBuilder();
            while (true) {
                if (i >= s.length()) throw new JsonException("Texto sem fechamento");
                char c = s.charAt(i++);
                if (c == '"') return b.toString();
                if (c < 0x20) throw new JsonException("Caractere de controle no texto");
                if (c != '\\') { b.append(c); continue; }
                if (i >= s.length()) throw new JsonException("Escape incompleto");
                char e = s.charAt(i++);
                switch (e) {
                    case '"': b.append('"'); break;
                    case '\\': b.append('\\'); break;
                    case '/': b.append('/'); break;
                    case 'b': b.append('\b'); break;
                    case 'f': b.append('\f'); break;
                    case 'n': b.append('\n'); break;
                    case 'r': b.append('\r'); break;
                    case 't': b.append('\t'); break;
                    case 'u':
                        if (i + 4 > s.length()) throw new JsonException("Escape \\u incompleto");
                        try { b.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); } catch (NumberFormatException ex) { throw new JsonException("Escape \\u inválido"); }
                        i += 4; break;
                    default: throw new JsonException("Escape inválido");
                }
            }
        }
        Object number() {
            int st = i;
            if (i < s.length() && s.charAt(i) == '-') i++;
            while (i < s.length() && "0123456789.eE+-".indexOf(s.charAt(i)) >= 0) i++;
            String t = s.substring(st, i);
            if (t.isEmpty() || t.equals("-")) throw new JsonException("Valor inválido na posição " + st);
            try {
                if (t.indexOf('.') < 0 && t.indexOf('e') < 0 && t.indexOf('E') < 0) return Long.parseLong(t);
                return Double.parseDouble(t);
            } catch (NumberFormatException ex) { throw new JsonException("Número inválido: " + t); }
        }
    }

    // ---------------------------------------------------------------- escrita
    public static String write(Object o) {
        StringBuilder b = new StringBuilder();
        w(b, o, 0);
        return b.toString();
    }

    private static void w(StringBuilder b, Object o, int depth) {
        if (depth > 64) throw new JsonException("Estrutura profunda demais");
        if (o == null) { b.append("null"); return; }
        if (o instanceof String s) { str(b, s); return; }
        if (o instanceof Boolean || o instanceof Integer || o instanceof Long || o instanceof Short || o instanceof Byte) { b.append(o); return; }
        if (o instanceof Double || o instanceof Float) {
            double d = ((Number) o).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) { b.append("null"); return; }
            if (d == Math.rint(d) && Math.abs(d) < 1e15) b.append((long) d); else b.append(d);
            return;
        }
        if (o instanceof Number n) { b.append(n); return; }
        if (o instanceof Map<?, ?> m) {
            b.append('{'); boolean first = true;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (!first) b.append(','); first = false;
                str(b, String.valueOf(e.getKey())); b.append(':'); w(b, e.getValue(), depth + 1);
            }
            b.append('}'); return;
        }
        if (o instanceof Collection<?> c) {
            b.append('['); boolean first = true;
            for (Object x : c) { if (!first) b.append(','); first = false; w(b, x, depth + 1); }
            b.append(']'); return;
        }
        if (o instanceof Object[] arr) { w(b, List.of(arr), depth); return; }
        // objeto com campos públicos (campos nulos são omitidos)
        b.append('{'); boolean first = true;
        for (Field f : o.getClass().getFields()) {
            if (Modifier.isStatic(f.getModifiers()) || Modifier.isTransient(f.getModifiers())) continue;
            Object v;
            try { v = f.get(o); } catch (IllegalAccessException e) { throw new JsonException(e.getMessage()); }
            if (v == null) continue;
            if (!first) b.append(','); first = false;
            str(b, f.getName()); b.append(':'); w(b, v, depth + 1);
        }
        b.append('}');
    }

    private static void str(StringBuilder b, String s) {
        b.append('"');
        for (int k = 0; k < s.length(); k++) {
            char c = s.charAt(k);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                case '\b': b.append("\\b"); break;
                case '\f': b.append("\\f"); break;
                default:
                    if (c < 0x20 || c == 0x2028 || c == 0x2029) b.append(String.format("\\u%04x", (int) c)); else b.append(c);
            }
        }
        b.append('"');
    }

    // ---------------------------------------------------------------- conversão
    public static <T> T read(String json, Class<T> c) { return convert(parse(json), c); }

    /** Objeto/classe -> árvore (Map/List/...), para montar respostas e comparar. */
    public static Object tree(Object o) { return parse(write(o)); }

    @SuppressWarnings("unchecked")
    public static <T> T convert(Object t, Type type) {
        return (T) conv(t, type);
    }

    private static Object conv(Object t, Type type) {
        Class<?> raw = type instanceof Class<?> c ? c : (Class<?>) ((ParameterizedType) type).getRawType();
        if (t == null) {
            if (raw == int.class) return 0;
            if (raw == long.class) return 0L;
            if (raw == double.class) return 0d;
            if (raw == boolean.class) return false;
            return null;
        }
        if (raw == Object.class) return t;
        if (raw == String.class) { if (t instanceof String) return t; throw new JsonException("Esperava texto"); }
        if (raw == boolean.class || raw == Boolean.class) { if (t instanceof Boolean) return t; throw new JsonException("Esperava verdadeiro ou falso"); }
        if (raw == int.class || raw == Integer.class) { if (t instanceof Number n) return n.intValue(); throw new JsonException("Esperava número"); }
        if (raw == long.class || raw == Long.class) { if (t instanceof Number n) return n.longValue(); throw new JsonException("Esperava número"); }
        if (raw == double.class || raw == Double.class) { if (t instanceof Number n) return n.doubleValue(); throw new JsonException("Esperava número"); }
        if (List.class.isAssignableFrom(raw)) {
            if (!(t instanceof List<?> src)) throw new JsonException("Esperava lista");
            Type el = type instanceof ParameterizedType pt ? pt.getActualTypeArguments()[0] : Object.class;
            List<Object> out = new ArrayList<>();
            for (Object x : src) out.add(conv(x, el));
            return out;
        }
        if (Map.class.isAssignableFrom(raw)) {
            if (!(t instanceof Map<?, ?> src)) throw new JsonException("Esperava objeto");
            Type el = type instanceof ParameterizedType pt ? pt.getActualTypeArguments()[1] : Object.class;
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : src.entrySet()) out.put(String.valueOf(e.getKey()), conv(e.getValue(), el));
            return out;
        }
        if (!(t instanceof Map<?, ?> src)) throw new JsonException("Esperava objeto");
        try {
            Object o = raw.getDeclaredConstructor().newInstance();
            for (Field f : raw.getFields()) {
                if (Modifier.isStatic(f.getModifiers()) || Modifier.isFinal(f.getModifiers())) continue;
                if (src.containsKey(f.getName())) f.set(o, conv(src.get(f.getName()), f.getGenericType()));
            }
            return o;
        } catch (ReflectiveOperationException e) {
            throw new JsonException("Não consegui montar " + raw.getSimpleName() + ": " + e.getMessage());
        }
    }
}
