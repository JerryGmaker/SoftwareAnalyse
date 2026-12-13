package cn.edu.group2.academic;

import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Only fields explicitly intended for an anonymous bibliography may enter a shared view. */
@Service
public class PublicRecords {
    private final Db db;
    private final CatalogReleaseService releases;
    private final ObjectMapper json;

    PublicRecords(Db db, CatalogReleaseService releases, ObjectMapper json) {
        this.db=db;
        this.releases=releases;
        this.json=json;
    }

    static boolean demo(String dataset) {
        if (!"real".equals(dataset) && !"demo".equals(dataset)) throw ApiException.bad("请选择真实或演示数据");
        return dataset.equals("demo");
    }

    static List<String> unique(List<String> ids) {
        if (ids==null || ids.isEmpty() || ids.size()>100 ||
             ids.stream().anyMatch(id -> id==null || id.isBlank() || id.length()>36))
            throw ApiException.bad("请选择 1 至 100 条有效成果");
        return ids.stream().distinct().toList();
    }

    static String marks(Collection<?> ids) {return String.join(",",Collections.nCopies(ids.size(),"?"));}

    @Transactional(readOnly=true)
    public List<Map<String,Object>> check(String dataset,Long revision,List<String> raw) {
        var ids=unique(raw);
        long at=releases.resolve(revision);
        var args=new ArrayList<Object>(List.of(demo(dataset),at,at));
        args.addAll(ids);
        if (db.count("""
                SELECT COUNT(*) FROM work_revision WHERE simulated=? AND revision<=?
                AND (valid_to IS NULL OR valid_to>?) AND lifecycle_state<>'DELETED' AND id IN (
                """+marks(ids)+")",args.toArray())!=ids.size())
            throw ApiException.bad("选集含有目录之外或已移除的成果，请核对目录版本");
        // The selection belongs to the pinned release. Check current access separately from
        // the snapshot, so a later edit cannot silently change the exported title or authors.
        var rows=db.rows("""
            SELECT w.id,w.type,w.title,w.year,w.venue,w.doi,w.identifier,w.simulated,
                w.citation_count,w.oa_status,w.date_value,w.details_json,w.revision AS content_revision,
                w.primary_source_name,CASE WHEN w.lifecycle_state='RETRACTED' THEN 'RETRACTED'
                    ELSE live.lifecycle_state END AS lifecycle_state,
                (SELECT s.source_key FROM source_record s WHERE s.work_id=w.id
                   AND s.source_name=w.primary_source_name AND s.accepted AND s.revision<=w.revision
                   ORDER BY s.revision DESC,s.fetched_at DESC,s.id DESC LIMIT 1) AS source_key
            FROM work_revision w JOIN work live ON live.id=w.id AND live.simulated=w.simulated
            WHERE w.simulated=? AND w.revision<=? AND (w.valid_to IS NULL OR w.valid_to>?)
              AND live.lifecycle_state<>'DELETED'
              AND NOT EXISTS(SELECT 1 FROM work_redirect_current d WHERE d.source_id=w.id)
              AND w.id IN (
            """+marks(ids)+")",args.toArray());
        if (rows.size()!=ids.size())
            throw ApiException.conflict("选集包含已下架或合并成果，请切到最新目录核对后重新选择");
        var byId=new HashMap<Object,Map<String,Object>>();
        var authors=new HashMap<Object,List<Map<String,Object>>>();
        for(var person:db.rows("""
            SELECT c.work_id,c.name,c.role FROM contributor_revision c
            JOIN work_revision w ON w.id=c.work_id AND w.revision=c.revision
            WHERE w.simulated=? AND w.revision<=? AND (w.valid_to IS NULL OR w.valid_to>?) AND w.id IN (
            """+marks(ids)+") ORDER BY c.work_id,c.position",args.toArray()))
            authors.computeIfAbsent(person.remove("workId"),k->new ArrayList<>()).add(person);
        for(var row:rows){
            row.put("revision",at);
            row.put("contributors",authors.getOrDefault(row.get("id"),List.of()));
            row.put("details",PaperMetadata.citationFields(json.readTree(row.remove("detailsJson").toString())));
            byId.put(row.get("id"),row);
        }
        return ids.stream().map(byId::get).toList();
    }

    // Resolve merges, withdrawals and removed items again on every read, including old links.
    public List<Map<String,Object>> read(String dataset,List<String> ids) {
        if (ids.isEmpty()) return List.of();
        var args=new ArrayList<Object>();
        args.add(demo(dataset));
        args.addAll(ids);
        var rows=db.rows("""
            SELECT original.id AS original_id,w.id,w.type,w.title,w.year,w.venue,w.doi,w.identifier,w.lifecycle_state,
              w.simulated,w.citation_count,w.oa_status,w.date_value,w.details_json,w.revision AS content_revision,
              w.primary_source_name,w.primary_source_key AS source_key
            FROM work original LEFT JOIN work_redirect_current d ON d.source_id=original.id
            JOIN work w ON w.id=COALESCE(d.target_id,original.id)
            WHERE w.simulated=? AND w.lifecycle_state<>'DELETED' AND original.id IN (
            """+marks(ids)+")",args.toArray());
        var authors=new HashMap<Object,List<Map<String,Object>>>();
        var current=rows.stream().map(r->r.get("id")).distinct().toList();
        if (!current.isEmpty()) {
            for (var person:db.rows("SELECT work_id,name,role FROM contributor WHERE work_id IN ("+marks(current)+") ORDER BY work_id,position",current.toArray()))
                authors.computeIfAbsent(person.remove("workId"),k->new ArrayList<>()).add(person);
        }
        var byId=new HashMap<Object,Map<String,Object>>();
        for (var row:rows) {
            row.put("contributors",authors.getOrDefault(row.get("id"),List.of()));
            row.put("details",PaperMetadata.citationFields(json.readTree(row.remove("detailsJson").toString())));
            byId.put(row.remove("originalId"),row);
        }
        var ordered=new ArrayList<Map<String,Object>>();
        var seen=new HashSet<Object>();
        for (var id:ids) {
            var row=byId.get(id);
            if (row==null) ordered.add(Map.of("unavailable",true));
            else if (seen.add(row.get("id"))) ordered.add(row);
        }
        return ordered;
    }
}
