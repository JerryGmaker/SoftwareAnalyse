package cn.edu.group2.academic;

import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class PaperAccessService {
    private final Db db;private final ObjectMapper json;private final WorkIdentity identities;
    private final CatalogReleaseService releases;
    PaperAccessService(Db db,ObjectMapper json,WorkIdentity identities,CatalogReleaseService releases) {this.db=db;this.json=json;this.identities=identities;this.releases=releases;}
    Map<String,Map<String,Object>> local(Set<String> dois,boolean simulated,long revision) {
        if(dois.isEmpty()) return Map.of();
        String marks=String.join(",",Collections.nCopies(dois.size(),"?"));
        var args=new ArrayList<Object>(dois);args.addAll(dois);args.add(revision);
        args.add(revision);args.add(simulated);args.add(revision);args.add(revision);
        var rows=db.rows("""
            SELECT matches.doi AS external_id,w.id,w.title,w.lifecycle_state,m.target_id FROM (
                SELECT doi,id,revision FROM work_revision WHERE doi IN (%s)
                UNION ALL
                SELECT a.identifier_value,v.id,v.revision FROM work_identifier_alias a
                JOIN work_revision v ON v.id=a.work_id WHERE a.identifier_value IN (%s) AND a.revision<=?
            ) matches JOIN work_revision w ON w.id=matches.id AND w.revision=matches.revision
            LEFT JOIN work_merge m ON m.source_id=w.id AND m.revision<=?
            WHERE w.type='PAPER' AND w.simulated=? AND w.revision<=? AND (w.valid_to IS NULL OR w.valid_to>?)
            ORDER BY matches.doi,w.id
            """.formatted(marks,marks),args.toArray());
        return resolveLocals(rows,revision);
    }
    private Map<String,Map<String,Object>> localOpenAlex(Set<String> ids,boolean simulated,long revision) {
        if(ids.isEmpty()) return Map.of();
        String marks=String.join(",",Collections.nCopies(ids.size(),"?"));
        var args=new ArrayList<Object>(List.of(revision));args.addAll(ids);
        args.add(revision);args.add(simulated);args.add(revision);args.add(revision);
        var rows=db.rows("""
            SELECT DISTINCT s.source_key AS external_id,w.id,w.title,w.lifecycle_state,m.target_id
            FROM source_record s JOIN work_revision w ON w.id=s.work_id
            LEFT JOIN work_merge m ON m.source_id=w.id AND m.revision<=?
            WHERE s.source_name='OpenAlex' AND s.source_key IN (%s) AND s.accepted=TRUE AND s.revision<=?
                AND w.type='PAPER' AND w.simulated=? AND w.revision<=? AND (w.valid_to IS NULL OR w.valid_to>?)
            ORDER BY external_id,w.id
            """.formatted(marks),args.toArray());
        return resolveLocals(rows,revision);
    }
    private Map<String,Map<String,Object>> resolveLocals(List<Map<String,Object>> rows,long revision) {
        var results=new HashMap<String,Map<String,Object>>();
        for(var row:rows) {
            String externalId=row.get("externalId").toString();
            if(results.containsKey(externalId)) continue;
            Map<String,Object> value=row.get("targetId")!=null?identities.publicLocal(row.get("id").toString(),revision):
                "DELETED".equals(row.get("lifecycleState"))?null:Map.of("id",row.get("id"),"title",row.get("title"));
            if(value!=null) results.put(externalId,value);
        }
        return results;
    }
    static final Set<String> FIELDS=Set.of("oaSource","oaEvidenceUrl","oaLandingPage","oaPdfUrl","referencesSource","referencesEvidenceUrl","references","referenceTotal");
    static String text(Map<?,?> map,String key) {return Objects.toString(map.get(key),"").strip();}
    static String doiUrl(String doi) {return "https://doi.org/"+URLEncoder.encode(doi,StandardCharsets.UTF_8).replace("+","%20");}
    public static String postgresFulltextPredicate(String prefix) {
        String json=prefix+"details_json::jsonb";
        return prefix+"type='PAPER' AND "+prefix+"oa_status='OPEN' AND (("+json+" #>> '{paperAccess,oaPdfUrl}') ~ '^https?://[^/?#@]+([/?#]|$)' OR ("+json+
            " #>> '{paperAccess,oaLandingPage}') ~ '^https://arxiv[.]org/html/([0-9]{4}[.][0-9]{4,5}|[a-z-]+([.][A-Za-z-]+)?/[0-9]{7})(v[1-9][0-9]{0,3})?$')";
    }
    public static boolean hasDirectFullText(JsonNode details) {
        var access=details.path("paperAccess");
        String pdf=access.path("oaPdfUrl").asText("");
        try {
            var uri=URI.create(pdf);
            if(Set.of("http","https").contains(Objects.toString(uri.getScheme(),""))&&uri.getHost()!=null&&uri.getUserInfo()==null) return true;
        } catch(IllegalArgumentException ignored) { /* Imported access values are normally validated. */ }
        String html=access.path("oaLandingPage").asText("");
        try {return html.startsWith("https://arxiv.org/html/")&&PaperDocuments.allows(URI.create(html));}
        catch(IllegalArgumentException ignored) {return false;}
    }
    static void validate(ImportService.WorkInput work) {
        if(!work.details().containsKey("paperAccess")) return;
        if(!work.type().equals("PAPER")||!(work.details().get("paperAccess") instanceof Map<?,?> data)) throw ApiException.bad("论文访问资料须为论文结构化字段");
        if(data.keySet().stream().anyMatch(key->!FIELDS.contains(key))) throw ApiException.bad("论文访问字段不受支持");
        for(String key:List.of("oaSource","referencesSource")) if(data.containsKey(key)&&(!(data.get(key) instanceof String)||text(data,key).length()>200)) throw ApiException.bad("论文来源名称不合法");
        for(String key:List.of("oaEvidenceUrl","oaLandingPage","oaPdfUrl","referencesEvidenceUrl")) {
            if(!data.containsKey(key)) continue;
            if(!(data.get(key) instanceof String)||text(data,key).length()>2000) throw ApiException.bad("论文访问地址过长或类型错误");
            if(!text(data,key).isBlank()) GovernanceService.validUrl(text(data,key));
        }
        boolean oaLink=!text(data,"oaLandingPage").isBlank()||!text(data,"oaPdfUrl").isBlank();
        if(oaLink&&!"OPEN".equals(work.oaStatus())) throw ApiException.bad("OA地址须有已知开放状态");
        if((oaLink||!text(data,"oaSource").isBlank()||!text(data,"oaEvidenceUrl").isBlank())&&(text(data,"oaSource").isBlank()||text(data,"oaEvidenceUrl").isBlank())) throw ApiException.bad("OA状态须注明来源和证据");
        int count=0;
        if(data.containsKey("references")) {
            if(!(data.get("references") instanceof List<?> references)||references.size()>100) throw ApiException.bad("参考文献须为最多100条的列表");
            if(text(data,"referencesSource").isBlank()||text(data,"referencesEvidenceUrl").isBlank()) throw ApiException.bad("参考文献须注明来源和证据");
            var seen=new HashSet<String>();
            for(Object item:references) {
                if(!(item instanceof Map<?,?> reference)||reference.keySet().stream().anyMatch(key->!Set.of("doi","title","citation","openAlexId").contains(key))) throw ApiException.bad("参考文献条目不合法");
                for(String key:List.of("doi","title","citation")) if(reference.containsKey(key)&&(!(reference.get(key) instanceof String)||text(reference,key).length()>(key.equals("citation")?1000:300))) throw ApiException.bad("参考文献文本类型或长度不合法");
                String doi=text(reference,"doi");if(!doi.isBlank()) {doi=ImportService.normalizeDoi(doi);if(!seen.add(doi)) throw ApiException.bad("参考文献DOI重复");}
                String openAlexId=text(reference,"openAlexId");
                if(reference.containsKey("openAlexId")&&(!(reference.get("openAlexId") instanceof String)||!openAlexId.matches("W[0-9]{1,30}")||!doi.isBlank()||!seen.add(openAlexId))) throw ApiException.bad("OpenAlex参考文献标识无效、重复或与DOI并用");
                if(doi.isBlank()&&openAlexId.isBlank()&&text(reference,"title").isBlank()&&text(reference,"citation").isBlank()) throw ApiException.bad("参考文献不能是空条目");count++;
            }
        }
        if(data.containsKey("referenceTotal")) {
            Object value=data.get("referenceTotal");
            if(!(value instanceof Number number)||number.doubleValue()!=number.longValue()||number.longValue()<count||number.longValue()>1_000_000) throw ApiException.bad("参考文献总量不合法");
        }
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Object resolve(String value,CatalogService.Query query) {
        releases.requireAvailable(query.revision());
        if(value==null||value.length()>500) throw ApiException.bad("DOI长度不合法");
        String doi=ImportService.normalizeDoi(value);if(doi==null||doi.length()>300) throw ApiException.bad("请提供有效DOI");
        var result=new LinkedHashMap<String,Object>();result.put("doi",doi);result.put("publisherUrl",doiUrl(doi));result.put("revision",query.revision());result.put("dataset",query.dataset());
        result.put("local",local(Set.of(doi),query.dataset().equals("demo"),query.revision()).get(doi));
        return result;
    }
    @SuppressWarnings("unchecked")
    Map<String,Object> read(Map<String,Object> work,List<Map<String,Object>> sources) {
        var details=(Map<String,Object>)work.get("details");var data=details.get("paperAccess") instanceof Map<?,?> m?m:Map.of();
        String doi=Objects.toString(work.get("doi"),"");long revision=((Number)work.get("revision")).longValue();boolean simulated=Boolean.TRUE.equals(work.get("simulated"));
        var result=new LinkedHashMap<String,Object>();result.put("publisherUrl",doi.isBlank()?null:doiUrl(doi));
        result.put("oaStatus",work.get("oaStatus"));for(String key:List.of("oaSource","oaEvidenceUrl","oaLandingPage","oaPdfUrl","referencesSource","referencesEvidenceUrl")) result.put(key,text(data,key));
        var references=new ArrayList<Map<String,Object>>();
        var dois=new LinkedHashSet<String>();var openAlexIds=new LinkedHashSet<String>();
        if(data.get("references") instanceof List<?> list) for(Object item:list) {
            var input=(Map<?,?>)item;var ref=new LinkedHashMap<String,Object>();String refDoi=text(input,"doi");if(!refDoi.isBlank()) refDoi=ImportService.normalizeDoi(refDoi);
            ref.put("doi",refDoi);ref.put("title",text(input,"title"));ref.put("citation",text(input,"citation"));ref.put("publisherUrl",refDoi.isBlank()?null:doiUrl(refDoi));
            if(!refDoi.isBlank()) dois.add(refDoi);
            String openAlexId=text(input,"openAlexId");
            if(!openAlexId.isBlank()) {
                ref.put("openAlexId",openAlexId);ref.put("sourceUrl","https://openalex.org/"+openAlexId);openAlexIds.add(openAlexId);
            }
            references.add(ref);
        }
        var byDoi=local(dois,simulated,revision);var byOpenAlex=localOpenAlex(openAlexIds,simulated,revision);
        for(var reference:references) {
            var match=byDoi.get(reference.get("doi"));
            if(match==null&&reference.containsKey("openAlexId")) match=byOpenAlex.get(reference.get("openAlexId"));
            reference.put("local",match);
        }
        result.put("references",references);result.put("referenceTotal",data.get("referenceTotal"));
        boolean partial=data.get("referenceTotal") instanceof Number total&&total.longValue()>references.size();
        result.put("referencesState",!data.containsKey("references")?"UNKNOWN":partial?"PARTIAL":references.isEmpty()?"KNOWN_EMPTY":"AVAILABLE");
        Long citationChecked=null,oaChecked=null,referencesChecked=null;
        // Match the accepted normalized value, not an unrelated later source or a rejected proposal.
        var observations=List.<Map<String,Object>>of();
        if(!sources.isEmpty()) {
            var args=new ArrayList<Object>();args.add(revision);
            for(var source:sources) args.add(source.get("id"));
            String marks=String.join(",",Collections.nCopies(sources.size(),"?"));
            observations=db.rows("""
                SELECT s.normalized_json,s.fetched_at,(SELECT MAX(t.created_at) FROM source_observation o
                    JOIN import_task t ON t.id=o.task_id AND t.revision<=? WHERE o.source_id=s.id) AS seen_at
                FROM source_record s WHERE s.id IN (%s)
                """.formatted(marks),args.toArray());
        }
        for(var observation:observations) {
            if(observation.get("normalizedJson")==null) continue;
            var normalized=json.readTree(observation.get("normalizedJson").toString());long seen=((Number)observation.get("fetchedAt")).longValue();if(observation.get("seenAt") instanceof Number time) seen=Math.max(seen,time.longValue());
            if(Objects.equals(normalized.path("citationCount").isNull()?null:normalized.path("citationCount").isMissingNode()?null:normalized.path("citationCount").asInt(),work.get("citationCount"))&&Objects.equals(normalized.path("citationSource").asText(""),Objects.toString(work.get("citationSource"),""))) citationChecked=citationChecked==null?seen:Math.max(citationChecked,seen);
            if(normalized.path("details").path("paperAccess").equals(json.valueToTree(data))) {
                if(!text(data,"oaSource").isBlank()&&normalized.path("oaStatus").asText("UNKNOWN").equals(work.get("oaStatus"))) oaChecked=oaChecked==null?seen:Math.max(oaChecked,seen);
                if(data.containsKey("references")) referencesChecked=referencesChecked==null?seen:Math.max(referencesChecked,seen);
            }
        }
        result.put("citationCheckedAt",citationChecked);result.put("oaCheckedAt",oaChecked);result.put("referencesCheckedAt",referencesChecked);
        result.put("notes","时间为匹配当前值的已接受来源最近入库观测。参考文献为引用方向；库内链接匹配同数据集、同目录版本的 DOI 或 OpenAlex 标识。");
        return result;
    }
}
