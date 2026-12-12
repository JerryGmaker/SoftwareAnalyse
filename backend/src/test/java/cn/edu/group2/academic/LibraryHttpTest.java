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
    "spring.datasource.url=${TEST_DB_URL:jdbc:h2:mem:libraryhttp;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;NON_KEYWORDS=YEAR;DB_CLOSE_DELAY=-1}",
    "spring.datasource.username=${TEST_DB_USER:sa}", "spring.datasource.password=${TEST_DB_PASSWORD:}",
    "app.demo=true", "app.demo-count=64", "management.server.port=0", "app.crawl.worker-enabled=false"})
class LibraryHttpTest {
    @LocalServerPort int port;
    @Autowired Db db;
    @Autowired ObjectMapper json;
    @Autowired AuthService auth;
    @Autowired LibraryService library;
    final HttpClient http = HttpClient.newHttpClient();
    String owner, work;

    @BeforeEach void prepare() {
        owner = token();
        work = db.one("""
            SELECT id FROM work WHERE type='PAPER' AND simulated=TRUE AND lifecycle_state='ACTIVE'
            AND NOT EXISTS(SELECT 1 FROM work_redirect_current r WHERE r.source_id=work.id)
            ORDER BY id LIMIT 1
            """).get("id").toString();
    }

    String token() {
        String username = "library-" + Db.id().substring(0, 10);
        auth.createUser(username, "LibraryTest2026!", username, "USER");
        return auth.login(username, "LibraryTest2026!").get("token").toString();
    }

    JsonNode call(String token, String suffix, Object body, int status) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/me/library" + suffix));
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (body != null) request.header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), suffix + " " + response.body());
        return json.readTree(response.body());
    }

    @Test void privateAndIdempotentFavoritesAllowExactTagsAndFolderMoves() throws Exception {
        String other = token();
        var add = Map.of("workId", work);
        call(null, "", null, 401);
        call(null, "/favorite", add, 401);
        call(owner, "/favorite", Map.of("workId", "missing"), 404);
        call(owner, "/favorite", add, 200);
        call(owner, "/favorite", Map.of("workId",work, "folder","  Group  ", "tags","100%，检索, 检索、review"), 200);
        call(owner, "/favorite", add, 200);
        var page = call(owner, "?folder=Group&tag=100%25", null, 200);
        assertEquals(1, page.get("total").asInt());
        assertEquals("100%,检索,review", page.at("/items/0/tags").asText());
        assertEquals(work, page.at("/items/0/id").asText());
        assertEquals(0, call(owner, "?tag=rev%25", null, 200).get("total").asInt());
        assertEquals(0, call(other, "?userId=someone-else", null, 200).get("total").asInt());
        var ids = Map.of("workIds", List.of(work));
        assertEquals(0, call(other, "/selection", ids, 200).size());
        assertEquals(1, call(owner, "/selection", ids, 200).size());
        var remove = Map.of("section","favorites", "key", work);
        assertEquals(0, call(other, "/remove", remove, 200).get("removed").asInt());
        call(other, "/folder", Map.of("from","Group", "to",""), 404);
        call(owner, "/folder", Map.of("from","Group", "to",""), 200);
        assertEquals(1, call(owner, "?folder=", null, 200).get("total").asInt());
        call(owner, "/clear", Map.of("section","favorites"), 400);
        assertEquals(1, call(owner, "/remove", remove, 200).get("removed").asInt());
    }

    @Test void progressSurvivesAnotherVisitAndIsIndependentOfFavorites() throws Exception {
        String other = token();
        var visit = Map.of("workId",work);
        var edit = Map.of("workId",work, "progress",77);
        call(owner, "/favorite", visit, 200);
        assertTrue(call(owner, "/reading", visit, 200).get("saved").asBoolean());
        call(owner, "/reading", edit, 200);
        call(other, "/reading", edit, 404);
        call(owner, "/reading", Map.of("workId",work, "progress",101), 400);
        assertEquals(77, call(owner, "/reading", visit, 200).get("progress").asInt());
        assertEquals(77, call(owner, "?section=reading", null, 200).at("/items/0/progress").asInt());
        call(owner, "/clear", Map.of("section","reading"), 200);
        var counts = call(owner, "", null, 200).get("counts");
        assertEquals(0, counts.get("reading").asInt());
        assertEquals(1, counts.get("favorites").asInt());
    }

    @Test void replayPreservesMultipleFiltersButNeverAReleasePageOrDestination() throws Exception {
        String other = token();
        var filters = Map.of("q",List.of("C++ & SQL"), "type",List.of("PAPER","PATENT"),
            "revision",List.of("1"), "page",List.of("4"), "dataset",List.of("demo"));
        call(owner, "/search", filters, 200);
        call(owner, "/search", filters, 200);
        call(owner, "/search", Map.of("destination",List.of("https://example.org")), 400);
        call(owner, "/search", Map.of("dataset",List.of("real")), 400);
        var page = call(owner, "?section=search", null, 200);
        assertEquals(1, page.get("total").asInt());
        assertEquals("dataset=demo&q=C%2B%2B+%26+SQL&type=PAPER&type=PATENT", page.at("/items/0/queryString").asText());
        var key = page.at("/items/0/id").asText();
        var remove = Map.of("section","search", "key",key);
        assertEquals(0, call(other, "/remove", remove, 200).get("removed").asInt());
        assertEquals(1, call(owner, "/remove", remove, 200).get("removed").asInt());
    }

    @Test void historyIsBoundedAndPaged() throws Exception {
        String user = db.one("SELECT user_id FROM auth_session WHERE token_hash=?", AuthService.hash(owner)).get("userId").toString();
        for (int i=0; i<101; i++) library.search(user, Map.of("q",List.of("compiler" + i)));
        var page = call(owner, "?section=search&page=8", null, 200);
        assertEquals(100, page.get("total").asInt());
        assertEquals(4, page.get("items").size());
        call(owner, "?section=search&page=-1", null, 400);
        assertEquals(100, call(owner, "/clear", Map.of("section","search"), 200).get("removed").asInt());
    }
}
