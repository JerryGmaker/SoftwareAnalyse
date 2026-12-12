package cn.edu.group2.academic;

import java.security.SecureRandom;
import java.util.*;
import jakarta.validation.constraints.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FeedbackService {
    private final Db db;private final ImportService audit;private final SecureRandom random=new SecureRandom();
    private final WorkspaceEvents events;
    FeedbackService(Db db,ImportService audit,WorkspaceEvents events) {this.db=db;this.audit=audit;this.events=events;}
    public record Create(@NotBlank String targetKind,@NotBlank @Size(max=80) String targetId,@NotBlank String issueType,
        @NotBlank @Size(max=4000) String description,@NotBlank @Size(max=2048) String evidenceUrl,
        @Size(max=36) String challengeId,@Size(max=10) String answer) {}
    public record Action(@NotNull @Min(0) Integer version,@NotBlank String action,@NotNull @Size(max=2000) String reason,@Size(max=36) String relatedChangeId) {}
    public record Receipt(@NotBlank @Size(max=64) String receipt) {}
    public record Supplement(@NotNull @Min(0) Integer version,@Size(max=64) String receipt,@NotBlank @Size(max=4000) String description,@NotBlank @Size(max=2048) String evidenceUrl) {}
    static String clientKey(String address) {return AuthService.hash("feedback-client\n"+address);}
    @Transactional
    public Object challenge(String client) {
        db.one("SELECT id FROM feedback_gate WHERE id=1 FOR UPDATE");long now=Db.now();
        db.update("DELETE FROM feedback_challenge WHERE expires_at<?",now);
        if(db.count("SELECT COUNT(*) FROM feedback_challenge WHERE client_hash=? AND created_at>?",client,now-60_000)>=10||db.count("SELECT COUNT(*) FROM feedback_challenge")>=1000) throw new ApiException(429,"RATE_LIMITED","反馈校验请求过多，请稍后重试");
        int a=random.nextInt(30)+1,b=random.nextInt(20)+1;String id=Db.id();
        db.update("INSERT INTO feedback_challenge VALUES(?,?,?,?,?)",id,AuthService.hash(id+":"+(a+b)),client,now,now+300_000);
        return Map.of("id",id,"question",a+" + "+b+" = ?","expiresAt",now+300_000);
    }
    @Transactional
    public Object create(Create input,AuthService.Actor actor,String client) {
        if(!Set.of("WORK","PORTAL").contains(input.targetKind())||!Set.of("METADATA","IDENTITY","DUPLICATE","BROKEN_LINK","OTHER").contains(input.issueType())) throw ApiException.bad("反馈目标或问题类型无效");
        GovernanceService.validUrl(input.evidenceUrl());
        if(input.targetKind().equals("WORK")) db.one("SELECT id FROM work WHERE id=?",input.targetId());else db.one("SELECT id FROM scholar WHERE id=?",input.targetId());
        db.one("SELECT id FROM feedback_gate WHERE id=1 FOR UPDATE");long now=Db.now();
        if(db.count("SELECT COUNT(*) FROM public_feedback WHERE client_hash=? AND created_at>?",client,now-60_000)>=5) throw new ApiException(429,"RATE_LIMITED","反馈提交过多，请稍后重试");
        if(actor==null) {
            var challenges=db.rows("SELECT * FROM feedback_challenge WHERE id=?",input.challengeId());
            if(challenges.isEmpty()) throw ApiException.bad("请完成有效的反馈校验");
            var challenge=challenges.getFirst();
            if(((Number)challenge.get("expiresAt")).longValue()<now||!challenge.get("clientHash").equals(client)||!challenge.get("answerHash").equals(AuthService.hash(input.challengeId()+":"+Objects.toString(input.answer(),"").strip())))
                throw ApiException.bad("反馈校验错误或已过期，请重新获取");
            db.update("DELETE FROM feedback_challenge WHERE id=?",input.challengeId());
        }
        String id=Db.id(),receipt=Db.id().replace("-","")+Db.id().replace("-","");
        db.update("INSERT INTO public_feedback(id,user_id,receipt_hash,target_kind,target_id,issue_type,description,evidence_url,state,client_hash,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,'PENDING',?,?,?)",
            id,actor==null?null:actor.id(),AuthService.hash(receipt),input.targetKind(),input.targetId(),input.issueType(),input.description().strip(),input.evidenceUrl(),client,now,now);
        db.update("INSERT INTO feedback_event VALUES(?,0,?,NULL,'PENDING','收到反馈，等待人工受理',?)",id,actor==null?null:actor.id(),now);
        db.update("INSERT INTO feedback_material VALUES(?,0,?,?,?)",id,input.description().strip(),input.evidenceUrl(),now);
        return Map.of("id",id,"receipt",receipt,"state","PENDING","message","已受理。受理不代表公共资料已修改；匿名用户请保存编号和查询凭据。");
    }
    Object mine(AuthService.Actor actor,int page,int size) {paging(page,size);return Map.of("items",db.rows("SELECT id,target_kind,target_id,issue_type,state,version,reason,created_at,updated_at FROM public_feedback WHERE user_id=? ORDER BY updated_at DESC,id LIMIT ? OFFSET ?",actor.id(),size,(long)page*size),"total",db.count("SELECT COUNT(*) FROM public_feedback WHERE user_id=?",actor.id()),"page",page,"size",size);}
    Object queue(AuthService.Actor actor,int page,int size) {actor.admin();paging(page,size);return Map.of("items",db.rows("SELECT id,user_id,target_kind,target_id,issue_type,description,evidence_url,state,version,reviewer_id,lease_until,reason,related_change_id,created_at,updated_at FROM public_feedback ORDER BY updated_at DESC,id LIMIT ? OFFSET ?",size,(long)page*size),"total",db.count("SELECT COUNT(*) FROM public_feedback"),"page",page,"size",size);}
    Object detail(String id,AuthService.Actor actor,String receipt) {
        var data=db.one("SELECT * FROM public_feedback WHERE id=?",id);
        boolean allowed=actor!=null&&(actor.role().equals("ADMIN")||actor.id().equals(data.get("userId")));
        if(!allowed&&(receipt==null||!data.get("receiptHash").equals(AuthService.hash(receipt)))) throw ApiException.forbidden();
        data.remove("receiptHash");data.remove("clientHash");data.put("history",db.rows("SELECT e.*,u.display_name AS actor_name FROM feedback_event e LEFT JOIN app_user u ON u.id=e.actor_id WHERE feedback_id=? ORDER BY version",id));data.put("materials",db.rows("SELECT version,description,evidence_url,created_at FROM feedback_material WHERE feedback_id=? ORDER BY version",id));return data;
    }
    @Transactional
    public Object supplement(String id,Supplement input,AuthService.Actor actor) {
        var row=db.one("SELECT * FROM public_feedback WHERE id=? FOR UPDATE",id);detail(id,actor,input.receipt());
        if(actor!=null&&actor.role().equals("ADMIN")) throw ApiException.forbidden();
        if(!row.get("state").equals("NEED_MORE_INFO")||((Number)row.get("version")).intValue()!=input.version()) throw ApiException.conflict("仅当前待补充版本可更新反馈资料");
        GovernanceService.validUrl(input.evidenceUrl());long now=Db.now();
        db.update("UPDATE public_feedback SET description=?,evidence_url=?,state='PENDING',version=version+1,reason='',updated_at=? WHERE id=?",input.description().strip(),input.evidenceUrl(),now,id);
        db.update("INSERT INTO feedback_material VALUES(?,?,?,?,?)",id,input.version()+1,input.description().strip(),input.evidenceUrl(),now);
        db.update("INSERT INTO feedback_event VALUES(?,?,?,'NEED_MORE_INFO','PENDING','提交补充材料',?)",id,input.version()+1,actor==null?null:actor.id(),now);return detail(id,actor,input.receipt());
    }
    @Transactional
    public Object action(String id,Action input,AuthService.Actor actor) {
        actor.admin();var row=db.one("SELECT * FROM public_feedback WHERE id=? FOR UPDATE",id);long now=Db.now();
        if(((Number)row.get("version")).intValue()!=input.version()||Set.of("RESOLVED","REJECTED").contains(row.get("state"))) throw ApiException.conflict("反馈版本或状态已变化，请刷新");
        String before=row.get("state").toString(),after;
        if(input.action().equals("TAKE")) {
            if(row.get("reviewerId")!=null&&row.get("leaseUntil") instanceof Number time&&time.longValue()>now) throw ApiException.conflict("该反馈仍由其他审核员处理");
            after="UNDER_REVIEW";db.update("UPDATE public_feedback SET reviewer_id=?,lease_until=? WHERE id=?",actor.id(),now+600_000,id);
        } else {
            if(!actor.id().equals(row.get("reviewerId"))||!(row.get("leaseUntil") instanceof Number time)||time.longValue()<=now) throw ApiException.conflict("请先领取有效审核占用");
            if(input.action().equals("RELEASE")) after="PENDING";
            else {
                if(input.reason().isBlank()) throw ApiException.bad("处理反馈须填写依据或补充要求");
                after=switch(input.action()) {case "RESOLVE"->"RESOLVED";case "REJECT"->"REJECTED";case "NEED_MORE_INFO"->"NEED_MORE_INFO";default->throw ApiException.bad("不支持的反馈操作");};
                if(input.relatedChangeId()!=null&&!input.relatedChangeId().isBlank()) {
                    if(!row.get("targetKind").equals("WORK")||db.count("SELECT COUNT(*) FROM governance_change WHERE id=? AND work_id=?",input.relatedChangeId(),row.get("targetId"))!=1) throw ApiException.bad("相关修订编号与反馈目标不符");
                    db.update("UPDATE public_feedback SET related_change_id=? WHERE id=?",input.relatedChangeId(),id);
                }
            }
            db.update("UPDATE public_feedback SET reviewer_id=NULL,lease_until=NULL WHERE id=?",id);
        }
        db.update("UPDATE public_feedback SET state=?,version=version+1,reason=?,updated_at=? WHERE id=?",after,input.reason(),now,id);
        db.update("INSERT INTO feedback_event VALUES(?,?,?,?,?,?,?)",id,input.version()+1,actor.id(),before,after,input.reason(),now);
        audit.audit(actor.id(),id,"FEEDBACK_"+input.action(),before,after,input.reason());
        if(row.get("userId") instanceof String reporter && Set.of("RESOLVED","REJECTED","NEED_MORE_INFO").contains(after)){
            String title=after.equals("NEED_MORE_INFO")?"反馈需要补充资料":"反馈处理结果已更新";
            events.publish(reporter,"REVIEW",id,"feedback-"+(input.version()+1),title,"account.html#feedback");
        }
        return detail(id,actor,null);
    }
    private static void paging(int page,int size) {if(page<0||size<1||size>100) throw ApiException.bad("反馈页码从0开始，每页1–100条");}
}
