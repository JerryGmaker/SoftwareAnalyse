package cn.edu.group2.academic;

import java.time.*;
import java.util.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class CrawlStore {
    static final long LEASE_MS=180_000;
    private final Db db;private final ImportService imports;private final ObjectMapper json;
    private final boolean openAlexKeyConfigured;
    CrawlStore(Db db,ImportService imports,ObjectMapper json,@Value("${app.crawl.openalex-api-key:}") String openAlexKey) {
        this.db=db;this.imports=imports;this.json=json;this.openAlexKeyConfigured=!openAlexKey.isBlank();
    }
    public record Create(@NotBlank String sourceId,@Size(max=9) String issn,@Size(max=200) String query,
        @Size(max=300) String doi,String fromDate,String untilDate,@Min(1) @Max(100) int pageSize,
        @Min(1) @Max(100) int maxPages,String parentTaskId,String mode,@Min(1) @Max(10000) Integer maxRecords,
        @Min(1000) @Max(2200) Integer fromPublicationYear,@Min(1000) @Max(2200) Integer toPublicationYear,@Size(max=80) String batchId,@Valid CrossrefScope directScope,Integer openAlexFieldId,OpenAlexClient.FieldPartition openAlexPartition) {
        public Create(String sourceId,String issn,String query,String doi,String fromDate,String untilDate,int pageSize,int maxPages,
            String parentTaskId,String mode,Integer maxRecords,Integer fromPublicationYear,Integer toPublicationYear,String batchId,CrossrefScope directScope,Integer openAlexFieldId) {
            this(sourceId,issn,query,doi,fromDate,untilDate,pageSize,maxPages,parentTaskId,mode,maxRecords,fromPublicationYear,toPublicationYear,batchId,directScope,openAlexFieldId,null);
        }
        public Create(String sourceId,String issn,String query,String doi,String fromDate,String untilDate,int pageSize,int maxPages,
            String parentTaskId,String mode,Integer maxRecords,Integer fromPublicationYear,Integer toPublicationYear,String batchId,CrossrefScope directScope) {
            this(sourceId,issn,query,doi,fromDate,untilDate,pageSize,maxPages,parentTaskId,mode,maxRecords,fromPublicationYear,toPublicationYear,batchId,directScope,null,null);
        }
        public Create(String sourceId,String issn,String query,String doi,String fromDate,String untilDate,int pageSize,int maxPages,
            String parentTaskId,String mode,Integer maxRecords,Integer fromPublicationYear,Integer toPublicationYear,String batchId) {
            this(sourceId,issn,query,doi,fromDate,untilDate,pageSize,maxPages,parentTaskId,mode,maxRecords,fromPublicationYear,toPublicationYear,batchId,null);
        }
        public Create(String sourceId,String issn,String query,String doi,String fromDate,String untilDate,int pageSize,int maxPages,
            String parentTaskId,String mode,Integer maxRecords,Integer fromPublicationYear,Integer toPublicationYear) {
            this(sourceId,issn,query,doi,fromDate,untilDate,pageSize,maxPages,parentTaskId,mode,maxRecords,fromPublicationYear,toPublicationYear,null);
        }
    }
    public record Action(@Min(0) int version,@NotBlank String action) {}
    public record Settings(@Min(0) int version,boolean enabled,@Min(1000) @Max(60000) int minIntervalMs,
        boolean scheduleEnabled,@Min(60) @Max(10080) int scheduleEveryMinutes,@Size(max=9) String scheduleIssn,
        @Min(1) @Max(100) int schedulePageSize,@Min(1) @Max(100) int scheduleMaxPages,
        @Min(1) @Max(31) int scheduleLookbackDays,@Size(max=200) String scheduleQuery) {
        public Settings(int version,boolean enabled,int minIntervalMs,boolean scheduleEnabled,int scheduleEveryMinutes,
            String scheduleIssn,int schedulePageSize,int scheduleMaxPages,int scheduleLookbackDays) {
            this(version,enabled,minIntervalMs,scheduleEnabled,scheduleEveryMinutes,scheduleIssn,schedulePageSize,scheduleMaxPages,scheduleLookbackDays,null);
        }
    }
    record Lease(String id,String sourceId,String token,int attempt,Map<String,Object> task) {}
    static String str(Map<String,Object> row,String key) {return Objects.toString(row.get(key),"");}
    static long num(Map<String,Object> row,String key) {return row.get(key)==null?0:((Number)row.get(key)).longValue();}
    static boolean inPublicationWindow(Map<String,Object> task,String isoDate) {
        int precision=isoDate.length();
        if(precision!=4&&precision!=7&&precision!=10) return false;
        return isoDate.compareTo(str(task,"fromDate").substring(0,precision))>=0
            &&isoDate.compareTo(str(task,"untilDate").substring(0,precision))<=0;
    }
    static boolean flag(Map<String,Object> row,String key) {return Boolean.TRUE.equals(row.get(key));}
    static String blank(String value) {return value==null?"":value.strip();}
    private static String scopeKey(String issn,String query,String doi,Integer fromYear,Integer toYear) {
        return AuthService.hash(issn+"\n"+query+"\n"+doi+"\n"+Objects.toString(fromYear,"")+"\n"+Objects.toString(toYear,""));
    }
    private Map<String,Object> sourceLock(String source) {return db.one("SELECT * FROM crawl_source WHERE id=? FOR UPDATE",source);}
    private Map<String,Object> taskLock(String id) {return db.one("SELECT * FROM crawl_task WHERE id=? FOR UPDATE",id);}
    private void event(Map<String,Object> task,String action,String after,String message) {
        db.update("INSERT INTO crawl_task_log(task_id,attempt,action,before_state,after_state,message,created_at) VALUES(?,?,?,?,?,?,?)",
            task.get("id"),task.get("attempt"),action,task.get("state"),after,message,Db.now());
    }
    private void transition(Map<String,Object> task,String state,String action,String message) {
        event(task,action,state,message);
        db.update("UPDATE crawl_task SET state=?,version=version+1,updated_at=? WHERE id=?",state,Db.now(),task.get("id"));
        task.put("state",state);
    }
    @Transactional
    public Object create(Create input,AuthService.Actor actor) {actor.admin();return createLocked(input,actor,sourceLock(input.sourceId()),false);}
    private Object createLocked(Create input,AuthService.Actor actor,Map<String,Object> source,boolean runnable) {
        var definition=CrawlSourceCatalog.source(input.sourceId());
        if(!definition.available()) throw ApiException.conflict(definition.deprecationReason());
        if(!flag(source,"enabled")) throw ApiException.conflict("来源已停用");
        boolean registered=definition.isBatch(),openAlex=definition.isOpenAlex();
        if(openAlex) OpenAlexClient.validateScope(input);
        else if(input.openAlexFieldId()!=null||input.openAlexPartition()!=null) throw ApiException.bad("学科编号仅适用于 OpenAlex 补采");
        String batch=blank(input.batchId());
        String issn=blank(input.issn()).toUpperCase(Locale.ROOT),query=blank(input.query()),doi=blank(input.doi());
        if(!issn.isEmpty()&&!issn.matches("[0-9]{4}-[0-9]{3}[0-9X]")) throw ApiException.bad("ISSN 格式不正确");
        if(!doi.isEmpty()) {doi=ImportService.normalizeDoi(doi);if(!issn.isEmpty()||!query.isEmpty()) throw ApiException.bad("DOI 定向采集不能同时设置 ISSN 或关键词");}
        if(!registered&&doi.isEmpty()&&issn.isEmpty()&&query.isEmpty()&&input.directScope()==null&&input.openAlexFieldId()==null) throw ApiException.bad("请指定论文采集范围");
        if(input.pageSize()<1||input.pageSize()>100||input.maxPages()<1||input.maxPages()>100) throw ApiException.bad("每页条数和页预算应为 1–100");
        String mode=blank(input.mode()).isEmpty()?"BOUNDED":input.mode();
        int maxRecords=input.maxRecords()==null?input.pageSize()*input.maxPages():input.maxRecords();
        boolean backfill=mode.equals("BACKFILL");
        if(!Set.of("BOUNDED","INCREMENTAL","BACKFILL").contains(mode)||maxRecords<1||maxRecords>10000) throw ApiException.bad("采集模式或原始记录预算不合法");
        if(backfill&&(registered||!batch.isEmpty()||!doi.isEmpty()||input.directScope()!=null||input.fromPublicationYear()!=null||input.toPublicationYear()!=null
            ||definition.isCrossref()&&(issn.isEmpty()||!query.isEmpty()))) throw ApiException.bad("出版日期补采需要 Crossref 期刊 ISSN 或 OpenAlex 关键词及明确的出版日期窗口");
        var direct=input.directScope();
        if(direct!=null) {
            if(registered||!mode.equals("BOUNDED")) throw ApiException.bad("定向补采只支持Crossref有界任务，不推进增量水位");
            direct.validate(issn,doi,input.fromPublicationYear(),input.toPublicationYear());
        }
        if(input.fromPublicationYear()!=null&&input.toPublicationYear()!=null&&input.fromPublicationYear()>input.toPublicationYear()) throw ApiException.bad("出版起始年不能晚于终止年");
        if(!doi.isEmpty()&&(input.fromPublicationYear()!=null||input.toPublicationYear()!=null)) throw ApiException.bad("单条 DOI 模式不使用出版年筛选");
        String from,to;
        if(registered) {
            CrawlSourceCatalog.batch(input.sourceId(),batch);
            if(!mode.equals("BOUNDED")) throw ApiException.bad("公告批次仅支持限量采集；重新采集按内容哈希去重，不推进索引时间水位");
            if(!doi.isEmpty()||!issn.isEmpty()||!query.isEmpty()||!blank(input.fromDate()).isEmpty()||!blank(input.untilDate()).isEmpty()
                ||input.fromPublicationYear()!=null||input.toPublicationYear()!=null) throw ApiException.bad("公告来源使用已登记批次，不使用 DOI、期刊或时间窗口参数");
            from="";to="";
        } else if(openAlex&&!backfill) {from="";to="";} else {
            if(!batch.isEmpty()) throw ApiException.bad("论文来源不使用公告批次");
            try {
                LocalDate first=LocalDate.parse(doi.isEmpty()&&direct==null?input.fromDate():LocalDate.now(ZoneOffset.UTC).toString());
                LocalDate last=LocalDate.parse(doi.isEmpty()&&direct==null?input.untilDate():first.toString());
                if(first.isAfter(last)||first.plusDays(30).isBefore(last)||last.isAfter(LocalDate.now(ZoneOffset.UTC))) throw ApiException.bad("采集窗口须为过去或当前日期内的 1–31 天");
                from=first.toString();to=last.toString();
            } catch(DateTimeException|NullPointerException e) {throw ApiException.bad("固定窗口日期须为 YYYY-MM-DD");}
        }
        String scope=registered?AuthService.hash("batch:"+input.sourceId()+":"+batch):scopeKey(issn,query,doi,input.fromPublicationYear(),input.toPublicationYear());
        if(input.openAlexFieldId()!=null) scope=Objects.requireNonNullElse(input.openAlexPartition(),OpenAlexClient.FieldPartition.ALL).scopeKey;
        String parent=blank(input.parentTaskId()),cursor="*";long backfillOffset=0;
        if(!parent.isEmpty()) {
            var old=db.one("SELECT * FROM crawl_task WHERE id=?",parent);
            if(!old.get("sourceId").equals(input.sourceId())||!Set.of("SUCCESS","STOPPED","FAILED").contains(old.get("state"))) throw ApiException.bad("前序任务须为同来源的已结束任务");
            if(backfill) {
                if(!mode.equals(old.get("mode"))||"SUCCESS".equals(old.get("state"))||!scope.equals(old.get("scopeKey"))||!issn.equals(old.get("issn"))||!query.equals(old.get("queryText"))
                    ||!from.equals(old.get("fromDate"))||!to.equals(old.get("untilDate"))) throw ApiException.bad("补采接续任务须保留未完成任务的来源范围及出版日期窗口");
                if(db.count("SELECT COUNT(*) FROM crawl_task WHERE parent_task_id=? AND mode='BACKFILL'",parent)>0)
                    throw ApiException.conflict("该断点已有补采接续任务，请查看该任务的进度");
                if(!Set.of("CURSOR_EXPIRED","BACKFILL_COUNT_MISMATCH").contains(str(old,"errorCode"))) {
                    cursor=str(old,"nextCursor");
                    backfillOffset=num(old,"backfillOffset")+num(old,"received");
                }
                if(cursor.isBlank()) throw ApiException.bad("补采前序任务缺少已提交断点");
            }
        }
        String id=Db.id();long now=Db.now();
        db.update("""
            INSERT INTO crawl_task(id,source_id,created_by,parent_task_id,scope_key,issn,query_text,doi,from_date,until_date,page_size,max_pages,mode,max_records,from_publication_year,to_publication_year,state,runnable,next_cursor,backfill_offset,source_config_version,created_at,updated_at,batch_id)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'PENDING',?,?,?,?,?,?,?)
            """,id,input.sourceId(),actor.id(),parent.isEmpty()?null:parent,scope,issn,query,doi,from,to,input.pageSize(),input.maxPages(),mode,maxRecords,input.fromPublicationYear(),input.toPublicationYear(),runnable,cursor,backfillOffset,source.get("configVersion"),now,now,registered?batch:null);
        if(direct!=null) {
            String directJson=json.writeValueAsString(direct),directKey=AuthService.hash("direct\n"+scope+"\n"+directJson);
            if(!parent.isEmpty()) {
                var old=db.one("SELECT scope_key,next_cursor,committed_pages FROM crawl_task WHERE id=?",parent);
                if(!directKey.equals(old.get("scopeKey"))) throw ApiException.bad("接续任务必须保留相同定向范围");
                if(num(old,"committedPages")>0&&!str(old,"nextCursor").isBlank()) cursor=str(old,"nextCursor");
            }
            db.update("UPDATE crawl_task SET direct_scope_json=?,scope_key=?,next_cursor=? WHERE id=?",directJson,directKey,cursor,id);
        }
        var result=taskSummary(id);event(result,"CREATE","PENDING",runnable?"服务器定时计划创建任务":"管理员创建任务，等待明确启动");
        return result;
    }
    CrossrefScope directScope(Map<String,Object> task) {String value=str(task,"directScopeJson");return value.isBlank()||value.equals("{}")?null:json.readValue(value,CrossrefScope.class);}
    public List<Map<String,Object>> sources() {var rows=db.rows("SELECT id,name,enabled,config_version,min_interval_ms,next_request_at,schedule_enabled,schedule_every_minutes,schedule_issn,schedule_query,schedule_page_size,schedule_max_pages,schedule_lookback_days,next_schedule_at FROM crawl_source ORDER BY id");rows.forEach(CrawlSourceCatalog::describe);return rows;}
    public Object checkpoints() {return db.rows("SELECT * FROM crawl_checkpoint ORDER BY source_id,scope_key");}
    public Object list(int page,int size) {
        if(page<0||size<1||size>100) throw ApiException.bad("页码或每页数量不合法");
        var tasks=db.rows(TASK_VIEW+" ORDER BY t.created_at DESC,t.id LIMIT ? OFFSET ?",size,(long)page*size);
        tasks.forEach(CrawlStore::describeField);return Map.of("items",tasks,"total",db.count("SELECT COUNT(*) FROM crawl_task"),"page",page,"size",size);
    }
    private static final String TASK_VIEW = """
        SELECT t.*,EXISTS(SELECT 1 FROM index_task_link l WHERE l.task_id=t.id) AS application_task
        FROM crawl_task t
        """;

    static String retryBlock(Map<String,Object> task) {
        if (!"FAILED".equals(task.get("state")) || flag(task,"stopRequested")) return "只能重试未放弃的失败任务";
        if ("BACKFILL".equals(task.get("mode")) && Set.of("CURSOR_EXPIRED","BACKFILL_COUNT_MISMATCH").contains(str(task,"errorCode")))
            return "来源断点失效或窗口总量已变化，请创建关联的新任务从窗口起点重新核对";
        if (num(task,"retryCount") >= 3 || Set.of("PAGE_LIMIT","LIMIT_REACHED","ACCESS_RESTRICTED","ACCESS_CHALLENGE",
                "ROBOTS_DENIED","NON_JSON","NON_HTML","INVALID_RESPONSE","DOCUMENT_CHANGED","RESPONSE_TOO_LARGE","TLS_VALIDATION_FAILED").contains(str(task,"errorCode")))
            return "预算耗尽或需要修正访问/范围条件，请创建关联的新任务";
        return "";
    }

    private static void describeField(Map<String,Object> task) {
        if ("FAILED".equals(task.get("state"))) task.put("retryBlock",retryBlock(task));
        var partition=OpenAlexClient.FieldPartition.forTask(task);
        if(partition!=null) {
            task.put("openAlexFieldId",17);
            if(partition!=OpenAlexClient.FieldPartition.ALL) task.put("openAlexPartition",partition.name());
        }
    }
    public Map<String,Object> taskSummary(String id) {
        var task=db.one(TASK_VIEW+" WHERE t.id=?",id);describeField(task);return task;
    }
    public Map<String,Object> detail(String id) {
        var task=taskSummary(id);
        task.put("logs",db.rows("SELECT * FROM crawl_task_log WHERE task_id=? ORDER BY sequence_no",id));
        task.put("pages",db.rows("SELECT task_id,page_no,attempt,http_status,response_checksum,exclusions_json,import_task_id,revision,received,accepted,excluded,created_at FROM crawl_page WHERE task_id=? ORDER BY page_no",id));return task;
    }
    public Object rawPage(String id,int page) {
        var result=db.one("SELECT * FROM crawl_page WHERE task_id=? AND page_no=?",id,page);
        var document=document(id);
        if(document!=null) {
            result.put("sliceMetadata",result.get("rawJson"));result.put("rawJson",document.get("rawBody"));
            for(String key:List.of("contentType","bodyEncoding","byteChecksum","recordCount","parserVersion","fetchedAt")) result.put(key,document.get(key));
        } else {result.put("contentType","application/json");result.put("bodyEncoding","utf-8");}
        return result;
    }
    public Map<String,Object> document(String taskId) {var rows=db.rows("SELECT * FROM crawl_document WHERE task_id=?",taskId);return rows.isEmpty()?null:rows.getFirst();}
    @Transactional
    public Object settings(String id,Settings input,AuthService.Actor actor) {
        actor.admin();var definition=CrawlSourceCatalog.source(id);var source=sourceLock(id);
        if(!definition.available()) throw ApiException.conflict(definition.deprecationReason());
        if(num(source,"configVersion")!=input.version()) throw ApiException.conflict("来源配置已变化，请刷新");
        String query=blank(input.scheduleQuery());
        if(input.scheduleEnabled()) {
            if(definition.isBatch()||!input.enabled()) throw ApiException.bad("定时计划须选择已启用的论文来源");
            if(definition.isCrossref()&&!blank(input.scheduleIssn()).matches("[0-9]{4}-[0-9]{3}[0-9Xx]")) throw ApiException.bad("Crossref 定时采集需要有效的期刊 ISSN");
            if(definition.isOpenAlex()) {
                if(!openAlexKeyConfigured) throw ApiException.conflict("启用 OpenAlex 定时计划前请配置服务器 API key");
                OpenAlexClient.validateScope(new Create(id,"",query,"",null,null,input.schedulePageSize(),input.scheduleMaxPages(),null,"BOUNDED",null,null,null));
            }
        }
        if(definition.isOpenAlex()&&input.scheduleQuery()==null&&!input.scheduleEnabled()) {
            // Older clients can change source settings but do not know about OpenAlex schedules.
            db.update("UPDATE crawl_source SET enabled=?,config_version=config_version+1,min_interval_ms=?,schedule_enabled=? WHERE id=?",
                input.enabled(),input.minIntervalMs(),input.enabled()&&flag(source,"scheduleEnabled"),id);
        } else {
            db.update("""
                UPDATE crawl_source SET enabled=?,config_version=config_version+1,min_interval_ms=?,schedule_enabled=?,schedule_every_minutes=?,schedule_issn=?,schedule_query=?,schedule_page_size=?,schedule_max_pages=?,schedule_lookback_days=?,next_schedule_at=?,schedule_user_id=? WHERE id=?
                """,input.enabled(),input.minIntervalMs(),input.scheduleEnabled(),input.scheduleEveryMinutes(),definition.isCrossref()?blank(input.scheduleIssn()).toUpperCase(Locale.ROOT):"",definition.isOpenAlex()?query:"",input.schedulePageSize(),input.scheduleMaxPages(),input.scheduleLookbackDays(),Db.now()+input.scheduleEveryMinutes()*60_000L,actor.id(),id);
        }
        if(!input.enabled()) db.update("UPDATE crawl_task SET stop_requested=TRUE,version=version+1 WHERE source_id=? AND state IN ('PENDING','RUNNING','RETRYING')",id);
        imports.audit(actor.id(),id,"CRAWL_SOURCE_CONFIG",null,null,json.writeValueAsString(Map.of("configVersion",input.version()+1,"settings",input)));return sources().stream().filter(s->s.get("id").equals(id)).findFirst().orElseThrow();
    }
    @Transactional
    public Object action(String id,Action input,AuthService.Actor actor) {
        actor.admin();
        if(db.count("SELECT COUNT(*) FROM index_task_link WHERE task_id=?",id)>0) throw ApiException.bad("关联补采任务请在对应申请的进度窗口中处理");
        return actionInternal(id,input,actor);
    }
    @Transactional
    public Object indexAction(String id,Action input,AuthService.Actor actor,String claimId) {
        actor.admin();
        if(db.count("SELECT COUNT(*) FROM index_task_link WHERE task_id=? AND claim_id=?",id,claimId)!=1) throw ApiException.forbidden();
        return actionInternal(id,input,actor);
    }
    private Object actionInternal(String id,Action input,AuthService.Actor actor) {
        actor.admin();var task=taskLock(id);String state=str(task,"state");
        if(num(task,"version")!=input.version()) throw ApiException.conflict("采集任务已变化，请刷新");
        var definition=CrawlSourceCatalog.source(str(task,"sourceId"));
        if(Set.of("START","RETRY").contains(input.action())&&!definition.available()) throw ApiException.conflict(definition.deprecationReason());
        switch(input.action()) {
            case "START" -> {
                if(!state.equals("PENDING")||flag(task,"stopRequested")) throw ApiException.conflict("只能启动未取消的等待任务");
                if(db.count("SELECT COUNT(*) FROM crawl_source WHERE id=? AND enabled=TRUE",task.get("sourceId"))!=1) throw ApiException.conflict("来源已停用");
                db.update("UPDATE crawl_task SET runnable=TRUE,version=version+1,updated_at=? WHERE id=?",Db.now(),id);event(task,"START","PENDING","管理员启动任务");
            }
            case "STOP" -> {
                if(Set.of("SUCCESS","STOPPED").contains(state)) throw ApiException.conflict("终态任务不可变更，请创建关联的新任务");
                db.update("UPDATE crawl_task SET stop_requested=TRUE,version=version+1,updated_at=? WHERE id=?",Db.now(),id);
                if(state.equals("RUNNING")) event(task,"STOP_REQUESTED",state,"等待执行器在安全边界确认停止");
                else {transition(task,"STOPPED","ADMIN_CANCELLED","管理员取消，保留已提交页面");db.update("UPDATE crawl_task SET error_code='ADMIN_CANCELLED',completed_at=? WHERE id=?",Db.now(),id);}
            }
            case "RETRY" -> {
                String blocked=retryBlock(task);
                if(!blocked.isEmpty()) throw ApiException.conflict(blocked);
                transition(task,"RETRYING","MANUAL_RETRY","管理员请求从已提交断点重试");
                db.update("UPDATE crawl_task SET retry_count=retry_count+1,runnable=TRUE,next_run_at=? WHERE id=?",Db.now(),id);
            }
            default -> throw ApiException.bad("不支持的采集操作");
        }
        return detail(id);
    }
    @Transactional
    public void scheduleDue() {
        long now=Db.now();
        for(var candidate:db.rows("SELECT id FROM crawl_source WHERE id IN ('crossref','openalex') AND enabled=TRUE AND schedule_enabled=TRUE AND next_schedule_at<=? ORDER BY id",now)) {
            var source=sourceLock(str(candidate,"id"));
            if(!flag(source,"enabled")||!flag(source,"scheduleEnabled")||num(source,"nextScheduleAt")>now) continue;
            var admins=db.rows("SELECT * FROM app_user WHERE id=? AND role='ADMIN'",source.get("scheduleUserId"));
            if(admins.isEmpty()) {db.update("UPDATE crawl_source SET schedule_enabled=FALSE,config_version=config_version+1 WHERE id=?",source.get("id"));continue;}
            if(db.count("SELECT COUNT(*) FROM crawl_task WHERE source_id=? AND mode<>'BACKFILL' AND (state IN ('RUNNING','RETRYING') OR (state='PENDING' AND runnable=TRUE))",source.get("id"))>0) {
                db.update("UPDATE crawl_source SET next_schedule_at=? WHERE id=?",now+60_000,source.get("id"));continue;
            }
            db.update("UPDATE crawl_source SET next_schedule_at=? WHERE id=?",now+num(source,"scheduleEveryMinutes")*60_000,source.get("id"));
            String id=str(source,"id");
            int size=(int)num(source,"schedulePageSize"),pages=(int)num(source,"scheduleMaxPages");
            Create task;
            if(id.equals("openalex")) {
                if(!openAlexKeyConfigured) continue;
                task=new Create(id,"",str(source,"scheduleQuery"),"",null,null,size,pages,null,"BOUNDED",null,null,null);
            } else {
                String issn=str(source,"scheduleIssn"),scope=scopeKey(issn,"","",null,null);
                LocalDate end=LocalDate.now(ZoneOffset.UTC).minusDays(1),start=end.minusDays(num(source,"scheduleLookbackDays")-1);
                var checkpoint=db.rows("SELECT successful_until FROM crawl_checkpoint WHERE source_id=? AND scope_key=?",id,scope);
                if(!checkpoint.isEmpty()) start=LocalDate.parse(str(checkpoint.getFirst(),"successfulUntil"));
                if(start.isAfter(end)) continue;
                if(start.plusDays(30).isBefore(end)) end=start.plusDays(30);
                task=new Create(id,issn,"","",start.toString(),end.toString(),size,pages,null,"INCREMENTAL",null,null,null);
            }
            var admin=admins.getFirst();
            createLocked(task,new AuthService.Actor(str(admin,"id"),str(admin,"username"),str(admin,"displayName"),"ADMIN"),source,true);
        }
    }
    @Transactional
    public Lease claimNext() {
        long now=Db.now();
        for(var candidate:db.rows("""
            SELECT t.id,t.source_id FROM crawl_task t JOIN crawl_source s ON s.id=t.source_id
            WHERE ((t.state IN ('PENDING','RETRYING') AND (t.runnable=TRUE OR t.stop_requested=TRUE) AND t.next_run_at<=?)
                OR (t.state='RUNNING' AND t.lease_until<=?)) AND (t.stop_requested=TRUE OR s.enabled=FALSE OR t.state='RUNNING'
                OR (s.next_request_at<=? AND (s.lease_until IS NULL OR s.lease_until<=?)))
            ORDER BY CASE WHEN t.state='RUNNING' THEN 0 WHEN t.mode='BACKFILL' THEN 2 ELSE 1 END,t.created_at,t.id LIMIT 20
            """,now,now,now,now)) {
            var source=sourceLock(str(candidate,"sourceId"));var task=taskLock(str(candidate,"id"));String state=str(task,"state");
            if(Set.of("SUCCESS","FAILED","STOPPED").contains(state)) continue;
            if(!CrawlSourceCatalog.source(str(source,"id")).available()) {stop(task,source,"SOURCE_DEPRECATED");continue;}
            if(state.equals("RUNNING")&&num(task,"leaseUntil")>now) continue;
            if(flag(task,"stopRequested")||!flag(source,"enabled")) {stop(task,source,"ADMIN_CANCELLED");continue;}
            if(state.equals("RUNNING")) {failLocked(task,source,new CrawlFailure("LEASE_EXPIRED","执行租约过期，旧执行器已失效",true));continue;}
            if(!flag(task,"runnable")||num(task,"nextRunAt")>now||num(source,"nextRequestAt")>now||num(source,"leaseUntil")>now) continue;
            if(num(task,"committedPages")>=num(task,"maxPages")) {failLocked(task,source,new CrawlFailure("PAGE_LIMIT","页预算已用尽，固定窗口尚未完整扫描；请创建更大预算的新任务",false));continue;}
            if(db.count("SELECT COUNT(*) FROM app_user WHERE id=? AND role='ADMIN'",task.get("createdBy"))!=1) {failLocked(task,source,new CrawlFailure("ADMIN_REVOKED","创建者已无采集管理权限",false));continue;}
            String token=Db.id();int attempt=(int)num(task,"attempt")+1;
            db.update("UPDATE crawl_source SET lease_token=?,lease_until=? WHERE id=?",token,now+LEASE_MS,source.get("id"));
            db.update("UPDATE crawl_task SET attempt=?,lease_token=?,lease_until=?,source_config_version=? WHERE id=?",attempt,token,now+LEASE_MS,source.get("configVersion"),task.get("id"));
            task.put("attempt",attempt);transition(task,"RUNNING","LEASE_ACQUIRED","执行尝试 "+attempt+" 获得来源租约");
            return new Lease(str(task,"id"),str(source,"id"),token,attempt,db.one("SELECT * FROM crawl_task WHERE id=?",task.get("id")));
        }
        return null;
    }
    private boolean valid(Lease lease,Map<String,Object> source,Map<String,Object> task) {
        return str(task,"state").equals("RUNNING")&&num(task,"attempt")==lease.attempt()&&lease.token().equals(task.get("leaseToken"))
            &&lease.token().equals(source.get("leaseToken"))&&num(task,"leaseUntil")>Db.now()&&num(source,"leaseUntil")>Db.now();
    }
    @Transactional
    public long reserveRequest(Lease lease) {
        var source=sourceLock(lease.sourceId());var task=taskLock(lease.id());
        if(!valid(lease,source,task)) throw new CrawlFailure("STALE_ATTEMPT","执行尝试已失效",false);
        if(!CrawlSourceCatalog.source(lease.sourceId()).available()) throw new CrawlFailure("SOURCE_DEPRECATED","来源已弃用，不能继续请求",false);
        if(flag(task,"stopRequested")||!flag(source,"enabled")) throw new CrawlFailure("STOP_REQUESTED","采集已请求停止",false);
        long start=Math.max(Db.now(),num(source,"nextRequestAt"));
        if(start+25_000>=num(task,"leaseUntil")) throw new CrawlFailure("SOURCE_WAIT","来源要求等待后再请求",true,start,false);
        db.update("UPDATE crawl_source SET next_request_at=? WHERE id=?",start+num(source,"minIntervalMs"),source.get("id"));return Math.max(0,start-Db.now());
    }
    @Transactional
    public void assertActive(Lease lease) {
        var source=sourceLock(lease.sourceId());var task=taskLock(lease.id());
        if(!valid(lease,source,task)) throw new CrawlFailure("STALE_ATTEMPT","执行尝试已失效",false);
        if(!CrawlSourceCatalog.source(lease.sourceId()).available()) throw new CrawlFailure("SOURCE_DEPRECATED","来源已弃用，不能继续执行",false);
        if(flag(task,"stopRequested")||!flag(source,"enabled")) throw new CrawlFailure("STOP_REQUESTED","采集已请求停止",false);
    }
    public Map<String,Object> cached(String url) {var rows=db.rows("SELECT * FROM crawl_http_cache WHERE url_hash=?",AuthService.hash(url));return rows.isEmpty()?null:rows.getFirst();}
    @Transactional
    public void cache(Lease lease,String url,CrossrefTransport.Response response,long expires) {
        var source=sourceLock(lease.sourceId());var task=taskLock(lease.id());if(!valid(lease,source,task)||flag(task,"stopRequested")||!CrawlSourceCatalog.source(lease.sourceId()).available()) return;
        writeCache(url,response,expires);
    }
    private void writeCache(String url,CrossrefTransport.Response response,long expires) {
        String key=AuthService.hash(url);db.update("DELETE FROM crawl_http_cache WHERE url_hash=?",key);
        String control=response.header("Cache-Control").toLowerCase(Locale.ROOT);
        if(control.contains("no-store")) return;
        String etag=response.header("ETag"),modified=response.header("Last-Modified");
        if(etag.length()>1000) etag="";if(modified.length()>200) modified="";
        if(!url.endsWith("/robots.txt")&&etag.isEmpty()&&modified.isEmpty()) return;
        if(control.contains("no-cache")) expires=0;
        var age=java.util.regex.Pattern.compile("(?:^|,)\\s*max-age\\s*=\\s*\"?([0-9]+)").matcher(control);
        if(age.find()) {
            try {expires=Math.min(expires,Db.now()+Math.min(86_400,Long.parseLong(age.group(1)))*1000);}
            catch(NumberFormatException ignored) {expires=0;}
        }
        if(db.count("SELECT COUNT(*) FROM crawl_http_cache")>=64) db.update("DELETE FROM crawl_http_cache WHERE url_hash IN (SELECT url_hash FROM crawl_http_cache ORDER BY stored_at LIMIT 1)");
        db.update("INSERT INTO crawl_http_cache VALUES(?,?,?,?,?,?,?)",key,url,response.body(),etag,modified,expires,Db.now());
    }
    @Transactional
    public String acquireProbe() {
        var source=sourceLock("crossref");
        if(!flag(source,"enabled")) throw new CrawlFailure("SOURCE_DISABLED","Crossref来源已停用，预检查暂不可用",false);
        if(num(source,"leaseUntil")>Db.now()) throw new CrawlFailure("SOURCE_BUSY","来源正在执行其他任务，保留申请供人工审核",true);
        String token=Db.id();db.update("UPDATE crawl_source SET lease_token=?,lease_until=? WHERE id='crossref'",token,Db.now()+30_000);return token;
    }
    private Map<String,Object> probeLock(String token) {
        var source=sourceLock("crossref");
        if(!token.equals(source.get("leaseToken"))||num(source,"leaseUntil")<=Db.now()||!flag(source,"enabled")) throw new CrawlFailure("SOURCE_BUSY","预检查来源占用已失效",true);
        return source;
    }
    @Transactional
    public long reserveProbeRequest(String token) {
        var source=probeLock(token);long now=Db.now(),start=Math.max(now,num(source,"nextRequestAt"));
        if(start-now>2000) throw new CrawlFailure("SOURCE_WAIT","来源要求等待，外部预检查暂不可用",true);
        db.update("UPDATE crawl_source SET next_request_at=? WHERE id='crossref'",start+num(source,"minIntervalMs"));return start-now;
    }
    @Transactional
    public void cacheProbe(String token,String url,CrossrefTransport.Response response,long expires) {probeLock(token);writeCache(url,response,expires);}
    @Transactional
    public void probeRate(String token,long until) {
        var source=probeLock(token);db.update("UPDATE crawl_source SET next_request_at=? WHERE id='crossref'",Math.max(num(source,"nextRequestAt"),until));
    }
    @Transactional
    public void releaseProbe(String token) {
        var source=sourceLock("crossref");
        if(token.equals(source.get("leaseToken"))) db.update("UPDATE crawl_source SET lease_token=NULL,lease_until=NULL WHERE id='crossref'");
    }
    @Transactional
    public void advertisedRate(Lease lease,long interval) {
        var source=sourceLock(lease.sourceId());var task=taskLock(lease.id());if(!valid(lease,source,task)||!CrawlSourceCatalog.source(lease.sourceId()).available()) return;
        db.update("UPDATE crawl_source SET next_request_at=? WHERE id=?",Math.max(num(source,"nextRequestAt"),Db.now()+Math.max(0,interval)),source.get("id"));
    }
    @Transactional
    public boolean commit(Lease lease,CrawlPage page) {
        var source=sourceLock(lease.sourceId());var task=taskLock(lease.id());
        if(!valid(lease,source,task)) return false;
        if(!CrawlSourceCatalog.source(lease.sourceId()).available()) {stop(task,source,"SOURCE_DEPRECATED");return false;}
        if(flag(task,"stopRequested")||!flag(source,"enabled")) {stop(task,source,"ADMIN_CANCELLED");return false;}
        var user=db.one("SELECT * FROM app_user WHERE id=?",task.get("createdBy"));
        if(!str(user,"role").equals("ADMIN")) {failLocked(task,source,new CrawlFailure("ADMIN_REVOKED","创建者已无采集管理权限",false));return false;}
        int number=(int)num(task,"committedPages")+1;Map<String,Object> imported=Map.of();
        var definition=CrawlSourceCatalog.source(lease.sourceId());
        if(page.received()!=page.works().size()+page.exclusions().size()||page.received()<0||num(task,"received")+page.received()>num(task,"maxRecords")) throw ApiException.bad("采集页计数或预算不一致");
        if(page.works().stream().anyMatch(w->!w.type().equals(definition.outcomeType())||w.simulated())) throw ApiException.bad("来源适配结果类型与登记不一致");
        String pageRaw=page.raw();
        if(definition.isBatch()) {
            var document=page.document();if(document==null) throw ApiException.bad("公告提交必须包含可追溯快照");
            var previous=document(lease.id());
            if(previous==null) db.update("INSERT INTO crawl_document VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",lease.id(),document.url(),document.raw(),document.contentType(),document.bodyEncoding(),AuthService.hash(document.raw()),document.byteChecksum(),document.status(),document.etag().length()<=1000?document.etag():null,document.lastModified().length()<=200?document.lastModified():null,document.recordCount(),document.parserVersion(),document.fetchedAt());
            else if(!str(previous,"responseChecksum").equals(AuthService.hash(document.raw()))) throw new CrawlFailure("DOCUMENT_CHANGED","同一任务不能混用不同版本的公告原文，请创建新任务",false);
            pageRaw=json.writeValueAsString(Map.of("documentTaskId",lease.id(),"batchId",str(task,"batchId"),"offset",num(task,"received"),"count",page.received(),"documentChecksum",AuthService.hash(document.raw())));
        }
        if(!page.works().isEmpty()) {
            var batch=new ImportService.Batch("crawl:"+lease.id()+":"+number,definition.sourceName(),page.works());
            var actor=new AuthService.Actor(str(user,"id"),str(user,"username"),str(user,"displayName"),"ADMIN");
            imported=definition.isCrossref()?imports.ingestTrustedCrossref(batch,actor):imports.ingest(batch,actor);
        }
        db.update("""
            INSERT INTO crawl_page(task_id,page_no,attempt,request_url,raw_json,response_checksum,http_status,etag,last_modified,exclusions_json,import_task_id,revision,received,accepted,excluded,created_at)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
            """,lease.id(),number,lease.attempt(),page.url(),pageRaw,AuthService.hash(page.raw()),page.status(),page.etag().length()<=1000?page.etag():null,page.lastModified().length()<=200?page.lastModified():null,json.writeValueAsString(page.exclusions()),imported.get("id"),imported.get("revision"),page.received(),page.works().size(),page.exclusions().size(),Db.now());
        db.update("""
            UPDATE crawl_task SET next_cursor=?,committed_pages=committed_pages+1,received=received+?,inserted=inserted+?,updated=updated+?,unchanged=unchanged+?,excluded=excluded+?,invalid_excluded=invalid_excluded+?,conflicts=conflicts+?,publication_revision=COALESCE(?,publication_revision),error_code='',error_message='' WHERE id=?
            """,page.nextCursor(),page.received(),num(imported,"inserted"),num(imported,"updated"),num(imported,"unchanged"),page.exclusions().size(),page.exclusions().stream().filter(e->{String reason=Objects.toString(e.get("reason"),"");return !reason.startsWith("DIRECT_SCOPE_MISMATCH")&&!reason.startsWith("UNSUPPORTED_GENRE")&&!reason.equals("NON_RESEARCH_FRONT_MATTER");}).count(),num(imported,"conflicts"),imported.get("revision"),lease.id());
        boolean limited=num(task,"received")+page.received()>=num(task,"maxRecords")||number>=num(task,"maxPages");
        if(page.finished()||limited&&str(task,"mode").equals("BOUNDED")) {
            String completion=page.finished()?"SOURCE_EXHAUSTED":"LIMIT_REACHED";
            transition(task,"SUCCESS",completion,page.finished()?"固定范围已耗尽，页面及处理结果已可靠提交":"已达到管理员设置的限量预算，限量采集完成；不推进同步水位");
            if(definition.isCrossref()&&str(task,"mode").equals("INCREMENTAL")&&str(task,"doi").isEmpty()) advanceCheckpoint(task);
            db.update("UPDATE crawl_task SET completed_at=?,completion_reason=? WHERE id=?",Db.now(),completion,lease.id());
        } else if(limited) {
            failLocked(task,source,new CrawlFailure("LIMIT_REACHED","预算已用尽，固定窗口尚未完整扫描，已保留已提交页面和断点",false));return true;
        } else transition(task,"PENDING","PAGE_COMMITTED","已提交第 "+number+" 页，等待下一页");
        release(task,source);return true;
    }
    private void advanceCheckpoint(Map<String,Object> task) {
        var previous=db.rows("SELECT * FROM crawl_checkpoint WHERE source_id=? AND scope_key=? FOR UPDATE",task.get("sourceId"),task.get("scopeKey"));
        if(previous.isEmpty()) db.update("INSERT INTO crawl_checkpoint VALUES(?,?,?,?,?,?,?)",task.get("sourceId"),task.get("scopeKey"),task.get("issn"),task.get("queryText"),task.get("untilDate"),task.get("id"),Db.now());
        else if(str(task,"fromDate").compareTo(str(previous.getFirst(),"successfulUntil"))<=0&&str(task,"untilDate").compareTo(str(previous.getFirst(),"successfulUntil"))>0)
            db.update("UPDATE crawl_checkpoint SET successful_until=?,task_id=?,updated_at=? WHERE source_id=? AND scope_key=?",task.get("untilDate"),task.get("id"),Db.now(),task.get("sourceId"),task.get("scopeKey"));
    }
    @Transactional
    public void fail(Lease lease,CrawlFailure failure) {
        var source=sourceLock(lease.sourceId());var task=taskLock(lease.id());if(!valid(lease,source,task)) return;
        if(!CrawlSourceCatalog.source(lease.sourceId()).available()) {stop(task,source,"SOURCE_DEPRECATED");return;}
        if(flag(task,"stopRequested")||!flag(source,"enabled")||failure.code.equals("STOP_REQUESTED")) {stop(task,source,"ADMIN_CANCELLED");return;}
        failLocked(task,source,failure);
    }
    private void failLocked(Map<String,Object> task,Map<String,Object> source,CrawlFailure failure) {
        boolean currentPolicyAttempt=str(task,"state").equals("RUNNING")&&task.get("leaseToken")!=null
            &&task.get("leaseToken").equals(source.get("leaseToken"))&&num(task,"leaseUntil")>Db.now()
            &&num(source,"leaseUntil")>Db.now()&&num(task,"sourceConfigVersion")==num(source,"configVersion");
        transition(task,"FAILED",failure.code,failure.getMessage());
        if(currentPolicyAttempt&&flag(source,"scheduleEnabled")&&Set.of("ACCESS_RESTRICTED","ROBOTS_DENIED","ACCESS_CHALLENGE").contains(failure.code)) {
            db.update("UPDATE crawl_source SET schedule_enabled=FALSE,config_version=config_version+1 WHERE id=? AND config_version=?",source.get("id"),source.get("configVersion"));
            event(task,"SOURCE_SCHEDULE_PAUSED","FAILED","来源访问条件异常，已暂停定时计划；人工复核后在来源设置中重新启用");
            imports.audit(str(task,"createdBy"),str(source,"id"),"CRAWL_SOURCE_PAUSED",null,null,
                json.writeValueAsString(Map.of("configVersion",num(source,"configVersion")+1,"taskId",task.get("id"),"reason",failure.code,"scheduleEnabled",false)));
        }
        db.update("UPDATE crawl_task SET error_code=?,error_message=? WHERE id=?",failure.code,failure.getMessage(),task.get("id"));
        if(failure.retryAt>0) db.update("UPDATE crawl_source SET next_request_at=? WHERE id=?",Math.max(failure.retryAt,num(source,"nextRequestAt")),source.get("id"));
        if(failure.retryable&&num(task,"retryCount")<3&&!flag(task,"stopRequested")) {
            long backoff=Math.min(60_000,2000L<<num(task,"retryCount"))+java.util.concurrent.ThreadLocalRandom.current().nextLong(500);
            transition(task,"RETRYING","RETRY_SCHEDULED","有限退避后重试；分页断点与成功水位保持独立");
            db.update("UPDATE crawl_task SET retry_count=retry_count+1,next_run_at=?,next_cursor=CASE WHEN ? THEN '*' ELSE next_cursor END WHERE id=?",Math.max(Db.now()+backoff,failure.retryAt),failure.resetCursor,task.get("id"));
        } else if(failure.retryable) {event(task,"RETRY_EXHAUSTED","FAILED","重试预算耗尽，保留失败终态");db.update("UPDATE crawl_task SET error_code='RETRY_EXHAUSTED' WHERE id=?",task.get("id"));}
        release(task,source);
    }
    private void stop(Map<String,Object> task,Map<String,Object> source,String reason) {
        transition(task,"STOPPED",reason,"执行器已在安全边界停止，已提交数据保留，成功水位不变");
        if(reason.equals("SOURCE_DEPRECATED")) db.update("UPDATE crawl_task SET runnable=FALSE,stop_requested=TRUE,completion_reason=?,error_message=? WHERE id=?",reason,CrawlSourceCatalog.source(str(source,"id")).deprecationReason(),task.get("id"));
        db.update("UPDATE crawl_task SET completed_at=?,error_code=? WHERE id=?",Db.now(),reason,task.get("id"));release(task,source);
    }
    private void release(Map<String,Object> task,Map<String,Object> source) {
        db.update("UPDATE crawl_source SET lease_token=NULL,lease_until=NULL WHERE id=? AND lease_token=?",source.get("id"),task.get("leaseToken"));
        db.update("UPDATE crawl_task SET lease_token=NULL,lease_until=NULL WHERE id=?",task.get("id"));
    }
}
