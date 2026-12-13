package cn.edu.group2.academic;

import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import static cn.edu.group2.academic.ResearchRelations.*;

@Service
public class ResearchGraphService {
    private final Db db;
    private final CatalogService catalog;
    private final ResearchRelations records;
    private final PaperConnectionsController connections;

    ResearchGraphService(Db db,CatalogService catalog,ResearchRelations records,PaperConnectionsController connections) {
        this.db=db;this.catalog=catalog;this.records=records;this.connections=connections;
    }

    // Resolve signatures from the same public catalog snapshot as every visible edge.
    private void attachContributors(Map<String,Object> work,List<Map<String,Object>> records,
                                    List<Map<String,Object>> references,List<Map<String,Object>> citing,long revision) {
        var people=new LinkedHashMap<String,List<Map<String,Object>>>();
        work.put("contributors",people.computeIfAbsent(text(work.get("id")),k->new ArrayList<>()));
        for(var row:records) if(row.get("other") instanceof Map<?,?> other)
            row.put("contributors",people.computeIfAbsent(text(other.get("id")),k->new ArrayList<>()));
        for(var group:List.of(references,citing)) for(var row:group) {
            row.put("type","PAPER");
            row.put("contributors",people.computeIfAbsent(text(row.get("id")),k->new ArrayList<>()));
        }
        var ids=new ArrayList<>(people.keySet());
        for(int offset=0;offset<ids.size();offset+=200) {
            var args=new ArrayList<Object>(List.of(revision,revision,work.get("simulated")));
            var batch=ids.subList(offset,Math.min(ids.size(),offset+200));
            args.addAll(batch);
            for(var row:db.rows("""
                SELECT c.work_id,c.scholar_id,c.name,c.role FROM contributor_revision c
                JOIN work_revision w ON w.id=c.work_id AND w.revision=c.revision
                WHERE w.revision<=? AND (w.valid_to IS NULL OR w.valid_to>?) AND w.simulated=?
                AND w.lifecycle_state<>'DELETED' AND w.id IN (%s) ORDER BY c.work_id,c.position
                """.formatted(marks(batch.size())),args.toArray())) people.get(text(row.remove("workId"))).add(row);
        }
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    @SuppressWarnings("unchecked")
    public Map<String,Object> work(String id,String dataset,Long requested,int page) {
        if(page<0||page>10000) throw ApiException.bad("被引页码应在 0 到 10000 之间");
        var detail=catalog.detail(id,requested);
        if(!(Boolean.TRUE.equals(detail.get("simulated"))?"demo":"real").equals(dataset)) throw ApiException.notFound();
        long revision=num(detail,"revision");
        id=text(detail.get("id"));
        var work=records.visible(id,revision);
        work.put("venue",detail.get("venue"));
        var approved=records.approved(id,revision);
        var result=new LinkedHashMap<String,Object>();
        result.put("revision",revision);result.put("dataset",dataset);result.put("work",work);
        result.put("records",approved);
        if(!work.get("type").equals("PAPER")) {
            attachContributors(work,approved,List.of(),List.of(),revision);
            return result;
        }
        var access=(Map<String,Object>)detail.get("paperAccess");
        var refs=(List<Map<String,Object>>)access.get("references");
        var cited=new LinkedHashMap<String,Map<String,Object>>();
        var outside=new ArrayList<Map<String,Object>>();
        for(int i=0;i<refs.size();i++) {
            var ref=refs.get(i);
            var row=new LinkedHashMap<String,Object>();
            String identifier=text(ref.get("doi"));
            row.put("identifier",identifier.isEmpty()?text(ref.get("openAlexId")):identifier);
            row.put("source",access.get("referencesSource"));row.put("evidenceUrl",access.get("referencesEvidenceUrl"));
            row.put("position",i+1);
            row.put("title",ref.get("title"));row.put("citation",ref.get("citation"));
            if(ref.get("local") instanceof Map<?,?> local) {
                String key=text(local.get("id"));
                if(!key.equals(id)) cited.putIfAbsent(key,row);
            } else outside.add(row);
        }
        if(!cited.isEmpty()) {
            var args=new ArrayList<Object>(cited.keySet());
            Collections.addAll(args,work.get("simulated"),revision,revision);
            for(var matched:db.rows("""
                SELECT id,title,year,revision AS content_revision,lifecycle_state FROM work_revision
                WHERE id IN (%s) AND simulated=? AND revision<=? AND (valid_to IS NULL OR valid_to>?)
                AND type='PAPER' AND lifecycle_state<>'DELETED'
                """.formatted(marks(cited.size())),args.toArray())) cited.get(text(matched.get("id"))).putAll(matched);
        }
        var incoming=connections.evidence(detail,revision,page);
        var references=cited.values().stream().filter(row->row.containsKey("id")).toList();
        attachContributors(work,approved,references,(List<Map<String,Object>>)incoming.get("items"),revision);
        result.put("references",references);
        result.put("unmatched",outside);
        result.put("referencesState",access.get("referencesState"));
        result.put("referenceTotal",access.get("referenceTotal"));
        result.put("referencesSource",access.get("referencesSource"));
        result.put("referencesEvidenceUrl",access.get("referencesEvidenceUrl"));
        result.put("referenceEntries",refs.size());
        result.put("citationCount",detail.get("citationCount"));
        result.put("citationSource",detail.get("citationSource"));
        result.put("citationCheckedAt",access.get("citationCheckedAt"));
        result.put("referencesCheckedAt",access.get("referencesCheckedAt"));
        result.put("citing",incoming.get("items"));result.put("citingTotal",incoming.get("total"));
        result.put("matchable",incoming.get("matchable"));result.put("page",page);
        result.put("publisherUrl",access.get("publisherUrl"));
        if("ACTIVE".equals(work.get("lifecycleState"))&&"OPEN".equals(detail.get("oaStatus"))) {
            result.put("oaPdfUrl",access.get("oaPdfUrl"));result.put("oaLandingPage",access.get("oaLandingPage"));
        }
        result.put("verifiedAuthors",FulltextRequests.authors(db,id).stream().map(row->
            Map.of("name",row.get("name"),"scholarId",row.get("scholarId"))).toList());
        return result;
    }
}
