package cn.edu.group2.academic;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/research")
class PlatformMonitor {
    private final AuthService auth;
    private final Db db;
    private final PlatformMeasurements samples;
    private final OpenAlexQuotaService quota;
    private final ObjectProvider<MeterRegistry> meters;
    private final boolean enabled;

    PlatformMonitor(AuthService auth,Db db,PlatformMeasurements samples,OpenAlexQuotaService quota,
                    ObjectProvider<MeterRegistry> meters,@Value("${app.monitor.enabled:true}") boolean enabled) {
        this.auth=auth;this.db=db;this.samples=samples;this.quota=quota;this.meters=meters;this.enabled=enabled;
    }

    @GetMapping("/monitor")
    Object monitor(HttpServletRequest request,HttpServletResponse response) {
        auth.require(request).admin();
        response.setHeader("Cache-Control","private, no-store");
        if(!enabled) throw ApiException.notFound();
        return snapshot();
    }

    Map<String,Object> snapshot() {
        long now=Db.now();
        long since=now-30L*86400000;
        var result=new LinkedHashMap<String,Object>();
        result.put("checkedAt",now);
        result.put("startedAt",samples.since());
        result.put("measurements",samples.snapshot());
        // Restrict output to aggregate HTTP status counts. URI and exception tags remain internal.
        var meter=meters.getIfAvailable();
        if(meter!=null) {
            long total=0,server=0,client=0;
            for(var timer:meter.find("http.server.requests").timers()) {
                String status=timer.getId().getTag("status");
                if(status==null) continue;
                long count=timer.count();
                total+=count;
                if(status.startsWith("5")) server+=count;
                if(status.startsWith("4")) client+=count;
            }
            result.put("http",Map.of("count",total,"server",server,"client",client));
        }
        result.put("quota",quota.projectSnapshot());
        result.put("queues",List.of(
            db.one("""
                SELECT 'CRAWL' AS queue, COUNT(*) AS waiting,MIN(created_at) AS oldest
                FROM crawl_task WHERE state IN ('PENDING','RETRYING') AND runnable=TRUE AND next_run_at<=?
                """,now),
            db.one("SELECT 'STATISTICS' AS queue, COUNT(*) AS waiting,MIN(created_at) AS oldest FROM statistics_task WHERE state='PENDING'"),
            db.one("SELECT 'RESEARCH' AS queue, COUNT(*) AS waiting,MIN(updated_at) AS oldest FROM research_record WHERE state='PENDING'"),
            db.one("SELECT 'CLAIM' AS queue, COUNT(*) AS waiting,MIN(updated_at) AS oldest FROM claim WHERE state='PENDING_REVIEW'"),
            db.one("SELECT 'MODERATION' AS queue, COUNT(*) AS waiting,MIN(filed_at) AS oldest FROM moderation_case WHERE state IN ('OPEN','APPEAL')"),
            db.one("SELECT 'STUDY' AS queue, COUNT(*) AS waiting,MIN(updated_at) AS oldest FROM study_project WHERE state='QUEUED'"),
            db.one("SELECT 'STUDY_FAILED' AS queue, COUNT(*) AS waiting,MIN(updated_at) AS oldest FROM study_project WHERE state='FAILED'"),
            db.one("SELECT 'FEEDBACK' AS queue, COUNT(*) AS waiting,MIN(created_at) AS oldest FROM public_feedback WHERE state IN ('PENDING','UNDER_REVIEW')")
        ));
        result.put("deadLinks",db.one("""
            SELECT COUNT(*) AS reported, COUNT(CASE WHEN state IN ('PENDING','UNDER_REVIEW','NEED_MORE_INFO') THEN 1 END) AS unresolved,
              COUNT(CASE WHEN state='RESOLVED' THEN 1 END) AS resolved FROM public_feedback WHERE issue_type='BROKEN_LINK'
            """));
        result.put("offline",db.count("SELECT COUNT(*) FROM research_record WHERE state='APPROVED' AND access_state='OFFLINE'"));
        result.put("reviews",List.of(
            db.one("""
                SELECT 'RESEARCH' AS queue, COUNT(*) AS decisions,AVG(done.created_at-prev.created_at) AS mean_ms,
                  MAX(done.created_at-prev.created_at) AS max_ms
                FROM research_record_event done JOIN research_record_event prev ON prev.record_id=done.record_id
                  AND prev.version=done.version-1
                WHERE done.action IN ('APPROVE','REJECT','REQUEST_INFO') AND done.created_at>=?
                  AND prev.action IN ('SUBMIT','RESUBMIT','APPEAL')
                """,since),
            db.one("""
                SELECT 'FEEDBACK' AS queue, COUNT(*) AS decisions,AVG(updated_at-created_at) AS mean_ms,
                  MAX(updated_at-created_at) AS max_ms
                FROM public_feedback WHERE state IN ('RESOLVED','REJECTED') AND updated_at>=?
                """,since)
        ));
        return result;
    }
}
