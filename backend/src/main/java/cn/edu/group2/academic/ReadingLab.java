package cn.edu.group2.academic;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.LocalDate;
import java.util.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api/me/lab")
@Transactional
public class ReadingLab {
    private final Db db;
    private final AuthService auth;
    private final PrivateImport imports;
    private final CatalogService catalog;
    private final CatalogReleaseService releases;
    private final ObjectMapper json;

    ReadingLab(Db db,AuthService auth,PrivateImport imports,CatalogService catalog,CatalogReleaseService releases,ObjectMapper json) {
        this.db=db; this.auth=auth; this.imports=imports; this.catalog=catalog; this.releases=releases; this.json=json;
    }

    private String owner(HttpServletRequest request) {
        String user=auth.require(request).id();
        if (!"GET".equals(request.getMethod())) db.one("SELECT id FROM app_user WHERE id=? AND closed_at IS NULL FOR UPDATE",user);
        return user;
    }
    record Batch(@NotBlank String format,@NotBlank @Size(max=500000) String text,@NotBlank String dataset,Boolean confirm) {}
    @PostMapping("/import")
    Object batch(HttpServletRequest request,@Valid @RequestBody Batch input) {
        return imports.run(auth.require(request).id(),input.format(),input.text(),input.dataset(),Boolean.TRUE.equals(input.confirm()));
    }

    // Removing a bookmark never strands a private note, plan, topic or merge in an invisible record.
    private static final String RESOURCES="""
        SELECT e.work_id AS id,w.id AS work_id,w.title,w.doi,w.revision,w.year,w.simulated,l.folder,l.tags,COALESCE(l.saved_at,0) AS created_at,
               '' AS author_text,NULL AS import_format,r.progress AS reading_progress,w.type AS work_type
        FROM (
          SELECT user_id,work_id FROM library_favorite WHERE user_id=?
          UNION SELECT user_id,entry_id FROM lab_note WHERE user_id=?
          UNION SELECT user_id,entry_id FROM lab_plan WHERE user_id=?
          UNION SELECT user_id,entry_id FROM lab_topic WHERE user_id=?
          UNION SELECT user_id,entry_id FROM lab_merge WHERE user_id=?
          UNION SELECT user_id,target_id FROM lab_merge WHERE user_id=?
        ) e
        LEFT JOIN library_favorite l ON l.user_id=e.user_id AND l.work_id=e.work_id
        LEFT JOIN work_redirect_current redirect ON redirect.source_id=e.work_id
        LEFT JOIN work w ON w.id=COALESCE(redirect.target_id,e.work_id) AND w.lifecycle_state<>'DELETED'
        LEFT JOIN library_reading r ON r.user_id=e.user_id AND r.work_id=e.work_id
        WHERE NOT EXISTS(SELECT 1 FROM lab_import i WHERE i.user_id=e.user_id AND i.id=e.work_id)
        UNION ALL
        SELECT id,NULL,title,doi,NULL,publication_year,NULL,'','',created_at,author_text,import_format,NULL,NULL
        FROM lab_import WHERE user_id=?
        """;
    private Map<String,Object> ownEntry(String user,String entry) {
        return db.one("SELECT * FROM ("+RESOURCES+") owned WHERE id=?",user,user,user,user,user,user,user,entry);
    }
    @GetMapping
    @Transactional(readOnly=true)
    Object list(HttpServletRequest request) {
        String user=owner(request);
        var items=db.rows("SELECT * FROM ("+RESOURCES+") owned ORDER BY created_at DESC,id",user,user,user,user,user,user,user);
        var notes=db.rows("SELECT id,entry_id,content_revision,page_number,fields_json,updated_at FROM lab_note WHERE user_id=? ORDER BY updated_at DESC",user);
        for (var note:notes) note.put("fields",json.readTree(note.remove("fieldsJson").toString()));
        return Map.of("items",items,"notes",notes,
            "plans",db.rows("SELECT entry_id,due_date,todo,progress,updated_at FROM lab_plan WHERE user_id=? ORDER BY due_date,updated_at DESC",user),
            "topics",db.rows("SELECT entry_id,topic FROM lab_topic WHERE user_id=? ORDER BY topic",user),
            "merges",db.rows("SELECT entry_id,target_id FROM lab_merge WHERE user_id=?",user),
            "undo",db.count("SELECT COUNT(*) FROM lab_undo WHERE user_id=?",user)>0);
    }

    record Group(@NotEmpty @Size(max=200) List<@NotBlank @Size(max=36) String> ids,@NotBlank String operation,
                 @Size(max=80) String topic,@Size(max=80) String from) {}
    @PostMapping("/organize")
    Object organize(HttpServletRequest request,@Valid @RequestBody Group op) {
        String user=owner(request),topic=Objects.toString(op.topic(),"").strip(),from=Objects.toString(op.from(),"").strip();
        var ids=new LinkedHashSet<>(op.ids());
        if (!Set.of("ADD","REMOVE","MOVE","MERGE","SPLIT").contains(op.operation())) throw ApiException.bad("整理操作无效");
        boolean merge=op.operation().equals("MERGE");
        if ((merge&&ids.size()<2)||(!merge&&!op.operation().equals("SPLIT")&&topic.isEmpty())||
            op.operation().equals("MOVE")&&from.isEmpty()) throw ApiException.bad("请检查所选条目及专题名称");
        var prior=new ArrayList<Object>();
        for (String entry:ids) {
            ownEntry(user,entry);
            if (merge&&db.count("SELECT COUNT(*) FROM lab_merge WHERE user_id=? AND (entry_id=? OR target_id=?)",user,entry,entry)>0)
                throw ApiException.bad("请先拆分已有合并组");
            prior.add(Map.of("id",entry,"topics",db.rows("SELECT topic FROM lab_topic WHERE user_id=? AND entry_id=?",user,entry),
                "merge",db.rows("SELECT target_id FROM lab_merge WHERE user_id=? AND entry_id=?",user,entry)));
        }
        String target=ids.getFirst();
        for (String entry:ids) {
            switch(op.operation()) {
                case "MERGE" -> { if (!target.equals(entry)) db.update("INSERT INTO lab_merge(user_id,entry_id,target_id) VALUES(?,?,?)",user,entry,target); }
                case "SPLIT" -> db.update("DELETE FROM lab_merge WHERE user_id=? AND entry_id=?",user,entry);
                case "REMOVE" -> db.update("DELETE FROM lab_topic WHERE user_id=? AND entry_id=? AND topic=?",user,entry,topic);
                default -> {
                    if (op.operation().equals("MOVE")&&db.update("DELETE FROM lab_topic WHERE user_id=? AND entry_id=? AND topic=?",user,entry,from)==0) continue;
                    if (db.count("SELECT COUNT(*) FROM lab_topic WHERE user_id=? AND entry_id=? AND topic=?",user,entry,topic)==0)
                        db.update("INSERT INTO lab_topic(user_id,entry_id,topic) VALUES(?,?,?)",user,entry,topic);
                }
            }
        }
        db.update("DELETE FROM lab_undo WHERE user_id=?",user);
        db.update("INSERT INTO lab_undo(user_id,prior_json) VALUES(?,?)",user,json.writeValueAsString(prior));
        return Map.of("ok",true);
    }
    @PostMapping("/undo")
    Object undo(HttpServletRequest request) {
        String user=owner(request);
        var prior=db.one("SELECT prior_json FROM lab_undo WHERE user_id=?",user);
        for (var item:json.readTree(prior.get("priorJson").toString())) {
            String entry=item.get("id").asText();
            db.update("DELETE FROM lab_topic WHERE user_id=? AND entry_id=?",user,entry);
            db.update("DELETE FROM lab_merge WHERE user_id=? AND entry_id=?",user,entry);
            for (var topic:item.get("topics")) db.update("INSERT INTO lab_topic(user_id,entry_id,topic) VALUES(?,?,?)",user,entry,topic.get("topic").asText());
            for (var merge:item.get("merge")) db.update("INSERT INTO lab_merge(user_id,entry_id,target_id) VALUES(?,?,?)",user,entry,merge.get("targetId").asText());
        }
        db.update("DELETE FROM lab_undo WHERE user_id=?",user);
        return Map.of("ok",true);
    }

    static final Set<String> FIELDS=Set.of("question","method","dataset","conditions","metrics","limitations","baseline","openSource","sample","quote","annotation");
    record Note(@Size(max=36) String id,@NotBlank @Size(max=36) String entryId,
                @Min(1) @Max(100000) Integer page,Long revision,
                @NotEmpty @Size(max=11) Map<@NotBlank String,@NotNull @Size(max=4000) String> fields) {}
    @PostMapping("/notes")
    Object saveNote(HttpServletRequest request,@Valid @RequestBody Note note) {
        String user=owner(request);
        var entry=ownEntry(user,note.entryId());
        if (!FIELDS.containsAll(note.fields().keySet())||note.fields().values().stream().allMatch(String::isBlank)) throw ApiException.bad("请填写笔记内容");
        Object revision=entry.get("revision");
        if (note.revision()!=null&&!Objects.equals(note.revision(),revision)) throw ApiException.conflict("题录已换版，请核对页码并重新定位");
        String id=note.id()==null?Db.id():note.id(),fields=json.writeValueAsString(note.fields());
        if (note.id()==null) db.update("INSERT INTO lab_note(id,user_id,entry_id,content_revision,page_number,fields_json,updated_at) VALUES(?,?,?,?,?,?,?)",
            id,user,note.entryId(),revision,note.page(),fields,Db.now());
        else if (db.update("UPDATE lab_note SET fields_json=?,page_number=?,content_revision=?,updated_at=? WHERE id=? AND user_id=? AND entry_id=?",
            fields,note.page(),revision,Db.now(),id,user,note.entryId())!=1) throw ApiException.notFound();
        return Map.of("id",id);
    }
    @GetMapping("/notes/{id}")
    Object note(HttpServletRequest request,@PathVariable String id) {
        var note=db.one("SELECT id,entry_id,page_number,content_revision,fields_json FROM lab_note WHERE id=? AND user_id=?",id,owner(request));
        note.put("fields",json.readTree(note.remove("fieldsJson").toString()));
        return note;
    }
    record Plan(@NotBlank @Size(max=36) String entryId,@NotNull @Size(max=10) String dueDate,
                @NotNull @Size(max=2000) String todo,@Min(0) @Max(100) int progress) {}
    @PostMapping("/plans")
    Object savePlan(HttpServletRequest request,@Valid @RequestBody Plan plan) {
        String user=owner(request);
        var entry=ownEntry(user,plan.entryId());
        if (!plan.dueDate().isEmpty()) try { LocalDate.parse(plan.dueDate()); }
        catch(java.time.DateTimeException e) {throw ApiException.bad("截止日期无效");}
        db.update("DELETE FROM lab_plan WHERE user_id=? AND entry_id=?",user,plan.entryId());
        db.update("INSERT INTO lab_plan(user_id,entry_id,due_date,todo,progress,updated_at) VALUES(?,?,?,?,?,?)",
            user,plan.entryId(),plan.dueDate(),plan.todo(),plan.progress(),Db.now());
        if (entry.get("workId")!=null&&db.update("UPDATE library_reading SET progress=? WHERE user_id=? AND work_id=?",plan.progress(),user,plan.entryId())==0&&plan.progress()>0)
            db.update("INSERT INTO library_reading(user_id,work_id,read_at,progress) VALUES(?,?,?,?)",user,plan.entryId(),Db.now(),plan.progress());
        return Map.of("ok",true);
    }
    @DeleteMapping("/{kind}/{id}")
    Object delete(HttpServletRequest request,@PathVariable String kind,@PathVariable String id) {
        String user=owner(request);
        String sql=switch(kind) {
            case "notes" -> "DELETE FROM lab_note WHERE user_id=? AND id=?";
            case "plans" -> "DELETE FROM lab_plan WHERE user_id=? AND entry_id=?";
            case "comparisons" -> "DELETE FROM lab_comparison WHERE user_id=? AND id=?";
            case "imports" -> "DELETE FROM lab_import WHERE user_id=? AND id=?";
            default -> throw ApiException.bad("不支持的删除操作");
        };
        if (db.update(sql,user,id)==0) throw ApiException.notFound();
        if (kind.equals("imports")) {
            for (String table:List.of("lab_note","lab_plan","lab_topic"))
                db.update("DELETE FROM "+table+" WHERE user_id=? AND entry_id=?",user,id);
            db.update("DELETE FROM lab_merge WHERE user_id=? AND (entry_id=? OR target_id=?)",user,id,id);
            db.update("DELETE FROM lab_undo WHERE user_id=?",user);
        }
        return Map.of("ok",true);
    }

    record Compare(@Size(max=36) String id,@Size(max=100) String name,@NotBlank String dataset,Long revision,
                   @NotNull @Size(min=2,max=10) List<@NotBlank @Size(max=36) String> ids,
                   @Size(max=10) Map<String,@NotNull @Size(max=11) Map<String,@NotNull @Size(max=1000) String>> edits) {}
    @PostMapping("/compare")
    Object compare(HttpServletRequest request,@Valid @RequestBody Compare input) {
        String user=owner(request);
        if (!Set.of("real","demo").contains(input.dataset())) throw ApiException.bad("数据集无效");
        long revision=releases.resolve(input.revision());
        var rows=new ArrayList<Map<String,Object>>();
        var unique=new HashSet<String>();
        for (String id:input.ids()) {
            var work=catalog.detail(id,revision);
            if (!"PAPER".equals(work.get("type"))||Boolean.TRUE.equals(work.get("simulated"))!=input.dataset().equals("demo"))
                throw ApiException.bad("请从同一目录选择 2 至 10 篇论文");
            if (!unique.add(work.get("id").toString())) throw ApiException.bad("比较的论文不可重复");
            var fields=new LinkedHashMap<String,String>();
            for (var n:db.rows("SELECT fields_json FROM lab_note WHERE user_id=? AND entry_id=? ORDER BY updated_at DESC",user,id)) {
                var saved=json.readTree(n.get("fieldsJson").toString());
                for (String key:FIELDS) {
                    String value=saved.path(key).asText("");
                    if (!value.isBlank()) fields.putIfAbsent(key,value.substring(0,Math.min(value.length(),1000)));
                }
            }
            if (input.edits()!=null&&input.edits().containsKey(id)) {
                var edits=input.edits().get(id);
                if (!FIELDS.containsAll(edits.keySet())) throw ApiException.bad("比较字段不支持");
                fields.putAll(edits);
            }
            var row=new LinkedHashMap<String,Object>();
            for (String key:List.of("title","year","doi","venue","contentRevision")) row.put(key,work.get(key));
            row.put("id",id);row.put("fields",fields);
            rows.add(row);
        }
        var result=new LinkedHashMap<String,Object>();
        result.put("rows",rows);result.put("revision",revision);result.put("dataset",input.dataset());
        if (input.name()!=null&&!input.name().isBlank()) {
            String id=input.id()==null?Db.id():input.id();
            if (input.id()==null) db.update("INSERT INTO lab_comparison(id,user_id,name,dataset,revision,rows_json,updated_at) VALUES(?,?,?,?,?,?,?)",
                id,user,input.name(),input.dataset(),revision,json.writeValueAsString(rows),Db.now());
            else if (db.update("UPDATE lab_comparison SET name=?,dataset=?,revision=?,rows_json=?,updated_at=? WHERE id=? AND user_id=?",
                input.name(),input.dataset(),revision,json.writeValueAsString(rows),Db.now(),id,user)==0) throw ApiException.notFound();
            result.put("id",id);result.put("name",input.name());
        }
        return result;
    }
    @GetMapping("/comparisons")
    Object comparisons(HttpServletRequest request) {
        return db.rows("SELECT id,name,dataset,revision,updated_at FROM lab_comparison WHERE user_id=? ORDER BY updated_at DESC",owner(request));
    }
    @GetMapping("/comparisons/{id}")
    Object comparison(HttpServletRequest request,@PathVariable String id) {
        var draft=db.one("SELECT id,name,dataset,revision,rows_json,updated_at FROM lab_comparison WHERE user_id=? AND id=?",owner(request),id);
        draft.put("rows",json.readTree(draft.remove("rowsJson").toString()));
        return draft;
    }
}
