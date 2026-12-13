package cn.edu.group2.academic;

import jakarta.validation.constraints.*;
import java.net.URI;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static cn.edu.group2.academic.ResearchRelations.*;

@Service
public class FulltextRequests {
    private final Db db;
    private final CatalogService catalog;
    private final ObjectProvider<ResearchBlockPolicy> collaboration;
    private final WorkspaceEvents events;

    FulltextRequests(Db db,CatalogService catalog,ObjectProvider<ResearchBlockPolicy> collaboration,WorkspaceEvents events) {
        this.db=db;this.catalog=catalog;this.collaboration=collaboration;this.events=events;
    }
    public record Ask(@NotBlank @Size(max=36) String workId,@NotBlank @Size(max=80) String scholarId) {}
    public record Reply(@NotNull @Min(1) Integer version,@NotBlank String action,@Size(max=2048) String url) {}

    // Require a current, verified portal and a concrete author credit for the live paper.
    static List<Map<String,Object>> authors(Db db,String id) {
        return db.rows("""
            SELECT DISTINCT p.user_id,p.binding_id,p.scholar_id,s.name FROM contributor c
            JOIN portal_binding p ON p.scholar_id=c.scholar_id JOIN app_user u ON u.id=p.user_id
            JOIN scholar s ON s.id=p.scholar_id JOIN work w ON w.id=c.work_id
            WHERE c.work_id=? AND c.role='AUTHOR' AND u.role='RESEARCHER' AND u.closed_at IS NULL
              AND s.simulated=w.simulated AND w.lifecycle_state='ACTIVE' AND w.type='PAPER'
            ORDER BY s.name,p.scholar_id
            """,id);
    }

    private void interaction(String account) {
        var policy=collaboration.getIfAvailable();
        if(policy==null) throw ApiException.forbidden();
        policy.canInteract(account);
    }

    private boolean blocked(String reader,String author) {
        var policy=collaboration.getIfAvailable();
        return policy==null || policy.blocked(reader,author) || db.count("""
            SELECT COUNT(*) FROM research_fulltext_request WHERE reader_id=? AND author_id=? AND state='BLOCKED'
            """,reader,author)>0;
    }

    @Transactional
    public Object request(Ask ask,AuthService.Actor actor) {
        interaction(actor.id());
        var work=catalog.detail(ask.workId,null);
        String id=text(work.get("id"));
        if(!id.equals(ask.workId)) throw ApiException.conflict("请在规范论文上重新申请");
        if(work.get("paperAccess") instanceof Map<?,?> links && "OPEN".equals(work.get("oaStatus"))
            && (!text(links.get("oaPdfUrl")).isBlank()||!text(links.get("oaLandingPage")).isBlank()))
            throw ApiException.conflict("已有开放入口，请优先通过开放链接阅读");
        var author=authors(db,id).stream().filter(a->ask.scholarId.equals(a.get("scholarId"))).findFirst().orElseThrow(ApiException::notFound);
        String reader=actor.id(),recipient=text(author.get("userId"));
        db.one("SELECT id FROM app_user WHERE id=? FOR UPDATE",reader);
        if(reader.equals(recipient)||blocked(reader,recipient)) throw ApiException.forbidden();
        if(db.count("SELECT COUNT(*) FROM research_fulltext_request WHERE reader_id=? AND created_at>=?",reader,Db.now()-86400000)>=10)
            throw new ApiException(429,"REQUEST_LIMIT","每天最多发送 10 条全文请求");
        String key=AuthService.hash(reader+"|"+recipient+"|"+id);
        if(db.count("SELECT COUNT(*) FROM research_fulltext_request WHERE active_key=? OR (reader_id=? AND author_id=? AND work_id=? AND created_at>=?)",
            key,reader,recipient,id,Db.now()-86400000)>0) throw ApiException.conflict("已申请，请勿重复发送");
        String request=Db.id();
        db.update("INSERT INTO research_fulltext_request VALUES(?,?,?,?,?,'OPEN',?,'',1,?,?)",request,id,reader,recipient,author.get("bindingId"),key,Db.now(),Db.now());
        events.publish(recipient,"INTERACTION",request,"1","收到一条全文请求","relations.html?view=requests");
        return Map.of("id",request,"state","OPEN","version",1);
    }

    private boolean valid(Map<String,Object> row) {
        return authors(db,text(row.get("workId"))).stream().anyMatch(a->a.get("bindingId").equals(row.get("bindingId"))
            && a.get("userId").equals(row.get("authorId")));
    }

    @Transactional(readOnly=true)
    public Object list(AuthService.Actor actor,int page) {
        if(page<0||page>10000) throw ApiException.bad("页码无效");
        var rows=db.rows("""
            SELECT r.*,w.title,w.simulated FROM research_fulltext_request r JOIN work w ON w.id=r.work_id
            WHERE (r.reader_id=? OR r.author_id=?) AND w.lifecycle_state<>'DELETED'
            ORDER BY r.updated_at DESC,r.id LIMIT 21 OFFSET ?
            """,actor.id(),actor.id(),page*20);
        boolean more=rows.size()>20;
        if(more) rows.removeLast();
        for(var row:rows) {
            row.put("incoming",actor.id().equals(row.get("authorId")));
            if(!valid(row)||blocked(text(row.get("readerId")),text(row.get("authorId")))) {
                row.put("state","CLOSED");row.remove("responseUrl");
            }
            row.keySet().removeAll(Set.of("authorId","readerId","activeKey","bindingId"));
        }
        return Map.of("items",rows,"more",more);
    }

    @Transactional
    public Object respond(String id,Reply input,AuthService.Actor actor) {
        var row=db.one("SELECT * FROM research_fulltext_request WHERE id=? FOR UPDATE",id);
        boolean recipient=actor.id().equals(row.get("authorId"));
        if(!recipient && !actor.id().equals(row.get("readerId"))) throw ApiException.forbidden();
        if(!"OPEN".equals(row.get("state")) || num(row,"version")!=input.version) throw ApiException.conflict("请求状态已更新");
        String state=switch(input.action) {
            case "CLOSE" -> "CLOSED";
            case "SHARE" -> "SHARED";
            case "DECLINE" -> "DECLINED";
            case "BLOCK" -> "BLOCKED";
            default -> throw ApiException.bad("不支持此操作");
        };
        if(!state.equals("CLOSED")&&(!recipient||!valid(row)||blocked(text(row.get("readerId")),text(row.get("authorId"))))) throw ApiException.forbidden();
        String url="";
        if(state.equals("SHARED")) {
            interaction(actor.id());
            url=text(input.url); GovernanceService.validUrl(url);
            if(!"https".equalsIgnoreCase(URI.create(url).getScheme())) throw ApiException.bad("请提供 HTTPS 开放链接");
        }
        db.update("UPDATE research_fulltext_request SET state=?,response_url=?,active_key=NULL,updated_at=?,version=version+1 WHERE id=?",state,url,Db.now(),id);
        if(!state.equals("BLOCKED")) events.publish(text(row.get(recipient?"readerId":"authorId")),"INTERACTION",id,
            Integer.toString(input.version+1),"全文请求有新进展","relations.html?view=requests");
        return Map.of("id",id,"state",state);
    }

    @EventListener
    public void close(WorkspaceEvents.AccountClosed closed) {
        db.update("DELETE FROM research_fulltext_request WHERE reader_id=? OR author_id=?",closed.userId(),closed.userId());
        db.update("DELETE FROM research_steward WHERE user_id=?",closed.userId());
    }
}
