package cn.edu.group2.academic;

import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.core.env.Environment;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api")
public class ResearchCard {
    private final AuthService auth;
    private final Db db;
    private final ObjectMapper json;
    private final String clientId,secret,callback,endpoint;
    private static final Set<String> FIELDS=Set.of("avatar","aliases","education","employment","interests","github","affiliation");
    private static final Set<String> STANDARD=Set.of("aboutMe","websites","orcid","verifiedOrcid");
    ResearchCard(AuthService auth,Db db,ObjectMapper json,Environment env) {
        this.auth=auth;this.db=db;this.json=json;
        clientId=env.getProperty("APP_ORCID_CLIENT_ID","");
        secret=env.getProperty("APP_ORCID_CLIENT_SECRET","");
        callback=env.getProperty("APP_PUBLIC_ORIGIN","")+"/api/web/account.html";
        endpoint=env.getProperty("APP_ORCID_SANDBOX",Boolean.class,false)?"https://sandbox.orcid.org":"https://orcid.org";
    }
    private boolean configured() { return !clientId.isBlank()&&!secret.isBlank()&&callback.startsWith("https://"); }
    private static String encode(String raw) {return URLEncoder.encode(raw,StandardCharsets.UTF_8);}
    private String identity(String user) {
        var found=db.rows("SELECT orcid FROM desk_identity WHERE user_id=?",user);
        return found.isEmpty()?"":found.getFirst().get("orcid").toString();
    }
    @PostMapping("/me/orcid/start") @Transactional
    Object start(HttpServletRequest request) {
        var user=auth.require(request).id();
        if (!configured()) throw ApiException.bad("尚未配置 ORCID 授权，请使用平台核验");
        String state=auth.newToken();
        db.update("DELETE FROM desk_challenge WHERE user_id=? AND purpose='ORCID'",user);
        db.update("INSERT INTO desk_challenge(token_hash,user_id,purpose,destination,issued_at,expires_at) VALUES(?,?,'ORCID','',?,?)",
            AuthService.hash(state),user,Db.now(),Db.now()+600000);
        return Map.of("href",endpoint+"/oauth/authorize?client_id="+encode(clientId)+"&response_type=code&scope=%2Fauthenticate&redirect_uri="+encode(callback)+"&state="+state);
    }
    record Callback(@NotBlank @Size(max=120) String state,@NotBlank @Size(max=512) String code) {}
    @PostMapping("/me/orcid/finish")
    Object finish(HttpServletRequest request,@RequestBody @Valid Callback body) {
        String user=auth.require(request).id();
        if (!configured()||db.update("DELETE FROM desk_challenge WHERE token_hash=? AND user_id=? AND purpose='ORCID' AND expires_at>?",
            AuthService.hash(body.state()),user,Db.now())==0) throw ApiException.bad("授权已失效，请重新发起");
        String orcid;
        try {
            var post=HttpRequest.newBuilder(URI.create(endpoint+"/oauth/token")).timeout(Duration.ofSeconds(10))
                .header("Content-Type","application/x-www-form-urlencoded").header("Accept","application/json")
                .POST(HttpRequest.BodyPublishers.ofString("client_id="+encode(clientId)+"&client_secret="+encode(secret)+
                    "&grant_type=authorization_code&code="+encode(body.code())+"&redirect_uri="+encode(callback))).build();
            try (var client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
                var response=client.send(post,HttpResponse.BodyHandlers.ofString());
                if (response.statusCode()!=200) throw ApiException.bad("授权失败");
                orcid=ProfileService.normalizeOrcid(json.readTree(response.body()).path("orcid").asText(""));
                if (orcid.isBlank()) throw ApiException.bad("未获得 ORCID");
            }
        } catch(Exception error) {
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            throw ApiException.bad("未取得有效 ORCID，请重新授权");
        }
        if (db.count("SELECT COUNT(*) FROM desk_identity WHERE user_id=? OR orcid=?",user,orcid)>0)
            throw ApiException.conflict("已有绑定，请先解绑或通过我的反馈提交申诉");
        db.update("INSERT INTO desk_identity(user_id,orcid,bound_at) SELECT id,?,? FROM app_user WHERE id=? AND closed_at IS NULL",orcid,Db.now(),user);
        return Map.of("orcid",orcid);
    }
    @DeleteMapping("/me/orcid")
    Object unlink(HttpServletRequest request) {
        String user=auth.require(request).id();
        db.update("DELETE FROM desk_identity WHERE user_id=?",user);
        return Map.of("ok",true);
    }
    record Resume(boolean published,@NotNull @Size(max=7) Map<String,@NotNull @Size(max=2000) String> fields,
                  @NotNull @Size(max=12) Set<@NotBlank String> visible,@NotNull @Size(max=5) List<@NotBlank @Size(max=36) String> pinned) {}
    @PostMapping("/me/resume") @Transactional
    Object save(HttpServletRequest request,@RequestBody @Valid Resume input) {
        String user=auth.require(request).id();
        db.one("SELECT id FROM app_user WHERE id=? AND closed_at IS NULL FOR UPDATE",user);
        if (!FIELDS.containsAll(input.fields().keySet())||input.visible().stream().anyMatch(k->!FIELDS.contains(k)&&!STANDARD.contains(k)))
            throw ApiException.bad("履历字段无效");
        for (String key:List.of("avatar","github")) {
            String url=input.fields().getOrDefault(key,"");
            if (url.isBlank()) continue;
            try {
                URI u=URI.create(url);
                if (!"https".equals(u.getScheme())||u.getUserInfo()!=null||u.getHost()==null||
                    key.equals("github")&&!"github.com".equalsIgnoreCase(u.getHost())) throw new IllegalArgumentException();
            } catch(IllegalArgumentException e) { throw ApiException.bad("头像和 GitHub 请填写有效 HTTPS 地址"); }
        }
        if (input.published()&&db.count("SELECT COUNT(*) FROM portal_binding WHERE user_id=?",user)==0) throw ApiException.bad("请先完成学者门户认领");
        for (String work:input.pinned()) db.one("SELECT work_id FROM outcome_binding WHERE user_id=? AND work_id=?",user,work);
        db.update("DELETE FROM desk_resume WHERE user_id=?",user);
        db.update("INSERT INTO desk_resume(user_id,published,fields_json,public_json,pinned_json,public_aliases,updated_at) VALUES(?,?,?,?,?,?,?)",
            user,input.published(),json.writeValueAsString(input.fields()),json.writeValueAsString(input.visible()),
            json.writeValueAsString(input.pinned()),input.visible().contains("aliases")?input.fields().getOrDefault("aliases",""):"",Db.now());
        return Map.of("ok",true);
    }
    private Map<String,Object> stored(String user) {
        var data=db.rows("SELECT * FROM desk_resume WHERE user_id=?",user);
        if (data.isEmpty()) return new LinkedHashMap<>(Map.of("published",false,"fields",Map.of(),"visible",List.of(),"pinned",List.of()));
        var item=data.getFirst();
        return new LinkedHashMap<>(Map.of("published",item.get("published"),"fields",json.readValue(item.get("fieldsJson").toString(),Map.class),
            "visible",json.readValue(item.get("publicJson").toString(),List.class),"pinned",json.readValue(item.get("pinnedJson").toString(),List.class)));
    }
    @GetMapping("/me/resume")
    Object get(HttpServletRequest request) {
        var actor=auth.require(request);
        var resume=stored(actor.id());
        resume.put("verifiedOrcid",identity(actor.id()));resume.put("oauth",configured());
        resume.put("works",db.rows("SELECT w.id,w.title FROM outcome_binding b JOIN work w ON b.work_id=w.id WHERE b.user_id=? AND w.lifecycle_state<>'DELETED' ORDER BY w.year DESC",actor.id()));
        return resume;
    }
    @GetMapping("/research-card/{id}")
    @Transactional(readOnly=true)
    Object card(@PathVariable String id) {
        var row=db.one("""
            SELECT p.user_id,s.id,s.name,s.simulated,u.about_me,u.orcid,u.websites_json FROM portal_binding p
              JOIN scholar s ON s.id=p.scholar_id JOIN app_user u ON u.id=p.user_id
              JOIN desk_resume r ON r.user_id=u.id WHERE p.scholar_id=? AND u.role='RESEARCHER' AND r.published=TRUE AND u.closed_at IS NULL
            """,id);
        String user=row.get("userId").toString();
        var settings=stored(user);
        if (!Boolean.TRUE.equals(settings.get("published"))) throw ApiException.notFound();
        var allowed=(List<?>)settings.get("visible");
        var fields=new LinkedHashMap<String,Object>();
        for (var entry:((Map<?,?>)settings.get("fields")).entrySet())
            if (allowed.contains(entry.getKey())&&FIELDS.contains(entry.getKey())) fields.put(entry.getKey().toString(),entry.getValue());
        for (String key:STANDARD) if (allowed.contains(key)) fields.put(key,switch(key) {
            case "websites" -> json.readTree(row.get("websitesJson").toString());
            case "verifiedOrcid" -> identity(user);
            default -> row.get(key);
        });
        var works=db.rows("""
            SELECT w.id,w.type,w.title,w.year,w.citation_count,w.doi,w.venue,w.revision,w.lifecycle_state
            FROM outcome_binding b JOIN work w ON w.id=b.work_id
            WHERE b.user_id=? AND b.scholar_id=? AND w.simulated=? AND w.lifecycle_state<>'DELETED'
            ORDER BY w.year DESC,w.revision DESC
            """,user,id,row.get("simulated"));
        for (var work:works) work.put("pinned",((List<?>)settings.get("pinned")).contains(work.get("id")));
        var people=db.rows("""
            SELECT c.scholar_id,c.name,COUNT(DISTINCT c.work_id) AS total FROM outcome_binding b JOIN work w ON w.id=b.work_id
              JOIN contributor c ON c.work_id=w.id WHERE b.user_id=? AND b.scholar_id=? AND w.simulated=?
              AND c.scholar_id<>? AND w.lifecycle_state<>'DELETED' GROUP BY c.scholar_id,c.name ORDER BY total DESC LIMIT 20
            """,user,id,row.get("simulated"),id);
        // Count changes only between available catalog observations from the same named source.
        var changes=db.rows("""
            SELECT observed.id,observed.revision,observed.citation_count,observed.citation_source,observed.prior_count
            FROM (
                SELECT r.id,r.revision,r.citation_count,r.citation_source,
                       LAG(r.citation_count) OVER(PARTITION BY r.id,r.citation_source ORDER BY r.revision) AS prior_count
                FROM outcome_binding b JOIN work w ON w.id=b.work_id JOIN work_revision r ON r.id=w.id
                WHERE b.user_id=? AND b.scholar_id=? AND w.simulated=? AND w.lifecycle_state<>'DELETED'
                    AND r.simulated=w.simulated AND r.lifecycle_state<>'DELETED'
                    AND r.revision>=(SELECT minimum_available_revision FROM catalog_retention WHERE id=1)
                    AND r.revision<=(SELECT revision FROM catalog_release WHERE id=1)
                    AND r.citation_count IS NOT NULL AND r.citation_source<>''
            ) observed WHERE observed.citation_count<>observed.prior_count
            ORDER BY observed.revision DESC,observed.id LIMIT 20
            """,user,id,row.get("simulated"));
        return Map.of("id",id,"name",row.get("name"),"simulated",row.get("simulated"),"fields",fields,
            "works",works,"people",people,"citationChanges",changes);
    }
}
