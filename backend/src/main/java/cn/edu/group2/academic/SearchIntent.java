package cn.edu.group2.academic;

import java.util.*;
import java.util.regex.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.util.LinkedMultiValueMap;
import tools.jackson.databind.ObjectMapper;

/** Parse only. No search, private data or model-generated database expression here. */
@RestController
@RequestMapping("/api/works/intent")
class SearchIntent {
    private final CatalogService catalog;
    private final SearchAgent agent;
    private final ObjectMapper json;
    private static final Pattern YEAR=Pattern.compile("(?<!\\d)([12]\\d{3})(?!\\d)\\s*年?(?:\\s*(?:至|到|[-–—~～]|to|through|and)\\s*([12]\\d{3})(?!\\d)\\s*年?)?",Pattern.CASE_INSENSITIVE);
    private static final Pattern CODE=Pattern.compile("(?:最好|希望|需要|要求|附带|提供|并且|必须|包含|带有|附|有|的|能|可|with|preferably|include|including|\\s)*(?:开源代码|代码开源|开源实现|open[ -]source code)",Pattern.CASE_INSENSITIVE);
    private static final Pattern IDENTIFIER=Pattern.compile("(?i)^(?:https?://\\S+|(?:doi:\\s*)?10\\.\\d{4,9}/\\S+|[a-f\\d-]{32,36}|[A-Z]{1,5}[-_]?\\d{5,})$");
    private static final Map<String,Pattern> TYPES=Map.of(
        "PAPER",Pattern.compile("(?i)论文|文献|\\b(?:papers?|articles?|publications?)\\b"),
        "PATENT",Pattern.compile("(?i)(?:授权)?专利|\\bpatents?\\b"),
        "PROJECT",Pattern.compile("(?i)(?:科研)?项目|\\bprojects?\\b"),
        "AWARD",Pattern.compile("(?i)获奖成果|奖项|\\bawards?\\b"));
    private static final Pattern FILLER=Pattern.compile("(?i)^(?:(?:请问|请|帮我|给我|查询|查找|搜索|检索|寻找|列出|关于|发表于|相关|查|找|的|在|从|有|\\b(?:find|search|show|me|please|the|for|on|from|between|about|in|published)\\b)|[\\s,，。:：?？])+|(?:(?:关于|相关|发表于|的|\\b(?:in|from|between|published)\\b)|[\\s,，。:：?？])+$");
    record Input(String q,Boolean allowModel) {}
    record Plan(Map<String,Object> filters,List<String> alternatives,List<String> warnings,String mode) {}

    SearchIntent(CatalogService catalog,SearchAgent agent,ObjectMapper json) {
        this.catalog=catalog; this.agent=agent; this.json=json;
    }

    @GetMapping Object config() {return Map.of("modelAvailable",agent.intentConfigured());}

    @PostMapping Plan parse(@RequestBody Input input) {
        String text=Objects.toString(input.q(),"").strip();
        if(text.isBlank()||text.length()>500||text.codePoints().anyMatch(Character::isISOControl))
            throw ApiException.bad("请输入 1 至 500 字的单行检索问题");
        if(identifier(text)) return validate(Map.of("q",text),List.of(),List.of(),"rules");
        var warnings=new ArrayList<String>();
        if(CODE.matcher(text).find()) warnings.add("开源代码暂无可靠筛选依据，已保留全文获取设置。");
        var filters=new LinkedHashMap<String,Object>();
        var dates=YEAR.matcher(text);
        if(dates.find()) {
            int from=Integer.parseInt(dates.group(1));
            int to=dates.group(2)==null?from:Integer.parseInt(dates.group(2));
            if(from<1000||to>2200||to<from||dates.find())
                return new Plan(Map.of(),List.of(),List.of("年份范围冲突或不明确，请核对原问题后重试。"),"fallback");
            filters.put("from",from);filters.put("to",to);
        }
        String query=CODE.matcher(YEAR.matcher(text).replaceAll(" ")).replaceAll(" ");
        for(var type:TYPES.entrySet()) {
            if(!type.getValue().matcher(query).find()) continue;
            if(filters.containsKey("type")) return new Plan(Map.of(),List.of(),List.of("检测到多个成果类型，请自行选择。"),"fallback");
            filters.put("type",type.getKey());
            query=type.getValue().matcher(query).replaceAll(" ");
        }
        query=FILLER.matcher(query.strip().replaceFirst("[.!]+$","")).replaceAll("").strip().replaceAll("\\s+"," ");
        filters.put("q",query);
        boolean modelRequest=Boolean.TRUE.equals(input.allowModel()) && agent.intentConfigured();
        if(modelRequest) {
            try {
                var object=json.readValue(agent.propose(text),Map.class);
                if(!Set.of("filters","alternatives").containsAll(object.keySet())||!(object.get("filters") instanceof Map<?,?> map)
                    ||!Set.of("q","type","from","to").containsAll(map.keySet())||!(map.get("q") instanceof String q)||q.isBlank())
                    throw new IllegalArgumentException();
                var model=new LinkedHashMap<String,Object>();
                model.put("q",q.strip());
                for(String key:List.of("from","to","type")) {
                    Object value=map.get(key);
                    if(map.containsKey(key)) {
                        if(key.equals("type")?!(value instanceof String):!(value instanceof Integer)) throw new IllegalArgumentException();
                        if((filters.containsKey(key)||!key.equals("type"))&&!value.equals(filters.get(key))) throw new IllegalArgumentException();
                        model.put(key,value);
                    } else if(filters.containsKey(key)) model.put(key,filters.get(key));
                }
                Object raw=object.containsKey("alternatives")?object.get("alternatives"):List.of();
                if(!(raw instanceof List<?> variants) || variants.stream().anyMatch(v->!(v instanceof String))) throw new IllegalArgumentException();
                return validate(model,variants.stream().map(String.class::cast).toList(),warnings,"model");
            } catch(RuntimeException badModel) {
                warnings.add("模型不可用或返回了无效条件，已改用本地规则，未自动重试。");
            }
        }
        try {
            if(filters.size()==1 && query.isEmpty()) filters.put("q",text);
            return validate(filters,SearchExpansion.glossaryVariants(query),warnings,
                modelRequest?"fallback":"rules");
        } catch(ApiException error) {
            return new Plan(Map.of(),List.of(),List.of("未能提取有效条件，请缩短检索问题。"),"fallback");
        }
    }

    private Plan validate(Map<String,Object> filters,List<String> variants,List<String> warnings,String mode) {
        var params=new LinkedMultiValueMap<String,String>();
        filters.forEach((key,value)->params.set(key,String.valueOf(value)));
        variants.forEach(term->params.add("variant",term));
        catalog.requestQuery(params); // Same allowlist and bounds as GET /works, no search.
        return new Plan(Map.copyOf(filters),variants,List.copyOf(warnings),mode);
    }
    static boolean identifier(String text) {
        return IDENTIFIER.matcher(text).matches() || !FederatedPaperSearch.requestedArxivId(text).isEmpty();
    }
}
