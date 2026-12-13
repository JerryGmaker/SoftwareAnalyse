package cn.edu.group2.academic;

import com.github.benmanes.caffeine.cache.*;
import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/research")
public class ResearchController {
    private final AuthService auth;
    private final ResearchRelations relations;
    private final ResearchGraphService graph;
    private final FulltextRequests requests;
    private final ResearchReports reports;
    private final Cache<String, AtomicInteger> quotas=Caffeine.newBuilder()
        .expireAfterWrite(Duration.ofMinutes(1)).maximumSize(10000).build();

    private final jakarta.validation.Validator validator;

    ResearchController(AuthService auth,ResearchRelations relations,ResearchGraphService graph,
                       FulltextRequests requests,ResearchReports reports,jakarta.validation.Validator validator) {
        this.validator=validator;
        this.auth=auth; this.relations=relations; this.graph=graph; this.requests=requests; this.reports=reports;
    }

    @GetMapping("/works/{id}")
    Object work(@PathVariable String id,@RequestParam(defaultValue="real") String dataset,
                @RequestParam(required=false) Long revision,@RequestParam(defaultValue="0") int page) {
        return graph.work(id,dataset,revision,page);
    }

    @GetMapping("/notices/{id}")
    Object notices(@PathVariable String id,@RequestParam(defaultValue="real") String dataset,
                   @RequestParam(required=false) Long revision) {
        return relations.notices(id,dataset,revision);
    }

    @PostMapping("/proposals")
    Object propose(@Valid @RequestBody ResearchRelations.Proposal input,HttpServletRequest request) {
        return relations.propose(input,auth.require(request));
    }

    @GetMapping("/desk")
    Object desk(HttpServletRequest request,@RequestParam(defaultValue="") String state,@RequestParam(defaultValue="0") int page) {
        return relations.desk(auth.require(request),state,page);
    }

    record Batch(@NotEmpty @Size(max=25) List<ResearchRelations.Review> items) {}

    @PostMapping("/reviews")
    Object review(@Valid @RequestBody Batch batch,HttpServletRequest request) {
        var actor=auth.require(request);
        var results=new ArrayList<Object>();
        // Independent service transactions so one stale row never rolls back another decision.
        for(var decision:batch.items()) {
            if(decision==null||!validator.validate(decision).isEmpty()) {
                results.add(Map.of("id",decision==null?"":Objects.toString(decision.id(),""),"status",400,
                    "error","请检查记录编号、修订号、处理动作、说明和证据地址"));
                continue;
            }
            try {results.add(relations.review(decision,actor));}
            catch(ApiException e) {results.add(Map.of("id",decision.id(),"status",e.status,"error",e.getMessage()));}
        }
        return Map.of("items",results);
    }

    @GetMapping("/requests")
    Object list(HttpServletRequest request,@RequestParam(defaultValue="0") int page) {
        return requests.list(auth.require(request),page);
    }
    @PostMapping("/requests")
    Object ask(HttpServletRequest request,@Valid @RequestBody FulltextRequests.Ask input) {
        return requests.request(input,auth.require(request));
    }
    @PostMapping("/requests/{id}")
    Object respond(HttpServletRequest request,@PathVariable String id,@Valid @RequestBody FulltextRequests.Reply input) {
        return requests.respond(id,input,auth.require(request));
    }

    @PostMapping("/units")
    Object save(@Valid @RequestBody ResearchReports.Unit input,HttpServletRequest request) {
        return reports.save(input,auth.require(request));
    }
    @PostMapping("/stewards")
    Object grant(@Valid @RequestBody ResearchReports.Grant input,HttpServletRequest request) {
        return reports.grant(input,auth.require(request));
    }

    private void count(HttpServletRequest request,HttpServletResponse response,String scope,int limit) {
        String key=scope+AuthService.hash(Objects.toString(request.getRemoteAddr(),"local"));
        int used=quotas.get(key,k->new AtomicInteger()).incrementAndGet();
        response.setHeader("X-RateLimit-Limit",String.valueOf(limit));
        response.setHeader("X-RateLimit-Remaining",String.valueOf(Math.max(0,limit-used)));
        if(used>limit) {
            response.setHeader("Retry-After","60");
            throw new ApiException(429,"RESEARCH_LIMIT","当前查询次数较多，请一分钟后再试");
        }
    }

    @GetMapping("/report")
    Object report(@RequestParam MultiValueMap<String,String> parameters,HttpServletRequest request,HttpServletResponse response) {
        count(request,response,"report",20);
        return reports.report(parameters);
    }
    @GetMapping("/open/works")
    Object open(@RequestParam MultiValueMap<String,String> parameters,HttpServletRequest request,HttpServletResponse response) {
        count(request,response,"open",60);
        return reports.open(parameters);
    }
}
