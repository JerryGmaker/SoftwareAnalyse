package cn.edu.group2.academic;

import java.util.*;
import java.util.regex.*;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.*;
import org.springframework.util.*;
import org.springframework.web.bind.annotation.*;

/** Local, explainable bilingual concept vectors. Deliberately opt-in ranking, never a hard filter. */
@RestController
class ConceptIndex {
    static final String MODEL="course-zh-en-concepts-v1";
    private static final int CANDIDATE_LIMIT=10000;
    private final Db db;
    private final CatalogService catalog;
    private final boolean enabled;
    private static final List<Pattern> DIMENSIONS=SearchExpansion.concepts().stream().map(group->
        Pattern.compile(group.stream().map(term->term.matches("^[a-zA-Z].*")?
            "(?<![a-z0-9])"+Pattern.quote(term)+"(?![a-z0-9])":Pattern.quote(term))
            .collect(java.util.stream.Collectors.joining("|")),Pattern.CASE_INSENSITIVE)).toList();

    ConceptIndex(Db db,CatalogService catalog,@Value("${app.search.concepts-enabled:true}") boolean enabled) {
        this.db=db; this.catalog=catalog; this.enabled=enabled;
    }

    static String weights(String title,String body) {
        var values=new StringBuilder(DIMENSIONS.size());
        for(var pattern:DIMENSIONS) {
            int value=pattern.matcher(title).find()?4:0;
            if(pattern.matcher(body).find()) value++;
            values.append((char)('0'+value));
        }
        return values.toString();
    }

    static double cosine(String a,String b) {
        if(a.length()!=b.length()) return 0;
        int aa=0,bb=0,dot=0;
        for(int i=0;i<a.length();i++) {
            int x=a.charAt(i)-'0', y=b.charAt(i)-'0';
            aa+=x*x; bb+=y*y; dot+=x*y;
        }
        return dot==0?0:dot/Math.sqrt((double)aa*bb);
    }

    // Only committed works are visible. A failed/racing batch is picked up again next tick.
    @Scheduled(fixedDelayString="${app.search.concept-delay-ms:3000}",initialDelay=5000)
    public void refresh() {
        if(!enabled) return;
        try {
            var rows=db.rows("""
                SELECT w.id,w.revision,w.title,w.abstract_text FROM work_revision w
                WHERE w.type='PAPER' AND w.lifecycle_state<>'DELETED'
                    AND NOT EXISTS (SELECT 1 FROM search_concept_vector v
                        WHERE v.work_id=w.id AND v.revision=w.revision AND v.model=?)
                ORDER BY w.revision DESC,w.id LIMIT 300
                """,MODEL);
            if(rows.isEmpty()) return;
            db.jdbc.batchUpdate("INSERT INTO search_concept_vector(work_id,revision,model,weights) VALUES(?,?,?,?)",
                rows.stream().map(row->new Object[]{row.get("id"),row.get("revision"),MODEL,
                    weights(row.get("title").toString(),Objects.toString(row.get("abstractText"),""))}).toList());
        } catch(DataAccessException unavailable) {
            LoggerFactory.getLogger(ConceptIndex.class).warn("Concept index batch unavailable, will resume on next cycle");
        }
    }

    private record Candidate(String id,String title,Integer year,String doi,String lifecycleState) {
        Candidate(Map<String,Object> row) {
            this(row.get("id").toString(),row.get("title").toString(),(Integer)row.get("year"),
                Objects.toString(row.get("doi"),""),Objects.toString(row.get("lifecycleState"),""));
        }
    }

    private record VectorHit(Candidate item,double similarity) {}
    private record Hit(Candidate item, Integer keywordRank, Integer conceptRank, double score) {}
    private record Result(long revision,String mode,String note,List<Hit> items) {}
    private Result fallback(long revision,String reason,List<Hit> hits) {
        return new Result(revision,"keyword",reason,hits.stream().limit(10).toList());
    }

    @GetMapping("/api/works/hybrid")
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    @SuppressWarnings("unchecked")
    public Object hybrid(@RequestParam MultiValueMap<String,String> parameters) {
        var params=new LinkedMultiValueMap<String,String>(parameters);
        boolean rerank=SearchCriteria.bool(params,"rerank",false);
        params.remove("rerank");params.set("page","0");params.set("size","50");params.set("sort","relevance");
        var query=catalog.requestQuery(params);
        if(query.q().isBlank()) throw ApiException.bad("请先输入关键词");
        var keyword=catalog.searchPreferredExact(query);
        var candidates=new LinkedHashMap<String,Candidate>();
        var lexical=new LinkedHashMap<String,Integer>();
        var baseline=new ArrayList<Hit>();
        for(var row:(List<Map<String,Object>>)keyword.get("items")) {
            var item=new Candidate(row);
            int pos=lexical.size()+1;
            candidates.put(item.id,item);lexical.put(item.id,pos);
            baseline.add(new Hit(item,pos,null,1.0/(60+pos)));
        }
        long revision=query.revision();
        if(!enabled) return fallback(revision,"语义索引已关闭，显示关键词结果。",baseline);
        if(SearchIntent.identifier(query.q()) || Boolean.TRUE.equals(keyword.get("exactLookup")))
            return fallback(revision,"精确编号或题名优先，不参与重排。",baseline);
        String target=weights(query.q(),"");
        if(cosine(target,target)==0) return fallback(revision,"本地概念表未覆盖该问题，显示关键词结果。",baseline);
        params.remove("q");params.remove("variant");params.set("revision",Long.toString(revision));
        var hard=catalog.filter(catalog.requestQuery(params));
        var args=new ArrayList<Object>();args.add(MODEL);args.addAll(hard.args());
        List<Map<String,Object>> records;
        try {
            records=db.rows("""
                SELECT w.id,w.title,w.year,w.doi,w.lifecycle_state,v.weights FROM work_revision w
                LEFT JOIN search_concept_vector v ON v.work_id=w.id AND v.revision=w.revision AND v.model=?
                WHERE w.type='PAPER' AND %s LIMIT %d
                """.formatted(hard.sql(),CANDIDATE_LIMIT+1),args.toArray());
        } catch(DataAccessException ex) {
            return fallback(revision,"索引暂不可用，显示关键词结果。",baseline);
        }
        if(records.size()>CANDIDATE_LIMIT) return fallback(revision,"匹配范围超过 10,000 篇，请缩小范围后再试。",baseline);
        var hits=new ArrayList<VectorHit>();
        for(var row:records) {
            String vector=(String)row.get("weights");
            if(vector==null || vector.length()!=target.length()) return fallback(revision,"索引仍在生成，暂时显示关键词结果。",baseline);
            if(vector.chars().anyMatch(ch->ch!='0' && ch!='1' && ch!='4' && ch!='5'))
                return fallback(revision,"索引值异常，显示关键词结果。",baseline);
            double similarity=cosine(target,vector);
            if(similarity>0) hits.add(new VectorHit(new Candidate(row),similarity));
        }
        var semantic=new HashMap<String,Integer>();
        // Equal concept weights contain no new ordering information. Preserve stronger
        // lexical evidence before using the stable catalogue ID for a final tie break.
        hits.stream().sorted(Comparator.comparingDouble(VectorHit::similarity).reversed()
            .thenComparingInt(hit->lexical.getOrDefault(hit.item.id,Integer.MAX_VALUE))
            .thenComparing(hit->hit.item.id)).limit(50).forEach(hit->{
                candidates.put(hit.item.id,hit.item);semantic.put(hit.item.id,semantic.size()+1);
            });
        var ranked=candidates.values().stream().map(item->{
            Integer word=lexical.get(item.id),concept=semantic.get(item.id);
            double score=(word==null?0:1.0/(60+word))+(concept==null?0:1.0/(60+concept));
            if(rerank&&item.title.toLowerCase(Locale.ROOT).contains(query.q())) score+=.005;
            return new Hit(item,word,concept,score);
        }).sorted(Comparator.comparingDouble(Hit::score).reversed().thenComparing(hit->hit.item.id)).limit(10).toList();
        return new Result(revision,"hybrid","双语概念向量与关键词各取前 50 项，按倒数排名融合。"+(rerank?"另对题名命中加权。":""),ranked);
    }
}
