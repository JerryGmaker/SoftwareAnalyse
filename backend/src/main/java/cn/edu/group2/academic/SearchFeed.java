package cn.edu.group2.academic;

import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.util.LinkedMultiValueMap;

/** Recommendations and preferences are scoped to the authenticated user and the selected dataset. */
@RestController
@RequestMapping("/api/me/search-feed")
class SearchFeed {
    private final Db db;
    private final CatalogService catalog;
    private final AuthService auth;
    SearchFeed(Db db,CatalogService catalog,AuthService auth) {
        this.db=db; this.catalog=catalog; this.auth=auth;
    }
    record Preference(boolean enabled,String interest,List<String> muted) {}
    private static boolean demo(String dataset) {
        if(!Set.of("real","demo").contains(dataset)) throw ApiException.bad("数据目录无效");
        return dataset.equals("demo");
    }

    @PutMapping
    @Transactional
    public Object save(HttpServletRequest request,@RequestParam String dataset,@RequestBody Preference input) {
        String user=auth.require(request).id();
        boolean simulated=demo(dataset);
        String interest=Objects.toString(input.interest(),"").strip();
        if(interest.length()>100 || interest.codePoints().anyMatch(Character::isISOControl)) throw ApiException.bad("兴趣主题须为 100 字以内的单行文本");
        SearchTerms.query(interest);
        var muted=input.muted()==null?List.<String>of():input.muted();
        if(muted.size()>16 || muted.stream().anyMatch(text->text==null||text.length()>110||text.isBlank()||text.codePoints().anyMatch(Character::isISOControl)))
            throw ApiException.bad("最多保留 16 个减少推荐的主题，可重置偏好后重试");
        db.one("SELECT id FROM app_user WHERE id=? FOR UPDATE",user);
        db.update("DELETE FROM search_preference WHERE user_id=? AND simulated=?",user,simulated);
        db.update("INSERT INTO search_preference(user_id,simulated,enabled,interest,muted) VALUES(?,?,?,?,?)",
            user,simulated,input.enabled(),interest,String.join("\n",new LinkedHashSet<>(muted)));
        return Map.of("updated",true);
    }

    @DeleteMapping
    @Transactional
    public Object clear(HttpServletRequest request,@RequestParam String dataset) {
        db.update("DELETE FROM search_preference WHERE user_id=? AND simulated=?",auth.require(request).id(),demo(dataset));
        return Map.of("updated",true);
    }

    @GetMapping
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Object feed(HttpServletRequest request,@RequestParam String dataset,@RequestParam(required=false) Long revision) {
        String user=auth.require(request).id();
        boolean simulated=demo(dataset);
        var settings=db.rows("SELECT enabled,interest,muted FROM search_preference WHERE user_id=? AND simulated=?",user,simulated);
        var pref=settings.isEmpty()?new Preference(false,"",List.of()):new Preference(Boolean.TRUE.equals(settings.getFirst().get("enabled")),
            settings.getFirst().get("interest").toString(),settings.getFirst().get("muted").toString().lines().toList());
        var scope=catalog.query("","PAPER","","","",null,null,dataset,"year",0,6,revision).withoutRetracted(true);
        var selected=new LinkedHashMap<String,Map<String,Object>>();
        if(pref.enabled()) {
            if(!pref.interest().isBlank()&&!pref.muted().contains(pref.interest()))
                collect(selected,scope,user,"q",pref.interest(),"兴趣词 · "+pref.interest());
            var filter=catalog.filter(scope);
            var args=new ArrayList<>(filter.args());args.add(user);
            var topics=db.rows("""
                SELECT f.field_name,COUNT(*) AS n FROM work_revision w
                JOIN work_field_revision f ON f.work_id=w.id AND f.revision=w.revision
                JOIN library_favorite fav ON fav.work_id=w.id
                WHERE %s AND fav.user_id=? GROUP BY f.field_name ORDER BY n DESC,f.field_name LIMIT 6
                """.formatted(filter.sql()),args.toArray());
            for(var topic:topics) {
                String field=topic.get("fieldName").toString();
                if(!pref.muted().contains(field)) collect(selected,scope,user,"field",field,"收藏论文的领域 · "+field);
                if(selected.size()>=6) break;
            }
        }
        if(selected.isEmpty()) collect(selected,scope,user,null,null,"最新发表");
        return Map.of("preferences",pref,"revision",scope.revision(),"items",selected.values());
    }

    private void collect(Map<String,Map<String,Object>> result,CatalogService.Query scope,String user,String key,String term,String reason) {
        var params=new LinkedMultiValueMap<String,String>();
        params.set("dataset",scope.dataset()); params.set("type","PAPER"); params.set("excludeRetracted","true");
        params.set("revision",String.valueOf(scope.revision()));
        if(key!=null) params.set(key,term);
        var filter=catalog.filter(catalog.requestQuery(params));
        var args=new ArrayList<>(filter.args());
        String exclude="";
        if(key!=null) {
            exclude=" AND NOT EXISTS (SELECT 1 FROM library_favorite f WHERE f.work_id=w.id AND f.user_id=?)";
            args.add(user);
        }
        for(var row:db.rows("SELECT w.id,w.title,w.year FROM work_revision w WHERE "+filter.sql()+exclude+
            " ORDER BY w.year DESC NULLS LAST,w.date_value DESC NULLS LAST,w.id LIMIT 6",args.toArray())) {
            if(result.size()>=6) break;
            row.put("reason",reason);row.put("topic",term);
            result.putIfAbsent(row.get("id").toString(),row);
        }
    }
}
