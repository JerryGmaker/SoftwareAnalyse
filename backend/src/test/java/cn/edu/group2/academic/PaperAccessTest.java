package cn.edu.group2.academic;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.*;
import tools.jackson.databind.node.ObjectNode;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
    "spring.datasource.url=${TEST_DB_URL:jdbc:h2:mem:paperaccess;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;NON_KEYWORDS=YEAR;DB_CLOSE_DELAY=-1}",
    "spring.datasource.username=${TEST_DB_USER:sa}","spring.datasource.password=${TEST_DB_PASSWORD:}","app.demo=true","app.demo-count=64","management.server.port=0","app.crawl.worker-enabled=false"})
class PaperAccessTest {
    @Autowired GovernanceService governance;
    @Autowired Db db;@Autowired AuthService auth;@Autowired ImportService imports;@Autowired CatalogService catalog;@Autowired PaperAccessService papers;@Autowired CrossrefClient crossref;@Autowired ObjectMapper json;
    @Autowired PlatformTransactionManager transactions;
    @LocalServerPort int port;AuthService.Actor admin;
    @BeforeEach void setup() {admin=new AuthService.Actor(db.one("SELECT id FROM app_user WHERE username='admin'").get("id").toString(),"admin","Admin","ADMIN");}
    ImportService.WorkInput paper(String doi,Map<String,Object> details,String status,boolean simulated) {
        return new ImportService.WorkInput("PAPER","Paper access "+doi,"2026",doi,null,null,null,"","Journal",2,"FixtureCitation",status,simulated,doi+(simulated?"-demo":"-real"),"https://example.org/paper",List.of(),List.of(),List.of(),details);
    }
    String publish(ImportService.WorkInput input) {imports.ingest(new ImportService.Batch(Db.id(),"PaperAccessFixture",List.of(input)),admin);return db.one("SELECT id FROM work WHERE doi=? AND simulated=?",input.doi(),input.simulated()).get("id").toString();}
    JsonNode access(String id,Long revision) {return json.valueToTree(catalog.detail(id,revision)).get("paperAccess");}
    String doi() {return "10.5555/access-"+Db.id();}
    Map<String,Object> references(List<?> refs) {return new LinkedHashMap<>(Map.of("references",refs,"referenceTotal",refs.size(),"referencesSource","Fixture references","referencesEvidenceUrl","https://example.org/references"));}
    @Test void booleanExpressionsAndDirectFullTextWorkTogetherThroughTheCatalogApi() throws Exception {
        String marker="probe"+Db.id().replace("-","");
        var links=Map.of("oaSource","Fixture","oaEvidenceUrl","https://example.org/evidence");
        var fulltext=new HashMap<>(links);fulltext.put("oaPdfUrl","https://example.org/open.pdf");
        var landing=new HashMap<>(links);landing.put("oaLandingPage","https://example.org/article");
        String first=searchFixture(marker+" mutation testing Java",fulltext,"IEEE Transactions on Software Engineering");
        String second=searchFixture(marker+" fault injection Java",landing);
        searchFixture(marker+" mutation analysis testing Java",fulltext);
        searchFixture(marker+" fault injection Java Android",fulltext);
        String expression=marker+" AND (\"mutation testing\" OR \"fault injection\") AND NOT Android";
        var all=advancedSearch(expression, "");
        assertEquals(200,all.statusCode(),all.body());
        assertEquals(2,json.readTree(all.body()).path("total").asInt());
        assertEquals(Set.of(first,second),new HashSet<>(json.readTree(all.body()).path("items").valueStream().map(node->node.path("id").asText()).toList()));
        var open=advancedSearch(expression,"&openFulltext=true&ccfTier=A&from=2026&to=2026");
        assertEquals(200,open.statusCode(),open.body());
        assertEquals(1,json.readTree(open.body()).path("total").asInt());
        assertEquals(first,json.readTree(open.body()).at("/items/0/id").asText());
        var ccf=advancedSearch(expression,"&ccfTier=A");
        assertEquals(200,ccf.statusCode(),ccf.body());
        assertEquals(1,json.readTree(ccf.body()).path("total").asInt());
        assertEquals("A",json.readTree(ccf.body()).at("/items/0/ccfJournal/tier").asText());
        var mixed=advancedSearch("(NOT Java OR testing) AND NOT Android AND "+marker,"");
        assertEquals(200,mixed.statusCode(),mixed.body());
        assertEquals(2,json.readTree(mixed.body()).path("total").asInt());
        assertEquals(400,advancedSearch(marker+" AND (\"missing quote)","").statusCode());
    }
    private String searchFixture(String title,Map<String,String> access) {
        return searchFixture(title,access,"Journal");
    }
    private String searchFixture(String title,Map<String,String> access,String venue) {
        String doi=doi();
        return publish(new ImportService.WorkInput("PAPER",title,"2026",doi,null,null,null,"",venue,null,null,"OPEN",true,
            doi,"https://example.org/paper",List.of(),List.of(),List.of(),Map.of("paperAccess",access)));
    }
    private HttpResponse<String> advancedSearch(String expression,String suffix) throws Exception {
        var uri=URI.create("http://127.0.0.1:"+port+"/api/works?dataset=demo&type=PAPER&booleanQuery="+CrossrefClient.encode(expression)+suffix);
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(uri).build(),HttpResponse.BodyHandlers.ofString());
    }
    @Test void arxivLookupMatchesPreprintDoiAndVersionedLinksButNeverAnIncidentalNumber() {
        String arxiv="2412."+String.format(Locale.ROOT,"%05d",Math.floorMod(Db.id().hashCode(),100000));
        var linked=Map.of("oaSource","Fixture","oaEvidenceUrl","https://example.org/evidence",
            "oaPdfUrl","https://arxiv.org/pdf/"+arxiv+"v2.pdf");
        String paper=searchFixture("Published version",linked);
        String preprint=publish(paper("10.48550/arxiv."+arxiv,Map.of(),"UNKNOWN",true));
        publish(paper(doi(),Map.of("paperAccess",references(List.of(Map.of("citation","See arXiv:"+arxiv)))),"UNKNOWN",true));
        searchFixture("Unrelated "+arxiv,Map.of());
        for(String value:List.of(arxiv,"arXiv: "+arxiv+"v4","https://arxiv.org/abs/"+arxiv,"https://doi.org/10.48550/arXiv."+arxiv)) {
            var query=catalog.query(value,"PAPER","","","",null,null,"demo","relevance",0,10,null);
            var response=json.valueToTree(catalog.searchPreferredExact(query));
            assertEquals(arxiv,response.path("arxivId").asText());
            assertEquals(Set.of(paper,preprint),new HashSet<>(response.path("items").valueStream().map(node->node.path("id").asText()).toList()));
            assertEquals(2,json.valueToTree(catalog.stats(query)).at("/metrics/total").asInt());
        }
        assertTrue(FederatedPaperSearch.allowsArxiv(URI.create("https://export.arxiv.org/api/query?id_list="+arxiv+"&start=0&max_results=12&sortBy=relevance")));
        assertFalse(FederatedPaperSearch.allowsArxiv(URI.create("https://export.arxiv.org/api/query?id_list=other&start=0&max_results=12&sortBy=relevance")));
    }
    @Test void naturalLanguageSearchCombinesVerifiedVersionsAndRetainsResultsWhenOneSourceIsBusy() throws Exception {
        String question="如何使用变异测试评估单元测试？";
        var suggestions=SearchExpansion.suggest(question);
        assertTrue(suggestions.containsAll(List.of("mutation testing","unit testing")));
        var source=mock(OpenAlexClient.class);when(source.keyConfigured()).thenReturn(true);when(source.headers()).thenReturn(Map.of());
        var arxivCalls=new java.util.concurrent.atomic.AtomicInteger();
        OpenAlexTransport open=(uri,headers)->{
            if(uri.getPath().equals("/rate-limit")) return new OpenAlexTransport.Response(200,Map.of(),
                "{\"rate_limit\":{\"daily_remaining_usd\":0.9,\"endpoint_costs_usd\":{\"semantic\":0.001}}}");
            assertTrue(OpenAlexHttpTransport.allows(uri));assertTrue(uri.getRawQuery().contains("search.semantic="));
            assertTrue(java.net.URLDecoder.decode(uri.getRawQuery(),StandardCharsets.UTF_8).contains("mutation testing"));
            return new OpenAlexTransport.Response(200,Map.of(),"""
                {"results":[{"id":"https://openalex.org/W123","title":"Published software testing","doi":"https://doi.org/10.5555/paired","publication_year":2026,
                   "primary_location":{"version":"publishedVersion","source":{"display_name":"TSE"}}}]}
                """);
        };
        RegisteredSourceTransport arxiv=(uri,headers)->{
            assertTrue(FederatedPaperSearch.allowsArxiv(uri));
            arxivCalls.incrementAndGet();
            return new RegisteredSourceTransport.Response(200,Map.of(),"""
                <feed><entry><id>http://arxiv.org/abs/2405.15793v2</id><title>Early title version</title><published>2024-05-01T00:00:00Z</published>
                <arxiv:doi>10.5555/paired</arxiv:doi></entry></feed>
                """.getBytes(StandardCharsets.UTF_8));
        };
        var search=new FederatedPaperSearch(db,json,source,open,arxiv,1);
        try {
            var query=new FederatedPaperSearch.Query(question,"semantic",true,List.of("mutation testing"),true);
            var result=json.valueToTree(search.search(query));
            assertEquals(1,result.path("items").size());
            assertEquals("Published software testing",result.at("/items/0/title").asText());
            assertEquals(2,result.at("/items/0/versions").size());
            assertEquals("2405.15793",result.at("/items/0/versions/1/arxivId").asText());
            assertEquals("https://arxiv.org/pdf/2405.15793",result.at("/items/0/versions/1/fulltextUrl").asText());
            db.update("UPDATE federated_search_budget SET next_request_at=0 WHERE source='arXiv'");
            var remaining=json.valueToTree(search.search(query));
            assertEquals("LIMITED",remaining.at("/sources/OpenAlex").asText());
            assertEquals("Early title version",remaining.at("/items/0/title").asText());
            assertEquals(2,arxivCalls.get());
        } finally {search.close();}
        var request=URI.create("http://127.0.0.1:"+port+"/api/papers/search-expansions?q="+CrossrefClient.encode(question));
        var answer=HttpClient.newHttpClient().send(HttpRequest.newBuilder(request).build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(200,answer.statusCode(),answer.body());
        assertTrue(json.readTree(answer.body()).toString().contains("mutation testing"));
    }
    @Test void knownOaAndReferenceLinksHaveEvidenceAndVersionScopedLocalTargets() {
        String targetDoi=doi(),target=publish(paper(targetDoi,Map.of(),"UNKNOWN",true));String real=publish(paper(targetDoi,Map.of(),"UNKNOWN",false));
        var data=references(List.of(Map.of("doi",targetDoi,"title","Referenced title"),Map.of("citation","Unidentified reference text")));data.putAll(Map.of("oaSource","Repository fixture","oaEvidenceUrl","https://example.org/oa-evidence","oaLandingPage","https://example.org/open","oaPdfUrl","https://example.org/open.pdf"));
        String id=publish(paper(doi(),Map.of("paperAccess",data),"OPEN",true));var result=access(id,null);
        assertEquals(target,result.at("/references/0/local/id").asText());assertNotEquals(real,result.at("/references/0/local/id").asText());assertTrue(result.at("/references/1/local").isNull());assertTrue(result.at("/references/1/publisherUrl").isNull());
        assertTrue(result.get("oaCheckedAt").asLong()>0);assertTrue(result.get("citationCheckedAt").asLong()>0);assertTrue(result.get("referencesCheckedAt").asLong()>0);assertEquals("AVAILABLE",result.get("referencesState").asText());assertTrue(result.get("publisherUrl").asText().startsWith("https://doi.org/"));
    }
    @Test void unknownAndKnownEmptyReferencesAndIncompleteListsRemainDistinct() {
        String unknown=publish(paper(doi(),Map.of(),"UNKNOWN",true));assertEquals("UNKNOWN",access(unknown,null).get("referencesState").asText());assertTrue(access(unknown,null).get("oaCheckedAt").isNull());
        String empty=publish(paper(doi(),Map.of("paperAccess",references(List.of())),"UNKNOWN",true));assertEquals("KNOWN_EMPTY",access(empty,null).get("referencesState").asText());
        var partial=references(List.of(Map.of("citation","Only supplied item")));partial.put("referenceTotal",5);String part=publish(paper(doi(),Map.of("paperAccess",partial),"UNKNOWN",true));assertEquals("PARTIAL",access(part,null).get("referencesState").asText());
    }
    @Test void referenceTargetAppearingLaterDoesNotLeakIntoOldCatalog() {
        String targetDoi=doi();String id=publish(paper(doi(),Map.of("paperAccess",references(List.of(Map.of("doi",targetDoi)))),"UNKNOWN",true));long old=((Number)catalog.detail(id,null).get("revision")).longValue();assertTrue(access(id,old).at("/references/0/local").isNull());
        String target=publish(paper(targetDoi,Map.of(),"UNKNOWN",true));assertEquals(target,access(id,null).at("/references/0/local/id").asText());assertTrue(access(id,old).at("/references/0/local").isNull());
    }
    @Test void openAlexReferenceUsesTheAcceptedSourceIdAndRelease() {
        String key="W"+Integer.toUnsignedString(Db.id().hashCode());
        String citing=publish(paper(doi(),Map.of("paperAccess",references(List.of(Map.of("openAlexId",key)))),"UNKNOWN",false));
        long old=((Number)catalog.detail(citing,null).get("revision")).longValue();
        assertEquals("https://openalex.org/"+key,access(citing,old).at("/references/0/sourceUrl").asText());
        String doi=doi();
        var target=new ImportService.WorkInput("PAPER","OpenAlex reference target","2026",doi,null,null,null,"","Journal",null,null,"UNKNOWN",false,
            key,"https://openalex.org/"+key,List.of(),List.of(),List.of(),Map.of());
        imports.ingest(new ImportService.Batch(Db.id(),"OpenAlex",List.of(target)),admin);
        assertEquals("OpenAlex reference target",access(citing,null).at("/references/0/local/title").asText());
        assertTrue(access(citing,old).at("/references/0/local").isNull());
    }
    @Test void completeTitleAndDoiUseExactLookupWhileUnmatchedTitleKeepsKeywordResults() throws Exception {
        String doi=doi(),id=publish(paper(doi,Map.of(),"UNKNOWN",true));
        for(String text:List.of("Paper access "+doi,"https://doi.org/"+doi)) {
            var query=catalog.query(text,"PAPER","","","",2026,2026,"demo","relevance",0,10,null);
            var response=json.valueToTree(catalog.searchPreferredExact(query));
            assertTrue(response.path("exactLookup").asBoolean());assertEquals(id,response.at("/items/0/id").asText());
        }
        var partial=catalog.query("Paper access","PAPER","","","",null,null,"demo","relevance",0,10,null);
        assertEquals(catalog.search(partial).get("total"),catalog.searchPreferredExact(partial).get("total"));
        assertFalse(catalog.searchPreferredExact(partial).containsKey("exactLookup"));
        var path=URI.create("http://127.0.0.1:"+port+"/api/works?preferExact=true&dataset=demo&q="+CrossrefClient.encode("Paper access "+doi));
        var response=HttpClient.newHttpClient().send(HttpRequest.newBuilder(path).build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(200,response.statusCode(),response.body());
        assertTrue(json.readTree(response.body()).path("exactLookup").asBoolean());
    }
    @Test void adminQueuesOnlyArxivFullTextAndTheWorkerRecordsRobotsDenials() {
        String doi=doi();
        String id=publish(paper(doi,Map.of("paperAccess",Map.of("oaSource","OpenAlex","oaEvidenceUrl","https://api.openalex.org/works/W1001",
            "oaLandingPage","https://arxiv.org/abs/2405.15793v2")),"OPEN",false));
        RegisteredSourceTransport fixture=(uri,headers)->{
            assertEquals(URI.create("https://arxiv.org/robots.txt"),uri);
            return new RegisteredSourceTransport.Response(200,Map.of(),"User-agent: *\nDisallow: /pdf".getBytes(StandardCharsets.UTF_8));
        };
        var service=new PaperDocuments(db,json,fixture,transactions,true);
        var select=new PaperDocuments.Selection("https://doi.org/"+doi,"PDF",true,true);
        assertThrows(ApiException.class,()->service.select(select,new AuthService.Actor("user","user","User","USER")));
        assertEquals(id,service.select(select,admin).get("workId"));
        service.tick();
        var item=service.list().stream().filter(row->id.equals(row.get("workId"))).findFirst().orElseThrow();
        assertEquals("https://arxiv.org/pdf/2405.15793v2",item.get("sourceUrl"));
        assertEquals("ROBOTS_DENIED",item.get("state"));assertNotNull(item.get("nextRunAt"));
        service.select(new PaperDocuments.Selection(id,"PDF",false,false),admin);
        assertTrue(service.list().stream().filter(row->id.equals(row.get("workId"))).allMatch(row->!CrawlStore.flag(row,"scheduled")&&row.get("nextRunAt")==null));
        assertFalse(PaperDocuments.allows(URI.create("https://arxiv.org/pdf/2405.15793?url=http://localhost")));
        assertFalse(PaperDocuments.allows(URI.create("https://arxiv.org.attacker.test/pdf/2405.15793")));
        assertTrue(PaperDocuments.matches("PDF","application/pdf","%PDF-1.5".getBytes(StandardCharsets.US_ASCII)));
        assertFalse(PaperDocuments.matches("PDF","text/html","<html>%PDF-".getBytes(StandardCharsets.US_ASCII)));
        assertTrue(PaperDocuments.matches("HTML","text/html; charset=utf-8","<article class='ltx_document'><h1 class='ltx_title_document'>title</h1></article>".getBytes(StandardCharsets.UTF_8)));
    }
    @Test void metadataIsReadFromSavedHtmlAndPdf() throws Exception {
        var html="<meta name='citation_title' content='Archive Title'><meta name='citation_author' content='Researcher'>".getBytes(StandardCharsets.UTF_8);
        assertEquals(Map.of("title","Archive Title","author","Researcher"),PaperDocuments.metadata("HTML",html));
        var output=new java.io.ByteArrayOutputStream();
        try(var pdf=new org.apache.pdfbox.pdmodel.PDDocument()) {
            pdf.getDocumentInformation().setTitle("Archive Title");
            pdf.addPage(new org.apache.pdfbox.pdmodel.PDPage());pdf.save(output);
        }
        assertEquals(Map.of("title","Archive Title","pages",1),PaperDocuments.metadata("PDF",output.toByteArray()));
    }
    @Test void rejectedSourceCannotChangeCitationOrOaObservationEvidence() {
        String doi=doi(),id=publish(paper(doi,Map.of(),"UNKNOWN",true));long observed=access(id,null).get("citationCheckedAt").asLong();
        var later=paper(doi,Map.of("paperAccess",Map.of("oaSource","Rejected","oaEvidenceUrl","https://example.org/rejected","oaLandingPage","https://example.org/private")),"OPEN",true);
        imports.ingest(new ImportService.Batch(Db.id(),"RejectedConflictingSource",List.of(later)),admin);
        var after=access(id,null);assertEquals("UNKNOWN",after.get("oaStatus").asText());assertEquals("",after.get("oaSource").asText());assertTrue(after.get("oaCheckedAt").isNull());assertEquals(observed,after.get("citationCheckedAt").asLong());
    }
    @Test void invalidUrlsTypesDuplicateReferencesAndUnprovenOaAreRejected() {
        for(var fields:List.<Map<String,Object>>of(Map.of("oaLandingPage","javascript:alert(1)"),Map.of("oaSource","One field only"),Map.of("oaEvidenceUrl","https://user:pass@example.org/evidence"),Map.of("references","not-an-array"),references(List.of(Map.of())),references(List.of(Map.of("doi","invalid"))),references(List.of(Map.of("doi","10.5555/a"),Map.of("doi","https://doi.org/10.5555/A"))),Map.of("referenceTotal",1.5))) {
            assertThrows(ApiException.class,()->ImportService.normalize(paper(doi(),Map.of("paperAccess",fields),"UNKNOWN",true),"Fixture"));
        }
        var link=Map.<String,Object>of("oaSource","OA fixture","oaEvidenceUrl","https://example.org/evidence","oaLandingPage","https://example.org/pdf");assertThrows(ApiException.class,()->ImportService.normalize(paper(doi(),Map.of("paperAccess",link),"NOT_FOUND",true),"Fixture"));
    }
    @Test void resolverNormalizesDoiAndValidatesPublicHttpContract() throws Exception {
        String doi=doi(),id=publish(paper(doi,Map.of(),"UNKNOWN",true));var query=catalog.query("","","","","",null,null,"demo","year",0,20,null);
        var resolved=json.valueToTree(papers.resolve("https://doi.org/"+doi.toUpperCase(Locale.ROOT),query));assertEquals(id,resolved.at("/local/id").asText());
        String outside=doi();assertTrue(json.valueToTree(papers.resolve(outside,query)).get("local").isNull());
        var http=HttpClient.newHttpClient();for(String path:List.of("doi=not-doi","doi=10.5555/a&dataset=all")) assertEquals(400,http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/papers/resolve?"+path)).build(),HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(200,http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/papers/resolve?doi="+doi+"&dataset=demo")).build(),HttpResponse.BodyHandlers.ofString()).statusCode());
    }
    @Test void reprocessingCrossrefBibliographyPublishesOnlyAfterReviewAndPreservesTheOldVersion() {
        String doi=doi();
        var source=Map.of("DOI",doi,"type","journal-article","title",List.of("Bibliography upgrade"),
            "volume","007","issue","S1","page","e1-e9","article-number","e77");
        String body=json.writeValueAsString(Map.of("status","ok","message-type","work","message",source));
        var parsed=crossref.parse(Map.of("doi",doi),"https://api.crossref.org/works/"+doi,body,
            new CrossrefTransport.Response(200,Map.of(),body)).works().getFirst();
        ObjectNode legacy=json.valueToTree(parsed);
        var oldDetails=(ObjectNode)legacy.get("details");
        for(String field:List.of("volume","issue","pages","articleNumber")) oldDetails.remove(field);
        oldDetails.put("parserVersion","crossref-v2-references");
        var oldInput=json.treeToValue(legacy,ImportService.WorkInput.class);
        var initial=imports.ingestTrustedCrossref(new ImportService.Batch(Db.id(),"Crossref",List.of(oldInput)),admin);
        long oldRevision=((Number)initial.get("revision")).longValue();
        String id=db.one("SELECT id FROM work WHERE doi=? AND simulated=FALSE",doi).get("id").toString();

        var resubmitted=imports.ingestTrustedCrossref(new ImportService.Batch(Db.id(),"Crossref",List.of(parsed)),admin);
        assertEquals(1,((Number)resubmitted.get("conflicts")).intValue());
        assertEquals(oldRevision,((Number)resubmitted.get("revision")).longValue());
        assertFalse(json.valueToTree(catalog.detail(id,null)).get("details").has("pages"));
        assertEquals(1,db.count("SELECT COUNT(*) FROM source_record WHERE work_id=? AND source_name='Crossref'",id));
        var conflict=db.one("SELECT id,reason FROM metadata_conflict WHERE work_id=? AND state='OPEN'",id);
        assertEquals("REPROCESS_REVIEW_REQUIRED",conflict.get("reason"));
        governance.decide(conflict.get("id").toString(),new GovernanceService.Decision(0,oldRevision,"ADOPT","原始来源已核对卷、期、页和文章号",true),admin);

        var details=json.valueToTree(catalog.detail(id,null)).get("details");
        var old=json.valueToTree(catalog.detail(id,oldRevision)).get("details");
        for(var field:Map.of("volume","007","issue","S1","pages","e1-e9","articleNumber","e77").entrySet()) {
            assertEquals(field.getValue(),details.get(field.getKey()).asText());
            assertFalse(old.has(field.getKey()));
        }
        var repeated=imports.ingestTrustedCrossref(new ImportService.Batch(Db.id(),"Crossref",List.of(parsed)),admin);
        assertEquals(1,((Number)repeated.get("unchanged")).intValue());
        assertEquals(Boolean.TRUE,db.one("SELECT metadata_locked FROM work WHERE id=?",id).get("metadataLocked"));
    }
    @Test void crossrefReferencesAreBoundedStableAndFullTextLinksDoNotImplyOa() {
        String doi=doi(),target=doi();var refs=new ArrayList<Map<String,Object>>();refs.add(Map.of("DOI",target,"article-title","Target title"));for(int i=0;i<150;i++) refs.add(Map.of("unstructured","Reference "+i+" "+"x".repeat(800)));
        var item=Map.of("DOI",doi,"type","journal-article","title",List.of("Crossref paper"),"reference",refs,"reference-count",151,"link",List.of(Map.of("URL","https://example.org/full-text","content-type","application/pdf")));
        String body=json.writeValueAsString(Map.of("status","ok","message-type","work","message",item));var task=Map.<String,Object>of("doi",doi);var response=new CrossrefTransport.Response(200,Map.of(),body);
        var one=crossref.parse(task,"https://api.crossref.org/works/"+doi,body,response);var two=crossref.parse(task,"https://api.crossref.org/works/"+doi,body,response);assertEquals(1,one.works().size());assertEquals(one.works(),two.works());
        var input=one.works().getFirst();assertEquals("UNKNOWN",input.oaStatus());assertTrue(json.writeValueAsString(input.details()).length()<16000);ImportService.normalize(input,"Crossref");var access=json.valueToTree(input.details()).get("paperAccess");assertEquals(151,access.get("referenceTotal").asInt());assertTrue(access.get("references").size()<100);assertEquals(target,access.at("/references/0/doi").asText());assertFalse(access.has("oaPdfUrl"));
    }
}
