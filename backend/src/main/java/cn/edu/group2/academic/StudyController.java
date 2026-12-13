package cn.edu.group2.academic;

import java.util.*;
import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

@RestController
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="app.studies.enabled",matchIfMissing=true)
@RequestMapping("/api/me/studies")
public class StudyController {
    private final Db db;
    private final AuthService auth;
    private final CatalogService catalog;
    private final PublicRecords records;
    private final StudyReader reader;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    StudyController(Db db,AuthService auth,CatalogService catalog,PublicRecords records,StudyReader reader,
                    ObjectMapper json,TransactionTemplate tx) {
        this.db=db;this.auth=auth;this.catalog=catalog;this.records=records;this.reader=reader;this.json=json;this.tx=tx;
    }
    record Plan(@NotBlank @Size(max=500) String question,@NotBlank @Size(max=3000) String plan,
                @NotBlank String dataset,@NotNull Long revision,@NotEmpty @Size(max=20) List<String> workIds,
                @Size(max=100) Map<@NotBlank @Size(max=36) String,@NotBlank @Size(max=300) String> excluded,String mode,Boolean consent){}
    record Command(@NotBlank String action,@NotNull Long version,@Size(max=64000) String report,
        @Size(max=20) Map<@NotBlank @Size(max=36) String,
            @NotNull @Size(max=10) Map<@NotBlank @Size(max=20) String,@NotNull @Size(max=1000) String>> corrections){}
    @ModelAttribute void noStore(HttpServletResponse res){res.setHeader("Cache-Control","private, no-store");}
    @GetMapping Object index(HttpServletRequest req){
        var me=auth.require(req).id();
        return Map.of("modelAvailable",reader.configured(),"maxCalls",reader.calls,"callPriceFen",reader.priceFen,
            "budgetFen",reader.budgetFen,"projects",db.rows("""
            SELECT id,question,dataset,state,next_item,updated_at FROM study_project
            WHERE user_id=? ORDER BY updated_at DESC LIMIT 80
            """,me));
    }
    @PostMapping Object start(HttpServletRequest req,@RequestBody @Valid Plan p) {
        String user=auth.require(req).id();
        String mode=Objects.toString(p.mode(),"extract");
        if(!Set.of("extract","translate-zh","translate-en").contains(mode))throw ApiException.bad("未知研读模式");
        boolean model=!mode.equals("extract");
        if(model && (!Boolean.TRUE.equals(p.consent())||!reader.configured()))throw ApiException.bad("未启用或未同意调用模型");
        var items=records.check(p.dataset(),p.revision(),p.workIds());
        var ids=items.stream().map(r->(String)r.get("id")).toList();
        if(!ids.equals(p.workIds()) || items.stream().anyMatch(w->!"PAPER".equals(w.get("type"))))
            throw ApiException.bad("请核对同一版本中的论文，移除已合并或重复项");
        if(p.excluded()!=null && !p.excluded().isEmpty()){
            if(!Collections.disjoint(ids,p.excluded().keySet()))throw ApiException.bad("同一篇论文不能同时纳入和排除");
            records.check(p.dataset(),p.revision(),new ArrayList<>(p.excluded().keySet()));
        }
        String id=Db.id();
        long now=Db.now();
        db.update("""
            INSERT INTO study_project(id,user_id,question,plan,dataset,catalog_revision,selected_json,excluded_json,
              mode,engine,state,started_at,updated_at,call_price_fen,budget_fen,call_limit)
              VALUES(?,?,?,?,?,?,?,?,?,?,'QUEUED',?,?,?,?,?)
            """,id,user,p.question().strip(),p.plan(),p.dataset(),p.revision(),json.writeValueAsString(ids),
            json.writeValueAsString(p.excluded()==null?Map.of():p.excluded()),mode,model?reader.model:"abstract-v1",now,now,
            model?reader.priceFen:0,model?reader.budgetFen:0,model?reader.calls:0);
        return Map.of("id",id);
    }
    private Map<String,Object> project(String id,String user) {
        return db.one("SELECT * FROM study_project WHERE id=? AND user_id=?",id,user);
    }
    private List<String> ids(Map<String,Object> project){
        return Arrays.asList(json.readValue(project.get("selectedJson").toString(),String[].class));
    }
    @GetMapping("/{id}") Object read(@PathVariable String id,HttpServletRequest req) {
        String user=auth.require(req).id();
        var data=project(id,user);
        var raw=ids(data);
        String source=(String)data.get("dataset");
        List<Map<String,Object>> available;
        try {
            available=records.check(source,((Number)data.get("catalogRevision")).longValue(),raw);
        } catch(ApiException e) {
            if(!Set.of(410,409,400).contains(e.status))throw e;
            data.put("snapshotWarning","原目录过期或题录已变更。下方仅列出当前可见题录，原始研读摘录保留当时版本。");
            available=records.read(source,raw);
        }
        var visible=new HashSet<>();
        for(var item:available)if(item.containsKey("id"))visible.add(item.get("id"));
        var evidence=new ArrayList<Object>();
        for(var row:db.rows("SELECT evidence_json,corrections_json,work_id FROM study_evidence WHERE project_id=? ORDER BY ordinal",id)){
            if(!visible.contains(row.get("workId")))continue;
            var original=(tools.jackson.databind.node.ObjectNode)json.readTree(row.get("evidenceJson").toString());
            original.set("corrections",json.readTree(row.get("correctionsJson").toString()));
            evidence.add(original);
        }
        data.remove("userId");data.remove("selectedJson");
        data.put("selected",raw);
        data.put("excluded",json.readTree(data.remove("excludedJson").toString()));
        data.put("papers",available);data.put("evidence",evidence);data.put("total",raw.size());
        return data;
    }
    @DeleteMapping("/{id}") Object remove(@PathVariable String id,HttpServletRequest req) {
        if(db.update("DELETE FROM study_project WHERE id=? AND user_id=?",id,auth.require(req).id())!=1)throw ApiException.notFound();
        return Map.of("removed",true);
    }
    @PostMapping("/{id}") Object command(@PathVariable String id,HttpServletRequest req,@Valid @RequestBody Command c) {
        String user=auth.require(req).id();
        var row=project(id,user);
        if(!row.get("version").equals(c.version()))throw ApiException.conflict("研读状态已变化，请刷新核对");
        String state=row.get("state").toString();
        if(c.action().equals("NEXT") && state.equals("QUEUED"))return step(id,user,row,c.version());
        if(c.action().equals("SAVE")||c.action().equals("CORRECT")){
            boolean finish=c.action().equals("SAVE");
            if(!Set.of("REVIEW","DONE").contains(state))throw ApiException.conflict("请先完成研读");
            if(finish && (c.report()==null||c.report().isBlank()))throw ApiException.bad("请填写综述");
            return tx.execute(status->{
                if(db.update("""
                    UPDATE study_project SET version=version+1,updated_at=?,report_text=?,state=?
                    WHERE id=? AND user_id=? AND version=?
                    """,Db.now(),finish?c.report():row.get("reportText"),finish?"DONE":state,id,user,c.version())!=1)
                    throw ApiException.conflict("任务已变化，请刷新核对");
                if(c.corrections()!=null)for(var entry:c.corrections().entrySet()){
                    if(!StudyReader.editableFields().containsAll(entry.getValue().keySet()))throw ApiException.bad("修订字段无效");
                    if(db.update("UPDATE study_evidence SET corrections_json=? WHERE project_id=? AND work_id=?",
                        json.writeValueAsString(entry.getValue()),id,entry.getKey())!=1)throw ApiException.bad("无法修订未纳入的记录");
                }
                return Map.of("state",finish?"DONE":state,"version",c.version()+1);
            });
        }
        String next=switch(c.action()){
            case "CANCEL" -> Set.of("CANCELLED","DONE").contains(state)?null:"CANCELLED";
            case "PAUSE" -> Set.of("RUNNING","QUEUED").contains(state)?"PAUSED":null;
            case "CONTINUE","LOCAL" -> Set.of("PAUSED","FAILED").contains(state)?"QUEUED":null;
            default -> null;
        };
        if(next==null)throw ApiException.conflict("该阶段不允许此操作");
        if(db.update("""
             UPDATE study_project SET state=?,version=version+1,updated_at=?,mode=?,last_error=''
             WHERE id=? AND user_id=? AND version=?
             """,next,Db.now(),c.action().equals("LOCAL")?"extract":row.get("mode"),id,user,c.version())!=1)throw ApiException.conflict("任务已变化");
        return Map.of("state",next);
    }
    // A client advances one bounded step at a time. Never hold a database lock while awaiting a model.
    private Object step(String id,String user,Map<String,Object> row,long version) {
        var ids=ids(row);
        int pos=((Number)row.get("nextItem")).intValue();
        String mode=(String)row.get("mode"), work=ids.get(pos);
        if(db.update("""
            UPDATE study_project SET state='RUNNING',version=version+1,updated_at=?
            WHERE id=? AND user_id=? AND version=? AND state='QUEUED'
            """,Db.now(),id,user,version)!=1)throw ApiException.conflict("任务已变化");
        try {
            var latest=records.read((String)row.get("dataset"),List.of(work)).getFirst();
            if(!work.equals(latest.get("id")))throw ApiException.conflict("成果已移除或合并，请重新审查选集");
            var detail=catalog.detail(work,((Number)row.get("catalogRevision")).longValue());
            var result=reader.analyze(detail,(String)row.get("question"),mode,()->{
                // Charge an attempted network call only after validation. Recheck cancellation
                // and both the original and current limits immediately before dispatch.
                if(!reader.model.equals(row.get("engine")) || db.update("""
                    UPDATE study_project SET model_calls=model_calls+1 WHERE id=? AND user_id=?
                      AND state='RUNNING' AND version=? AND started_at>?
                      AND model_calls<call_limit AND model_calls<? AND call_price_fen=?
                      AND (model_calls+1)*CAST(call_price_fen AS BIGINT)<=budget_fen
                      AND (model_calls+1)*CAST(call_price_fen AS BIGINT)<=?
                    """,id,user,version+1,Db.now()-1800000L,reader.calls,reader.priceFen,reader.budgetFen)!=1)
                    throw ApiException.conflict("任务已停止、模型已变化或超出时间、次数及费用限制，可改用本地摘录");
            });
            String state=pos+1==ids.size()?"REVIEW":"QUEUED";
            return tx.execute(status->{
                int claimed=db.update("""
                    UPDATE study_project SET state=?,next_item=next_item+1,version=version+1,updated_at=?
                    WHERE id=? AND user_id=? AND version=? AND state='RUNNING'
                    """,state,Db.now(),id,user,version+1);
                if(claimed==0)return Map.of("state","STOPPED");
                db.update("INSERT INTO study_evidence(project_id,ordinal,work_id,evidence_json) VALUES(?,?,?,?)",id,pos,work,json.writeValueAsString(result));
                return Map.of("state",state);
            });
        } catch(RuntimeException error) {
            String message=error instanceof ApiException?error.getMessage():"研读未完成，可重试本篇";
            db.update("""
                UPDATE study_project SET state='FAILED',version=version+1,updated_at=?,last_error=?
                WHERE id=? AND user_id=? AND version=? AND state='RUNNING'
                """,Db.now(),StudyReader.limit(message,300),id,user,version+1);
            return Map.of("state","FAILED");
        }
    }
}
