package cn.edu.group2.academic;

import static org.junit.jupiter.api.Assertions.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
    "spring.datasource.url=${TEST_DB_URL:jdbc:h2:mem:catalog-retention;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;NON_KEYWORDS=YEAR;DB_CLOSE_DELAY=-1}",
    "spring.datasource.username=${TEST_DB_USER:sa}","spring.datasource.password=${TEST_DB_PASSWORD:}",
    "app.demo=true","app.demo-count=64","management.server.port=0","app.crawl.worker-enabled=false","app.crawl.precheck-enabled=false","app.statistics.worker-enabled=false"})
class CatalogRetentionIntegrationTest {
    @Autowired Db db;@Autowired AuthService auth;@Autowired ImportService imports;@Autowired CatalogService catalog;
    @Autowired CatalogReleaseService releases;@Autowired GraphService graph;@Autowired SearchIndexService index;
    @Autowired ObjectMapper json;@Autowired PlatformTransactionManager manager;@LocalServerPort int port;
    final HttpClient http=HttpClient.newHttpClient();
    final Map<Long,Map<String,Object>> changedHistory=new LinkedHashMap<>();
    AuthService.Actor admin;Map<String,Object> originalPolicy;String scope,source,adminToken;

    @BeforeEach void setup() {
        admin=new AuthService.Actor(db.one("SELECT id FROM app_user WHERE username='admin'").get("id").toString(),"admin","Admin","ADMIN");
        originalPolicy=db.one("SELECT * FROM catalog_retention WHERE id=1");
        scope="retain"+Db.id().replace("-","");source="RetentionFixture-"+scope;
        adminToken=auth.login("admin","DemoPass2026!").get("token").toString();
    }
    @AfterEach void restorePolicyAndDerivedHistory() {
        for(var entry:changedHistory.entrySet()) db.update("UPDATE catalog_release_history SET superseded_at=?,expires_at=? WHERE revision=?",entry.getValue().get("supersededAt"),entry.getValue().get("expiresAt"),entry.getKey());
        db.update("UPDATE catalog_retention SET minimum_available_revision=?,legacy_protection_started_at=?,legacy_protected_until=?,last_reclaimed_at=? WHERE id=1",
                originalPolicy.get("minimumAvailableRevision"),originalPolicy.get("legacyProtectionStartedAt"),originalPolicy.get("legacyProtectedUntil"),originalPolicy.get("lastReclaimedAt"));
        index.run(new DefaultApplicationArguments());
    }
    long latest() {return db.count("SELECT revision FROM catalog_release WHERE id=1");}
    String url(String value) {return URLEncoder.encode(value,StandardCharsets.UTF_8);}
    ImportService.WorkInput paper(String key,String title,long updated) {
        return new ImportService.WorkInput("PAPER",scope+" "+title,"2024","10.55556/"+scope+"-"+key,null,null,null,
                "固定版本保留验证摘要","Retention synthetic venue",1,"RetentionFixture","UNKNOWN",true,key,"https://example.org/retention/"+scope+"/"+key,
                List.of(new ImportService.Contributor("S1","林知远","AUTHOR","I1"),new ImportService.Contributor("S2","林知远","AUTHOR","I2")),List.of("I1","I2"),List.of(scope),Map.of(),null,updated);
    }
    long publish(ImportService.WorkInput... works) {return ((Number)imports.ingest(new ImportService.Batch(Db.id(),source,List.of(works)),admin).get("revision")).longValue();}
    String id(String key) {return db.one("SELECT id FROM work WHERE doi=?","10.55556/"+scope+"-"+key).get("id").toString();}
    CatalogService.Query query(long revision) {return catalog.query(scope,"PAPER","","",scope,null,null,"demo","year",0,20,revision);}
    void expireThrough(long revision) {
        for(var row:db.rows("SELECT revision,superseded_at,expires_at FROM catalog_release_history WHERE revision<=? AND revision<?",revision,latest())) {
            long key=((Number)row.get("revision")).longValue();changedHistory.putIfAbsent(key,new LinkedHashMap<>(row));
            db.update("UPDATE catalog_release_history SET superseded_at=1,expires_at=2 WHERE revision=?",key);
        }
        db.update("UPDATE catalog_retention SET legacy_protected_until=2 WHERE id=1");
    }
    void expired(Runnable action) {var failure=assertThrows(ApiException.class,action::run);assertEquals(410,failure.status);assertEquals("RELEASE_UNAVAILABLE",failure.code);}
    HttpResponse<String> request(String method,String path,Object body,String token) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(30)).header("Content-Type","application/json");
        if(token!=null)builder.header("Authorization","Bearer "+token);
        return http.send(builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());
    }
    void expiredEndpoint(String path,long revision) throws Exception {
        var response=request("GET",path+(path.contains("?")?"&":"?")+"revision="+revision,null,null);
        assertEquals(410,response.statusCode(),path+" "+response.body());assertEquals("RELEASE_UNAVAILABLE",json.readTree(response.body()).get("code").asText());
    }

    @Test void legacyProtectionHasNoInventedPublicationTimeAndRestartDoesNotRenewIt() {
        var policy=releases.policy(admin);long start=((Number)policy.get("legacyProtectionStartedAt")).longValue(),until=((Number)policy.get("legacyProtectedUntil")).longValue();
        assertEquals(168,((Number)policy.get("retentionHours")).longValue());assertEquals(Duration.ofDays(7).toMillis(),until-start);
        assertNull(releases.info(0L).get("publishedAt"));assertEquals(true,releases.info(0L).get("legacyBaseline"));assertNull(releases.info(null).get("expiresAt"));
        releases.run(new DefaultApplicationArguments());assertEquals(until,db.count("SELECT legacy_protected_until FROM catalog_retention WHERE id=1"));
        assertThrows(IllegalArgumentException.class,()->new CatalogReleaseService(db,0));assertThrows(IllegalArgumentException.class,()->new CatalogReleaseService(db,Long.MAX_VALUE));
        expired(()->releases.resolve(-1L));expired(()->releases.resolve(latest()+1));
    }
    @Test void cachedRequestsKeepExactPreferenceDatasetAndRetentionBoundaries() throws Exception {
        long old=publish(paper("hot","缓存题名",1000));
        String doi="10.55556/"+scope+"-hot";
        var filters=new org.springframework.util.LinkedMultiValueMap<String,String>();
        filters.set("dataset","demo"); filters.set("q",doi);
        filters.set("revision",Long.toString(old));
        var first=catalog.requestPage(filters,false,false);
        assertNull(first.hit());
        catalog.search(first.query());
        assertNotNull(catalog.requestPage(filters,false,false).hit());
        assertNull(catalog.requestPage(filters,true,false).hit(),"An ordinary hit cannot preempt exact lookup");
        String path="/api/works?dataset=demo&preferExact=true&q="+url(doi);
        var response=request("GET",path+"&revision="+old,null,null);
        assertEquals(200,response.statusCode(),response.body());
        var exact=catalog.requestPage(filters,true,false).hit();
        assertEquals(true,exact.get("exactLookup"));
        assertEquals(id("hot"),json.valueToTree(exact).at("/items/0/id").asText());
        assertNull(catalog.requestPage(filters,true,true).hit(),"Quick search must make its own count decision");
        filters.set("dataset","real");
        assertNull(catalog.requestPage(filters,true,false).hit());
        filters.set("dataset","demo");
        long current=publish(paper("hot","新版题名",2000));
        assertTrue(current>old);
        assertNotNull(catalog.requestPage(filters,true,false).hit());
        filters.remove("revision");
        var latest=catalog.requestPage(filters,true,false);
        assertEquals(current,latest.query().revision());
        assertNull(latest.hit());
        expireThrough(old);
        expiredEndpoint(path,old);
        expiredEndpoint(path+"&quick=true",old);
        assertEquals(200,request("GET",path,null,null).statusCode());
    }

    @Test void expiryRejectsWarmCachesAndEveryPublicVersionEntry() throws Exception {
        long old=publish(paper("changed","旧版结果",1000));String work=id("changed");var q=query(old);
        assertEquals(1L,catalog.search(q).get("total"));catalog.stats(q);graph.network(q);graph.path("S1","S2",q);graph.evidence("S1","S2",q);
        long current=publish(paper("changed","新版结果",2000));assertTrue(current>old);expireThrough(old);
        expired(()->catalog.search(q));expired(()->catalog.stats(q));expired(()->graph.network(q));expired(()->graph.path("S1","S2",q));expired(()->graph.evidence("S1","S2",q));
        for(String path:List.of("/api/works?dataset=demo&q="+scope,"/api/statistics?dataset=demo&q="+scope,"/api/works/"+work,
                "/api/reference","/api/scholars?dataset=demo","/api/scholars/S1/fields","/api/scholars/S1/portal","/api/institutions","/api/institutions/I1","/api/fields/tree",
                "/api/graph?dataset=demo&q="+scope,"/api/graph/path?dataset=demo&q="+scope+"&start=S1&end=S2",
                "/api/graph/evidence?dataset=demo&q="+scope+"&source=S1&target=S2","/api/papers/resolve?dataset=demo&doi="+url("10.55556/"+scope+"-changed"))) expiredEndpoint(path,old);
        assertEquals(current,releases.resolve(null));assertNull(releases.info(null).get("expiresAt"));assertEquals(scope+" 新版结果",catalog.detail(work,null).get("title"));
    }
    @Test void reclaimKeepsOpenAnchorsAndCanonicalEvidenceAndRestartSkipsClosedIndexes() {
        long anchorRevision=publish(paper("anchor","保留基线",1000));String anchor=id("anchor");
        long closed=publish(paper("changed","关闭旧题录",1000));String changed=id("changed");long current=publish(paper("changed","当前题录",2000));
        long sources=db.count("SELECT COUNT(*) FROM source_record WHERE work_id=?",changed);expireThrough(current-1);
        var result=releases.reclaim(admin,"回收关闭区间的可重建派生索引");assertEquals(current,((Number)result.get("minimumAvailableRevision")).longValue());
        assertEquals(0,db.count("SELECT COUNT(*) FROM search_document WHERE work_id=? AND revision=?",changed,closed));
        assertEquals(0,db.count("SELECT COUNT(*) FROM work_search_projection WHERE work_id=? AND revision=?",changed,closed));
        assertEquals(1,db.count("SELECT COUNT(*) FROM search_document WHERE work_id=? AND revision=?",anchor,anchorRevision));
        assertEquals(1,db.count("SELECT COUNT(*) FROM work_revision WHERE id=? AND revision=?",changed,closed));assertEquals(sources,db.count("SELECT COUNT(*) FROM source_record WHERE work_id=?",changed));
        index.run(new DefaultApplicationArguments());assertEquals(0,db.count("SELECT COUNT(*) FROM search_document WHERE work_id=? AND revision=?",changed,closed));
        assertEquals(2L,catalog.search(query(current)).get("total"));assertEquals(scope+" 保留基线",catalog.detail(anchor,current).get("title"));
        db.update("DELETE FROM search_term WHERE work_id=? AND revision=?",anchor,anchorRevision);db.update("DELETE FROM search_document WHERE work_id=? AND revision=?",anchor,anchorRevision);
        db.update("DELETE FROM work_search_value WHERE work_id=? AND revision=?",anchor,anchorRevision);db.update("DELETE FROM work_search_projection WHERE work_id=? AND revision=?",anchor,anchorRevision);
        index.run(new DefaultApplicationArguments());assertEquals(1,db.count("SELECT COUNT(*) FROM search_document WHERE work_id=? AND revision=?",anchor,anchorRevision));
        assertEquals(1,db.count("SELECT COUNT(*) FROM work_search_projection WHERE work_id=? AND revision=?",anchor,anchorRevision));
        var again=releases.reclaim(admin,"重复回收仍不删除有效基线");assertEquals(current,((Number)again.get("minimumAvailableRevision")).longValue());
        assertTrue(((Map<?,?>)again.get("deleted")).values().stream().allMatch(value->((Number)value).longValue()==0));
    }
    @Test void reclaimFailureRollsBackDeletedIndexesAndAvailabilityFloor() {
        long closed=publish(paper("changed","回滚前",1000));String changed=id("changed");long current=publish(paper("changed","回滚后",2000));expireThrough(current-1);
        long floor=db.count("SELECT minimum_available_revision FROM catalog_retention WHERE id=1"),terms=db.count("SELECT COUNT(*) FROM search_term WHERE work_id=? AND revision=?",changed,closed);
        String constraint="retention_failure_"+Db.id().replace("-","");db.update("ALTER TABLE catalog_retention ADD CONSTRAINT "+constraint+" CHECK(minimum_available_revision<="+floor+")");
        try {assertThrows(org.springframework.dao.DataIntegrityViolationException.class,()->releases.reclaim(admin,"事务失败必须恢复派生索引与版本下限"));}
        finally {db.update("ALTER TABLE catalog_retention DROP CONSTRAINT "+constraint);}
        assertEquals(floor,db.count("SELECT minimum_available_revision FROM catalog_retention WHERE id=1"));assertEquals(1,db.count("SELECT COUNT(*) FROM search_document WHERE work_id=? AND revision=?",changed,closed));
        assertEquals(terms,db.count("SELECT COUNT(*) FROM search_term WHERE work_id=? AND revision=?",changed,closed));
    }
    @Test void publicationFailureRollsBackHistoryPointerAndBusinessRows() {
        long before=publish(paper("base","发布前",1000));long count=db.count("SELECT COUNT(*) FROM catalog_release_history");
        String constraint="publication_failure_"+Db.id().replace("-","");db.update("ALTER TABLE catalog_release_history ADD CONSTRAINT "+constraint+" CHECK(revision<="+before+")");
        try {assertThrows(org.springframework.dao.DataIntegrityViolationException.class,()->publish(paper("failed","不会公开",1000)));}
        finally {db.update("ALTER TABLE catalog_release_history DROP CONSTRAINT "+constraint);}
        assertEquals(before,latest());assertEquals(count,db.count("SELECT COUNT(*) FROM catalog_release_history"));
        assertNull(db.one("SELECT expires_at FROM catalog_release_history WHERE revision=?",before).get("expiresAt"));
        assertEquals(0,db.count("SELECT COUNT(*) FROM work WHERE doi=?","10.55556/"+scope+"-failed"));
    }
    @Test void shorterRetentionConfigurationCannotCreateExpiryHoles() {
        long first=publish(paper("a","长保留",1000));long second=publish(paper("b","即将缩短配置",1000));
        long earlierUntil=db.count("SELECT expires_at FROM catalog_release_history WHERE revision=?",first);
        var shortPolicy=new CatalogReleaseService(db,1);new TransactionTemplate(manager).executeWithoutResult(status->shortPolicy.publish(second+1));
        long newerUntil=db.count("SELECT expires_at FROM catalog_release_history WHERE revision=?",second);assertTrue(newerUntil>=earlierUntil);
        assertEquals(second+1,releases.resolve(null));assertNull(releases.info(null).get("expiresAt"));
    }
    @Test void acceptedReadRemainsConsistentWhileReclaimerCommits() throws Exception {
        long old=publish(paper("changed","并发旧版",1000));var q=query(old);String work=id("changed");long current=publish(paper("changed","并发新版",2000));
        var entered=new CountDownLatch(1);var resume=new CountDownLatch(1);
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var reader=pool.submit(()->{var tx=new TransactionTemplate(manager);tx.setReadOnly(true);tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);return tx.execute(status->{
                releases.requireAvailable(old);long terms=db.count("SELECT COUNT(*) FROM search_term WHERE work_id=? AND revision=?",work,old);assertTrue(terms>0);entered.countDown();
                try {assertTrue(resume.await(15,TimeUnit.SECONDS));}catch(InterruptedException ex) {throw new RuntimeException(ex);}
                assertEquals(terms,db.count("SELECT COUNT(*) FROM search_term WHERE work_id=? AND revision=?",work,old));return catalog.search(q,catalog.filter(q)).get("total");
            });});
            try {assertTrue(entered.await(15,TimeUnit.SECONDS));expireThrough(old);releases.reclaim(admin,"并发读取使用一致快照");}
            finally {resume.countDown();}
            assertEquals(1L,reader.get(20,TimeUnit.SECONDS));expired(()->catalog.search(q));assertEquals(current,releases.resolve(null));
        }
    }
    @Test void maintenanceEndpointsRequireAdminAndValidateReason() throws Exception {
        assertEquals(401,request("GET","/api/admin/catalog-retention",null,null).statusCode());
        String reader=auth.login("reader","DemoPass2026!").get("token").toString();assertEquals(403,request("GET","/api/admin/catalog-retention",null,reader).statusCode());
        assertEquals(403,request("POST","/api/admin/catalog-retention/reclaim",Map.of("reason","普通用户无权回收"),reader).statusCode());
        for(String reason:List.of("","x".repeat(2001)))assertEquals(400,request("POST","/api/admin/catalog-retention/reclaim",Map.of("reason",reason),adminToken).statusCode());
        var response=request("GET","/api/admin/catalog-retention",null,adminToken);assertEquals(200,response.statusCode(),response.body());var policy=json.readTree(response.body());assertEquals(168,policy.get("retentionHours").asInt());
        var reclaimed=request("POST","/api/admin/catalog-retention/reclaim",Map.of("reason","按保留策略检查可回收派生索引"),adminToken);assertEquals(200,reclaimed.statusCode(),reclaimed.body());
        assertEquals(latest(),releases.resolve(null));assertFalse(json.readTree(reclaimed.body()).get("deleted").isEmpty());
    }
}
