package cn.edu.group2.academic;

import com.github.benmanes.caffeine.cache.*;
import jakarta.servlet.http.HttpServletRequest;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.regex.*;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.transaction.annotation.*;
import org.springframework.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/works")
class SearchTools {
    private final Db db;
    private final CatalogService catalog;
    private final PaperAccessService papers;
    private final Semaphore readers=new Semaphore(2);
    private final Cache<CatalogService.Query,List<Suggestion>> suggestions=Caffeine.newBuilder()
        .maximumSize(192).expireAfterWrite(Duration.ofMinutes(3)).build();
    private static final int MAX_FILE=5*1024*1024;
    private static final Pattern DOI=Pattern.compile("(?i)\\b10\\.\\d{4,9}/[-._;()/:a-z0-9+]{1,260}");
    SearchTools(Db db,CatalogService catalog,PaperAccessService papers) {
        this.db=db; this.catalog=catalog; this.papers=papers;
    }
    record Suggestion(String field,String label,String value) {}
    private CatalogService.Query scope(String dataset,Long revision) {
        return catalog.query("","","","","",null,null,dataset,"relevance",0,10,revision);
    }

    @GetMapping("/completions")
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=3)
    public List<Suggestion> complete(@RequestParam String q,@RequestParam(defaultValue="real") String dataset,@RequestParam(required=false) Long revision) {
        String text=q.strip();
        if(text.length()<2 || text.length()>80 || SearchIntent.identifier(text)) return List.of();
        var key=catalog.query(text,"","","","",null,null,dataset,"relevance",0,10,revision);
        return suggestions.get(key,this::candidates);
    }

    private List<Suggestion> candidates(CatalogService.Query key) {
        var all=catalog.filter(scope(key.dataset(),key.revision()));
        String needle=key.q();
        String like="%"+needle.replace("!","!!").replace("%","!%").replace("_","!_")+"%";
        var result=new ArrayList<Suggestion>();
        String institutionId=InstitutionSql.canonical("wi.institution_id",key.revision());
        String institution=InstitutionSql.name(institutionId,key.revision());
        var args=new ArrayList<>(all.args());args.add(like);
        for(String field:List.of("title","author","institution","venue")) {
            String value=switch(field) {
                case "author"->"c.name";
                case "institution"->institution;
                case "venue"->"w.venue";
                default->"w.title";
            };
            String join=switch(field) {
                case "author"->" JOIN contributor_revision c ON c.work_id=w.id AND c.revision=w.revision AND c.role='AUTHOR' ";
                case "institution"->" JOIN work_institution_revision wi ON wi.work_id=w.id AND wi.revision=w.revision ";
                default->" ";
            };
            String code=field.equals("institution")?institutionId:value;
            for(var row:db.rows("SELECT DISTINCT "+value+" AS label,"+code+" AS selected FROM work_revision w"+join+
                " WHERE "+all.sql()+" AND LOWER("+value+") LIKE ? ESCAPE '!' ORDER BY label LIMIT 3",args.toArray())) {
                String label=row.get("label").toString();
                if(label.length()<=500) result.add(new Suggestion(field,label,row.get("selected").toString()));
            }
        }
        if(needle.length()<=48 && !needle.matches(".*\\d.*")) {
            var vocabulary=new LinkedHashSet<String>();
            for(var group:SearchExpansion.concepts()) vocabulary.addAll(group);
            if(result.isEmpty() && needle.length()>=3) {
                var options=new ArrayList<>(all.args());options.add(needle.substring(0,needle.offsetByCodePoints(0,1))+"%");
                for(var row:db.rows("SELECT DISTINCT t.term FROM search_term t JOIN work_revision w ON w.id=t.work_id AND w.revision=t.revision WHERE "+
                        all.sql()+" AND t.term LIKE ? ORDER BY t.term LIMIT 200",options.toArray())) vocabulary.add(row.get("term").toString());
            }
            int edits=needle.length()>=7?2:1;
            vocabulary.stream().filter(value->Math.abs(value.length()-needle.length())<=edits && !value.equalsIgnoreCase(needle))
                .map(value->Map.entry(value,distance(value.toLowerCase(Locale.ROOT),needle)))
                .filter(entry->entry.getValue()<=edits).sorted(Map.Entry.comparingByValue()).limit(2)
                .forEach(entry->result.add(new Suggestion("correction",entry.getKey(),entry.getKey())));
        }
        return List.copyOf(result);
    }

    private static int distance(String a,String b) {
        int[] row=new int[b.length()+1];
        for(int j=0;j<row.length;j++) row[j]=j;
        for(int i=1;i<=a.length();i++) {
            int diagonal=row[0];row[0]=i;
            for(int j=1;j<=b.length();j++) {
                int old=row[j];
                row[j]=Math.min(Math.min(row[j-1],old)+1,diagonal+(a.charAt(i-1)==b.charAt(j-1)?0:1));
                diagonal=old;
            }
        }
        return row[b.length()];
    }

    @GetMapping("/relax")
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Object relax(@RequestParam MultiValueMap<String,String> params) {
        var initial=catalog.requestQuery(params);
        var options=new ArrayList<Map<String,Object>>();
        for(String field:List.of("from","to","venue","publisher","sourceInstitution","institution")) {
            if(!params.containsKey(field)) continue;
            var next=new LinkedMultiValueMap<String,String>(params);
            next.set("revision",String.valueOf(initial.revision()));next.remove(field);
            var f=catalog.filter(catalog.requestQuery(next));
            options.add(Map.of("remove",field,"total",db.count("SELECT COUNT(*) FROM work_revision w WHERE "+f.sql(),f.args().toArray())));
        }
        return Map.of("revision",initial.revision(),"options",options);
    }

    record DoiSet(String dataset,Long revision,List<String> dois,List<String> titles) {
        DoiSet(String dataset,Long revision,List<String> dois) { this(dataset,revision,dois,null); }
    }
    @PostMapping("/local-matches")
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Object matches(@RequestBody DoiSet body) {
        if(body.dois()==null||body.dois().size()>100) throw ApiException.bad("单次最多核对 100 个 DOI");
        var scope=scope(body.dataset(),body.revision());
        var ids=new LinkedHashSet<String>();
        for(var raw:body.dois()) {
            if(raw==null||raw.length()>300) throw ApiException.bad("无效 DOI");
            String doi=ImportService.normalizeDoi(raw);
            if(doi!=null) ids.add(doi);
        }
        var titles=new LinkedHashSet<String>();
        if(body.titles()!=null) {
            if(body.titles().size()>24) throw ApiException.bad("单次最多核对 24 个题名");
            for(var title:body.titles()) {
                if(title==null || title.length()>500 || title.codePoints().anyMatch(Character::isISOControl))
                    throw ApiException.bad("请提供不超过 500 字的单行题名");
                if(!title.isBlank()) titles.add(title.strip().toLowerCase(Locale.ROOT));
            }
        }
        // Title equality can only suggest a duplicate. Never collapse two records on this signal.
        List<Map<String,Object>> candidates=List.of();
        if(!titles.isEmpty()) {
            var filter=catalog.filter(scope);
            var args=new ArrayList<>(filter.args());args.addAll(titles);
            candidates=db.rows("SELECT w.id,w.title,w.doi FROM work_revision w WHERE w.type='PAPER' AND "+
                filter.sql()+" AND LOWER(TRIM(w.title)) IN ("+String.join(",",Collections.nCopies(titles.size(),"?"))+
                ") ORDER BY w.id LIMIT 48",args.toArray());
        }
        return Map.of("revision",scope.revision(),"matches",papers.local(ids,scope.dataset().equals("demo"),scope.revision()),
            "titleMatches",candidates);
    }

    @PostMapping(value="/pdf-candidate",consumes="application/pdf")
    Object pdf(HttpServletRequest request) {
        if (!"extract-first-page".equals(request.getHeader("X-PDF-Consent")))
            throw ApiException.bad("请先确认有权上传此 PDF 并同意提取首页文字");
        if(!readers.tryAcquire()) throw new ApiException(429,"PDF_BUSY","解析繁忙，请稍后重试或手动填写");
        try {
            if(request.getContentLengthLong()>MAX_FILE) throw ApiException.bad("PDF 文件不得超过 5 MB");
            byte[] bytes=request.getInputStream().readNBytes(MAX_FILE+1);
            return extract(bytes);
        } catch(IOException | IllegalArgumentException error) {
            return Map.of("warning","无法读取 PDF。请手动填写题名或 DOI。");
        } finally { readers.release(); }
    }

    static Map<String,String> extract(byte[] data) throws IOException {
        if(data.length>MAX_FILE || data.length<8 || !new String(data,0,5,StandardCharsets.US_ASCII).equals("%PDF-"))
            throw ApiException.bad("请提供真实的 PDF 文件，大小不超过 5 MB");
        try(var pdf=Loader.loadPDF(data)) {
            if(pdf.isEncrypted()) return Map.of("warning","加密 PDF 无法读取，请手动填写。");
            var reader=new PDFTextStripper();
            reader.setStartPage(1);reader.setEndPage(1);
            String text=reader.getText(pdf);
            var matcher=DOI.matcher(text);
            String doi=matcher.find()?matcher.group().replaceFirst("[.,;]+$",""):"";
            String title=text.lines().limit(16).map(String::strip).filter(line->line.length()>=6 && line.length()<=300
                && !DOI.matcher(line).find()&&!line.matches("(?i)^(?:https?://|arxiv:|doi:|issn|copyright|©|vol\\.).*"))
                .findFirst().orElse("");
            if(doi.isEmpty()&&title.isEmpty()) return Map.of("warning","首页未识别出文字，扫描件请手动填写。");
            return Map.of("doi",doi,"title",title);
        }
    }
}
