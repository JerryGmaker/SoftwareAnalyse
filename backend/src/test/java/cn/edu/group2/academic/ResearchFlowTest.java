package cn.edu.group2.academic;

import static org.junit.jupiter.api.Assertions.*;
import java.net.URI;
import java.net.http.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT, properties={
    "spring.datasource.url=${TEST_DB_URL:jdbc:h2:mem:researchflow;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;NON_KEYWORDS=YEAR;DB_CLOSE_DELAY=-1}",
    "spring.datasource.username=${TEST_DB_USER:sa}", "spring.datasource.password=${TEST_DB_PASSWORD:}",
    "app.demo=true","app.demo-count=64","management.server.port=0","app.crawl.worker-enabled=false"})
class ResearchFlowTest {
    @LocalServerPort int port;
    @Autowired Db db;
    @Autowired AuthService auth;
    @Autowired PublicRecords records;
    @Autowired CatalogService catalog;
    @Autowired org.springframework.transaction.support.TransactionTemplate tx;
    @Autowired ObjectMapper json;
    final HttpClient client=HttpClient.newHttpClient();
    String owner,other,second,work;
    long revision;
    List<String> ids;
    String login(String name,String role) {
        auth.createUser(name,"TestLab2026!",name,role);
        return auth.login(name,"TestLab2026!").get("token").toString();
    }
    @BeforeEach void prepare(){
        owner=login("author-"+Db.id().substring(0,8),"USER");
        second="reader-"+Db.id().substring(0,8);
        other=login(second,"USER");
        revision=db.count("SELECT revision FROM catalog_release WHERE id=1");
        ids=db.rows("""
            SELECT id FROM work WHERE type='PAPER' AND simulated AND lifecycle_state='ACTIVE'
            AND NOT EXISTS(SELECT 1 FROM work_redirect_current r WHERE r.source_id=work.id)
            ORDER BY id LIMIT 5
            """).stream().map(r->r.get("id").toString()).toList();
        assertEquals(5,ids.size());
        work=ids.getFirst();
    }
    HttpRequest.Builder request(String token,String path){
        var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/"+path));
        if(token!=null)req.header("Authorization","Bearer "+token);
        return req;
    }
    JsonNode call(String token,String method,String path,Object body,int expected)throws Exception{
        var builder=request(token,path);
        if(body!=null)builder.header("Content-Type","application/json");
        var res=client.send(builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():
            HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(expected,res.statusCode(),method+" "+path+" "+res.body());
        if(path.equals("shared/lists"))assertTrue(res.headers().firstValue("cache-control").orElse("").contains("no-store"));
        return json.readTree(res.body());
    }
    JsonNode post(String token,String path,Object body)throws Exception{return call(token,"POST",path,body,200);}
    JsonNode get(String token,String path)throws Exception{return call(token,"GET",path,null,200);}

    @Test void orderedPublicProjectionRotatingGrantAndIsolation()throws Exception {
        var repeated=new ArrayList<>(ids);repeated.add(work);
        var draft=Map.of("title","五篇论文","introduction","导读","workIds",repeated,"revision",revision,
            "dataset","demo","reasons",Map.of(work,"先读这一篇"));
        call(null,"POST","me/lists",draft,401);
        post(owner,"me/library/favorite",Map.of("workId",work));
        post(owner,"me/library/favorite",Map.of("workId",work,"tags","私密标记","folder","我的文件夹"));
        var list=post(owner,"me/lists",draft);
        assertEquals("PRIVATE",list.get("visibility").asText());
        String id=list.get("id").asText(),base="me/lists/"+id;
        call(other,"GET",base,null,404);
        call(other,"PUT",base,draft,404);
        call(other,"POST",base+"/share",null,404);
        call(null,"GET","topics/"+id,null,404);
        var one=post(owner,base+"/share",null);
        var result=post(null,"shared/lists",one);
        var archive=get(owner,"me/privacy/export").toString();
        assertTrue(archive.contains("五篇论文"));
        assertFalse(archive.contains(one.get("token").asText()));
        assertFalse(get(other,"me/privacy/export").toString().contains("五篇论文"));
        assertEquals(5,result.get("items").size());
        for(int i=0;i<5;i++)assertEquals(ids.get(i),result.at("/items/"+i+"/id").asText());
        assertEquals("先读这一篇",result.at("/items/0/recommendation").asText());
        for(String hidden:List.of("ownerId","userId","私密标记","我的文件夹","detailsJson","tokenHash","notes","password"))
            assertFalse(result.toString().contains(hidden));
        call(other,"DELETE",base+"/share",null,404);
        var two=post(owner,base+"/share",null);
        assertNotEquals(one,two);
        call(null,"POST","shared/lists",one,404);
        post(null,"shared/lists",two);
        call(owner,"DELETE",base+"/share",null,200);
        call(null,"POST","shared/lists",two,404);
        post(owner,base+"/share?visibility=PUBLIC",null);
        get(null,"topics/"+id);
        post(other,"topics/"+id+"/follow?enabled=true",null);
        assertTrue(get(null,"topics?dataset=demo").toString().contains(id));
        call(owner,"DELETE",base,null,200);
        call(null,"GET","topics/"+id,null,404);
    }

    @Test @org.springframework.transaction.annotation.Transactional
    void pinnedExportsKeepTheirOriginalTitleButRespectCurrentWithdrawal() {
        var selected=List.of(work);
        var original=records.check("demo",revision,selected).getFirst();
        assertEquals(revision,original.get("revision"));
        assertNotNull(original.get("contentRevision"));
        db.update("UPDATE work SET title=? WHERE id=?","后续版本的新标题",work);
        assertEquals("后续版本的新标题",records.read("demo",selected).getFirst().get("title"));
        assertEquals(original.get("title"),records.check("demo",revision,selected).getFirst().get("title"));
        db.update("UPDATE work SET lifecycle_state='RETRACTED' WHERE id=?",work);
        assertEquals("RETRACTED",records.check("demo",revision,selected).getFirst().get("lifecycleState"));
        db.update("UPDATE work SET lifecycle_state='DELETED' WHERE id=?",work);
        assertEquals(409,assertThrows(ApiException.class,()->records.check("demo",revision,selected)).status);
        assertEquals(true,records.read("demo",selected).getFirst().get("unavailable"));
    }

    @Test void verifyDatasetAndSnapshot()throws Exception {
        var payload=new HashMap<String,Object>(Map.of("dataset","demo","revision",revision,"workIds",ids));
        assertEquals(5,post(null,"works/selection",payload).size());
        payload.put("dataset","real");
        call(null,"POST","works/selection",payload,400);
        payload.put("revision",revision+100);
        call(null,"POST","works/selection",payload,410);
    }

    @Test void privateTeamRevokesExportAndRejectsStaleChanges()throws Exception {
        String team="teams/"+post(owner,"teams",Map.of("title","读书会","dataset","demo")).get("id").asText();
        call(other,"GET",team,null,403);
        post(owner,team,Map.of("action","INVITE","username",second,"access","READER","version",1));
        call(other,"GET",team,null,403);
        post(other,team,Map.of("action","ACCEPT","version",2));
        var add=Map.of("action","ADD","version",3,"revision",revision,"workIds",ids);
        call(other,"POST",team,add,403);
        post(owner,team,add);
        call(owner,"POST",team,add,409);
        post(owner,team,Map.of("action","NOTE","version",4,"workId",work,"content","仅组内"));
        post(owner,team,Map.of("action","TASK","version",5,"workId",work,"content","阅读","username",second,"due","2027-01-01"));
        var data=get(other,team);
        assertTrue(data.toString().contains("仅组内"));
        assertEquals(5,data.get("items").size());
        post(other,team,Map.of("action","LEAVE","version",6));
        call(other,"GET",team,null,403);
        call(other,"POST",team,add,403);
        call(null,"GET",team,null,401);
    }

    @Test void privateFilesCheckContentOwnerAndExpiry()throws Exception {
        var stream=new java.io.ByteArrayOutputStream();
        try(var doc=new org.apache.pdfbox.pdmodel.PDDocument()){
            doc.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            doc.save(stream);
        }
        var builder=request(owner,"research-files?workId="+work).header("Content-Type","application/pdf")
            .header("X-Permission","own%20work").header("X-File-Name","example.pdf");
        var bad=builder.POST(HttpRequest.BodyPublishers.ofString("invalid")).build();
        assertEquals(400,client.send(bad,HttpResponse.BodyHandlers.ofString()).statusCode());
        var good=builder.POST(HttpRequest.BodyPublishers.ofByteArray(stream.toByteArray())).build();
        var result=client.send(good,HttpResponse.BodyHandlers.ofString());
        assertEquals(200,result.statusCode(),result.body());
        var path="research-files/"+json.readTree(result.body()).get("id").asText();
        var data=client.send(request(owner,path).GET().build(),HttpResponse.BodyHandlers.ofByteArray());
        assertTrue(data.headers().firstValue("Cache-Control").orElse("").contains("no-store"));
        assertArrayEquals(stream.toByteArray(),data.body());
        var page=path+"/pages/1";
        var mark=Map.of("x",35,"y",100,"width",350,"height",50,"note","私有高亮");
        call(other,"GET",page,null,404);
        call(owner,"POST",path+"/pages/2",mark,400);
        call(owner,"POST",page,Map.of("x",950,"y",10,"width",250,"height",15,"note",""),400);
        var key=post(owner,page,mark).get("id").asText();
        var preview=get(owner,page);
        assertEquals(1,preview.get("pages").asInt());
        assertTrue(preview.get("png").asText().startsWith("iVBOR"));
        assertEquals("私有高亮",preview.at("/marks/0/note").asText());
        assertEquals(35,preview.at("/marks/0/x").asInt());
        assertEquals(200,client.send(good,HttpResponse.BodyHandlers.ofString()).statusCode());
        assertTrue(get(owner,page).get("newer").asBoolean());
        call(other,"DELETE",path+"/marks/"+key,null,404);
        call(owner,"DELETE",path+"/marks/"+key,null,200);
        assertEquals(0,get(owner,page).get("marks").size());
        call(other,"GET",path,null,404);
        call(other,"DELETE",path,null,404);
        assertEquals(0,get(other,"research-files?workId="+work).size());
        call(owner,"DELETE",path,null,200);
        call(owner,"GET",path,null,404);
        call(owner,"GET",page,null,404);
        String team=post(owner,"teams",Map.of("title","PDF 批注","dataset","demo")).get("id").asText();
        String scope="teams/"+team;
        post(owner,scope,Map.of("action","INVITE","username",second,"access","READER","version",1));
        post(other,scope,Map.of("action","ACCEPT","version",2));
        post(owner,scope,Map.of("action","ADD","version",3,"revision",revision,"workIds",ids));
        var grouped=builder.uri(URI.create(good.uri()+"&team="+team)).build();
        var upload=client.send(grouped,HttpResponse.BodyHandlers.ofString());
        assertEquals(200,upload.statusCode(),upload.body());
        var teamFile="research-files/"+json.readTree(upload.body()).get("id").asText();
        var groupPage=teamFile+"/pages/1";
        var privateId=post(other,groupPage,mark).get("id").asText();
        assertEquals(0,get(owner,groupPage).get("marks").size());
        assertEquals(1,get(other,groupPage).get("marks").size());
        call(owner,"DELETE",teamFile+"/marks/"+privateId,null,404);
        post(other,scope,Map.of("action","LEAVE","version",4));
        call(other,"GET",groupPage,null,403);
        call(other,"GET",teamFile,null,403);
    }

    @Test void studyRequiresConsentAndKeepsProgressPrivate()throws Exception {
        var plan=new HashMap<String,Object>(Map.of("question","模型如何实现","plan","验证摘要",
            "dataset","demo","revision",revision,"workIds",ids.subList(0,2),"mode","translate-zh"));
        call(owner,"POST","me/studies",plan,400);
        plan.put("mode","extract");
        plan.put("excluded",Map.of(work,"不应与纳入的重复"));
        call(owner,"POST","me/studies",plan,400);
        plan.put("excluded",Map.of(ids.get(2),"研究对象不符"));
        var path="me/studies/"+post(owner,"me/studies",plan).get("id").asText();
        call(other,"GET",path,null,404);
        call(other,"DELETE",path,null,404);
        long version=get(owner,path).get("version").asLong();
        var next=Map.of("action","NEXT","version",version);
        post(owner,path,next);
        call(owner,"POST",path,next,409);
        var current=get(owner,path);
        assertEquals(1,current.get("evidence").size());
        assertEquals(revision,current.at("/evidence/0/revision").asLong());
        assertEquals(0,current.get("modelCalls").asInt());
        version=current.get("version").asLong();
        post(owner,path,Map.of("action","PAUSE","version",version++));
        call(owner,"POST",path,Map.of("action","NEXT","version",version),409);
        post(owner,path,Map.of("action","CONTINUE","version",version++));
        assertEquals("REVIEW",post(owner,path,Map.of("action","NEXT","version",version)).get("state").asText());
        current=get(owner,path);
        assertEquals(2,current.get("evidence").size());
        assertEquals(work,current.at("/selected/0").asText());
        assertEquals("研究对象不符",current.get("excluded").get(ids.get(2)).asText());
        version=current.get("version").asLong();
        var raw=current.at("/evidence/0/fields");
        call(owner,"POST",path,Map.of("action","CORRECT","version",version,
            "corrections",Map.of(work,Map.of("abstractText","替换原文"))),400);
        call(owner,"POST",path,Map.of("action","CORRECT","version",version,
            "corrections",Map.of(ids.get(2),Map.of("method","未选中"))),400);
        var correction=Map.of("action","CORRECT","version",version,
            "corrections",Map.of(work,Map.of("method","人工复核","sample","")));
        call(other,"POST",path,correction,404);
        post(owner,path,correction);
        call(owner,"POST",path,correction,409);
        current=get(owner,path);
        assertEquals(raw,current.at("/evidence/0/fields"));
        assertEquals("人工复核",current.at("/evidence/0/corrections/method").asText());
        assertEquals("REVIEW",current.get("state").asText());
        post(owner,path,Map.of("action","SAVE","report","核对完毕","version",current.get("version").asLong()));
        assertEquals("人工复核",get(owner,path).at("/evidence/0/corrections/method").asText());
        assertEquals("核对完毕",get(owner,path).get("reportText").asText());
        call(owner,"DELETE",path,null,200);
        call(owner,"GET",path,null,404);
        var cancelled="me/studies/"+post(owner,"me/studies",plan).get("id").asText();
        version=get(owner,cancelled).get("version").asLong();
        post(owner,cancelled,Map.of("action","CANCEL","version",version));
        call(owner,"POST",cancelled,Map.of("action","NEXT","version",version+1),409);
    }

    @Test void chargeOnlyDispatchedStepsAndAllowLocalCompletion()throws Exception {
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/api/chat",exchange->{
            calls.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            var bytes=json.writeValueAsBytes(Map.of("message",Map.of("content","{}")));
            exchange.sendResponseHeaders(200,bytes.length);
            try(var out=exchange.getResponseBody()){out.write(bytes);}
        });
        server.start();
        try {
            var env=new org.springframework.mock.env.MockEnvironment().withProperty("app.study.enabled","true")
                .withProperty("app.study.call-price-fen","3").withProperty("app.study.budget-fen","5")
                .withProperty("app.search-agent.model","local-test")
                .withProperty("app.search-agent.url","http://127.0.0.1:"+server.getAddress().getPort());
            var reader=new StudyReader(json,env);
            reader.analyze(Map.of(),"问题","translate-en",()->fail("空摘要不应占用额度"));
            var controller=new StudyController(db,auth,catalog,records,reader,json,tx);
            var req=new org.springframework.mock.web.MockHttpServletRequest();
            req.addHeader("Authorization","Bearer "+owner);
            var works=ids.stream().filter(i->!Objects.toString(catalog.detail(i,revision).get("abstractText"),"").isBlank()).limit(2).toList();
            assertEquals(2,works.size());
            var plan=new StudyController.Plan("方法","研究设计","demo",revision,works,Map.of(),"translate-en",true);
            String id=((Map<?,?>)controller.start(req,plan)).get("id").toString();
            var path="me/studies/"+id;
            for(String expected:List.of("QUEUED","FAILED")){
                long version=get(owner,path).get("version").asLong();
                var step=controller.command(id,req,new StudyController.Command("NEXT",version,null,null));
                assertEquals(expected,((Map<?,?>)step).get("state"));
            }
            var partial=get(owner,path);
            assertEquals(1,partial.get("evidence").size());
            assertTrue(partial.get("lastError").asText().contains("费用"));
            post(owner,path,Map.of("action","LOCAL","version",partial.get("version").asLong()));
            post(owner,path,Map.of("action","NEXT","version",get(owner,path).get("version").asLong()));
            var result=get(owner,path);
            assertEquals(2,result.get("evidence").size());
            assertEquals("REVIEW",result.get("state").asText());
            assertEquals(1,result.get("modelCalls").asInt());
            assertEquals(1,calls.get());
        } finally {server.stop(0);}
    }

    @Test void privateEvidenceAndModerationAudit()throws Exception {
        var admin=login("review-"+Db.id().substring(0,8),"ADMIN");
        String post="forum/posts/"+post(owner,"forum",Map.of("dataset","demo","topic","问题","body","公开讨论")).get("id").asText();
        String parent=post.substring(post.lastIndexOf('/')+1);
        String reply=post(other,"forum",Map.of("dataset","demo","topic","问题","body","可见回复","parent",parent)).get("id").asText();
        post(other,"forum",Map.of("dataset","demo","topic","更新的问题","body","新讨论"));
        var thread=get(owner,"forum?dataset=demo&postId="+reply);
        assertEquals(reply,thread.at("/0/id").asText());
        assertEquals(parent,thread.at("/1/id").asText());
        String feed="me/inbox?dataset=demo&activity=true";
        assertTrue(get(owner,feed).at("/items/0/href").asText().endsWith("postId="+reply));
        assertEquals(0,get(owner,"me/inbox?dataset=real&activity=true").get("total").asInt());
        post(other,post,Map.of("action","REPORT","text","仅管理员看到的理由"));
        call(owner,"GET","forum/moderation",null,403);
        var records=get(other,"forum/cases");
        String id=records.at("/cases/0/id").asText();
        assertFalse(records.toString().contains("仅管理员看到的理由"));
        post(admin,"forum/cases/"+id,Map.of("action","RESTRICT","text","核实处理"));
        assertFalse(get(owner,"forum/cases").toString().contains("仅管理员看到的理由"));
        call(owner,"POST","forum",Map.of("dataset","demo","topic","问题","body","另一个讨论"),403);
        call(other,"POST","forum/cases/"+id,Map.of("action","APPEAL","text","无权限"),403);
        post(owner,"forum/cases/"+id,Map.of("action","APPEAL","text","重新核实"));
        post(admin,"forum/cases/"+id,Map.of("action","RESTORE","text","恢复讨论"));
        post(other,post,Map.of("action","BLOCK"));
        assertEquals("",get(other,"forum/cases").at("/cases/0/topic").asText());
        assertEquals(0,get(owner,feed).get("total").asInt());
        assertFalse(get(owner,"forum?dataset=demo&postId="+reply).toString().contains("可见回复"));
        call(other,"POST",post,Map.of("action","VOTE"),404);
        assertEquals(3,db.count("SELECT COUNT(*) FROM moderation_log WHERE case_id=?",id));
    }
}
