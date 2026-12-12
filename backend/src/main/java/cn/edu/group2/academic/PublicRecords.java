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
        var rows=read(dataset,ids);
        if (rows.stream().anyMatch(r -> !r.containsKey("id")))
            throw ApiException.conflict("选集包含已下架成果，请重新选择");
        return rows;
    }

    // Resolve merges, withdrawals and removed items again on every read, including old links.
    public List<Map<String,Object>> read(String dataset,List<String> ids) {
        if (ids.isEmpty()) return List.of();
        var args=new ArrayList<Object>();
        args.add(demo(dataset));
        args.addAll(ids);
        var rows=db.rows("""
            SELECT original.id AS original_id,w.id,w.type,w.title,w.year,w.venue,w.doi,w.identifier,w.lifecycle_state,
              w.simulated,w.citation_count,w.oa_status,w.date_value,w.details_json,w.revision AS content_revision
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
