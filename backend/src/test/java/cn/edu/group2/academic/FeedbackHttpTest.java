package cn.edu.group2.academic;

import static org.junit.jupiter.api.Assertions.*;
import java.net.URI;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
    "spring.datasource.url=${TEST_DB_URL:jdbc:h2:mem:feedbackhttp;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;NON_KEYWORDS=YEAR;DB_CLOSE_DELAY=-1}",
    "spring.datasource.username=${TEST_DB_USER:sa}","spring.datasource.password=${TEST_DB_PASSWORD:}",
    "app.demo=true","app.demo-count=64","management.server.port=0","app.crawl.worker-enabled=false"})
class FeedbackHttpTest {
    @Autowired Db db;@Autowired FeedbackService feedback;@Autowired ObjectMapper json;@Autowired AuthService auth;
    @LocalServerPort int port;final HttpClient http=HttpClient.newHttpClient();String work,adminToken;
    @BeforeEach void setup() throws Exception {
        db.update("DELETE FROM feedback_event");db.update("DELETE FROM feedback_material");db.update("DELETE FROM public_feedback");db.update("DELETE FROM feedback_challenge");
        work=db.one("SELECT id FROM work WHERE type='PAPER' AND simulated=TRUE AND lifecycle_state<>'DELETED' AND NOT EXISTS(SELECT 1 FROM work_redirect_current r WHERE r.source_id=work.id) ORDER BY id LIMIT 1").get("id").toString();adminToken=login("admin","DemoPass2026!");
    }
    HttpResponse<String> request(String method,String path,Object body,String token) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).header("Content-Type","application/json");if(token!=null) builder.header("Authorization","Bearer "+token);
        return http.send(builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());
    }
    String login(String user,String password) throws Exception {var result=request("POST","/api/auth/login",Map.of("username",user,"password",password),null);assertEquals(200,result.statusCode(),result.body());return json.readTree(result.body()).get("token").asText();}
    String account() throws Exception {String user="feedback-"+Db.id().substring(0,9);auth.createUser(user,"FeedbackTest2026!",user,"USER");return login(user,"FeedbackTest2026!");}
    Map<String,Object> input(String kind,String target) {return new LinkedHashMap<>(Map.of("targetKind",kind,"targetId",target,"issueType","METADATA","description","原始私有问题说明","evidenceUrl","https://example.org/feedback-evidence"));}
    int answer(JsonNode challenge) {String[] parts=challenge.get("question").asText().split(" ");return Integer.parseInt(parts[0])+Integer.parseInt(parts[2]);}
    JsonNode create(Map<String,Object> input,String token) throws Exception {var response=request("POST","/api/feedback",input,token);assertEquals(200,response.statusCode(),response.body());return json.readTree(response.body());}
    JsonNode action(String id,int version,String action,String reason) throws Exception {var response=request("POST","/api/admin/feedback/"+id,Map.of("version",version,"action",action,"reason",reason),adminToken);assertEquals(200,response.statusCode(),response.body());return json.readTree(response.body());}
    @Test void anonymousChallengeIsRequiredSingleUseAndReceiptIsObjectScoped() throws Exception {
        var body=input("WORK",work);assertEquals(400,request("POST","/api/feedback",body,null).statusCode());
        var challenge=json.readTree(request("GET","/api/feedback/challenge",null,null).body());body.put("challengeId",challenge.get("id").asText());body.put("answer","wrong");
        assertEquals(400,request("POST","/api/feedback",body,null).statusCode());body.put("answer",Integer.toString(answer(challenge)));var submitted=create(body,null);String id=submitted.get("id").asText();
        assertEquals(400,request("POST","/api/feedback",body,null).statusCode());
        assertEquals(401,request("GET","/api/feedback/"+id,null,null).statusCode());
        assertEquals(403,request("POST","/api/feedback/"+id+"/status",Map.of("receipt","incorrect"),null).statusCode());
        var status=request("POST","/api/feedback/"+id+"/status",Map.of("receipt",submitted.get("receipt").asText()),null);assertEquals(200,status.statusCode());
        assertFalse(status.body().contains("receiptHash"));assertFalse(status.body().contains("clientHash"));assertTrue(status.body().contains("原始私有"));
        assertFalse(request("GET","/api/works/"+work,null,null).body().contains("原始私有"));
    }
    @Test void ownerCanSupplementAndAdminLeaseVersionsAndHistoryControlTheOutcome() throws Exception {
        String token=account(),other=account();String id=create(input("PORTAL","S1"),token).get("id").asText();
        assertEquals(403,request("GET","/api/feedback/"+id,null,other).statusCode());assertEquals(403,request("GET","/api/admin/feedback",null,token).statusCode());
        assertTrue(request("GET","/api/me/feedback",null,token).body().contains(id));assertFalse(request("GET","/api/me/feedback",null,other).body().contains(id));
        assertEquals(409,request("POST","/api/admin/feedback/"+id,Map.of("version",0,"action","RESOLVE","reason","not taken"),adminToken).statusCode());
        action(id,0,"TAKE","");action(id,1,"NEED_MORE_INFO","请提供官方门户依据");
        assertEquals(1,db.count("""
            SELECT COUNT(*) FROM desk_message m JOIN public_feedback f ON f.user_id=m.user_id
            WHERE f.id=? AND m.category='REVIEW' AND m.title='反馈需要补充资料' AND m.href='account.html#feedback'
            """,id));
        var supplement=Map.of("version",2,"description","补充后的机构来源证据","evidenceUrl","https://example.org/official-portal");
        assertEquals(403,request("POST","/api/feedback/"+id+"/supplement",supplement,other).statusCode());assertEquals(200,request("POST","/api/feedback/"+id+"/supplement",supplement,token).statusCode());
        assertEquals(409,request("POST","/api/feedback/"+id+"/supplement",supplement,token).statusCode());
        action(id,3,"TAKE","");var result=action(id,4,"RESOLVE","已核对原门户资料，说明补充在处理结论中，无需变更公共字段");
        assertEquals("RESOLVED",result.get("state").asText());assertEquals(2,result.get("materials").size());assertEquals("原始私有问题说明",result.get("materials").get(0).get("description").asText());
        assertEquals(409,request("POST","/api/admin/feedback/"+id,Map.of("version",5,"action","REJECT","reason","cannot reopen terminal"),adminToken).statusCode());
    }
    @Test void captchaExpiryClientBindingAndSubmitRateLimitAreEnforced() {
        String client=FeedbackService.clientKey("test-"+Db.id()),other=FeedbackService.clientKey("other");
        JsonNode challenge=json.valueToTree(feedback.challenge(client));var create=new FeedbackService.Create("WORK",work,"OTHER","问题","https://example.org/proof",challenge.get("id").asText(),Integer.toString(answer(challenge)));
        assertEquals(400,assertThrows(ApiException.class,()->feedback.create(create,null,other)).status);
        db.update("UPDATE feedback_challenge SET expires_at=0 WHERE id=?",challenge.get("id").asText());assertEquals(400,assertThrows(ApiException.class,()->feedback.create(create,null,client)).status);
        var u=db.one("SELECT id FROM app_user WHERE username='reader'");var actor=new AuthService.Actor(u.get("id").toString(),"reader","Reader","USER");
        for(int i=0;i<5;i++) feedback.create(new FeedbackService.Create("WORK",work,"OTHER","问题"+i,"https://example.org/proof",null,null),actor,client);
        assertEquals(429,assertThrows(ApiException.class,()->feedback.create(create,actor,client)).status);
        String challengeClient=FeedbackService.clientKey("challenge-"+Db.id());for(int i=0;i<10;i++) feedback.challenge(challengeClient);
        assertEquals(429,assertThrows(ApiException.class,()->feedback.challenge(challengeClient)).status);
    }
    @Test void feedbackInputsAndCorrectionGovernanceEndpointsDoNotAllowUnauthorizedChanges() throws Exception {
        String token=account();var body=input("WORK",work);
        for(var invalid:List.<Map<String,Object>>of(Map.of("targetKind","DB_TABLE"),Map.of("issueType","DELETE"),Map.of("description"," "),Map.of("evidenceUrl","javascript:alert(1)"))) {
            var changed=new LinkedHashMap<>(body);changed.putAll(invalid);assertEquals(400,request("POST","/api/feedback",changed,token).statusCode());
        }
        var template=json.readTree(request("GET","/api/works/"+work+"/correction-template",null,null).body());
        var revision=Map.of("baseRevision",template.get("baseRevision").asLong(),"work",template.get("work"),"reason","forbidden","evidenceUrl","https://example.org/proof","locked",true);
        assertEquals(401,request("POST","/api/admin/works/"+work+"/revision",revision,null).statusCode());assertEquals(403,request("POST","/api/admin/works/"+work+"/revision",revision,token).statusCode());
        var correction=Map.of("workId",work,"baseRevision",template.get("baseRevision").asLong(),"proposal",template.get("work"),"evidenceUrl","https://example.org/proof","evidence","用户不具备科研角色");
        assertEquals(403,request("POST","/api/correction-applications",correction,token).statusCode());
    }
    @Test void twoAdminTerminalActionsRaceWithExactlyOneWinner() throws Exception {
        String id=create(input("WORK",work),account()).get("id").asText();action(id,0,"TAKE","");var barrier=new CyclicBarrier(2);
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var a=pool.submit(()->{barrier.await();return request("POST","/api/admin/feedback/"+id,new FeedbackService.Action(1,"RESOLVE","一方处理依据",null),adminToken).statusCode();});
            var b=pool.submit(()->{barrier.await();return request("POST","/api/admin/feedback/"+id,new FeedbackService.Action(1,"REJECT","另一方处理依据",null),adminToken).statusCode();});
            assertEquals(Set.of(200,409),Set.of(a.get(15,TimeUnit.SECONDS),b.get(15,TimeUnit.SECONDS)));
        }
        assertEquals(3,db.count("SELECT COUNT(*) FROM feedback_event WHERE feedback_id=?",id));
    }
    @Test void correctionHttpObjectsAndOldVersionsArePrivateAndValidated() throws Exception {
        String token=account(),other=account();var user=json.readTree(request("GET","/api/auth/me",null,token).body());db.update("UPDATE app_user SET role='RESEARCHER' WHERE id=?",user.get("id").asText());
        var template=json.readTree(request("GET","/api/works/"+work+"/correction-template",null,null).body());
        @SuppressWarnings("unchecked") var proposal=(Map<String,Object>)json.convertValue(template.get("work"),Map.class);proposal.put("title","HTTP私有纠错提案"+Db.id().substring(0,8));
        var details=new LinkedHashMap<String,Object>(Map.of("workId",work,"baseRevision",template.get("baseRevision").asLong(),"proposal",proposal,"evidenceUrl","https://example.org/proof","evidence","私有证据原文不得泄漏"));
        var create=request("POST","/api/correction-applications",details,token);assertEquals(200,create.statusCode(),create.body());String id=json.readTree(create.body()).get("id").asText();
        assertEquals(403,request("GET","/api/claims/"+id,null,other).statusCode());assertEquals(403,request("POST","/api/correction-applications/"+id,Map.of("version",0,"details",details),other).statusCode());
        details.put("evidence","第二版依据");assertEquals(200,request("POST","/api/correction-applications/"+id,Map.of("version",0,"details",details),token).statusCode());
        assertEquals(409,request("POST","/api/correction-applications/"+id,Map.of("version",0,"details",details),token).statusCode());
        var record=json.readTree(request("GET","/api/claims/"+id,null,token).body());assertEquals("私有证据原文不得泄漏",record.get("materials").get(0).get("evidence").asText());
        assertFalse(request("GET","/api/works/"+work,null,null).body().contains("私有证据"));
        proposal.put("date","2026-02-30");assertEquals(400,request("POST","/api/correction-applications/"+id,Map.of("version",1,"details",details),token).statusCode());
    }
}
