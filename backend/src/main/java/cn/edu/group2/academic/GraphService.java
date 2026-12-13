package cn.edu.group2.academic;

import java.time.Duration;
import java.util.*;
import com.github.benmanes.caffeine.cache.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.util.*;

@Service
public class GraphService {
    private final Db db;private final CatalogService catalog;private final InstitutionDirectoryService institutions;
    private record Snapshot(List<Map<String,Object>> nodes,List<Map<String,Object>> edges,Map<String,Object> metrics) {}
    private record Pair(String source,String target) {
        static Pair of(String a,String b) {return a.compareTo(b)<0?new Pair(a,b):new Pair(b,a);}
    }
    private final Cache<CatalogService.Query,Snapshot> graphs=Caffeine.newBuilder().maximumSize(16).expireAfterAccess(Duration.ofMinutes(5)).build();
    GraphService(Db db,CatalogService catalog,InstitutionDirectoryService institutions) {this.db=db;this.catalog=catalog;this.institutions=institutions;}
    private CatalogService.Query scope(CatalogService.Query q) {
        return new CatalogService.Query(q.q(),q.type(),q.scholar(),q.institution(),q.field(),q.from(),q.to(),q.dataset(),"relevance",0,20,q.revision(),q.excludeRetracted(),q.criteria());
    }
    private CatalogService.Filter paperFilter(CatalogService.Query q) {var f=catalog.filter(q);return new CatalogService.Filter(f.sql()+" AND w.type='PAPER'",f.args());}
    private String visible(String alias,long revision) {
        return "EXISTS(SELECT 1 FROM scholar gs WHERE gs.id="+alias+".scholar_id AND gs.simulated=w.simulated AND NOT EXISTS(SELECT 1 FROM scholar_directory_state sc WHERE sc.scholar_id=gs.id AND sc.created_revision>"+revision+"))";
    }
    private Snapshot snapshot(CatalogService.Query q) {
        var f=paperFilter(q);var args=f.args().toArray();
        var nodes=db.rows("SELECT DISTINCT s.id,s.name,s.institution_id FROM work_revision w JOIN contributor_revision c ON c.work_id=w.id AND c.revision=w.revision JOIN scholar s ON s.id=c.scholar_id WHERE "+f.sql()+" AND "+visible("c",q.revision())+" ORDER BY s.id LIMIT 2001",args);
        if(nodes.size()>2000) throw new ApiException(422,"GRAPH_LIMIT","当前范围超过2,000节点，未完成共著图计算，请缩小范围");
        var edges=db.rows("SELECT a.scholar_id AS source,b.scholar_id AS target,COUNT(DISTINCT w.id) AS weight FROM work_revision w JOIN contributor_revision a ON a.work_id=w.id AND a.revision=w.revision JOIN contributor_revision b ON b.work_id=w.id AND b.revision=w.revision AND a.scholar_id<b.scholar_id WHERE "+f.sql()+" AND "+visible("a",q.revision())+" AND "+visible("b",q.revision())+" GROUP BY a.scholar_id,b.scholar_id ORDER BY a.scholar_id,b.scholar_id LIMIT 10001",args);
        if(edges.size()>10000) throw new ApiException(422,"GRAPH_LIMIT","当前范围超过10,000条边，未完成共著图计算，请缩小范围");
        var profiles=new HashMap<String,Map<String,Object>>();for(var node:nodes) decorate(node,q.revision(),profiles);
        // Keep the current profile for older clients. Network grouping uses only the
        // contributor's actual affiliations on the selected edition of each paper.
        var signature=new TreeMap<String,Map<String,String>>();
        for(String source:List.of("c.institution_id","a.institution_id")) {
            String join=source.startsWith("c.")?"":" JOIN contributor_affiliation_revision a ON "+
                "a.work_id=c.work_id AND a.revision=c.revision AND a.position=c.position ";
            var rows=db.rows("SELECT DISTINCT c.scholar_id,"+source+" AS unit_id FROM work_revision w "+
                "JOIN contributor_revision c ON c.work_id=w.id AND c.revision=w.revision "+join+
                " WHERE "+f.sql()+" AND c.scholar_id IS NOT NULL AND "+source+" IS NOT NULL",args);
            for(var row:rows) {
                String id=row.get("unitId").toString();
                try {
                    var profile=profiles.computeIfAbsent(id,key->institutions.profile(key,q.revision()));
                    String canonical=profile.get("canonicalId").toString();
                    var current=profiles.computeIfAbsent(canonical,key->institutions.profile(key,q.revision()));
                    signature.computeIfAbsent(row.get("scholarId").toString(),k->new TreeMap<>())
                        .put(canonical,current.get("name").toString());
                } catch(ApiException ex) {
                    // An absent historical registration must not substitute the person's current employer.
                    if(ex.status!=404) throw ex;
                }
            }
        }
        for(var node:nodes) node.put("signatureInstitutions",signature.getOrDefault(node.get("id").toString(),Map.of()));
        var connected=new HashSet<String>();for(var edge:edges) {connected.add(edge.get("source").toString());connected.add(edge.get("target").toString());}
        long total=db.count("SELECT COUNT(*) FROM work_revision w WHERE "+f.sql(),args);
        var contributions=db.one("SELECT COUNT(*) AS contributions,COALESCE(SUM(CASE WHEN "+visible("c",q.revision())+" THEN 0 ELSE 1 END),0) AS unidentified_contributions FROM work_revision w JOIN contributor_revision c ON c.work_id=w.id AND c.revision=w.revision WHERE "+f.sql(),args);
        long noIdentified=db.count("SELECT COUNT(*) FROM work_revision w WHERE "+f.sql()+" AND NOT EXISTS(SELECT 1 FROM contributor_revision c WHERE c.work_id=w.id AND c.revision=w.revision AND "+visible("c",q.revision())+")",args);
        var metrics=new LinkedHashMap<String,Object>(contributions);metrics.put("totalPapers",total);metrics.put("papersWithoutIdentifiedAuthors",noIdentified);metrics.put("nodes",nodes.size());metrics.put("edges",edges.size());metrics.put("isolatedNodes",nodes.stream().filter(n->!connected.contains(n.get("id").toString())).count());
        return new Snapshot(nodes,edges,metrics);
    }
    private Snapshot graph(CatalogService.Query q) {return graphs.get(scope(q),this::snapshot);}
    private Snapshot graph(CatalogService.Query q,int minimum) {
        if(minimum<1) throw ApiException.bad("合作次数至少为 1");
        var all=graph(q);
        if(minimum==1) return all;
        var edges=all.edges.stream().filter(edge->((Number)edge.get("weight")).longValue()>=minimum).toList();
        var linked=new HashSet<Object>();
        for(var edge:edges) {linked.add(edge.get("source"));linked.add(edge.get("target"));}
        var metrics=new LinkedHashMap<>(all.metrics);
        metrics.put("edges",edges.size());metrics.put("isolatedNodes",all.nodes.size()-linked.size());metrics.put("minWeight",minimum);
        return new Snapshot(all.nodes,edges,metrics);
    }
    private void decorate(Map<String,Object> node,long revision,Map<String,Map<String,Object>> profiles) {
        String raw=Objects.toString(node.get("institutionId"),"");if(raw.isBlank()) return;
        String canonical=institutions.canonical(raw,revision);node.put("rawInstitutionId",raw);node.put("institutionId",canonical);node.put("canonicalInstitutionId",canonical);
        try {var profile=profiles.computeIfAbsent(canonical,id->institutions.profile(id,revision));node.put("institutionName",profile.get("name"));node.put("institutionState",profile.get("state"));}
        catch(ApiException ex) {if(ex.status!=404) throw ex;node.put("institutionName","该目录版本尚未登记此机构");node.put("institutionState","UNAVAILABLE");}
    }
    private void endpoint(String id,CatalogService.Query q) {
        if(id==null||id.isBlank()||id.length()>80||id.codePoints().anyMatch(Character::isISOControl)) throw ApiException.bad("起止点须为1至80字的独立学者ID");
        if(db.count("SELECT COUNT(*) FROM scholar s WHERE s.id=? AND s.simulated=? AND NOT EXISTS(SELECT 1 FROM scholar_directory_state sc WHERE sc.scholar_id=s.id AND sc.created_revision>?)",id,q.dataset().equals("demo"),q.revision())!=1) throw ApiException.notFound();
    }
    private Map<String,Object> context(CatalogService.Query q,Snapshot snapshot) {
        var result=new LinkedHashMap<String,Object>();result.put("revision",q.revision());result.put("dataset",q.dataset());result.put("filters",q);result.put("limited",false);result.put("displayTruncated",false);result.put("graphComplete",true);result.put("metrics",snapshot.metrics());
        result.put("notes","仅按所选数据集、目录版本和完整筛选范围内的论文共同署名计算。引用、同机构及非论文不成边；未知人物不猜测关联。孤点为当前范围论文中可识别但无共著边的人物，署名缺失另列；计算完成不代表现实合作资料完整。");return result;
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Object network(CatalogService.Query q) {
        return network(q,1);
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Object network(CatalogService.Query q,int minimum) {
        catalog.requireAvailable(q);
        var snapshot=graph(q,minimum);var result=context(q,snapshot);result.put("nodes",snapshot.nodes());result.put("edges",snapshot.edges());return result;
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Object path(String start,String end,CatalogService.Query q) {
        return path(start,end,q,1);
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Object path(String start,String end,CatalogService.Query q,int minimum) {
        catalog.requireAvailable(q);
        endpoint(start,q);endpoint(end,q);var snapshot=graph(q,minimum);var adjacency=new TreeMap<String,SortedSet<String>>();var weights=new HashMap<Pair,Map<String,Object>>();
        for(var node:snapshot.nodes()) adjacency.put(node.get("id").toString(),new TreeSet<>());
        for(var edge:snapshot.edges()) {String a=edge.get("source").toString(),b=edge.get("target").toString();adjacency.get(a).add(b);adjacency.get(b).add(a);weights.put(Pair.of(a,b),edge);}
        var parent=new HashMap<String,String>();var depth=new HashMap<String,Integer>();var ways=new HashMap<String,Integer>();var queue=new ArrayDeque<String>();
        parent.put(start,null);depth.put(start,0);ways.put(start,1);queue.add(start);
        while(!queue.isEmpty()) {
            String current=queue.remove();if(depth.containsKey(end)&&depth.get(current)>=depth.get(end)) break;
            for(String next:adjacency.getOrDefault(current,Collections.emptySortedSet())) {
                int distance=depth.get(current)+1;
                if(!depth.containsKey(next)) {depth.put(next,distance);parent.put(next,current);ways.put(next,ways.get(current));queue.add(next);}
                else if(depth.get(next)==distance) ways.put(next,Math.min(2,ways.get(next)+ways.get(current)));
            }
        }
        var result=context(q,snapshot);result.put("startInGraph",adjacency.containsKey(start));result.put("endInGraph",adjacency.containsKey(end));result.put("found",parent.containsKey(end));result.put("multipleShortestPaths",ways.getOrDefault(end,0)>1);
        if(!parent.containsKey(end)) {result.put("nodes",List.of());result.put("edges",List.of());result.put("message","当前范围未找到共著路径；不表示现实全网不连通");return result;}
        var ids=new ArrayList<String>();for(String at=end;at!=null;at=parent.get(at)) ids.add(at);Collections.reverse(ids);
        var known=new HashMap<String,Map<String,Object>>();for(var node:snapshot.nodes()) known.put(node.get("id").toString(),node);
        var nodes=new ArrayList<Map<String,Object>>();for(String id:ids) {var node=known.get(id);if(node==null) {node=db.one("SELECT id,name,institution_id FROM scholar WHERE id=?",id);decorate(node,q.revision(),new HashMap<>());}nodes.add(node);}
        int previewLimit=Math.min(20,Math.max(1,2000/Math.max(1,ids.size()-1)));var preview=pathEvidence(ids,q,previewLimit);var pathEdges=new ArrayList<Map<String,Object>>();
        for(int i=0;i<ids.size()-1;i++) {
            String a=ids.get(i),b=ids.get(i+1);var key=Pair.of(a,b);long weight=((Number)weights.get(key).get("weight")).longValue();var papers=preview.getOrDefault(key,List.of());var edge=new LinkedHashMap<String,Object>();edge.put("source",a);edge.put("target",b);edge.put("weight",weight);edge.put("evidence",papers);edge.put("evidenceTruncated",weight>papers.size());pathEdges.add(edge);
        }
        result.put("evidencePreviewLimit",previewLimit);
        result.put("nodes",nodes);result.put("edges",pathEdges);result.put("hops",pathEdges.size());
        result.put("message",start.equals(end)?"相同独立人物，零边路径；不代表有共同论文":ways.get(end)>1?"存在多个等长最短路径；按独立学者ID稳定选择一条，边权不改变最少跳数":"已在当前完整可用共著图计算最少边数路径；每条边可继续分页查看全部同版证据");return result;
    }
    private Map<Pair,List<Map<String,Object>>> pathEvidence(List<String> ids,CatalogService.Query q,int limit) {
        var grouped=new HashMap<Pair,List<Map<String,Object>>>();var f=paperFilter(q);
        // Bound response previews and batch the SQL even for a legal path approaching 2,000 nodes.
        for(int from=0;from<ids.size()-1;from+=100) {
            var values=new ArrayList<String>();var args=new ArrayList<Object>();
            for(int at=from;at<Math.min(from+100,ids.size()-1);at++) {var pair=Pair.of(ids.get(at),ids.get(at+1));values.add("(CAST(? AS VARCHAR(80)),CAST(? AS VARCHAR(80)))");args.add(pair.source());args.add(pair.target());}
            args.addAll(f.args());args.add(limit);
            String sql="WITH path_pairs(source,target) AS (VALUES "+String.join(",",values)+"), papers AS (SELECT DISTINCT p.source,p.target,w.id,w.type,w.title,w.year,w.date_value,w.revision AS content_revision FROM path_pairs p JOIN contributor_revision a ON a.scholar_id=p.source JOIN contributor_revision b ON b.work_id=a.work_id AND b.revision=a.revision AND b.scholar_id=p.target JOIN work_revision w ON w.id=a.work_id AND w.revision=a.revision WHERE "+f.sql()+"), ranked AS (SELECT p.*,ROW_NUMBER() OVER(PARTITION BY p.source,p.target ORDER BY p.year DESC NULLS LAST,p.id) AS evidence_rank FROM papers p) SELECT source,target,id,type,title,year,date_value,content_revision FROM ranked WHERE evidence_rank<=? ORDER BY source,target,evidence_rank";
            for(var row:db.rows(sql,args.toArray())) {var pair=Pair.of(row.remove("source").toString(),row.remove("target").toString());grouped.computeIfAbsent(pair,key->new ArrayList<>()).add(row);}
        }
        return grouped;
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> evidence(String source,String target,CatalogService.Query q) {
        catalog.requireAvailable(q);
        if(q.page()<0||q.size()<1||q.size()>100) throw ApiException.bad("证据分页须为非负页码，每页1至100条");
        endpoint(source,q);endpoint(target,q);if(source.equals(target)) throw ApiException.bad("共著边须选择两个不同独立人物");
        var f=paperFilter(q);var args=new ArrayList<Object>(f.args());args.add(source);args.add(target);
        String filter=f.sql()+" AND EXISTS(SELECT 1 FROM contributor_revision a WHERE a.work_id=w.id AND a.revision=w.revision AND a.scholar_id=?) AND EXISTS(SELECT 1 FROM contributor_revision b WHERE b.work_id=w.id AND b.revision=w.revision AND b.scholar_id=?)";
        long total=db.count("SELECT COUNT(*) FROM work_revision w WHERE "+filter,args.toArray());args.add(q.size());args.add((long)q.page()*q.size());
        var items=db.rows("SELECT w.id,w.type,w.title,w.year,w.date_value,w.revision AS content_revision FROM work_revision w WHERE "+filter+" ORDER BY w.year DESC NULLS LAST,w.id LIMIT ? OFFSET ?",args.toArray());
        return Map.of("source",source,"target",target,"items",items,"total",total,"page",q.page(),"size",q.size(),"revision",q.revision(),"dataset",q.dataset(),"filters",q,"orderDescription","共同论文按年份降序，未知置后，并列按独立成果ID；题录和筛选固定在所选目录版本");
    }
}

@RestController
class GraphController {
    private final GraphService graph;private final CatalogService catalog;
    GraphController(GraphService graph,CatalogService catalog) {this.graph=graph;this.catalog=catalog;}
    @GetMapping("/api/graph") Object network(@RequestParam MultiValueMap<String,String> parameters) {
        var criteria=new LinkedMultiValueMap<>(parameters);criteria.remove("minWeight");
        return graph.network(catalog.requestQuery(criteria),SearchCriteria.integer(parameters,"minWeight",1));
    }
    @GetMapping("/api/graph/path") Object path(@RequestParam MultiValueMap<String,String> parameters) {
        String start=SearchCriteria.scalar(parameters,"start",""),end=SearchCriteria.scalar(parameters,"end","");var criteria=new LinkedMultiValueMap<>(parameters);criteria.remove("start");criteria.remove("end");criteria.remove("minWeight");return graph.path(start,end,catalog.requestQuery(criteria),SearchCriteria.integer(parameters,"minWeight",1));
    }
    @GetMapping("/api/graph/evidence") Object evidence(@RequestParam MultiValueMap<String,String> parameters) {
        String source=SearchCriteria.scalar(parameters,"source",""),target=SearchCriteria.scalar(parameters,"target","");int page=SearchCriteria.integer(parameters,"page",0);if(page<0) throw ApiException.bad("证据页码不能为负数");var criteria=new LinkedMultiValueMap<>(parameters);criteria.remove("source");criteria.remove("target");criteria.remove("minWeight");criteria.set("page","0");var q=catalog.requestQuery(criteria);
        var data=graph.evidence(source,target,new CatalogService.Query(q.q(),q.type(),q.scholar(),q.institution(),q.field(),q.from(),q.to(),q.dataset(),q.sort(),page,q.size(),q.revision(),q.excludeRetracted(),q.criteria()));
        if(parameters.containsKey("minWeight")) {
            int minimum=SearchCriteria.integer(parameters,"minWeight",1);
            if(minimum<1) throw ApiException.bad("合作次数至少为 1");
            if(((Number)data.get("total")).longValue()<minimum) throw ApiException.notFound();
        }
        return data;
    }
}
