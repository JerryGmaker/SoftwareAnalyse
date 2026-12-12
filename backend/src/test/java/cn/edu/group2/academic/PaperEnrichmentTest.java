package cn.edu.group2.academic;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties={
    "spring.datasource.url=${TEST_DB_URL:jdbc:h2:mem:paper-enrichment;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;NON_KEYWORDS=YEAR;DB_CLOSE_DELAY=-1}",
    "spring.datasource.username=${TEST_DB_USER:sa}","spring.datasource.password=${TEST_DB_PASSWORD:}",
    "management.server.port=0","app.demo=true","app.crawl.worker-enabled=false"})
class PaperEnrichmentTest {
    @Autowired Db db;
    @Autowired ImportService imports;
    @Autowired CatalogService catalog;
    @Autowired CatalogReleaseService releases;
    @Autowired PaperEnrichmentService enrichment;
    @Autowired ObjectMapper json;

    @Test void fillsExistingAndNewPapersWithoutRewritingTheirSearchIndex() {
        String marker=Db.id();
        String oldDoi="10.91113/"+marker+"-old";
        var institution=Map.of("id","https://openalex.org/I102003","display_name","Fixture University","ror","https://ror.org/03yrm5c26");
        var raw=Map.<String,Object>of(
            "primary_topic",Map.of("display_name","Software Testing","field",Map.of("id","https://openalex.org/fields/17","display_name","Computer Science")),
            "authorships",List.of(Map.of("institutions",List.of(institution)),Map.of("institutions",List.of(institution))));
        long initial=ingest(oldDoi,"Automated software testing and database systems "+marker,"OpenAlex",raw);
        var original=catalog.search(catalog.query(oldDoi,"","","","",null,null,"real","relevance",0,10,initial));
        String id=json.valueToTree(original).at("/items/0/id").asText();
        assertFalse(id.isEmpty());
        assertFalse(catalog.detail(id,initial).containsKey("sourceInstitutions"));

        while(enrichment.processPage()) {}
        long enriched=releases.resolve(null);
        var detail=json.valueToTree(catalog.detail(id,enriched));
        assertEquals("Computer Science",detail.at("/fields/0/fieldName").asText());
        assertEquals("OPENALEX",detail.at("/fields/0/fieldSource").asText());
        assertEquals(1,detail.get("sourceInstitutions").size());
        assertEquals(2,detail.get("paperThemes").size());
        assertFalse(catalog.detail(id,initial).containsKey("sourceInstitutions"));
        assertEquals(1,db.count("SELECT COUNT(*) FROM work_revision WHERE id=?",id));

        var options=json.valueToTree(catalog.catalogOptions(enriched,"real"));
        assertTrue(options.path("sourceInstitutions").valueStream().anyMatch(row->row.path("name").asText().equals("Fixture University")));
        assertTrue(options.path("fields").valueStream().anyMatch(row->row.path("name").asText().equals("Computer Science")));
        assertTrue(json.valueToTree(catalog.catalogOptions(enriched,"demo")).path("sourceInstitutions").isEmpty());
        var filter=new org.springframework.util.LinkedMultiValueMap<String,String>();
        filter.set("q",oldDoi);
        filter.set("sourceInstitution","fixture UNIV");
        filter.set("revision",String.valueOf(initial));
        assertEquals(0L,catalog.search(catalog.requestQuery(filter)).get("total"));
        filter.set("revision",String.valueOf(enriched));
        assertEquals(1L,catalog.search(catalog.requestQuery(filter)).get("total"));
        filter.set("sourceInstitution","ror:03yrm5c26");
        assertEquals(1L,catalog.search(catalog.requestQuery(filter)).get("total"));
        filter.set("sourceInstitution","%");
        assertEquals(0L,catalog.search(catalog.requestQuery(filter)).get("total"));

        var statistics=json.valueToTree(catalog.stats(catalog.query(oldDoi,"","","","Computer Science",null,null,"real","relevance",0,10,enriched)));
        assertEquals(1,statistics.at("/metrics/papers").asInt());
        assertEquals(1,statistics.at("/coverage/papersEnriched").asInt());
        assertEquals("Fixture University",statistics.at("/institutions/0/name").asText());
        assertEquals(1,statistics.at("/institutions/0/count").asInt());
        assertEquals(2,statistics.get("paperThemes").size());

        String nextDoi="10.91113/"+marker+"-next";
        var crossref=Map.<String,Object>of("author",List.of(Map.of("affiliation",List.of(
            Map.of("name","Fixture University","id",List.of(Map.of("id-type","ROR","id","https://ror.org/03yrm5c26")))))));
        long newlyCollected=ingest(nextDoi,"Software architecture and design patterns "+marker,"Crossref",crossref);
        assertTrue(enrichment.processPage());
        assertFalse(enrichment.processPage());
        var next=catalog.query(nextDoi,"","","","Computer Science",null,null,"real","relevance",0,10,null);
        assertTrue(next.revision()>newlyCollected);
        var nextStats=json.valueToTree(catalog.stats(next));
        assertEquals(1,nextStats.at("/institutions/0/count").asInt());
        assertEquals("软件架构",nextStats.at("/paperThemes/0/name").asText());
    }

    private long ingest(String doi,String title,String source,Map<String,Object> raw) {
        var admin=db.one("SELECT id FROM app_user WHERE username='admin'");
        var actor=new AuthService.Actor(admin.get("id").toString(),"admin","Admin","ADMIN");
        var work=new ImportService.WorkInput("PAPER",title,"2024",doi,null,null,null,"","Test Venue",1,source,
            "UNKNOWN",false,doi,"https://doi.org/"+doi,List.of(),List.of(),List.of(),Map.of(),raw,null);
        return ((Number)imports.ingest(new ImportService.Batch(Db.id(),source,List.of(work)),actor).get("revision")).longValue();
    }
}
