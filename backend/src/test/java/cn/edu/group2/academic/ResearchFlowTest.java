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
        post(owner,path,Map.of("action","SAVE","report","核对完毕","version",current.get("version").asLong()));
        assertEquals("核对完毕",get(owner,path).get("reportText").asText());
        call(owner,"DELETE",path,null,200);
        call(owner,"GET",path,null,404);
        var cancelled="me/studies/"+post(owner,"me/studies",plan).get("id").asText();
        version=get(owner,cancelled).get("version").asLong();
        post(owner,cancelled,Map.of("action","CANCEL","version",version));
        call(owner,"POST",cancelled,Map.of("action","NEXT","version",version+1),409);
    }

    @Test void privateEvidenceAndModerationAudit()throws Exception {
        var admin=login("review-"+Db.id().substring(0,8),"ADMIN");
        String post="forum/posts/"+post(owner,"forum",Map.of("dataset","demo","topic","问题","body","公开讨论")).get("id").asText();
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
        call(other,"POST",post,Map.of("action","VOTE"),404);
        assertEquals(3,db.count("SELECT COUNT(*) FROM moderation_log WHERE case_id=?",id));
    }
}
