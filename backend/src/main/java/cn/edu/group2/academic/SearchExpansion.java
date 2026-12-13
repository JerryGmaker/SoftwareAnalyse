package cn.edu.group2.academic;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

final class SearchExpansion {
    static final String VERSION="zh-en-v2";
    static final int MAX_ALTERNATIVES=4;
    static final int MAX_VARIANT_LENGTH=160;
    private static final Pattern SEPARATORS=Pattern.compile("[\\s\\p{Pd}]+");
    private static final List<List<String>> CONCEPTS=List.of(
        List.of("odor detection","odour detection","气味检测","异味检测"),
        List.of("code smell detection","代码异味检测","代码坏味道检测","代码臭味检测"),
        List.of("machine learning","机器学习"),
        List.of("deep learning","深度学习"),
        List.of("large language model","大语言模型"),
        List.of("neural network","神经网络"),
        List.of("computer vision","计算机视觉")
    );
    private static final Map<String,List<String>> GLOSSARY=new HashMap<>();
    private static final Pattern PHRASE;

    static {
        for(var concept:CONCEPTS) for(var alias:concept) GLOSSARY.put(alias,concept);
        PHRASE=Pattern.compile(GLOSSARY.keySet().stream()
            .sorted(Comparator.comparingInt(String::length).reversed().thenComparing(Comparator.naturalOrder()))
            .map(alias->alias.charAt(0)<'a'||alias.charAt(0)>'z' ? Pattern.quote(alias)
                : "(?<![\\p{IsLatin}\\p{N}])"+Pattern.quote(alias)+"(?![\\p{IsLatin}\\p{N}])")
            .collect(Collectors.joining("|")));
    }

    private SearchExpansion() {}

    record Alternative(String query,List<String> terms) {}

    static List<Alternative> alternatives(String query,List<String> original,List<String> additional) {
        if(original.isEmpty()) return List.of();
        var candidates=new ArrayList<>(additional);
        candidates.addAll(questionTerms(query));
        candidates.addAll(glossaryRewrites(query));
        return selectAlternatives(original,candidates,false);
    }

    private static List<String> glossaryRewrites(String query) {
        String normalized=normalize(query);
        var matcher=PHRASE.matcher(normalized);
        if(!matcher.find()) return List.of();

        // Keep a bounded set of rewrites and carry non-glossary terms into every one.
        List<String> rewrites=List.of("");
        int end=0;
        do {
            String alias=matcher.group();
            String prefix=normalized.substring(end,matcher.start());
            var next=new ArrayList<String>();
            for(String rewrite:rewrites) {
                for(String replacement:GLOSSARY.get(alias)) {
                    next.add(rewrite+prefix+" "+replacement+" ");
                }
            }
            rewrites=next.stream().distinct().limit(MAX_ALTERNATIVES+1).toList();
            end=matcher.end();
        } while(matcher.find());

        String suffix=normalized.substring(end);
        return rewrites.stream().map(rewrite->SEPARATORS.matcher(rewrite+suffix).replaceAll(" ").strip()).toList();
    }

    static List<Alternative> selectAlternatives(List<String> original,List<String> candidates) {
        return selectAlternatives(original,candidates,true);
    }

    private static List<Alternative> selectAlternatives(List<String> original,List<String> candidates,boolean external) {
        var seen=new HashSet<Set<String>>();
        seen.add(Set.copyOf(original));
        var result=new ArrayList<Alternative>();
        for(String candidate:candidates) {
            String variant=candidate.strip();
            if(external&&!validVariant(variant)) continue;
            var terms=SearchTerms.queryTerms(variant);
            if(!terms.isEmpty()&&terms.size()<=SearchTerms.MAX_QUERY_TERMS&&seen.add(Set.copyOf(terms))) {
                result.add(new Alternative(variant,terms));
                if(result.size()==MAX_ALTERNATIVES) break;
            }
        }
        return List.copyOf(result);
    }

    static boolean validVariant(String text) {
        return !text.isBlank()&&text.length()<=MAX_VARIANT_LENGTH&&text.codePoints().noneMatch(Character::isISOControl);
    }

    static List<String> disambiguationSuggestions(String query) {
        return switch(normalize(query)) {
            case "smell detection","异味检测" -> List.of("气味检测","代码异味检测");
            default -> List.of();
        };
    }

    private static String normalize(String query) {
        return SEPARATORS.matcher(Normalizer.normalize(query,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)).replaceAll(" ").strip();
    }
    // These related terms are offered for manual selection in federated search.
    private static final Pattern WORD=Pattern.compile("[a-z][a-z0-9+#-]+",Pattern.CASE_INSENSITIVE);
    private static final Set<String> QUESTION_WORDS=Set.of("how","what","why","which","when","can","could","does","should","would","improve","compare","effects","methods");
    // The first two entries are the Chinese and English equivalents. Later entries are related suggestions.
    private static final List<List<String>> TERMS=List.of(
        List.of("人工智能","artificial intelligence","AI"),
        List.of("机器学习","machine learning","ML"),
        List.of("深度学习","deep learning"),
        List.of("神经网络","neural network","neural networks"),
        List.of("计算机视觉","computer vision"),
        List.of("自然语言处理","natural language processing","NLP"),
        List.of("检索增强生成","retrieval augmented generation","RAG"),
        List.of("知识图谱","knowledge graph"),
        List.of("图神经网络","graph neural network","GNN"),
        List.of("数据挖掘","data mining"),
        List.of("人机交互","human computer interaction","HCI"),
        List.of("分布式系统","distributed systems"),
        List.of("云计算","cloud computing"),
        List.of("信息安全","information security"),
        List.of("数据库","database","database systems"),
        List.of("查询优化","query optimization"),
        List.of("变异测试","mutation testing","mutation analysis"),
        List.of("回归测试","regression testing","regression test selection"),
        List.of("单元测试","unit testing","unit test generation"),
        List.of("软件测试","software testing","test automation"),
        List.of("测试用例生成","test case generation","automated test generation"),
        List.of("故障定位","fault localization","bug localization"),
        List.of("程序修复","program repair","automated program repair"),
        List.of("软件缺陷预测","software defect prediction","bug prediction"),
        List.of("软件演化","software evolution","software maintenance"),
        List.of("代码审查","code review","modern code review"),
        List.of("软件架构","software architecture","software design"),
        List.of("微服务","microservices","microservice architecture"),
        List.of("软件工程","software engineering","software development"),
        List.of("大语言模型","large language models","large language model","LLM"),
        List.of("程序分析","program analysis","static analysis"),
        List.of("持续集成","continuous integration","CI/CD"));

    private static final Pattern QUESTION=Pattern.compile("^(?:请问|如何|怎样|怎么|为什么|有哪些|能否|是否|what\\b|why\\b|which\\b|how\\b|can\\b)|[?？]$");
    private static final Pattern FILLER=Pattern.compile(
        "请问|如何|怎样|怎么|为什么|有哪些|能否|是否|使用|利用|通过|基于|评估|评价|提高|提升|改善|应用于|进行|之间|关系|什么|方法|[在和与的用对中吗把去]" +
        "|\\b(?:how|what|why|which|can|could|does|do|is|are|we|i|a|an|the|to|in|on|and|with|for|use|using|evaluate|improve)\\b|[?？,，。]");
    private static final Map<String,List<String>> EQUIVALENTS=new HashMap<>();
    static List<List<String>> concepts() {return TERMS;}
    private static final Pattern TERM_PAIR;
    static {
        // Only the first two entries are equivalent. Related suggestions must remain opt-in.
        for(var group:TERMS) for(String term:group.subList(0,2)) EQUIVALENTS.put(term,group);
        TERM_PAIR=Pattern.compile(EQUIVALENTS.keySet().stream().sorted(Comparator.comparingInt(String::length).reversed())
            .map(term->term.charAt(0)>'z'?Pattern.quote(term):"(?<![a-z0-9])"+Pattern.quote(term)+"(?![a-z0-9])")
            .collect(Collectors.joining("|")));
    }

    /** Keep names and technical qualifiers from a question, replacing recognized concepts as a group. */
    static List<String> questionTerms(String query) {
        String text=normalize(query);
        if(!QUESTION.matcher(text).find()) return List.of();
        var matcher=TERM_PAIR.matcher(text);
        if(!matcher.find()) return List.of();
        var zh=new StringJoiner(" ");
        var en=new StringJoiner(" ");
        int start=0;
        do {
            String prefix=FILLER.matcher(text.substring(start,matcher.start())).replaceAll(" ");
            var pair=EQUIVALENTS.get(matcher.group());
            zh.add(prefix).add(pair.get(0));
            en.add(prefix).add(pair.get(1));
            start=matcher.end();
        } while(matcher.find());
        String tail=FILLER.matcher(text.substring(start)).replaceAll(" ");
        return List.of(normalize(en.add(tail).toString()),normalize(zh.add(tail).toString()));
    }

    static List<String> glossaryVariants(String input) {
        if(!validVariant(input)) return List.of();
        String normalized=normalize(input);
        return TERMS.stream().filter(group->group.stream().anyMatch(term->normalize(term).equals(normalized)))
            .findFirst().map(group->selectAlternatives(SearchTerms.query(input),group.subList(0,2)).stream().map(Alternative::query).toList())
            .orElse(List.of());
    }

    static List<String> suggest(String input) {
        String text=AdvancedSearchIndex.key(input);
        var result=new LinkedHashSet<String>();
        for(var group:TERMS) {
            if(group.stream().map(AdvancedSearchIndex::key).noneMatch(term->contains(text,term))) continue;
            for(String alternate:group) if(!contains(text,AdvancedSearchIndex.key(alternate))) result.add(alternate);
        }
        return result.stream().limit(12).toList();
    }

    static List<String> externalTerms(String input,List<String> selected) {
        var result=new LinkedHashSet<String>();
        for(String term:selected) if(WORD.matcher(term).find()) result.add(term);
        var words=WORD.matcher(input.toLowerCase(Locale.ROOT));
        while(words.find()&&result.size()<8) {
            String term=words.group();
            if(SearchTerms.isHotspot(term)&&!QUESTION_WORDS.contains(term)) result.add(term);
        }
        if(result.isEmpty()) result.add(input);
        return result.stream().limit(8).toList();
    }

    private static boolean contains(String text,String term) {
        if(term.codePoints().anyMatch(c->Character.UnicodeScript.of(c)==Character.UnicodeScript.HAN)) return text.contains(term);
        return Pattern.compile("(?<![a-z0-9])"+Pattern.quote(term)+"(?![a-z0-9])").matcher(text).find();
    }
}
