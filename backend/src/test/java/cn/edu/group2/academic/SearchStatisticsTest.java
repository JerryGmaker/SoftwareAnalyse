package cn.edu.group2.academic;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties={
 "spring.datasource.url=${TEST_DB_URL:jdbc:h2:mem:search-stat-tests;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;NON_KEYWORDS=YEAR;DB_CLOSE_DELAY=-1}",
 "spring.datasource.username=${TEST_DB_USER:sa}","spring.datasource.password=${TEST_DB_PASSWORD:}",
 "app.demo=true","app.demo-count=64","management.server.port=0"})
class SearchStatisticsTest {
 @Autowired Db db;@Autowired ImportService imports;@Autowired CatalogService catalog;
 AuthService.Actor admin;
 @BeforeEach void setup() {var row=db.one("SELECT id FROM app_user WHERE username='admin'");admin=new AuthService.Actor(row.get("id").toString(),"admin","Admin","ADMIN");}
 String unique() {return UUID.randomUUID().toString();}
 long n(Map<String,Object> row,String key) {return ((Number)row.get(key)).longValue();}
 @SuppressWarnings("unchecked") List<Map<String,Object>> rows(Object value) {return (List<Map<String,Object>>)value;}
 ImportService.WorkInput paper(String key,String title,String text,String year,Integer citations,List<String> orgs,String field) {
  return new ImportService.WorkInput("PAPER",title,year,"10.77777/"+key,null,null,null,text,"Calibration",citations,citations==null?null:"TestCitation","UNKNOWN",true,key,"https://example.org/"+key,
   List.of(new ImportService.Contributor("S1","Alice","AUTHOR",orgs.isEmpty()?null:orgs.getFirst())),orgs,List.of(field),Map.of());
 }
 long publish(ImportService.WorkInput... values) {return n(imports.ingest(new ImportService.Batch(unique(),"RankFixture",List.of(values)),admin),"revision");}
 ImportService.WorkInput timedPaper(String key,String title,String field,long time) {
  var p=paper(key,title,"","2024",null,List.of(),field);
  return new ImportService.WorkInput(p.type(),p.title(),p.date(),p.doi(),p.identifier(),p.identifierType(),p.authority(),p.abstractText(),p.venue(),p.citationCount(),p.citationSource(),p.oaStatus(),p.simulated(),p.sourceKey(),p.sourceUrl(),p.contributors(),p.institutionIds(),p.fields(),p.details(),null,time);
 }
 CatalogService.Query q(String text,String field,String sort,int page,int size,long revision) {return catalog.query(text,"","","",field,null,null,"demo",sort,page,size,revision);}
 @Test void titleBoostAndStablePaginationAreComputedBeforeSlicing() {
  String field=unique(),a=unique(),b=unique();
  long revision=publish(paper(a,"saffronquasar","neutral","2020",null,List.of(),field),paper(b,"neutral","saffronquasar","2025",null,List.of(),field));
  var first=catalog.search(q("saffronquasar",field,"relevance",0,1,revision));var second=catalog.search(q("saffronquasar",field,"relevance",1,1,revision));
  assertEquals(2L,first.get("total"));var top=rows(first.get("items")).getFirst();var next=rows(second.get("items")).getFirst();
  assertEquals("10.77777/"+a,top.get("doi"));assertEquals("10.77777/"+b,next.get("doi"));
  assertTrue(((Number)top.get("relevanceScore")).doubleValue()>((Number)next.get("relevanceScore")).doubleValue());
  var repeated=new LinkedHashMap<>(catalog.search(q("saffronquasar",field,"relevance",0,1,revision)));var frozen=new LinkedHashMap<>(first);
  assertNotNull(repeated.remove("conflictAsOf"));frozen.remove("conflictAsOf");assertEquals(frozen,repeated);
 }
 @Test void quickResultsKeepFiltersAndPinnedPaginationWithoutAnExactCount() throws Exception {
  try(var connection=db.jdbc.getDataSource().getConnection()) {
   Assumptions.assumeTrue("PostgreSQL".equals(connection.getMetaData().getDatabaseProductName()));
  }
  String field=unique(),term="quick"+unique().replace("-",""),a=unique(),b=unique();
  long revision=publish(paper(a,term+" quartzantenna","", "2024",null,List.of(),field),
    paper(b,"Another "+term+" quartzantenna","", "2024",null,List.of(),field),
    paper(unique(),term+" quartzantenna","", "2024",null,List.of(),unique()),
    paper(unique(),term,"", "2024",null,List.of(),field));
  var query=q(term+" quartzantenna",field,"relevance",0,1,revision);
  var first=catalog.quickSearch(query,false);
  assertEquals(true,first.get("quickSearch"));
  assertEquals(true,first.get("hasMore"));
  assertFalse(first.containsKey("total"));
  assertEquals(2L,catalog.search(query).get("total"));
  publish(paper(unique(),term+" quartzantenna","", "2024",null,List.of(),field));
  var next=catalog.quickSearch(q(term+" quartzantenna",field,"relevance",1,1,revision),false);
  assertEquals(false,next.get("hasMore"));
  assertEquals(Set.of("10.77777/"+a,"10.77777/"+b),Set.of(
    rows(first.get("items")).getFirst().get("doi"),rows(next.get("items")).getFirst().get("doi")));
  assertEquals(revision,next.get("revision"));
  assertNull(catalog.quickSearch(q(term+" nonexistenttoken",field,"relevance",0,1,revision),false));
 }
 @Test void normalizedDoiIsExactEvenWhenAnotherAbstractRepeatsIt() {
  String field=unique(),key=unique();String doi="10.77777/"+key;
  long revision=publish(paper(key,"Unrelated exact publication","short","2020",null,List.of(),field),paper(unique(),"Other candidate",(doi+" ").repeat(15),"2026",null,List.of(),field));
  var result=catalog.search(q("https://doi.org/"+doi,field,"relevance",0,20,revision));
  assertEquals(doi,rows(result.get("items")).getFirst().get("doi"));assertEquals(1L,((Number)rows(result.get("items")).getFirst().get("exactMatch")).longValue());
 }
 @Test void bilingualTermsRankOriginalMatchesFirstAndExplainOnlyExpandedMatches() {
  String field=unique(),english=unique(),chinese=unique(),code=unique();
  long revision=publish(
    paper(english,"Microprobe odor detection","","2026",null,List.of(),field),
    paper(chinese,"气味检测","Microprobe odor detection","2020",null,List.of(),field),
    paper(code,"Code-smell detection with machine learning","","2025",null,List.of(),field),
    paper(unique(),"Odour detection using optical sensors","","2025",null,List.of(),field));
  var first=catalog.search(q("气味检测 microprobe",field,"relevance",0,1,revision));
  var next=catalog.search(q("气味检测 microprobe",field,"relevance",1,1,revision));
  var original=rows(first.get("items")).getFirst();
  var expanded=rows(next.get("items")).getFirst();
  assertEquals(2L,first.get("total"));
  assertEquals("10.77777/"+chinese,original.get("doi"));
  assertFalse(original.containsKey("expandedMatchQuery"));
  assertEquals("10.77777/"+english,expanded.get("doi"));
  assertEquals("odor detection microprobe",expanded.get("expandedMatchQuery"));
  assertFalse(expanded.containsKey("originalScore"));
  var odor=catalog.search(q("异味检测",field,"relevance",0,20,revision));
  assertEquals(3L,odor.get("total"));
  var metrics=(Map<?,?>)catalog.stats(q("异味检测",field,"relevance",0,20,revision)).get("metrics");
  assertEquals(3L,metrics.get("total"));
  assertEquals(List.of("气味检测","代码异味检测"),odor.get("searchSuggestions"));
  assertTrue(rows(odor.get("items")).stream().anyMatch(row->"odour detection".equals(row.get("expandedMatchQuery"))));
  var software=rows(catalog.search(q("代码异味检测 机器学习",field,"relevance",0,20,revision)).get("items"));
  assertEquals(1,software.size());
  assertEquals("10.77777/"+code,software.getFirst().get("doi"));
  assertEquals("code smell detection machine learning",software.getFirst().get("expandedMatchQuery"));
  assertEquals(List.of("气味检测","代码异味检测"),catalog.search(q("smell detection",field,"relevance",0,20,revision)).get("searchSuggestions"));
 }
 @Test void englishGlossarySearchFindsChineseAndCyrillicRemainsSearchable() {
  String field=unique();
  long revision=publish(
    paper(unique(),"面向安卓的代码坏味道检测","","2025",null,List.of(),field),
    paper(unique(),"Электронный нос для обнаружения запахов","","2025",null,List.of(),field));
  var chinese=rows(catalog.search(q("CODE-SMELL DETECTION",field,"title",0,20,revision)).get("items"));
  assertEquals(1,chinese.size());
  assertEquals("代码坏味道检测",chinese.getFirst().get("expandedMatchQuery"));
  var russian=rows(catalog.search(q("Электронный нос",field,"relevance",0,20,revision)).get("items"));
  assertEquals(1,russian.size());
  assertFalse(russian.getFirst().containsKey("expandedMatchQuery"));
 }
 @Test void localQuestionsKeepTechnicalQualifiersAndMatchBothLanguages() {
  String field=unique();
  long revision=publish(
    paper(unique(),"Mutation testing for Java unit testing","","2024",null,List.of(),field),
    paper(unique(),"Java 单元测试与变异测试","","2024",null,List.of(),field),
    paper(unique(),"Mutation testing and unit testing for Python","","2024",null,List.of(),field));
  for(String question:List.of("如何使用变异测试评估 Java 单元测试？","How can we use mutation testing to evaluate Java unit testing?")) {
   var query=q(question,field,"relevance",0,20,revision);
   var found=rows(catalog.search(query).get("items"));
   assertEquals(2,found.size());
   assertTrue(found.stream().allMatch(row->row.get("expandedMatchQuery").toString().contains("java")));
   assertEquals(2L,((Map<?,?>)catalog.stats(query).get("metrics")).get("total"));
  }
  assertEquals(List.of(),SearchExpansion.questionTerms("Java 单元测试"));
 }
 @Test void tokenizerPreservesIndependentSingleCharactersAndTechnicalWords() {
  assertEquals(List.of("甲","graph"),SearchTerms.query("甲 graph"));assertEquals(List.of("r","language"),SearchTerms.query("R language"));
  assertEquals(List.of("机器","器学","学习"),SearchTerms.query("机器学习"));assertEquals(List.of("c++"),SearchTerms.query("C++"));
  String field=unique();long revision=publish(paper(unique(),"甲 graph C++","","2025",null,List.of(),field),paper(unique(),"乙 graph C++","","2025",null,List.of(),field));
  assertEquals(1L,catalog.search(q("甲 graph",field,"relevance",0,20,revision)).get("total"));
  assertEquals(2L,catalog.search(q("C++",field,"relevance",0,20,revision)).get("total"));
  assertEquals(0L,catalog.search(q("%%%%",field,"relevance",0,20,revision)).get("total"));
 }
 @Test void statisticsUseDistinctWorksKnownZeroAndDocumentFrequency() {
  String field=unique();long revision=publish(paper(unique(),"Quasartopic quasartopic","quasartopic","2020",0,List.of("I1","I2"),field),
    paper(unique(),"Quasartopic","","2021",null,List.of("I1"),field),paper(unique(),"Different subject","",null,5,List.of("I2"),field));
  var stats=catalog.stats(q("",field,"relevance",0,20,revision));
  var metrics=(Map<String,Object>)stats.get("metrics");assertEquals(3,n(metrics,"total"));assertEquals(2,n(metrics,"citationKnown"));
  var orgs=rows(stats.get("institutions"));assertEquals(4,orgs.stream().mapToLong(i->n(i,"count")).sum());assertTrue(orgs.stream().allMatch(i->n(i,"rank")==1));
  var citation=rows(stats.get("citations")).getFirst();assertEquals(5,n(citation,"count"));assertEquals(2,n(citation,"covered"));
  var hot=rows(stats.get("hotspots")).stream().filter(h->h.get("term").equals("quasartopic")).findFirst().orElseThrow();
  assertEquals(2,n(hot,"count"));assertEquals(2.0/3,((Number)hot.get("share")).doubleValue(),1e-9);assertEquals(3L,stats.get("hotspotDenominator"));
  assertTrue(rows(stats.get("years")).stream().anyMatch(y->y.get("year")==null&&n(y,"count")==1));
  assertEquals(2,rows(stats.get("hotspotTrend")).stream().filter(h->h.get("term").equals("quasartopic")).count());
 }
 @Test void relevanceUsesIdTieBreakAndEmptyResultsHaveNoFalsePercentages() {
  String field=unique();long revision=publish(paper(unique(),"equalquasar","","2020",null,List.of(),field),paper(unique(),"equalquasar","","2020",null,List.of(),field));
  var data=rows(catalog.search(q("equalquasar",field,"relevance",0,20,revision)).get("items"));
  var ids=data.stream().map(i->i.get("id").toString()).toList();assertEquals(ids.stream().sorted().toList(),ids);
  String tag="mixed"+unique().replace("-","");long mixed=publish(paper(unique(),"同分检索 "+tag,"","2020",null,List.of(),field),paper(unique(),"同分检索 "+tag,"","2020",null,List.of(),field));
  var bilingual=rows(catalog.search(q("同分检索 "+tag,field,"relevance",0,20,mixed)).get("items"));var bilingualIds=bilingual.stream().map(i->i.get("id").toString()).toList();assertEquals(bilingualIds.stream().sorted().toList(),bilingualIds);
  assertEquals(((Number)bilingual.getFirst().get("relevanceScore")).doubleValue(),((Number)bilingual.getLast().get("relevanceScore")).doubleValue(),1e-12);
  var empty=catalog.stats(q("impossiblemissingterm",field,"relevance",0,20,revision));assertEquals(0L,empty.get("hotspotDenominator"));assertTrue(rows(empty.get("hotspots")).isEmpty());
 }
 @Test void configuredPageSizesKeepOneCatalogReleaseAndNeverOverlap() {
  String field=unique();var values=new ArrayList<ImportService.WorkInput>();
  for(int i=0;i<123;i++) values.add(paper(unique(),String.format(Locale.ROOT,"Paging%03d",i),"","2026",null,List.of(),field));
  long revision=publish(values.toArray(ImportService.WorkInput[]::new));
  List<String> baseline=rows(catalog.search(q("",field,"title",0,100,revision)).get("items")).stream().map(r->r.get("id").toString()).toList();
  for(int size:List.of(10,20,50,100)) {
   var ids=new ArrayList<String>();
   for(int page=0;(long)page*size<123;page++) {
    var result=catalog.search(q("",field,"title",page,size,revision));assertEquals(123L,result.get("total"));assertEquals(size,result.get("size"));assertEquals(revision,result.get("revision"));
    var items=rows(result.get("items"));assertEquals(Math.min(size,123-page*size),items.size());ids.addAll(items.stream().map(r->r.get("id").toString()).toList());
   }
   assertEquals(123,new HashSet<>(ids).size());assertEquals(baseline,ids.subList(0,100));
  }
  var first=values.getFirst();publish(paper(first.sourceKey(),"ZZZ moved after release","","2026",null,List.of(),field));
  assertEquals("Paging000",rows(catalog.search(q("",field,"title",0,10,revision)).get("items")).getFirst().get("title"));
  long latest=db.count("SELECT revision FROM catalog_release WHERE id=1");assertNotEquals(baseline.getFirst(),rows(catalog.search(q("",field,"title",0,10,latest)).get("items")).getFirst().get("id"));
  assertEquals(400,assertThrows(ApiException.class,()->q("",field,"title",0,101,revision)).status);
  assertEquals(400,assertThrows(ApiException.class,()->q("",field,"title",101,100,revision)).status);
 }
 @Test void scoresUseTheCompleteVersionedCorpusAndStayIdenticalAcrossPagesAndFilters() {
  String field=unique(),outside=unique(),a=unique(),b=unique(),first="amber"+unique().replace("-",""),second="violet"+unique().replace("-","");
  long revision=publish(paper(a,first+" "+second,"neutral","2020",null,List.of(),field),paper(b,first,second+" "+second,"2025",null,List.of(),field),paper(unique(),first+" "+second,"outside selected field","2024",null,List.of(),outside));
  String query=first+" "+second;
  var docs=db.rows("SELECT d.work_id,d.revision,d.token_count FROM search_document d JOIN work_revision v ON v.id=d.work_id AND v.revision=d.revision WHERE v.revision<=? AND (v.valid_to IS NULL OR v.valid_to>?) AND v.simulated=TRUE AND v.lifecycle_state<>'DELETED' AND NOT EXISTS(SELECT 1 FROM work_merge m WHERE m.source_id=v.id AND m.revision<=?)",revision,revision,revision);
  var lengths=new HashMap<String,Double>();for(var doc:docs)lengths.put(doc.get("workId")+"/"+doc.get("revision"),((Number)doc.get("tokenCount")).doubleValue());
  assertTrue(lengths.values().stream().allMatch(length->length>=1));double average=lengths.values().stream().mapToDouble(Double::doubleValue).average().orElse(1);var postings=db.rows("SELECT work_id,revision,term,weighted_tf FROM search_term WHERE term IN (?,?)",first,second).stream().filter(row->lengths.containsKey(row.get("workId")+"/"+row.get("revision"))).toList();
  var df=new HashMap<String,Long>();for(String term:List.of(first,second))df.put(term,postings.stream().filter(row->row.get("term").equals(term)).count());
  var all=rows(catalog.search(q(query,"","relevance",0,20,revision)).get("items"));
  for(int page=0;page<2;page++) {
   var item=rows(catalog.search(q(query,field,"relevance",page,1,revision)).get("items")).getFirst();double expected=0;String key=item.get("id")+"/"+item.get("contentRevision");
   for(var posting:postings)if(key.equals(posting.get("workId")+"/"+posting.get("revision"))) {double frequency=df.get(posting.get("term")),tf=((Number)posting.get("weightedTf")).doubleValue();expected+=Math.log(1+(lengths.size()-frequency+.5)/(frequency+.5))*(tf*2.2)/(tf+1.2*(.25+.75*lengths.get(key)/average));}
   assertEquals(expected,((Number)item.get("relevanceScore")).doubleValue(),1e-9);
   assertEquals(((Number)all.stream().filter(row->row.get("id").equals(item.get("id"))).findFirst().orElseThrow().get("relevanceScore")).doubleValue(),((Number)item.get("relevanceScore")).doubleValue(),1e-9);
  }
 }
 @Test void identifierAliasCanMatchWithoutAllTokensAndHistoricalTermsNeverCombineAcrossRevisions() {
  String field=unique(),target=unique(),alias="10.77777/alias"+unique().replace("-",""),query="https://doi.org/"+alias;
  long revision=publish(paper(target,"Exact alias target","neutral","2020",null,List.of(),field),paper(unique(),"Other text candidate",(query+" ").repeat(8),"2026",null,List.of(),field));
  String id=db.one("SELECT id FROM work WHERE doi=?","10.77777/"+target).get("id").toString();db.update("INSERT INTO work_identifier_alias(identifier_value,work_id,revision) VALUES(?,?,?)",alias,id,revision);
  var results=rows(catalog.search(q(query,field,"relevance",0,20,revision)).get("items"));assertEquals(2,results.size());assertEquals(id,results.getFirst().get("id"));assertEquals(1L,n(results.getFirst(),"exactMatch"));assertEquals(0,((Number)results.getFirst().get("relevanceScore")).doubleValue());
  String key=unique(),alpha="alpha"+unique().replace("-",""),beta="beta"+unique().replace("-","");
  long old=publish(timedPaper(key,alpha,field,1000));long current=publish(timedPaper(key,beta,field,2000));assertTrue(current>old);
  assertEquals(1L,catalog.search(q(alpha,field,"relevance",0,20,old)).get("total"));assertEquals(1L,catalog.search(q(beta,field,"relevance",0,20,current)).get("total"));assertEquals(0L,catalog.search(q(alpha+" "+beta,field,"relevance",0,20,current)).get("total"));
 }
}
