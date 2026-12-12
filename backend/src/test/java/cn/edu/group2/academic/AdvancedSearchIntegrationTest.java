package cn.edu.group2.academic;

import static org.junit.jupiter.api.Assertions.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
    "spring.datasource.url=${TEST_DB_URL:jdbc:h2:mem:advancedsearch;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;NON_KEYWORDS=YEAR;DB_CLOSE_DELAY=-1}",
    "spring.datasource.username=${TEST_DB_USER:sa}","spring.datasource.password=${TEST_DB_PASSWORD:}",
    "app.demo=true","app.demo-count=64","management.server.port=0","app.crawl.worker-enabled=false","app.crawl.precheck-enabled=false"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AdvancedSearchIntegrationTest {
    @Autowired Db db;@Autowired AuthService auth;@Autowired ImportService imports;@Autowired GovernanceService governance;@Autowired CatalogService catalog;
    @Autowired LifecycleService lifecycle;@Autowired SearchIndexService index;@Autowired ObjectMapper json;
    @LocalServerPort int port;
    final HttpClient http=HttpClient.newHttpClient();final Map<String,String> variables=new LinkedHashMap<>(),ids=new LinkedHashMap<>();
    final List<Map<String,Object>> evaluation=new ArrayList<>();final Map<String,ImportService.WorkInput> inputs=new LinkedHashMap<>();
    AuthService.Actor admin;String adminToken,scope;long fixedRelease;JsonNode fixedCases;

    @BeforeAll void fixtures() throws Exception {
        admin=new AuthService.Actor(db.one("SELECT id FROM app_user WHERE username='admin'").get("id").toString(),"admin","Admin","ADMIN");
        adminToken=auth.login("admin","DemoPass2026!").get("token").toString();scope="fixedsearch"+Db.id().replace("-","");variables.put("scope",scope);
        for(String key:List.of("IA","IB","IC")) {String id="SEARCH-I-"+Db.id();db.update("INSERT INTO institution(id,name) VALUES(?,?)",id,key+" 合成机构 "+scope);variables.put(key,id);}
        variables.put("personName","同名人物"+scope);
        for(String key:List.of("SA","SB","SC")) {String id="SEARCH-S-"+Db.id();db.update("INSERT INTO scholar(id,name,institution_id,bio,simulated) VALUES(?,?,?,'固定查询合成资料',TRUE)",id,key.equals("SC")?"独立丙"+scope:variables.get("personName"),variables.get("IA"));variables.put(key,id);}
        for(String key:List.of("FROOT","FML","FNLP","FSYS","FOUT")) variables.put(key,key+"领域"+scope);
        variables.put("venueA","期刊 A, B "+scope);variables.put("venueB","Conference "+scope);
        variables.put("publisherAQuery","unicode a 出版社 "+scope);variables.put("publisherB","Beta Publisher "+scope);
        for(String key:List.of("applicant","holder","holderRaw","grantA","publicationT1","numberT1","numberJ1","departmentJ1","funderA","sourceFunderA","awardName","awardAuthority","awardOrganization","affiliationOnly","nominator","missing")) variables.put(key,key+scope);
        variables.put("awardSystem","MOST-NoticePublisher-"+scope);
        variables.put("applicant","申请人一, 二 "+scope);variables.put("numberT1","00001-"+scope);variables.put("numberJ1","00019-"+scope);variables.put("departmentJ1","00000019-"+scope);
        publish("P1","PAPER","2024-03-12","OPEN",0,Map.of("publisher","Unicode Ａ  出版社 "+scope),List.of(person("SA","AUTHOR","IA"),person("SB","AUTHOR","IB")),List.of("FNLP"),variables.get("venueA"),null);
        publish("P2","PAPER","2023","UNKNOWN",null,Map.of("publisher",variables.get("publisherB")),List.of(person("SB","AUTHOR","IA"),person("SC","AUTHOR","IB")),List.of("FML"),variables.get("venueB"),null);
        publish("P3","PAPER","2024-05","NOT_FOUND",7,Map.of("publisher",variables.get("publisherB")),List.of(person("SA","AUTHOR","IB")),List.of("FSYS"),"Other journal "+scope,null);
        publish("P4","PAPER",null,"UNKNOWN",0,Map.of(),List.of(person("SC","AUTHOR","IA")),List.of(),"",null);
        publish("T1","PATENT","2022-02-03","UNKNOWN",null,Map.of("applicants",List.of(variables.get("applicant")),"patentees",List.of(variables.get("holder")),"grantEvidence",variables.get("grantA"),"publicationNumber",variables.get("publicationT1")),List.of(person("SA","INVENTOR","IA"),person("SB","INVENTOR","IC")),List.of("FML"),"", "CN");
        publish("T2","PATENT","2021","UNKNOWN",null,Map.of("grantEvidence","第二份合成授权依据","patentHoldersRaw",List.of(variables.get("holderRaw"))),List.of(person("SB","INVENTOR","IB")),List.of("FOUT"),"","CN");
        publish("J1","PROJECT","2019","UNKNOWN",null,Map.of("fundingAgency",variables.get("sourceFunderA"),"department_number",variables.get("departmentJ1")),List.of(person("SA","PI","IB")),List.of("FNLP"),"",variables.get("funderA"));
        publish("J2","PROJECT","2020","UNKNOWN",null,Map.of(),List.of(person("SC","PI","IA")),List.of("FSYS"),"","基金乙"+scope);
        publish("A1","AWARD","2023","UNKNOWN",null,Map.of("awardName",variables.get("awardName"),"awardingBody",variables.get("awardAuthority"),"awardeeInstitutions",List.of(variables.get("awardOrganization"))),List.of(person("SA","AWARDEE","IB")),List.of("FNLP"),"",variables.get("awardSystem"));
        publish("A2","AWARD","2022","UNKNOWN",null,Map.of("awardName","其他奖项"+scope,"awardingBody",variables.get("awardAuthority"),"recipientType","PERSON","completionUnitsRaw",List.of(variables.get("affiliationOnly")),"nominators",List.of(variables.get("nominator"))),List.of(person("SB","AWARDEE","IA")),List.of("FOUT"),"",variables.get("awardSystem"));
        var retracted=new ImportService.Contributor(variables.get("SA"),variables.get("personName"),"AUTHOR",variables.get("IA"),null,List.of("第二原文机构"+scope),List.of(new ImportService.AffiliationMatch("第二原文机构"+scope,variables.get("IB"))));
        publish("R1","PAPER","2025","OPEN",2,Map.of(),List.of(retracted),List.of("FML"),"Retraction venue "+scope,null);
        lifecycle.action(ids.get("R1"),new LifecycleService.Action(Db.id(),revision(ids.get("R1")),"RETRACT","固定查询合成失效资料","https://example.org/search-retracted"),admin);
        publish("REAL","PAPER","2020","UNKNOWN",null,Map.of(),List.of(),List.of("FNLP"),"Real metadata fixture",null);
        int order=0;for(String id:ids.values()) {long created=1000L+(order++);db.update("UPDATE work SET created_at=? WHERE id=?",created,id);db.update("UPDATE work_revision SET created_at=? WHERE id=?",created,id);}
        replaceTree(initialNodes(),release());fixedRelease=release();
        try(var resource=getClass().getResourceAsStream("/search-queries-v1.json")) {assertNotNull(resource);fixedCases=json.readTree(resource);}
        assertTrue(fixedCases.get("cases").size()>=50);variables.put("doiP1",inputs.get("P1").doi());
    }
    ImportService.Contributor person(String scholar,String role,String institution) {return new ImportService.Contributor(variables.get(scholar),scholar.equals("SC")?"独立丙"+scope:variables.get("personName"),role,variables.get(institution));}
    void publish(String key,String type,String date,String oa,Integer citations,Map<String,Object> details,List<ImportService.Contributor> people,List<String> fields,String venue,String authority) {
        String sourceKey=scope+"-"+key,identifier=type.equals("PAPER")?null:key.equals("T1")?variables.get("numberT1"):key.equals("J1")?variables.get("numberJ1"):"000-"+sourceKey;
        String idType=switch(type) {case "PATENT"->"application_number";case "PROJECT"->"approval_number";case "AWARD"->"award_project_number";default->null;};
        var input=new ImportService.WorkInput(type,scope+" "+key+" 合成检索 neural network",date,type.equals("PAPER")?"10.5555/"+sourceKey:null,identifier,idType,authority,"检索摘要 "+scope+"，固定合成数据，非真实科研主张。",venue,citations,citations==null?null:"FixedQueryFixture",oa,!key.equals("REAL"),sourceKey,"https://example.org/fixed-query/"+sourceKey,people,List.of(variables.get("IC")),fields.stream().map(variables::get).toList(),details,null,1000L);
        imports.ingest(new ImportService.Batch(Db.id(),"FixedQueryFixture-"+scope,List.of(input)),admin);String id=db.one("SELECT id FROM work WHERE primary_source_key=?",sourceKey).get("id").toString();ids.put(key,id);inputs.put(key,input);
    }
    List<Map<String,Object>> initialNodes() {return List.of(node("FROOT",null),node("FML","FROOT"),node("FNLP","FML"),node("FSYS","FROOT"),node("FOUT",null));}
    Map<String,Object> node(String key,String parent) {var value=new LinkedHashMap<String,Object>();value.put("name",variables.getOrDefault(key,key));value.put("parent",parent==null?null:variables.getOrDefault(parent,parent));return value;}
    Object treeBody(List<Map<String,Object>> nodes,long base) {return Map.of("baseRevision",base,"sourceName","平台合成分类树 "+scope,"sourceUrl","https://example.org/synthetic-taxonomy/"+scope,"reason","固定模拟查询验收，非官方分类认定","nodes",nodes);}
    JsonNode replaceTree(List<Map<String,Object>> nodes,long base) throws Exception {return ok("POST","/api/admin/fields/tree",treeBody(nodes,base),adminToken);}
    long release() {return db.count("SELECT revision FROM catalog_release WHERE id=1");}
    long revision(String id) {return db.count("SELECT revision FROM work WHERE id=?",id);}
    String substitute(String input) {String value=input;for(var entry:variables.entrySet())value=value.replace("${"+entry.getKey()+"}",entry.getValue());assertFalse(value.contains("${"),value);return value;}
    String encode(String value) {return URLEncoder.encode(value,StandardCharsets.UTF_8);}
    String query(Map<String,List<String>> parameters) {var pairs=new ArrayList<String>();parameters.forEach((key,values)->values.forEach(value->pairs.add(encode(key)+"="+encode(value))));return String.join("&",pairs);}
    HttpResponse<String> request(String method,String path,Object body,String token) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(30)).header("Content-Type","application/json");if(token!=null)builder.header("Authorization","Bearer "+token);
        return http.send(builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());
    }
    JsonNode ok(String method,String path,Object body,String token) throws Exception {var response=request(method,path,body,token);assertEquals(200,response.statusCode(),response.body());return json.readTree(response.body());}
    Map<String,List<String>> fixedParameters() {var values=new LinkedHashMap<String,List<String>>();values.put("q",List.of(scope));values.put("dataset",List.of("demo"));values.put("size",List.of("100"));values.put("revision",List.of(Long.toString(fixedRelease)));return values;}
    JsonNode search(Map<String,List<String>> parameters) throws Exception {return ok("GET","/api/works?"+query(parameters),null,null);}
    List<String> resultIds(JsonNode response) {var found=new ArrayList<String>();for(var item:response.get("items")) found.add(item.get("id").asText());return found;}
    List<String> names(JsonNode response) {var reverse=new HashMap<String,String>();ids.forEach((key,id)->reverse.put(id,key));return resultIds(response).stream().map(id->reverse.getOrDefault(id,"UNEXPECTED:"+id)).toList();}
    @Test void offersLocalExpansionForKnownTermsWithoutAProvider() throws Exception {
        var parameters=fixedParameters();
        parameters.put("q",List.of("变异测试"));
        var suggestions=search(parameters);
        assertEquals("mutation testing",suggestions.at("/searchGlossaryVariants/0").asText());
        assertEquals(1,suggestions.path("searchGlossaryVariants").size());
        assertFalse(suggestions.path("searchAgentEnabled").asBoolean());
        parameters.put("q",List.of(scope+" 变异测试"));
        assertFalse(search(parameters).has("searchGlossaryVariants"));
    }
    @Test void authorNameUsesThePublishedBylineAndHonoursAffiliationScope() throws Exception {
        var parameters=fixedParameters();
        parameters.put("author",List.of("独立丙"));
        parameters.put("institution",List.of(variables.get("IA")));
        assertEquals(List.of("P4"),names(search(parameters)));
        parameters.put("institutionScope",List.of("any_contribution"));
        assertEquals(Set.of("P2","P4"),Set.copyOf(names(search(parameters))));
        assertEquals(2,ok("GET","/api/statistics?"+query(parameters),null,null).at("/metrics/total").asInt());
        parameters.put("author",List.of("%"));
        assertEquals(0,search(parameters).path("total").asInt());
        parameters.put("author",List.of("独立丙","同名人物"));
        assertEquals(400,request("GET","/api/works?"+query(parameters),null,null).statusCode());
    }
    @Test void resultMetadataReportsTheLastPermittedZeroBasedPage() throws Exception {
        var parameters=fixedParameters();
        parameters.put("size",List.of("10"));
        parameters.put("page",List.of("1000"));
        assertEquals(1000,search(parameters).path("maxPage").asInt());
        parameters.put("page",List.of("1001"));
        var rejected=request("GET","/api/works?"+query(parameters),null,null);
        assertEquals(400,rejected.statusCode());
        assertTrue(rejected.body().contains("1001"));
        parameters.put("page",List.of("0"));
        parameters.put("size",List.of("50"));
        assertEquals(200,search(parameters).path("maxPage").asInt());
    }
    @Test void authorizedEditionsFilterByFullVenueAndStayPinnedToThePublicationRevision() throws Exception {
        var parameters=fixedParameters();
        parameters.put("jcr",List.of("Q5"));
        assertEquals(400,request("GET","/api/works?"+query(parameters),null,null).statusCode());
        var fixture=Map.of("venue",variables.get("venueA").toUpperCase(Locale.ROOT),"subject","测试学科","tier","Q1");
        var body=new LinkedHashMap<String,Object>();
        body.put("baseRevision",release());body.put("editionYear",2025);
        body.put("sourceName","合成名录，仅在测试中使用");body.put("sourceUrl","https://example.org/fixture");
        body.put("entries",List.of(fixture));body.put("publishAuthorized",false);
        String path="/api/admin/journal-rankings/";
        assertEquals(401,request("PUT",path+"JCR",body,null).statusCode());
        assertEquals(400,request("PUT",path+"JCR",body,adminToken).statusCode());
        body.put("publishAuthorized",true);
        body.put("entries",List.of(fixture,fixture));
        assertEquals(400,request("PUT",path+"JCR",body,adminToken).statusCode());
        body.put("entries",List.of(fixture));
        long jcr=ok("PUT",path+"JCR",body,adminToken).path("revision").asLong();
        assertEquals(409,request("PUT",path+"JCR",body,adminToken).statusCode());
        body.put("baseRevision",jcr);
        body.put("entries",List.of(Map.of("venue",variables.get("venueA"),"subject","测试学科","tier","2")));
        long both=ok("PUT",path+"CAS",body,adminToken).path("revision").asLong();
        parameters.put("jcr",List.of("Q1"));
        assertEquals(0,search(parameters).path("total").asInt());
        parameters.put("revision",List.of(String.valueOf(jcr)));
        assertEquals(List.of("P1"),names(search(parameters)));
        parameters.put("cas",List.of("2"));
        assertEquals(0,search(parameters).path("total").asInt());
        parameters.put("revision",List.of(String.valueOf(both)));
        assertEquals(List.of("P1"),names(search(parameters)));
        var detail=ok("GET","/api/works/"+ids.get("P1")+"?revision="+both,null,null);
        assertEquals(2,detail.path("journalRankings").size());
        var options=ok("GET","/api/reference?dataset=demo&revision="+both,null,null);
        assertEquals(2,options.path("journalRankings").size());
        body.put("baseRevision",both);body.put("entries",List.of());
        assertEquals(400,request("PUT",path+"JCR",body,adminToken).statusCode());
        assertEquals(both,release());
        body.put("withdraw",true);
        long removed=ok("PUT",path+"JCR",body,adminToken).path("revision").asLong();
        assertEquals(List.of("P1"),names(search(parameters)));
        parameters.put("revision",List.of(String.valueOf(removed)));
        assertEquals(0,search(parameters).path("total").asInt());
    }
    @Test void multilingualVariantsGoThroughTheCatalogFiltersAndRemainStableAcrossPages() throws Exception {
        var parameters=fixedParameters();
        parameters.put("q",List.of("нейронная сеть"));
        parameters.put("type",List.of("PAPER"));
        parameters.put("variant",List.of(scope+" neural network",scope+" 合成检索"));
        parameters.put("size",List.of("2"));
        var first=search(parameters);
        assertEquals(5,first.path("total").asInt());
        assertEquals(fixedRelease,first.path("revision").asLong());
        assertEquals(2,first.path("effectiveFilters").path("variants").size());
        assertTrue(first.at("/items/0/expandedMatchQuery").asText().startsWith(scope));
        parameters.put("page",List.of("1"));
        assertTrue(Collections.disjoint(resultIds(first),resultIds(search(parameters))));
        assertEquals(5,ok("GET","/api/statistics?"+query(parameters),null,null).at("/metrics/total").asInt());
        parameters.remove("page");
        parameters.put("booleanQuery",List.of("(p1 OR p2 OR r1) AND NOT r1"));
        assertEquals(Set.of(ids.get("P1"),ids.get("P2")),Set.copyOf(resultIds(search(parameters))));
        assertEquals(2,ok("GET","/api/statistics?"+query(parameters),null,null).at("/metrics/total").asInt());
        parameters.put("variant",List.of("one","two","three","four","five"));
        assertEquals(400,request("GET","/api/works?"+query(parameters),null,null).statusCode());
        parameters.put("variant",List.of("neural network"));
        parameters.remove("q");
        assertEquals(400,request("GET","/api/works?"+query(parameters),null,null).statusCode());
    }
    @Test void explicitExpansionAndExactLookupUseTheSameCatalogWithoutDroppingExpandedMatches() throws Exception {
        var parameters=fixedParameters();
        parameters.put("type",List.of("PAPER"));
        parameters.put("q",List.of(inputs.get("P1").title()));
        parameters.put("preferExact",List.of("true"));
        var exact=search(parameters);
        assertTrue(exact.path("exactLookup").asBoolean());
        assertEquals(List.of(ids.get("P1")),resultIds(exact));

        String translated=scope+" p2";
        parameters.put("variant",List.of(translated));
        var expanded=search(parameters);
        assertEquals(List.of(ids.get("P1"),ids.get("P2")),resultIds(expanded));
        assertEquals(translated,expanded.at("/items/1/expandedMatchQuery").asText());
        assertEquals(fixedRelease,expanded.path("revision").asLong());
    }
    @Test void paperTopicWorksWithoutKeywordsAndKeepsTheSameFixedCatalogScope() throws Exception {
        var parameters=new LinkedHashMap<String,List<String>>();
        parameters.put("topic",List.of("artificial-intelligence"));
        parameters.put("dataset",List.of("demo"));
        parameters.put("revision",List.of(Long.toString(fixedRelease)));
        parameters.put("excludeRetracted",List.of("true"));
        parameters.put("size",List.of("100"));
        var browse=search(parameters);
        var matched=resultIds(browse);
        assertTrue(matched.containsAll(List.of(ids.get("P1"),ids.get("P2"))));
        assertFalse(matched.contains(ids.get("T1")));
        assertFalse(matched.contains(ids.get("REAL")));
        assertFalse(matched.contains(ids.get("R1")));
        assertEquals("artificial-intelligence",browse.path("effectiveFilters").path("topic").asText());
        var stats=ok("GET","/api/statistics?"+query(parameters),null,null);
        assertEquals(browse.path("total").asLong(),stats.path("metrics").path("total").asLong());
        parameters.put("q",List.of(inputs.get("P1").doi()));
        assertEquals(List.of(ids.get("P1")),resultIds(search(parameters)));
        parameters.put("type",List.of("PROJECT"));
        assertEquals(400,request("GET","/api/works?"+query(parameters),null,null).statusCode());
        assertEquals(400,request("GET","/api/works?topic=not-a-topic",null,null).statusCode());
        assertFalse(search(fixedParameters()).path("effectiveFilters").has("topic"));
    }
    @Test void bootstrapDemoDetailsSurviveNormalImportAndPublicAdvancedFilters() throws Exception {
        String[] people={"林知远","林知远","陈思宁","周予安","李文澜","王清和","赵亦舟","刘星遥","孙嘉禾","吴明川","郑时雨","许予墨"};
        var samples=List.of(150,158,167,159,190,247).stream().map(i->Bootstrap.sample(i,people)).toList();
        var imported=ok("POST","/api/admin/imports",new ImportService.Batch(Db.id(),"Bootstrap advanced demo regression",samples),adminToken);
        assertEquals(samples.size(),imported.get("inserted").asInt());assertEquals(0,imported.get("conflicts").asInt());
        var categories=new HashSet<String>();var awardNames=new HashSet<String>();var levels=new HashSet<String>();
        for(var sample:samples) {
            String id=db.one("SELECT id FROM work WHERE primary_source_key=?",sample.sourceKey()).get("id").toString();
            var detail=ok("GET","/api/works/"+id,null,null);assertTrue(detail.get("simulated").asBoolean());
            assertEquals(sample.details().get("notice"),detail.at("/details/notice").asText());
            assertEquals(sample.contributors().size(),detail.get("contributors").size());
            if(sample.date()==null) {assertTrue(detail.path("dateValue").isNull());assertTrue(detail.path("datePrecision").isNull());}
            var parameters=new LinkedHashMap<String,List<String>>();parameters.put("dataset",List.of("demo"));parameters.put("type",List.of(sample.type()));
            if(sample.type().equals("PROJECT")) {
                categories.add(detail.at("/details/projectCategory").asText());
                assertEquals(sample.details().get("projectCategory"),detail.at("/details/projectCategory").asText());
                parameters.put("funder",List.of("DEMO"));parameters.put("projectNumber",List.of(sample.identifier()));parameters.put("projectLead",List.of(sample.contributors().getFirst().name()));
            } else {
                awardNames.add(detail.at("/details/awardName").asText());levels.add(detail.at("/details/awardLevel").asText());
                assertEquals(sample.details().get("awardName"),detail.at("/details/awardName").asText());assertEquals(sample.details().get("awardLevel"),detail.at("/details/awardLevel").asText());
                parameters.put("q",List.of(sample.identifier()));parameters.put("awardName",List.of(sample.details().get("awardName").toString()));
                if(sample.contributors().isEmpty()) {
                    assertEquals("ORGANIZATION",detail.at("/details/recipientType").asText());assertEquals("示例大学 · 信息学院",detail.at("/details/completionUnitsRaw/0").asText());
                    parameters.put("awardObject",List.of("示例大学 · 信息学院"));
                } else {assertEquals("PERSON",detail.at("/details/recipientType").asText());parameters.put("awardObject",List.of(sample.contributors().getFirst().name()));}
            }
            assertEquals(List.of(id),resultIds(search(parameters)),sample.sourceKey());
            parameters.put(sample.type().equals("PROJECT")?"projectLead":"awardName",List.of("不存在的模拟筛选值"));assertEquals(0,search(parameters).get("total").asInt());
        }
        assertEquals(Set.of("课程模拟重点项目","课程模拟青年项目"),categories);
        assertEquals(Set.of("课程模拟科技进步奖","课程模拟协作奖"),awardNames);assertEquals(Set.of("模拟一等奖","模拟二等奖"),levels);
    }
    @TestFactory Stream<DynamicTest> fixedQueryAcceptance() {
        var tests=new ArrayList<DynamicTest>();for(var test:fixedCases.get("cases")) tests.add(DynamicTest.dynamicTest(test.get("id").asText()+" · "+test.get("requirement").asText(),()->{
            var parameters=fixedParameters();if(!test.path("scoped").asBoolean(true))parameters.remove("q");
            for(var property:test.get("parameters").properties()) {var values=new ArrayList<String>();if(property.getValue().isArray())for(var value:property.getValue())values.add(substitute(value.asText()));else values.add(substitute(property.getValue().asText()));parameters.put(property.getKey(),values);}
            var response=request("GET","/api/works?"+query(parameters),null,null);var result=json.readTree(response.body());
            var record=new LinkedHashMap<String,Object>();record.put("case",test.get("id").asText());record.put("requirement",test.get("requirement").asText());record.put("request",parameters);record.put("expectedStatus",test.get("status").asInt());record.put("actualStatus",response.statusCode());record.put("expectedKeys",test.get("expectedKeys"));record.put("expectedTotal",test.get("expectedTotal"));record.put("rule",result.get("ranking"));record.put("actualKeys",response.statusCode()==200?names(result):List.of());evaluation.add(record);
            assertEquals(test.get("status").asInt(),response.statusCode(),response.body());if(response.statusCode()!=200)return;
            var expected=new ArrayList<String>();for(var key:test.get("expectedKeys"))expected.add(key.asText());var actual=names(result);
            assertEquals(test.get("expectedTotal").asInt(),result.get("total").asInt(),response.body());
            if(test.path("ordered").asBoolean(false))assertEquals(expected,actual,query(parameters));else assertEquals(new HashSet<>(expected),new HashSet<>(actual),query(parameters));
            assertEquals(actual.size(),new HashSet<>(actual).size(),"duplicate canonical work IDs");assertEquals(fixedRelease,result.get("revision").asLong());
        }));return tests.stream();
    }
    @AfterAll void writeEvaluation() throws Exception {
        var report=new LinkedHashMap<String,Object>();report.put("version",fixedCases==null?"setup-failed":fixedCases.get("version").asText());report.put("kind","automatic simulated functional evaluation; no human relevance judgment");report.put("release",fixedRelease);report.put("scope",scope);report.put("fixtures",ids);report.put("cases",evaluation);report.put("humanRelevanceAssessment",false);
        Path output=Path.of("build","reports","advanced-search-evaluation.json");Files.createDirectories(output.getParent());Files.writeString(output,json.writeValueAsString(report));
    }

    @Test void statsUseIdenticalAdvancedFiltersAndIgnoreOnlyPaginationAndSort() throws Exception {
        var parameters=fixedParameters();parameters.put("publisher",List.of(variables.get("publisherAQuery")));var one=ok("GET","/api/statistics?"+query(parameters),null,null);assertEquals(1,one.at("/metrics/total").asInt());
        parameters.put("publisher",List.of(variables.get("publisherB")));var two=ok("GET","/api/statistics?"+query(parameters),null,null);assertEquals(2,two.at("/metrics/total").asInt());
        parameters.put("sort",List.of("title"));parameters.put("page",List.of("2"));parameters.put("size",List.of("1"));var same=ok("GET","/api/statistics?"+query(parameters),null,null);assertEquals(2,same.at("/metrics/total").asInt());
        parameters.put("oa",List.of("NOT_FOUND"));assertEquals(1,ok("GET","/api/statistics?"+query(parameters),null,null).at("/metrics/total").asInt());
    }
    @Test void taxonomyChangesAreVersionedAndDoNotRewriteSourceLabels() throws Exception {
        var old=ok("GET","/api/fields/tree?revision="+fixedRelease,null,null);long before=release();
        replaceTree(List.of(node("FROOT",null),node("FML","FROOT"),node("FNLP","FOUT"),node("FSYS","FROOT"),node("FOUT",null)),before);
        var parameters=fixedParameters();parameters.put("field",List.of(variables.get("FROOT")));assertEquals(8,search(parameters).get("total").asInt());parameters.remove("revision");assertEquals(5,search(parameters).get("total").asInt());
        assertEquals(old,ok("GET","/api/fields/tree?revision="+fixedRelease,null,null));assertEquals(1,db.count("SELECT COUNT(*) FROM work_field WHERE work_id=? AND field_name=?",ids.get("P1"),variables.get("FNLP")));
        assertEquals(409,request("POST","/api/admin/fields/tree",treeBody(initialNodes(),before),adminToken).statusCode());
    }
    @Test void invalidTaxonomiesDoNotPublishAndTreeWritesRequireAdmin() throws Exception {
        long before=release();var invalid=List.of(List.of(node("FROOT","FML"),node("FML","FROOT")),List.of(node("FROOT",null),node("FROOT",null)),List.of(node("FNLP","missing-parent")));
        for(var nodes:invalid)assertEquals(400,request("POST","/api/admin/fields/tree",treeBody(nodes,before),adminToken).statusCode());
        assertEquals(400,request("POST","/api/admin/fields/tree",treeBody(List.of(node("Illegal\tNode"+scope,null)),before),adminToken).statusCode());
        var deep=new ArrayList<Map<String,Object>>();for(int i=0;i<21;i++)deep.add(node("Depth"+i+scope,i==0?null:"Depth"+(i-1)+scope));assertEquals(400,request("POST","/api/admin/fields/tree",treeBody(deep,before),adminToken).statusCode());assertEquals(before,release());
        assertEquals(401,request("POST","/api/admin/fields/tree",treeBody(initialNodes(),before),null).statusCode());
        String username="query-user-"+Db.id().substring(0,8),password="QueryTest2026!";auth.createUser(username,password,username,"USER");String token=auth.login(username,password).get("token").toString();assertEquals(403,request("POST","/api/admin/fields/tree",treeBody(initialNodes(),before),token).statusCode());
    }
    @Test void candidatePagingReachesBeyondLegacyHundredAndDefaultResultSizeIsTen() throws Exception {
        String prefix="Candidate"+Db.id().replace("-","");for(int i=0;i<105;i++)db.update("INSERT INTO scholar(id,name,institution_id,bio,simulated) VALUES(?,?,NULL,'分页候选合成资料',TRUE)","CAND-"+Db.id(),prefix);
        String path="/api/scholars?dataset=demo&q="+encode(prefix);var legacy=ok("GET",path,null,null);assertTrue(legacy.isArray());assertEquals(100,legacy.size());
        var last=ok("GET",path+"&page=5&size=20",null,null);assertEquals(105,last.get("total").asInt());assertEquals(5,last.get("items").size());
        var parameters=fixedParameters();parameters.remove("size");var page=search(parameters);assertEquals(10,page.get("size").asInt());assertEquals(10,page.get("items").size());
        for(String suffix:List.of("&page=-1","&page=0&size=101"))assertEquals(400,request("GET",path+suffix,null,null).statusCode());
    }
    @Test void queryBoundaryRejectsOversizedListsKeywordsAndDuplicateScalarParameters() throws Exception {
        var parameters=fixedParameters();parameters.put("q",List.of("x".repeat(501)));assertEquals(400,request("GET","/api/works?"+query(parameters),null,null).statusCode());
        parameters=fixedParameters();var values=new ArrayList<String>();for(int i=0;i<21;i++)values.add("field-"+i);parameters.put("field",values);assertEquals(400,request("GET","/api/works?"+query(parameters),null,null).statusCode());
        parameters=fixedParameters();parameters.put("sort",List.of("title","year"));assertEquals(400,request("GET","/api/works?"+query(parameters),null,null).statusCode());
        parameters=fixedParameters();parameters.put("scholar",List.of("x".repeat(81)));assertEquals(400,request("GET","/api/works?"+query(parameters),null,null).statusCode());
    }
    @Test void competingTaxonomyReplacementsHaveOnePublicationWinner() throws Exception {
        long before=release();Object proposal=treeBody(initialNodes(),before);var start=new CountDownLatch(1);
        String name="taxonomy-admin-"+Db.id().substring(0,8),password="TaxonomyTest2026!";auth.createUser(name,password,name,"ADMIN");String other=auth.login(name,password).get("token").toString();
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var responses=new ArrayList<Future<Integer>>();for(String token:List.of(adminToken,other))responses.add(pool.submit(()->{start.await();return request("POST","/api/admin/fields/tree",proposal,token).statusCode();}));start.countDown();
            var statuses=List.of(responses.get(0).get(30,TimeUnit.SECONDS),responses.get(1).get(30,TimeUnit.SECONDS));assertEquals(1,statuses.stream().filter(s->s==200).count());assertEquals(1,statuses.stream().filter(s->s==409).count());
        }
        assertEquals(before+1,release());
    }
    @Test void startupRebuildsMissingAndStaleFilterProjectionsEvenWhenTextIndexAlreadyExists() {
        String id=ids.get("P1");long version=revision(id),before=release();var original=db.rows("SELECT field_name,value_text,value_key FROM work_search_value WHERE work_id=? AND revision=? ORDER BY field_name,value_key",id,version);
        assertFalse(original.isEmpty());assertEquals(1,db.count("SELECT COUNT(*) FROM search_document WHERE work_id=? AND revision=?",id,version));
        db.update("DELETE FROM work_search_value WHERE work_id=? AND revision=?",id,version);db.update("DELETE FROM work_search_projection WHERE work_id=? AND revision=?",id,version);index.run(new org.springframework.boot.DefaultApplicationArguments());
        assertEquals(original,db.rows("SELECT field_name,value_text,value_key FROM work_search_value WHERE work_id=? AND revision=? ORDER BY field_name,value_key",id,version));assertEquals(before,release());
        db.update("UPDATE work_search_projection SET rule_version='obsolete-filter-fixture' WHERE work_id=? AND revision=?",id,version);index.run(new org.springframework.boot.DefaultApplicationArguments());
        assertEquals(AdvancedSearchIndex.RULE_VERSION,db.one("SELECT rule_version FROM work_search_projection WHERE work_id=? AND revision=?",id,version).get("ruleVersion"));assertEquals(original.size(),db.count("SELECT COUNT(*) FROM work_search_value WHERE work_id=? AND revision=?",id,version));assertEquals(before,release());
    }
    @Test void projectionPublicationRollsBackOnIndexFailureAndPreservesOldPublisherAndSourceTimestamp() throws Exception {
        String key="projection"+Db.id().replace("-","");var original=new ImportService.WorkInput("PAPER",key,"2020","10.5555/"+key,null,null,null,"Versioned abstract","Projection venue",null,null,"UNKNOWN",true,key,"https://example.org/projection/"+key,List.of(),List.of(),List.of(),Map.of("publisher","OldPublisher"+key),null,1234L);
        imports.ingest(new ImportService.Batch(Db.id(),"ProjectionFixture",List.of(original)),admin);String id=db.one("SELECT id FROM work WHERE doi=?",original.doi()).get("id").toString();long old=release(),workRevision=revision(id),sourceCount=db.count("SELECT COUNT(*) FROM source_record WHERE work_id=?",id);
        var current=governance.document(id);var revised=new ImportService.WorkInput(current.type(),current.title(),current.date(),current.doi(),current.identifier(),current.identifierType(),current.authority(),current.abstractText(),current.venue(),current.citationCount(),current.citationSource(),current.oaStatus(),current.simulated(),current.sourceKey(),current.sourceUrl(),current.contributors(),current.institutionIds(),current.fields(),Map.of("publisher","NewPublisher"+key));
        var proposal=new GovernanceService.Revision(workRevision,revised,"按明确来源更正出版商","https://example.org/projection-evidence",true);db.update("ALTER TABLE search_document ADD CONSTRAINT advanced_failure_fixture CHECK(revision<="+old+")");
        try {assertThrows(org.springframework.dao.DataIntegrityViolationException.class,()->governance.revise(id,proposal,admin));}finally {db.update("ALTER TABLE search_document DROP CONSTRAINT advanced_failure_fixture");}
        assertEquals(old,release());assertEquals(workRevision,revision(id));assertEquals(sourceCount,db.count("SELECT COUNT(*) FROM source_record WHERE work_id=?",id));assertEquals(0,db.count("SELECT COUNT(*) FROM governance_change WHERE work_id=?",id));assertEquals(0,db.count("SELECT COUNT(*) FROM work_search_projection WHERE work_id=? AND revision>?",id,old));assertEquals(0,db.count("SELECT COUNT(*) FROM work_search_value WHERE work_id=? AND value_text=?",id,"NewPublisher"+key));
        governance.revise(id,proposal,admin);var parameters=new LinkedHashMap<String,List<String>>();parameters.put("dataset",List.of("demo"));parameters.put("publisher",List.of("OldPublisher"+key));parameters.put("revision",List.of(Long.toString(old)));assertEquals(List.of(id),resultIds(search(parameters)));parameters.remove("revision");assertEquals(0,search(parameters).get("total").asInt());parameters.put("publisher",List.of("NewPublisher"+key));var newest=search(parameters);assertEquals(List.of(id),resultIds(newest));
        assertEquals(1234,newest.at("/items/0/sourceUpdatedAt").asLong());assertEquals("ProjectionFixture",newest.at("/items/0/primarySourceName").asText());assertTrue(newest.at("/items/0/abstractSnippet").asText().contains("Versioned abstract"));
    }
    @Test void currentConflictStatusRefreshesWithoutReleaseChangesAndDoesNotMutateEarlierCachedResponses() throws Exception {
        String key="liveconflict"+Db.id().replace("-","");var original=new ImportService.WorkInput("PAPER",key,"2020","10.5555/"+key,null,null,null,"Original public abstract","Conflict fixture venue",null,null,"UNKNOWN",true,key,"https://example.org/conflict-original/"+key,List.of(),List.of(),List.of(),Map.of(),null,1234L);
        ok("POST","/api/admin/imports",new ImportService.Batch(Db.id(),"ConflictOriginal-"+key,List.of(original)),adminToken);String id=db.one("SELECT id FROM work WHERE doi=?",original.doi()).get("id").toString();long frozen=release(),workRevision=revision(id);
        var source=db.rows("SELECT id,work_id,source_name,source_key,checksum,raw_json FROM source_record WHERE work_id=? AND accepted=TRUE",id);
        var parameters=new LinkedHashMap<String,List<String>>();parameters.put("q",List.of(original.doi()));parameters.put("dataset",List.of("demo"));parameters.put("revision",List.of(Long.toString(frozen)));String path="/api/works?"+query(parameters);
        var initial=ok("GET",path,null,null);assertEquals(List.of(id),resultIds(initial));assertFalse(initial.at("/items/0/hasConflict").asBoolean());
        var sameQuery=catalog.query(original.doi(),"","","","",null,null,"demo","relevance",0,10,frozen);var initialServiceResponse=catalog.search(sameQuery);
        var competing=new ImportService.WorkInput(original.type(),"Conflicting source title "+key,original.date(),original.doi(),null,null,null,original.abstractText(),original.venue(),null,null,original.oaStatus(),true,"competing-"+key,"https://example.org/conflict-candidate/"+key,List.of(),List.of(),List.of(),Map.of(),null,2345L);
        var imported=ok("POST","/api/admin/imports",new ImportService.Batch(Db.id(),"ConflictCandidate-"+key,List.of(competing)),adminToken);assertEquals(1,imported.get("conflicts").asInt());assertEquals(frozen,release());assertEquals(workRevision,revision(id));
        assertTrue(ok("GET",path,null,null).at("/items/0/hasConflict").asBoolean());var openServiceResponse=catalog.search(sameQuery);assertTrue(json.valueToTree(openServiceResponse).at("/items/0/hasConflict").asBoolean());assertFalse(json.valueToTree(initialServiceResponse).at("/items/0/hasConflict").asBoolean(),"Earlier returned rows must not be mutated when refreshing the cached page");
        var conflict=db.one("SELECT id,version FROM metadata_conflict WHERE work_id=? AND state='OPEN'",id);
        ok("POST","/api/admin/quality/conflicts/"+conflict.get("id"),Map.of("version",conflict.get("version"),"baseRevision",workRevision,"action","KEEP","reason","保留原始可信题录，关闭当前来源差异","locked",true),adminToken);
        assertEquals(frozen,release());assertEquals(workRevision,revision(id));assertFalse(ok("GET",path,null,null).at("/items/0/hasConflict").asBoolean());assertFalse(json.valueToTree(catalog.search(sameQuery)).at("/items/0/hasConflict").asBoolean());assertTrue(json.valueToTree(openServiceResponse).at("/items/0/hasConflict").asBoolean(),"Resolving a conflict must not rewrite an earlier returned response");
        assertEquals(source,db.rows("SELECT id,work_id,source_name,source_key,checksum,raw_json FROM source_record WHERE work_id=? AND accepted=TRUE",id));assertEquals(original.title(),db.one("SELECT title FROM work WHERE id=?",id).get("title"));
    }
    @Test void coauthorPathUsesTheSameAdvancedIntersectionAndNeverTreatsPatentInventorsAsPaperCoauthors() throws Exception {
        var parameters=fixedParameters();parameters.put("start",List.of(variables.get("SA")));parameters.put("end",List.of(variables.get("SB")));parameters.put("scholar",List.of(variables.get("SA")));parameters.put("institution",List.of(variables.get("IB")));
        var same=ok("GET","/api/graph/path?"+query(parameters),null,null);assertEquals(fixedRelease,same.get("revision").asLong());assertFalse(same.get("found").asBoolean(),"P1 has the selected institution only on the other author's contribution");
        parameters.put("institutionScope",List.of("any_contribution"));var any=ok("GET","/api/graph/path?"+query(parameters),null,null);assertTrue(any.get("found").asBoolean());assertEquals(1,any.get("hops").asInt());assertEquals(1,any.at("/edges/0/weight").asInt());assertEquals(ids.get("P1"),any.at("/edges/0/evidence/0/id").asText());assertEquals(1,any.at("/edges/0/evidence").size());
        parameters.put("publisher",List.of(variables.get("publisherB"),variables.get("missing")));var filtered=ok("GET","/api/graph/path?"+query(parameters),null,null);assertFalse(filtered.get("found").asBoolean(),"The graph must retain repeated advanced publisher conditions");
        parameters.remove("publisher");parameters.remove("scholar");parameters.remove("institution");parameters.put("type",List.of("PATENT"));var nonPaper=ok("GET","/api/graph/path?"+query(parameters),null,null);assertFalse(nonPaper.get("found").asBoolean(),"T1's two inventor IDs must not create a paper-coauthor edge");assertEquals(fixedRelease,nonPaper.get("revision").asLong());
    }
}
