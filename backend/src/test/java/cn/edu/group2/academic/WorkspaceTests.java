package cn.edu.group2.academic;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.*;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import java.net.*;
import java.net.http.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT, properties={
    "spring.datasource.url=jdbc:h2:mem:workspace_tests;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;NON_KEYWORDS=YEAR;DB_CLOSE_DELAY=-1",
    "spring.datasource.username=sa","spring.datasource.password=","app.demo=true","app.demo-count=64",
    "management.server.port=0","app.crawl.worker-enabled=false","APP_MAIL_FROM=fixture@example.org",
    "APP_PUBLIC_ORIGIN=https://workspace.example.org/","APP_ORCID_CLIENT_ID=fixture",
    "APP_ORCID_CLIENT_SECRET=fixture","APP_ORCID_SANDBOX=true"})
class WorkspaceTests {
    @LocalServerPort int port;
    @Autowired Db db;
    @Autowired ObjectMapper json;
    @Autowired AuthService auth;
    @Autowired WorkspaceEvents events;
    @Autowired Subscriptions subscriptions;
    @Autowired DeskMail mail;
    @MockitoBean JavaMailSender sender;
    @MockitoBean OrcidTransport orcid;
    @Autowired CatalogRevisionStore revisions;
    @Autowired CatalogReleaseService releases;
    @Autowired org.springframework.transaction.support.TransactionTemplate tx;
    final HttpClient http=HttpClient.newHttpClient();
    static final String PASSWORD="WorkspaceTest2026!";
    String user,name,token,other;
    List<String> papers;
    @BeforeEach void setup() {
        name="ws-"+Db.id().substring(0,10);
        user=auth.createUser(name,PASSWORD,name,"USER");
        token=login();
        auth.createUser(name+"b",PASSWORD,"Other","USER");
        other=auth.login(name+"b",PASSWORD).get("token").toString();
        papers=db.rows("SELECT id FROM work WHERE simulated=TRUE AND type='PAPER' AND lifecycle_state='ACTIVE' ORDER BY id LIMIT 11")
            .stream().map(row->row.get("id").toString()).toList();
    }
    String login() {return auth.login(name,PASSWORD).get("token").toString();}
    JsonNode call(String key,String path,Object body,int expected) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/"+path));
        if(key!=null)request.header("Authorization","Bearer "+key);
        if(body!=null)request.header("Content-Type","application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        var res=http.send(request.build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(expected,res.statusCode(),path+" "+res.body());
        return json.readTree(res.body());
    }
    JsonNode post(String path,Object data) throws Exception {return call(token,"me/"+path,data,200);}
    @Test void importsArePrivateAndIdempotent() throws Exception {
        long publicCount=db.count("SELECT COUNT(*) FROM work");
        var body=new HashMap<String,Object>(Map.of("format","DOI","dataset","demo","text",
            "10.9999/a\n10.9999/b\n10.9999/c\n10.9999/d\n10.9999/e\nDOI:10.9999/A\n10.9999/e\nbroken"));
        var preview=post("lab/import",body);
        assertEquals(8,preview.path("items").size());
        assertEquals(5,preview.path("newCount").asInt());
        assertEquals(0,post("lab",null).path("items").size());
        assertEquals("FAILED",preview.path("items").get(7).path("status").asText());
        body.put("confirm",true);
        assertEquals(5,post("lab/import",body).path("added").asInt());
        assertEquals(0,post("lab/import",body).path("added").asInt());
        body.put("format","BIBTEX");body.put("text","@article{demo,title={A {nested} paper}, year=2024, doi={10.9900/example}}");
        assertEquals(1,post("lab/import",body).path("added").asInt());
        body.put("format","RIS");body.put("text","TY  - JOUR\nTI  - Other title\nDO  - 10.9900/example\nER  -");
        assertEquals("CONFLICT",post("lab/import",body).path("items").get(0).path("status").asText());
        assertEquals(0,call(other,"me/lab",null,200).path("items").size());
        assertEquals(publicCount,db.count("SELECT COUNT(*) FROM work"));
        call(null,"me/lab",null,401);
    }

    @Test void notesPlansAndDraftsRemainPrivate() throws Exception {
        String a=papers.getFirst(),b=papers.get(1);
        for(String work:List.of(a,b)) post("library/favorite",Map.of("workId",work));
        var favorite=post("library?section=favorites",null).path("items").get(0);
        assertTrue(favorite.path("revision").asLong()>=favorite.path("contentRevision").asLong());
        for (String key:List.of("primarySourceName","identifier","doi","revision","contentRevision"))
            assertTrue(favorite.has(key),key);
        var note=Map.of("entryId",a,"page",9,"fields",Map.of("method","private method","conditions","private sample"));
        String id=post("lab/notes",note).path("id").asText();
        call(other,"me/lab/notes/"+id,null,404);
        call(other,"me/lab/notes",note,404);
        post("lab/plans",Map.of("entryId",a,"progress",40,"dueDate","2027-06-07","todo","read"));
        assertEquals(40,post("library?section=reading",null).path("items").get(0).path("progress").asInt());
        post("library/reading",Map.of("workId",a,"progress",65));
        assertEquals(65,post("lab",null).path("plans").get(0).path("progress").asInt());
        for(String topic:List.of("A","B"))post("lab/organize",Map.of("operation","ADD","ids",List.of(a,b),"topic",topic));
        post("lab/organize",Map.of("operation","MERGE","ids",List.of(a,b)));
        assertEquals(1,post("lab",null).path("merges").size());
        post("lab/undo",Map.of());
        var lab=post("lab",null);
        assertEquals(0,lab.path("merges").size());assertEquals(4,lab.path("topics").size());assertEquals(1,lab.path("notes").size());
        for (int n:List.of(1,2,10,11)) {
            var response=call(token,"me/lab/compare",Map.of("name","私人草稿","dataset","demo","ids",papers.subList(0,n)),n==1||n==11?400:200);
            if(n==2||n==10) {
                assertEquals(n,response.path("rows").size());
                assertEquals("private method",response.path("rows").get(0).path("fields").path("method").asText());
                call(other,"me/lab/comparisons/"+response.path("id").asText(),null,404);
            }
        }
        assertFalse(call(null,"works/"+a,null,200).toString().contains("private method"));
        post("library/remove",Map.of("section","favorites","key",a));
        assertEquals(2,post("lab",null).path("items").size());
        assertEquals(1,post("lab",null).path("notes").size());
        assertEquals(0,call(other,"me/lab",null,200).path("items").size());
    }

    @Test void subscriptionsCollapseReasonsAndRespectPausing() throws Exception {
        var config=new HashMap<String,Object>(Map.of("query","dataset=demo&type=PAPER","mode","LATEST"));
        for (String label:List.of("主题一","主题二")) {
            config.put("name",label);post("subscriptions/save",config);
        }
        post("library/clear",Map.of("section","search"));
        assertEquals(2,post("subscriptions",null).get("items").size());
        assertEquals(0,subscriptions.process(user));
        assertEquals(0,post("inbox",null).get("total").asInt());
        db.update("UPDATE desk_subscription SET last_revision=0 WHERE user_id=?",user);
        assertEquals(0,subscriptions.process(user));
        var first=post("inbox",null);
        assertTrue(first.get("total").asInt()>0);
        assertEquals(2,first.get("items").get(0).get("reasons").size());
        db.update("UPDATE desk_subscription SET last_revision=0 WHERE user_id=?",user);
        assertEquals(0,subscriptions.process(user));
        assertEquals(first.get("total"),post("inbox",null).get("total"));
        for (var row:post("subscriptions",null).get("items")) {
            String path="subscriptions/"+row.get("id").asText();
            post(path,Map.of("action","PAUSE"));
            call(other,"me/"+path,Map.of("action","DELETE"),404);
        }
        post("inbox/read",Map.of());
        assertEquals(0,post("inbox",null).get("unread").asInt());
        events.publish(user,"RESEARCH","one","1","动态","community.html");
        events.publish(user,"RESEARCH","one","1","动态","community.html");
        assertEquals(1,post("inbox",null).get("unread").asInt());
    }

    private long publishDetails(String id,String details) {
        long next=releases.resolve(null)+1;
        tx.executeWithoutResult(status->{
            db.update("UPDATE work SET details_json=?,revision=? WHERE id=?",details,next,id);
            revisions.publish(id,next);
            releases.publish(next);
        });
        return next;
    }
    @Test void newReferenceToUnchangedTargetIsDeliveredOnce() throws Exception {
        String target=papers.get(3),source=papers.get(4);
        String doi="10.9999/"+Db.id();
        db.update("INSERT INTO work_identifier_alias(work_id,identifier_value,revision) VALUES(?,?,?)",target,doi,releases.resolve(null));
        for (String label:List.of("被引一","被引二")) post("subscriptions/save",
            Map.of("name",label,"mode","LATEST","query","dataset=demo&citedWork="+target));
        call(token,"me/subscriptions/save",Map.of("name","wrong","mode","LATEST","query","dataset=real&citedWork="+target),404);
        String details=json.writeValueAsString(Map.of("paperAccess",Map.of("references",List.of(Map.of("doi",doi),Map.of("doi",doi)))));
        long release=publishDetails(source,details);
        assertEquals(0,subscriptions.process(user));
        String feed="inbox?activity=true&dataset=demo";
        var data=post(feed,null);
        assertEquals(1,data.path("total").asInt());
        var item=data.path("items").get(0);
        assertEquals(2,item.path("reasons").size());
        assertEquals("./?work="+source+"&dataset=demo&revision="+release,item.path("href").asText());
        publishDetails(source,details);
        assertEquals(0,subscriptions.process(user));
        assertEquals(1,post(feed,null).path("total").asInt());
        assertEquals(0,post("inbox?activity=true&dataset=real",null).path("unread").asInt());
        assertEquals(0,call(other,"me/"+feed,null,200).path("total").asInt());
    }

    @Test void feedRechecksAccessAndKeepsOldMessagesInInboxOnly() throws Exception {
        String list=Db.id(),team=Db.id(),reply=Db.id(),owner=db.one("SELECT id FROM app_user WHERE username=?",name+"b").get("id").toString();
        db.update("INSERT INTO reading_list(id,owner_id,title,introduction,dataset,catalog_revision,updated_at,visibility) VALUES(?,?,'list','','demo',?,?,'PUBLIC')",list,owner,releases.resolve(null),Db.now());
        db.update("INSERT INTO reading_list_follow(list_id,user_id) VALUES(?,?)",list,user);
        db.update("INSERT INTO research_team(id,owner_id,title,summary,discoverable,dataset,created_at) VALUES(?,?,'team','',FALSE,'demo',?)",team,owner,Db.now());
        db.update("INSERT INTO team_member(team_id,user_id,access_role,state) VALUES(?,?,'EDITOR','ACTIVE')",team,user);
        db.update("INSERT INTO forum_post(id,author_id,dataset,topic,body,state,created_at,edited_at) VALUES(?,?,'demo','topic','reply','LIVE',?,?)",reply,owner,Db.now(),Db.now());
        events.publish(user,"RESEARCH",list,"1","旧动态","lists.html?topic="+list);
        events.publish(user,"RESEARCH",list,"2","公开专题更新","lists.html?dataset=demo&topic="+list);
        events.publish(user,"TASK",team,"1","课题组有新任务","community.html?dataset=demo&teams=1&team="+team);
        events.publish(user,"INTERACTION",reply,"1","新回复","community.html?dataset=demo&forum=1&postId="+reply);
        String feed="inbox?activity=true&dataset=demo";
        assertEquals(3,post(feed,null).path("total").asInt());
        db.update("UPDATE reading_list SET visibility='PRIVATE' WHERE id=?",list);
        db.update("DELETE FROM team_member WHERE team_id=?",team);
        db.update("INSERT INTO interaction_block(owner_id,target_id) VALUES(?,?)",owner,user);
        assertEquals(0,post(feed,null).path("total").asInt());
        assertEquals(4,post("inbox",null).path("total").asInt());
        call(token,"me/inbox?activity=true",null,400);
        call(null,"me/"+feed,null,401);
    }

    private Map<String,String> authorization(String key) throws Exception {
        String href=call(key,"me/orcid/start",Map.of(),200).path("href").asText();
        assertTrue(href.startsWith("https://sandbox.orcid.org/oauth/authorize?"));
        return Map.of("code","test-code","state",href.split("&state=")[1]);
    }
    @Test void orcidRequiresSingleUseOwnStateAndUniqueVerifiedIdentity() throws Exception {
        when(orcid.exchange(anyString(),anyString())).thenThrow(new java.io.IOException("fixture outage"))
            .thenReturn(json.writeValueAsString(Map.of("orcid","0000-0002-1825-0097")));
        var failed=authorization(token);
        String path="me/orcid/finish";
        call(token,path,failed,400);
        call(token,path,failed,400);
        var proof=authorization(token);
        call(other,path,proof,400);
        call(token,path,proof,200);
        call(token,path,proof,400);
        call(other,path,authorization(other),409);
        assertEquals("0000-0002-1825-0097",post("resume",null).path("verifiedOrcid").asText());
        assertTrue(call(other,"me/resume",null,200).path("verifiedOrcid").asText().isEmpty());
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/me/orcid"))
            .header("Authorization","Bearer "+token).DELETE().build();
        assertEquals(200,http.send(request,HttpResponse.BodyHandlers.discarding()).statusCode());
        assertTrue(post("resume",null).path("verifiedOrcid").asText().isEmpty());
        verify(orcid,times(3)).exchange(eq("https://sandbox.orcid.org"),contains("grant_type=authorization_code"));
    }

    @Test void sessionResetAndClosure() throws Exception {
        String second=login();
        assertEquals(2,post("privacy",null).get("devices").size());
        post("privacy/signout-others",Map.of());call(second,"auth/me",null,401);
        post("privacy/password",Map.of("password",PASSWORD,"replacement",PASSWORD+"2"));
        call(token,"auth/me",null,401);token=auth.login(name,PASSWORD+"2").get("token").toString();
        String code=auth.newToken(),email=name+"@example.com";
        db.update("INSERT INTO desk_contact(user_id,email,verified_at) VALUES(?,?,?)",user,email,Db.now());
        db.update("INSERT INTO desk_challenge(token_hash,user_id,purpose,destination,issued_at,expires_at) VALUES(?,?,'RESET',?,?,?)",AuthService.hash(code),user,email,Db.now(),Db.now()+600000);
        var reset=Map.of("code",code,"replacement",PASSWORD);
        call(null,"auth/recovery/finish",reset,200);call(null,"auth/recovery/finish",reset,400);
        call(token,"auth/me",null,401);token=login();
        post("library/favorite",Map.of("workId",papers.getFirst()));
        var dump=post("privacy/export",null);
        assertEquals(1,dump.get("library_favorite").size());assertFalse(dump.toString().contains("passwordHash"));
        post("privacy/close",Map.of("password",PASSWORD,"confirmation","确认注销"));
        call(token,"auth/me",null,401);
        assertEquals(0,db.count("SELECT COUNT(*) FROM library_favorite WHERE user_id=?",user));
        assertEquals(1,db.count("SELECT COUNT(*) FROM work WHERE id=?",papers.getFirst()));
        assertThrows(ApiException.class,this::login);
    }
    @Test void verifyDigestAndRetryWithoutSendingOutside() throws Exception {
        String email=name+"@example.org";
        var start=Map.of("email",email,"password",PASSWORD);
        post("privacy/verify-request",start);
        post("privacy/verify-request",start);
        var challenge=ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(sender,times(1)).send(challenge.capture());
        String code=challenge.getValue().getText().strip().lines().toList().getLast();
        var proof=Map.of("code",code);
        call(other,"me/privacy/verify",proof,403);
        post("privacy/verify",proof);
        call(token,"me/privacy/verify",proof,400);
        assertEquals("OFF",post("privacy",null).get("contact").get("digest").asText());
        post("privacy/digest",Map.of("frequency","INSTANT"));
        events.publish(user,"TASK","work","1","private title","community.html");
        doThrow(new MailSendException("fixture outage")).doNothing().when(sender).send(any(SimpleMailMessage.class));
        mail.deliver();
        String id=db.one("SELECT id FROM desk_message WHERE user_id=? AND delivery_state='FAILED'",user).get("id").toString();
        call(other,"me/inbox/retry?id="+id,Map.of(),404);
        post("inbox/retry?id="+id,Map.of());
        mail.deliver();
        mail.deliver();
        verify(sender,times(3)).send(challenge.capture());
        assertFalse(challenge.getValue().getText().contains("private title"));
        assertEquals(1,db.count("SELECT COUNT(*) FROM desk_message WHERE user_id=? AND delivery_state='SENT'",user));
        post("privacy/digest",Map.of("frequency","OFF"));
        events.publish(user,"TASK","work","2","another title","community.html");
        assertEquals(1,db.count("SELECT COUNT(*) FROM desk_message WHERE user_id=? AND delivery_state='INBOX'",user));
    }
    @Test void publicCardIsOptInAndFieldFiltered() throws Exception {
        String scholar=Db.id();
        db.update("UPDATE app_user SET role='RESEARCHER',about_me='hidden text' WHERE id=?",user);
        db.update("INSERT INTO scholar(id,name,bio,simulated) VALUES(?,?,'',TRUE)",scholar,"Alias Demo");
        db.update("INSERT INTO portal_binding(user_id,scholar_id) VALUES(?,?)",user,scholar);
        var payload=new HashMap<String,Object>(Map.of("published",true,"fields",Map.of("education","not shared","aliases","VisibleAlias"),"visible",List.of("aliases"),"pinned",List.of()));
        post("resume",payload);
        String card=call(null,"research-card/"+scholar,null,200).toString();
        assertTrue(card.contains("VisibleAlias"));assertFalse(card.contains("not shared")||card.contains("hidden text"));
        assertTrue(call(null,"scholars?q=VisibleAlias&dataset=demo",null,200).toString().contains(scholar));
        payload.put("published",false);post("resume",payload);
        call(null,"research-card/"+scholar,null,404);
    }
}
