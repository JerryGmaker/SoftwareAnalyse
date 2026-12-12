package cn.edu.group2.academic;

import java.net.*;
import java.text.Normalizer;
import java.time.*;
import java.util.*;
import jakarta.validation.Validator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;
import tools.jackson.databind.*;

@Service
public class OpenAlexClient {
    static final String ENDPOINT="https://api.openalex.org";
    static final String CS_SCOPE="openalex:primary_topic.field.id:17";
    // OpenAlex /fields/17 lists these eleven primary subfields. Keep each cursor's filter stable.
    public enum FieldPartition {
        ALL(CS_SCOPE),
        AI_SOFTWARE("openalex:cs:ai-software:v1","1702","1712"),
        OTHER_CS("openalex:cs:other:v1","1703","1704","1705","1706","1707","1708","1709","1710","1711");
        final String scopeKey;
        final List<String> subfields;
        FieldPartition(String key,String... ids) {scopeKey=key;subfields=List.of(ids);}
        static FieldPartition forTask(Map<String,Object> task) {
            for(var partition:values()) if(partition.scopeKey.equals(task.get("scopeKey"))) return partition;
            return null;
        }
        boolean includes(JsonNode work) {
            if(!"https://openalex.org/fields/17".equals(work.at("/primary_topic/field/id").asText(""))) return false;
            if(this==ALL) return true;
            String id=work.at("/primary_topic/subfield/id").asText("");
            String prefix="https://openalex.org/subfields/";
            return id.startsWith(prefix)&&subfields.contains(id.substring(prefix.length()));
        }
    }
    static final String SELECT="id,doi,title,type,publication_date,publication_date_precision,publication_year,biblio,authorships,is_authors_truncated,primary_location,best_oa_location,open_access,abstract_inverted_index,cited_by_count,referenced_works,referenced_works_count,updated_date,is_retracted,is_pulled,primary_topic,keywords";
    private final OpenAlexTransport transport;private final CrawlStore store;private final ObjectMapper json;private final Validator validator;private final String apiKey;
    OpenAlexClient(OpenAlexTransport transport,CrawlStore store,ObjectMapper json,Validator validator,
        @Value("${app.crawl.openalex-api-key:}") String apiKey) {
        this.transport=transport;this.store=store;this.json=json;this.validator=validator;
        if(apiKey.codePoints().anyMatch(Character::isISOControl)||apiKey.length()>2048||!apiKey.strip().isEmpty()&&!apiKey.strip().matches("[!-~]+"))
            throw new IllegalArgumentException("OpenAlex API key格式无效");
        this.apiKey=apiKey.strip();
    }
    boolean keyConfigured() {return !apiKey.isEmpty();}
    Map<String,String> headers() {
        var headers=new LinkedHashMap<String,String>();headers.put("Accept","application/json");
        headers.put("User-Agent","AcademicPlatform/0.6 (OpenAlex bounded metadata adapter)");
        if(!apiKey.isEmpty()) headers.put("Authorization","Bearer "+apiKey);
        return headers;
    }
    static void validateScope(CrawlStore.Create input) {
        int size=input.pageSize(),pages=input.maxPages();
        if(size<1||size>100||pages<1||pages>100) throw ApiException.bad("OpenAlex每页条数和页预算须为1至100");
        int records=input.maxRecords()==null?size*pages:input.maxRecords();
        String query=CrawlStore.blank(input.query()),mode=CrawlStore.blank(input.mode());
        boolean backfill=mode.equals("BACKFILL");
        if(input.openAlexPartition()!=null&&input.openAlexFieldId()==null) throw ApiException.bad("子领域分组需要指定计算机科学学科");
        if(input.openAlexFieldId()!=null) {
            if(input.openAlexFieldId()!=17||!backfill||!query.isEmpty()) throw ApiException.bad("OpenAlex 学科补采支持计算机科学（17），请使用独立的出版日期窗口");
        } else if(query.isBlank()||query.length()>200||query.codePoints().anyMatch(Character::isISOControl)) throw ApiException.bad("OpenAlex须填写1至200字的单行关键词");
        if(!mode.isEmpty()&&!mode.equals("BOUNDED")&&!backfill||records<1||records>10000||records%size!=0) throw ApiException.bad("OpenAlex支持有界采集和出版日期补采，条数预算须为每页条数的整数倍且不超过10000");
        if(!CrawlStore.blank(input.issn()).isEmpty()||!CrawlStore.blank(input.doi()).isEmpty()||!CrawlStore.blank(input.batchId()).isEmpty()
            ||!backfill&&(!CrawlStore.blank(input.fromDate()).isEmpty()||!CrawlStore.blank(input.untilDate()).isEmpty())||input.directScope()!=null)
            throw ApiException.bad("OpenAlex 补采支持关键词或学科，出版日期窗口仅适用于补采模式");
        if(!validYear(input.fromPublicationYear())||!validYear(input.toPublicationYear())||input.fromPublicationYear()!=null&&input.toPublicationYear()!=null&&input.fromPublicationYear()>input.toPublicationYear()) throw ApiException.bad("OpenAlex出版年范围不合法");
    }
    private static boolean validYear(Integer value) {return value==null||value>=1000&&value<=2200;}
    private static CrawlFailure invalid(String message) {return new CrawlFailure("INVALID_RESPONSE",message,false);}
    private static int page(Map<String,Object> task) {
        String value=CrawlStore.str(task,"nextCursor");
        try {int page=value.equals("*")?1:Integer.parseInt(value);if(page<1||page>100) throw new NumberFormatException();return page;}
        catch(NumberFormatException ex) {throw invalid("OpenAlex页断点须为1至100的整数");}
    }
    URI requestUri(Map<String,Object> task) {
        long size=CrawlStore.num(task,"pageSize"),records=CrawlStore.num(task,"maxRecords"),received=CrawlStore.num(task,"received");
        boolean backfill="BACKFILL".equals(task.get("mode"));
        int page=backfill?0:page(task);
        String query=CrawlStore.str(task,"queryText");
        var partition=FieldPartition.forTask(task);boolean field=partition!=null;
        boolean validScope=field?backfill&&query.isEmpty():!query.isBlank()&&query.length()<=200&&query.codePoints().noneMatch(Character::isISOControl);
        if(!validScope||!backfill&&!CrawlStore.str(task,"mode").equals("BOUNDED")
            ||size<1||size>100||records<1||records>10000||records%size!=0||!backfill&&received!=(page-1L)*size||received>=records||page*size>10000)
            throw invalid("OpenAlex任务范围、固定页大小或已提交断点不一致");
        String filter="type:article|conference-paper";
        if(field) filter+=",primary_topic.field.id:17";
        if(field&&!partition.subfields.isEmpty()) filter+=",primary_topic.subfield.id:"+String.join("|",partition.subfields);
        if(backfill) filter+=",from_publication_date:"+task.get("fromDate")+",to_publication_date:"+task.get("untilDate");
        if(task.get("fromPublicationYear")!=null) filter+=",from_publication_date:"+task.get("fromPublicationYear")+"-01-01";
        if(task.get("toPublicationYear")!=null) filter+=",to_publication_date:"+task.get("toPublicationYear")+"-12-31";
        String search=field?"":"search="+CrossrefClient.encode(query)+"&";
        return URI.create(ENDPOINT+"/works?"+search+"filter="+CrossrefClient.encode(filter)
            +"&sort="+CrossrefClient.encode("publication_date:desc,display_name:asc")+"&select="+CrossrefClient.encode(SELECT)
            +(backfill?"&cursor="+CrossrefClient.encode(CrawlStore.str(task,"nextCursor")):"&page="+page)+"&per_page="+Math.min(size,records-received));
    }
    CrawlPage fetch(CrawlStore.Lease lease) {
        URI uri=requestUri(lease.task());checkRobots(lease);
        var response=request(lease,uri,headers());
        if("BACKFILL".equals(lease.task().get("mode"))) CrossrefClient.checkBackfillCursor(response.status(),response.body(),lease.task());
        requireSuccess(response);
        if(!response.header("Content-Type").toLowerCase(Locale.ROOT).contains("json")) throw new CrawlFailure("NON_JSON","OpenAlex未返回JSON，不能视作空结果",false);
        return parse(lease.task(),uri.toString(),response.body(),response);
    }
    private OpenAlexTransport.Response request(CrawlStore.Lease lease,URI uri,Map<String,String> headers) {
        long wait=store.reserveRequest(lease);
        if(wait>0) try {Thread.sleep(wait);} catch(InterruptedException ex) {Thread.currentThread().interrupt();throw new CrawlFailure("INTERRUPTED","OpenAlex来源间隔等待被中断",true);}
        store.assertActive(lease);return transport.get(uri,headers);
    }
    static void requireSuccess(OpenAlexTransport.Response response) {
        String body=response.body().toLowerCase(Locale.ROOT),type=response.header("Content-Type").toLowerCase(Locale.ROOT);
        boolean html=type.contains("html")||body.stripLeading().startsWith("<");
        if(response.header("cf-mitigated").equalsIgnoreCase("challenge")||html&&(body.contains("captcha")||body.contains("cf-chl-")||body.contains("verify you are human")||body.contains("making sure")&&body.contains("bot")||body.contains("验证码")||body.contains("人机验证")))
            throw new CrawlFailure("ACCESS_CHALLENGE","OpenAlex返回访问挑战，已停止自动请求",false);
        int status=response.status();if(status==200) return;
        if(status==401||status==403||status==412||status>=300&&status<400) throw new CrawlFailure("ACCESS_RESTRICTED","OpenAlex拒绝访问、要求认证或跳转；不会绕过",false);
        throw new CrawlFailure(status==429?"RATE_LIMITED":"HTTP_"+status,status==429?"OpenAlex额度或速率受限，按Retry-After等待，已提交断点保持":"OpenAlex返回HTTP "+status,
            status==429||status==408||status>=500,CrossrefClient.retryAfter(response.header("Retry-After")),false);
    }
    private void checkRobots(CrawlStore.Lease lease) {
        String url=ENDPOINT+"/robots.txt";var cached=store.cached(url);String body;
        if(cached!=null&&CrawlStore.num(cached,"expiresAt")>Db.now()) body=CrawlStore.str(cached,"body");
        else {
            var response=request(lease,URI.create(url),Map.of("Accept","text/plain","User-Agent","AcademicPlatform/0.6"));
            if(response.status()==404||response.status()==410) body="";
            else {
                requireSuccess(response);body=response.body();String start=body.stripLeading();
                if(start.startsWith("<")||start.startsWith("{")||start.startsWith("[")) throw new CrawlFailure("ROBOTS_DENIED","OpenAlex robots返回网页或数据外壳，需人工核查",false);
            }
            store.cache(lease,url,new CrossrefTransport.Response(200,response.headers(),body),Db.now()+86_400_000);
        }
        if(!CrossrefClient.robotsAllows(body,"/works")) throw new CrawlFailure("ROBOTS_DENIED","OpenAlex robots禁止当前API路径",false);
    }
    CrawlPage parse(Map<String,Object> task,String url,String body,OpenAlexTransport.Response response) {
        JsonNode root;
        try {root=json.readTree(body);} catch(RuntimeException ex) {throw invalid("OpenAlex JSON无法解析，未推进断点");}
        if(root==null||!root.path("meta").isObject()||!root.path("results").isArray()) throw invalid("OpenAlex缺少meta/results信封");
        var meta=root.path("meta");var items=root.path("results");long total=integer(meta.path("count"));
        if(meta.path("timed_out").asBoolean(false))
            throw new CrawlFailure("SOURCE_QUERY_TIMED_OUT","OpenAlex 查询超时并返回部分结果，本页未提交",false);
        boolean backfill="BACKFILL".equals(task.get("mode")),finished;
        long size=CrawlStore.num(task,"pageSize");
        if(total<0||integer(meta.path("per_page"))!=size||items.size()>size)
            throw invalid("OpenAlex页码、条数或总量不一致，不能报告完整或推进断点");
        String next;
        if(backfill) {
            var cursor=meta.path("next_cursor");
            if(!cursor.isNull()&&!cursor.isString()) throw invalid("OpenAlex补采响应缺少有效的 next_cursor");
            finished=cursor.isNull();
            next=finished?"":cursor.asText();
            if(!finished&&(items.isEmpty()||next.isBlank()||next.length()>16000||next.equals(task.get("nextCursor"))||next.codePoints().anyMatch(Character::isISOControl)))
                throw invalid("OpenAlex补采游标无法确认页面边界");
            if(finished&&CrawlStore.num(task,"backfillOffset")+CrawlStore.num(task,"received")+items.size()!=total)
                throw new CrawlFailure("BACKFILL_COUNT_MISMATCH","来源末页总量与本窗口已扫描条数不一致，需从窗口起点重新核对",false);
        } else {
            int page=page(task);long offset=(page-1L)*size;
            if(integer(meta.path("page"))!=page||items.size()>0&&offset+items.size()>total||items.size()<size&&offset+items.size()<total)
                throw invalid("OpenAlex页码、条数或总量不一致，不能报告完整或推进断点");
            finished=offset+items.size()>=total;next=Integer.toString(page+1);
        }
        var works=new ArrayList<ImportService.WorkInput>();var exclusions=new ArrayList<Map<String,Object>>();var seen=new HashSet<String>();int index=0;
        var partition=FieldPartition.forTask(task);
        for(var item:items) {
            try {
                if(backfill&&!CrawlStore.inPublicationWindow(task,item.path("publication_date").asText(""))) throw new IllegalArgumentException("BACKFILL_SCOPE_MISMATCH");
                if(partition!=null&&!partition.includes(item))
                    throw new IllegalArgumentException("DIRECT_SCOPE_MISMATCH:OPENALEX_FIELD");
                var work=map(item);
                if(!seen.add(work.sourceKey())) throw new IllegalArgumentException("DUPLICATE_SOURCE_IDENTIFIER");
                if(!validator.validate(work).isEmpty()||json.writeValueAsString(work.details()).length()>16000||item.toString().length()>1_000_000) throw new IllegalArgumentException("INVALID_RECORD_LIMITS");
                ImportService.normalize(work,"OpenAlex");works.add(work);
            } catch(RuntimeException ex) {exclusions.add(Map.of("index",index,"sourceKey",limit(item.path("id").asText(""),300),"reason",limit(Objects.toString(ex.getMessage(),"INVALID_ITEM"),300),"checksum",AuthService.hash(item.toString())));}
            index++;
        }
        return new CrawlPage(url,body,response.status(),response.header("ETag"),response.header("Last-Modified"),items.size(),works,exclusions,next,finished);
    }
    private static long integer(JsonNode node) {
        if(!node.isIntegralNumber()) throw invalid("OpenAlex计数字段不是整数");
        try {return Long.parseLong(node.asText());} catch(NumberFormatException ex) {throw invalid("OpenAlex计数字段超出范围");}
    }
    @SuppressWarnings("unchecked")
    ImportService.WorkInput map(JsonNode item) {
        if(!item.isObject()) throw new IllegalArgumentException("INVALID_WORK_OBJECT");
        String sourceId=item.path("id").asText(""),type=item.path("type").asText("");
        String key=workId(sourceId);
        if(key.isEmpty()) throw new IllegalArgumentException("INVALID_OPENALEX_ID");
        if(!Set.of("article","conference-paper").contains(type)) throw new IllegalArgumentException("UNSUPPORTED_GENRE:"+limit(type,80));
        if(item.path("is_retracted").asBoolean(false)||item.path("is_pulled").asBoolean(false)) throw new IllegalArgumentException("UNSUPPORTED_GENRE:PULLED_WORK");
        String title=clean(item.path("title").asText(""));
        if(title.isBlank()||title.length()>1000) throw new IllegalArgumentException("INVALID_TITLE");
        String front=title.toLowerCase(Locale.ROOT);
        if(front.matches("^(editorial( board)?|front matter|back matter|table of contents|contents|cover|erratum|corrigendum|correction|retraction)(\\s*[:：].*)?$")) throw new IllegalArgumentException("NON_RESEARCH_FRONT_MATTER");
        String doi=ImportService.normalizeDoi(item.path("doi").asText(""));
        if(doi!=null&&doi.length()>300) throw new IllegalArgumentException("INVALID_DOI_LENGTH");
        var details=new LinkedHashMap<String,Object>();
        details.put("parserVersion","openalex-v3-references");details.put("ruleVersion","openalex-bounded-papers-v1");details.put("sourceType",type);
        details.putAll(bibliography(item));
        var keywords = new LinkedHashSet<String>();
        for (var keyword : item.path("keywords")) {
            String name = clean(keyword.path("display_name").asText(""));
            if (!name.isBlank() && name.length() <= 100) keywords.add(name);
            if (keywords.size() == 12) break;
        }
        if (!keywords.isEmpty()) details.put("keywords", List.copyOf(keywords));
        details.put("sourceWorkId",sourceId);details.put("classificationStatus","UNCLASSIFIED");
        details.put("sourceDatePrecision",item.path("publication_date_precision").asText(""));
        details.put("upstreamAuthorsTruncated",item.path("is_authors_truncated").asBoolean(false));
        details.put("sourceIdentityStatus","OpenAlex作者和机构标识仅保留为来源材料，不代表本地人物、机构或账号绑定");
        var source=item.path("primary_location").path("source");
        String venue=limit(clean(source.path("display_name").asText("")),300);
        if(source.path("host_organization").asText("").matches("https://openalex\\.org/P[0-9]+")) details.put("publisher",limit(clean(source.path("host_organization_name").asText("")),300));
        var contributors=new ArrayList<ImportService.Contributor>();int invalidOrcids=0,affiliationsTruncated=0;
        var authorships=item.path("authorships");
        if(!authorships.isMissingNode()&&!authorships.isNull()&&!authorships.isArray()) throw new IllegalArgumentException("INVALID_AUTHORSHIPS");
        for(var authorship:authorships) {
            String name=clean(authorship.path("raw_author_name").asText(""));
            if(name.isBlank()) name=clean(authorship.path("author").path("display_name").asText(""));
            if(name.isBlank()) continue;
            if(name.length()>100) throw new IllegalArgumentException("AUTHOR_NAME_TOO_LONG");
            var affiliations=new ArrayList<String>();
            for(var raw:authorship.path("raw_affiliation_strings")) {
                String value=clean(raw.asText(""));if(value.isBlank()) continue;
                if(affiliations.size()>=20) {affiliationsTruncated++;continue;}
                if(value.length()>2000) affiliationsTruncated++;affiliations.add(limit(value,2000));
            }
            // Only byline-asserted ORCID is copied; profile ORCID and all external IDs remain in rawPayload.
            String orcid=null,rawOrcid=authorship.path("raw_orcid").asText("");
            if(!rawOrcid.isBlank()) try {orcid=ProfileService.normalizeOrcid(rawOrcid);} catch(ApiException ex) {invalidOrcids++;}
            contributors.add(new ImportService.Contributor(null,name,"AUTHOR",null,orcid,affiliations));
        }
        details.put("invalidOrcidCount",invalidOrcids);details.put("affiliationsTruncated",affiliationsTruncated);
        var access=item.path("open_access");String oa="UNKNOWN";
        if(access.path("is_oa").isBoolean()) oa=access.path("is_oa").asBoolean()?"OPEN":"NOT_FOUND";
        details.put("sourceOaStatus",access.path("oa_status").asText(""));
        var paperAccess=new LinkedHashMap<String,Object>();
        String evidence=ENDPOINT+"/works/"+key;
        if(!oa.equals("UNKNOWN")) {
            paperAccess.put("oaSource","OpenAlex");paperAccess.put("oaEvidenceUrl",evidence);
            if(oa.equals("OPEN")) {
                var location=item.path("best_oa_location");
                if(location.path("is_oa").asBoolean(false)) {
                    String landing=safeUrl(location.path("landing_page_url").asText("")),pdf=safeUrl(location.path("pdf_url").asText(""));
                    if(!landing.isBlank()) paperAccess.put("oaLandingPage",landing);
                    if(!pdf.isBlank()) paperAccess.put("oaPdfUrl",pdf);
                }
            }
        }
        var referenceList=item.path("referenced_works");
        if(referenceList.isArray()) {
            var ids=new LinkedHashSet<String>();
            for(var reference:referenceList) {
                String target=workId(reference.asText(""));
                if(!target.isEmpty()&&!key.equals(target)) ids.add(target);
                if(ids.size()==100) break;
            }
            paperAccess.put("references",ids.stream().map(id->Map.of("openAlexId",id)).toList());
            paperAccess.put("referenceTotal",Math.max(referenceList.size(),Math.min(1_000_000,item.path("referenced_works_count").asInt(0))));
            paperAccess.put("referencesSource","OpenAlex");paperAccess.put("referencesEvidenceUrl",evidence);
        }
        if(!paperAccess.isEmpty()) details.put("paperAccess",paperAccess);
        if (!keywords.isEmpty() && json.writeValueAsString(details).length() > 16000) details.remove("keywords");
        Integer cited=null;
        if(!item.path("cited_by_count").isNull()&&!item.path("cited_by_count").isMissingNode()) {
            long value=integer(item.path("cited_by_count"));
            if(value<0||value>Integer.MAX_VALUE) throw new IllegalArgumentException("INVALID_CITATION_COUNT");cited=(int)value;
        }
        return new ImportService.WorkInput("PAPER",title,publicationDate(item),doi,null,null,null,
            abstractText(item.path("abstract_inverted_index")),venue,cited,cited==null?null:"OpenAlex",oa,false,
            key,sourceId,contributors,List.of(),List.of(),details,json.convertValue(item,Map.class),updated(item.path("updated_date").asText("")));
    }
    private static String workId(String url) {
        return url.matches("https://openalex\\.org/W[0-9]{1,30}")?url.substring("https://openalex.org/".length()):"";
    }
    static Map<String,String> bibliography(JsonNode item) {
        var biblio=item.path("biblio");
        var fields=new LinkedHashMap<String,String>();
        fields.put("volume",CrossrefClient.bibliographicValue(biblio.path("volume")));
        fields.put("issue",CrossrefClient.bibliographicValue(biblio.path("issue")));
        String first=CrossrefClient.bibliographicValue(biblio.path("first_page"));
        String last=CrossrefClient.bibliographicValue(biblio.path("last_page"));
        fields.put("lastPage",last);
        if(last.isEmpty()) {
            // OpenAlex also uses first_page alone for electronic article numbers.
            fields.put("pageOrArticleNumber",first);
        } else if(!first.isEmpty()) {
            fields.put("firstPage",first);
            fields.put("pages",first.equals(last)?first:first+"–"+last);
        }
        fields.values().removeIf(String::isEmpty);
        return fields;
    }
    static String publicationDate(JsonNode item) {
        int year=item.path("publication_year").isIntegralNumber()?item.path("publication_year").asInt():0;
        String value=item.path("publication_date").asText(""),precision=item.path("publication_date_precision").asText("");
        if(!value.isBlank()&&Set.of("day","month","year").contains(precision)) {
            try {
                var date=LocalDate.parse(value);
                if(date.getYear()<1000||date.getYear()>2200||year!=0&&year!=date.getYear()) throw new IllegalArgumentException();
                return switch(precision) {case "day"->date.toString();case "month"->YearMonth.from(date).toString();default->Integer.toString(date.getYear());};
            } catch(RuntimeException ex) {throw new IllegalArgumentException("INVALID_PUBLICATION_DATE");}
        }
        return year>=1000&&year<=2200?Integer.toString(year):"";
    }
    @SuppressWarnings("unchecked")
    String abstractText(JsonNode index) {
        if(index.isMissingNode()||index.isNull()) return "";
        if(!index.isObject()) throw new IllegalArgumentException("INVALID_ABSTRACT_INDEX");
        Map<String,Object> input=json.convertValue(index,Map.class);var words=new TreeMap<Integer,String>();int positions=0;
        for(var entry:input.entrySet()) {
            if(!(entry.getValue() instanceof List<?> values)) throw new IllegalArgumentException("INVALID_ABSTRACT_INDEX");
            for(Object value:values) {
                if(!(value instanceof Integer||value instanceof Long)||++positions>32000) throw new IllegalArgumentException("INVALID_ABSTRACT_INDEX");
                long at=((Number)value).longValue();if(at<0||at>Integer.MAX_VALUE) throw new IllegalArgumentException("INVALID_ABSTRACT_INDEX");
                String previous=words.putIfAbsent((int)at,entry.getKey());
                if(previous!=null&&!previous.equals(entry.getKey())) throw new IllegalArgumentException("CONFLICTING_ABSTRACT_POSITION");
            }
        }
        String value=Normalizer.normalize(HtmlUtils.htmlUnescape(String.join(" ",words.values())),Normalizer.Form.NFC).replaceAll("[\\p{Z}\\s]+"," ").strip();
        return limit(value,16000);
    }
    static Long updated(String value) {
        if(value.isBlank()) return null;
        try {
            Instant time;
            try {time=OffsetDateTime.parse(value).toInstant();} catch(java.time.format.DateTimeParseException ex) {time=LocalDateTime.parse(value).toInstant(ZoneOffset.UTC);}
            long millis=time.toEpochMilli();return millis>=0?millis:null;
        } catch(RuntimeException ex) {return null;}
    }
    private static String safeUrl(String value) {
        if(value.isBlank()||value.length()>2000) return "";
        try {GovernanceService.validUrl(value);return value;} catch(ApiException ex) {return "";}
    }
    private static String clean(String value) {
        String plain=HtmlUtils.htmlUnescape(value).replaceAll("(?is)<(script|style)\\b[^>]*>.*?</\\1\\s*>"," ").replaceAll("<[^>]+>"," ");
        return Normalizer.normalize(plain,Normalizer.Form.NFC).replaceAll("[\\p{Z}\\s]+"," ").strip();
    }
    private static String limit(String value,int max) {
        if(value.length()<=max) return value;int end=max;
        if(end>0&&Character.isHighSurrogate(value.charAt(end-1))&&Character.isLowSurrogate(value.charAt(end))) end--;
        return value.substring(0,end);
    }
}
