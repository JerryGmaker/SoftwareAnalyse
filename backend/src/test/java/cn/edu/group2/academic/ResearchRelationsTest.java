package cn.edu.group2.academic;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import java.util.*;
import static cn.edu.group2.academic.ResearchRelations.*;
import org.springframework.util.LinkedMultiValueMap;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties={
    "spring.datasource.url=${TEST_DB_URL:jdbc:h2:mem:researchlinks;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;NON_KEYWORDS=YEAR;DB_CLOSE_DELAY=-1}",
    "spring.datasource.username=${TEST_DB_USER:sa}", "spring.datasource.password=${TEST_DB_PASSWORD:}",
    "app.demo=true", "app.demo-count=64", "management.server.port=0", "app.crawl.worker-enabled=false"})
@Transactional
class ResearchRelationsTest {
    @Autowired Db db;
    @Autowired ResearchRelations links;
    @Autowired ResearchReports reports;
    @Autowired ResearchGraphService graph;
    @Autowired GraphService coauthors;
    @Autowired CatalogService catalog;
    @Autowired ImportService imports;
    @Autowired WorkMergeService merges;
    @Autowired ObjectMapper json;
    @Autowired FulltextRequests requests;
    @Autowired AuthService auth;
    @Autowired PlatformMonitor monitor;
    @Autowired WebApplicationContext app;
    private AuthService.Actor admin,user;
    private static final String URL="https://example.org/evidence";

    @BeforeEach void start() {
        admin=new AuthService.Actor(text(db.one("SELECT id FROM app_user WHERE username='admin'").get("id")),"admin","Admin","ADMIN");
        user=account("USER");
    }
    private AuthService.Actor account(String role) {
        String id=Db.id();
        db.update("INSERT INTO app_user(id,username,password_hash,display_name,role,created_at) VALUES(?,?,'unused','Test',?,?)",id,id,role,Db.now());
        return new AuthService.Actor(id,id,"Test",role);
    }
    private long latest() {return db.count("SELECT revision FROM catalog_release WHERE id=1");}
    private String fixture(String type) {
        return text(db.one("SELECT id FROM work WHERE simulated=TRUE AND type=? AND lifecycle_state='ACTIVE' ORDER BY id LIMIT 1",type).get("id"));
    }
    private String submit(String work,String kind,String target,String institution) {
        var p=new Proposal(work,latest(),kind,target,institution,"Document",URL,"v1","MIT","OPEN","2025-02-02",URL,"Public evidence");
        return json.valueToTree(links.propose(p,user)).path("id").asText();
    }
    private void act(String id,int version,String action,AuthService.Actor actor) {
        links.review(new Review(id,version,action,"Evidence checked",URL),actor);
    }
    private String paper(String doi,boolean demo,List<String> units,Map<String,Object> extra,List<ImportService.Contributor> authors) {
        var input=new ImportService.WorkInput("PAPER","Test "+doi,"2025",doi,null,null,null,"","Example",null,null,
            "UNKNOWN",demo,Db.id(),URL,authors,units,List.of("ResearchLab"),extra);
        imports.ingest(new ImportService.Batch(Db.id(),"ResearchFixture",List.of(input)),admin);
        return text(db.one("SELECT id FROM work WHERE doi=?",doi).get("id"));
    }
    private static String doi() {return "10.5555/"+Db.id();}
    private JsonNode read(String work,Long at) {return json.valueToTree(graph.work(work,"demo",at,0));}

    @Test void trackingResourcePublicationAndRevocationRespectsPause(){
        String work=fixture("PAPER");
        var subscriber=account("USER");
        var paused=account("USER");
        for(var who:List.of(subscriber,paused)){
            db.update("""
                INSERT INTO desk_subscription(id,user_id,name,query_string,mode,start_revision,last_revision,created_at,paused)
                VALUES(?,?,?,?,'LATEST',?,?,?,?)
                """,Db.id(),who.id(),"追踪代码","trackedWork="+work+"&dataset=demo",latest(),latest(),Db.now(),who==paused);
        }
        String code=submit(work,"CODE",null,null);
        act(code,1,"APPROVE",admin);
        act(code,2,"REVOKE",admin);
        assertEquals(2,db.count("SELECT COUNT(*) FROM desk_message WHERE category='SUBSCRIPTION' AND user_id=?",subscriber.id()));
        assertEquals(0,db.count("SELECT COUNT(*) FROM desk_message WHERE category='SUBSCRIPTION' AND user_id=?",paused.id()));
    }

    @Test void approvedDirectionsVersionSwitchRevocationAndAudit() {
        String project=fixture("PROJECT"),paper=fixture("PAPER"),patent=fixture("PATENT"),award=fixture("AWARD");
        String preprint=paper(doi(),true,List.of(),Map.of(),List.of());
        long before=latest();
        String grant=submit(project,"FUNDS",paper,null);
        assertTrue(links.approved(project,before).isEmpty());
        assertEquals(403,assertThrows(ApiException.class,()->act(grant,1,"APPROVE",user)).status);
        act(grant,1,"APPROVE",admin);
        long visible=latest();
        assertTrue(links.approved(project,before).isEmpty());
        assertEquals(project,links.approved(paper,visible).getFirst().get("workId"));
        assertEquals(paper,links.approved(project,visible).getFirst().get("targetId"));
        act(submit(project,"PRODUCES",patent,null),1,"APPROVE",admin);
        act(submit(project,"SUPPORTS",award,null),1,"APPROVE",admin);
        act(submit(paper,"PREPRINT",preprint,null),1,"APPROVE",admin);
        act(submit(paper,"CODE",null,null),1,"APPROVE",admin);
        assertEquals(3,read(project,null).path("records").size());
        assertEquals(3,read(paper,null).path("records").size());
        assertFalse(read(paper,null).toString().contains(user.id()));
        assertEquals(409,assertThrows(ApiException.class,()->act(grant,1,"REVOKE",admin)).status);
        act(grant,2,"REVOKE",admin);
        assertEquals(1,links.approved(paper,visible).size());
        assertEquals(2,links.approved(project,latest()).size());
        assertEquals(3,db.count("SELECT COUNT(*) FROM research_record_event WHERE record_id=?",grant));
        assertEquals(400,assertThrows(ApiException.class,()->submit(paper,"FUNDS",project,null)).status);
    }

    @Test void mergedDuplicateDoesNotDoubleCountAndCrossDatasetIsRefused() {
        String one=paper(doi(),true,List.of(),Map.of(),List.of());
        String two=paper(doi(),true,List.of(),Map.of(),List.of());
        String project=fixture("PROJECT");
        act(submit(project,"FUNDS",one,null),1,"APPROVE",admin);
        act(submit(project,"FUNDS",two,null),1,"APPROVE",admin);
        long before=latest();
        merges.merge(new WorkMergeService.Merge(Db.id(),one,two,
            db.count("SELECT revision FROM work WHERE id=?",one),db.count("SELECT revision FROM work WHERE id=?",two),
            "duplicate",URL),admin);
        assertEquals(2,links.approved(project,before).size());
        assertEquals(1,links.approved(project,latest()).size());
        assertEquals(1,links.approved(two,latest()).size());
        String real=paper(doi(),false,List.of(),Map.of(),List.of());
        assertEquals(400,assertThrows(ApiException.class,()->submit(project,"FUNDS",real,null)).status);
        assertEquals(404,assertThrows(ApiException.class,()->read(real,null)).status);
    }

    @Test void directedEdgesCarryEvidenceAndNeverUseTitlesAsMatches() throws Exception {
        String doi=doi();
        String root=paper(doi,true,List.of(),Map.of(),List.of());
        long start=latest();
        String citing=paper(doi(),true,List.of(),Map.of("paperAccess",Map.of("referencesSource","Journal",
            "referencesEvidenceUrl",URL,"referenceTotal",7,"references",List.of(Map.of("citation",doi),Map.of("doi",doi)))),List.of());
        assertEquals(0,read(root,start).path("citingTotal").asInt());
        var current=read(root,null);
        assertEquals("UNKNOWN",current.path("referencesState").asText());
        assertTrue(current.path("citationCount").isNull());
        assertEquals(1,current.path("citingTotal").asInt());
        assertEquals(citing,current.at("/citing/0/id").asText());
        assertEquals(2,current.at("/citing/0/position").asInt());
        assertEquals(URL,current.at("/citing/0/evidenceUrl").asText());
        var source=read(citing,null);
        assertEquals("PARTIAL",source.path("referencesState").asText());
        assertEquals(7,source.path("referenceTotal").asInt());
        assertEquals(root,source.at("/references/0/id").asText());
        assertEquals(1,source.path("unmatched").size());
        var client=MockMvcBuilders.webAppContextSetup(app).build();
        client.perform(get("/api/research/works/"+citing+"?dataset=demo")).andExpect(status().isOk());
        client.perform(get("/api/research/open/works?dataset=demo")).andExpect(status().isBadRequest());
        client.perform(get("/api/research/desk")).andExpect(status().isUnauthorized());
    }

    @Test void institutionalReviewIsScopedAndUnitsCountDistinctWorksAtSchoolLevel() {
        String school=Db.id(),left=Db.id(),right=Db.id();
        for(String unit:List.of(school,left,right)) {
            db.update("INSERT INTO institution(id,name) VALUES(?,?)",unit,unit);
            reports.save(new ResearchReports.Unit(unit,unit.equals(school)?null:school,unit.equals(school)?"SCHOOL":"COLLEGE",latest(),URL),admin);
        }
        var reviewer=account("USER");
        reports.grant(new ResearchReports.Grant(left,reviewer.username(),0,true,"Lab steward"),admin);
        var w=paper(doi(),false,List.of(left,right),Map.of("keywords",List.of("Data Mining","AI")),List.of());
        String claim=submit(w,"INSTITUTION",null,left),other=submit(w,"INSTITUTION",null,right);
        assertEquals(403,assertThrows(ApiException.class,()->act(other,1,"APPROVE",reviewer)).status);
        act(claim,1,"REQUEST_INFO",reviewer);act(claim,2,"RESUBMIT",user);
        act(claim,3,"REJECT",reviewer);act(claim,4,"APPEAL",user);act(claim,5,"APPROVE",reviewer);
        var params=new LinkedMultiValueMap<String,String>();
        for(String unit:List.of(school,left,right)) {
            params.set("unit",unit);
            var data=json.valueToTree(reports.report(params));
            assertEquals(1,data.path("items").size());
            assertEquals(w,data.at("/items/0/id").asText());
            assertEquals(2,data.at("/items/0/institutions").size());
        }
        params.set("unit",school);params.set("basis","claim");
        assertEquals(1,json.valueToTree(reports.report(params)).path("items").size());
        params.set("dataset","demo");
        assertThrows(ApiException.class,()->reports.report(params));
        params.remove("unit");params.remove("basis");
        assertThrows(ApiException.class,()->reports.open(params));
    }

    @Test void reportBatchesKeepRevisionScopeAndOmitRawDetails() {
        String org=Db.id();
        db.update("INSERT INTO institution(id,name) VALUES(?,?)",org,"Batch "+org);
        String a=paper(doi(),false,List.of(org),Map.of("keywords",List.of("Ocean")),List.of());
        String b=paper(doi(),false,List.of(org),Map.of(),List.of());
        var params=new LinkedMultiValueMap<String,String>();
        params.set("institution",org);params.set("batchSize","1");
        var first=json.valueToTree(reports.report(params));
        assertEquals(2,first.path("total").asInt());
        assertTrue(first.path("truncated").asBoolean());
        assertFalse(first.at("/items/0").has("detailsJson"));
        assertEquals(1,first.path("items").size());
        params.set("reportBatch","1");
        assertThrows(ApiException.class,()->reports.report(params));
        params.set("revision",first.path("revision").asText());
        paper(doi(),false,List.of(org),Map.of(),List.of());
        var second=json.valueToTree(reports.report(params));
        assertEquals(2,second.path("total").asInt());
        assertFalse(second.path("truncated").asBoolean());
        assertEquals(Set.of(a,b),Set.of(first.at("/items/0/id").asText(),second.at("/items/0/id").asText()));
        params.set("batchSize","1501");
        assertThrows(ApiException.class,()->reports.report(params));
    }

    @Test void publicMetadataPaginatesRealWorksAndLimitsTheActualPeer() throws Exception {
        var doi=doi();
        var id=paper(doi,false,List.of(),Map.of(),List.of());
        var client=MockMvcBuilders.webAppContextSetup(app).build();
        for(int i=0;i<61;i++) {
            var result=client.perform(get("/api/research/open/works").param("q",doi).param("size","1")
                .header("X-Forwarded-For","192.0.2."+i)
                .with(req->{req.setRemoteAddr("192.0.2.254");return req;}))
                .andExpect(status().is(i<60?200:429)).andReturn().getResponse();
            if(i==0) {
                var body=json.readTree(result.getContentAsByteArray());
                assertEquals(id,body.at("/items/0/id").asText());
                assertEquals("real",body.path("dataset").asText());
                assertEquals(latest(),body.path("revision").asLong());
                assertFalse(body.at("/items/0").has("detailsJson"));
                assertEquals("59",result.getHeader("X-RateLimit-Remaining"));
            }
            if(i==60) assertEquals("60",result.getHeader("Retry-After"));
        }
    }

    @Test void staleDecisionDoesNotMaskOtherRowsInBatch() throws Exception {
        var first=submit(fixture("PROJECT"),"CODE",null,null);
        var stale=submit(fixture("PROJECT"),"SOFTWARE",null,null);
        var token="Bearer "+auth.login("admin","DemoPass2026!").get("token");
        var client=MockMvcBuilders.webAppContextSetup(app).build();
        var input=Map.of("items",List.of(new Review(stale,2,"APPROVE","Test old",URL),
            new Review(first,1,"APPROVE","Test current",URL),new Review(stale,0,"APPROVE","",URL)));
        var response=client.perform(post("/api/research/reviews").header("Authorization",token)
            .contentType("application/json").content(json.writeValueAsBytes(input))).andExpect(status().isOk())
            .andReturn().getResponse();
        var result=json.readTree(response.getContentAsByteArray()).path("items");
        assertEquals(409,result.get(0).path("status").asInt());
        assertEquals("APPROVED",result.get(1).path("state").asText());
        assertEquals(400,result.get(2).path("status").asInt());
        assertEquals("APPROVED",db.one("SELECT state FROM research_record WHERE id=?",first).get("state"));
        assertEquals("PENDING",db.one("SELECT state FROM research_record WHERE id=?",stale).get("state"));
    }

    @Test void publicCorrectionShowsOnlyReviewedEvidenceAndHonorsCatalogVersion() {
        var id=fixture("PAPER");
        long previous=latest();
        var correction=submit(id,"CORRECTION",null,null);
        assertTrue(json.valueToTree(links.notices(id,"demo",null)).path("items").isEmpty());
        act(correction,1,"APPROVE",admin);
        var current=json.valueToTree(links.notices(id,"demo",null));
        assertEquals("Public evidence",current.at("/items/0/evidence").asText());
        assertFalse(current.toString().contains("Evidence checked"));
        assertFalse(current.toString().contains(user.id()));
        assertTrue(json.valueToTree(links.notices(id,"demo",previous)).path("items").isEmpty());
        assertEquals(400,assertThrows(ApiException.class,()->submit(id,"RETRACTION",null,null)).status);
        assertEquals(404,assertThrows(ApiException.class,()->links.notices(id,"real",null)).status);
        act(correction,2,"REVOKE",admin);
        assertTrue(json.valueToTree(links.notices(id,"demo",null)).path("items").isEmpty());
    }

    @Test void monitorRequiresAnAdministratorAndExposesOnlyAggregateEvidence() throws Exception {
        var client=MockMvcBuilders.webAppContextSetup(app).build();
        var token="Bearer "+auth.login("reader","DemoPass2026!").get("token");
        var adminToken="Bearer "+auth.login("admin","DemoPass2026!").get("token");
        client.perform(get("/api/research/monitor")).andExpect(status().isUnauthorized());
        client.perform(get("/api/research/monitor").header("Authorization",token)).andExpect(status().isForbidden());
        var record=submit(fixture("PROJECT"),"CODE",null,null);
        act(record,1,"APPROVE",admin);
        var result=client.perform(get("/api/research/monitor").header("Authorization",adminToken)).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertFalse(result.contains("Public evidence")||result.contains("example.org")||result.contains(user.id()));
        assertTrue(json.readTree(result).at("/reviews/0/decisions").asInt()>0);
        for(String queue:List.of("MODERATION","STUDY","STUDY_FAILED","CLAIM")) assertTrue(result.contains(queue));
        assertTrue(json.readTree(result).at("/measurements/0/count").asInt()>0);
        var isolated=new PlatformMeasurements();
        isolated.record(PlatformMeasurements.Kind.QUERY,500_000_000L,200);
        isolated.record(PlatformMeasurements.Kind.OPENALEX,3_500_000_000L,404);
        assertThrows(IllegalStateException.class,()->isolated.database(PlatformMeasurements.Kind.QUERY,()->{throw new IllegalStateException();}));
        var samples=isolated.snapshot();
        assertEquals(1L,samples.getFirst().get("slow"));
        assertEquals(1L,samples.getFirst().get("errors"));
        assertEquals(1L,samples.get(3).get("missing"));
    }

    @Test void requestsRequireLiveVerifiedCreditAndHidePrivateAuthorAndReaderData() {
        var author=account("RESEARCHER");
        String scholar=Db.id();
        db.update("INSERT INTO scholar(id,name,bio,simulated) VALUES(?,'Author','',TRUE)",scholar);
        db.update("INSERT INTO portal_binding(user_id,scholar_id) VALUES(?,?)",author.id(),scholar);
        var credit=new ImportService.Contributor(scholar,"Author","AUTHOR","I1");
        String work=paper(doi(),true,List.of(),Map.of(),List.of(credit));
        var ask=new FulltextRequests.Ask(work,scholar);
        assertEquals(403,assertThrows(ApiException.class,()->requests.request(ask,author)).status);
        String id=json.valueToTree(requests.request(ask,user)).path("id").asText();
        assertEquals(409,assertThrows(ApiException.class,()->requests.request(ask,user)).status);
        var response=new FulltextRequests.Reply(1,"SHARE",URL);
        assertEquals(403,assertThrows(ApiException.class,()->requests.respond(id,response,admin)).status);
        assertEquals(403,assertThrows(ApiException.class,()->requests.respond(id,response,user)).status);
        assertEquals(400,assertThrows(ApiException.class,()->requests.respond(id,new FulltextRequests.Reply(1,"SHARE","http://example.org"),author)).status);
        requests.respond(id,response,author);
        var list=json.valueToTree(requests.list(user,0));
        assertEquals(URL,list.at("/items/0/responseUrl").asText());
        assertFalse(list.toString().contains(author.id())||list.toString().contains(user.id()));
        assertTrue(json.valueToTree(requests.list(admin,0)).path("items").isEmpty());
        db.update("DELETE FROM portal_binding WHERE user_id=?",author.id());
        list=json.valueToTree(requests.list(user,0));
        assertTrue(list.at("/items/0/responseUrl").isMissingNode());
        assertEquals("CLOSED",list.at("/items/0/state").asText());
    }

    @Test void authorIdentityAndMinimumPublicationWeight() {
        String first=Db.id(),second=Db.id();
        for(String id:List.of(first,second)) db.update("INSERT INTO scholar(id,name,bio,simulated) VALUES(?,'Same name','',TRUE)",id);
        var contributors=List.of(new ImportService.Contributor(first,"Same name","AUTHOR","I1"),
            new ImportService.Contributor(second,"Same name","AUTHOR","I2"));
        var id=paper(doi(),true,List.of(),Map.of(),contributors);
        String from=paper(doi(),true,List.of(),Map.of("paperAccess",Map.of("referencesSource","Journal",
            "referencesEvidenceUrl",URL,"references",List.of(Map.of("doi",db.one("SELECT doi FROM work WHERE id=?",id).get("doi"))))),List.of());
        var cited=read(from,null);
        assertEquals(first,cited.at("/references/0/contributors/0/scholarId").asText());
        assertEquals(second,cited.at("/references/0/contributors/1/scholarId").asText());
        var query=catalog.query("","PAPER",first,"","",null,null,"demo","year",0,20,null);
        var result=json.valueToTree(coauthors.network(query,2));
        assertEquals(2,result.path("nodes").size());assertEquals(0,result.path("edges").size());
        assertEquals(1,result.at("/nodes/0/signatureInstitutions").size());
        assertFalse(json.valueToTree(coauthors.path(first,second,query,2)).path("found").asBoolean());
        assertEquals(1,json.valueToTree(coauthors.network(query)).path("edges").size());
        assertThrows(ApiException.class,()->requests.request(new FulltextRequests.Ask(id,first),user));
    }
}
