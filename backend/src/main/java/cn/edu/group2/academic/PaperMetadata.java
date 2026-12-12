package cn.edu.group2.academic;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

final class PaperMetadata {
    record Affiliation(String key,String name,String url) {}
    record Metadata(String field,String fieldSource,List<String> themes,List<Affiliation> affiliations) {}

    private static final Pattern OPEN_ALEX_INSTITUTION=Pattern.compile("https://openalex\\.org/(I[0-9]{1,30})");
    private static final Pattern ROR=Pattern.compile("https://ror\\.org/(0[0-9a-hj-km-np-tv-z]{6}[0-9]{2})");
    private static final Pattern SEPARATORS=Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern HAN=Pattern.compile("\\p{IsHan}");
    private static final Map<String,List<String>> THEMES=ResearchTopics.keys().stream().collect(
        java.util.stream.Collectors.toUnmodifiableMap(key->key,key->ResearchTopics.titlePhrases(key).stream().map(PaperMetadata::words).toList()));

    private PaperMetadata() {}

    static Map<String,Object> citationFields(JsonNode details) {
        var fields = new LinkedHashMap<String,Object>();
        for (String key : List.of("volume","issue","pages","pageOrArticleNumber","articleNumber","firstPage","lastPage","sourceType"))
            if (details.hasNonNull(key) && details.get(key).isValueNode()) fields.put(key, details.get(key));
        return fields;
    }

    static Metadata classify(String title,String abstractText,String venue,String source,JsonNode raw) {
        var topic=raw.path("primary_topic");
        String field=null,fieldSource=null;
        if(source.equals("OpenAlex")&&topic.at("/field/id").asText("").matches("https://openalex\\.org/fields/[0-9]{1,8}")) {
            field=boundedName(topic.at("/field/display_name").asText(""),100);
            if(field.isEmpty()&&"https://openalex.org/fields/17".equals(topic.at("/field/id").asText(""))) field="Computer Science";
            if(!field.isEmpty()) fieldSource="OPENALEX";
        }
        String titleWords=words(title),abstractWords=words(abstractText);
        String topicWords=source.equals("OpenAlex")?words(topic.path("display_name").asText("")):"";
        var themes=new ArrayList<String>();
        for(var entry:THEMES.entrySet()) {
            var phrases=entry.getValue();
            if(phrases.stream().anyMatch(phrase->contains(titleWords,phrase)||contains(topicWords,phrase))
                || phrases.stream().filter(phrase->contains(abstractWords,phrase)).limit(2).count()>=2) themes.add(entry.getKey());
        }
        if(fieldSource==null&&(!themes.isEmpty()||titleWords.contains(" software engineering ")
            ||titleWords.contains("软件工程")||" ieee transactions on software engineering ".equals(words(venue)))) {
            field="Computer Science";fieldSource="TEXT_RULE";
        }
        if(fieldSource==null) field=null;
        var affiliations=new LinkedHashMap<String,Affiliation>();
        if(source.equals("Crossref")) {
            for(var author:raw.path("author")) for(var institution:author.path("affiliation")) {
                for(var identifier:institution.path("id")) {
                    if(!"ROR".equalsIgnoreCase(identifier.path("id-type").asText(""))) continue;
                    var ror=ROR.matcher(identifier.path("id").asText(""));
                    if(!ror.matches()) continue;
                    String key="ror:"+ror.group(1);
                    String name=boundedName(institution.path("name").asText(""),200);
                    affiliations.putIfAbsent(key,new Affiliation(key,name.isEmpty()?ror.group(1):name,ror.group()));
                }
            }
        }
        if(source.equals("OpenAlex")) {
            for(var author:raw.path("authorships")) for(var institution:author.path("institutions")) {
                var id=OPEN_ALEX_INSTITUTION.matcher(institution.path("id").asText(""));
                var ror=ROR.matcher(institution.path("ror").asText(""));
                String name=boundedName(institution.path("display_name").asText(""),200);
                boolean hasRor=ror.matches();
                if(name.isEmpty()||!hasRor&&!id.matches()) continue;
                String key=hasRor?"ror:"+ror.group(1):"openalex:"+id.group(1);
                affiliations.putIfAbsent(key,new Affiliation(key,name,hasRor?ror.group():id.group()));
            }
        }
        return new Metadata(field,fieldSource,themes.stream().sorted().toList(),List.copyOf(affiliations.values()));
    }

    private static boolean contains(String text,String phrase) {
        return text.contains(phrase)||(HAN.matcher(phrase).find()&&text.contains(phrase.strip()));
    }

    private static String words(String value) {
        return " "+SEPARATORS.matcher(Normalizer.normalize(Objects.toString(value,""),Normalizer.Form.NFKC)
            .toLowerCase(Locale.ROOT)).replaceAll(" ").strip()+" ";
    }

    private static String boundedName(String value,int limit) {
        String name=value.strip().replaceAll("\\p{Cntrl}"," ").replaceAll("\\s+"," ");
        return name.length()<=limit?name:"";
    }
}
