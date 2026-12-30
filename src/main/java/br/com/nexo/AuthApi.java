package br.com.nexo;

import br.com.nexo.Http.Ctx;
import br.com.nexo.Models.*;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static br.com.nexo.Http.*;
import static br.com.nexo.Validators.*;

/** Conta, login, sessões, recuperação de senha, avatar, onboarding, exportação e exclusão (LGPD). */
public final class AuthApi {
    private static final long MIN = 60_000, QUARTER = 15 * MIN, HOUR = 60 * MIN, CODE_TTL = 10 * MIN;
    private static final int MAX_TRIES = 5, MAX_FAILS = 5;
    private final App app;
    private final Db db;
    private final Security sec;

    public AuthApi(App app) { this.app = app; this.db = app.db; this.sec = app.sec; }

    private long ttl() { return app.cfg.tokenTtlDays() * 24L * HOUR; }

    public void routes(Server s) {
        s.post("/api/auth/register", false, this::register);
        s.post("/api/auth/login", false, this::login);
        s.get("/api/signup", false, c -> c.json(200, Map.of("open", signupOpen())));
        s.post("/api/auth/refresh", true, this::refresh);
        s.post("/api/auth/logout", true, c -> { db.tx(() -> { db.s().sessions.remove(c.session.id); }); c.empty(204); });
        s.get("/api/me", true, c -> c.json(200, me(c.user)));
        s.put("/api/auth/password", true, this::changePassword);
        s.post("/api/auth/forgot", false, this::forgot);
        s.post("/api/auth/forgot/verify", false, this::verify);
        s.post("/api/auth/reset", false, this::reset);
        s.get("/api/auth/sessions", true, this::sessions);
        s.delete("/api/auth/sessions/:id", true, this::revokeOne);
        s.post("/api/auth/sessions/revoke-others", true, c -> { dropSessions(c.user.document, c.session.id); c.empty(204); });
        s.post("/api/auth/sessions/revoke-all", true, c -> { dropSessions(c.user.document, null); c.empty(204); });
        s.delete("/api/auth/account", true, this::deleteAccount);
        s.get("/api/account/export", true, this::export);
        s.put("/api/auth/avatar", true, this::setAvatar);
        s.delete("/api/auth/avatar", true, c -> { db.tx(() -> c.user.avatar = null); c.empty(204); });
        s.get("/api/me/onboarding", true, c -> c.json(200, db.read(() -> c.user.onboarding)));
        s.put("/api/me/onboarding", true, this::setOnboarding);
    }

    // ---------------------------------------------------------------- autenticação
    public void authenticate(Ctx c) {
        Map<String, Object> claims = sec.verify(c.bearer());
        if (claims == null) throw unauthorized();
        String sid = String.valueOf(claims.get("sid")), sub = String.valueOf(claims.get("sub"));
        long now = System.currentTimeMillis();
        // só leitura: gravar aqui marcaria o banco como alterado a cada requisição e regravaria tudo
        boolean ok = db.read(() -> {
            Session ses = db.s().sessions.get(sid);
            User u = db.s().users.get(sub);
            if (ses == null || u == null || !ses.document.equals(sub) || ses.expiresAt < now) return false;
            c.session = ses; c.user = u;
            return true;
        });
        if (!ok) throw unauthorized();
        if (now - db.read(() -> c.session.lastSeen) > MIN) db.tx(() -> { c.session.lastSeen = now; });
    }

    static Map<String, Object> publicUser(User u) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", u.type); m.put("document", u.document); m.put("name", u.name); m.put("email", u.email);
        if (u.company != null) m.put("company", u.company);
        if (u.avatar != null) m.put("avatar", u.avatar);
        return m;
    }

    private Session newSession(User u, Ctx c) {
        long now = System.currentTimeMillis();
        Session s = new Session();
        s.id = Security.uuid(); s.document = u.document; s.createdAt = now; s.lastSeen = now; s.expiresAt = now + ttl();
        String dev = c.obj().get("device") instanceof String d && !d.isBlank() ? d : c.header("User-Agent");
        s.device = (dev == null ? "Aparelho" : dev).replaceAll("[\\p{Cntrl}]", " ").trim();
        if (s.device.length() > 80) s.device = s.device.substring(0, 80);
        db.s().sessions.put(s.id, s);
        return s;
    }

    /** Usuário + o que a conta pode usar (o app esconde o Radar quando não está liberado). */
    Map<String, Object> me(User u) {
        Map<String, Object> m = publicUser(u);
        m.put("features", Map.of("radar", app.radar.allowed(u)));
        return m;
    }

    private Map<String, Object> issue(User u, Session s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("token", sec.sign(u.document, s.id, ttl()));
        m.put("user", me(u));
        return m;
    }

    /** Aceita contas novas? Com SIGNUP_OPEN=false, só enquanto não existe nenhuma conta. */
    private boolean signupOpen() { return app.cfg.signupOpen() || db.read(() -> db.s().users.isEmpty()); }

    private void register(Ctx c) {
        if (app.limiter.limited("register:" + c.ip, app.cfg.registerPerHour(), HOUR)) throw new ApiException(429, "Muitos cadastros deste endereço. Tente de novo mais tarde.");
        String type = c.str("type"), document = clean(c.str("document")), name = c.str("name"), email = c.str("email"), birth = c.str("birthDate"), pw = c.str("password"), company = c.str("company");
        if ("email".equals(type)) { registerEmail(c, name, email, pw); return; }
        if (!"cpf".equals(type) && !"cnpj".equals(type)) throw bad("Tipo de conta inválido.");
        boolean cpf = type.equals("cpf");
        if (!(cpf ? isCPF(document) : isCNPJ(document))) throw bad((cpf ? "CPF" : "CNPJ") + " inválido.");
        if (name == null || name.trim().split("\\s+").length < 2 || name.length() > 80) throw bad("Informe nome e sobrenome.");
        if (!cpf && (company == null || company.trim().length() < 2 || company.length() > 80)) throw bad("Informe o nome da empresa.");
        if (!emailOk(email)) throw bad("E-mail inválido.");
        Integer age = age(birth, LocalDate.now(app.zone));
        if (age == null || age > 120) throw bad("Data de nascimento inválida.");
        if (age < 18) throw bad("É preciso ter 18 anos ou mais.");
        if (!passOk(pw)) throw bad("Use pelo menos 8 caracteres, com letras e números.");
        String mail = email.trim().toLowerCase();
        String hash = sec.hashPassword(pw);
        Map<String, Object> out = db.tx(() -> {
            if (db.s().users.containsKey(document)) throw conflict("Já existe uma conta com este " + (cpf ? "CPF" : "CNPJ") + ". Entre com a sua senha.");
            // painel de uso particular (SIGNUP_OPEN=false): só a primeira conta, ou os documentos de RADAR_ACCOUNTS
            if (!app.cfg.signupOpen() && !db.s().users.isEmpty() && !app.cfg.radarAccounts().contains(document))
                throw new ApiException(403, "Este painel é de uso particular e não aceita novas contas. Entre com a sua conta.");
            if (byEmail(mail) != null) throw conflict("Já existe uma conta com este e-mail. Entre ou recupere a senha.");
            User u = new User();
            u.type = type; u.document = document; u.name = name.trim(); u.email = mail; u.birthDate = birth; u.hash = hash; u.createdAt = System.currentTimeMillis();
            if (!cpf) u.company = company.trim();
            app.plans.start(u);
            db.s().users.put(document, u);
            return issue(u, newSession(u, c));
        });
        c.json(201, out);
    }

    /** Cadastro rápido: só nome, e-mail e senha. O "documento" vira um identificador interno; CPF ou CNPJ fica para a hora de contratar. */
    private void registerEmail(Ctx c, String name, String email, String pw) {
        if (name == null || name.trim().length() < 2 || name.length() > 80) throw bad("Informe o seu nome.");
        if (!emailOk(email)) throw bad("E-mail inválido.");
        if (!Boolean.TRUE.equals(c.obj().get("adult"))) throw bad("Confirme que você tem 18 anos ou mais.");
        if (!passOk(pw)) throw bad("Use pelo menos 8 caracteres, com letras e números.");
        String mail = email.trim().toLowerCase(), hash = sec.hashPassword(pw);
        Map<String, Object> out = db.tx(() -> {
            if (!app.cfg.signupOpen() && !db.s().users.isEmpty()) throw new ApiException(403, "Este painel é de uso particular e não aceita novas contas. Entre com a sua conta.");
            if (byEmail(mail) != null) throw conflict("Já existe uma conta com este e-mail. Entre ou recupere a senha.");
            User u = new User();
            u.type = "email"; u.document = "U" + Security.uuid().replace("-", "").substring(0, 23).toUpperCase(); u.name = name.trim(); u.email = mail; u.hash = hash; u.createdAt = System.currentTimeMillis();
            app.plans.start(u);
            db.s().users.put(u.document, u);
            return issue(u, newSession(u, c));
        });
        c.json(201, out);
    }

    private User byEmail(String email) {
        String m = email == null ? "" : email.trim().toLowerCase();
        return m.isEmpty() ? null : db.s().users.values().stream().filter(u -> m.equals(u.email)).findFirst().orElse(null);
    }

    private void login(Ctx c) {
        String raw = c.str("document") == null ? "" : c.str("document").trim(); boolean mail = raw.contains("@");
        String document = mail ? raw.toLowerCase() : clean(raw), pw = c.str("password");
        if (app.limiter.limited("login:" + c.ip + ":" + document, 10, QUARTER)) throw new ApiException(429, "Muitas tentativas. Aguarde alguns minutos.");
        String stored; long lockedUntil;
        User u0 = db.read(() -> mail ? byEmail(document) : db.s().users.get(document));
        if (u0 == null) { sec.burn(pw); throw new ApiException(401, "CPF/CNPJ, e-mail ou senha incorretos."); }
        stored = db.read(() -> u0.hash); lockedUntil = db.read(() -> u0.lockedUntil);
        if (lockedUntil > System.currentTimeMillis()) throw new ApiException(429, "Conta bloqueada por alguns minutos após várias tentativas. Tente mais tarde ou recupere a senha.");
        boolean ok = pw != null && sec.checkPassword(pw, stored);
        if (!ok) {
            db.tx(() -> { if (++u0.failedLogins >= MAX_FAILS) { u0.lockedUntil = System.currentTimeMillis() + QUARTER; u0.failedLogins = 0; } });
            throw new ApiException(401, "CPF/CNPJ, e-mail ou senha incorretos.");
        }
        Map<String, Object> out = db.tx(() -> { u0.failedLogins = 0; u0.lockedUntil = 0; return issue(u0, newSession(u0, c)); });
        c.json(200, out);
    }

    /** Renova o token da sessão atual (e estende a validade da sessão). */
    private void refresh(Ctx c) {
        Map<String, Object> out = db.tx(() -> { c.session.expiresAt = System.currentTimeMillis() + ttl(); return issue(c.user, c.session); });
        c.json(200, out);
    }

    private void changePassword(Ctx c) {
        String cur = c.str("currentPassword"), next = c.str("newPassword");
        if (cur == null || !sec.checkPassword(cur, db.read(() -> c.user.hash))) throw forbidden("A senha atual não confere."); // 403: 401 faria o app deslogar
        if (!passOk(next)) throw bad("Use pelo menos 8 caracteres, com letras e números.");
        String hash = sec.hashPassword(next);
        db.tx(() -> { c.user.hash = hash; c.user.failedLogins = 0; c.user.lockedUntil = 0; dropSessionsLocked(c.user.document, c.session.id); });
        app.mailer.send(c.user.email, "Sua senha na Nexo foi alterada", "A senha da sua conta na Nexo foi alterada agora. Se não foi você, recupere o acesso pela opção \"Esqueceu a senha?\" e fale com o suporte.");
        c.empty(204);
    }

    // ---------------------------------------------------------------- recuperar senha (por e-mail)
    private void forgot(Ctx c) {
        String email = c.str("email") == null ? "" : c.str("email").trim().toLowerCase();
        if (app.limiter.limited("forgot:" + c.ip, 10, HOUR) || app.limiter.limited("forgot:" + email, 3, HOUR)) throw new ApiException(429, "Muitos pedidos. Tente de novo em uma hora.");
        if (emailOk(email)) {
            String[] sent = db.tx(() -> {
                User u = byEmail(email);
                if (u == null) return null;
                String code = Security.code6(), salt = Security.salt();
                Reset r = new Reset();
                r.document = u.document; r.salt = salt; r.codeHash = Security.sha256(salt + code); r.expires = System.currentTimeMillis() + CODE_TTL;
                db.s().resets.put(u.document, r);
                return new String[]{u.email, code};
            });
            if (sent != null) app.mailer.send(sent[0], sent[1] + " é o seu código da Nexo", "Seu código para recuperar a senha na Nexo é " + sent[1] + ".\nEle vale por 10 minutos. Se não foi você, ignore este e-mail.");
        }
        c.json(200, Map.of("ok", true)); // igual exista a conta ou não
    }

    private void verify(Ctx c) {
        String email = c.str("email") == null ? "" : c.str("email").trim().toLowerCase(), code = c.str("code") == null ? "" : c.str("code");
        if (app.limiter.limited("verify:" + c.ip, 30, HOUR)) throw new ApiException(429, "Muitas tentativas. Tente de novo mais tarde.");
        Object res = db.tx(() -> {
            User u = byEmail(email);
            Reset r = u == null ? null : db.s().resets.get(u.document);
            if (r == null || System.currentTimeMillis() > r.expires) return "Código inválido ou expirado. Peça um novo.";
            if (r.tries >= MAX_TRIES) return new ApiException(429, "Muitas tentativas. Peça um novo código.");
            if (!code.matches("\\d{6}") || !Security.safeEquals(Security.sha256(r.salt + code), r.codeHash)) {
                r.tries++;
                int left = MAX_TRIES - r.tries;
                return left > 0 ? (Object) ("Código incorreto. " + (left == 1 ? "Resta 1 tentativa" : "Restam " + left + " tentativas") + ".") : new ApiException(429, "Muitas tentativas. Peça um novo código.");
            }
            String token = Security.token();
            r.tokenHash = Security.sha256(token); r.codeHash = null; r.expires = System.currentTimeMillis() + CODE_TTL;
            return Map.of("resetToken", token);
        });
        if (res instanceof ApiException e) throw e;
        if (res instanceof String m) throw bad(m);
        c.json(200, res);
    }

    private void reset(Ctx c) {
        String token = c.str("resetToken") == null ? "" : c.str("resetToken"), next = c.str("newPassword");
        String th = Security.sha256(token);
        if (!passOk(next)) throw bad("Use pelo menos 8 caracteres, com letras e números.");
        String hash = sec.hashPassword(next);
        String email = db.tx(() -> {
            Reset r = db.s().resets.values().stream().filter(x -> x.tokenHash != null && Security.safeEquals(x.tokenHash, th) && System.currentTimeMillis() <= x.expires).findFirst().orElse(null);
            if (r == null) return null;
            User u = db.s().users.get(r.document);
            if (u == null) return null;
            u.hash = hash; u.failedLogins = 0; u.lockedUntil = 0;
            db.s().resets.remove(r.document);
            dropSessionsLocked(u.document, null);
            return u.email;
        });
        if (email == null) throw bad("Esta etapa expirou. Comece de novo.");
        app.mailer.send(email, "Sua senha na Nexo foi alterada", "A senha da sua conta na Nexo foi redefinida agora. Se não foi você, fale com o suporte.");
        c.empty(204);
    }

    // ---------------------------------------------------------------- sessões
    private void dropSessionsLocked(String document, String keep) {
        db.s().sessions.values().removeIf(x -> x.document.equals(document) && !x.id.equals(keep));
    }
    private void dropSessions(String document, String keep) { db.tx(() -> dropSessionsLocked(document, keep)); }

    private void sessions(Ctx c) {
        List<Map<String, Object>> out = db.read(() -> {
            List<Map<String, Object>> l = new ArrayList<>();
            for (Session x : db.s().sessions.values()) if (x.document.equals(c.user.document)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", x.id); m.put("device", x.device); m.put("createdAt", iso(x.createdAt)); m.put("lastSeen", iso(x.lastSeen)); m.put("current", x.id.equals(c.session.id));
                l.add(m);
            }
            l.sort((a, b) -> Boolean.compare((boolean) b.get("current"), (boolean) a.get("current")) != 0 ? Boolean.compare((boolean) b.get("current"), (boolean) a.get("current")) : ((String) b.get("lastSeen")).compareTo((String) a.get("lastSeen")));
            return l;
        });
        c.json(200, out);
    }
    static String iso(long ms) { return java.time.Instant.ofEpochMilli(ms).toString(); }

    private void revokeOne(Ctx c) {
        boolean ok = db.tx(() -> {
            Session x = db.s().sessions.get(c.params.get("id"));
            if (x == null || !x.document.equals(c.user.document)) return false;
            db.s().sessions.remove(x.id);
            return true;
        });
        if (!ok) throw notFound("Sessão não encontrada.");
        c.empty(204);
    }

    void sweep() {
        long now = System.currentTimeMillis();
        db.tx(() -> {
            db.s().sessions.values().removeIf(x -> x.expiresAt < now);
            db.s().resets.values().removeIf(x -> now > x.expires);
        });
    }

    // ---------------------------------------------------------------- LGPD: apagar e exportar
    private void deleteAccount(Ctx c) {
        if (app.limiter.limited("delete:" + c.user.document, 5, QUARTER)) throw new ApiException(429, "Muitas tentativas. Aguarde alguns minutos.");
        String pw = c.str("password");
        if (pw == null || !sec.checkPassword(pw, db.read(() -> c.user.hash))) throw forbidden("A senha não confere.");
        app.billing.close(c.user);      // antes de apagar: ninguém continua pagando por uma conta que não existe
        List<Agent> mine = db.read(() -> db.s().agents.values().stream().filter(a -> a.owner.equals(c.user.document)).toList());
        for (Agent a : mine) { try { app.wa.remove(a); } catch (Exception e) { System.err.println("[whatsapp] não consegui remover a instância de " + a.id + ": " + e.getMessage()); } }
        String d = c.user.document;
        app.google.unlink(d);
        db.tx(() -> {
            var s = db.s();
            s.agents.values().removeIf(x -> x.owner.equals(d));
            s.versions.values().removeIf(x -> x.owner.equals(d));
            s.conversations.values().removeIf(x -> x.owner.equals(d));
            s.requests.values().removeIf(x -> x.owner.equals(d));
            s.appts.values().removeIf(x -> x.owner.equals(d));
            s.leads.values().removeIf(x -> x.owner.equals(d));
            s.docs.values().removeIf(x -> x.owner.equals(d));
            s.events.removeIf(x -> x.owner.equals(d));
            s.notifications.removeIf(x -> x.owner.equals(d));        // avisos guardam nome, telefone e horário de clientes
            s.radar.remove(d);
            s.prospects.values().removeIf(x -> x.owner.equals(d));
            s.irisChats.values().removeIf(x -> x.owner.equals(d));
            s.irisDocs.values().removeIf(x -> x.owner.equals(d));
            s.meetings.values().removeIf(x -> x.owner.equals(d));
            s.sessions.values().removeIf(x -> x.document.equals(d));
            s.resets.remove(d);
            s.users.remove(d);
        });
        c.empty(204);
    }

    private void export(Ctx c) {
        String d = c.user.document;
        Map<String, Object> out = db.read(() -> {
            var s = db.s();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("exportedAt", iso(System.currentTimeMillis()));
            Map<String, Object> acc = (Map<String, Object>) Json.tree(c.user);
            acc.remove("hash"); acc.remove("failedLogins"); acc.remove("lockedUntil");
            m.put("account", acc);
            m.put("sessions", s.sessions.values().stream().filter(x -> x.document.equals(d)).toList());
            m.put("agents", s.agents.values().stream().filter(x -> x.owner.equals(d)).map(a -> { Map<String, Object> t = (Map<String, Object>) Json.tree(a); t.remove("webhookSecret"); return t; }).toList());
            m.put("versions", s.versions.values().stream().filter(x -> x.owner.equals(d)).toList());
            m.put("conversations", s.conversations.values().stream().filter(x -> x.owner.equals(d)).toList());
            m.put("requests", s.requests.values().stream().filter(x -> x.owner.equals(d)).toList());
            m.put("appointments", s.appts.values().stream().filter(x -> x.owner.equals(d)).toList());
            m.put("leads", s.leads.values().stream().filter(x -> x.owner.equals(d)).toList());
            m.put("documents", s.docs.values().stream().filter(x -> x.owner.equals(d)).toList());
            m.put("notifications", s.notifications.stream().filter(x -> x.owner.equals(d)).toList());
            m.put("radar", s.radar.get(d));
            m.put("radarCompanies", s.prospects.values().stream().filter(x -> x.owner.equals(d)).toList());
            m.put("irisChats", s.irisChats.values().stream().filter(x -> x.owner.equals(d)).toList());
            m.put("irisDocuments", s.irisDocs.values().stream().filter(x -> x.owner.equals(d)).toList());
            m.put("meetings", s.meetings.values().stream().filter(x -> x.owner.equals(d)).toList());
            GoogleLink g = s.googleLinks.get(d); m.put("googleCalendar", g == null ? null : Map.of("email", String.valueOf(g.email), "connectedAt", iso(g.at)));
            return m;
        });
        c.json(200, out);
    }

    // ---------------------------------------------------------------- perfil
    private void setAvatar(Ctx c) {
        String kind = c.str("kind");
        Avatar a = new Avatar();
        if ("photo".equals(kind)) {
            String uri = c.str("uri");
            if (uri == null || !uri.matches("^data:image/(png|jpeg|webp);base64,[A-Za-z0-9+/=]+$")) throw bad("Imagem inválida. Use PNG, JPEG ou WebP.");
            if (uri.length() > 400_000) throw new ApiException(413, "Imagem grande demais. Reduza para 320 px.");
            a.kind = "photo"; a.uri = uri;
        } else if ("preset".equals(kind)) {
            String id = c.str("id");
            if (id == null || !id.matches("^[a-z0-9-]{1,32}$")) throw bad("Avatar inválido.");
            a.kind = "preset"; a.id = id;
        } else throw bad("Escolha uma foto ou um avatar.");
        db.tx(() -> c.user.avatar = a);
        c.json(200, Map.of("avatar", a));
    }

    @SuppressWarnings("unchecked")
    private void setOnboarding(Ctx c) {
        Object d = c.obj().get("dismissed"), t = c.obj().get("tested");
        if (d != null && !(d instanceof Boolean)) throw bad("Valor inválido em \"dismissed\".");
        if (t != null && !(t instanceof Map)) throw bad("Valor inválido em \"tested\".");
        db.tx(() -> {
            if (d instanceof Boolean b) c.user.onboarding.dismissed = b;
            if (t instanceof Map<?, ?> m) {
                Map<String, Boolean> next = new LinkedHashMap<>();
                for (Map.Entry<?, ?> e : m.entrySet()) if (Boolean.TRUE.equals(e.getValue()) && db.s().agents.containsKey(String.valueOf(e.getKey())) && db.s().agents.get(String.valueOf(e.getKey())).owner.equals(c.user.document)) next.put(String.valueOf(e.getKey()), true);
                c.user.onboarding.tested = next;
            }
        });
        c.json(200, db.read(() -> c.user.onboarding));
    }
}
