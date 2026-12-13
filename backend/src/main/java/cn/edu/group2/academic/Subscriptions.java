package cn.edu.group2.academic;

import java.util.*;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api/me")
public class Subscriptions {
    private final AuthService auth;
    private final Db db;
    private final CatalogService catalog;
    private final LibraryService library;
    private final CatalogReleaseService releases;
    private final WorkspaceEvents events;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private final PaperConnectionsController connections;
    Subscriptions(AuthService auth,Db db,CatalogService catalog,LibraryService library,CatalogReleaseService releases,
                  WorkspaceEvents events,ObjectMapper json,TransactionTemplate tx,PaperConnectionsController connections) {
        this.auth=auth;this.db=db;this.catalog=catalog;this.library=library;this.releases=releases;
        this.events=events;this.json=json;this.tx=tx;
        this.connections=connections;
    }

    record Save(@NotBlank @Size(max=100) String name,@NotBlank @Size(max=8000) String query,
                @NotBlank String mode,Long revision) {}
    record Edit(@NotBlank String action,@Size(max=100) String name) {}
    record Mute(@NotBlank String category,boolean muted) {}
    private static LinkedMultiValueMap<String,String> parse(String value) {
        var params=new LinkedMultiValueMap<String,String>();
        try {
            for (String pair:value.replaceFirst("^\\?","").split("&")) {
                String[] kv=pair.split("=",2);
                if (kv.length!=2) throw ApiException.bad("检索条件格式无效");
                params.add(URLDecoder.decode(kv[0],StandardCharsets.UTF_8),URLDecoder.decode(kv[1],StandardCharsets.UTF_8));
            }
        } catch(IllegalArgumentException ex) {throw ApiException.bad("检索条件编码无效");}
        return params;
    }
    private String validate(String query) {
        var params=parse(query);
        boolean citations=params.containsKey("citedWork");
        if (!citations&&!params.containsKey("trackedWork")) return library.validatedQuery(params);
        String field=citations?"citedWork":"trackedWork";
        if (!Set.of(field,"dataset","revision").containsAll(params.keySet())) throw ApiException.bad("单篇追踪不能混用检索条件");
        String tracked=SearchCriteria.scalar(params,field,"");
        String dataset=SearchCriteria.scalar(params,"dataset","real");
        if (!tracked.matches("[a-zA-Z0-9_-]{1,36}")||!Set.of("real","demo").contains(dataset)) throw ApiException.bad("追踪成果编号无效");
        db.one("SELECT id FROM work WHERE id=? AND simulated=? AND lifecycle_state<>'DELETED'"+(citations?" AND type='PAPER'":""),tracked,dataset.equals("demo"));
        return field+"="+tracked+"&dataset="+dataset;
    }
    @PostMapping("/subscriptions/save") @Transactional
    Object save(HttpServletRequest req,@RequestBody @Valid Save input) {
        String user=auth.require(req).id();
        db.one("SELECT id FROM app_user WHERE id=? AND closed_at IS NULL FOR UPDATE",user);
        if (!Set.of("SNAPSHOT","LATEST").contains(input.mode())) throw ApiException.bad("请选择保存方式");
        String query=validate(input.query());
        long revision=releases.resolve(input.mode().equals("SNAPSHOT")?input.revision():null);
        if (db.count("SELECT COUNT(*) FROM desk_subscription WHERE user_id=?",user)>=100) throw ApiException.bad("最多可保留 100 个方案");
        String id=Db.id();
        db.update("""
            INSERT INTO desk_subscription(id,user_id,name,query_string,mode,start_revision,last_revision,created_at)
            VALUES(?,?,?,?,?,?,?,?)
            """,id,user,input.name().strip(),query,input.mode(),revision,revision,Db.now());
        return Map.of("id",id,"revision",revision);
    }
    @GetMapping("/subscriptions")
    Object subscriptions(HttpServletRequest req) {
        String user=auth.require(req).id();
        var items=db.rows("SELECT * FROM desk_subscription WHERE user_id=? ORDER BY created_at DESC",user);
        long first=releases.firstAvailableRevision();
        for (var item:items) item.put("expired",item.get("mode").equals("SNAPSHOT")&&number(item,"startRevision")<first);
        return Map.of("items",items,"revision",releases.resolve(null));
    }
    @PostMapping("/subscriptions/{id}") @Transactional
    Object edit(HttpServletRequest req,@PathVariable String id,@RequestBody @Valid Edit input) {
        String user=auth.require(req).id();
        db.one("SELECT id FROM app_user WHERE id=? FOR UPDATE",user);
        db.one("SELECT id FROM desk_subscription WHERE user_id=? AND id=? FOR UPDATE",user,id);
        switch(input.action()) {
            case "RENAME" -> {
                if (input.name()==null||input.name().isBlank()) throw ApiException.bad("请输入方案名称");
                db.update("UPDATE desk_subscription SET name=? WHERE id=?",input.name().strip(),id);
            }
            case "PAUSE" -> db.update("UPDATE desk_subscription SET paused=TRUE WHERE id=?",id);
            case "RESUME","LATEST" -> db.update("UPDATE desk_subscription SET mode='LATEST',paused=FALSE,last_revision=?,attempts=0,last_failure=NULL WHERE id=?",releases.resolve(null),id);
            case "DELETE" -> db.update("DELETE FROM desk_subscription WHERE id=?",id);
            case "RETRY" -> db.update("UPDATE desk_subscription SET attempts=0,last_failure=NULL WHERE id=?",id);
            default -> throw ApiException.bad("操作无效");
        }
        return Map.of("ok",true);
    }

    private static long number(Map<String,Object> row,String key) {return ((Number)row.get(key)).longValue();}
    @Scheduled(fixedDelay=60000,initialDelay=60000)
    void tick() { process(null); }

    int process(String owner) {
        long current=releases.resolve(null);
        var subscriptions=db.rows("""
            SELECT id,user_id FROM desk_subscription
            WHERE paused=FALSE AND mode='LATEST' AND attempts<5 AND last_revision<?
            """+(owner==null?"":" AND user_id=?")+" ORDER BY attempts,last_revision LIMIT 100",
            owner==null?new Object[]{current}:new Object[]{current,owner});
        int failed=0;
        for (var item:subscriptions) {
            try {
                tx.executeWithoutResult(status -> {
                    String user=item.get("userId").toString();
                    db.one("SELECT id FROM app_user WHERE id=? AND closed_at IS NULL FOR UPDATE",user);
                    var rows=db.rows("SELECT * FROM desk_subscription WHERE id=? AND paused=FALSE AND mode='LATEST' FOR UPDATE",item.get("id"));
                    if (rows.isEmpty()) return;
                    var sub=rows.getFirst();
                    long from=number(sub,"lastRevision");
                    if (from>=current) return;
                    var params=parse(sub.get("queryString").toString());
                    String dataset=SearchCriteria.scalar(params,"dataset","real");
                    String tracked=params.getFirst("trackedWork");
                    String cited=params.getFirst("citedWork");
                    var versions=db.rows("""
                        SELECT DISTINCT revision FROM work_revision WHERE revision>? AND revision<=? AND simulated=?
                        ORDER BY revision LIMIT 20
                        """,from,current,dataset.equals("demo"));
                    for (var version:versions) {
                        long release=number(version,"revision");
                        if (release<releases.firstAvailableRevision()) continue;
                        if (cited!=null) {
                            for (String id:connections.newCitations(cited,release,dataset.equals("demo")))
                                events.publish(user,"SUBSCRIPTION",id,"citation:"+release,"站内论文新增引用 · R"+release,
                                    "./?work="+id+"&dataset="+dataset+"&revision="+release,sub.get("name").toString());
                            continue;
                        }
                        List<Map<String,Object>> matched;
                        if (tracked!=null) {
                            matched=db.rows("SELECT id,lifecycle_state,revision FROM work_revision WHERE id=? AND revision=? AND simulated=?",
                                tracked,release,dataset.equals("demo"));
                        } else {
                            params.remove("keyword");params.remove("complete");
                            params.set("revision",String.valueOf(release));
                            var filter=catalog.filter(catalog.requestQuery(params));
                            var args=new ArrayList<>(filter.args());args.add(release);
                            matched=db.rows("SELECT w.id,w.lifecycle_state,w.revision FROM work_revision w WHERE "+filter.sql()+" AND w.revision=?",args.toArray());
                        }
                        for (var work:matched) {
                            String state=work.get("lifecycleState").toString(),id=work.get("id").toString();
                            boolean removed=state.equals("DELETED");
                            String label=removed?"追踪成果已移除":state.equals("RETRACTED")?"追踪成果已撤稿或失效":"新增或修订的研究成果";
                            events.publish(user,"SUBSCRIPTION",id,state+":"+release,label+" · R"+release,
                                removed?"account.html#subscriptions":"./?work="+id+"&dataset="+dataset,sub.get("name").toString());
                        }
                    }
                    long cursor=versions.size()==20?number(versions.getLast(),"revision"):current;
                    db.update("UPDATE desk_subscription SET last_revision=?,attempts=0,last_failure=NULL WHERE id=?",cursor,item.get("id"));
                });
            } catch(RuntimeException ex) {
                failed++;
                db.update("UPDATE desk_subscription SET attempts=attempts+1,last_failure=? WHERE id=?","同步失败，可重试",item.get("id"));
            }
        }
        return failed;
    }

    @PostMapping("/inbox/sync")
    Object sync(HttpServletRequest req) {
        String user=auth.require(req).id();
        int failed=process(user);
        for (var row:db.rows("""
            SELECT e.claim_id,e.version,e.after_state FROM claim_event e JOIN claim c ON e.claim_id=c.id
            WHERE c.user_id=? AND e.actor_id<>? AND e.after_state IN ('APPROVED','REJECTED','NEED_MORE_INFO','NO_DATA')
            ORDER BY e.created_at DESC LIMIT 100
            """,user,user)) {
            String title=switch(row.get("afterState").toString()) {
                case "APPROVED" -> "申请已通过";
                case "NEED_MORE_INFO" -> "申请需要补充材料";
                case "REJECTED" -> "申请已驳回";
                default -> "申请有新进展";
            };
            events.publish(user,"REVIEW",row.get("claimId").toString(),row.get("version").toString(),title,"account.html#claim/"+row.get("claimId"));
        }
        return Map.of("failed",failed);
    }

    // Filter before counting and pagination so inaccessible messages don't leave gaps or inflate totals.
    private static final String ACTIVITY="""
         AND event_dataset=? AND (
          (category='RESEARCH' AND EXISTS (
            SELECT 1 FROM reading_list l JOIN reading_list_follow f ON f.list_id=l.id
            WHERE l.id=desk_message.event_object AND l.visibility='PUBLIC' AND l.dataset=desk_message.event_dataset
              AND f.user_id=desk_message.user_id))
          OR (category IN ('TASK','INVITE','INTERACTION') AND EXISTS (
            SELECT 1 FROM team_member m JOIN research_team t ON t.id=m.team_id
            WHERE t.id=desk_message.event_object AND t.dataset=desk_message.event_dataset
              AND m.user_id=desk_message.user_id AND (m.state='ACTIVE' OR (desk_message.category='INVITE' AND m.state='INVITED'))))
          OR (category='INTERACTION' AND EXISTS (
            SELECT 1 FROM forum_post p WHERE p.id=desk_message.event_object AND p.dataset=desk_message.event_dataset
              AND p.state='LIVE' AND NOT EXISTS (SELECT 1 FROM interaction_block b
                WHERE (b.owner_id=desk_message.user_id AND b.target_id=p.author_id)
                   OR (b.target_id=desk_message.user_id AND b.owner_id=p.author_id))))
          OR (category='SUBSCRIPTION' AND EXISTS (
            SELECT 1 FROM work w WHERE w.id=desk_message.event_object AND w.lifecycle_state<>'DELETED' AND w.simulated=?))
         )
        """;

    @GetMapping("/inbox")
    Object inbox(HttpServletRequest req,@RequestParam(defaultValue="") String category,
                 @RequestParam(defaultValue="false") boolean activity,@RequestParam(defaultValue="") String dataset,
                 @RequestParam(defaultValue="false") boolean unread,@RequestParam(defaultValue="0") int page) {
        String user=auth.require(req).id();
        if (page<0||page>10000) throw ApiException.bad("页码无效");
        if (!category.isEmpty()&&!WorkspaceEvents.CATEGORIES.contains(category)) throw ApiException.bad("分类无效");
        String where=" WHERE user_id=?"+(category.isBlank()?"":" AND category=?")+(unread?" AND read_at IS NULL":"");
        var args=new ArrayList<Object>();args.add(user);
        if (!category.isBlank()) args.add(category);
        if (activity) {
            if (!Set.of("demo","real").contains(dataset)) throw ApiException.bad("请选择动态的数据集");
            where+=ACTIVITY;
            args.add(dataset);args.add(dataset.equals("demo"));
        }
        long count=db.count("SELECT COUNT(*) FROM desk_message"+where,args.toArray());
        long unreadCount=activity?db.count("SELECT COUNT(*) FROM desk_message"+where+" AND read_at IS NULL",args.toArray()):
            db.count("SELECT COUNT(*) FROM desk_message WHERE user_id=? AND read_at IS NULL",user);
        args.add(page*20);
        var items=db.rows("SELECT id,category,title,href,reasons,created_at,read_at,delivery_state,attempts FROM desk_message"+where+
            " ORDER BY created_at DESC,id LIMIT 20 OFFSET ?",args.toArray());
        for (var item:items) item.put("reasons",json.readTree(item.get("reasons").toString()));
        return Map.of("items",items,"total",count,"page",page,"size",20,
            "unread",unreadCount,
            "muted",db.rows("SELECT category FROM desk_mute WHERE user_id=?",user).stream().map(r->r.get("category")).toList());
    }
    @PostMapping("/inbox/read")
    Object read(HttpServletRequest req,@RequestParam(required=false) String id) {
        String user=auth.require(req).id();
        if (id==null) db.update("UPDATE desk_message SET read_at=? WHERE user_id=? AND read_at IS NULL",Db.now(),user);
        else if (db.update("UPDATE desk_message SET read_at=? WHERE user_id=? AND id=?",Db.now(),user,id)==0) throw ApiException.notFound();
        return Map.of("ok",true);
    }
    @PostMapping("/inbox/retry")
    Object retry(HttpServletRequest req,@RequestParam String id) {
        if (db.update("UPDATE desk_message SET delivery_state='PENDING',attempts=0,last_attempt=NULL WHERE user_id=? AND id=? AND delivery_state='FAILED'",
            auth.require(req).id(),id)==0) throw ApiException.notFound();
        return Map.of("ok",true);
    }
    @PostMapping("/inbox/mute") @Transactional
    Object mute(HttpServletRequest req,@RequestBody @Valid Mute input) {
        String user=auth.require(req).id();
        if (!WorkspaceEvents.CATEGORIES.contains(input.category())) throw ApiException.bad("消息类型不支持");
        db.update("DELETE FROM desk_mute WHERE user_id=? AND category=?",user,input.category());
        if (input.muted()) db.update("INSERT INTO desk_mute(user_id,category) VALUES(?,?)",user,input.category());
        return Map.of("ok",true);
    }
}
