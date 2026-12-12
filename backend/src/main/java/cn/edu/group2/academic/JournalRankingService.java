package cn.edu.group2.academic;

import java.util.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Use only explicitly published, licensed lists. A journal can have different tiers by subject. */
@Service
public class JournalRankingService {
    private final Db db;
    private final CatalogReleaseService releases;
    private final ImportService audit;

    JournalRankingService(Db db,CatalogReleaseService releases,ImportService audit) {
        this.db=db;
        this.releases=releases;
        this.audit=audit;
    }

    public record Entry(@NotBlank @Size(max=300) String venue,@NotBlank @Size(max=150) String subject,
                        @NotBlank @Size(max=2) String tier) {}
    public record Edition(@NotNull @Min(0) Long baseRevision,@NotNull @Min(1900) @Max(2200) Integer editionYear,
                          @NotBlank @Size(max=200) String sourceName,@NotBlank @Size(max=2048) String sourceUrl,
                          boolean publishAuthorized,Boolean withdraw,@NotNull @Size(max=50000) List<@NotNull @Valid Entry> entries) {}

    static void checkTier(String scheme,String tier) {
        if(!("JCR".equals(scheme)&&tier.matches("Q[1-4]")||"CAS".equals(scheme)&&tier.matches("[1-4]")))
            throw ApiException.bad("JCR 分区须为 Q1 到 Q4，中科院分区须为 1 到 4");
    }

    @Transactional(timeout=60)
    public Object replace(String scheme,Edition edition,AuthService.Actor actor) {
        actor.admin();
        if(!Set.of("JCR","CAS").contains(scheme)) throw ApiException.bad("仅支持 JCR 或 CAS 期刊分区");
        if(!edition.publishAuthorized()) throw ApiException.bad("请先确认该名录已获准公开展示");
        if(edition.entries().isEmpty()!=Boolean.TRUE.equals(edition.withdraw()))
            throw ApiException.bad("名录不能为空。仅在明确撤下名录时同时提交 withdraw=true 和空数组");
        GovernanceService.validUrl(edition.sourceUrl());
        var venues=new HashSet<List<String>>();
        var rows=new ArrayList<Object[]>();
        long next=edition.baseRevision()+1;
        for(var entry:edition.entries()) {
            checkTier(scheme,entry.tier());
            String venue=AdvancedSearchIndex.key(entry.venue());
            if(venue.isBlank()||venue.length()>300) throw ApiException.bad("期刊规范名须为 1 至 300 字");
            if(!venues.add(List.of(venue,AdvancedSearchIndex.key(entry.subject()))))
                throw ApiException.bad("同一期刊的同一学科存在重复记录，请先核对分区");
            rows.add(new Object[]{next,venue,entry.subject().strip(),entry.tier()});
        }
        long current=db.count("SELECT revision FROM catalog_release WHERE id=1 FOR UPDATE");
        if(current!=edition.baseRevision()) throw ApiException.conflict("目录已变更，请重新核对版本再发布期刊分区");
        db.update("""
            INSERT INTO journal_ranking_release(revision,scheme,edition_year,source_name,source_url,created_by,created_at)
            VALUES(?,?,?,?,?,?,?)
            """,next,scheme,edition.editionYear(),edition.sourceName().strip(),edition.sourceUrl(),actor.id(),Db.now());
        if(!rows.isEmpty()) db.jdbc.batchUpdate("INSERT INTO journal_ranking_entry(revision,venue_key,subject,tier) VALUES(?,?,?,?)",rows);
        audit.audit(actor.id(),"journal-rankings-"+scheme,"JOURNAL_RANKING_PUBLISHED",Long.toString(current),Long.toString(next),
            "确认可公开展示 "+edition.editionYear()+" 年 "+edition.sourceName()+"，共 "+rows.size()+" 条");
        releases.publish(next);
        return Map.of("scheme",scheme,"revision",next,"entries",rows.size());
    }

    private static final String CURRENT_EDITION="""
        FROM journal_ranking_release r JOIN journal_ranking_entry e ON e.revision=r.revision
        WHERE r.revision=(SELECT MAX(h.revision) FROM journal_ranking_release h WHERE h.scheme=r.scheme AND h.revision<=?)
        """;

    List<Map<String,Object>> options(long revision) {
        return db.rows("SELECT DISTINCT r.scheme,r.edition_year,e.tier "+CURRENT_EDITION+" ORDER BY r.scheme,e.tier",revision);
    }

    List<Map<String,Object>> forVenue(String venue,long revision) {
        if(venue.isBlank()) return List.of();
        return db.rows("SELECT r.scheme,r.edition_year,r.source_name,r.source_url,e.tier,e.subject "+CURRENT_EDITION+
            " AND e.venue_key=? ORDER BY r.scheme,e.subject",revision,AdvancedSearchIndex.key(venue));
    }

    static void appendFilter(StringBuilder sql,List<Object> args,String scheme,String tier,long revision) {
        if(tier.isEmpty()) return;
        sql.append("""
             AND w.type='PAPER' AND (w.id,w.revision) IN (
                SELECT v.work_id,v.revision FROM work_search_value v
                JOIN journal_ranking_entry e ON e.venue_key=v.value_key
                WHERE v.field_name='venue' AND e.tier=? AND e.revision=(
                    SELECT MAX(r.revision) FROM journal_ranking_release r WHERE r.scheme=? AND r.revision<=?
                )
             )
            """);
        Collections.addAll(args,tier,scheme,revision);
    }
}
