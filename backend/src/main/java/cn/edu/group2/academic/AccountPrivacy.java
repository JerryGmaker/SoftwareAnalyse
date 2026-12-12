package cn.edu.group2.academic;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
@Transactional
public class AccountPrivacy {
    private final Db db;
    private final AuthService auth;
    private final DeskMail mail;
    private final ApplicationEventPublisher events;
    private static final List<String> PRIVATE=List.of("library_favorite","library_reading","library_search","lab_import",
        "lab_note","lab_plan","lab_topic","lab_merge","lab_comparison","desk_subscription","desk_message","desk_mute",
        "desk_contact","desk_identity","desk_resume","search_preference");

    AccountPrivacy(Db db,AuthService auth,DeskMail mail,ApplicationEventPublisher events) {
        this.db=db;this.auth=auth;this.mail=mail;this.events=events;
    }
    private String currentSessionGroup(HttpServletRequest req,String user) {
        return db.one("SELECT COALESCE(remember_token_hash,token_hash) AS family FROM auth_session WHERE user_id=? AND token_hash=?",
            user,AuthService.bearerHash(req)).get("family").toString();
    }
    @GetMapping("/auth/channels")
    Object channels() {return Map.of("mail",mail.ready());}
    @GetMapping("/me/privacy")
    Object settings(HttpServletRequest req) {
        String user=auth.require(req).id();
        String family=currentSessionGroup(req,user);
        var devices=db.rows("""
            SELECT s.device,s.issued_at,s.expires_at,s.token_hash=? AS is_current
            FROM auth_session s WHERE s.user_id=? AND s.expires_at>? AND s.remember_token_hash IS NULL
            ORDER BY s.issued_at DESC
            """,family,user,Db.now());
        var contact=db.rows("SELECT email,digest,verified_at FROM desk_contact WHERE user_id=?",user);
        return Map.of("devices",devices,"contact",contact.isEmpty()?Map.of():contact.getFirst(),"mail",mail.ready());
    }
    @PostMapping("/me/privacy/signout-others")
    Object revoke(HttpServletRequest req) {
        String user=auth.require(req).id();
        db.one("SELECT id FROM app_user WHERE id=? FOR UPDATE",user);
        int removed=db.update("DELETE FROM auth_session WHERE user_id=? AND remember_token_hash IS NULL AND token_hash<>?",
            user,currentSessionGroup(req,user));
        return Map.of("removed",removed);
    }
    record Password(@NotBlank @Size(max=128) String password,@NotBlank @Size(min=12,max=128) String replacement) {}
    @PostMapping("/me/privacy/password")
    Object password(HttpServletRequest req,@RequestBody @Valid Password change) {
        String user=auth.require(req).id();
        auth.verifyPassword(user,change.password());
        auth.replacePassword(user,change.replacement());
        return Map.of("signedOut",true);
    }
    @GetMapping("/me/privacy/export")
    Object export(HttpServletRequest req) {
        var actor=auth.require(req);
        var result=new LinkedHashMap<String,Object>();
        result.put("profile",auth.profile(actor));
        for (String table:PRIVATE) result.put(table,db.rows("SELECT * FROM "+table+" WHERE user_id=?",actor.id()));
        result.put("applications",db.rows("SELECT id,kind,state,evidence,updated_at FROM claim WHERE user_id=?",actor.id()));
        result.put("contributions",db.rows("SELECT work_id,personal_tags,personal_note,display_order FROM outcome_binding WHERE user_id=?",actor.id()));
        result.put("feedback",db.rows("SELECT id,description,state FROM public_feedback WHERE user_id=?",actor.id()));
        result.put("readingLists",db.rows("SELECT * FROM reading_list WHERE owner_id=?",actor.id()));
        result.put("readingListItems",db.rows("SELECT i.* FROM reading_list_item i JOIN reading_list l ON l.id=i.list_id WHERE l.owner_id=? ORDER BY i.list_id,i.ordinal",actor.id()));
        result.put("studies",db.rows("SELECT * FROM study_project WHERE user_id=?",actor.id()));
        result.put("studyEvidence",db.rows("SELECT e.* FROM study_evidence e JOIN study_project p ON p.id=e.project_id WHERE p.user_id=? ORDER BY e.project_id,e.ordinal",actor.id()));
        result.put("posts",db.rows("SELECT id,topic,body,work_id,edited_at FROM forum_post WHERE author_id=? AND state='LIVE'",actor.id()));
        result.put("files",db.rows("SELECT id,file_name,work_id,revision,permission_note,active FROM research_file WHERE owner_id=? AND team_id IS NULL",actor.id()));
        result.put("pdfMarks",db.rows("SELECT * FROM private_pdf_mark WHERE user_id=?",actor.id()));
        return result;
    }
    record Closure(@NotBlank @Size(max=128) String password,@NotBlank String confirmation) {}
    @PostMapping("/me/privacy/close")
    Object close(HttpServletRequest req,@Valid @RequestBody Closure input) {
        var actor=auth.require(req);
        if ("ADMIN".equals(actor.role())) throw ApiException.bad("请先移交管理员职责");
        if (!"确认注销".equals(input.confirmation())) throw ApiException.bad("请输入确认注销");
        String user=actor.id();
        auth.verifyPassword(user,input.password());
        if (db.count("SELECT COUNT(*) FROM claim WHERE user_id=? AND state IN ('UNDER_REVIEW','PENDING_REVIEW','NEED_MORE_INFO')",user)>0)
            throw ApiException.conflict("请先撤回或完成审核中的申请");
        events.publishEvent(new WorkspaceEvents.AccountClosed(user));
        for (String table:PRIVATE) db.update("DELETE FROM "+table+" WHERE user_id=?",user);
        for (String table:List.of("lab_undo","desk_challenge","auth_session")) db.update("DELETE FROM "+table+" WHERE user_id=?",user);
        db.update("DELETE FROM openalex_quota_account WHERE owner_id=?",user);
        for (String table:List.of("outcome_binding","outcome_binding_archive","merge_outcome_archive"))
            db.update("UPDATE "+table+" SET personal_tags='',personal_note='' WHERE user_id=?",user);
        // Release the portal; public works, contributor bylines, audit and review evidence are preserved.
        db.update("DELETE FROM outcome_binding WHERE user_id=?",user);
        db.update("DELETE FROM portal_binding WHERE user_id=?",user);
        db.update("""
            UPDATE app_user SET closed_at=?,username=?,password_hash='',display_name='已注销用户',
                role='USER',orcid='',websites_json='[]',about_me='',profile_version=profile_version+1 WHERE id=?
            """,Db.now(),"closed:"+Db.id(),user);
        return Map.of("closed",true);
    }

    record Email(@NotBlank @jakarta.validation.constraints.Email @Size(max=254) String email,@Size(max=128) String password) {}
    record Token(@NotBlank @Size(max=100) String code,@Size(max=128) String replacement) {}
    record Digest(@NotBlank String frequency) {}

    private void challenge(String user,String purpose,String email) {
        db.one("SELECT id FROM app_user WHERE id=? AND closed_at IS NULL FOR UPDATE",user);
        long now=Db.now();
        if (db.count("SELECT COUNT(*) FROM desk_challenge WHERE user_id=? AND purpose=? AND issued_at>?",user,purpose,now-60000)>0) return;
        String code=auth.newToken();
        db.update("DELETE FROM desk_challenge WHERE user_id=? AND purpose=?",user,purpose);
        db.update("INSERT INTO desk_challenge(token_hash,user_id,purpose,destination,issued_at,expires_at) VALUES(?,?,?,?,?,?)",
            AuthService.hash(code),user,purpose,email,now,now+900000);
        mail.send(email,"RESET".equals(purpose)?"重置密码":"验证邮箱","请在 15 分钟内输入以下一次性凭证。若非本人操作，请忽略此邮件。\n\n"+code);
    }
    private Map<String,Object> consume(String purpose,String code) {
        String hash=AuthService.hash(code.strip());
        var found=db.rows("SELECT user_id,destination FROM desk_challenge WHERE token_hash=? AND purpose=? AND expires_at>?",hash,purpose,Db.now());
        if (found.isEmpty()) throw ApiException.bad("凭证已失效，请重新获取");
        String user=found.getFirst().get("userId").toString();
        db.one("SELECT id FROM app_user WHERE id=? AND closed_at IS NULL FOR UPDATE",user);
        if (db.update("DELETE FROM desk_challenge WHERE token_hash=? AND expires_at>?",hash,Db.now())==0)
            throw ApiException.bad("凭证已失效，请重新获取");
        return found.getFirst();
    }
    @PostMapping("/me/privacy/verify-request")
    Object verifyRequest(HttpServletRequest req,@RequestBody @Valid Email input) {
        String user=auth.require(req).id();
        auth.verifyPassword(user,Objects.toString(input.password(),""));
        challenge(user,"VERIFY",input.email().toLowerCase(Locale.ROOT));
        return Map.of("ok",true);
    }
    @PostMapping("/me/privacy/verify")
    Object verify(HttpServletRequest req,@RequestBody @Valid Token input) {
        String user=auth.require(req).id();
        var token=consume("VERIFY",input.code());
        if (!user.equals(token.get("userId"))) throw ApiException.forbidden();
        db.update("DELETE FROM desk_contact WHERE user_id=?",user);
        db.update("UPDATE desk_message SET delivery_state='INBOX' WHERE user_id=? AND delivery_state IN ('PENDING','FAILED')",user);
        db.update("DELETE FROM desk_challenge WHERE user_id=? AND purpose='RESET'",user);
        db.update("INSERT INTO desk_contact(user_id,email,verified_at) VALUES(?,?,?)",user,token.get("destination"),Db.now());
        return Map.of("ok",true);
    }
    @PostMapping("/auth/recovery/start")
    Object recover(@RequestBody @Valid Email input) {
        if (!mail.ready()) throw mail.offline();
        String email=input.email().toLowerCase(Locale.ROOT);
        var found=db.rows("SELECT user_id FROM desk_contact WHERE email=?",email);
        if (!found.isEmpty()) {
            try { challenge(found.getFirst().get("userId").toString(),"RESET",email); }
            catch (ApiException failed) { db.update("DELETE FROM desk_challenge WHERE destination=? AND purpose='RESET'",email); }
        }
        return Map.of("ok",true);
    }
    @PostMapping("/auth/recovery/finish")
    Object reset(@RequestBody @Valid Token input) {
        var token=consume("RESET",input.code());
        String user=token.get("userId").toString();
        db.one("SELECT user_id FROM desk_contact WHERE user_id=? AND email=?",user,token.get("destination"));
        auth.replacePassword(user,input.replacement());
        return Map.of("ok",true);
    }
    @PostMapping("/me/privacy/digest")
    Object digest(HttpServletRequest req,@RequestBody @Valid Digest input) {
        String user=auth.require(req).id();
        if (!Set.of("OFF","INSTANT","DAILY","WEEKLY").contains(input.frequency())) throw ApiException.bad("摘要频率无效");
        if (!mail.ready()&&!"OFF".equals(input.frequency())) throw mail.offline();
        if (db.update("UPDATE desk_contact SET digest=? WHERE user_id=?",input.frequency(),user)==0) throw ApiException.bad("请先验证邮箱");
        if ("OFF".equals(input.frequency())) db.update("UPDATE desk_message SET delivery_state='INBOX' WHERE user_id=? AND delivery_state IN ('PENDING','FAILED')",user);
        return Map.of("ok",true);
    }
}
