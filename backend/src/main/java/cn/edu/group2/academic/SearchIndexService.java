package cn.edu.group2.academic;

import java.util.*;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.boot.*;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@Order(0)
public class SearchIndexService implements ApplicationRunner {
    public static final String RULE_VERSION="weighted-bm25-v1";
    private static final int VERIFY_PAGE_SIZE=2048;
    private static final int REPAIR_BATCH_SIZE=100;
    private final Db db;
    private final TransactionTemplate tx;
    private final AdvancedSearchIndex advanced;
    private final CatalogReleaseService releases;
    private record CorpusScope(long revision,boolean simulated) {}
    private record CorpusSize(double documents,double averageLength) {}
    private final Cache<CorpusScope,CorpusSize> corpusSizes=Caffeine.newBuilder().maximumSize(32).build();
    public SearchIndexService(Db db,PlatformTransactionManager manager,AdvancedSearchIndex advanced,CatalogReleaseService releases) {
        this.db=db;this.tx=new TransactionTemplate(manager);this.advanced=advanced;this.releases=releases;
        tx.setTimeout(30);
    }
    /** Caller holds publication lock and transaction: a failed index never publishes new metadata. */
    public void index(String workId,long revision) {
        var row=db.one("SELECT * FROM work_revision WHERE id=? AND revision=?",workId,revision);
        var tf=new TreeMap<String,Double>();var textTerms=new HashSet<String>();
        add(tf,textTerms,Objects.toString(row.get("title"),""),4,true);
        add(tf,textTerms,Objects.toString(row.get("abstractText"),""),1,true);
        add(tf,textTerms,Objects.toString(row.get("venue"),""),2,false);
        add(tf,textTerms,Objects.toString(row.get("doi"),"")+" "+Objects.toString(row.get("identifier"),""),6,false);
        for(var person:db.rows("SELECT name FROM contributor_revision WHERE work_id=? AND revision=?",workId,revision)) add(tf,textTerms,person.get("name").toString(),2.5,false);
        for(var field:db.rows("SELECT field_name FROM work_field_revision WHERE work_id=? AND revision=?",workId,revision)) add(tf,textTerms,field.get("fieldName").toString(),2,false);
        double length=Math.max(1,tf.values().stream().mapToDouble(Double::doubleValue).sum());
        db.update("DELETE FROM search_term WHERE work_id=? AND revision=?",workId,revision);
        db.update("DELETE FROM search_document WHERE work_id=? AND revision=?",workId,revision);
        db.update("""
            INSERT INTO search_document(work_id,revision,token_count,text_present,rule_version,simulated,searchable,valid_to)
            VALUES(?,?,?,?,?,?,?,?)
            """,workId,revision,length,!textTerms.isEmpty(),RULE_VERSION+"/"+SearchTerms.VERSION,
            row.get("simulated"),!"DELETED".equals(row.get("lifecycleState")),row.get("validTo"));
        // JDBC batching bounds round-trips; all postings remain in the caller's transaction.
        var batch=tf.entrySet().stream().map(e->new Object[]{workId,revision,e.getKey(),e.getValue(),textTerms.contains(e.getKey())&&SearchTerms.isHotspot(e.getKey())}).toList();
        db.jdbc.batchUpdate("INSERT INTO search_term VALUES(?,?,?,?,?)",batch);
        advanced.index(workId,revision);
    }
    private static void add(Map<String,Double> tf,Set<String> textTerms,String value,double weight,boolean text) {
        for(String term:SearchTerms.tokens(value)) {tf.merge(term,weight,Double::sum);if(text)textTerms.add(term);}
    }
    @Override public void run(ApplicationArguments arguments) {
        long through=releases.resolve(null);
        long floor=releases.firstAvailableRevision();
        long revision=-1;
        String id="";
        while(true) {
            var page=readIndexPage(floor,through,revision,id);
            var missing=page.stream().filter(row->row.get("textRevision")==null
                || !AdvancedSearchIndex.RULE_VERSION.equals(row.get("filterRule"))).toList();
            for(int start=0;start<missing.size();start+=REPAIR_BATCH_SIZE)
                repairBatch(missing.subList(start,Math.min(start+REPAIR_BATCH_SIZE,missing.size())));
            if(page.size()<VERIFY_PAGE_SIZE) return;
            var last=page.getLast();
            id=(String)last.get("id");
            revision=((Number)last.get("revision")).longValue();
        }
    }

    private List<Map<String,Object>> readIndexPage(long floor,long through,long revision,String id) {
        // Take the next bounded slice of immutable keys before checking its two index tables.
        return tx.execute(status->db.rows("""
            SELECT w.id,w.revision,
                (SELECT d.revision FROM search_document d WHERE d.work_id=w.id AND d.revision=w.revision) AS text_revision,
                (SELECT p.rule_version FROM work_search_projection p WHERE p.work_id=w.id AND p.revision=w.revision) AS filter_rule
            FROM (
                SELECT id,revision FROM work_revision
                WHERE revision>=? AND revision<=? AND (revision>? OR id>?)
                    AND (valid_to IS NULL OR valid_to>?)
                ORDER BY revision,id LIMIT ?
            ) w ORDER BY w.revision,w.id
            """,revision,through,revision,id,floor,VERIFY_PAGE_SIZE));
    }

    private void repairBatch(List<Map<String,Object>> rows) {
        tx.executeWithoutResult(status->{
            db.one("SELECT revision FROM catalog_release WHERE id=1 FOR UPDATE");
            long floor=releases.firstAvailableRevision();
            for(var row:rows) {
                String id=(String)row.get("id");
                long revision=((Number)row.get("revision")).longValue();
                var current=db.rows("""
                    SELECT (SELECT d.revision FROM search_document d WHERE d.work_id=w.id AND d.revision=w.revision) AS text_revision,
                        (SELECT p.rule_version FROM work_search_projection p WHERE p.work_id=w.id AND p.revision=w.revision) AS filter_rule
                    FROM work_revision w WHERE w.id=? AND w.revision=? AND (w.valid_to IS NULL OR w.valid_to>?)
                    """,id,revision,floor);
                if(current.isEmpty()) continue;
                var missing=current.getFirst();
                if(missing.get("textRevision")==null) index(id,revision);
                else if(!AdvancedSearchIndex.RULE_VERSION.equals(missing.get("filterRule"))) advanced.index(id,revision);
            }
        });
    }
    public record Ranking(String sql,List<Object> args) {}
    public Ranking ranking(long revision,boolean simulated,List<String> terms) {
        return ranking(revision,simulated,terms,false);
    }
    Ranking ranking(long revision,boolean simulated,List<String> terms,boolean bulk) {
        String marks=String.join(",",Collections.nCopies(terms.size(),"?"));
        String visible="d.revision<=? AND (d.valid_to IS NULL OR d.valid_to>?) AND d.simulated=? AND d.searchable AND NOT EXISTS(SELECT 1 FROM work_merge m WHERE m.source_id=d.work_id AND m.revision<=?)";
        var scope=List.<Object>of(revision,revision,simulated,revision);
        var population=corpusSizes.get(new CorpusScope(revision,simulated),ignored->{
            var row=db.one("SELECT COUNT(*) AS n,COALESCE(AVG(d.token_count),1) AS avg_length FROM search_document d WHERE "+visible,scope.toArray());
            return new CorpusSize(((Number)row.get("n")).doubleValue(),((Number)row.get("avgLength")).doubleValue());
        });
        var frequencyArgs=new ArrayList<Object>(terms);frequencyArgs.addAll(scope);
        var frequency=new HashMap<String,Long>();
        for(var row:db.rows("SELECT t.term,COUNT(*) AS df FROM search_term t WHERE t.term IN ("+marks+") AND EXISTS(SELECT 1 FROM search_document d WHERE d.work_id=t.work_id AND d.revision=t.revision AND "+visible+") GROUP BY t.term",frequencyArgs.toArray())) {
            frequency.put(row.get("term").toString(),((Number)row.get("df")).longValue());
        }
        // Compute full-corpus statistics once; H2 otherwise re-expands the grouped CTE per result row.
        double n=population.documents();var cases=new ArrayList<String>();var args=new ArrayList<Object>();
        for(String term:terms) {
            double df=frequency.getOrDefault(term,0L);
            cases.add("WHEN ? THEN CAST(? AS DOUBLE PRECISION)");
            args.add(term);
            args.add(Math.log(1.0+(n-df+0.5)/(df+0.5)));
        }
        // For a common single term avoid a correlated subquery per matching document.
        // (term,work_id,revision) is unique, so one posting is the complete BM25 sum.
        if(bulk) {
            if(terms.size()!=1) throw new IllegalArgumentException("Expected one term");
            args.add(population.averageLength());args.add(terms.getFirst());
            return new Ranking("""
                SELECT t.work_id,t.revision,(CASE t.term %s END)*(t.weighted_tf*2.2)
                    /(t.weighted_tf+1.2*(0.25+0.75*d.token_count/CAST(? AS DOUBLE PRECISION))) AS bm25
                FROM search_term t JOIN search_document d ON d.work_id=t.work_id AND d.revision=t.revision
                WHERE t.term=?
                """.formatted(String.join(" ",cases)),args);
        }
        String sql="""
            SELECT SUM((CASE t.term %s END)*(t.weighted_tf*2.2)
                /(t.weighted_tf+1.2*(0.25+0.75*d.token_count/CAST(? AS DOUBLE PRECISION))))
            FROM search_term t JOIN search_document d ON d.work_id=t.work_id AND d.revision=t.revision
            WHERE t.work_id=w.id AND t.revision=w.revision AND t.term IN (%s)
            HAVING COUNT(*)=?
            """.formatted(String.join(" ",cases),marks);
        args.add(population.averageLength());
        args.addAll(terms);
        args.add(terms.size());
        return new Ranking(sql,args);
    }
}
