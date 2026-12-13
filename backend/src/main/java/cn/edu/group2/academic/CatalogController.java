package cn.edu.group2.academic;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

@RestController
@RequestMapping("/api")
public class CatalogController {
    private final CatalogService catalog;
    private final PaperAccessService papers;
    private final SearchAgent searchAgent;
    private final FederatedPaperSearch external;
    private final PaperEnrichmentService enrichment;
    private final JournalRankingService rankings;
    private final AuthService auth;
    CatalogController(CatalogService catalog,PaperAccessService papers,FederatedPaperSearch external,SearchAgent searchAgent,
                      PaperEnrichmentService enrichment,JournalRankingService rankings,AuthService auth) {
        this.catalog=catalog;this.papers=papers;this.external=external;this.searchAgent=searchAgent;this.enrichment=enrichment;
        this.rankings=rankings;this.auth=auth;
    }
    @PutMapping("/admin/journal-rankings/{scheme}")
    Object publishRankings(jakarta.servlet.http.HttpServletRequest request,@PathVariable String scheme,
                           @jakarta.validation.Valid @RequestBody JournalRankingService.Edition edition) {
        return rankings.replace(scheme,edition,auth.require(request));
    }
    record ExpansionRequest(String q) {}
    @PostMapping("/works/expansions")
    Object expand(@RequestBody ExpansionRequest request) {return Map.of("queries",searchAgent.expand(request.q()));}
    @GetMapping("/papers/search-expansions") Object searchExpansions(@RequestParam String q) {return SearchExpansion.suggest(FederatedPaperSearch.validate(q));}
    @PostMapping("/papers/external-search") Object externalSearch(@RequestBody FederatedPaperSearch.Query query,jakarta.servlet.http.HttpServletResponse response) {
        return SearchTrace.measure(response,"external",()->external.search(query));
    }
    @GetMapping("/papers/resolve") Object resolve(@RequestParam String doi,@RequestParam(defaultValue="real") String dataset,@RequestParam(required=false) Long revision) {
        return papers.resolve(doi,catalog.query("","","","","",null,null,dataset,"relevance",0,20,revision));
    }
    @GetMapping({"/works","/statistics"})
    Object search(jakarta.servlet.http.HttpServletRequest request,jakarta.servlet.http.HttpServletResponse response,@RequestParam MultiValueMap<String,String> parameters) {
        return SearchTrace.measure(response,request.getRequestURI().endsWith("statistics")?"statistics":"catalog",()->read(request,parameters));
    }
    private Object read(jakarta.servlet.http.HttpServletRequest request,MultiValueMap<String,String> parameters) {
        boolean progress="respond-async".equalsIgnoreCase(request.getHeader("Prefer"));
        if(request.getRequestURI().endsWith("statistics")) return statistics(catalog.requestQuery(parameters),progress);
        boolean preferred=SearchCriteria.bool(parameters,"preferExact",false);
        var filters=new LinkedMultiValueMap<>(parameters);
        boolean quick=SearchCriteria.bool(parameters,"quick",false);
        filters.remove("preferExact");
        filters.remove("quick");
        var page=catalog.requestPage(filters,preferred,quick);
        var query=page.query();
        Map<String,Object> result=page.hit();
        if(quick && result==null) {
            try {result=catalog.quickSearch(query,preferred);}
            catch(QueryTimeoutException ex) {
                if(!progress) throw ex;
                var pending=catalog.pendingSearch(query,preferred);
                if(pending==null) return ResponseEntity.accepted().body(catalog.deferSearch(query,preferred));
                result=pending;
            }
        }
        if(result==null) result=catalog.pendingSearch(query,preferred);
        if(result==null) {
            try {
                result=preferred?catalog.searchPreferredExact(query):catalog.search(query);
            } catch(QueryTimeoutException ex) {
                if(!progress) throw ex;
                return ResponseEntity.accepted().body(catalog.deferSearch(query,preferred));
            }
        }
        if(result.containsKey("searchStatus")) {
            if(!progress) throw new ApiException(503,"BUSY","宽范围检索正在处理，请稍后重试。");
            return ResponseEntity.accepted().body(result);
        }
        if(searchAgent.enabled()) {
            var enhanced=new LinkedHashMap<>(result);
            enhanced.put("searchAgentEnabled",true);
            return enhanced;
        }
        if(!query.criteria().variants().isEmpty()) return result;
        var variants=SearchExpansion.glossaryVariants(query.q());
        if(variants.isEmpty()) return result;
        var enhanced=new LinkedHashMap<>(result);
        enhanced.put("searchGlossaryVariants",variants);
        return enhanced;
    }
    private Object statistics(CatalogService.Query query,boolean progress) {
        if(!progress) return catalog.stats(query);
        var pending=catalog.pendingPublicStatistics(query);
        if(pending!=null) return pending.containsKey("metrics")?pending:ResponseEntity.accepted().body(pending);
        try {
            return catalog.stats(query);
        } catch(QueryTimeoutException ex) {
            return ResponseEntity.accepted().body(catalog.deferStatistics(query));
        }
    }
    @GetMapping("/works/{id}") Object detail(@PathVariable String id,@RequestParam(required=false) Long revision) {return catalog.detail(id,revision);}
    @GetMapping("/scholars") Object scholars(@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="real") String dataset,@RequestParam(required=false) Integer page,@RequestParam(defaultValue="20") int size,
        @RequestParam(defaultValue="") String institution,@RequestParam(defaultValue="") String field,@RequestParam(defaultValue="profile") String fieldScope,@RequestParam(defaultValue="true") boolean includeDescendants,@RequestParam(required=false) Long revision) {
        return catalog.scholars(q,dataset,institution,field,fieldScope,includeDescendants,page,size,revision);
    }
    @GetMapping("/papers/enrichment") Object paperEnrichment() {return enrichment.progress();}
    @GetMapping("/reference") Object reference(@RequestParam(required=false) Long revision,@RequestParam(required=false) String dataset) {
        return dataset==null?catalog.referenceData(revision):catalog.catalogOptions(revision,dataset);
    }
}
