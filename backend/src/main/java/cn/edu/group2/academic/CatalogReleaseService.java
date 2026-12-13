package cn.edu.group2.academic;

import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.*;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Order(-1)
public class CatalogReleaseService implements ApplicationRunner {
    private final Db db;
    private final long retentionHours,retentionMillis;
    CatalogReleaseService(Db db,@Value("${app.catalog.retention-hours:168}") long hours) {
        this.db=db;
        if(hours<1) throw new IllegalArgumentException("目录保留时间至少1小时");
        try {retentionMillis=Math.multiplyExact(hours,3_600_000L);Math.addExact(Db.now(),retentionMillis);}
        catch(ArithmeticException ex) {throw new IllegalArgumentException("目录保留时间过大",ex);}
        retentionHours=hours;
    }
    private static long number(Map<String,Object> row,String key) {return ((Number)row.get(key)).longValue();}
    private long latest() {return db.count("SELECT revision FROM catalog_release WHERE id=1");}
    private Map<String,Object> state() {
        var row=db.one("SELECT * FROM catalog_retention WHERE id=1");
        if(row.get("legacyProtectedUntil")==null) throw new ApiException(503,"RELEASE_INITIALIZING","目录保留策略正在初始化，请稍后重试");
        return row;
    }
    private static ApiException unavailable() {return new ApiException(410,"RELEASE_UNAVAILABLE","指定目录版本不存在或已过期；筛选条件可保留，请按最新目录重新查询");}
    @Override @Transactional
    public void run(ApplicationArguments arguments) {
        var row=db.one("SELECT * FROM catalog_retention WHERE id=1 FOR UPDATE");
        if(row.get("legacyProtectedUntil")==null) {
            long now=Db.now();
            db.update("UPDATE catalog_retention SET legacy_protection_started_at=?,legacy_protected_until=? WHERE id=1",now,Math.addExact(now,retentionMillis));
        }
    }
    private Long expiry(Map<String,Object> policy,long current,long revision) {
        if(revision==current) return null;
        var rows=db.rows("SELECT expires_at FROM catalog_release_history WHERE revision=?",revision);
        if(!rows.isEmpty()) {
            var value=rows.getFirst().get("expiresAt");
            if(value==null) throw new ApiException(503,"RELEASE_STATE","目录发布登记不完整，请联系管理员核对");
            return ((Number)value).longValue();
        }
        if(revision<=number(policy,"legacyThroughRevision")) return number(policy,"legacyProtectedUntil");
        throw unavailable();
    }
    // One statement observes publication, retention and expiry in the same snapshot.
    // Standalone validation needs no separate transaction; callers inside a catalog
    // transaction continue to use that transaction's repeatable-read snapshot.
    public long resolve(Long requested) {
        var policy=db.one("""
            SELECT r.revision AS current_revision,p.minimum_available_revision,
                   p.legacy_through_revision,p.legacy_protected_until,
                   h.revision AS history_revision,h.expires_at
            FROM catalog_release r JOIN catalog_retention p ON p.id=r.id
            LEFT JOIN catalog_release_history h ON h.revision=?
            WHERE r.id=1
            """,requested==null?-1L:requested);
        if(policy.get("legacyProtectedUntil")==null)
            throw new ApiException(503,"RELEASE_INITIALIZING","目录保留策略正在初始化，请稍后重试");
        long current=number(policy,"currentRevision"),revision=requested==null?current:requested;
        if(revision<0||revision>current||revision<number(policy,"minimumAvailableRevision")) throw unavailable();
        if(revision==current) return current;
        if(policy.get("historyRevision")!=null) {
            if(policy.get("expiresAt")==null)
                throw new ApiException(503,"RELEASE_STATE","目录发布登记不完整，请联系管理员核对");
            if(number(policy,"expiresAt")<=Db.now()) throw unavailable();
        } else if(revision>number(policy,"legacyThroughRevision")||number(policy,"legacyProtectedUntil")<=Db.now()) {
            throw unavailable();
        }
        return revision;
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public void requireAvailable(long revision) {resolve(revision);}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> info(Long requested) {
        long revision=resolve(requested),current=latest();var policy=state();
        var history=db.rows("SELECT published_at FROM catalog_release_history WHERE revision=?",revision);
        var result=new LinkedHashMap<String,Object>();result.put("revision",revision);result.put("currentRevision",current);
        result.put("expiresAt",expiry(policy,current,revision));result.put("publishedAt",history.isEmpty()?null:history.getFirst().get("publishedAt"));
        result.put("legacyBaseline",revision<=number(policy,"legacyThroughRevision"));result.put("retentionHours",retentionHours);return result;
    }
    private long firstAvailable(Map<String,Object> policy,long current,long now) {
        long floor=number(policy,"minimumAvailableRevision");
        long first=db.count("SELECT COALESCE(MIN(revision),?) FROM catalog_release_history WHERE revision>=? AND revision<=? AND (expires_at IS NULL OR expires_at>?)",current,floor,current,now);
        if(floor<=number(policy,"legacyThroughRevision")&&number(policy,"legacyProtectedUntil")>now) first=Math.min(first,floor);
        return Math.max(floor,Math.min(current,first));
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public long firstAvailableRevision() {return firstAvailable(state(),latest(),Db.now());}
    /** Called after metadata, relationships and indexes have succeeded in the publication transaction. */
    @Transactional(propagation=Propagation.MANDATORY)
    public void publish(long next) {
        long current=db.count("SELECT revision FROM catalog_release WHERE id=1 FOR UPDATE");
        if(next!=current+1) throw ApiException.conflict("目录版本已变化，请重试");
        db.one("SELECT id FROM catalog_retention WHERE id=1 FOR UPDATE");var policy=state();
        long now=Db.now(),until=Math.addExact(now,retentionMillis);
        // Configuration reductions cannot make newer releases expire before protected older ones.
        until=Math.max(until,number(policy,"legacyProtectedUntil"));
        until=Math.max(until,db.count("SELECT COALESCE(MAX(expires_at),0) FROM catalog_release_history"));
        var old=db.rows("SELECT revision FROM catalog_release_history WHERE revision=?",current);
        if(old.isEmpty()) {
            if(current>number(policy,"legacyThroughRevision")) throw new ApiException(503,"RELEASE_STATE","当前目录缺少发布登记，未推进公开版本");
            db.update("INSERT INTO catalog_release_history(revision,published_at,superseded_at,expires_at) VALUES(?,NULL,?,?)",current,now,until);
        } else db.update("UPDATE catalog_release_history SET superseded_at=?,expires_at=? WHERE revision=?",now,until,current);
        db.update("INSERT INTO catalog_release_history(revision,published_at,superseded_at,expires_at) VALUES(?,?,NULL,NULL)",next,now);
        if(db.update("UPDATE catalog_release SET revision=? WHERE id=1 AND revision=?",next,current)!=1) throw ApiException.conflict("目录版本已变化，请重试");
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> policy(AuthService.Actor actor) {
        actor.admin();var row=state();var result=new LinkedHashMap<String,Object>(row);
        result.put("currentRevision",latest());result.put("retentionHours",retentionHours);result.put("eligibleBeforeRevision",firstAvailable(row,latest(),Db.now()));
        result.put("notes","当前目录不回收；到期目录返回410。仅回收关闭历史区间的派生索引，规范历史、原始来源及治理材料保留；旧目录访问不续期。");return result;
    }
    @Transactional
    public Map<String,Object> reclaim(AuthService.Actor actor,String reason) {
        actor.admin();if(reason==null||reason.isBlank()||reason.length()>2000) throw ApiException.bad("请填写1至2000字的回收理由");
        long current=db.count("SELECT revision FROM catalog_release WHERE id=1 FOR UPDATE");db.one("SELECT id FROM catalog_retention WHERE id=1 FOR UPDATE");var policy=state();
        long before=number(policy,"minimumAvailableRevision"),now=Db.now(),floor=firstAvailable(policy,current,now);var deleted=new LinkedHashMap<String,Object>();
        // Earlier content can still serve current releases; only closed intervals are disposable.
        for(String table:List.of("search_term","search_document","work_search_value","work_search_projection")) {
            int count=db.update("DELETE FROM "+table+" WHERE EXISTS(SELECT 1 FROM work_revision w WHERE w.id="+table+".work_id AND w.revision="+table+".revision AND w.valid_to IS NOT NULL AND w.valid_to<=?)",floor);
            deleted.put(table,count);
        }
        db.update("UPDATE catalog_retention SET minimum_available_revision=?,last_reclaimed_at=? WHERE id=1",floor,now);
        db.update("INSERT INTO audit_event(id,actor_id,object_id,action,before_state,after_state,reason,created_at) VALUES(?,?,?,'CATALOG_DERIVED_RECLAIM',?,?,?,?)",Db.id(),actor.id(),"catalog",Long.toString(before),Long.toString(floor),reason.strip(),now);
        return Map.of("minimumAvailableRevision",floor,"previousMinimumAvailableRevision",before,"currentRevision",current,"deleted",deleted,"reclaimedAt",now);
    }
}
