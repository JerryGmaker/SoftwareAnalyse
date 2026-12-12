package cn.edu.group2.academic;

import java.util.*;
import jakarta.validation.constraints.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.ObjectMapper;

@Service
public class ScholarDirectoryService {
    private final Db db;private final InstitutionDirectoryService institutions;private final ObjectMapper json;
    private final CatalogReleaseService releases;
    ScholarDirectoryService(Db db,InstitutionDirectoryService institutions,ObjectMapper json,CatalogReleaseService releases) {this.db=db;this.institutions=institutions;this.json=json;this.releases=releases;}
    public record Fields(@NotBlank @Size(max=100) String requestKey,@NotNull @Min(0) Long baseRevision,
        @NotNull @Size(max=20) List<@NotBlank @Size(max=100) String> fields,
        @NotBlank @Size(max=200) String sourceName,@NotBlank @Size(max=2048) String sourceUrl,@NotBlank @Size(max=2000) String reason) {}
    private long version(Long requested) {return releases.resolve(requested);}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Object search(String q,String dataset,String institution,String field,String fieldScope,boolean descendants,Integer page,int size,Long requested) {
        if(q.length()>80||institution.length()>80||field.length()>100||!Set.of("real","demo").contains(dataset)||!Set.of("profile","outcomes").contains(fieldScope)||size<1||size>100||page!=null&&(page<0||(long)page*size>=10000)) throw ApiException.bad("人员筛选或分页参数无效");
        long revision=version(requested);String needle=q.strip().toLowerCase(Locale.ROOT);var args=new ArrayList<Object>();args.add(dataset.equals("demo"));
        String where="s.simulated=? AND (LOWER(s.name) LIKE ? ESCAPE '!' OR s.id=? OR EXISTS(SELECT 1 FROM entity_alias a JOIN match_review r ON r.id=a.review_id WHERE a.kind='PERSON' AND a.target_id=s.id AND r.published_revision<=? AND (LOWER(a.alias_text) LIKE ? ESCAPE '!' OR a.alias_hash=?))";
        String like="%"+needle.replace("!","!!").replace("%","!%").replace("_","!_")+"%";args.add(like);args.add(q.strip());args.add(revision);args.add(like);args.add(AuthService.hash(InstitutionService.key(q)));
        if (!needle.isBlank()) {
            where+=" OR EXISTS (SELECT 1 FROM desk_resume dr JOIN portal_binding pb ON pb.user_id=dr.user_id WHERE pb.scholar_id=s.id AND dr.published=TRUE AND LOWER(dr.public_aliases) LIKE ? ESCAPE '!')";
            args.add(like);
        }
        where+=") AND NOT EXISTS(SELECT 1 FROM scholar_directory_state sc WHERE sc.scholar_id=s.id AND sc.created_revision>?)";args.add(revision);
        if(!institution.isBlank()) {where+=" AND "+InstitutionSql.canonical("s.institution_id",revision)+"=?";args.add(institutions.canonical(institution.strip(),revision));}
        if(!field.isBlank()) {
            if(fieldScope.equals("profile")) {
                where+=" AND EXISTS(SELECT 1 FROM scholar_field_revision sf WHERE sf.scholar_id=s.id AND sf.revision=(SELECT MAX(fs.revision) FROM scholar_field_set fs WHERE fs.scholar_id=s.id AND fs.revision<=?) AND "+fieldPredicate("sf.field_name",descendants)+")";args.add(revision);addFieldArgs(args,field,descendants,revision);
            } else {
                where+=" AND EXISTS(SELECT 1 FROM work_revision w JOIN contributor_revision c ON c.work_id=w.id AND c.revision=w.revision JOIN work_field_revision wf ON wf.work_id=w.id AND wf.revision=w.revision WHERE c.scholar_id=s.id AND w.simulated=s.simulated AND w.revision<=? AND (w.valid_to IS NULL OR w.valid_to>?) AND w.lifecycle_state<>'DELETED' AND NOT EXISTS(SELECT 1 FROM work_merge m WHERE m.source_id=w.id AND m.revision<=?) AND "+fieldPredicate("wf.field_name",descendants)+")";
                args.add(revision);args.add(revision);args.add(revision);addFieldArgs(args,field,descendants,revision);
            }
        }
        int limit=page==null?100:size;long offset=page==null?0:(long)page*size;var paged=new ArrayList<>(args);paged.add(limit);paged.add(offset);
        var items=db.rows("SELECT s.*,CASE WHEN p.user_id IS NULL THEN FALSE ELSE TRUE END AS claimed FROM scholar s LEFT JOIN portal_binding p ON p.scholar_id=s.id WHERE "+where+" ORDER BY s.name,s.id LIMIT ? OFFSET ?",paged.toArray());
        if (!needle.isBlank()&&!items.isEmpty()) {
            String marks=String.join(",",Collections.nCopies(items.size(),"?"));
            var values=new ArrayList<Object>(List.of(revision,revision,dataset.equals("demo")));
            items.forEach(item->values.add(item.get("id")));
            var examples=new HashMap<Object,Object>();
            for (var example:db.rows("""
                SELECT scholar_id,title FROM (
                    SELECT c.scholar_id,w.title,ROW_NUMBER() OVER(PARTITION BY c.scholar_id ORDER BY w.citation_count DESC NULLS LAST,w.year DESC,w.id) AS pos
                    FROM contributor_revision c JOIN work_revision w ON w.id=c.work_id AND w.revision=c.revision
                    WHERE w.revision<=? AND (w.valid_to IS NULL OR w.valid_to>?) AND w.simulated=? AND w.lifecycle_state='ACTIVE' AND c.scholar_id IN (%s)
                ) ranked WHERE pos=1
                """.formatted(marks),values.toArray())) examples.put(example.get("scholarId"),example.get("title"));
            for (var item:items) if(examples.containsKey(item.get("id"))) item.put("exampleWork",examples.get(item.get("id")));
        }
        for(var item:items) {
            String raw=Objects.toString(item.get("institutionId"),"");if(!raw.isBlank()) {String canonical=institutions.canonical(raw,revision);item.put("canonicalInstitutionId",canonical);try {var profile=institutions.profile(canonical,revision);item.put("institutionName",profile.get("name"));item.put("institutionState",profile.get("state"));} catch(ApiException ex) {if(ex.status!=404) throw ex;item.put("institutionName","该目录版本尚未登记此机构");item.put("institutionState","UNAVAILABLE");}}
            item.put("aliases",aliases(item.get("id").toString(),revision));var declared=fields(item.get("id").toString(),revision);item.put("researchFields",declared.get("fields"));item.put("fieldSourceName",declared.get("sourceName"));item.put("fieldSourceUrl",declared.get("sourceUrl"));
        }
        if(page==null) return items;
        return Map.of("items",items,"total",db.count("SELECT COUNT(*) FROM scholar s WHERE "+where,args.toArray()),"page",page,"size",size,"revision",revision,"fieldScope",fieldScope,"notes",fieldScope.equals("profile")?"研究领域为有来源登记，不代表本人认证；当前机构与历史署名机构分开":"领域来自该版明确关联的署名成果，不推断本人当前研究方向；当前机构独立筛选");
    }
    private static String fieldPredicate(String column,boolean descendants) {return "("+column+"=?"+(descendants?" OR EXISTS(SELECT 1 FROM field_taxonomy_closure ft WHERE ft.descendant="+column+" AND ft.ancestor=? AND ft.revision=(SELECT MAX(fr.revision) FROM field_taxonomy_release fr WHERE fr.revision<=?))":"")+")";}
    private static void addFieldArgs(List<Object> args,String field,boolean descendants,long revision) {args.add(field);if(descendants) {args.add(field);args.add(revision);}}
    private List<Map<String,Object>> aliases(String scholar,long revision) {return db.rows("SELECT a.alias_text,a.evidence_url,r.published_revision AS revision FROM entity_alias a JOIN match_review r ON r.id=a.review_id WHERE a.kind='PERSON' AND a.target_id=? AND r.published_revision<=? ORDER BY a.created_at,a.id",scholar,revision);}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> fields(String id,Long requested) {
        long revision=version(requested);db.one("SELECT s.id FROM scholar s WHERE s.id=? AND NOT EXISTS(SELECT 1 FROM scholar_directory_state sc WHERE sc.scholar_id=s.id AND sc.created_revision>?)",id,revision);long fieldRevision=db.count("SELECT COALESCE(MAX(revision),0) FROM scholar_field_set WHERE scholar_id=? AND revision<=?",id,revision);
        var metadata=db.rows("SELECT source_name,source_url FROM scholar_field_set WHERE scholar_id=? AND revision=?",id,fieldRevision);
        return Map.of("scholarId",id,"revision",revision,"fieldRevision",fieldRevision,"fields",db.rows("SELECT field_name FROM scholar_field_revision WHERE scholar_id=? AND revision=? ORDER BY field_name",id,fieldRevision).stream().map(row->row.get("fieldName")).toList(),"sourceName",metadata.isEmpty()?"":metadata.getFirst().get("sourceName"),"sourceUrl",metadata.isEmpty()?"":metadata.getFirst().get("sourceUrl"));
    }
    @Transactional
    public Object publishFields(String id,Fields input,AuthService.Actor actor) {
        actor.admin();GovernanceService.validUrl(input.sourceUrl());long release=db.count("SELECT revision FROM catalog_release WHERE id=1 FOR UPDATE");db.one("SELECT id FROM scholar WHERE id=? FOR UPDATE",id);
        String hash=AuthService.hash(id+":"+json.writeValueAsString(input));var previous=db.rows("SELECT scholar_id,request_hash,revision FROM scholar_field_change WHERE request_key=?",input.requestKey());
        if(!previous.isEmpty()) {if(!id.equals(previous.getFirst().get("scholarId"))||!hash.equals(previous.getFirst().get("requestHash"))) throw ApiException.conflict("请求键已用于其他内容");return fields(id,((Number)previous.getFirst().get("revision")).longValue());}
        if(release!=input.baseRevision()) throw ApiException.conflict("目录已变化，请重新核对领域和来源");
        var names=new TreeSet<String>();for(String name:input.fields()) {String value=name.strip();if(value.isBlank()||value.length()>100||value.codePoints().anyMatch(Character::isISOControl)||InstitutionService.key(value).equals(InstitutionService.key(FieldTaxonomyService.UNCLASSIFIED))) throw ApiException.bad("领域须为1至100字的单行名称，不能使用未分类保留键");names.add(value);}
        var before=fields(id,release);long next=release+1,now=Db.now();db.update("INSERT INTO scholar_field_set(scholar_id,revision,source_name,source_url,created_at) VALUES(?,?,?,?,?)",id,next,input.sourceName(),input.sourceUrl(),now);
        for(String name:names) db.update("INSERT INTO scholar_field_revision(scholar_id,revision,field_name) VALUES(?,?,?)",id,next,name);
        releases.publish(next);var after=fields(id,next);
        db.update("INSERT INTO scholar_field_change(id,scholar_id,request_key,request_hash,base_revision,revision,actor_id,reason,before_json,after_json,created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?)",Db.id(),id,input.requestKey(),hash,release,next,actor.id(),input.reason(),json.writeValueAsString(before),json.writeValueAsString(after),now);
        db.update("INSERT INTO audit_event(id,actor_id,object_id,action,before_state,after_state,reason,created_at) VALUES(?,?,?,'SCHOLAR_FIELDS_PUBLISHED',?,?,?,?)",Db.id(),actor.id(),id,Long.toString(release),Long.toString(next),input.reason(),now);return after;
    }
    @Transactional
    public Object create(String id,String name,String institution,String bio,boolean simulated,AuthService.Actor actor) {actor.admin();long next=db.count("SELECT revision FROM catalog_release WHERE id=1 FOR UPDATE")+1;institutions.requireSelectable(institution);db.update("INSERT INTO scholar VALUES(?,?,?,?,?)",id,name,institution,bio,simulated);db.update("INSERT INTO scholar_directory_state VALUES(?,?)",id,next);db.update("INSERT INTO audit_event(id,actor_id,object_id,action,before_state,after_state,reason,created_at) VALUES(?,?,?,'SCHOLAR_REGISTERED',NULL,?,?,?)",Db.id(),actor.id(),id,Long.toString(next),"管理员登记独立人物资料，不代表账号认证或成果确认",Db.now());releases.publish(next);return Map.of("id",id);}
}
