package cn.edu.group2.academic;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import jakarta.annotation.PreDestroy;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.github.benmanes.caffeine.cache.*;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.ObjectMapper;

@Service
public class CatalogService {
    private static final int MAX_OFFSET=10_000;
    private final Db db;
    private final ObjectMapper json;
    private final SearchIndexService index;
    private final PaperAccessService papers;
    private final WorkIdentity identities;
    private final ScholarDirectoryService scholars;
    private final InstitutionDirectoryService institutionDirectory;
    private final CatalogReleaseService releases;
    private final JournalRankingService rankings;
    private final boolean postgres;
    private final int statisticsInlineLimit;
    private final TransactionTemplate catalogReadTransaction;
    private final TransactionTemplate statisticsReadTransaction;
    private final ExecutorService searchWorker=backgroundWorker("catalog-search");
    private final ExecutorService statisticsWorker=backgroundWorker("catalog-statistics");

    private static ExecutorService backgroundWorker(String name) {
        return new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(2),
            Thread.ofPlatform().daemon().name(name).factory());
    }
    private record SearchRequest(Query query,boolean preferred) {}
    private final Set<SearchRequest> pendingSearches=ConcurrentHashMap.newKeySet();
    private final Cache<SearchRequest,Map<String,Object>> backgroundSearches=Caffeine.newBuilder().maximumSize(32)
        .expireAfterWrite(Duration.ofMinutes(2)).build();
    private final Cache<SearchRequest,Boolean> failedSearches=Caffeine.newBuilder().maximumSize(32).expireAfterWrite(Duration.ofSeconds(30)).build();
    private final Set<Query> pendingStatistics=ConcurrentHashMap.newKeySet();
    private final Cache<Query,Boolean> failedStatistics=Caffeine.newBuilder().maximumSize(64).expireAfterWrite(Duration.ofSeconds(30)).build();
    private final Cache<Query,Map<String,Object>> overviewCache=Caffeine.newBuilder().maximumSize(64).expireAfterAccess(Duration.ofMinutes(10)).build();
    private final Cache<Query,Map<String,Object>> searchCache=Caffeine.newBuilder().maximumSize(256).expireAfterAccess(Duration.ofMinutes(5)).build();
    private final Cache<Query,Optional<Map<String,Object>>> exactCache=Caffeine.newBuilder().maximumSize(128).expireAfterWrite(Duration.ofMinutes(3)).build();
    private final Cache<SearchRequest,Optional<Map<String,Object>>> quickCache=Caffeine.newBuilder().maximumSize(96).expireAfterWrite(Duration.ofMinutes(2)).build();
    private final Cache<Filter,List<Map<String,Object>>> facetCache=Caffeine.newBuilder().maximumSize(256).expireAfterAccess(Duration.ofMinutes(5)).build();
    private final Cache<Query,Map<String,Object>> statsCache=Caffeine.newBuilder().maximumSize(64).expireAfterAccess(Duration.ofMinutes(10)).build();
    private final Cache<Query,Map<String,Object>> optionCache=Caffeine.newBuilder().maximumSize(16).expireAfterAccess(Duration.ofMinutes(10)).build();
    public CatalogService(Db db,ObjectMapper json,SearchIndexService index,PaperAccessService papers,WorkIdentity identities,ScholarDirectoryService scholars,InstitutionDirectoryService institutionDirectory,CatalogReleaseService releases,JournalRankingService rankings,
                          PlatformTransactionManager transactions,@Value("${app.statistics.inline-limit:10000}") int statisticsInlineLimit) {
        this.statisticsInlineLimit=statisticsInlineLimit;
        catalogReadTransaction=new TransactionTemplate(transactions);
        catalogReadTransaction.setReadOnly(true);
        catalogReadTransaction.setIsolationLevel(Isolation.REPEATABLE_READ.value());
        catalogReadTransaction.setTimeout(120);
        statisticsReadTransaction=new TransactionTemplate(transactions,catalogReadTransaction);
        statisticsReadTransaction.setTimeout(330);
        this.db=db;this.json=json;this.index=index;this.papers=papers;this.identities=identities;this.scholars=scholars;this.institutionDirectory=institutionDirectory;this.releases=releases;this.rankings=rankings;
        this.postgres=Boolean.TRUE.equals(db.jdbc.execute((ConnectionCallback<Boolean>) connection ->
            "PostgreSQL".equals(connection.getMetaData().getDatabaseProductName())));
    }
    @PreDestroy void stopWorkers() {searchWorker.shutdownNow();statisticsWorker.shutdownNow();}

    public record Query(String q,String type,String scholar,String institution,String field,Integer from,Integer to,
                        String dataset,String sort,int page,int size,long revision,boolean excludeRetracted,SearchCriteria criteria) {
        Query(String q,String type,String scholar,String institution,String field,Integer from,Integer to,String dataset,String sort,int page,int size,long revision,boolean excludeRetracted) {this(q,type,scholar,institution,field,from,to,dataset,sort,page,size,revision,excludeRetracted,SearchCriteria.legacy(type,scholar,institution,field));}
        Query(String q,String type,String scholar,String institution,String field,Integer from,Integer to,String dataset,String sort,int page,int size,long revision) {this(q,type,scholar,institution,field,from,to,dataset,sort,page,size,revision,false);}
        Query withoutRetracted(boolean exclude) {return new Query(q,type,scholar,institution,field,from,to,dataset,sort,page,size,revision,exclude,criteria);}
    }
    Query query(String q,String type,String scholar,String institution,String field,Integer from,Integer to,String dataset,String sort,int page,int size,Long revision) {
        q=q==null?"":q.strip().toLowerCase(Locale.ROOT);
        if(q.length()>500||page<0||size<1||size>100) throw ApiException.bad("关键词最多 500 字，每页 1 到 100 条，页码不能为负");
        if((long)page*size>MAX_OFFSET) throw ApiException.bad("分页深度不超过 10,000 条，按当前每页条数最多浏览到第 "+(MAX_OFFSET/size+1)+" 页。请缩小检索范围。");
        if(!Set.of("","PAPER","PATENT","PROJECT","AWARD").contains(type)||!Set.of("real","demo").contains(dataset)||!Set.of("relevance","year","year_asc","citations","title").contains(sort)) throw ApiException.bad("类型、数据集或排序不受支持");
        SearchTerms.query(q);
        if((from!=null&&(from<1000||from>2200))||(to!=null&&(to<1000||to>2200))||(from!=null&&to!=null&&from>to)) throw ApiException.bad("年份范围不合法");
        long version=releases.resolve(revision);
        return new Query(q,type,scholar,institution,field,from,to,dataset,sort,page,size,version);
    }
    Query query(String q,SearchCriteria criteria,Integer from,Integer to,String dataset,String sort,int page,int size,Long revision) {
        var base=query(q,"","","","",from,to,dataset,sort,page,size,revision);
        if(base.q().isBlank()&&!criteria.variants().isEmpty()) throw ApiException.bad("扩展检索需要原始关键词");
        return new Query(base.q(),single(criteria.types()),single(criteria.scholars()),single(criteria.institutions()),single(criteria.fields()),from,to,dataset,sort,page,size,base.revision(),false,criteria);
    }
    Query requestQuery(org.springframework.util.MultiValueMap<String,String> parameters) {
        return query(SearchCriteria.scalar(parameters,"q",""),SearchCriteria.from(parameters),SearchCriteria.integer(parameters,"from",null),SearchCriteria.integer(parameters,"to",null),SearchCriteria.scalar(parameters,"dataset","real"),SearchCriteria.scalar(parameters,"sort","relevance"),SearchCriteria.integer(parameters,"page",0),SearchCriteria.integer(parameters,"size",10),SearchCriteria.revision(parameters)).withoutRetracted(SearchCriteria.bool(parameters,"excludeRetracted",false));
    }
    private static String single(List<String> values) {return values.size()==1?values.getFirst():"";}
    record RequestedPage(Query query,Map<String,Object> hit) {}

    // Resolve the revision even for a cache hit. Never accept a previously resolved Query
    // here: old releases can expire or be reclaimed between requests.
    RequestedPage requestPage(org.springframework.util.MultiValueMap<String,String> filters,
                              boolean preferred,boolean quick) {
        var query=requestQuery(filters);
        SearchTrace.mark("validate");
        var snapshot=cachedSnapshot(query,preferred,quick);
        return new RequestedPage(query,snapshot==null?null:withCurrentConflicts(query,snapshot));
    }

    private static boolean usesExactLookup(Query query) {
        return !query.q().isBlank() && query.criteria().variants().isEmpty()
            && FederatedPaperSearch.requestedArxivId(query.q()).isEmpty();
    }

    // Only reuse completed public snapshots. Preserve quick/async/exact precedence.
    // In particular an absent exact entry is not evidence that there is no exact hit.
    private Map<String,Object> cachedSnapshot(Query query,boolean preferred,boolean quick) {
        var request=new SearchRequest(query,preferred);
        if(quick) {
            var found=quickCache.getIfPresent(request);
            if(found==null) return null;
            if(found.isPresent()) return found.get();
        }
        var background=backgroundSearches.getIfPresent(request);
        if(background!=null) return background;
        if(pendingSearches.contains(request)||failedSearches.getIfPresent(request)!=null) return null;
        if(preferred && usesExactLookup(query)) {
            var exact=exactCache.getIfPresent(query);
            if(exact==null) return null;
            if(exact.isPresent()) return exact.get();
        }
        return searchCache.getIfPresent(query);
    }
    record Filter(String sql,List<Object> args) {}
    private record Keywords(List<String> terms,List<SearchExpansion.Alternative> alternatives,String arxiv) {
        static Keywords from(Query query) {
            String arxiv=FederatedPaperSearch.requestedArxivId(query.q());
            if(!arxiv.isEmpty()&&query.criteria().variants().isEmpty()) return new Keywords(List.of(),List.of(),arxiv);
            var original=SearchTerms.query(query.q());
            return new Keywords(original,SearchExpansion.alternatives(query.q(),original,query.criteria().variants()),"");
        }
    }
    static String exactKey(String query) {return query.replaceFirst("^(https?://(dx\\.)?doi\\.org/|doi:\\s*)","");}
    Filter filter(Query q) {return filter(q,Keywords.from(q));}
    private Filter filter(Query q,Keywords keywords) {
        boolean current=postgres
            && Objects.equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(),Isolation.REPEATABLE_READ.value())
            && q.revision()==releases.resolve(null);
        StringBuilder sql=new StringBuilder(current?"w.valid_to IS NULL":"w.revision<=? AND (w.valid_to IS NULL OR w.valid_to>?)");
        sql.append(" AND w.simulated=? AND w.lifecycle_state<>'DELETED'");
        List<Object> args=new ArrayList<>();
        if(!current) Collections.addAll(args,q.revision(),q.revision());
        args.add(q.dataset().equals("demo"));
        sql.append(" AND NOT EXISTS(SELECT 1 FROM work_merge m WHERE m.source_id=w.id AND m.revision<=?)");args.add(q.revision());
        if(q.excludeRetracted()) sql.append(" AND w.lifecycle_state<>'RETRACTED'");
        if(!q.q().isBlank()) appendKeywords(sql,args,q,keywords);
        var criteria=q.criteria();appendIn(sql,args,"w.type",criteria.types());
        boolean fulltext=Boolean.TRUE.equals(criteria.openFulltext());
        if(!criteria.booleanQuery().isEmpty()) {
            var expression=BooleanSearch.parse(criteria.booleanQuery(),postgres);
            String predicate=expression.sql();
            if(postgres) {
                if(fulltext&&!expression.complement()) {
                    // For selective Boolean matches, check the link after the posting set narrows the candidates.
                    predicate="""
                        SELECT hit.work_id,hit.revision FROM (%s) hit
                        CROSS JOIN LATERAL (
                            SELECT 1 FROM work_revision link WHERE link.id=hit.work_id AND link.revision=hit.revision
                                AND %s OFFSET 0
                        ) verified
                        """.formatted(predicate,PaperAccessService.postgresFulltextPredicate("link."));
                    fulltext=false;
                }
                predicate="(w.id,w.revision) IN ("+predicate+")";
            }
            sql.append(" AND ").append(predicate);args.addAll(expression.arguments());
        }
        if(fulltext) sql.append(" AND ").append(postgres?PaperAccessService.postgresFulltextPredicate("w."):"w.oa_fulltext=TRUE");
        if(!criteria.ccfTier().isEmpty()) {
            var venues=CcfSoftwareJournals.venues(criteria.ccfTier());
            sql.append(" AND w.type='PAPER' AND (w.id,w.revision) IN (SELECT v.work_id,v.revision FROM work_search_value v WHERE v.field_name='venue' AND v.value_key IN (").append(marks(venues)).append("))");
            args.addAll(venues);
        }
        JournalRankingService.appendFilter(sql,args,"JCR",criteria.jcr(),q.revision());
        JournalRankingService.appendFilter(sql,args,"CAS",criteria.cas(),q.revision());
        var titlePhrases=ResearchTopics.titlePhrases(criteria.topic());
        if(!titlePhrases.isEmpty()) {
            sql.append(" AND w.type='PAPER' AND (");
            sql.append(String.join(" OR ",Collections.nCopies(titlePhrases.size(),"LOWER(REPLACE(w.title,'-',' ')) LIKE ?")));
            sql.append(")");
            titlePhrases.forEach(phrase->args.add("%"+phrase+"%"));
        }
        var selectedInstitutions=criteria.institutions().stream().map(id->institutionDirectory.canonical(id,q.revision())).distinct().toList();
        if(q.from()!=null) {sql.append(" AND w.year>=?");args.add(q.from());}
        if(q.to()!=null) {sql.append(" AND w.year<=?");args.add(q.to());}
        if(!criteria.fields().isEmpty()) {
            var named=criteria.fields().stream().filter(field->!field.equals(FieldTaxonomyService.UNCLASSIFIED)).toList();
            sql.append(" AND (");boolean unclassified=criteria.fields().contains(FieldTaxonomyService.UNCLASSIFIED);
            String localFields="SELECT 1 FROM work_field_revision f WHERE f.work_id=w.id AND f.revision=w.revision";
            String sourceFields="SELECT 1 FROM paper_enrichment p WHERE "+paperEnrichmentJoin(q.revision())+" AND p.field_name IS NOT NULL";
            if(unclassified) sql.append("NOT EXISTS(").append(localFields).append(") AND NOT EXISTS(").append(sourceFields).append(")");
            if(!named.isEmpty()) {
                if(unclassified) sql.append(" OR ");
                sql.append("EXISTS(").append(localFields).append(" AND ");
                appendFieldMatch(sql,args,"f.field_name",named,q);
                sql.append(") OR (NOT EXISTS(").append(localFields).append(") AND EXISTS(").append(sourceFields).append(" AND ");
                appendFieldMatch(sql,args,"p.field_name",named,q);
                sql.append("))");
            }
            sql.append(")");
        }
        boolean person=!criteria.scholars().isEmpty()||!criteria.author().isEmpty();
        if(!criteria.author().isEmpty()) sql.append(" AND w.type='PAPER'");
        if(person) {
            sql.append(" AND EXISTS(SELECT 1 FROM contributor_revision c WHERE c.work_id=w.id AND c.revision=w.revision");appendIn(sql,args,"c.scholar_id",criteria.scholars());
            if(!criteria.author().isEmpty()) {
                sql.append(" AND c.role='AUTHOR' AND LOWER(c.name) LIKE ? ESCAPE '!'");
                args.add(containsLiteral(criteria.author()));
            }
            if(!criteria.institutions().isEmpty()&&criteria.institutionScope().equals("same_contribution")) {
                sql.append(" AND (").append(InstitutionSql.canonical("c.institution_id",q.revision())).append(" IN (").append(marks(selectedInstitutions)).append(") OR EXISTS(SELECT 1 FROM contributor_affiliation_revision ca WHERE ca.work_id=c.work_id AND ca.revision=c.revision AND ca.position=c.position AND ").append(InstitutionSql.canonical("ca.institution_id",q.revision())).append(" IN (").append(marks(selectedInstitutions)).append(")))");args.addAll(selectedInstitutions);args.addAll(selectedInstitutions);
            }
            sql.append(")");
        }
        if(!criteria.institutions().isEmpty()&&(!person||criteria.institutionScope().equals("any_contribution"))) {
            sql.append(" AND EXISTS(SELECT 1 FROM work_institution_revision i WHERE i.work_id=w.id AND i.revision=w.revision");appendIn(sql,args,InstitutionSql.canonical("i.institution_id",q.revision()),selectedInstitutions);sql.append(")");
        }
        // Source records describe the paper as a whole. Never assign their institutions to an individual author.
        if(!criteria.sourceInstitution().isEmpty()) {
            sql.append("""
                 AND w.type='PAPER' AND EXISTS (
                    SELECT 1 FROM paper_enrichment pe
                    JOIN paper_source_institution si ON si.work_id=pe.work_id AND si.work_revision=pe.work_revision
                    WHERE pe.work_id=w.id AND pe.work_revision=w.revision AND pe.published_revision<=?
                        AND (LOWER(si.name) LIKE ? ESCAPE '!' OR LOWER(si.institution_key)=?)
                )
                """);
            Collections.addAll(args,q.revision(),containsLiteral(criteria.sourceInstitution()),criteria.sourceInstitution().toLowerCase(Locale.ROOT));
        }
        if(!criteria.oa().isEmpty()) {sql.append(" AND w.type='PAPER'");appendIn(sql,args,"w.oa_status",criteria.oa());}
        appendProjection(sql,args,"venue",criteria.venues());appendProjection(sql,args,"publisher",criteria.publishers());
        for(var entry:criteria.attributes().entrySet()) appendProjection(sql,args,entry.getKey(),entry.getValue());
        return new Filter(sql.toString(),args);
    }
    private static String paperEnrichmentJoin(long revision) {
        return "p.work_id=w.id AND p.work_revision=w.revision AND p.published_revision<="+revision;
    }
    private static void appendFieldMatch(StringBuilder sql,List<Object> args,String column,List<String> names,Query q) {
        sql.append("(").append(column).append(" IN (").append(marks(names)).append(")");
        args.addAll(names);
        if(q.criteria().includeDescendants()) {
            sql.append(" OR EXISTS(SELECT 1 FROM field_taxonomy_closure tc WHERE tc.revision=(SELECT MAX(tr.revision) FROM field_taxonomy_release tr WHERE tr.revision<=?) AND tc.descendant=")
                .append(column).append(" AND tc.ancestor IN (").append(marks(names)).append("))");
            args.add(q.revision());
            args.addAll(names);
        }
        sql.append(")");
    }
    private void appendKeywords(StringBuilder sql,List<Object> args,Query q,Keywords keywords) {
        if(!keywords.arxiv().isEmpty()) {
            // Check the paper's own DOI or OA links. A reference to this preprint is not a match.
            String id=keywords.arxiv();
            String doi="10.48550/arxiv."+id;
            if (postgres) {
                // Probe only the identifiers, then apply the caller's version and visibility filters.
                sql.append("""
                     AND w.type='PAPER' AND w.id IN (
                        SELECT p.id FROM work_revision p WHERE p.doi=?
                        AND p.revision<=? AND (p.valid_to IS NULL OR p.valid_to>?)
                        UNION ALL SELECT a.work_id FROM work_identifier_alias a
                            WHERE a.identifier_value=? AND a.revision<=?
                        UNION ALL SELECT p.id FROM work_revision p WHERE p.type='PAPER' AND p.oa_status='OPEN'
                            AND academic_arxiv_ids(p.details_json) @> ARRAY[?]::text[]
                            AND p.revision<=? AND (p.valid_to IS NULL OR p.valid_to>?)
                     )
                    """);
                Collections.addAll(args,doi,q.revision(),q.revision(),doi,q.revision(),id,q.revision(),q.revision());
                return;
            }
            String url="https?://arxiv[.]org/(abs|pdf|html)/"+id.replace(".","[.]")+"(v[1-9][0-9]{0,3})?([.]pdf)?";
            sql.append("""
                 AND w.type='PAPER' AND (LOWER(w.doi)=?
                    OR EXISTS(SELECT 1 FROM work_identifier_alias a WHERE a.work_id=w.id AND a.revision<=? AND a.identifier_value=?)
                    OR (w.oa_status='OPEN' AND
                """);
            Collections.addAll(args,doi,q.revision(),doi);
            sql.append("REGEXP_LIKE(w.details_json,?,'i')");
            args.add("\"(oaLandingPage|oaPdfUrl)\"\\s*:\\s*\""+url+"\"");
            sql.append("))");
            return;
        }
        String exact=exactKey(q.q());
        if(postgres) {
            sql.append("""
                 AND (w.id,w.revision) IN (
                    SELECT exact_work.id,exact_work.revision FROM work_revision exact_work
                    WHERE LOWER(COALESCE(exact_work.doi,''))=? OR LOWER(COALESCE(exact_work.identifier,''))=?
                    UNION ALL
                    SELECT alias_work.id,alias_work.revision FROM work_identifier_alias a
                    JOIN work_revision alias_work ON alias_work.id=a.work_id
                    WHERE a.revision<=? AND a.identifier_value=?
                """);
        } else {
            // H2's planner handles the broad graph scopes better with the original disjunction.
            sql.append(" AND (LOWER(COALESCE(w.doi,''))=? OR LOWER(COALESCE(w.identifier,''))=? OR EXISTS(SELECT 1 FROM work_identifier_alias a WHERE a.work_id=w.id AND a.revision<=? AND a.identifier_value=?)");
        }
        args.add(exact);args.add(exact);args.add(q.revision());args.add(exact);
        if(!keywords.terms().isEmpty()) {
            appendTermCandidates(sql,args,keywords.terms());
            for(var alternative:keywords.alternatives()) appendTermCandidates(sql,args,alternative.terms());
        }
        sql.append(")");
    }
    private void appendTermCandidates(StringBuilder sql,List<Object> args,List<String> terms) {
        if(postgres&&terms.size()>1) {
            // Limit each posting probe so selecting an anchor stays cheap for common words.
            sql.append(" UNION ALL ").append("""
                SELECT lead.work_id,lead.revision
                FROM (
                    SELECT word.term FROM (VALUES %s) AS word(term)
                    ORDER BY (SELECT COUNT(*) FROM (
                        SELECT 1 FROM search_term sample WHERE sample.term=word.term LIMIT 32768
                    ) AS hits),word.term
                    LIMIT 1
                ) AS anchor
                CROSS JOIN LATERAL (
                    SELECT st.work_id,st.revision FROM search_term st
                    WHERE st.term=anchor.term AND (
                        SELECT COUNT(*) FROM search_term matched
                        WHERE matched.work_id=st.work_id AND matched.revision=st.revision
                            AND matched.term IN (%s)
                    )=?
                    OFFSET 0
                ) AS lead
                """.formatted(String.join(",",Collections.nCopies(terms.size(),"(CAST(? AS VARCHAR(120)))")),marks(terms)));
            args.addAll(terms);args.addAll(terms);args.add(terms.size());
        } else {
            sql.append(postgres?" UNION ALL ":" OR (w.id,w.revision) IN (")
                .append("SELECT st.work_id,st.revision FROM search_term st WHERE st.term IN (")
                .append(marks(terms)).append(")");
            args.addAll(terms);
            if(terms.size()>1) {
                sql.append(" GROUP BY st.work_id,st.revision HAVING COUNT(*)=?");args.add(terms.size());
            }
            if(!postgres) sql.append(")");
        }
    }
    private static String marks(Collection<?> values) {return String.join(",",Collections.nCopies(values.size(),"?"));}
    private static String containsLiteral(String text) {
        return "%"+text.toLowerCase(Locale.ROOT).replace("!","!!").replace("%","!%").replace("_","!_")+"%";
    }
    private static void appendIn(StringBuilder sql,List<Object> args,String column,List<String> values) {if(values.isEmpty()) return;sql.append(" AND ").append(column).append(" IN (").append(marks(values)).append(")");args.addAll(values);}
    private static void appendProjection(StringBuilder sql,List<Object> args,String field,List<String> terms) {
        if(terms.isEmpty()) return;
        sql.append(" AND EXISTS(SELECT 1 FROM work_search_value sv WHERE sv.work_id=w.id AND sv.revision=w.revision AND sv.field_name=? AND (");args.add(field);
        for(int i=0;i<terms.size();i++) {if(i>0) sql.append(" OR ");sql.append("sv.value_key LIKE ? ESCAPE '!'");args.add(containsLiteral(AdvancedSearchIndex.key(terms.get(i))));}
        sql.append("))");
    }
    void requireAvailable(Query q) {releases.requireAvailable(q.revision());}
    Map<String,Object> pendingSearch(Query query,boolean preferred) {
        var request=new SearchRequest(query,preferred);
        var result=backgroundSearches.getIfPresent(request);
        if(result!=null) {
            requireAvailable(query);
            return withCurrentConflicts(query,result);
        }
        if(pendingSearches.contains(request)) return searchProgress(query,"PROCESSING");
        if(failedSearches.getIfPresent(request)!=null) return searchProgress(query,"FAILED");
        return null;
    }
    Map<String,Object> deferSearch(Query query,boolean preferred) {
        var request=new SearchRequest(query,preferred);
        if(pendingSearches.add(request)) {
            try {
                searchWorker.execute(()->finishSearch(request));
            } catch(RejectedExecutionException ex) {
                pendingSearches.remove(request);
                throw new ApiException(429,"BUSY","宽范围查询任务较多，请稍后重试。");
            }
        }
        return searchProgress(query,"PROCESSING");
    }
    private void finishSearch(SearchRequest request) {
        var query=request.query();
        try {
            var result=catalogReadTransaction.execute(status->request.preferred()?searchPreferredExact(query):search(query));
            backgroundSearches.put(request,result);
        } catch(RuntimeException ex) {
            failedSearches.put(request,true);
            LoggerFactory.getLogger(getClass()).warn("Background catalog search failed at revision {}",query.revision(),ex);
        } finally {
            pendingSearches.remove(request);
        }
    }
    private static Map<String,Object> searchProgress(Query query,String state) {
        return Map.of("revision",query.revision(),"dataset",query.dataset(),"searchStatus",state);
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> search(Query q) {requireAvailable(q);return withCurrentConflicts(q,searchCache.get(q,this::loadSearch));}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> searchPreferredExact(Query q) {
        if(!usesExactLookup(q)) return search(q);
        requireAvailable(q);
        var match=exactTitleOrIdentifier(q);
        return withCurrentConflicts(q,match==null?searchCache.get(q,this::loadSearch):match);
    }
    private static Query withoutKeywords(Query q) {
        return new Query("",q.type(),q.scholar(),q.institution(),q.field(),q.from(),q.to(),q.dataset(),q.sort(),q.page(),q.size(),q.revision(),q.excludeRetracted(),q.criteria());
    }
    private Map<String,Object> exactTitleOrIdentifier(Query q) {
        return exactCache.get(q,key->Optional.ofNullable(loadExact(key))).orElse(null);
    }
    private Map<String,Object> loadExact(Query q) {
        var lookup=withoutKeywords(q);
        var base=filter(lookup);
        var args=new ArrayList<>(base.args());
        String key=exactKey(q.q());
        String title=postgres?"MD5(LOWER(exact_work.title))=MD5(?) AND LOWER(exact_work.title)=?":"LOWER(exact_work.title)=?";
        if(postgres) args.add(q.q());
        Collections.addAll(args,q.q(),key,key,key,q.revision());
        var exact=new Filter(base.sql()+"""
             AND (w.id,w.revision) IN (
                SELECT exact_work.id,exact_work.revision FROM work_revision exact_work
                WHERE (%s) OR LOWER(COALESCE(exact_work.doi,''))=?
                    OR LOWER(COALESCE(exact_work.identifier,''))=?
                UNION ALL SELECT v.id,v.revision FROM work_identifier_alias a JOIN work_revision v ON v.id=a.work_id
                    WHERE a.identifier_value=? AND a.revision<=?
             )
            """.formatted(title),args);
        var matches=searchCatalog(lookup,exact,Keywords.from(lookup),true);
        if(((Number)matches.get("total")).longValue()==0) return null;
        matches.put("filters",q);
        matches.put("exactLookup",true);
        if(q.sort().equals("relevance")) matches.put("orderDescription","精确题名或标识匹配，同组内按最新收录排序");
        return matches;
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> quickSearch(Query q,boolean preferred) {
        if(!postgres||!q.sort().equals("relevance")||!q.criteria().booleanQuery().isEmpty()
            ||!q.criteria().variants().isEmpty()||!FederatedPaperSearch.requestedArxivId(q.q()).isEmpty()
            ||!SearchExpansion.questionTerms(q.q()).isEmpty()) return null;
        requireAvailable(q);
        var snapshot=quickCache.get(new SearchRequest(q,preferred),key->Optional.ofNullable(loadQuick(key.query(),key.preferred()))).orElse(null);
        return snapshot==null?null:withCurrentConflicts(q,snapshot);
    }
    private Map<String,Object> loadQuick(Query q,boolean preferred) {
        var terms=SearchTerms.query(q.q());
        if(!q.q().isBlank()&&terms.isEmpty()) return null;
        if(preferred&&!q.q().isBlank()) {
            var exact=exactTitleOrIdentifier(q);
            if(exact!=null) return exact;
        }
        var scope=filter(withoutKeywords(q));
        var args=new ArrayList<>(scope.args());
        List<Map<String,Object>> rows;
        boolean browseByYear=q.criteria().types().size()==1&&(q.from()!=null||q.to()!=null);
        SearchTrace.mark("candidate");
        if(terms.isEmpty()) {
            Collections.addAll(args,q.size()+1,(long)q.page()*q.size());
            String order=(browseByYear?"w.year DESC,":"")+"w.revision DESC,w.id DESC";
            rows=unrankedPage(scope,RESULT_COLUMNS,order,args);
        } else {
            rows=quickKeywordPage(q,scope,terms);
            if(rows.isEmpty()&&q.page()==0) return null;
        }
        boolean hasMore=rows.size()>q.size();
        if(hasMore) rows=rows.subList(0,q.size());
        SearchTrace.mark("rank");
        decorateSearchRows(rows,List.of(),q.revision());
        SearchTrace.mark("hydrate");
        var result=new LinkedHashMap<String,Object>();
        result.put("items",rows);
        result.put("quickSearch",true);
        result.put("hasMore",hasMore);
        result.put("page",q.page());
        result.put("size",q.size());
        result.put("revision",q.revision());
        result.put("dataset",q.dataset());
        result.put("effectiveFilters",q.criteria());
        result.put("orderDescription",terms.isEmpty()?(browseByYear?"按发表年份和目录版本倒序":"按目录版本倒序"):"在有界词项候选中按相关度排序");
        var suggestions=SearchExpansion.disambiguationSuggestions(q.q());
        if(!suggestions.isEmpty()) result.put("searchSuggestions",suggestions);
        return result;
    }
    private List<Map<String,Object>> quickKeywordPage(Query q,Filter scope,List<String> terms) {
        String anchor=terms.stream().max(Comparator.comparingInt(String::length).thenComparing(Comparator.naturalOrder())).orElseThrow();
        var args=new ArrayList<Object>(List.of(anchor,q.revision(),q.revision(),q.dataset().equals("demo")));
        args.addAll(terms);
        args.add(terms.size());
        args.addAll(scope.args());
        Collections.addAll(args,q.size()+1,(long)q.page()*q.size());
        return db.rows("""
            WITH candidates AS MATERIALIZED (
                SELECT t.work_id,t.revision FROM search_term t
                WHERE t.term=? AND t.revision<=? AND EXISTS (
                    SELECT 1 FROM search_document d
                    WHERE d.work_id=t.work_id AND d.revision=t.revision AND (d.valid_to IS NULL OR d.valid_to>?)
                        AND d.simulated=? AND d.searchable
                )
                ORDER BY t.work_id,t.revision LIMIT 384
            ), page AS MATERIALIZED (
                SELECT w.id,w.revision,score.weight AS relevance_score
                FROM candidates c
                CROSS JOIN LATERAL (
                    SELECT SUM(t.weighted_tf) AS weight FROM search_term t
                    WHERE t.work_id=c.work_id AND t.revision=c.revision AND t.term IN (%s)
                    HAVING COUNT(*)=?
                ) score
                JOIN work_revision w ON w.id=c.work_id AND w.revision=c.revision
                WHERE %s
                ORDER BY score.weight DESC,w.id LIMIT ? OFFSET ?
            )
            SELECT %s,page.relevance_score,0 AS exact_match FROM page
            JOIN work_revision w ON w.id=page.id AND w.revision=page.revision
            ORDER BY page.relevance_score DESC,w.id
            """.formatted(marks(terms),scope.sql(),RESULT_COLUMNS),args.toArray());
    }
    private Map<String,Object> loadSearch(Query q) {
        var keywords=Keywords.from(q);
        return searchCatalog(q,filter(q,keywords),keywords,true);
    }
    Map<String,Object> search(Query q,Filter f) {requireAvailable(q);return withCurrentConflicts(q,searchCatalog(q,f,Keywords.from(q),false));}
    private List<Map<String,Object>> facets(Filter f) {
        return db.rows("SELECT w.type,COUNT(*) AS count FROM work_revision w WHERE "+f.sql()+" GROUP BY w.type ORDER BY w.type",f.args().toArray());
    }
    private static final String RESULT_COLUMNS="w.id,w.type,w.title,w.date_value,w.date_kind,w.date_precision,w.year,w.doi,w.identifier,w.identifier_type,w.authority,w.venue,w.citation_count,w.oa_status,w.simulated,w.lifecycle_state,w.primary_source_name,w.source_updated_at,w.abstract_text,w.details_json,w.revision AS content_revision";
    private Map<String,Object> searchCatalog(Query q,Filter f,Keywords keywords,boolean cacheFacets) {
        // Custom scopes can include live authorizations that change without publishing a catalog revision.
        SearchTrace.mark("candidate");
        var facets=cacheFacets?facetCache.get(f,this::facets):facets(f);
        SearchTrace.mark("count");
        long total=facets.stream().mapToLong(row->((Number)row.get("count")).longValue()).sum();
        boolean expressionOnly=q.q().isEmpty()&&!q.criteria().booleanQuery().isEmpty();
        var terms=expressionOnly?BooleanSearch.parse(q.criteria().booleanQuery()).positiveTerms():keywords.terms();
        boolean ranked=!terms.isEmpty();
        boolean expanded=total>0&&!keywords.alternatives().isEmpty();
        boolean bulk=postgres && !expressionOnly && !expanded && terms.size()==1 && total>=300;
        String postings="";
        String score="0.0",exact="0";
        var args=new ArrayList<Object>();
        var alternativeScores=new ArrayList<String>();
        var scoreColumns=new StringBuilder();
        if(ranked&&total>0) {
            if(expressionOnly) {
                score="COALESCE((SELECT SUM(t.weighted_tf) FROM search_term t WHERE t.work_id=w.id AND t.revision=w.revision AND t.term IN ("+marks(terms)+")),0.0)";
                args.addAll(terms);
            } else {
                boolean simulated=q.dataset().equals("demo");
                var ranking=index.ranking(q.revision(),simulated,terms,bulk);
                args.addAll(ranking.args());
                if(bulk) {
                    postings="WITH posting_scores AS ("+ranking.sql()+") ";
                    score="COALESCE(ps.bm25,0.0)";
                } else if(expanded) {
                    scoreColumns.append(",(").append(ranking.sql()).append(") AS original_score");
                    for(var alternative:keywords.alternatives()) {
                        String column="alternative_score_"+alternativeScores.size();
                        var alternativeRank=index.ranking(q.revision(),simulated,alternative.terms());
                        scoreColumns.append(",(").append(alternativeRank.sql()).append(") AS ").append(column);
                        args.addAll(alternativeRank.args());
                        alternativeScores.add("COALESCE(w."+column+",0.0)");
                    }
                } else {
                    score="COALESCE(("+ranking.sql()+"),0.0)";
                }
            }
        }
        if(!keywords.arxiv().isEmpty()) exact="1";
        else if(!q.q().isEmpty()) {exact="CASE WHEN LOWER(COALESCE(w.doi,''))=? OR LOWER(COALESCE(w.identifier,''))=? OR EXISTS(SELECT 1 FROM work_identifier_alias a WHERE a.work_id=w.id AND a.revision<=? AND a.identifier_value=?) THEN 1 ELSE 0 END";args.add(exactKey(q.q()));args.add(exactKey(q.q()));args.add(q.revision());args.add(exactKey(q.q()));}
        String order=switch(q.sort()) {
            case "citations" -> "w.citation_count DESC NULLS LAST,w.year DESC NULLS LAST,w.id";
            case "title" -> "w.title,w.id";
            case "year" -> "w.year DESC NULLS LAST,w.date_value DESC NULLS LAST,relevance_score DESC,w.id";
            case "year_asc" -> "w.year ASC NULLS LAST,w.date_value ASC NULLS LAST,relevance_score DESC,w.id";
            default -> ranked?"exact_match DESC,"+(expanded?"CASE WHEN w.original_score IS NULL THEN 1 ELSE 0 END,":"")+"relevance_score DESC,w.year DESC NULLS LAST,w.id":"w.created_at DESC,w.id";
        };
        args.addAll(f.args());args.add(q.size());args.add((long)q.page()*q.size());
        // Keep the usual single-query plan for searches that did not expand.
        String source=" FROM work_revision w "+(bulk?"LEFT JOIN posting_scores ps ON ps.work_id=w.id AND ps.revision=w.revision ":"")+"WHERE "+f.sql();
        String select=expanded
            ? "SELECT w.*,COALESCE(w.original_score,GREATEST("+String.join(",",alternativeScores)+")) AS relevance_score FROM (SELECT "+RESULT_COLUMNS+scoreColumns+","+exact+" AS exact_match"+source+") w"
            : "SELECT "+RESULT_COLUMNS+","+score+" AS relevance_score,"+exact+" AS exact_match"+source;
        var rows=total==0?new ArrayList<Map<String,Object>>():postgres&&!ranked&&q.q().isEmpty()
            ? unrankedPage(f,RESULT_COLUMNS,order,args)
            : db.rows(postings+select+" ORDER BY "+order+" LIMIT ? OFFSET ?",args.toArray());
        SearchTrace.mark("rank");
        decorateSearchRows(rows,expanded?keywords.alternatives():List.of(),q.revision());
        SearchTrace.mark("hydrate");
        var result=new LinkedHashMap<String,Object>();
        result.put("items",rows);result.put("total",total);result.put("page",q.page());result.put("size",q.size());result.put("revision",q.revision());result.put("dataset",q.dataset());result.put("filters",q);
        result.put("effectiveFilters",q.criteria());
        result.put("facets",facets);
        if(!keywords.arxiv().isEmpty()) result.put("arxivId",keywords.arxiv());
        result.put("ranking",expressionOnly?Map.of("algorithm","weighted-term-frequency","tokenizer",SearchTerms.VERSION):
            Map.of("algorithm",SearchIndexService.RULE_VERSION,"tokenizer",SearchTerms.VERSION,"k1",1.2,"b",0.75,"weightsStatus","baseline-needs-server-evaluation","exactIdentifierFirst",true,"expansion",SearchExpansion.VERSION));
        var suggestions=SearchExpansion.disambiguationSuggestions(q.q());
        if(!suggestions.isEmpty()) result.put("searchSuggestions",suggestions);
        result.put("orderDescription",q.sort().equals("relevance")&&q.q().isBlank()&&!ranked?"按最新收录排序":"按所选排序，同分按规范成果ID稳定排序；业务时间按成果类型解释，未知置后");
        result.put("taxonomyRevision",db.count("SELECT COALESCE(MAX(revision),0) FROM field_taxonomy_release WHERE revision<=?",q.revision()));
        return result;
    }
    private void decorateSearchRows(List<Map<String,Object>> rows,List<SearchExpansion.Alternative> alternatives,long revision) {
        for(var row:rows) {
            var raw=row.remove("detailsJson");
            if(raw!=null && "PAPER".equals(row.get("type"))) {
                var citation=PaperMetadata.citationFields(json.readTree(raw.toString()));
                if(!citation.isEmpty()) row.put("details",citation);
            }
            String abstractText=Objects.toString(row.remove("abstractText"),"");
            row.put("abstractSnippet",abstractText.substring(0,abstractText.offsetByCodePoints(0,Math.min(240,abstractText.codePointCount(0,abstractText.length())))));
            if(!alternatives.isEmpty()) explainExpansion(row,alternatives);
            attachCcfJournal(row);
        }
        if(!rows.isEmpty()) {
            var peopleArgs=new ArrayList<Object>();var pairs=new ArrayList<String>();
            for(var row:rows) {pairs.add("(c.work_id=? AND c.revision=?)");peopleArgs.add(row.get("id"));peopleArgs.add(row.get("contentRevision"));}
            var people=db.rows("SELECT c.*,i.name AS institution_name FROM contributor_revision c LEFT JOIN institution i ON i.id=c.institution_id WHERE "+String.join(" OR ",pairs)+" ORDER BY c.position",peopleArgs.toArray());
            attachAffiliationMatches(people,revision);
            for(var row:rows) row.put("contributors",people.stream().filter(p->p.get("workId").equals(row.get("id"))&&p.get("revision").equals(row.get("contentRevision"))).toList());
        }
    }
    private List<Map<String,Object>> unrankedPage(Filter f,String columns,String order,List<Object> args) {
        String pageOrder=order.replace("relevance_score DESC,","");
        return db.rows("""
            WITH page AS MATERIALIZED (
                SELECT w.id,w.revision FROM work_revision w WHERE %s ORDER BY %s LIMIT ? OFFSET ?
            )
            SELECT %s,0.0 AS relevance_score,0 AS exact_match FROM page
            JOIN work_revision w ON w.id=page.id AND w.revision=page.revision ORDER BY %s
            """.formatted(f.sql(),pageOrder,columns,pageOrder),args.toArray());
    }
    private static void explainExpansion(Map<String,Object> row,List<SearchExpansion.Alternative> alternatives) {
        boolean original=row.remove("originalScore")!=null||((Number)row.get("exactMatch")).intValue()!=0;
        String matched=null;
        double best=Double.NEGATIVE_INFINITY;
        for(int i=0;i<alternatives.size();i++) {
            if(row.remove("alternativeScore"+i) instanceof Number score&&score.doubleValue()>best) {
                best=score.doubleValue();
                matched=alternatives.get(i).query();
            }
        }
        if(!original&&matched!=null) row.put("expandedMatchQuery",matched);
    }
    private static void attachCcfJournal(Map<String,Object> row) {
        if(!"PAPER".equals(row.get("type"))) return;
        String tier=CcfSoftwareJournals.tier(Objects.toString(row.get("venue"),""));
        if(!tier.isEmpty()) row.put("ccfJournal",Map.of("tier",tier,"sourceUrl",CcfSoftwareJournals.SOURCE));
    }
    @SuppressWarnings("unchecked")
    private Map<String,Object> withCurrentConflicts(Query query,Map<String,Object> cached) {
        var rows=(List<Map<String,Object>>)cached.get("items");var flagged=new HashSet<String>();
        if(!rows.isEmpty()) {
            var args=new ArrayList<Object>(rows.stream().map(row->row.get("id")).toList());args.add(query.revision());
            for(var row:db.rows("SELECT DISTINCT work_id FROM metadata_conflict WHERE state='OPEN' AND work_id IN ("+marks(rows)+") AND COALESCE(observed_work_revision,base_revision)<=?",args.toArray())) flagged.add(row.get("workId").toString());
        }
        var result=new LinkedHashMap<>(cached);result.put("items",rows.stream().map(row->{var copy=new LinkedHashMap<>(row);copy.put("hasConflict",flagged.contains(row.get("id").toString()));return copy;}).toList());
        result.put("maxPage",MAX_OFFSET/query.size()); // zero-based, like the request's page parameter
        result.put("conflictAsOf",Db.now());result.put("conflictNotes","冲突提示为当前待复核状态，题录、排序和分类按目录版本读取");return result;
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> detail(String id,Long revision) {
        String requestedId=id;
        long v=releases.resolve(revision);
        id=identities.resolve(id,v);
        var row=db.one("SELECT * FROM work_revision WHERE id=? AND revision<=? AND (valid_to IS NULL OR valid_to>?)",id,v,v);
        if(row.get("lifecycleState").equals("DELETED")) throw new ApiException(410,"WORK_REMOVED","该成果已软删除；可重新检索或查看此前目录版本");
        long contentRevision=((Number)row.get("revision")).longValue();
        row.remove("canonicalKey");row.remove("searchText");row.remove("validTo");row.remove("oaFulltext");
        row.put("details",json.readValue(row.remove("detailsJson").toString(),Map.class));
        row.put("revision",v);row.put("contentRevision",contentRevision);
        if(!requestedId.equals(id)) {row.put("requestedId",requestedId);row.put("canonicalId",id);row.put("merged",true);}
        var contributors=db.rows("SELECT c.* FROM contributor_revision c WHERE c.work_id=? AND c.revision=? ORDER BY c.position",id,contentRevision);attachAffiliationMatches(contributors,v);row.put("contributors",contributors);
        var sources=db.rows("""
            SELECT s.id,s.source_name,s.source_key,s.source_url,s.checksum,s.fetched_at,s.source_updated_at
            FROM source_record s WHERE s.id IN (
                SELECT own.id FROM source_record own WHERE own.work_id=? AND own.revision<=?
                UNION ALL SELECT link.source_id FROM work_source_link link WHERE link.work_id=? AND link.revision<=?
            ) AND s.accepted=TRUE AND s.revision<=? ORDER BY s.fetched_at,s.id
            """,id,v,id,v,v);
        row.put("sources",sources);
        var fields=db.rows("SELECT field_name FROM work_field_revision WHERE work_id=? AND revision=? ORDER BY field_name",id,contentRevision);
        if("PAPER".equals(row.get("type"))) {
            var grades=rankings.forVenue(Objects.toString(row.get("venue"),""),v);
            if(!grades.isEmpty()) row.put("journalRankings",grades);
            var annotation=db.rows("""
                SELECT field_name,field_source FROM paper_enrichment WHERE work_id=? AND work_revision=? AND published_revision<=?
                """,id,contentRevision,v);
            if(!annotation.isEmpty()) {
                if(fields.isEmpty()&&annotation.getFirst().get("fieldName")!=null) fields=annotation;
                var themes=db.rows("SELECT theme FROM paper_theme WHERE work_id=? AND work_revision=? ORDER BY theme",id,contentRevision);
                row.put("paperThemes",themes.stream().map(theme->ResearchTopics.label(theme.get("theme").toString())).toList());
                row.put("sourceInstitutions",db.rows("""
                    SELECT institution_key AS id,name,source_url FROM paper_source_institution
                    WHERE work_id=? AND work_revision=? ORDER BY name,institution_key
                    """,id,contentRevision));
            }
        }
        row.put("fields",fields);
        var institutions=new LinkedHashMap<String,Map<String,Object>>();
        for(var source:db.rows("SELECT institution_id FROM work_institution_revision WHERE work_id=? AND revision=? ORDER BY institution_id",id,contentRevision)) {
            String raw=source.get("institutionId").toString(),canonical=institutionDirectory.canonical(raw,v);var profile=institutions.computeIfAbsent(canonical,key->{var value=new LinkedHashMap<>(institutionDirectory.profile(key,v));value.put("sourceIds",new ArrayList<String>());return value;});
            @SuppressWarnings("unchecked") var sourceIds=(List<String>)profile.get("sourceIds");sourceIds.add(raw);
        }
        row.put("institutions",new ArrayList<>(institutions.values()));
        if(row.get("type").equals("PAPER")) row.put("paperAccess",papers.read(row,sources));
        attachCcfJournal(row);
        return row;
    }
    private void attachAffiliationMatches(List<Map<String,Object>> people,long release) {
        if(people.isEmpty()) return;
        var versions=new LinkedHashMap<String,Map<String,Object>>();for(var person:people) versions.putIfAbsent(person.get("workId")+"/"+person.get("revision"),person);
        var args=new ArrayList<Object>();var conditions=new ArrayList<String>();
        for(var person:versions.values()) {conditions.add("(a.work_id=? AND a.revision=?)");args.add(person.get("workId"));args.add(person.get("revision"));}
        var grouped=new HashMap<String,List<Map<String,Object>>>();
        var profiles=new HashMap<String,Map<String,Object>>();
        for(var row:db.rows("SELECT a.work_id,a.revision,a.position,a.source_text,a.institution_id,i.name AS institution_name FROM contributor_affiliation_revision a JOIN institution i ON i.id=a.institution_id WHERE "+String.join(" OR ",conditions)+" ORDER BY a.position,a.source_hash",args.toArray())) {
            String key=row.get("workId")+"/"+row.get("revision")+"/"+row.get("position");
            var match=new LinkedHashMap<String,Object>();match.put("sourceText",row.get("sourceText"));match.put("institutionId",row.get("institutionId"));decorateInstitution(match,release,profiles);grouped.computeIfAbsent(key,k->new ArrayList<>()).add(match);
        }
        for(var person:people) {decorateInstitution(person,release,profiles);person.put("affiliationMatches",grouped.getOrDefault(person.get("workId")+"/"+person.get("revision")+"/"+person.get("position"),List.of()));}
    }
    private void decorateInstitution(Map<String,Object> row,long release,Map<String,Map<String,Object>> profiles) {
        String raw=Objects.toString(row.get("institutionId"),"");if(raw.isBlank()) return;
        var profile=profiles.computeIfAbsent(raw,key->institutionDirectory.profile(institutionDirectory.canonical(key,release),release));
        row.put("institutionName",profile.get("name"));row.put("canonicalInstitutionId",profile.get("id"));row.put("institutionState",profile.get("state"));
    }
    @org.springframework.transaction.annotation.Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Map<String,Object> stats(Query q) {
        requireAvailable(q);
        var scope=StatisticsTaskService.normalized(q,q.revision());
        var snapshots=db.rows("SELECT result_json FROM statistics_task WHERE snapshot_key=? AND state='SUCCESS' ORDER BY sequence_no DESC LIMIT 1",
            StatisticsTaskService.key(json,scope));
        if(!snapshots.isEmpty()) return json.readValue(snapshots.getFirst().get("resultJson").toString(), new tools.jackson.core.type.TypeReference<Map<String,Object>>() {});
        var ready=statsCache.getIfPresent(scope);
        if(ready!=null) return ready;
        var filter=filter(scope);
        var overview=overviewCache.get(scope,key->statisticsOverview(key,filter));
        var metrics=(Map<?,?>)overview.get("metrics");
        if(((Number)metrics.get("total")).longValue()<=statisticsInlineLimit)
            return statsCache.get(scope,key->aggregate(key,filter,overview));

        return scheduleStatistics(scope,overview);
    }
    Map<String,Object> pendingPublicStatistics(Query query) {
        var scope=StatisticsTaskService.normalized(query,query.revision());
        var ready=statsCache.getIfPresent(scope);
        if(ready!=null) return ready;
        var overview=overviewCache.getIfPresent(scope);
        if(pendingStatistics.contains(scope)) return statisticsProgress(scope,overview,"PROCESSING");
        if(failedStatistics.getIfPresent(scope)!=null) return statisticsProgress(scope,overview,"FAILED");
        return null;
    }
    Map<String,Object> deferStatistics(Query query) {
        var scope=StatisticsTaskService.normalized(query,query.revision());
        return scheduleStatistics(scope,overviewCache.getIfPresent(scope));
    }
    private Map<String,Object> scheduleStatistics(Query scope,Map<String,Object> overview) {
        if(failedStatistics.getIfPresent(scope)!=null) return statisticsProgress(scope,overview,"FAILED");
        if(pendingStatistics.add(scope)) {
            try {
                statisticsWorker.execute(()->computeStatistics(scope,overview));
            } catch(RejectedExecutionException ex) {
                pendingStatistics.remove(scope);
                return statisticsProgress(scope,overview,"BUSY");
            }
        }
        var ready=statsCache.getIfPresent(scope);
        return ready==null?statisticsProgress(scope,overview,"PROCESSING"):ready;
    }
    private void computeStatistics(Query scope,Map<String,Object> overview) {
        try {
            var result=statisticsReadTransaction.execute(status->{
                requireAvailable(scope);
                var filter=filter(scope);
                var base=overview==null?overviewCache.get(scope,key->statisticsOverview(key,filter)):overview;
                return aggregate(scope,filter,base,partial->overviewCache.put(scope,partial));
            });
            statsCache.put(scope,result);
        } catch(RuntimeException ex) {
            failedStatistics.put(scope,true);
            LoggerFactory.getLogger(getClass()).warn("Public statistics failed at revision {}",scope.revision(),ex);
        } finally {
            pendingStatistics.remove(scope);
        }
    }
    private static Map<String,Object> statisticsProgress(Query scope,Map<String,Object> overview,String state) {
        var result=overview==null?new LinkedHashMap<String,Object>():new LinkedHashMap<>(overview);
        result.put("revision",scope.revision());
        result.put("dataset",scope.dataset());
        result.put("statisticsStatus",state);
        result.put("notes",state.equals("FAILED")?"统计暂未完成，请稍后刷新。":
            overview==null?"正在计算目录统计概览。":overview.containsKey("coverage")?"正在计算热点。":"正在计算机构、领域、引用和热点。");
        for(String key:List.of("fields","institutions","citations","hotspots","hotspotTrend","hotspotBuckets")) result.putIfAbsent(key,List.of());
        return result;
    }
    @org.springframework.transaction.annotation.Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ,timeout=60)
    public Map<String,Object> freshStatistics(Query q) {
        requireAvailable(q);
        return aggregate(q,filter(q));
    }
    Map<String,Object> aggregate(Query q,Filter f) {
        return aggregate(q,f,statisticsOverview(q,f));
    }
    private Map<String,Object> statisticsOverview(Query q,Filter f) {
        var groups=db.rows("""
            SELECT w.type,w.year,COUNT(*) AS count,COUNT(w.citation_count) AS citation_known,
                COUNT(CASE WHEN w.oa_status='OPEN' THEN 1 END) AS open_papers,
                COUNT(CASE WHEN w.oa_status='UNKNOWN' THEN 1 END) AS oa_unknown
            FROM work_revision w WHERE %s GROUP BY w.type,w.year
            """.formatted(f.sql()),f.args().toArray());
        var types=new TreeMap<String,Long>();
        var years=new TreeMap<Integer,Long>(Comparator.nullsLast(Integer::compareTo));
        long total=0,citations=0,open=0,unknown=0;
        for(var group:groups) {
            long count=((Number)group.get("count")).longValue();
            String type=group.get("type").toString();
            types.merge(type,count,Long::sum);
            years.merge((Integer)group.get("year"),count,Long::sum);
            total+=count;
            if(type.equals("PAPER")) {
                citations+=((Number)group.get("citationKnown")).longValue();
                open+=((Number)group.get("openPapers")).longValue();
                unknown+=((Number)group.get("oaUnknown")).longValue();
            }
        }
        var annual=new ArrayList<Map<String,Object>>();
        years.forEach((year,count)->{
            var item=new LinkedHashMap<String,Object>();
            item.put("year",year);item.put("count",count);annual.add(item);
        });
        var result=new LinkedHashMap<String,Object>();
        result.put("revision",q.revision());result.put("dataset",q.dataset());
        result.put("metrics",Map.of("total",total,"papers",types.getOrDefault("PAPER",0L),"citationKnown",citations,
            "openPapers",open,"oaUnknown",unknown));
        result.put("types",types.entrySet().stream().map(item->Map.of("type",item.getKey(),"count",item.getValue())).toList());
        result.put("years",annual);
        return result;
    }
    private Map<String,Object> aggregate(Query q,Filter f,Map<String,Object> overview) {
        return aggregate(q,f,overview,partial->{});
    }
    private Map<String,Object> aggregate(Query q,Filter f,Map<String,Object> overview,
                                         java.util.function.Consumer<Map<String,Object>> progress) {
        var args=f.args().toArray();
        long revision=q.revision();
        var institutions=db.rows("""
            SELECT ranked.id,%s AS name,ranked.count FROM (
                SELECT COALESCE(im.canonical_id,wi.institution_id) AS id,COUNT(DISTINCT w.id) AS count
                FROM work_revision w JOIN work_institution_revision wi ON wi.work_id=w.id AND wi.revision=w.revision
                LEFT JOIN institution_identity_revision im ON im.institution_id=wi.institution_id
                    AND im.revision<=%d AND (im.valid_to IS NULL OR im.valid_to>%d)
                WHERE %s GROUP BY 1
            ) ranked ORDER BY ranked.count DESC,ranked.id
            """.formatted(InstitutionSql.name("ranked.id",revision),revision,revision,f.sql()),args);
        var rankedInstitutions=new HashMap<String,Map<String,Object>>();
        institutions.forEach(item->rankedInstitutions.put(item.get("id").toString(),item));
        if(!q.dataset().equals("demo")) {
            for(var institution:db.rows("""
                SELECT COALESCE(ir.id,i.institution_key) AS id,MIN(COALESCE(ir.name,i.name)) AS name,
                       MIN(i.source_url) AS source_url,COUNT(DISTINCT w.id) AS count
                FROM work_revision w JOIN paper_enrichment p ON %s
                JOIN paper_source_institution i ON i.work_id=p.work_id AND i.work_revision=p.work_revision
                LEFT JOIN institution_revision ir ON i.institution_key='ror:'||ir.ror_id AND ir.ror_id<>''
                    AND ir.state='ACTIVE' AND ir.revision<=%d AND (ir.valid_to IS NULL OR ir.valid_to>%d)
                WHERE %s AND NOT EXISTS (SELECT 1 FROM work_institution_revision wi WHERE wi.work_id=w.id AND wi.revision=w.revision)
                GROUP BY 1
                """.formatted(paperEnrichmentJoin(revision),revision,revision,f.sql()),args)) {
                var prior=rankedInstitutions.putIfAbsent(institution.get("id").toString(),institution);
                if(prior!=null) prior.put("count",((Number)prior.get("count")).longValue()+((Number)institution.get("count")).longValue());
            }
        }
        institutions=rankedInstitutions.values().stream().sorted(
            Comparator.<Map<String,Object>>comparingLong(item->((Number)item.get("count")).longValue()).reversed()
                .thenComparing(item->item.get("id").toString())).limit(100).toList();
        long previous=-1;int rank=0,position=0;
        for(var item:institutions) {position++;long count=((Number)item.get("count")).longValue();if(count!=previous)rank=position;previous=count;item.put("rank",rank);}
        var result=new LinkedHashMap<>(overview);
        result.put("generatedAt",Db.now());
        result.put("fields",db.rows("""
            SELECT COALESCE(f.field_name,p.field_name,'未分类') AS name,COUNT(*) AS count
            FROM work_revision w LEFT JOIN work_field_revision f ON f.work_id=w.id AND f.revision=w.revision
            LEFT JOIN paper_enrichment p ON %s
            WHERE %s GROUP BY 1 ORDER BY count DESC,name LIMIT 50
            """.formatted(paperEnrichmentJoin(revision),f.sql()),args));
        result.put("institutions",institutions);
        result.put("citations",db.rows("SELECT w.citation_source AS source,SUM(w.citation_count) AS count,COUNT(*) AS covered FROM work_revision w WHERE "+f.sql()+" AND w.type='PAPER' AND w.citation_count IS NOT NULL GROUP BY w.citation_source",args));
        var quality=db.one("""
            SELECT COUNT(*) AS total, COUNT(p.work_id) AS papers_enriched,
                COUNT(CASE WHEN p.field_name IS NULL AND NOT EXISTS(
                    SELECT 1 FROM work_field_revision wf WHERE wf.work_id=w.id AND wf.revision=w.revision) THEN 1 END) AS unclassified,
                COUNT(CASE WHEN NOT EXISTS(SELECT 1 FROM work_institution_revision wi WHERE wi.work_id=w.id AND wi.revision=w.revision)
                    AND NOT EXISTS(SELECT 1 FROM paper_source_institution pi WHERE pi.work_id=p.work_id AND pi.work_revision=p.work_revision)
                    THEN 1 END) AS institution_unmatched,
                COUNT(CASE WHEN w.abstract_text<>'' THEN 1 END) AS abstract_available
            FROM work_revision w LEFT JOIN paper_enrichment p ON %s WHERE %s
            """.formatted(paperEnrichmentJoin(revision),f.sql()),args);
        result.put("paperThemes",db.rows("""
            SELECT COALESCE(t.theme,'unknown') AS theme,COUNT(*) AS count
            FROM work_revision w JOIN paper_enrichment p ON %s
            LEFT JOIN paper_theme t ON t.work_id=p.work_id AND t.work_revision=p.work_revision
            WHERE %s GROUP BY 1 ORDER BY count DESC,theme
            """.formatted(paperEnrichmentJoin(revision),f.sql()),args).stream().map(item->Map.of(
                "theme",item.get("theme"),"name",ResearchTopics.label(item.get("theme").toString()),"count",item.get("count"))).toList());
        result.put("coverage",quality);
        progress.accept(new LinkedHashMap<>(result));
        CatalogHotspots.collect(db,f,result);
        result.put("notes","机构整计数、多领域分别按规范成果去重，分组之和不等于全库总量；引用按来源分组且未知不当作零；热点为标题/摘要词项的文档频次，同篇重复词只计一次，不是已确认学科或预测。年份为各类业务时间，未知单列。");
        return result;
    }
    public Object scholars(String q,String dataset) {
        return scholars(q,dataset,"","","profile",true,null,20,null);
    }
    public Object scholarsPage(String q,String dataset,int page,int size) {
        return scholars(q,dataset,"","","profile",true,page,size,null);
    }
    public Object scholars(String q,String dataset,String institution,String field,String fieldScope,boolean descendants,Integer page,int size,Long revision) {return scholars.search(q,dataset,institution,field,fieldScope,descendants,page,size,revision);}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Object referenceData() {return referenceData(null);}
    /** Restrict search choices to published works in this dataset. Directory editors still use referenceData. */
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> catalogOptions(Long revision,String dataset) {
        var scope=query("","","","","",null,null,dataset,"relevance",0,10,revision);
        return optionCache.get(scope,this::loadOptions);
    }
    private Map<String,Object> loadOptions(Query scope) {
        var f=filter(scope);
        long version=scope.revision();
        var institutions=db.rows("""
            SELECT matched.id,%s AS name FROM (
                SELECT DISTINCT %s AS id FROM work_institution_revision wi
                JOIN work_revision w ON w.id=wi.work_id AND w.revision=wi.revision WHERE %s
            ) matched ORDER BY name,matched.id
            """.formatted(InstitutionSql.name("matched.id",version),InstitutionSql.canonical("wi.institution_id",version),f.sql()),f.args().toArray());
        var fields=db.rows("""
            SELECT DISTINCT COALESCE(wf.field_name,p.field_name) AS name
            FROM work_revision w
            LEFT JOIN work_field_revision wf ON wf.work_id=w.id AND wf.revision=w.revision
            LEFT JOIN paper_enrichment p ON %s
            WHERE %s AND (wf.field_name IS NOT NULL OR p.field_name IS NOT NULL)
            ORDER BY name
            """.formatted(paperEnrichmentJoin(version),f.sql()),f.args().toArray());
        var sources=scope.dataset().equals("demo")?List.of():db.rows("""
            SELECT si.name,COUNT(DISTINCT w.id) AS count FROM work_revision w
            JOIN paper_enrichment p ON %s
            JOIN paper_source_institution si ON si.work_id=p.work_id AND si.work_revision=p.work_revision
            WHERE %s GROUP BY si.name ORDER BY count DESC,si.name LIMIT 100
            """.formatted(paperEnrichmentJoin(version),f.sql()),f.args().toArray());
        return Map.of("institutions",institutions,"fields",fields,"sourceInstitutions",sources,"revision",version,
            "dataset",scope.dataset(),"journalRankings",rankings.options(version));
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Object referenceData(Long revision) {
        long version=releases.resolve(revision);
        var institutions=new ArrayList<Object>();
        for(var row:db.rows("SELECT i.id FROM institution i LEFT JOIN institution_state s ON s.institution_id=i.id WHERE COALESCE(s.created_revision,0)<=? ORDER BY i.id",version)) {String id=row.get("id").toString();if(id.equals(institutionDirectory.canonical(id,version))) institutions.add(institutionDirectory.profile(id,version));}
        var fields=db.rows("SELECT f.field_name AS name FROM work_field_revision f JOIN work_revision w ON w.id=f.work_id AND w.revision=f.revision WHERE w.revision<=? AND (w.valid_to IS NULL OR w.valid_to>?) AND w.lifecycle_state<>'DELETED' AND NOT EXISTS(SELECT 1 FROM work_merge m WHERE m.source_id=w.id AND m.revision<=?) UNION SELECT sf.field_name AS name FROM scholar_field_revision sf WHERE sf.revision=(SELECT MAX(fs.revision) FROM scholar_field_set fs WHERE fs.scholar_id=sf.scholar_id AND fs.revision<=?) UNION SELECT name FROM paper_enrichment_field WHERE first_published_revision<=? ORDER BY name",version,version,version,version,version);
        return Map.of("institutions",institutions,"fields",fields,"revision",version);
    }
}
