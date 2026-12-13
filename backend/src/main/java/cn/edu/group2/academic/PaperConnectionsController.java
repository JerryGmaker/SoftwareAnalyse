package cn.edu.group2.academic;

import java.util.*;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

/** Reverse references and recommendations use the same public snapshot as the paper detail. */
@RestController
public class PaperConnectionsController {
    private final Db db;
    private final ObjectMapper json;
    private final WorkIdentity identities;
    private final CatalogReleaseService releases;
    private final boolean postgres;
    private static final String VISIBLE = """
        w.type='PAPER' AND w.id<>? AND w.simulated=? AND w.revision<=? AND (w.valid_to IS NULL OR w.valid_to>?)
        AND NOT EXISTS (SELECT 1 FROM work_merge m WHERE m.source_id=w.id AND m.revision<=?)
        """;
    private static final String CITING = """
        FROM work_revision w WHERE w.lifecycle_state<>'DELETED' AND w.details_json LIKE '%"references"%' AND
        """ + VISIBLE;
    private static final String RECENT = " ORDER BY w.year DESC NULLS LAST,w.id";

    PaperConnectionsController(Db db, ObjectMapper json, WorkIdentity identities, CatalogReleaseService releases) {
        this.db = db;
        this.json = json;
        this.identities = identities;
        this.releases = releases;
        postgres = Boolean.TRUE.equals(db.jdbc.execute((ConnectionCallback<Boolean>) connection ->
            "PostgreSQL".equals(connection.getMetaData().getDatabaseProductName())));
    }

    private record Paper(String id, long release, long revision, boolean simulated, String doi, String venue) {
        List<Object> scope() {
            return new ArrayList<>(List.of(id, simulated, release, release, release));
        }
    }

    @GetMapping("/api/works/{id}/connections")
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> connections(@PathVariable String id, @RequestParam(required=false) Long revision) {
        long release = releases.resolve(revision);
        String canonical = identities.resolve(id, release);
        var work = db.one("""
            SELECT revision,simulated,doi,venue,lifecycle_state FROM work_revision WHERE id=? AND type='PAPER'
            AND revision<=? AND (valid_to IS NULL OR valid_to>?)
            """, canonical, release, release);
        if ("DELETED".equals(work.get("lifecycleState")))
            throw new ApiException(410, "WORK_REMOVED", "该论文已移除，请查看此前目录版本");
        var paper = new Paper(canonical, release, ((Number)work.get("revision")).longValue(),
            Boolean.TRUE.equals(work.get("simulated")), Objects.toString(work.get("doi"),""), work.get("venue").toString());
        return Map.of("id", canonical, "revision", release, "citing", citing(paper), "related", related(paper));
    }

    private Set<String> referenceKeys(Paper paper) {
        Set<String> keys = new TreeSet<>();
        if (!paper.doi.isBlank()) keys.add("d:" + paper.doi);
        var aliases = db.rows("""
            SELECT identifier_value FROM work_identifier_alias
            WHERE work_id=? AND revision<=? AND identifier_value LIKE '10.%/%'
            """, paper.id, paper.release);
        for (var alias : aliases) keys.add("d:" + alias.get("identifierValue"));
        var sources = db.rows("""
            SELECT DISTINCT s.source_key FROM source_record s WHERE s.source_name='OpenAlex'
            AND s.accepted=TRUE AND s.revision<=? AND s.id IN (
                SELECT id FROM source_record WHERE work_id=? AND revision<=?
                UNION ALL SELECT source_id FROM work_source_link WHERE work_id=? AND revision<=?
            )
            """, paper.release, paper.id, paper.release, paper.id, paper.release);
        for (var source : sources) keys.add("o:" + source.get("sourceKey"));
        return keys;
    }

    // An incoming edge can appear even if the target paper has no revision in this release.
    // Compare the citing paper against its previous version to suppress title-only updates.
    List<String> newCitations(String id,long release,boolean simulated) {
        String target=identities.resolve(id,release);
        var rows=db.rows("""
            SELECT doi FROM work_revision WHERE id=? AND simulated=? AND type='PAPER' AND lifecycle_state<>'DELETED'
            AND revision<=? AND (valid_to IS NULL OR valid_to>?)
            """,target,simulated,release,release);
        if (rows.isEmpty()) return List.of();
        var paper=new Paper(target,release,release,simulated,Objects.toString(rows.getFirst().get("doi"),""),"");
        var keys=referenceKeys(paper);
        if (keys.isEmpty()) return List.of();
        var args=paper.scope();
        args.add(release);
        String sql="""
            SELECT w.id,w.details_json,prior.details_json AS previous_details
            FROM work_revision w LEFT JOIN work_revision prior ON prior.id=w.id AND prior.valid_to=w.revision
              AND prior.lifecycle_state<>'DELETED'
            WHERE w.lifecycle_state='ACTIVE' AND w.details_json LIKE '%"references"%' AND
            """+VISIBLE+" AND w.revision=?";
        if (postgres) {
            sql+=" AND academic_reference_keys(w.details_json) && ARRAY["+marks(keys)+"]::text[]";
            args.addAll(keys);
        }
        return db.jdbc.query(sql,(ResultSetExtractor<List<String>>) rs -> {
            var result=new ArrayList<String>();
            while (rs.next()) {
                if (cites(rs.getString("details_json"),keys)&&!cites(rs.getString("previous_details"),keys))
                    result.add(rs.getString("id"));
            }
            return result;
        },args.toArray());
    }

    private boolean cites(String details,Set<String> keys) {
        if (details==null) return false;
        for (var ref:json.readTree(details).path("paperAccess").path("references")) {
            String doi=ref.path("doi").asText("").strip();
            if (keys.contains(doi.isEmpty()?"o:"+ref.path("openAlexId").asText("").strip():"d:"+ImportService.normalizeDoi(doi)))
                return true;
        }
        return false;
    }

    private List<Map<String,Object>> citing(Paper paper) {
        Set<String> keys = referenceKeys(paper);
        if (keys.isEmpty()) return List.of();
        if (postgres) {
            var args = paper.scope();
            args.addAll(keys);
            return db.rows("SELECT w.id,w.title,w.year,w.venue,w.lifecycle_state " + CITING +
                " AND academic_reference_keys(w.details_json) && ARRAY[" + marks(keys) + "]::text[]" +
                RECENT + " LIMIT 20", args.toArray());
        }
        // Demo H2 has no GIN. Parse one matching row at a time and stop as soon as the list fills.
        return db.jdbc.query("SELECT w.id,w.title,w.year,w.venue,w.lifecycle_state,w.details_json " + CITING + RECENT,
            (ResultSetExtractor<List<Map<String,Object>>>) rs -> {
                var result = new ArrayList<Map<String,Object>>();
                while (result.size() < 20 && rs.next()) {
                    var refs = json.readTree(rs.getString("details_json")).path("paperAccess").path("references");
                    for (var ref : refs) {
                        String doi = ref.path("doi").asText("").strip();
                        String key = doi.isEmpty() ? "o:" + ref.path("openAlexId").asText("").strip()
                            : "d:" + ImportService.normalizeDoi(doi);
                        if (!keys.contains(key)) continue;
                        var row = new LinkedHashMap<String,Object>();
                        row.put("id", rs.getString("id"));
                        row.put("title", rs.getString("title"));
                        row.put("year", rs.getObject("year"));
                        row.put("venue", rs.getString("venue"));
                        row.put("lifecycleState", rs.getString("lifecycle_state"));
                        result.add(row);
                        break;
                    }
                }
                return result;
            }, paper.scope().toArray());
    }

    // The graph and its exported table must point to a concrete entry of the citing paper.
    // Do not infer edges from titles, similar papers, author overlap or external citation counts.
    Map<String,Object> evidence(Map<String,Object> work,long release,int page) {
        var paper=new Paper(work.get("id").toString(),release,((Number)work.get("contentRevision")).longValue(),
            Boolean.TRUE.equals(work.get("simulated")),Objects.toString(work.get("doi"),""),"");
        var keys=referenceKeys(paper);
        if(keys.isEmpty()) return Map.of("total",0,"items",List.of(),"matchable",false);
        var args=paper.scope();
        String sql="SELECT w.id,w.title,w.year,w.lifecycle_state,w.revision,w.details_json " + CITING;
        long count=0;
        if(postgres) {
            String indexed=CITING+" AND academic_reference_keys(w.details_json) && ARRAY["+marks(keys)+"]::text[]";
            args.addAll(keys);
            count=db.count("SELECT COUNT(*) "+indexed,args.toArray());
            sql="SELECT w.id,w.title,w.year,w.lifecycle_state,w.revision,w.details_json "+indexed;
            args.add(page*20);
        }
        final long indexedCount=count;
        return db.jdbc.query(sql+RECENT+(postgres?" LIMIT 20 OFFSET ?":""),
            (ResultSetExtractor<Map<String,Object>>) rs -> {
                var result=new ArrayList<Map<String,Object>>();
                int matched=0;
                while(rs.next()) {
                    var data=json.readTree(rs.getString("details_json")).path("paperAccess");
                    int number=0;
                    for(var ref:data.path("references")) {
                        number++;
                        String doi=ref.path("doi").asText("").strip();
                        String key=doi.isEmpty()?"o:"+ref.path("openAlexId").asText("").strip():"d:"+ImportService.normalizeDoi(doi);
                        if(!keys.contains(key)) continue;
                        if(!postgres && (++matched<=page*20 || result.size()==20)) break;
                        var row=new LinkedHashMap<String,Object>();
                        row.put("id",rs.getString("id"));
                        row.put("title",rs.getString("title"));
                        row.put("year",rs.getObject("year"));
                        row.put("contentRevision",rs.getLong("revision"));
                        row.put("lifecycleState",rs.getString("lifecycle_state"));
                        row.put("identifier",key.substring(2));
                        row.put("source",data.path("referencesSource").asText(""));
                        row.put("evidenceUrl",data.path("referencesEvidenceUrl").asText(""));
                        row.put("position",number);
                        result.add(row);
                        break;
                    }
                }
                return Map.of("items",result,"total",postgres?indexedCount:matched,"matchable",true);
            },args.toArray());
    }

    private static String marks(Collection<?> values) {
        return String.join(",", Collections.nCopies(values.size(), "?"));
    }

    // Read a bounded shortlist from each indexed signal. Prefer verified author links, then fields,
    // themes and publication venue. Similar names alone are never evidence of a shared author.
    private List<Map<String,Object>> related(Paper paper) {
        var result = new LinkedHashMap<String,Map<String,Object>>();
        var people = db.rows("""
            SELECT scholar_id FROM contributor_revision WHERE work_id=? AND revision=? AND scholar_id IS NOT NULL
            """, paper.id, paper.revision);
        add(result, paper, people, "同一作者", "contributor_revision c", "c.revision", "c.scholar_id",
            "c.scholar_id,c.institution_id,c.work_id,c.revision", " AND c.role='AUTHOR'");
        if (result.size() < 6) {
            var fields = db.rows("SELECT field_name FROM work_field_revision WHERE work_id=? AND revision=?",
                paper.id, paper.revision);
            if (fields.isEmpty()) fields = db.rows("""
                SELECT field_name FROM paper_enrichment WHERE work_id=? AND work_revision=?
                    AND published_revision<=? AND field_name IS NOT NULL
                """, paper.id, paper.revision, paper.release);
            add(result, paper, fields, "同一研究领域", "work_field_revision c", "c.revision", "c.field_name",
                "c.field_name,c.work_id,c.revision", "");
            add(result, paper, fields, "同一研究领域", "paper_enrichment c", "c.work_revision", "c.field_name",
                "c.field_name,c.published_revision,c.work_id,c.work_revision", """
                    AND c.published_revision<=?
                    AND NOT EXISTS (SELECT 1 FROM work_field_revision f WHERE f.work_id=c.work_id AND f.revision=c.work_revision)
                    """, paper.release);
        }
        if (result.size() < 6) {
            var themes = db.rows("""
                SELECT t.theme FROM paper_theme t JOIN paper_enrichment e
                ON e.work_id=t.work_id AND e.work_revision=t.work_revision
                WHERE t.work_id=? AND t.work_revision=? AND e.published_revision<=? AND t.theme<>'unknown'
                """, paper.id, paper.revision, paper.release);
            add(result, paper, themes, "相同研究主题",
                "paper_theme c JOIN paper_enrichment e ON e.work_id=c.work_id AND e.work_revision=c.work_revision",
                "c.work_revision", "c.theme", "c.theme,c.work_id,c.work_revision", " AND e.published_revision<=?", paper.release);
        }
        if (result.size() < 6 && !paper.venue.isBlank()) {
            add(result, paper, List.of(Map.of("venue", AdvancedSearchIndex.key(paper.venue))), "相同发表载体",
                "work_search_value c", "c.revision", "c.value_key", "c.value_key,c.work_id,c.revision", " AND c.field_name='venue'");
        }
        return List.copyOf(result.values());
    }

    private void add(Map<String,Map<String,Object>> result, Paper paper, List<Map<String,Object>> matches,
                     String reason, String relation, String revision, String field, String order,
                     String condition, Object... parameters) {
        if (matches.isEmpty() || result.size() >= 6) return;
        var args = paper.scope();
        for (var match : matches) args.add(match.values().iterator().next());
        Collections.addAll(args, parameters);
        // Join fragments and ordering are internal constants. All catalog values are parameters.
        var rows = db.rows("""
            SELECT w.id,w.title,w.year,w.venue FROM %s
            JOIN work_revision w ON w.id=c.work_id AND w.revision=%s
            WHERE w.lifecycle_state='ACTIVE' AND %s AND %s IN (%s) %s
            ORDER BY %s LIMIT 24
            """.formatted(relation, revision, VISIBLE, field, marks(matches), condition, order), args.toArray());
        rows.sort(Comparator.comparingInt((Map<String,Object> row) -> row.get("year") instanceof Number n ? n.intValue() : 0)
            .reversed().thenComparing(row -> row.get("id").toString()));
        for (var row : rows) {
            row.put("reason", reason);
            result.putIfAbsent(row.get("id").toString(), row);
            if (result.size() >= 6) break;
        }
    }
}
