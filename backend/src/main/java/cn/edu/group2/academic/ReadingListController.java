package cn.edu.group2.academic;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.security.SecureRandom;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@Transactional
public class ReadingListController {
    private final Db db;
    private final AuthService auth;
    private final PublicRecords records;
    private final WorkspaceEvents events;
    private final LibraryService library;
    private final SecureRandom random=new SecureRandom();
    private final boolean enabled;

    ReadingListController(Db db,AuthService auth,PublicRecords records,WorkspaceEvents events,LibraryService library,
                          @Value("${app.reading-lists.enabled:true}") boolean enabled) {
        this.db=db; this.auth=auth; this.records=records; this.events=events; this.library=library; this.enabled=enabled;
    }
    private static final String FIELDS="id,title,introduction,dataset,catalog_revision,updated_at,version,visibility";
    record Items(@NotBlank String dataset,@NotNull Long revision,@NotEmpty @Size(max=100) List<String> workIds) {}
    record Draft(@NotBlank @Size(max=120) String title,@Size(max=4000) String introduction,
                 @NotBlank String dataset,@NotNull Long revision,@NotEmpty @Size(max=100) List<String> workIds,
                 @Size(max=100) Map<String,@Size(max=500) String> reasons,Long version) {}

    @ModelAttribute
    void noCache(HttpServletRequest request,HttpServletResponse response) {
        response.setHeader("Cache-Control","private, no-store, max-age=0");
        response.setHeader("Referrer-Policy","no-referrer");
        if (!enabled && !request.getRequestURI().endsWith("/works/selection")) throw ApiException.notFound();
    }

    @PostMapping("/api/works/selection")
    Object verify(@Valid @RequestBody Items items) {
        return records.check(items.dataset(),items.revision(),items.workIds());
    }

    @GetMapping("/api/me/lists")
    Object mine(HttpServletRequest request) {
        return db.rows("SELECT "+FIELDS+" FROM reading_list WHERE owner_id=? ORDER BY updated_at DESC,id LIMIT 200",auth.require(request).id());
    }
    private Map<String,Object> owned(String user,String id) {
        return db.one("SELECT "+FIELDS+" FROM reading_list WHERE id=? AND owner_id=? FOR UPDATE",id,user);
    }

    @PostMapping("/api/me/lists")
    Object create(@Valid @RequestBody Draft draft,HttpServletRequest request) {
        return save(auth.require(request).id(),null,draft);
    }
    @PutMapping("/api/me/lists/{id}")
    Object edit(@PathVariable String id,@Valid @RequestBody Draft draft,HttpServletRequest request) {
        return save(auth.require(request).id(),id,draft);
    }

    private Object save(String user,String id,Draft draft) {
        var items=records.check(draft.dataset(),draft.revision(),draft.workIds());
        long now=Db.now();
        String title=draft.title().strip(), intro=Objects.toString(draft.introduction(),"").strip();
        if (id==null) {
            id=Db.id();
            db.update("INSERT INTO reading_list(id,owner_id,title,introduction,dataset,catalog_revision,updated_at) VALUES(?,?,?,?,?,?,?)",
                    id,user,title,intro,draft.dataset(),draft.revision(),now);
        } else {
            var row=owned(user,id);
            if (!Objects.equals(row.get("version"),draft.version())) throw ApiException.conflict("书单已修改，请刷新后核对");
            if (!row.get("dataset").equals(draft.dataset())) throw ApiException.bad("不能跨数据集修改书单");
            db.update("UPDATE reading_list SET title=?,introduction=?,catalog_revision=?,updated_at=?,version=version+1 WHERE id=?",
                    title,intro,draft.revision(),now,id);
            db.update("DELETE FROM reading_list_item WHERE list_id=?",id);
            if ("PUBLIC".equals(row.get("visibility"))) {
                for (var follower:db.rows("SELECT user_id FROM reading_list_follow WHERE list_id=? ORDER BY user_id",id))
                    events.publish((String)follower.get("userId"),"RESEARCH",id,"edit-"+draft.version(),"关注的专题已更新",
                        "lists.html?dataset="+draft.dataset()+"&topic="+id);
            }
        }
        int i=0;
        for (var item:items) {
            String workId=(String)item.get("id");
            String reason=draft.reasons()==null ? "" : Objects.toString(draft.reasons().get(workId),"").strip();
            db.update("INSERT INTO reading_list_item(list_id,work_id,ordinal,recommendation) VALUES(?,?,?,?)",id,workId,i++,reason);
        }
        return details(owned(user,id));
    }

    @GetMapping("/api/me/lists/{id}")
    Object get(@PathVariable String id,HttpServletRequest request) {
        return details(owned(auth.require(request).id(),id));
    }
    @DeleteMapping("/api/me/lists/{id}")
    Object delete(@PathVariable String id,HttpServletRequest request) {
        owned(auth.require(request).id(),id);
        db.update("DELETE FROM reading_list WHERE id=?",id);
        return Map.of("removed",true);
    }

    @PostMapping("/api/me/lists/{id}/share")
    Object share(@PathVariable String id,@RequestParam(defaultValue="LINK") String visibility,HttpServletRequest request) {
        owned(auth.require(request).id(),id);
        if (!Set.of("LINK","PUBLIC").contains(visibility)) throw ApiException.bad("请选择链接访问或公开发布");
        transition(id,visibility);
        if ("PUBLIC".equals(visibility)) return Map.of("topic",id);
        byte[] bytes=new byte[32];
        random.nextBytes(bytes);
        String token=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        db.update("INSERT INTO reading_list_grant(list_id,token_hash,issued_at) VALUES(?,?,?)",id,AuthService.hash(token),Db.now());
        return Map.of("token",token);
    }
    private void transition(String id,String visibility) {
        db.update("DELETE FROM reading_list_grant WHERE list_id=?",id);
        if (!"PUBLIC".equals(visibility)) db.update("DELETE FROM reading_list_follow WHERE list_id=?",id);
        db.update("UPDATE reading_list SET visibility=?,updated_at=?,version=version+1 WHERE id=?",visibility,Db.now(),id);
    }
    @DeleteMapping("/api/me/lists/{id}/share")
    Object revoke(@PathVariable String id,HttpServletRequest request) {
        owned(auth.require(request).id(),id);
        transition(id,"PRIVATE");
        return Map.of("revoked",true);
    }

    // Keep link secrets out of request paths and reverse-proxy access logs.
    record Access(String token) {}
    @PostMapping("/api/shared/lists")
    Object shared(@RequestBody Access grant) {
        String token=grant.token();
        if (token==null || !token.matches("[a-zA-Z0-9_-]{43}")) throw ApiException.notFound();
        return details(db.one("SELECT "+FIELDS+" FROM reading_list WHERE visibility='LINK' AND id=(SELECT list_id FROM reading_list_grant WHERE token_hash=?) FOR UPDATE",AuthService.hash(token)));
    }

    @GetMapping("/api/topics")
    Object topics(@RequestParam(defaultValue="real") String dataset) {
        PublicRecords.demo(dataset);
        return db.rows("SELECT "+FIELDS+",(SELECT COUNT(*) FROM reading_list_follow f WHERE f.list_id=l.id) AS followers "+
                "FROM reading_list l WHERE visibility='PUBLIC' AND dataset=? ORDER BY followers DESC,updated_at DESC,id LIMIT 60",dataset);
    }
    private Map<String,Object> topic(String id) {
        return db.one("SELECT "+FIELDS+" FROM reading_list WHERE visibility='PUBLIC' AND id=? FOR UPDATE",id);
    }
    @GetMapping("/api/topics/{id}")
    Object readTopic(@PathVariable String id) {return details(topic(id));}

    @PostMapping("/api/topics/{id}/follow")
    Object follow(@PathVariable String id,@RequestParam boolean enabled,HttpServletRequest request) {
        var user=auth.require(request).id();
        topic(id);
        db.update("DELETE FROM reading_list_follow WHERE list_id=? AND user_id=?",id,user);
        if (enabled) db.update("INSERT INTO reading_list_follow(list_id,user_id) VALUES(?,?)",id,user);
        return Map.of("following",enabled);
    }

    @PostMapping("/api/me/lists/favorites")
    Object collect(@Valid @RequestBody Items body,HttpServletRequest request) {
        var user=auth.require(request).id();
        var items=records.check(body.dataset(),body.revision(),body.workIds());
        for (var row:items) library.favorite(user,(String)row.get("id"),null,null);
        return Map.of("count",items.size());
    }

    private Object details(Map<String,Object> list) {
        var ids=new ArrayList<String>();
        var notes=new LinkedHashMap<String,Object>();
        for (var entry:db.rows("""
                SELECT i.work_id,COALESCE(d.target_id,i.work_id) AS target_id,i.recommendation
                FROM reading_list_item i LEFT JOIN work_redirect_current d ON d.source_id=i.work_id
                WHERE i.list_id=? ORDER BY i.ordinal
                """,list.get("id"))) {
            ids.add((String)entry.get("workId"));
            notes.putIfAbsent((String)entry.get("targetId"),entry.get("recommendation"));
        }
        var rows=records.read((String)list.get("dataset"),ids);
        for (var row:rows) if (row.get("id")!=null) row.put("recommendation",notes.get(row.get("id")));
        list.put("items",rows);
        list.put("revision",db.count("SELECT revision FROM catalog_release WHERE id=1"));
        return list;
    }
    @EventListener
    public void close(WorkspaceEvents.AccountClosed event) {
        db.update("DELETE FROM reading_list_follow WHERE user_id=?",event.userId());
        db.update("DELETE FROM reading_list WHERE owner_id=?",event.userId());
    }
}
