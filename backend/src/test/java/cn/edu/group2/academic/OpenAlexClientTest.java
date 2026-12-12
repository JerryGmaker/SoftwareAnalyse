package cn.edu.group2.academic;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import jakarta.validation.*;
import org.junit.jupiter.api.*;
import tools.jackson.databind.*;
import tools.jackson.databind.json.JsonMapper;

class OpenAlexClientTest {
    static final String TOKEN="fixture-openalex-token";
    static ValidatorFactory validation;
    final ObjectMapper json=JsonMapper.builder().build();
    final CrawlStore store=mock(CrawlStore.class);
    final OpenAlexTransport transport=mock(OpenAlexTransport.class);
    OpenAlexClient client;
    @BeforeAll static void validators() {validation=Validation.buildDefaultValidatorFactory();}
    @AfterAll static void closeValidators() {validation.close();}
    @BeforeEach void setup() {client=new OpenAlexClient(transport,store,json,validation.getValidator(),TOKEN);}
    static Map<String,Object> item(String number,String doi,String title) {
        var value=new LinkedHashMap<String,Object>();
        value.put("id","https://openalex.org/W"+number);value.put("doi",doi);value.put("title",title);value.put("type","article");
        value.put("publication_date","2025-03-04");value.put("publication_date_precision","day");value.put("publication_year",2025);
        value.put("updated_date","2025-04-01T12:34:56.123");value.put("cited_by_count",7);
        value.put("authorships",List.of(
            Map.of("raw_author_name","同名测试作者","author",Map.of("id","https://openalex.org/A101","display_name","同名测试作者","orcid","https://orcid.org/0000-0002-1825-0097"),
                "raw_affiliation_strings",List.of("Raw University"),"institutions",List.of(Map.of("id","https://openalex.org/I101","display_name","Raw University"))),
            Map.of("raw_author_name","同名测试作者","author",Map.of("id","https://openalex.org/A102","display_name","同名测试作者"),
                "raw_affiliation_strings",List.of("Raw University"),"institutions",List.of(Map.of("id","https://openalex.org/I102","display_name","Raw University")))));
        value.put("is_authors_truncated",true);
        value.put("primary_location",Map.of("source",Map.of("display_name","Fixture Journal","host_organization","https://openalex.org/P101","host_organization_name","Fixture Publisher")));
        value.put("open_access",Map.of("is_oa",true,"oa_status","gold"));
        value.put("best_oa_location",Map.of("is_oa",true,"landing_page_url","https://example.org/open/"+number,"pdf_url","https://example.org/open/"+number+".pdf"));
        value.put("abstract_inverted_index",Map.of("Graphs",List.of(0),"and",List.of(1),"networks",List.of(2)));
        value.put("referenced_works",List.of("https://openalex.org/W999"));return value;
    }
    static Map<String,Object> task(int page,int size,int records) {
        return new LinkedHashMap<>(Map.of("mode","BOUNDED","queryText","图谱 graph + &","nextCursor",page==1?"*":Integer.toString(page),
            "pageSize",size,"maxRecords",records,"received",(page-1L)*size));
    }
    static CrawlStore.Create create(int size,int pages,int records,String mode,String query) {
        return new CrawlStore.Create("openalex","",query,"",null,null,size,pages,null,mode,records,2020,2025,null);
    }
    static OpenAlexTransport.Response response(int code,String type,String body) {return new OpenAlexTransport.Response(code,Map.of("Content-Type",List.of(type)),body);}
    String envelope(int page,int size,long total,List<?> items) {return json.writeValueAsString(Map.of("meta",Map.of("page",page,"per_page",size,"count",total),"results",items));}
    CrawlPage parse(Map<String,Object> task,String body) {return client.parse(task,client.requestUri(task).toString(),body,response(200,"application/json",body));}
    @Test void scopeIsBoundedAndRejectsPartialPageBudgetsAndMixedSourceParameters() {
        assertDoesNotThrow(()->OpenAlexClient.validateScope(create(2,2,4,"BOUNDED","graph")));
        for(var invalid:List.of(create(2,2,3,"BOUNDED","graph"),create(2,2,4,"INCREMENTAL","graph"),create(2,2,4,"BOUNDED",""),create(2,2,4,"BOUNDED","x\ny")))
            assertEquals(400,assertThrows(ApiException.class,()->OpenAlexClient.validateScope(invalid)).status);
        assertThrows(ApiException.class,()->OpenAlexClient.validateScope(new CrawlStore.Create("openalex","1234-5678","graph","",null,null,2,2,null,"BOUNDED",4,null,null,null)));
        assertThrows(ApiException.class,()->OpenAlexClient.validateScope(new CrawlStore.Create("openalex","","graph","","2025-01-01","2025-01-02",2,2,null,"BOUNDED",4,null,null,null)));
        assertThrows(ApiException.class,()->OpenAlexClient.validateScope(new CrawlStore.Create("openalex","","graph","10.5555/fixture",null,null,2,2,null,"BOUNDED",4,null,null,null)));
    }
    @Test void storesOnlyUsableSourceKeywordsInOrder() {
        var paper=item("222","10.5555/kw","A paper");
        paper.put("keywords",List.of(Map.of("display_name","Graph"),Map.of("display_name",""),
            Map.of("display_name","Graph"),Map.of("display_name","软件测试")));
        assertTrue(client.requestUri(task(1,2,4)).getQuery().contains("keywords"));
        assertEquals(List.of("Graph","软件测试"),client.map(json.valueToTree(paper)).details().get("keywords"));
    }
    @Test void pageSizeAndOffsetStayFixedAndParametersCannotChangeHost() {
        var first=task(1,2,4);first.put("fromPublicationYear",2020);first.put("toPublicationYear",2025);
        var second=new LinkedHashMap<>(first);second.put("nextCursor","2");second.put("received",2L);
        URI a=client.requestUri(first),b=client.requestUri(second);
        assertEquals("api.openalex.org",a.getHost());assertTrue(a.getRawQuery().contains("page=1&per_page=2"));assertTrue(b.getRawQuery().contains("page=2&per_page=2"));
        String decoded=URLDecoder.decode(a.getRawQuery(),StandardCharsets.UTF_8);
        assertTrue(decoded.contains(",biblio,"));
        assertTrue(decoded.contains("search=图谱 graph + &"));assertTrue(decoded.contains("from_publication_date:2020-01-01"));assertTrue(decoded.contains("to_publication_date:2025-12-31"));
        assertFalse(a.toString().contains(TOKEN));assertFalse(a.toString().contains("api_key"));
        second.put("received",1L);assertEquals("INVALID_RESPONSE",assertThrows(CrawlFailure.class,()->client.requestUri(second)).code);
        first.put("maxRecords",3);assertThrows(CrawlFailure.class,()->client.requestUri(first));
    }
    @Test void whitelistRejectsCredentialsRedirectTargetsAndUnregisteredParameters() {
        assertTrue(OpenAlexHttpTransport.allows(client.requestUri(task(1,2,4))));assertTrue(OpenAlexHttpTransport.allows(URI.create("https://api.openalex.org/robots.txt")));
        for(String value:List.of("http://api.openalex.org/works","https://evil.example/works","https://api.openalex.org:443/works","https://u@api.openalex.org/works",
                "https://api.openalex.org/works#fragment","https://api.openalex.org/private","https://api.openalex.org/%77orks","https://api.openalex.org/robots.txt?x=1",
                "https://api.openalex.org/works?api_key=fixture","https://api.openalex.org/works?cursor=*","https://api.openalex.org/works?page=1&pa%67e=2",
                "https://api.openalex.org/works?search=fixture&filter=type%3Aarticle&per_page=2&page=1&cursor=*"))
            assertFalse(OpenAlexHttpTransport.allows(URI.create(value)),value);
    }
    @Test void exclusionsConsumeOffsetsAndTwoPagesDoNotRepeatSuccessfulItems() {
        var good=item("1001","10.5555/oa-unit-1","Fixture one");var excluded=item("1002","10.5555/oa-unit-2","Excluded dataset");excluded.put("type","dataset");
        var first=parse(task(1,2,4),envelope(1,2,4,List.of(good,excluded)));
        assertEquals(2,first.received());assertEquals(1,first.works().size());assertEquals(1,first.exclusions().size());assertEquals("2",first.nextCursor());assertFalse(first.finished());
        assertTrue(first.exclusions().getFirst().get("reason").toString().startsWith("UNSUPPORTED_GENRE"));
        var second=parse(task(2,2,4),envelope(2,2,4,List.of(item("1003","10.5555/oa-unit-3","Fixture three"),item("1004","10.5555/oa-unit-4","Fixture four"))));
        assertEquals(2,second.received());assertEquals("3",second.nextCursor());assertTrue(second.finished());
        assertTrue(second.works().stream().noneMatch(w->w.sourceKey().equals(first.works().getFirst().sourceKey())));
        var duplicate=parse(task(1,2,2),envelope(1,2,2,List.of(good,good)));assertEquals(2,duplicate.received());assertEquals(1,duplicate.works().size());assertEquals("DUPLICATE_SOURCE_IDENTIFIER",duplicate.exclusions().getFirst().get("reason"));
    }
    @Test void malformedOrPartialEnvelopesFailInsteadOfClaimingCompletion() {
        var good=item("1001","10.5555/oa-unit-1","Fixture");
        for(String body:List.of("{}","[]","not-json",envelope(2,2,2,List.of(good)),envelope(1,1,1,List.of(good)),envelope(1,2,5,List.of(good)),envelope(1,2,1,List.of(good,good)),"{\"meta\":{\"count\":1.5,\"page\":1,\"per_page\":2},\"results\":[]}"))
            assertEquals("INVALID_RESPONSE",assertThrows(CrawlFailure.class,()->parse(task(1,2,4),body)).code);
        var empty=parse(task(1,2,4),envelope(1,2,0,List.of()));assertTrue(empty.finished());assertEquals(0,empty.received());assertTrue(empty.works().isEmpty());
    }
    @Test void bearerOnlyGoesToBusinessEndpointAndNeverToUriOrRawPage() {
        var uris=new ArrayList<URI>();var headers=new ArrayList<Map<String,String>>();
        when(transport.get(any(URI.class),anyMap())).thenAnswer(call->{
            URI uri=call.getArgument(0);uris.add(uri);Map<String,String> sent=call.getArgument(1);headers.add(new LinkedHashMap<>(sent));
            if(uri.getPath().equals("/robots.txt")) return response(200,"text/plain","User-agent: *\nAllow: /\n");
            return response(200,"application/json",envelope(1,2,2,List.of(item("1001","10.5555/oa-unit-1","One"),item("1002","10.5555/oa-unit-2","Two"))));
        });
        var lease=new CrawlStore.Lease("fixture-task","openalex","fixture-lease",1,task(1,2,4));
        var page=client.fetch(lease);assertFalse(page.url().contains(TOKEN));assertFalse(page.raw().contains(TOKEN));
        new OpenAlexClient(transport,store,json,validation.getValidator(),"").fetch(lease);assertEquals(4,uris.size());
        for(int i=0;i<uris.size();i++) {assertFalse(uris.get(i).toString().contains(TOKEN));if(i==1) assertEquals("Bearer "+TOKEN,headers.get(i).get("Authorization"));else assertFalse(headers.get(i).containsKey("Authorization"));}
        String bad="fixture-key\r\nInjected: value";
        var rejected=assertThrows(IllegalArgumentException.class,()->new OpenAlexClient(transport,store,json,validation.getValidator(),bad));assertFalse(rejected.getMessage().contains(bad));
    }
    @Test void limitsAndChallengesCannotBecomeSuccessfulEmptyPages() {
        long before=Db.now();
        var failure=assertThrows(CrawlFailure.class,()->OpenAlexClient.requireSuccess(new OpenAlexTransport.Response(429,Map.of("Retry-After",List.of("54000"),"Content-Type",List.of("application/json")),"{}")));
        assertEquals("RATE_LIMITED",failure.code);assertTrue(failure.retryable);assertTrue(failure.retryAt>=before+54_000_000L);assertFalse(failure.resetCursor);
        for(int code:List.of(401,403,412,302)) {var restricted=assertThrows(CrawlFailure.class,()->OpenAlexClient.requireSuccess(response(code,"application/json","{}")));assertEquals("ACCESS_RESTRICTED",restricted.code);assertFalse(restricted.retryable);}
        for(int code:List.of(200,202)) assertEquals("ACCESS_CHALLENGE",assertThrows(CrawlFailure.class,()->OpenAlexClient.requireSuccess(response(code,"text/html","<html>verify you are human captcha</html>"))).code);
        when(transport.get(any(URI.class),anyMap())).thenAnswer(call->((URI)call.getArgument(0)).getPath().equals("/robots.txt")?response(200,"text/plain","User-agent: *\nAllow: /\n"):response(200,"text/html","<html>application shell</html>"));
        assertEquals("NON_JSON",assertThrows(CrawlFailure.class,()->client.fetch(new CrawlStore.Lease("fixture-task","openalex","fixture-lease",1,task(1,2,4)))).code);
    }
    @Test void externalPeopleAndInstitutionsRemainUnboundAndRetainedInRaw() {
        var work=client.map(json.valueToTree(item("1001","https://doi.org/10.5555/OA-UNIT","<i>Clean &amp; bounded</i>")));
        assertEquals("Clean & bounded",work.title());assertEquals("10.5555/oa-unit",work.doi());assertEquals("W1001",work.sourceKey());assertFalse(work.simulated());
        assertEquals(2,work.contributors().size());assertEquals(work.contributors().get(0).name(),work.contributors().get(1).name());
        assertTrue(work.contributors().stream().allMatch(c->c.scholarId()==null&&c.institutionId()==null&&c.orcid()==null&&c.role().equals("AUTHOR")));
        assertEquals(List.of("Raw University"),work.contributors().getFirst().rawAffiliations());assertTrue(work.institutionIds().isEmpty());assertTrue(work.fields().isEmpty());
        String raw=json.writeValueAsString(work.rawPayload());assertTrue(raw.contains("https://openalex.org/A101")&&raw.contains("https://openalex.org/A102")&&raw.contains("https://openalex.org/I101"));
        assertEquals(true,work.details().get("upstreamAuthorsTruncated"));assertEquals("UNCLASSIFIED",work.details().get("classificationStatus"));assertEquals("Fixture Publisher",work.details().get("publisher"));
        assertEquals(Instant.parse("2025-04-01T12:34:56.123Z").toEpochMilli(),work.sourceUpdatedAt());
        var references=json.valueToTree(work.details()).path("paperAccess");
        assertEquals("OpenAlex",references.path("referencesSource").asText());
        assertEquals("W999",references.at("/references/0/openAlexId").asText());
        assertTrue(validation.getValidator().validate(work).isEmpty());assertDoesNotThrow(()->ImportService.normalize(work,"OpenAlex"));
    }
    @Test void bibliographyPreservesPaginationAndDoesNotGuessWhatAnIsolatedLocatorMeans() {
        var raw=item("1001","10.5555/oa-unit-1","Bibliography");
        raw.put("biblio",Map.of("volume","07","issue","S1","first_page","S10","last_page","S16"));
        var details=client.map(json.valueToTree(raw)).details();
        assertEquals("07",details.get("volume"));assertEquals("S1",details.get("issue"));
        assertEquals("S10",details.get("firstPage"));assertEquals("S16",details.get("lastPage"));assertEquals("S10–S16",details.get("pages"));
        assertFalse(details.containsKey("articleNumber"));
        assertEquals(Map.of("firstPage","19","lastPage","19","pages","19"),
            OpenAlexClient.bibliography(json.valueToTree(Map.of("biblio",Map.of("first_page","19","last_page","19")))));
        assertEquals(Map.of("pageOrArticleNumber","094517"),
            OpenAlexClient.bibliography(json.valueToTree(Map.of("biblio",Map.of("first_page","094517")))));
        assertEquals(Map.of("lastPage","12"),
            OpenAlexClient.bibliography(json.valueToTree(Map.of("biblio",Map.of("last_page","12")))));
        assertTrue(OpenAlexClient.bibliography(json.readTree("{\"biblio\":null}")).isEmpty());
    }
    @Test void unknownDatePrecisionDoesNotInventAnExactJanuaryFirst() {
        for(var pair:Map.of("day","2025-03-04","month","2025-03","year","2025").entrySet()) {var raw=item("1001","10.5555/oa-unit-1","Date");raw.put("publication_date_precision",pair.getKey());assertEquals(pair.getValue(),OpenAlexClient.publicationDate(json.valueToTree(raw)));}
        var unknown=item("1001","10.5555/oa-unit-1","Date");unknown.put("publication_date","2025-01-01");unknown.remove("publication_date_precision");assertEquals("2025",OpenAlexClient.publicationDate(json.valueToTree(unknown)));
        unknown.put("publication_date_precision",null);assertEquals("2025",OpenAlexClient.publicationDate(json.valueToTree(unknown)));
        unknown.put("publication_date_precision","day");unknown.put("publication_date","2025-02-30");assertThrows(IllegalArgumentException.class,()->OpenAlexClient.publicationDate(json.valueToTree(unknown)));
        unknown.put("publication_date","2024-03-04");assertThrows(IllegalArgumentException.class,()->OpenAlexClient.publicationDate(json.valueToTree(unknown)));
        assertEquals(Instant.parse("2025-04-01T04:34:56Z").toEpochMilli(),OpenAlexClient.updated("2025-04-01T12:34:56+08:00"));assertNull(OpenAlexClient.updated("not-a-date"));assertNull(OpenAlexClient.updated(""));
    }
    @Test void abstractOrderingRejectsConflictingAndInvalidPositions() {
        assertEquals("A graph and graph analysis",client.abstractText(json.valueToTree(Map.of("analysis",List.of(4),"graph",List.of(1,3),"A",List.of(0),"and",List.of(2)))));
        assertEquals("",client.abstractText(json.readTree("null")));assertEquals("",client.abstractText(json.valueToTree(Map.of())));
        assertThrows(IllegalArgumentException.class,()->client.abstractText(json.valueToTree(Map.of("first",List.of(0),"other",List.of(0)))));
        assertThrows(IllegalArgumentException.class,()->client.abstractText(json.valueToTree(Map.of("word",List.of(-1)))));
        assertThrows(IllegalArgumentException.class,()->client.abstractText(json.valueToTree(Map.of("word",List.of(1.5)))));
        assertThrows(IllegalArgumentException.class,()->client.abstractText(json.readTree("[]")));
    }
    @SuppressWarnings("unchecked")
    @Test void unknownOaCitationsAndUnsafeLinksAreNotInvented() {
        var raw=item("1001","10.5555/oa-unit-1","Access");raw.remove("referenced_works");var open=client.map(json.valueToTree(raw));assertEquals("OPEN",open.oaStatus());assertEquals(7,open.citationCount());assertEquals("OpenAlex",open.citationSource());
        var access=(Map<String,Object>)open.details().get("paperAccess");assertEquals("OpenAlex",access.get("oaSource"));assertEquals("https://example.org/open/1001.pdf",access.get("oaPdfUrl"));assertFalse(access.containsKey("references"));assertDoesNotThrow(()->PaperAccessService.validate(open));
        raw.put("best_oa_location",Map.of("is_oa",true,"landing_page_url","file:///fixture.pdf","pdf_url","https://u:p@example.org/private.pdf"));
        var unsafe=(Map<String,Object>)client.map(json.valueToTree(raw)).details().get("paperAccess");assertFalse(unsafe.containsKey("oaLandingPage"));assertFalse(unsafe.containsKey("oaPdfUrl"));
        raw.put("open_access",Map.of("is_oa",false,"oa_status","closed"));var closed=client.map(json.valueToTree(raw));assertEquals("NOT_FOUND",closed.oaStatus());assertFalse(((Map<?,?>)closed.details().get("paperAccess")).containsKey("oaPdfUrl"));
        raw.remove("open_access");raw.remove("cited_by_count");var unknown=client.map(json.valueToTree(raw));assertEquals("UNKNOWN",unknown.oaStatus());assertFalse(unknown.details().containsKey("paperAccess"));assertNull(unknown.citationCount());assertNull(unknown.citationSource());
        raw.put("cited_by_count",-1);assertThrows(IllegalArgumentException.class,()->client.map(json.valueToTree(raw)));
    }
}
