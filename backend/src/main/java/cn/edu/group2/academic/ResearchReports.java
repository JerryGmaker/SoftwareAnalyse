package cn.edu.group2.academic;

import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.util.*;
import tools.jackson.databind.ObjectMapper;
import static cn.edu.group2.academic.ResearchRelations.*;

@Service
public class ResearchReports {
    private static final int LIMIT=1500;
    private final Db db;
    private final CatalogService catalog;
    private final CatalogReleaseService releases;
    private final InstitutionDirectoryService institutions;
    private final ResearchRelations relations;
    private final ImportService log;
    private final ObjectMapper json;

    ResearchReports(Db db,CatalogService catalog,CatalogReleaseService releases,InstitutionDirectoryService institutions,
                    ResearchRelations relations,ImportService log,ObjectMapper json) {
        this.db=db;this.catalog=catalog;this.releases=releases;this.institutions=institutions;
        this.relations=relations;this.log=log;this.json=json;
    }

    public record Unit(@NotBlank @Size(max=80) String id,@Size(max=80) String parent,@NotBlank String kind,
                       @NotNull @Min(0) Long revision,@NotBlank @Size(max=2048) String evidenceUrl) {}
    public record Grant(@NotBlank @Size(max=80) String institution,@NotBlank @Size(max=80) String username,
                        @NotNull @Min(0) Integer version,@NotNull Boolean enabled,@NotBlank @Size(max=1000) String reason) {}

    private List<Map<String,Object>> tree(long v) {
        String id=InstitutionSql.canonical("u.institution_id",v);
        return db.rows("SELECT "+id+" AS id,"+InstitutionSql.name(id,v)+" AS name,"+
            InstitutionSql.canonical("u.parent_id",v)+" AS parent_id,u.unit_kind,u.revision,u.evidence_url "+
            "FROM research_unit u WHERE u.revision<=? AND (u.valid_to IS NULL OR u.valid_to>?) ORDER BY u.revision DESC",v,v);
    }
    private static Set<String> branch(String parent,List<Map<String,Object>> tree) {
        var ids=new LinkedHashSet<String>();ids.add(parent);
        boolean changed;
        do {
            changed=false;
            for(var row:tree) if(ids.contains(text(row.get("parentId")))) changed|=ids.add(text(row.get("id")));
        } while(changed);
        return ids;
    }

    @Transactional
    public Object save(Unit unit,AuthService.Actor actor) {
        actor.admin();
        long v=db.count("SELECT revision FROM catalog_release WHERE id=1 FOR UPDATE");
        if(v!=unit.revision) throw ApiException.conflict("目录已更新，请刷新组织结构");
        String parent=text(unit.parent);
        if(!Set.of("SCHOOL","COLLEGE","LAB").contains(unit.kind) || "SCHOOL".equals(unit.kind)!=parent.isBlank())
            throw ApiException.bad("学校没有上级，学院和实验室须选择上级");
        GovernanceService.validUrl(unit.evidenceUrl);
        institutions.requireSelectable(unit.id);
        var tree=tree(v);
        if(!parent.isBlank()) {
            institutions.requireSelectable(parent);
            if(branch(unit.id,tree).contains(parent)) throw ApiException.bad("机构层级不得形成环路");
            var higher=tree.stream().filter(row->parent.equals(row.get("id"))).findFirst()
                .orElseThrow(()->ApiException.bad("请先登记上级机构的层级"));
            if("LAB".equals(higher.get("unitKind")) || "COLLEGE".equals(unit.kind)&&!"SCHOOL".equals(higher.get("unitKind")))
                throw ApiException.bad("上级类型不匹配");
        }
        for(var row:tree) if(unit.id.equals(row.get("parentId"))&&
            ("LAB".equals(unit.kind) || "COLLEGE".equals(unit.kind)&&"COLLEGE".equals(row.get("unitKind"))))
            throw ApiException.bad("请先调整下级机构");
        db.update("UPDATE research_unit SET valid_to=? WHERE institution_id=? AND valid_to IS NULL",v+1,unit.id);
        db.update("INSERT INTO research_unit VALUES(?,?,?,?,NULL,?,?)",unit.id,parent.isEmpty()?null:parent,unit.kind,v+1,unit.evidenceUrl,actor.id());
        log.audit(actor.id(),unit.id,"RESEARCH_UNIT",Long.toString(v),Long.toString(v+1),unit.kind+" "+parent);
        releases.publish(v+1);
        return Map.of("id",unit.id,"revision",v+1);
    }

    @Transactional
    public Object grant(Grant input,AuthService.Actor actor) {
        actor.admin();
        db.one("SELECT revision FROM catalog_release WHERE id=1 FOR UPDATE");
        institutions.requireSelectable(input.institution);
        var account=db.one("SELECT id FROM app_user WHERE username=? AND closed_at IS NULL",input.username);
        Object user=account.get("id");
        var current=db.rows("SELECT version FROM research_steward WHERE user_id=? AND institution_id=?",user,input.institution);
        long version=current.isEmpty()?0:num(current.getFirst(),"version");
        if(version!=input.version) throw ApiException.conflict("授权版本已更新，当前版本为 "+version);
        if(version==0) db.update("INSERT INTO research_steward VALUES(?,?,?,1,?,?)",input.institution,user,input.enabled,actor.id(),Db.now());
        else db.update("UPDATE research_steward SET enabled=?,version=version+1,updated_by=?,updated_at=? WHERE institution_id=? AND user_id=?",
            input.enabled,actor.id(),Db.now(),input.institution,user);
        log.audit(actor.id(),input.institution,"RESEARCH_STEWARD",Long.toString(version),Long.toString(version+1),user+" "+input.enabled+" "+input.reason);
        return Map.of("version",version+1,"enabled",input.enabled);
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Object open(MultiValueMap<String,String> parameters) {
        var q=catalog.requestQuery(parameters);
        if(!"real".equals(q.dataset())) throw ApiException.bad("开放接口只提供真实公开题录");
        var f=catalog.filter(q);
        var args=new ArrayList<>(f.args());args.add(q.size()+1);args.add(q.page()*q.size());
        var items=db.rows("""
            SELECT w.id,w.title,w.type,w.year,w.doi,w.venue,w.lifecycle_state,w.revision AS content_revision
            FROM work_revision w WHERE
            """+f.sql()+" ORDER BY w.id LIMIT ? OFFSET ?",args.toArray());
        boolean more=items.size()>q.size();if(more) items.removeLast();
        return Map.of("revision",q.revision(),"dataset","real","page",q.page(),"size",q.size(),"items",items,"more",more,"order","id");
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=25)
    public Map<String,Object> report(MultiValueMap<String,String> parameters) {
        var argsMap=new LinkedMultiValueMap<String,String>(parameters);
        String unit=SearchCriteria.scalar(argsMap,"unit",""),project=SearchCriteria.scalar(argsMap,"project","");
        String mode=SearchCriteria.scalar(argsMap,"basis","signature");
        int batch=SearchCriteria.integer(argsMap,"reportBatch",0);
        int limit=SearchCriteria.integer(argsMap,"batchSize",LIMIT);
        if(batch<0||limit<1||limit>LIMIT) throw ApiException.bad("报表批次从 0 开始，每批 1 至 "+LIMIT+" 项");
        if(batch>0&&SearchCriteria.revision(argsMap)==null) throw ApiException.bad("读取后续批次须指定首批目录版本");
        argsMap.keySet().removeAll(Set.of("unit","project","basis","reportBatch","batchSize"));
        if(!Set.of("signature","current","claim").contains(mode)) throw ApiException.bad("统计口径无效");
        if(unit.isBlank()&&!mode.equals("signature")) throw ApiException.bad("按现任人员或核验认领统计须指定机构");
        var q=catalog.requestQuery(argsMap);
        long v=q.revision();
        var tree=tree(v);
        var f=catalog.filter(q);
        var args=new ArrayList<>(f.args());
        String condition=f.sql();
        var result=new LinkedHashMap<String,Object>();
        if(!unit.isBlank()) {
            if(!q.dataset().equals("real")) throw ApiException.bad("机构报表只统计真实目录");
            unit=institutions.canonical(unit,v);
            var ids=branch(unit,tree);
            result.put("unit",institutions.profile(unit,v));result.put("unitIds",ids);
            String in=" IN ("+marks(ids.size())+")";
            if(mode.equals("claim")) {
                var claimed=db.rows("""
                    SELECT r.work_id FROM research_record r WHERE r.kind='INSTITUTION' AND r.published_revision<=?
                    AND (r.withdrawn_revision IS NULL OR r.withdrawn_revision>?) AND
                    """+InstitutionSql.canonical("r.institution_id",v)+in,withRevision(v,ids));
                var canonical=new LinkedHashSet<String>();
                for(var claim:claimed) {
                    var visible=relations.visible(text(claim.get("workId")),v);
                    if(visible!=null) canonical.add(text(visible.get("id")));
                }
                condition+=canonical.isEmpty()?" AND 1=0":" AND w.id IN ("+marks(canonical.size())+")";
                args.addAll(canonical);
            } else {
                if(mode.equals("current")) condition+=" AND EXISTS(SELECT 1 FROM contributor_revision c JOIN scholar s ON s.id=c.scholar_id "+
                    "WHERE c.work_id=w.id AND c.revision=w.revision AND s.simulated=FALSE AND "+InstitutionSql.canonical("s.institution_id",v)+in+")";
                else condition+=" AND EXISTS(SELECT 1 FROM work_institution_revision wi WHERE wi.work_id=w.id AND wi.revision=w.revision AND "+
                    InstitutionSql.canonical("wi.institution_id",v)+in+")";
                args.addAll(ids);
            }
        }
        if(!project.isBlank()) {
            var root=relations.visible(project,v);
            if(root==null||!"PROJECT".equals(root.get("type"))||!Boolean.valueOf(q.dataset().equals("demo")).equals(root.get("simulated")))
                throw ApiException.notFound();
            String id=text(root.get("id"));var projectIds=new LinkedHashSet<>(List.of(id));
            for(var item:relations.approved(id,v)) if(id.equals(item.get("workId"))&&item.get("targetId")!=null)
                projectIds.add(text(item.get("targetId")));
            condition+=" AND w.id IN ("+marks(projectIds.size())+")";args.addAll(projectIds);
            result.put("project",root);
        }
        long start=(long)batch*limit;
        var rows=db.rows("""
            SELECT w.id,w.title,w.type,w.year,w.date_value,w.date_precision,w.lifecycle_state,w.doi,w.revision AS content_revision,w.details_json
            FROM work_revision w WHERE
            """+condition+" ORDER BY w.year DESC NULLS LAST,w.id LIMIT "+(limit+1)+" OFFSET "+start,args.toArray());
        boolean truncated=rows.size()>limit;if(truncated) rows.removeLast();
        long total=truncated||batch>0 ? db.count("SELECT COUNT(*) FROM work_revision w WHERE "+condition,args.toArray()) : rows.size();
        var profiles=new LinkedHashMap<String,Map<String,Object>>();
        for(int offset=0;offset<rows.size();offset+=200) enrich(rows.subList(offset,Math.min(rows.size(),offset+200)),profiles,v);
        result.put("items",rows);result.put("revision",v);result.put("basis",mode);
        result.put("dataset",q.dataset());result.put("truncated",truncated);result.put("limit",limit);
        result.put("reportBatch",batch);result.put("total",total);
        result.put("institutions",profiles);result.put("tree",q.dataset().equals("real")?tree:List.of());
        return result;
    }

    private Object[] withRevision(long v,Collection<String> ids) {
        var values=new ArrayList<Object>(List.of(v,v));values.addAll(ids);return values.toArray();
    }

    private void enrich(List<Map<String,Object>> rows,Map<String,Map<String,Object>> profiles,long v) {
        var byId=new HashMap<String,Map<String,Object>>();
        var fields=new HashMap<String,Set<String>>();
        var organizations=new HashMap<String,Set<String>>();
        var authors=new HashMap<String,List<Map<String,Object>>>();
        for(var row:rows) {
            String id=text(row.get("id"));byId.put(id,row);
            row.put("institutions",organizations.computeIfAbsent(id,k->new TreeSet<>()));
            row.put("fields",fields.computeIfAbsent(id,k->new TreeSet<>()));
            row.put("authors",authors.computeIfAbsent(id,k->new ArrayList<>()));
            Set<String> tags=new LinkedHashSet<>();
            for(var kw:json.readTree(text(row.remove("detailsJson"))).path("keywords")) {
                if(kw.isString()&&!kw.asText().isBlank()) tags.add(kw.asText().strip());
                if(tags.size()==30) break;
            }
            row.put("keywords",tags);
        }
        String match=" WHERE w.revision<=? AND (w.valid_to IS NULL OR w.valid_to>?) AND w.id IN ("+marks(rows.size())+")";
        Object[] args=withRevision(v,byId.keySet());
        for(var row:db.rows("""
            SELECT w.id,c.name,c.scholar_id FROM work_revision w JOIN contributor_revision c
            ON c.work_id=w.id AND c.revision=w.revision
            """+match+" ORDER BY w.id,c.position",args)) authors.get(text(row.remove("id"))).add(row);
        for(var row:db.rows("""
            SELECT w.id,f.field_name FROM work_revision w JOIN work_field_revision f
            ON f.work_id=w.id AND f.revision=w.revision
            """+match,args)) fields.get(text(row.get("id"))).add(text(row.get("fieldName")));
        for(var row:db.rows("""
            SELECT w.id,e.field_name FROM work_revision w JOIN paper_enrichment e
            ON e.work_id=w.id AND e.work_revision=w.revision
            """+match+" AND e.published_revision<="+v+" AND e.field_name IS NOT NULL",args)) {
            var names=fields.get(text(row.get("id")));
            if(names.isEmpty()) names.add(text(row.get("fieldName")));
        }
        var missing=new LinkedHashSet<String>();
        for(var row:db.rows("SELECT w.id,"+InstitutionSql.canonical("i.institution_id",v)+
            " AS unit_id FROM work_revision w JOIN work_institution_revision i ON i.work_id=w.id AND i.revision=w.revision"+match,args)) {
            String unit=text(row.get("unitId"));
            organizations.get(text(row.get("id"))).add(unit);
            if(!profiles.containsKey(unit)) missing.add(unit);
        }
        if(!missing.isEmpty()) for(var row:db.rows("""
            SELECT i.id,COALESCE(r.name,i.name) AS name,r.country,c.evidence_url
            FROM institution i LEFT JOIN institution_revision r ON r.id=i.id AND r.revision<=? AND (r.valid_to IS NULL OR r.valid_to>?)
            LEFT JOIN institution_change c ON c.institution_id=r.id AND c.revision=r.revision AND c.action IN ('REGISTER','EDIT')
            WHERE i.id IN (
            """+marks(missing.size())+")",withRevision(v,missing))) {
            if(!text(row.get("evidenceUrl")).matches("(?i)https?://.+")) row.put("country",null);
            profiles.put(text(row.get("id")),row);
        }
    }
}
