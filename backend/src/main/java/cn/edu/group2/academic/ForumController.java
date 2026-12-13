package cn.edu.group2.academic;

import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="app.forum.enabled",matchIfMissing=true)
@RequestMapping("/api/forum")
@Transactional
public class ForumController {
    private final Db db;
    private final AuthService auth;
    private final CollaborationService groups;
    private final WorkspaceEvents events;
    ForumController(Db db,AuthService auth,CollaborationService groups,WorkspaceEvents events){
        this.db=db;this.auth=auth;this.groups=groups;this.events=events;
    }
    @ModelAttribute void headers(HttpServletResponse response){response.setHeader("Cache-Control","private, no-store");}

    record Post(String dataset,@NotBlank @Size(max=120) String topic,@NotBlank @Size(max=4000) String body,String parent,String workId){}
    record Action(@NotBlank String action,@Size(max=4000) String text){}
    private String reason(Action a) {
        if(a.text()==null||a.text().isBlank())throw ApiException.bad("请填写正文或处理依据");
        return a.text().strip();
    }
    private String current(HttpServletRequest req){
        return req.getHeader("Authorization")==null?"":auth.require(req).id();
    }
    @GetMapping Object feed(HttpServletRequest req,@RequestParam String dataset,
                            @RequestParam(required=false) String workId,@RequestParam(required=false) String postId){
        PublicRecords.demo(dataset);
        String me=current(req);
        var args=new ArrayList<Object>(List.of(me,me,dataset,me,me));
        if(workId!=null)args.add(workId);
        // Prefer a linked reply and its parent even if the thread has left the recent feed.
        // The same visibility predicate still applies to both rows.
        String priority="";
        if(postId!=null){
            priority="CASE WHEN p.id=? THEN 0 WHEN p.id=(SELECT f.parent_id FROM forum_post f WHERE f.id=? AND f.dataset=p.dataset AND f.state='LIVE' "
                +"AND NOT EXISTS (SELECT 1 FROM interaction_block b WHERE (b.owner_id=? AND b.target_id=f.author_id) "
                +"OR (b.target_id=? AND b.owner_id=f.author_id))) THEN 1 ELSE 2 END,";
            args.addAll(List.of(postId,postId,me,me));
        }
        return db.rows("""
            SELECT p.id,p.parent_id,p.work_id,p.answer_id,p.edited_at,p.created_at,p.state,
                   CASE WHEN p.state='LIVE' THEN p.topic ELSE '' END AS topic,
                   CASE WHEN p.state='LIVE' THEN p.body ELSE '' END AS body,
                   CASE WHEN p.state='LIVE' THEN u.display_name ELSE '' END AS author,
                   CASE WHEN p.author_id=? THEN TRUE ELSE FALSE END AS mine,
                   (SELECT COUNT(*) FROM forum_vote v WHERE v.post_id=p.id) AS votes,
                   EXISTS(SELECT 1 FROM forum_vote v WHERE v.post_id=p.id AND v.voter_id=?) AS voted
            FROM forum_post p JOIN app_user u ON p.author_id=u.id WHERE p.dataset=?
            AND NOT EXISTS(SELECT 1 FROM interaction_block b WHERE
                (b.owner_id=? AND b.target_id=p.author_id) OR (b.target_id=? AND b.owner_id=p.author_id))
            """+(workId==null?"":" AND p.work_id=?")+" ORDER BY "+priority+"p.created_at DESC,p.id LIMIT 200",args.toArray());
    }
    private Map<String,Object> active(String id,String user) {
        var post=db.one("SELECT * FROM forum_post WHERE id=? AND state='LIVE' FOR UPDATE",id);
        if(groups.blocked(user,(String)post.get("authorId")))throw ApiException.notFound();
        return post;
    }
    @PostMapping Object add(HttpServletRequest req,@RequestBody @Valid Post p){
        var user=auth.require(req).id();
        groups.canInteract(user);
        boolean demo=PublicRecords.demo(p.dataset());
        String id=Db.id(),work=p.workId(),title=p.topic().strip();
        if(p.parent()!=null){
            var parent=active(p.parent(),user);
            if(!parent.get("dataset").equals(p.dataset()))throw ApiException.bad("回复与原帖数据集不一致");
            work=(String)parent.get("workId");
            title=(String)parent.get("topic");
            if(!user.equals(parent.get("authorId")))events.publish((String)parent.get("authorId"),"INTERACTION",id,"1","讨论收到新回复","community.html?dataset="+p.dataset()+"&forum=1&postId="+id);
        }
        if(work!=null)db.one("SELECT id FROM work WHERE id=? AND simulated=? AND lifecycle_state<>'DELETED'",work,demo);
        long now=Db.now();
        if(db.count("SELECT COUNT(*) FROM forum_post WHERE author_id=? AND created_at>?",user,now-60000)>20)
            throw new ApiException(429,"TOO_FAST","操作频繁，请稍后再发帖");
        db.update("""
            INSERT INTO forum_post(id,author_id,parent_id,work_id,dataset,topic,body,state,created_at,edited_at)
            VALUES(?,?,?,?,?,?,?,'LIVE',?,?)
            """,id,user,p.parent(),work,p.dataset(),title,p.body().strip(),now,now);
        return Map.of("id",id);
    }
    @PostMapping("/posts/{id}")
    Object act(HttpServletRequest req,@PathVariable String id,@Valid @RequestBody Action a){
        var me=auth.require(req).id();
        var post=active(id,me);
        var author=post.get("authorId");
        if(!Set.of("REPORT","DELETE","BLOCK").contains(a.action()))groups.canInteract(me);
        switch(a.action()) {
            case "EDIT","DELETE" -> {
                if(!author.equals(me))throw ApiException.forbidden();
                if(a.action().equals("DELETE")) db.update("UPDATE forum_post SET state='DELETED',body='',topic='',edited_at=? WHERE id=?",Db.now(),id);
                else db.update("UPDATE forum_post SET body=?,edited_at=? WHERE id=?",reason(a),Db.now(),id);
            }
            case "ACCEPT" -> {
                if(post.get("parentId")==null)throw ApiException.bad("只能采纳其他人的回答");
                var parent=active((String)post.get("parentId"),me);
                if (!parent.get("authorId").equals(me) || author.equals(me))throw ApiException.forbidden();
                db.update("UPDATE forum_post SET answer_id=? WHERE id=?",id,post.get("parentId"));
            }
            case "VOTE" -> {
                if(db.update("DELETE FROM forum_vote WHERE post_id=? AND voter_id=?",id,me)==0)
                    db.update("INSERT INTO forum_vote(post_id,voter_id) VALUES(?,?)",id,me);
            }
            case "BLOCK" -> {
                if(author.equals(me))throw ApiException.bad("不能屏蔽自己");
                db.update("INSERT INTO interaction_block(owner_id,target_id) VALUES(?,?)",me,author);
            }
            case "REPORT" -> {
                if(author.equals(me))throw ApiException.bad("不能举报本人");
                if(db.count("SELECT COUNT(*) FROM moderation_case WHERE reporter_id=? AND post_id=? AND state='OPEN'",me,id)>0)
                    throw ApiException.conflict("该举报正在处理");
                db.update("""
                    INSERT INTO moderation_case(id,post_id,reporter_id,reason,evidence,state,filed_at,resolution,appeal)
                    VALUES(?,?,?,?,?,'OPEN',?,'','')
                    """,Db.id(),id,me,reason(a),post.get("body"),Db.now());
            }
            default -> throw ApiException.bad("操作类型无效");
        }
        return Map.of("ok",true);
    }
    @GetMapping("/cases") Object cases(HttpServletRequest req){
        var me=auth.require(req);
        var rows=db.rows("""
            SELECT c.id,c.state,c.filed_at,p.dataset,p.id AS post_id,
                   CASE WHEN p.author_id=? OR (p.state='LIVE' AND NOT EXISTS(
                       SELECT 1 FROM interaction_block b WHERE
                         (b.owner_id=c.reporter_id AND b.target_id=p.author_id) OR
                         (b.owner_id=p.author_id AND b.target_id=c.reporter_id)
                   )) THEN p.topic ELSE '' END AS topic,
                   CASE WHEN p.author_id=? THEN 'AUTHOR' ELSE 'REPORTER' END AS perspective
            FROM moderation_case c JOIN forum_post p ON p.id=c.post_id
            WHERE c.reporter_id=? OR (p.author_id=? AND c.state IN ('HIDE','RESTRICT','APPEAL','UPHELD','RESTORE'))
            ORDER BY c.filed_at DESC LIMIT 100
            """,me.id(),me.id(),me.id(),me.id());
        var blocks=db.rows("""
            SELECT b.target_id,u.display_name FROM interaction_block b JOIN app_user u ON u.id=b.target_id WHERE b.owner_id=?
            """,me.id());
        return Map.of("cases",rows,"blocked",blocks,"moderator",me.role().equals("ADMIN"));
    }
    @DeleteMapping("/blocks/{id}") Object unblock(@PathVariable String id,HttpServletRequest req){
        db.update("DELETE FROM interaction_block WHERE owner_id=? AND target_id=?",auth.require(req).id(),id);
        return Map.of("ok",true);
    }
    @GetMapping("/moderation") Object queue(HttpServletRequest req){
        auth.require(req).admin();
        return Map.of("pending",db.rows("""
            SELECT id,reason,evidence,state,appeal,filed_at FROM moderation_case
            WHERE state IN ('OPEN','APPEAL') ORDER BY filed_at LIMIT 100
            """),"audit",db.rows("SELECT case_id,actor_id,decision,basis,happened_at FROM moderation_log ORDER BY happened_at DESC LIMIT 100"));
    }
    @PostMapping("/cases/{id}") Object review(HttpServletRequest req,@PathVariable String id,@Valid @RequestBody Action a){
        var me=auth.require(req);
        if(!"APPEAL".equals(a.action()))me.admin();
        var item=db.one("SELECT * FROM moderation_case WHERE id=? FOR UPDATE",id);
        var post=db.one("SELECT author_id,state FROM forum_post WHERE id=? FOR UPDATE",item.get("postId"));
        var state=item.get("state");
        if("APPEAL".equals(a.action())){
            if(!me.id().equals(post.get("authorId")))throw ApiException.forbidden();
            if(!Set.of("HIDE","RESTRICT").contains(state))throw ApiException.conflict("此处理当前无法申诉");
            db.update("UPDATE moderation_case SET state='APPEAL',appeal=? WHERE id=?",reason(a),id);
        }else{
            var valid="OPEN".equals(state)?Set.of("DISMISS","HIDE","RESTRICT"):"APPEAL".equals(state)?Set.of("RESTORE","UPHELD"):Set.of();
            if(!valid.contains(a.action()))throw ApiException.conflict("该举报已处理或状态不匹配");
            if(me.id().equals(post.get("authorId")) || me.id().equals(item.get("reporterId")))throw ApiException.forbidden();
            db.update("UPDATE moderation_case SET state=?,resolution=? WHERE id=?",a.action(),reason(a),id);
            if(!a.action().equals("DISMISS")){
                boolean hidden=db.count("SELECT COUNT(*) FROM moderation_case WHERE post_id=? AND state IN ('HIDE','RESTRICT','APPEAL','UPHELD')",item.get("postId"))>0;
                db.update("UPDATE forum_post SET state=? WHERE id=? AND state<>'DELETED'",hidden?"HIDDEN":"LIVE",item.get("postId"));
            }
            for(var recipient:List.of(post.get("authorId"),item.get("reporterId")))
                events.publish((String)recipient,"REVIEW",id,a.action(),"讨论处理状态已更新","community.html?cases=1");
        }
        db.update("INSERT INTO moderation_log(id,case_id,actor_id,decision,basis,happened_at) VALUES(?,?,?,?,?,?)",
            Db.id(),id,me.id(),a.action(),reason(a),Db.now());
        return Map.of("ok",true);
    }
}
