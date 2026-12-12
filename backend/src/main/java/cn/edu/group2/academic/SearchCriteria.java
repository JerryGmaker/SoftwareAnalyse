package cn.edu.group2.academic;

import java.util.*;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.util.MultiValueMap;

public record SearchCriteria(List<String> types,List<String> scholars,List<String> institutions,List<String> fields,
    List<String> venues,List<String> publishers,List<String> oa,boolean includeDescendants,String institutionScope,Map<String,List<String>> attributes,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) String topic,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) String booleanQuery,
    @JsonInclude(JsonInclude.Include.NON_NULL) Boolean openFulltext,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) String ccfTier,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> variants,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) String author,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) String sourceInstitution,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) String jcr,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) String cas) {
    static final Map<String,String> PERSON_FIELDS=Map.of("patentInventor","PATENT","projectLead","PROJECT");
    static final Set<String> BASE_PARAMETERS=Set.of("q","type","scholar","institution","field","venue","publisher","oa","includeDescendants","institutionScope","from","to","dataset","sort","page","size","revision","excludeRetracted","topic","booleanQuery","openFulltext","ccfTier","variant","author","sourceInstitution","jcr","cas");
    public SearchCriteria {
        types=values(types,12);scholars=values(scholars,80);institutions=values(institutions,80);fields=values(fields,100);
        venues=values(venues,300);publishers=values(publishers,200);oa=values(oa,20);
        topic=Objects.toString(topic,"");
        booleanQuery=Objects.toString(booleanQuery,"").strip();
        if(!booleanQuery.isEmpty()) BooleanSearch.parse(booleanQuery);
        openFulltext=Boolean.TRUE.equals(openFulltext)?Boolean.TRUE:null;
        ccfTier=Objects.toString(ccfTier,"").strip();
        author=Objects.toString(author,"").strip();
        sourceInstitution=Objects.toString(sourceInstitution,"").strip();
        jcr=Objects.toString(jcr,"").strip();
        cas=Objects.toString(cas,"").strip();
        if(!jcr.isEmpty()) JournalRankingService.checkTier("JCR",jcr);
        if(!cas.isEmpty()) JournalRankingService.checkTier("CAS",cas);
        if(author.length()>200||sourceInstitution.length()>300) throw ApiException.bad("作者姓名最多 200 字，来源机构最多 300 字");
        if((!author.isEmpty()||!sourceInstitution.isEmpty()||!jcr.isEmpty()||!cas.isEmpty())&&!types.isEmpty()&&!types.contains("PAPER"))
            throw ApiException.bad("作者姓名、来源机构和期刊分区仅适用于论文");
        if(!ccfTier.isEmpty()&&CcfSoftwareJournals.venues(ccfTier).isEmpty()) throw ApiException.bad("CCF 分类须为 A、B 或 C");
        variants=variants==null?List.of():variants;
        if(variants.size()>SearchExpansion.MAX_ALTERNATIVES||variants.stream().anyMatch(value->value==null||!SearchExpansion.validVariant(value)))
            throw ApiException.bad("扩展检索最多 4 组，每组须为 160 字以内的单行关键词");
        for(String variant:variants) SearchTerms.query(variant);
        variants=List.copyOf(variants);
        if(!ResearchTopics.titlePhrases(topic).isEmpty()&&!types.isEmpty()&&!types.equals(List.of("PAPER")))
            throw ApiException.bad("研究主题仅用于论文检索");
        if(!Set.of("same_contribution","any_contribution").contains(institutionScope)) throw ApiException.bad("机构范围须为指定人物同一署名或成果任一署名");
        if(!Set.of("PAPER","PATENT","PROJECT","AWARD").containsAll(types)||!Set.of("OPEN","UNKNOWN","NOT_FOUND").containsAll(oa)) throw ApiException.bad("成果类型或开放状态不受支持");
        var normalized=new TreeMap<String,List<String>>();
        for(var entry:attributes.entrySet()) {
            String expected=PERSON_FIELDS.getOrDefault(entry.getKey(),AdvancedSearchIndex.FIELD_TYPES.get(entry.getKey()));
            if(expected==null||entry.getKey().equals("publisher")) throw ApiException.bad("不支持的类型专属字段："+entry.getKey());
            var terms=values(entry.getValue(),500);if(terms.isEmpty()) continue;
            if(types.size()!=1||!types.getFirst().equals(expected)) throw ApiException.bad("字段 "+entry.getKey()+" 仅适用于明确选择的 "+expected+"，请移除不兼容条件");
            normalized.put(entry.getKey(),terms);
        }
        attributes=Collections.unmodifiableMap(normalized);
        if((!publishers.isEmpty()||!oa.isEmpty()||openFulltext!=null||!ccfTier.isEmpty())&&!types.isEmpty()&&!types.contains("PAPER")) throw ApiException.bad("出版商、开放获取和 CCF 条件仅适用于论文");
    }
    private static List<String> values(List<String> values,int maxLength) {
        if(values==null) return List.of();if(values.size()>100) throw ApiException.bad("同维度最多20个不同筛选值");
        var set=new TreeSet<String>();for(String value:values) {
            if(value==null) throw ApiException.bad("筛选值不能为null");String text=value.strip();if(text.isEmpty()) continue;
            if(text.length()>maxLength) throw ApiException.bad("筛选值超长");set.add(text);
        }
        if(set.size()>20) throw ApiException.bad("同维度最多20个不同筛选值");return List.copyOf(set);
    }
    static SearchCriteria legacy(String type,String scholar,String institution,String field) {return new SearchCriteria(List.of(type),List.of(scholar),List.of(institution),List.of(field),List.of(),List.of(),List.of(),true,"same_contribution",Map.of(),"","",false,"",List.of(),"","","","");}
    static SearchCriteria from(MultiValueMap<String,String> parameters) {
        var attributes=new TreeMap<String,List<String>>();
        for(String key:parameters.keySet()) {
            if(BASE_PARAMETERS.contains(key)) continue;
            if(!PERSON_FIELDS.containsKey(key)&&!AdvancedSearchIndex.FIELD_TYPES.containsKey(key)) throw ApiException.bad("不支持的检索字段："+key);
            attributes.put(key,parameters.get(key));
        }
        return new SearchCriteria(parameters.get("type"),parameters.get("scholar"),parameters.get("institution"),parameters.get("field"),
            parameters.get("venue"),parameters.get("publisher"),parameters.get("oa"),bool(parameters,"includeDescendants",true),
            scalar(parameters,"institutionScope","same_contribution"),attributes,scalar(parameters,"topic",""),
            scalar(parameters,"booleanQuery",""),bool(parameters,"openFulltext",false),scalar(parameters,"ccfTier",""),parameters.get("variant"),
            scalar(parameters,"author",""),scalar(parameters,"sourceInstitution",""),scalar(parameters,"jcr",""),scalar(parameters,"cas",""));
    }
    static String scalar(MultiValueMap<String,String> parameters,String key,String fallback) {
        var values=parameters.get(key);if(values==null||values.isEmpty()) return fallback;if(values.size()!=1) throw ApiException.bad("参数 "+key+" 不能重复");return values.getFirst();
    }
    static boolean bool(MultiValueMap<String,String> parameters,String key,boolean fallback) {
        String value=scalar(parameters,key,Boolean.toString(fallback));if(!Set.of("true","false").contains(value)) throw ApiException.bad("参数 "+key+" 须为true或false");return Boolean.parseBoolean(value);
    }
    static Integer integer(MultiValueMap<String,String> parameters,String key,Integer fallback) {
        String value=scalar(parameters,key,"");if(value.isBlank()) return fallback;
        try {return Integer.valueOf(value);}catch(NumberFormatException ex) {throw ApiException.bad("参数 "+key+" 须为整数");}
    }
    static Long revision(MultiValueMap<String,String> parameters) {
        String value=scalar(parameters,"revision","");if(value.isBlank()) return null;
        try {return Long.valueOf(value);}catch(NumberFormatException ex) {throw ApiException.bad("目录版本须为整数");}
    }
}
