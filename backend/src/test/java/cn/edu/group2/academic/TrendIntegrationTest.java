package cn.edu.group2.academic;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties={
    "spring.datasource.url=${TEST_DB_URL:jdbc:h2:mem:trends;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;NON_KEYWORDS=YEAR;DB_CLOSE_DELAY=-1}",
    "spring.datasource.username=${TEST_DB_USER:sa}", "spring.datasource.password=${TEST_DB_PASSWORD:}",
    "app.demo=true", "app.demo-count=64", "management.server.port=0", "app.crawl.worker-enabled=false",
    "APP_TRENDS_TRUSTED_PROXY="})
@Transactional
class TrendIntegrationTest {
    @Autowired Db db;
    @Autowired TrendService trends;
    @Autowired ImportService imports;
    @Autowired ObjectMapper json;
    @Autowired WebApplicationContext app;
    private MockMvc web;

    @BeforeEach void setup() {
        web = MockMvcBuilders.webAppContextSetup(app).build();
        db.update("DELETE FROM portal_trend");
    }

    private JsonNode ranking(String dataset, int days) {
        return json.valueToTree(trends.ranking(dataset, days));
    }

    @Test void searchTermsAreApprovedDeduplicatedAndNeedThreeDifferentClients() throws Exception {
        // A repeated client cannot manufacture a popular search by changing request headers.
        for (int i=1; i<=4; i++) {
            web.perform(post("/api/trends/search").header("X-Forwarded-For", "192.0.2." + i)
                .contentType("application/json").content(json.writeValueAsString(Map.of("dataset","real","term"," ＡＩ "))))
                .andExpect(status().isNoContent());
            trends.search("alice@private.example", "real", "address-" + i);
            trends.search("AI 张三", "real", "address-" + i);
        }
        assertEquals(1, db.count("SELECT COUNT(*) FROM portal_trend"));
        trends.search("Ai", "real", "second");
        trends.search("ai", "demo", "third");
        assertEquals(0, ranking("real", 7).path("keywords").size());
        trends.search("ai", "real", "third");
        var data = web.perform(get("/api/trends")).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsByteArray();
        var result = json.readTree(data);
        assertEquals("ai", result.at("/keywords/0/term").asText());
        assertEquals(3, result.at("/keywords/0/requests").asInt());
        assertFalse(result.toString().contains("visitorHash"));
        assertEquals(0, ranking("demo", 30).path("keywords").size());
        web.perform(get("/api/trends?days=31")).andExpect(status().isBadRequest());
        web.perform(get("/api/trends?dataset=private")).andExpect(status().isBadRequest());
    }

    @Test void sevenAndThirtyCalendarDayWindowsAreInclusiveAndExpireOldData() {
        for (var address : List.of("first", "second", "third")) trends.search("深度学习", "demo", address);
        for (int age : List.of(6, 7, 29, 30)) {
            db.update("UPDATE portal_trend SET event_day=?", TrendService.today().minusDays(age));
            assertEquals(age < 7 ? 1 : 0, ranking("demo", 7).path("keywords").size());
            assertEquals(age < 30 ? 1 : 0, ranking("demo", 30).path("keywords").size());
            trends.expire();
            assertEquals(age < 30 ? 3 : 0, db.count("SELECT COUNT(*) FROM portal_trend"));
        }
    }

    @Test void downloadRequestsNeedAnOpenPdfAndOnlyCurrentPublicWorksAreRanked() throws Exception {
        String paper = fixture(true), landingOnly = fixture(false);
        for (int i=0; i<2; i++) {
            web.perform(post("/api/trends/download").contentType("application/json")
                .content(json.writeValueAsString(Map.of("workId",paper)))).andExpect(status().isNoContent());
        }
        assertEquals(404, assertThrows(ApiException.class, () -> trends.download(landingOnly, "first")).status);
        // An admin's private archive must not make a landing-only public record eligible.
        db.update("""
            INSERT INTO paper_document(work_id,format,source_url,scheduled,claim_until,attempt,state,content_base64)
            VALUES(?,'PDF','https://example.org/archive',FALSE,0,1,'READY','JVBERi0=')
            """, landingOnly);
        web.perform(post("/api/trends/download").contentType("application/json")
            .content(json.writeValueAsString(Map.of("workId", landingOnly)))).andExpect(status().isNotFound());
        trends.download(paper, "second");
        var rows = ranking("demo", 7).path("downloads");
        assertEquals(1, rows.size());
        assertEquals(paper, rows.get(0).path("id").asText());
        assertEquals(2, rows.get(0).path("requests").asInt());
        assertEquals(0, ranking("real", 30).path("downloads").size());
        db.update("UPDATE work SET lifecycle_state='RETRACTED' WHERE id=?", paper);
        assertEquals(0, ranking("demo", 7).path("downloads").size());
        assertEquals(404, assertThrows(ApiException.class, () -> trends.download(paper, "third")).status);
    }

    @Test void forwardedAddressesAreOnlyAcceptedFromTheConfiguredGateway() {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr("192.0.2.10");
        request.addHeader("X-Forwarded-For", "192.0.2.11");
        var proxy = new TrendController(trends, "192.0.2.10");
        assertEquals("192.0.2.10", new TrendController(trends,"192.0.2.9").client(request));
        assertEquals("192.0.2.11", proxy.client(request));
        request.addHeader("X-Forwarded-For", "192.0.2.12");
        assertEquals("192.0.2.10", proxy.client(request));
        request.removeHeader("X-Forwarded-For");
        request.addHeader("X-Forwarded-For", "192.0.2.11, 192.0.2.12");
        assertEquals("192.0.2.10", proxy.client(request));
    }

    private String fixture(boolean pdf) {
        String doi = "10.5555/trend-" + Db.id();
        var links = Map.of("oaSource", "Fixture", "oaEvidenceUrl", "https://example.org/evidence",
            pdf ? "oaPdfUrl" : "oaLandingPage", "https://example.org/paper");
        var input = new ImportService.WorkInput("PAPER", "Fixture " + doi, "2026", doi, null, null, null,
            "", "Journal", null, null, "OPEN", true, doi, "https://example.org/paper", List.of(),
            List.of(), List.of(), Map.of("paperAccess", links));
        var admin = new AuthService.Actor(db.one("SELECT id FROM app_user WHERE username='admin'").get("id").toString(),
            "admin", "Admin", "ADMIN");
        imports.ingest(new ImportService.Batch(Db.id(), "TrendFixture", List.of(input)), admin);
        return db.one("SELECT id FROM work WHERE doi=?", doi).get("id").toString();
    }
}
