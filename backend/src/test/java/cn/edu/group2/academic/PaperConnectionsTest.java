package cn.edu.group2.academic;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties={
    "spring.datasource.url=${TEST_DB_URL:jdbc:h2:mem:paperconnections;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;NON_KEYWORDS=YEAR;DB_CLOSE_DELAY=-1}",
    "spring.datasource.username=${TEST_DB_USER:sa}", "spring.datasource.password=${TEST_DB_PASSWORD:}",
    "app.demo=true", "app.demo-count=64", "management.server.port=0", "app.crawl.worker-enabled=false"})
@Transactional
class PaperConnectionsTest {
    @Autowired PaperConnectionsController connections;
    @Autowired Db db;
    @Autowired ImportService imports;
    @Autowired WorkMergeService merges;
    @Autowired ObjectMapper json;
    @Autowired WebApplicationContext app;
    private AuthService.Actor admin;
    private final String topic = "Fixture-" + Db.id();
    private final String venue = "Journal-" + Db.id();

    @BeforeEach void setup() {
        admin = new AuthService.Actor(db.one("SELECT id FROM app_user WHERE username='admin'")
            .get("id").toString(), "admin", "Admin", "ADMIN");
    }

    record Fixture(String id, String doi, String key, long revision) {}

    private Fixture publish(boolean demo, String source, List<Map<String,String>> references,
                            List<ImportService.Contributor> authors, List<String> fields, String journal) {
        String doi = "10.5555/connection-" + Db.id();
        String key = "OpenAlex".equals(source) ? "W" + Integer.toUnsignedString(Db.id().hashCode()) : Db.id();
        var input = new ImportService.WorkInput("PAPER", "Paper " + doi, "2026", doi, null, null, null,
            "", journal, null, null, "UNKNOWN", demo, key, "https://example.org/paper", authors, List.of(), fields,
            Map.of("paperAccess", Map.of("references", references, "referencesSource", "Fixture",
                "referencesEvidenceUrl", "https://example.org/references")));
        imports.ingest(new ImportService.Batch(Db.id(), source, List.of(input)), admin);
        var row = db.one("SELECT id,revision FROM work WHERE doi=?", doi);
        return new Fixture(row.get("id").toString(), doi, key, ((Number)row.get("revision")).longValue());
    }

    private Fixture paper(List<Map<String,String>> refs) {
        return publish(true, "Fixture", refs, List.of(), List.of(topic), venue);
    }

    private JsonNode query(Fixture paper, Long revision) {
        return json.valueToTree(connections.connections(paper.id, revision));
    }

    @Test void referencesUseIdsNotFreeTextAndRespectReleaseDatasetAndMerge() throws Exception {
        var original = publish(true, "OpenAlex", List.of(), List.of(), List.of(), "");
        var target = paper(List.of());
        var doi = Map.of("doi", "HTTPS://DOI.ORG/" + original.doi.toUpperCase(Locale.ROOT));
        var openAlex = Map.of("openAlexId", original.key);
        var first = paper(List.of(doi));
        var second = paper(List.of(openAlex));
        var both = paper(List.of(doi, openAlex));
        paper(List.of(Map.of("citation", original.doi + " " + original.key)));
        publish(false, "Fixture", List.of(doi,openAlex), List.of(), List.of(topic), venue);
        assertEquals(0, query(original, target.revision).path("citing").size());
        assertEquals(1, query(original, first.revision).path("citing").size());
        assertEquals(0, query(target, second.revision).path("citing").size());

        merges.merge(new WorkMergeService.Merge(Db.id(), original.id, target.id, original.revision, target.revision,
            "合成重复记录归并", "https://example.org/merge"), admin);
        var merged = query(original, null);
        assertEquals(target.id, merged.path("id").asText());
        assertEquals(Set.of(first.id, second.id, both.id), new HashSet<>(merged.path("citing").valueStream()
            .map(value -> value.path("id").asText()).toList()));
        assertEquals(3, merged.path("citing").size());
        assertEquals(original.id, query(original, first.revision).path("id").asText());

        var response = MockMvcBuilders.webAppContextSetup(app).build()
            .perform(get("/api/works/" + target.id + "/connections?revision=" + merged.path("revision").asLong()))
            .andExpect(status().isOk()).andReturn().getResponse();
        assertEquals(3, json.readTree(response.getContentAsByteArray()).path("citing").size());
    }

    @Test void recommendationsPreferVerifiedAuthorLinksThenFieldsAndVenueWithinScope() {
        String scholar = "S-" + Db.id();
        db.update("INSERT INTO scholar(id,name,bio,simulated) VALUES(?,'合成作者','',TRUE)", scholar);
        var authors = List.of(new ImportService.Contributor(scholar,"合成作者","AUTHOR",null));
        var source = publish(true, "Fixture", List.of(), authors, List.of(topic), venue);
        var sameField = paper(List.of());
        var sameVenue = publish(true, "Fixture", List.of(), List.of(), List.of(), venue);
        var sameAuthor = publish(true, "Fixture", List.of(), authors, List.of(), "");
        publish(false, "Fixture", List.of(), List.of(), List.of(topic), venue);
        publish(true, "Fixture", List.of(), List.of(new ImportService.Contributor(null,"合成作者","AUTHOR",null)),
            List.of(), "");
        assertEquals(0, query(source, source.revision).path("related").size());
        var related = query(source, null).path("related");
        assertEquals(3, related.size());
        assertEquals(sameAuthor.id, related.at("/0/id").asText());
        assertEquals("同一作者", related.at("/0/reason").asText());
        assertEquals(sameField.id, related.at("/1/id").asText());
        assertEquals(sameVenue.id, related.at("/2/id").asText());
        db.update("UPDATE work_revision SET lifecycle_state='DELETED' WHERE id=?", sameAuthor.id);
        assertEquals(2, query(source, null).path("related").size());
        assertEquals(410, assertThrows(ApiException.class, () -> query(sameAuthor, null)).status);
    }

    @Test void unpublishedClassificationDoesNotLeakAndUnknownThemesDoNotMatch() {
        var a = publish(true, "Fixture", List.of(), List.of(), List.of(), "");
        var b = publish(true, "Fixture", List.of(), List.of(), List.of(), "");
        var c = publish(true, "Fixture", List.of(), List.of(), List.of(), "");
        for (var row : List.of(a,b,c)) {
            db.update("INSERT INTO paper_enrichment VALUES(?,?,?,NULL,NULL)", row.id, row.revision, c.revision);
            db.update("INSERT INTO paper_theme VALUES(?,?,?)", row.id, row.revision, row == c ? "unknown" : "software-testing");
        }
        assertEquals(0, query(a, b.revision).path("related").size());
        assertEquals("相同研究主题", query(a, c.revision).at("/related/0/reason").asText());
        assertEquals(b.id, query(a, c.revision).at("/related/0/id").asText());
        assertEquals(0, query(c, c.revision).path("related").size());
    }
}
