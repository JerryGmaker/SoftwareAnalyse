package cn.edu.group2.academic;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.Semaphore;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class AuthService {
    static final Duration REMEMBER_FOR=Duration.ofDays(30);
    private static final long SESSION_MILLIS=Duration.ofHours(8).toMillis();
    private final Db db;
    private final ObjectMapper json;
    private final InstitutionDirectoryService institutions;
    private final Pbkdf2PasswordEncoder encoder = Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    private final Semaphore passwordSlots = new Semaphore(2);
    private final SecureRandom random = new SecureRandom();
    private final String dummyHash;
    public AuthService(Db db,ObjectMapper json,InstitutionDirectoryService institutions) { this.db=db; this.json=json;this.institutions=institutions; dummyHash=encoder.encode("unused-timing-equalizer"); }
    record Actor(String id,String username,String displayName,String role) {
        void admin() { if (!role.equals("ADMIN")) throw ApiException.forbidden(); }
        void researcher() { if (!role.equals("RESEARCHER")) throw ApiException.forbidden(); }
    }
    public Actor require(HttpServletRequest request) {
        String session=bearerHash(request);
        if(session==null) throw unauthorized();
        var rows=db.rows("SELECT u.id,u.username,u.display_name,u.role FROM auth_session s JOIN app_user u ON u.id=s.user_id WHERE s.token_hash=? AND s.expires_at>? AND u.closed_at IS NULL",session,Db.now());
        if(rows.isEmpty()) throw unauthorized();
        return actor(rows.getFirst());
    }
    private static Actor actor(Map<String,Object> u) {
        return new Actor(u.get("id").toString(),u.get("username").toString(),u.get("displayName").toString(),u.get("role").toString());
    }
    static String bearerHash(HttpServletRequest request) {
        String header=request.getHeader("Authorization");
        return header!=null&&header.startsWith("Bearer ")&&header.length()<=200?hash(header.substring(7)):null;
    }
    public Map<String,Object> profile(Actor actor) {
        var value=new LinkedHashMap<>(db.one("""
            SELECT u.id,u.username,u.display_name,u.role,u.orcid,u.websites_json,u.about_me,u.profile_version,
                   p.scholar_id,s.name AS scholar_name,s.institution_id,i.name AS institution_name
            FROM app_user u LEFT JOIN portal_binding p ON p.user_id=u.id
            LEFT JOIN scholar s ON s.id=p.scholar_id LEFT JOIN institution i ON i.id=s.institution_id
            WHERE u.id=?
            """,actor.id()));
        value.put("websites",json.readTree(value.remove("websitesJson").toString()));
        String raw=Objects.toString(value.get("institutionId"),"");if(!raw.isBlank()) {long revision=db.count("SELECT revision FROM catalog_release WHERE id=1");String canonical=institutions.canonical(raw,revision);var institution=institutions.profile(canonical,revision);value.put("rawInstitutionId",raw);value.put("institutionId",canonical);value.put("canonicalInstitutionId",canonical);value.put("institutionName",institution.get("name"));value.put("institutionState",institution.get("state"));}
        return value;
    }
    @Transactional
    public Map<String,Object> login(String username,String password) {
        return login(username,password,false,null).session();
    }
    record LoginSession(Map<String,Object> session,String rememberToken) {}
    @Transactional
    public LoginSession login(String username,String password,boolean remember,String previousRememberToken) {
        return login(username,password,remember,previousRememberToken,"");
    }
    @Transactional
    public LoginSession login(String username,String password,boolean remember,String previousRememberToken,String device) {
        enterPasswordSlot();
        try {
            var users=db.rows("SELECT * FROM app_user WHERE username=? AND closed_at IS NULL FOR UPDATE",username.toLowerCase(Locale.ROOT));
            boolean valid=encoder.matches(password,users.isEmpty()?dummyHash:users.getFirst().get("passwordHash").toString());
            if(users.isEmpty()||!valid) throw new ApiException(401,"INVALID_CREDENTIALS","账号或密码不正确");
            var actor=actor(users.getFirst());
            long now=Db.now();
            db.update("DELETE FROM auth_session WHERE expires_at<=?",now);
            String previous=rememberHash(previousRememberToken);
            if(previous!=null) db.update("DELETE FROM auth_session WHERE token_hash=?",previous);
            String remembered=remember?newToken():null;
            String parent=rememberHash(remembered);
            if(parent!=null) db.update("INSERT INTO auth_session(token_hash,user_id,expires_at,device,issued_at) VALUES(?,?,?,?,?)",parent,actor.id(),now+REMEMBER_FOR.toMillis(),device,now);
            return new LoginSession(issue(actor,now+SESSION_MILLIS,parent,device),remembered);
        } finally { passwordSlots.release(); }
    }
    @Transactional
    public Map<String,Object> restore(String rememberToken) {
        String parent=rememberHash(rememberToken);
        if(parent==null) throw unauthorized();
        long now=Db.now();
        var matches=db.rows("SELECT user_id,expires_at,device FROM auth_session WHERE token_hash=? AND expires_at>? FOR UPDATE",parent,now);
        if(matches.isEmpty()) throw unauthorized();
        var remembered=matches.getFirst();
        var actor=actor(db.one("SELECT id,username,display_name,role FROM app_user WHERE id=?",remembered.get("userId")));
        db.update("DELETE FROM auth_session WHERE remember_token_hash=? AND expires_at<=?",parent,now);
        return issue(actor,Math.min(now+SESSION_MILLIS,((Number)remembered.get("expiresAt")).longValue()),parent,remembered.get("device").toString());
    }
    private Map<String,Object> issue(Actor actor,long expiry,String parent,String device) {
        String token=newToken();
        db.update("INSERT INTO auth_session(token_hash,user_id,expires_at,remember_token_hash,device,issued_at) VALUES(?,?,?,?,?,?)",hash(token),actor.id(),expiry,parent,device,Db.now());
        return Map.of("token",token,"expiresAt",expiry,"user",profile(actor));
    }
    String newToken() {
        byte[] bytes=new byte[32];random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
    void verifyPassword(String user,String password) {
        enterPasswordSlot();
        try {
            String stored=db.one("SELECT password_hash FROM app_user WHERE id=? AND closed_at IS NULL FOR UPDATE",user).get("passwordHash").toString();
            if (!encoder.matches(password,stored)) throw ApiException.bad("当前密码不正确");
        } finally {passwordSlots.release();}
    }
    void replacePassword(String user,String password) {
        if (password==null||password.isBlank()||password.length()<12||password.length()>128) throw ApiException.bad("密码为 12–128 位");
        enterPasswordSlot();
        try {
            db.update("UPDATE app_user SET password_hash=? WHERE id=? AND closed_at IS NULL",encoder.encode(password),user);
            db.update("DELETE FROM auth_session WHERE user_id=?",user);
            db.update("DELETE FROM desk_challenge WHERE user_id=?",user);
        } finally {passwordSlots.release();}
    }
    private static String rememberHash(String raw) {
        // A remembered cookie is only a credential for the restore endpoint.
        return raw!=null&&raw.matches("[A-Za-z0-9_-]{43}")?hash("remember:"+raw):null;
    }
    @Transactional
    public Map<String,Object> register(String username,String password,String displayName) {
        if(!username.matches("[a-zA-Z0-9_.-]{3,40}")||password.length()<12||password.length()>128||displayName.isBlank()||displayName.length()>100) throw ApiException.bad("账号为 3–40 位字母数字，密码为 12–128 位，姓名不能为空");
        enterPasswordSlot();
        try {
            String id=createUser(username.toLowerCase(Locale.ROOT),password,displayName,"USER");
            return Map.of("id",id,"message","注册成功，请登录；科研人员身份需另行申请审核");
        } finally {passwordSlots.release();}
    }
    String createUser(String username,String password,String displayName,String role) {
        String id=Db.id();
        db.update("INSERT INTO app_user(id,username,password_hash,display_name,role,created_at) VALUES(?,?,?,?,?,?)",id,username,encoder.encode(password),displayName,role,Db.now());
        return id;
    }
    @Transactional
    public boolean logout(HttpServletRequest request,String rememberToken) {
        String bearer=bearerHash(request);
        String cookie=rememberHash(rememberToken);
        var sessions=bearer==null?List.<Map<String,Object>>of():db.rows(
            "SELECT remember_token_hash FROM auth_session WHERE token_hash=? AND expires_at>?",bearer,Db.now());
        if(!sessions.isEmpty()) {
            Object parent=sessions.getFirst().get("rememberTokenHash");
            db.update("DELETE FROM auth_session WHERE token_hash=?",parent==null?bearer:parent);
            return cookie!=null&&cookie.equals(parent);
        }
        if(cookie==null||!"application/json".equals(request.getContentType())) throw unauthorized();
        db.update("DELETE FROM auth_session WHERE token_hash=?",cookie);
        return true;
    }
    private void enterPasswordSlot() { if(!passwordSlots.tryAcquire()) throw new ApiException(429,"AUTH_BUSY","登录请求较多，请稍后重试"); }
    private static ApiException unauthorized() { return new ApiException(401,"UNAUTHENTICATED","请登录，或重新登录以更新会话"); }
    static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch(NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
