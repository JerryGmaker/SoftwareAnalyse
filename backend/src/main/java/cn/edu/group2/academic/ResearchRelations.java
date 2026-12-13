package cn.edu.group2.academic;

import jakarta.validation.constraints.*;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
public class ResearchRelations {
    static final Set<String> RESOURCES = Set.of("CODE","DATASET","MODEL","SOFTWARE","PROTOCOL","SUPPLEMENT");
    static final Set<String> VERSIONS = Set.of("PREPRINT","MANUSCRIPT","PUBLISHED","CORRECTION","RETRACTION");
    static final Set<String> LINKS = Set.of("FUNDS","PRODUCES","SUPPORTS","RELATED");
    private final Db db;
    private final WorkIdentity identities;
    private final CatalogReleaseService releases;
    private final InstitutionDirectoryService institutions;
    private final ImportService log;
    private final WorkspaceEvents events;

    ResearchRelations(Db db, WorkIdentity identities, CatalogReleaseService releases,
                      InstitutionDirectoryService institutions, ImportService log, WorkspaceEvents events) {
        this.db=db; this.identities=identities; this.releases=releases;
        this.institutions=institutions; this.log=log; this.events=events;
    }

    public record Proposal(@NotBlank @Size(max=36) String workId, @NotNull @Min(0) Long revision,
        @NotBlank @Size(max=30) String kind, @Size(max=36) String targetId, @Size(max=80) String institutionId,
        @NotBlank @Size(max=300) String label, @Size(max=2048) String resourceUrl,
        @Size(max=120) String versionLabel, @Size(max=200) String licenseText, @Size(max=20) String accessState,
        @Size(max=10) String versionDate, @NotBlank @Size(max=2048) String evidenceUrl,
        @NotBlank @Size(max=1500) String evidence) {}
    public record Review(@NotBlank @Size(max=36) String id, @NotNull @Min(1) Integer version,
        @NotBlank String action, @NotBlank @Size(max=1500) String reason, @NotBlank @Size(max=2048) String evidenceUrl) {}

    static String text(Object value) {return Objects.toString(value,"").strip();}
    static long num(Map<String,Object> row,String key) {return ((Number)row.get(key)).longValue();}
    static String marks(int n) {return String.join(",", Collections.nCopies(n,"?"));}
    private long lockCatalog() {return db.count("SELECT revision FROM catalog_release WHERE id=1 FOR UPDATE");}

    Map<String,Object> visible(String id,long revision) {
        var rows=db.rows("""
            SELECT id,title,type,year,doi,venue,revision AS content_revision,lifecycle_state,simulated
            FROM work_revision WHERE id=? AND revision<=? AND (valid_to IS NULL OR valid_to>?) AND lifecycle_state<>'DELETED'
            """,identities.resolve(id,revision),revision,revision);
        return rows.isEmpty()?null:rows.getFirst();
    }

    private Map<String,Object> active(String id,long revision) {
        identities.requireCanonical(id);
        var row=visible(id,revision);
        if(row==null) throw ApiException.notFound();
        return row;
    }

    private static void checkRelation(String kind,String from,String to) {
        boolean ok=switch(kind) {
            case "FUNDS" -> from.equals("PROJECT") && to.equals("PAPER");
            case "PRODUCES" -> from.equals("PROJECT") && Set.of("PAPER","PATENT").contains(to);
            case "SUPPORTS" -> !from.equals("AWARD") && to.equals("AWARD");
            case "RELATED" -> true;
            default -> VERSIONS.contains(kind) && from.equals("PAPER") && to.equals("PAPER");
        };
        if(!ok) throw ApiException.bad("关联方向与两端成果类型不符");
    }

    private static String identity(String kind,String work,String target,String unit,String url,String version) {
        return AuthService.hash(String.join("\n",kind,work,target,unit,LINKS.contains(kind)||"INSTITUTION".equals(kind)?"":url,
            RESOURCES.contains(kind)||VERSIONS.contains(kind)?version:""));
    }

    @Transactional
    public Object propose(Proposal p, AuthService.Actor actor) {
        long v=lockCatalog();
        if(v!=p.revision) throw ApiException.conflict("请在最新目录核对成果后提交");
        var work=active(p.workId,v);
        String kind=p.kind,target=text(p.targetId),unit=text(p.institutionId),url=text(p.resourceUrl);
        String version=text(p.versionLabel),license=text(p.licenseText),access=text(p.accessState),date=text(p.versionDate);
        GovernanceService.validUrl(p.evidenceUrl);
        if(!url.isEmpty()) GovernanceService.validUrl(url);
        if(!target.isEmpty()) {
            if(target.equals(p.workId)) throw ApiException.bad("起点和终点不能相同");
            var other=active(target,v);
            if(!work.get("simulated").equals(other.get("simulated"))) throw ApiException.bad("不能跨数据集关联");
            checkRelation(kind,text(work.get("type")),text(other.get("type")));
        }
        if(!unit.isEmpty() && !"INSTITUTION".equals(kind)) throw ApiException.bad("机构参数仅用于机构认领");
        if(RESOURCES.contains(kind)) {
            if(url.isBlank() || version.isBlank() || license.isBlank() ||
                !Set.of("OPEN","RESTRICTED","OFFLINE","UNKNOWN").contains(access)) throw ApiException.bad("请填写资源地址、许可、版本和访问状态");
        } else if(VERSIONS.contains(kind)) {
            if(!"PAPER".equals(work.get("type")) || url.isEmpty() && target.isEmpty() || version.isBlank())
                throw ApiException.bad("论文版本需要版本号以及本地论文或来源链接");
            if(kind.equals("RETRACTION") && !"RETRACTED".equals(work.get("lifecycleState")))
                throw ApiException.bad("先由管理员核验撤稿状态，再关联公开的撤稿通知");
            try {LocalDate.parse(date);} catch(DateTimeParseException e) {throw ApiException.bad("请提供准确的版本日期");}
        } else if(LINKS.contains(kind)) {
            if(target.isBlank()) throw ApiException.bad("请选择关联成果");
        } else if("INSTITUTION".equals(kind)) {
            if(unit.isBlank()||Boolean.TRUE.equals(work.get("simulated"))) throw ApiException.bad("机构只可认领真实成果");
            institutions.requireSelectable(unit);
        } else throw ApiException.bad("不支持该类关联");
        // Ignore irrelevant form fields, including any stray external link in a claim.
        if(!RESOURCES.contains(kind)) { license="";access=""; }
        if(!VERSIONS.contains(kind)) date="";
        if(LINKS.contains(kind)||"INSTITUTION".equals(kind)) { url="";version=""; }
        String fingerprint=identity(kind,p.workId,target,unit,url,version);
        if(db.count("SELECT COUNT(*) FROM research_record WHERE active_key=?",fingerprint)>0)
            throw ApiException.conflict("同一关联已提交或核验");
        String id=Db.id();
        db.update("""
            INSERT INTO research_record(id,work_id,target_id,institution_id,kind,label,resource_url,version_label,
                license_text,access_state,version_date,evidence_url,evidence,applicant_id,submitted_revision,state,version,active_key,updated_at)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'PENDING',1,?,?)
            """,id,p.workId,target.isEmpty()?null:target,unit.isEmpty()?null:unit,kind,p.label.strip(),url,version,
            license,access,date,p.evidenceUrl,p.evidence.strip(),actor.id(),v,fingerprint,Db.now());
        event(id,1,actor,"SUBMIT",null,"PENDING",p.evidence,p.evidenceUrl,v);
        return Map.of("id",id,"state","PENDING","version",1);
    }

    private void event(String id,int version,AuthService.Actor actor,String action,String before,String after,String reason,String url,long v) {
        db.update("INSERT INTO research_record_event VALUES(?,?,?,?,?,?,?,?)",id,version,actor.id(),action,reason,url,v,Db.now());
        log.audit(actor.id(),id,"RESEARCH_"+action,before,after,reason);
    }

    private boolean reviewer(AuthService.Actor actor,Map<String,Object> row) {
        return actor.role().equals("ADMIN") || ("INSTITUTION".equals(row.get("kind")) &&
            db.count("SELECT COUNT(*) FROM research_steward WHERE institution_id=? AND user_id=? AND enabled=TRUE",
                row.get("institutionId"),actor.id())>0);
    }

    @Transactional
    public Object review(Review decision,AuthService.Actor actor) {
        long v=lockCatalog();
        var row=db.one("SELECT * FROM research_record WHERE id=? FOR UPDATE",decision.id);
        boolean applicant=actor.id().equals(row.get("applicantId"));
        boolean amend=Set.of("RESUBMIT","APPEAL").contains(decision.action);
        if(amend?!applicant:applicant||!reviewer(actor,row)) throw ApiException.forbidden();
        if(num(row,"version")!=decision.version) throw ApiException.conflict("记录已更新，请刷新审核列表");
        GovernanceService.validUrl(decision.evidenceUrl);
        String before=text(row.get("state"));
        String after=switch(before+"/"+decision.action) {
            case "PENDING/APPROVE" -> "APPROVED";
            case "PENDING/REJECT" -> "REJECTED";
            case "PENDING/REQUEST_INFO" -> "NEEDS_INFO";
            case "NEEDS_INFO/RESUBMIT","REJECTED/APPEAL" -> "PENDING";
            case "APPROVED/REVOKE" -> "REVOKED";
            default -> throw ApiException.conflict("该状态不支持此操作");
        };
        boolean publish=after.equals("APPROVED"), revoke=after.equals("REVOKED");
        long next=publish||revoke?v+1:v;
        if(publish||amend) {
            for(String key:List.of("workId","targetId")) if(row.get(key)!=null) {
                var work=active(text(row.get(key)),v);
                if(publish && num(work,"contentRevision")>num(row,"submittedRevision"))
                    throw ApiException.conflict("题录已修订，请先要求申请人补件");
            }
            if(row.get("institutionId")!=null) institutions.requireSelectable(text(row.get("institutionId")));
        }
        String fingerprint=identity(text(row.get("kind")),text(row.get("workId")),text(row.get("targetId")),
            text(row.get("institutionId")),text(row.get("resourceUrl")),text(row.get("versionLabel")));
        if(amend && db.count("SELECT COUNT(*) FROM research_record WHERE active_key=? AND id<>?",fingerprint,decision.id)>0)
            throw ApiException.conflict("已有其他申请覆盖这一关联");
        db.update("""
            UPDATE research_record SET state=?,version=version+1,updated_at=?,active_key=?,published_revision=?,
              withdrawn_revision=?,verified_at=?,submitted_revision=? WHERE id=?
            """,after,Db.now(),revoke||after.equals("REJECTED")?null:fingerprint,publish?next:row.get("publishedRevision"),
            revoke?next:null,publish?Db.now():row.get("verifiedAt"),amend?v:row.get("submittedRevision"),decision.id);
        event(decision.id,decision.version+1,actor,decision.action,before,after,decision.reason,decision.evidenceUrl,next);
        if(publish||revoke) releases.publish(next);
        if(publish||revoke) {
            for(String field:List.of("workId","targetId")){
                if(!(row.get(field) instanceof String workId))continue;
                String dataset=db.count("SELECT COUNT(*) FROM work WHERE id=? AND simulated",workId)==1?"demo":"real";
                String change=revoke?"关联已撤销":"OFFLINE".equals(row.get("accessState"))?"关联资源已下线":"关联有更新";
                for(var sub:db.rows("""
                    SELECT user_id,name FROM desk_subscription
                    WHERE paused=FALSE AND mode='LATEST' AND query_string=? ORDER BY user_id,id
                    ""","trackedWork="+workId+"&dataset="+dataset)){
                    events.publish(text(sub.get("userId")),"SUBSCRIPTION",workId,"relation-"+next,
                        "追踪成果的"+change+" · R"+next,"relations.html?dataset="+dataset+"&id="+workId,text(sub.get("name")));
                }
            }
        }
        if(!applicant) events.publish(text(row.get("applicantId")),"REVIEW",decision.id,Integer.toString(decision.version+1),
            "成果关联审核进度已更新","relations.html?view=desk");
        return Map.of("id",decision.id,"state",after,"version",decision.version+1,"revision",next);
    }

    @Transactional(readOnly=true)
    public Object desk(AuthService.Actor actor, String state,int page) {
        if(page<0||page>10000) throw ApiException.bad("页码无效");
        var rows=db.rows("""
            SELECT r.*,w.title,w.simulated,t.title AS target_title,i.name AS institution_name
            FROM research_record r JOIN work w ON w.id=r.work_id
            LEFT JOIN work t ON t.id=r.target_id LEFT JOIN institution i ON i.id=r.institution_id
            WHERE (r.applicant_id=? OR ?='ADMIN' OR (r.kind='INSTITUTION' AND EXISTS(
              SELECT 1 FROM research_steward s WHERE s.user_id=? AND s.enabled=TRUE AND s.institution_id=r.institution_id)))
            AND (?='' OR r.state=?) ORDER BY r.updated_at DESC,r.id LIMIT 26 OFFSET ?
            """,actor.id(),actor.role(),actor.id(),state,state,page*25);
        boolean more=rows.size()>25;
        if(more) rows.removeLast();
        for(var row:rows) {
            row.put("mine",actor.id().equals(row.remove("applicantId")));
            row.remove("activeKey");
            row.put("history",db.rows("""
                SELECT e.version,e.action,e.reason,e.evidence_url,e.revision,e.created_at,u.display_name AS actor
                FROM research_record_event e JOIN app_user u ON u.id=e.actor_id WHERE e.record_id=? ORDER BY e.version
                """,row.get("id")));
        }
        return Map.of("items",rows,"more",more,"admin",actor.role().equals("ADMIN"),"revision",releases.resolve(null));
    }

    // Include predecessors of a merge only if that merge already existed in the requested catalog.
    Set<String> predecessors(String id,long revision) {
        Set<String> all=new LinkedHashSet<>(List.of(id)), wave=Set.of(id);
        while(!wave.isEmpty()) {
            var args=new ArrayList<Object>(wave);args.add(revision);
            var rows=db.rows("SELECT source_id FROM work_merge WHERE target_id IN ("+marks(wave.size())+") AND revision<=?",args.toArray());
            wave=new HashSet<>();
            for(var row:rows) if(all.add(text(row.get("sourceId")))) wave.add(text(row.get("sourceId")));
        }
        return all;
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Object notices(String id,String dataset,Long requested) {
        long v=releases.resolve(requested);
        var work=visible(id,v);
        if(work==null||!("PAPER".equals(work.get("type")))||
            !(Boolean.TRUE.equals(work.get("simulated"))?"demo":"real").equals(dataset)) throw ApiException.notFound();
        String from=text(work.get("id"));
        // Only evidence intentionally submitted for public display. No internal lifecycle notes.
        var published=approved(from,v).stream().filter(r->from.equals(r.get("workId"))&&
            ("CORRECTION".equals(r.get("kind"))||"RETRACTION".equals(r.get("kind")))).toList();
        return Map.of("revision",v,"items",published);
    }

    List<Map<String,Object>> approved(String id,long v) {
        var ids=predecessors(id,v);
        var args=new ArrayList<Object>(ids);
        args.addAll(ids);args.add(v);args.add(v);
        var rows=db.rows("""
            SELECT id,work_id,target_id,institution_id,kind,label,resource_url,version_label,license_text,
                access_state,version_date,evidence_url,evidence,published_revision,verified_at
            FROM research_record WHERE (work_id IN (%s) OR target_id IN (%s)) AND published_revision<=?
            AND (withdrawn_revision IS NULL OR withdrawn_revision>?) ORDER BY published_revision DESC,id
            """.formatted(marks(ids.size()),marks(ids.size())),args.toArray());
        var unique=new LinkedHashMap<String,Map<String,Object>>();
        for(var row:rows) {
            String from=identities.resolve(text(row.get("workId")),v);
            String to=row.get("targetId")==null?"":identities.resolve(text(row.get("targetId")),v);
            if(from.equals(to)) continue;
            row.put("workId",from);
            if(!to.isEmpty()) {
                row.put("targetId",to);
                var other=visible(from.equals(id)?to:from,v);
                if(other==null) continue;
                row.put("other",other);
            }
            String unit=text(row.get("institutionId"));
            if(!unit.isEmpty()) {
                unit=institutions.canonical(unit,v);
                row.put("institutionId",unit);
                row.put("institutionName",institutions.profile(unit,v).get("name"));
            }
            unique.putIfAbsent(identity(text(row.get("kind")),from,to,unit,text(row.get("resourceUrl")),text(row.get("versionLabel"))),row);
        }
        return List.copyOf(unique.values());
    }
}
