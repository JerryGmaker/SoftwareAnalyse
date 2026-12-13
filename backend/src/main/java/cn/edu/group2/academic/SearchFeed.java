package cn.edu.group2.academic;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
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
    @ModelAttribute void privateResponse(HttpServletResponse response) {
        response.setHeader("Cache-Control","private, no-store");
    }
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
        return recommendations(auth.require(request).id(),dataset,revision);
    }

    Map<String,Object> recommendations(String user,String dataset,Long revision) {
        var settings=db.rows("SELECT enabled,interest,muted FROM search_preference WHERE user_id=? AND simulated=?",user,demo(dataset));
        var pref=settings.isEmpty()?new Preference(false,"",List.of()):new Preference(Boolean.TRUE.equals(settings.getFirst().get("enabled")),
            settings.getFirst().get("interest").toString(),settings.getFirst().get("muted").toString().lines().toList());
        var scope=catalog.query("","PAPER","","","",null,null,dataset,"year",0,6,revision).withoutRetracted(true);
        var selected=new LinkedHashMap<String,Map<String,Object>>();
        if(pref.enabled()) {
            var interests=new LinkedHashMap<String,Map<String,Object>>();
            var favorites=new LinkedHashMap<String,Map<String,Object>>();
            if(!pref.interest().isBlank()&&!pref.muted().contains(pref.interest()))
                collect(interests,scope,user,"q",pref.interest(),"兴趣词 · "+pref.interest());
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
                if(!pref.muted().contains(field)) collect(favorites,scope,user,"field",field,"收藏论文的领域 · "+field);
                if(favorites.size()>=6) break;
            }
            // Give each signal a turn, even when an interest alone would fill the rail.
            var streams=List.of(interests.values().iterator(),followed(scope,user,pref,true).iterator(),
                followed(scope,user,pref,false).iterator(),favorites.values().iterator());
            while(selected.size()<6 && streams.stream().anyMatch(Iterator::hasNext)) {
                for(var stream:streams) {
                    if(!stream.hasNext() || selected.size()==6) continue;
                    var row=stream.next();
                    selected.putIfAbsent(row.get("id").toString(),row);
                }
            }
        }
        if(selected.isEmpty()) collect(selected,scope,user,null,null,"最新发表");
        return Map.of("preferences",pref,"revision",scope.revision(),"items",selected.values());
    }

    private List<Map<String,Object>> followed(CatalogService.Query scope,String user,Preference pref,boolean scholars) {
        var args=new ArrayList<Object>();
        String source;
        if(scholars) {
            var ids=new LinkedHashSet<String>();
            for(var row:db.rows("""
                SELECT query_string FROM desk_subscription WHERE user_id=? AND mode='LATEST' AND paused=FALSE
                ORDER BY created_at DESC,id LIMIT 100
                """,user)) {
                // Only pure scholar follows. Dropping filters from a saved search would broaden its scope.
                String query=row.get("queryString").toString();
                if(!query.matches("(?:dataset=(?:demo|real)&)?scholar=[^&]+")) continue;
                if(!query.startsWith("dataset="+scope.dataset()+"&") &&
                    !(scope.dataset().equals("real") && query.startsWith("scholar="))) continue;
                String id=URLDecoder.decode(query.substring(query.lastIndexOf('=')+1),StandardCharsets.UTF_8);
                if(!pref.muted().contains("学者 "+id)) ids.add(id);
            }
            if(ids.isEmpty()) return List.of();
            source="""
                SELECT w.id,w.title,w.year,c.name AS label,c.scholar_id AS signal_id FROM work_revision w
                JOIN contributor_revision c ON c.work_id=w.id AND c.revision=w.revision
                WHERE c.role='AUTHOR' AND c.scholar_id IN (%s)
                """.formatted(String.join(",",Collections.nCopies(ids.size(),"?")));
            args.addAll(ids);
        } else {
            source="""
                SELECT w.id,w.title,w.year,l.title AS label,l.id AS signal_id FROM work_revision w
                JOIN reading_list_item i ON i.work_id=w.id
                JOIN reading_list l ON l.id=i.list_id
                JOIN reading_list_follow f ON f.list_id=l.id
                WHERE f.user_id=? AND l.dataset=? AND l.visibility='PUBLIC'
                """;
            args.add(user);args.add(scope.dataset());
            for(String topic:pref.muted()) if(topic.startsWith("专题 ")) {
                source+=" AND l.id<>?";
                args.add(topic.substring(3));
            }
        }
        var filter=catalog.filter(scope);
        args.addAll(filter.args());args.add(user);
        var rows=db.rows(source+" AND "+filter.sql()+"""
             AND NOT EXISTS (SELECT 1 FROM library_favorite fav WHERE fav.user_id=? AND fav.work_id=w.id)
             ORDER BY w.year DESC NULLS LAST,w.date_value DESC NULLS LAST,w.id,signal_id LIMIT 24
            """,args.toArray());
        for(var row:rows) {
            String kind=scholars?"学者":"专题";
            row.put("reason","关注"+kind+" · "+row.remove("label"));
            row.put("topic",kind+" "+row.remove("signalId"));
        }
        return rows;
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
