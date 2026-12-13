package cn.edu.group2.academic;

import static org.junit.jupiter.api.Assertions.*;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.font.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.util.LinkedMultiValueMap;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties={
    "spring.datasource.url=${TEST_DB_URL:jdbc:h2:mem:search-lab-tests;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;NON_KEYWORDS=YEAR;DB_CLOSE_DELAY=-1}",
    "spring.datasource.username=${TEST_DB_USER:sa}","spring.datasource.password=${TEST_DB_PASSWORD:}",
    "app.demo=true","app.demo-count=64","management.server.port=0","app.search-agent.model=",
    "app.search-agent.baidu.api-key=","app.search-agent.baidu.app-id="
})
class SearchLabTest {
    @Autowired CatalogService catalog;
    @Autowired SearchTools tools;
    @Autowired SearchIntent intent;
    @Autowired SearchFeed feed;
    @Autowired ConceptIndex index;
    @Autowired ObjectMapper json;
    @Autowired Db db;
    @Autowired ImportService imports;
    static final String TEXT="找 2023 至 2025 年软件缺陷预测论文，最好有开源代码。";

    @Test void consentIsRequiredAndTheParserNeverReturnsUnsafeFilters() throws Exception {
        var calls=new AtomicInteger();
        var response=new AtomicReference<>("{\"filters\":{\"q\":\"软件缺陷预测\",\"type\":\"PAPER\",\"from\":2023,\"to\":2025},\"alternatives\":[\"software defect prediction\"]}");
        var sent=new AtomicReference<String>();
        var code=new AtomicInteger(200);
        var delay=new AtomicInteger();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        try {
            server.createContext("/api/chat",exchange->{
                try(exchange) {
                    calls.incrementAndGet();
                    sent.set(json.readTree(exchange.getRequestBody()).at("/messages/1/content").asText());
                    if(delay.get()>0) try { Thread.sleep(delay.get()); } catch(InterruptedException ex){Thread.currentThread().interrupt();}
                    byte[] out=json.writeValueAsBytes(Map.of("message",Map.of("content",response.get())));
                    exchange.sendResponseHeaders(code.get(),out.length);
                    exchange.getResponseBody().write(out);
                }
            });
            server.start();
            var agent=new SearchAgent(json,"http://127.0.0.1:"+server.getAddress().getPort(),"fixture","en,zh-Hans",new BaiduSearchTranslation(json,"","",""));
            var smart=new SearchIntent(catalog,agent,json);
            var request=new SearchIntent.Input(TEXT,true);
            var rules=smart.parse(new SearchIntent.Input(TEXT,null));
            assertEquals("rules",rules.mode());
            assertEquals(Map.of("q","软件缺陷预测","type","PAPER","from",2023,"to",2025),rules.filters());
            assertTrue(rules.alternatives().contains("software defect prediction"));
            assertTrue(rules.warnings().getFirst().contains("开源代码暂无可靠筛选依据"));
            assertEquals("rules",intent.parse(request).mode());
            assertEquals("fallback",smart.parse(new SearchIntent.Input("找2025至2023年的论文",true)).mode());
            for(String id:List.of("10.99999/course.defects.27","https://doi.org/10.99999/example","arXiv:2401.01234","2401.12345v1")) {
                assertEquals(Map.of("q",id),smart.parse(new SearchIntent.Input(id,true)).filters());
                assertTrue(agent.expand(id).isEmpty());
            }
            assertEquals(0,calls.get());
            assertEquals("model",smart.parse(request).mode());
            assertEquals(1,calls.get());
            assertEquals(TEXT,sent.get());
            for(String invalid:List.of("bad json","null","{\"filters\":{\"q\":\"test\",\"sql\":\"bad\"}}",
                "{\"filters\":{\"q\":\"test\",\"type\":\"OTHER\"}}",
                "{\"filters\":{\"q\":\"test\"},\"history\":[]}",
                "{\"filters\":{\"q\":\"test\",\"from\":2025,\"to\":2023}}",
                "{\"filters\":{\"q\":\"test\"},\"alternatives\":[23]}")) {
                response.set(invalid);
                var plan=smart.parse(request);
                assertEquals("fallback",plan.mode(),invalid);
                assertEquals(rules.filters(),plan.filters());
            }
            response.set("{\"filters\":{\"q\":\"test\",\"type\":\"PAPER\"}}");
            assertEquals("fallback",smart.parse(new SearchIntent.Input("test",true)).mode());
            code.set(429);
            assertEquals("fallback",smart.parse(request).mode());
            code.set(200);
            agent.timeoutMs=120;
            delay.set(500);
            int before=calls.get();
            assertEquals("fallback",smart.parse(request).mode());
            assertEquals(before+1,calls.get(),"a timeout must not trigger an automatic retry");
            agent.intentEnabled=false;
            assertEquals("rules",smart.parse(request).mode());
            assertEquals(before+1,calls.get());
        } finally { server.stop(0); }
    }

    @Test void completionRevisionRelaxationAndConceptSearchShareTheSameScope() {
        var actor=new AuthService.Actor(db.one("SELECT id FROM app_user WHERE username='admin'").get("id").toString(),"admin","Admin","ADMIN");
        String term="study"+UUID.randomUUID().toString().replace("-","");
        String field=term+"field";
        long old=catalog.query("","","","","",null,null,"demo","year",0,10,null).revision();
        var record=new ImportService.WorkInput("PAPER","Software defect prediction "+term,"2025","10.77777/"+term,null,null,null,
            "Versioned data",term+"venue",null,null,"UNKNOWN",true,term,"https://example.org/"+term,
            List.of(new ImportService.Contributor("S1",term+"author","AUTHOR","I1")),List.of("I1"),List.of(field),Map.of());
        long version=((Number)imports.ingest(new ImportService.Batch(term,"SearchLab",List.of(record)),actor).get("revision")).longValue();
        assertTrue(tools.complete(term,"demo",old).isEmpty());
        assertTrue(tools.complete(term,"real",version).isEmpty());
        var options=tools.complete(term,"demo",version);
        assertEquals(Set.of("title","author","venue"),new HashSet<>(options.stream().map(SearchTools.Suggestion::field).toList()));
        assertTrue(tools.complete("machne learning","demo",version).stream().anyMatch(o->o.value().equals("machine learning")));
        assertTrue(tools.complete("10.77777/"+term,"demo",version).isEmpty());
        var match=json.valueToTree(tools.matches(new SearchTools.DoiSet("demo",version,List.of("https://doi.org/10.77777/"+term))));
        assertTrue(match.path("matches").has("10.77777/"+term));
        for(String dataset:List.of("demo","real")) {
            var titles=List.of(record.title().toUpperCase(Locale.ROOT));
            var checked=json.valueToTree(tools.matches(new SearchTools.DoiSet(dataset,version,List.of(),titles)));
            assertEquals(dataset.equals("demo")?1:0,checked.path("titleMatches").size());
            assertTrue(json.valueToTree(tools.matches(new SearchTools.DoiSet(dataset,old,List.of(),titles))).path("titleMatches").isEmpty());
        }
        var p=new LinkedMultiValueMap<String,String>();
        p.set("dataset","demo");p.set("field",field);p.set("to","2024");p.set("q",term);
        assertEquals(1,json.valueToTree(tools.relax(p)).at("/options/0/total").asInt());
        p.set("q","软件缺陷预测");
        index.refresh();
        assertEquals(0,json.valueToTree(index.hybrid(p)).path("items").size());
        p.set("to","2025");p.set("rerank","true");
        var hit=json.valueToTree(index.hybrid(p));
        assertEquals("hybrid",hit.path("mode").asText());
        assertEquals(1,hit.path("items").size());
        assertEquals(record.doi(),hit.at("/items/0/item/doi").asText());
        assertEquals(1,hit.at("/items/0/conceptRank").asInt());
        p.set("q",record.doi());
        var exact=json.valueToTree(index.hybrid(p));
        assertEquals("keyword",exact.path("mode").asText());
        assertEquals(record.doi(),exact.at("/items/0/item/doi").asText());
        p.set("q","software defect prediction");
        var fallback=json.valueToTree(new ConceptIndex(db,catalog,false).hybrid(p));
        assertEquals("keyword",fallback.path("mode").asText());
        assertEquals(record.doi(),fallback.at("/items/0/item/doi").asText());
    }

    @Test @org.springframework.transaction.annotation.Transactional
    void onlyActiveFollowsAndPublicListsInThisDatasetInfluenceRecommendations() {
        var user=db.one("SELECT id FROM app_user WHERE username='reader'").get("id").toString();
        var other=db.one("SELECT id FROM app_user WHERE username='admin'").get("id").toString();
        var scope=catalog.query("","PAPER","","","",null,null,"demo","year",0,6,null).withoutRetracted(true);
        var filter=catalog.filter(scope);
        var paper=db.rows("SELECT w.id,c.scholar_id FROM work_revision w JOIN contributor_revision c "+
            "ON c.work_id=w.id AND c.revision=w.revision WHERE "+filter.sql()+
            " AND c.scholar_id IS NOT NULL AND c.role='AUTHOR' ORDER BY w.id LIMIT 1",filter.args().toArray()).getFirst();
        String sub=Db.id(), list=Db.id(), id=paper.get("scholarId").toString();
        db.update("INSERT INTO desk_subscription(id,user_id,name,query_string,mode,start_revision,last_revision,created_at) "+
            "VALUES(?,?,?,?, 'LATEST',0,0,0)",sub,user,"follow","dataset=demo&scholar="+id);
        db.update("INSERT INTO reading_list(id,owner_id,title,introduction,dataset,catalog_revision,updated_at,visibility) "+
            "VALUES(?,?,?,'','demo',?,0,'PUBLIC')",list,other,"Public list",scope.revision());
        db.update("INSERT INTO reading_list_item(list_id,work_id,ordinal,recommendation) VALUES(?,?,1,'')",list,paper.get("id"));
        db.update("INSERT INTO reading_list_follow(list_id,user_id) VALUES(?,?)",list,user);
        assertFalse(reasons(user).contains("关注"));
        for(String actor:List.of(user,other)) db.update("INSERT INTO search_preference(user_id,simulated,enabled,interest,muted) "+
            "VALUES(?,TRUE,TRUE,'','')",actor);
        assertTrue(reasons(user).contains("关注学者"));
        assertFalse(reasons(other).contains("关注"));
        db.update("UPDATE desk_subscription SET paused=TRUE WHERE id=?",sub);
        assertTrue(reasons(user).contains("关注专题 · Public list"));
        db.update("UPDATE reading_list SET visibility='PRIVATE' WHERE id=?",list);
        assertFalse(reasons(user).contains("关注"));
        db.update("UPDATE desk_subscription SET paused=FALSE, query_string=? WHERE id=?","dataset=real&scholar="+id,sub);
        assertFalse(reasons(user).contains("关注"));
        db.update("UPDATE desk_subscription SET query_string=? WHERE id=?","dataset=demo&scholar="+id,sub);
        db.update("UPDATE search_preference SET muted=? WHERE user_id=?","学者 "+id,user);
        assertFalse(reasons(user).contains("关注"));
    }

    private String reasons(String user) {
        return json.valueToTree(feed.recommendations(user,"demo",null)).path("items").toString();
    }

    @Test void pdfCandidateUsesOnlyTheFirstPage() throws Exception {
        var request=new org.springframework.mock.web.MockHttpServletRequest();
        assertThrows(ApiException.class,()->tools.pdf(request));
        request.addHeader("X-PDF-Consent","extract-first-page");
        try (var pdf=new PDDocument(); var buffer=new ByteArrayOutputStream()) {
            var font=new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for(String doi:List.of("10.99999/paper.1","10.99999/wrong")) {
                var page=new PDPage();
                pdf.addPage(page);
                try (var writer=new PDPageContentStream(pdf,page)) {
                    writer.beginText(); writer.setFont(font,14);writer.newLineAtOffset(30,700);
                    writer.showText("Example Paper Title");writer.newLineAtOffset(0,-24);
                    writer.showText("DOI: "+doi);writer.endText();
                }
            }
            pdf.save(buffer);
            var parsed=SearchTools.extract(buffer.toByteArray());
            assertEquals("10.99999/paper.1",parsed.get("doi"));
            assertEquals("Example Paper Title",parsed.get("title"));
            request.setContent(buffer.toByteArray());
            assertEquals(parsed,tools.pdf(request));
        }
        try (var pdf=new PDDocument();var buffer=new ByteArrayOutputStream()) {
            pdf.addPage(new PDPage());
            pdf.save(buffer);
            assertNotNull(SearchTools.extract(buffer.toByteArray()).get("warning"));
        }
        assertThrows(ApiException.class,()->SearchTools.extract("wrong file".getBytes()));
    }
}
