package cn.edu.group2.academic;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import jakarta.annotation.PreDestroy;
import org.jsoup.Jsoup;
import org.jsoup.parser.Parser;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.*;

@Service
final class FederatedPaperSearch {
    private static final String ARXIV="https://export.arxiv.org/api/query";
    private static final Pattern ARXIV_ID=Pattern.compile("(?:[0-9]{4}\\.[0-9]{4,5}|[a-z-]+(?:\\.[A-Za-z-]+)?/[0-9]{7})(?:v[1-9][0-9]{0,3})?");
    private static final String SELECT="id,doi,title,publication_year,primary_location,locations,best_oa_location";
    private final Db db;
    private final ObjectMapper json;
    private final OpenAlexClient openAlex;
    private final OpenAlexTransport openTransport;
    private final RegisteredSourceTransport arxivTransport;
    private final int openLimit;
    private final ExecutorService executor=Executors.newVirtualThreadPerTaskExecutor();

    FederatedPaperSearch(Db db,ObjectMapper json,OpenAlexClient openAlex,OpenAlexTransport openTransport,
        RegisteredSourceTransport arxivTransport,@Value("${app.search.openalex-daily-limit:50}") int openLimit) {
        if(openLimit<0||openLimit>1000) throw new IllegalArgumentException("OpenAlex 搜索预算须为 0 至 1000 次每天");
        this.db=db;this.json=json;this.openAlex=openAlex;this.openTransport=openTransport;this.arxivTransport=arxivTransport;this.openLimit=openLimit;
    }

    @PreDestroy void close() {executor.shutdownNow();}

    record Query(String query,String mode,Boolean arxiv,List<String> terms,Boolean openFulltext) {}
    record Hit(String source,String title,String doi,String arxivId,String url,String venue,Integer year,boolean published,String fulltextUrl) {}
    record SourceResult(String state,List<Hit> hits) {}
    record Result(String title,String doi,String venue,Integer year,List<Hit> versions) {}

    Object search(Query input) {
        String query=validate(input.query());
        String mode=Objects.toString(input.mode(),"semantic");
        if(!Set.of("semantic","keyword").contains(mode)) throw ApiException.bad("请选择语义检索或关键词检索");
        var supplied=input.terms()==null?List.<String>of():input.terms();
        if(supplied.size()>12||supplied.stream().anyMatch(term->term==null||term.isBlank()||term.length()>100||term.codePoints().anyMatch(Character::isISOControl))) throw ApiException.bad("扩展词最多 12 项，每项不超过 100 字");
        var suggestions=SearchExpansion.suggest(query);
        if(!suggestions.containsAll(supplied)) throw ApiException.bad("请选择系统建议的扩展词");
        var selected=new LinkedHashSet<>(supplied);
        var open=CompletableFuture.supplyAsync(()->fromOpenAlex(query,mode,selected),executor);
        var arxiv=Boolean.TRUE.equals(input.arxiv())?CompletableFuture.supplyAsync(()->fromArxiv(query,List.copyOf(selected)),executor):
            CompletableFuture.completedFuture(new SourceResult("SKIPPED",List.of()));
        var a=open.join();var b=arxiv.join();
        var matches=merge(a.hits(),b.hits());
        String requested=requestedArxivId(query);
        if(!requested.isEmpty()) matches=matches.stream().filter(result->result.versions().stream()
            .anyMatch(hit->requested.equalsIgnoreCase(hit.arxivId()))).toList();
        if(Boolean.TRUE.equals(input.openFulltext())) matches=matches.stream().filter(result->result.versions().stream().anyMatch(hit->!hit.fulltextUrl().isEmpty())).toList();
        return Map.of("items",matches,"sources",Map.of("OpenAlex",a.state(),"arXiv",b.state()),"mode",mode);
    }

    static String validate(String query) {
        if(query==null||query.isBlank()||query.length()>500||query.codePoints().anyMatch(Character::isISOControl)) throw ApiException.bad("请输入 1 至 500 字的单行检索问题");
        return query.strip();
    }

    private SourceResult fromOpenAlex(String query,String mode,Set<String> terms) {
        if(!openAlex.keyConfigured()||openLimit==0) return new SourceResult("UNAVAILABLE",List.of());
        long lease=reserve("OpenAlex",openLimit,1000);
        if(lease==0) return new SourceResult("LIMITED",List.of());
        try {
            boolean semantic=mode.equals("semantic");
            var headers=openAlex.headers();
            var allowance=openTransport.get(URI.create(OpenAlexClient.ENDPOINT+"/rate-limit"),headers);
            if(allowance.status()==429) return limited("OpenAlex",lease,allowance.header("Retry-After"));
            if(allowance.status()!=200) return new SourceResult("FAILED",List.of());
            var budget=json.readTree(allowance.body()).path("rate_limit");
            var cost=budget.path("endpoint_costs_usd").path(semantic?"semantic":"search_rerank");
            if(!cost.isNumber()||!budget.path("daily_remaining_usd").isNumber()) return new SourceResult("FAILED",List.of());
            if(budget.path("daily_remaining_usd").asDouble()<cost.asDouble()+0.001)
                return limited("OpenAlex",lease,budget.path("resets_in_seconds").asText(""));
            String text=query;
            if(!terms.isEmpty()) {
                if(semantic) text+=". "+String.join(", ",terms);
                else text="("+query+") OR "+terms.stream().map(term->"\""+term+"\"").reduce((a,b)->a+" OR "+b).orElseThrow();
            }
            var uri=URI.create(OpenAlexClient.ENDPOINT+"/works?"+(semantic?"search.semantic=":"search=")+CrossrefClient.encode(text)+
                "&filter="+CrossrefClient.encode("type:article|preprint,is_retracted:false")+"&per_page=12&select="+CrossrefClient.encode(SELECT)+(semantic?"":"&rerank=true"));
            var response=openTransport.get(uri,headers);
            if(response.status()==429) return limited("OpenAlex",lease,response.header("Retry-After"));
            if(response.status()!=200) return new SourceResult("FAILED",List.of());
            var payload=json.readTree(response.body());
            var hits=payload.path("results");
            if(!hits.isArray()) return new SourceResult("FAILED",List.of());
            var result=new ArrayList<Hit>();
            for(var row:hits) {
                String id=row.path("id").asText("");
                String title=row.path("title").asText("");
                if(!id.matches("https://openalex\\.org/W[0-9]{1,30}")||title.isBlank()||title.length()>1000) continue;
                String doi=doi(row.path("doi").asText(""));
                var primary=row.path("primary_location");
                String arxiv=arxivId(primary.path("landing_page_url").asText(""));
                for(var location:row.path("locations")) {
                    if(!arxiv.isEmpty()) break;
                    arxiv=arxivId(location.path("landing_page_url").asText(""));
                }
                if(arxiv.isEmpty()&&doi.startsWith("10.48550/arxiv.")) arxiv=arxivId("https://arxiv.org/abs/"+doi.substring(15));
                String link=doi.isEmpty()?id:PaperAccessService.doiUrl(doi);
                if(!arxiv.isEmpty()&&doi.startsWith("10.48550/arxiv.")) link="https://arxiv.org/abs/"+arxiv;
                Integer year=row.path("publication_year").isIntegralNumber()?row.path("publication_year").asInt():null;
                var access=row.path("best_oa_location");
                String fulltext=access.path("is_oa").asBoolean(false)?publicUrl(access.path("pdf_url").asText("")):"";
                if(fulltext.isEmpty()&&!arxiv.isEmpty()) fulltext="https://arxiv.org/pdf/"+arxiv;
                result.add(new Hit("OpenAlex",title,doi,arxiv,link,primary.path("source").path("display_name").asText(""),year,
                    primary.path("version").asText("").equals("publishedVersion")&&!doi.startsWith("10.48550/arxiv."),fulltext));
                if(result.size()==12) break;
            }
            return new SourceResult(payload.path("meta").path("timed_out").asBoolean(false)?"PARTIAL":"OK",result);
        } catch(RuntimeException ex) {return new SourceResult("FAILED",List.of());}
        finally {release("OpenAlex",lease);}
    }

    private SourceResult fromArxiv(String query,List<String> terms) {
        long lease=reserve("arXiv",100,3000);
        if(lease==0) return new SourceResult("LIMITED",List.of());
        try {
            String search=String.join(" OR ",SearchExpansion.externalTerms(query,terms).stream()
                .map(value->"all:\""+value.replace("\""," ").replace("\\"," ")+"\"").toList());
            String identifier=requestedArxivId(query);
            String selector=identifier.isEmpty()?"search_query="+CrossrefClient.encode(search):"id_list="+CrossrefClient.encode(identifier);
            URI uri=URI.create(ARXIV+"?"+selector+"&start=0&max_results=12&sortBy=relevance");
            var response=arxivTransport.get(uri,Map.of("Accept","application/atom+xml","User-Agent","AcademicPlatform/0.8 (paper lookup)"));
            if(response.status()==429||response.status()==503) return limited("arXiv",lease,response.header("Retry-After"));
            if(response.status()!=200) return new SourceResult("FAILED",List.of());
            var feed=Jsoup.parse(response.body()==null?"":new String(response.body(),StandardCharsets.UTF_8),"",Parser.xmlParser());
            if(feed.selectFirst("feed")==null) return new SourceResult("FAILED",List.of());
            var hits=new ArrayList<Hit>();
            for(var entry:feed.select("entry")) {
                String id=arxivId(entry.select("id").text()),title=entry.select("title").text();
                if(id.isEmpty()||title.isBlank()||title.length()>1000) continue;
                var related=entry.getElementsByTag("arxiv:doi");
                String doi=doi(related.text());
                String date=entry.select("published").text();
                Integer year=date.matches("[0-9]{4}-.*")?Integer.valueOf(date.substring(0,4)):null;
                hits.add(new Hit("arXiv",title,doi,id,"https://arxiv.org/abs/"+id,"arXiv",year,false,"https://arxiv.org/pdf/"+id));
                if(hits.size()==12) break;
            }
            return new SourceResult("OK",hits);
        } catch(RuntimeException ex) {return new SourceResult("FAILED",List.of());}
        finally {release("arXiv",lease);}
    }

    private long reserve(String source,int budget,long delay) {
        long now=Db.now(),day=Math.floorDiv(now,86_400_000L),lease=now+60_000L;
        int updated=db.update("""
            UPDATE federated_search_budget SET requests=CASE WHEN window_day=? THEN requests+1 ELSE 1 END,
                window_day=?,next_request_at=?,lease_until=?
            WHERE source=? AND next_request_at<=? AND lease_until<=? AND (window_day<>? OR requests<?)
            """,day,day,now+delay,lease,source,now,now,day,budget);
        return updated==1?lease:0;
    }

    private void release(String source,long lease) {db.update("UPDATE federated_search_budget SET lease_until=0 WHERE source=? AND lease_until=?",source,lease);}

    private SourceResult limited(String source,long lease,String retryAfter) {
        long next=Math.max(Db.now()+60_000L,CrossrefClient.retryAfter(retryAfter));
        db.update("UPDATE federated_search_budget SET next_request_at=? WHERE source=? AND lease_until=?",next,source,lease);
        return new SourceResult("LIMITED",List.of());
    }

    static boolean allowsArxiv(URI uri) {
        if(!"https".equals(uri.getScheme())||!"export.arxiv.org".equals(uri.getHost())||uri.getPort()!=-1||uri.getRawUserInfo()!=null||
            uri.getRawFragment()!=null||!"/api/query".equals(uri.getRawPath())||uri.getRawQuery()==null||uri.getRawQuery().length()>11000) return false;
        var parameters=new HashMap<String,String>();
        try {
            for(String pair:uri.getRawQuery().split("&")) {
                var fields=pair.split("=",2);
                if(fields.length!=2||parameters.put(fields[0],URLDecoder.decode(fields[1],StandardCharsets.UTF_8))!=null) return false;
            }
        } catch(IllegalArgumentException ex) {return false;}
        boolean selector=parameters.getOrDefault("search_query","").startsWith("all:\"")||
            ARXIV_ID.matcher(parameters.getOrDefault("id_list","")).matches();
        return parameters.size()==4&&selector&&"0".equals(parameters.get("start"))&&
            "12".equals(parameters.get("max_results"))&&"relevance".equals(parameters.get("sortBy"));
    }

    /** Normalize a complete arXiv identifier, never a number embedded in a title. */
    static String requestedArxivId(String query) {
        String id=query.strip().replaceFirst("(?i)^(?:arxiv\\s*:\\s*|(?:(?:https?://(?:dx\\.)?doi\\.org/|doi:\\s*)?10\\.48550/arxiv\\.))","");
        if(id.startsWith("https://")||id.startsWith("http://")) return arxivId(id);
        return ARXIV_ID.matcher(id).matches()?id.replaceFirst("v[1-9][0-9]{0,3}$",""):"";
    }

    static String arxivId(String value) {
        if(!value.matches("https?://arxiv\\.org/(abs|pdf|html)/.*")) return "";
        String tail=value.replaceFirst("^https?://arxiv\\.org/(abs|pdf|html)/","").replaceFirst("\\.pdf$","");
        return ARXIV_ID.matcher(tail).matches()?tail.replaceFirst("v[1-9][0-9]{0,3}$",""):"";
    }

    private static String doi(String value) {
        try {return Objects.toString(ImportService.normalizeDoi(value),"");}
        catch(ApiException ex) {return "";}
    }
    private static String publicUrl(String value) {
        if(value.length()>2000) return "";
        try {
            GovernanceService.validUrl(value);
            return value;
        } catch(ApiException ex) {return "";}
    }

    static List<Result> merge(List<Hit> first,List<Hit> second) {
        record Ranked(Hit paper,double score) {}
        var groups=new ArrayList<List<Ranked>>();
        for(var source:List.of(first,second)) for(int i=0;i<source.size();i++) {
            var row=new Ranked(source.get(i),1.0/(20+i));
            var group=new ArrayList<Ranked>();group.add(row);
            for(var iterator=groups.iterator();iterator.hasNext();) {
                var previous=iterator.next();
                if(previous.stream().noneMatch(other->sameWork(row.paper(),other.paper()))) continue;
                group.addAll(previous);iterator.remove();
            }
            groups.add(group);
        }
        groups.sort(Comparator.<List<Ranked>>comparingDouble(group->group.stream()
            .collect(java.util.stream.Collectors.toMap(row->row.paper().source(),Ranked::score,Math::max))
            .values().stream().mapToDouble(Double::doubleValue).sum()).reversed());
        return groups.stream().map(group->{
            var versions=group.stream().sorted(Comparator.comparing((Ranked row)->row.paper().published()).reversed().thenComparing(Comparator.comparingDouble(Ranked::score).reversed()))
                .map(Ranked::paper).distinct().toList();
            var primary=versions.getFirst();
            return new Result(primary.title(),primary.doi(),primary.venue(),primary.year(),versions);
        }).toList();
    }

    private static boolean sameWork(Hit a,Hit b) {
        return a.url().equals(b.url())||!a.doi().isEmpty()&&a.doi().equals(b.doi())||!a.arxivId().isEmpty()&&a.arxivId().equals(b.arxivId());
    }
}
