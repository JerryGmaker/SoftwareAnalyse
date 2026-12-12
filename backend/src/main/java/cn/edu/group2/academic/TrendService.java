package cn.edu.group2.academic;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.annotation.PostConstruct;
import java.net.URI;
import java.text.Normalizer;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Public, installation-wide usage, separate from personal history and catalog term frequencies. */
@Service
class TrendService {
    private static final String ZONE = "Asia/Shanghai";
    private static final int MIN_SEARCH_CLIENTS = 3;
    private static final Set<String> TERMS = vocabulary();
    private static final String PUBLIC_PDF = """
        w.type='PAPER' AND w.lifecycle_state='ACTIVE' AND w.oa_status='OPEN'
        AND NOT EXISTS (SELECT 1 FROM work_redirect_current r WHERE r.source_id=w.id)
        """;
    private final Db db;
    private final ObjectMapper json;
    private final Cache<String, AtomicInteger> attempts = Caffeine.newBuilder()
        .maximumSize(10_000).expireAfterWrite(Duration.ofMinutes(1)).build();
    private String salt;

    TrendService(Db db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    @PostConstruct
    void initialize() {
        db.update("UPDATE portal_trend_config SET visitor_salt=? WHERE id=1 AND visitor_salt IS NULL", Db.id());
        salt = db.one("SELECT visitor_salt FROM portal_trend_config WHERE id=1").get("visitorSalt").toString();
        expire();
    }

    @Scheduled(cron="0 5 0 * * *", zone=ZONE)
    void expire() {
        db.update("DELETE FROM portal_trend WHERE event_day<?", today().minusDays(29));
    }

    static LocalDate today() {
        return LocalDate.now(ZoneId.of(ZONE));
    }

    private static Set<String> vocabulary() {
        var terms = new TreeSet<>(List.of(
            "ai", "ml", "llm", "llms", "gpt", "nlp", "rag", "bert", "transformer", "cnn", "gnn",
            "software engineering", "software analysis", "code review", "static analysis", "program analysis",
            "program repair", "code generation", "test case generation", "fault localization", "code smell detection",
            "natural language processing", "computer vision", "graph neural network", "reinforcement learning",
            "federated learning", "large language models", "retrieval augmented generation", "diffusion model",
            "software", "database", "algorithm", "machine translation", "blockchain", "quantum computing",
            "软件工程", "软件分析", "代码审查", "静态分析", "程序分析", "程序修复", "代码生成", "测试用例生成", "故障定位",
            "代码异味检测", "自然语言处理", "计算机视觉", "图神经网络", "强化学习", "联邦学习", "大模型", "语言模型",
            "检索增强生成", "扩散模型", "机器翻译", "算法", "区块链", "量子计算"));
        for (String key : ResearchTopics.keys()) {
            terms.add(ResearchTopics.label(key));
            terms.addAll(ResearchTopics.titlePhrases(key));
        }
        return Collections.unmodifiableSet(terms);
    }

    private static boolean demo(String dataset) {
        if ("demo".equals(dataset)) return true;
        if ("real".equals(dataset)) return false;
        throw ApiException.bad("请选择真实或演示数据集");
    }

    void search(String raw, String dataset, String client) {
        boolean simulated = demo(dataset);
        if (raw == null || raw.isBlank() || raw.length() > 100) throw ApiException.bad("请提供有效的学术词项");
        String term = Normalizer.normalize(raw, Normalizer.Form.NFKC).strip().toLowerCase(Locale.ROOT)
            .replaceAll("[\\s\\p{Pd}]+", " ");
        // Never persist a user's unreviewed string, even when a client bypasses the UI.
        if (!TERMS.contains(term)) return;
        checkRate(client);
        record(simulated, "SEARCH", term, client);
    }

    void download(String workId, String client) {
        if (workId == null || !workId.matches("[A-Za-z0-9_-]{1,36}")) throw ApiException.bad("论文编号无效");
        checkRate(client);
        var row = db.one("""
            SELECT w.simulated,w.details_json
            FROM work w WHERE w.id=? AND
            """ + PUBLIC_PDF, workId);
        String pdf = json.readTree(row.get("detailsJson").toString())
            .path("paperAccess").path("oaPdfUrl").asText("");
        if (!validPdfLink(pdf)) throw ApiException.notFound();
        // Dataset, lifecycle, and availability come from the catalog, never from the browser.
        record(Boolean.TRUE.equals(row.get("simulated")), "DOWNLOAD", workId, client);
    }

    private static boolean validPdfLink(String url) {
        try {
            URI uri = URI.create(url);
            return uri.getHost() != null && uri.getUserInfo() == null
                && ("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()));
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private void checkRate(String client) {
        if (attempts.get(AuthService.hash(salt + client), key -> new AtomicInteger()).incrementAndGet() > 60)
            throw new ApiException(429, "RATE_LIMITED", "热榜请求过多，请稍后重试");
    }

    private void record(boolean simulated, String activity, String subject, String client) {
        // Scope the hash to a single item so different searches or papers cannot be linked by the stored token.
        String visitor = AuthService.hash(String.join("\n", salt, Boolean.toString(simulated), activity, subject, client));
        db.update("""
            INSERT INTO portal_trend(simulated,activity,event_day,subject_key,visitor_hash)
            VALUES(?,?,?,?,?) ON CONFLICT DO NOTHING
            """, simulated, activity, today(), subject, visitor);
    }

    @Transactional(readOnly=true)
    public Map<String,Object> ranking(String dataset, int days) {
        boolean simulated = demo(dataset);
        if (days != 7 && days != 30) throw ApiException.bad("热榜仅支持近 7 天或近 30 天");
        LocalDate end = today(), start = end.minusDays(days - 1);
        var downloads = db.rows("""
            SELECT w.id,w.title,r.requests FROM (
                SELECT subject_key,COUNT(*) AS requests FROM portal_trend
                WHERE simulated=? AND activity='DOWNLOAD' AND event_day BETWEEN ? AND ?
                GROUP BY subject_key
            ) r JOIN work w ON w.id=r.subject_key
            WHERE w.simulated=? AND
            """ + PUBLIC_PDF + " ORDER BY r.requests DESC,w.id LIMIT 5", simulated, start, end, simulated);
        var terms = db.rows("""
            SELECT subject_key AS term,COUNT(*) AS requests FROM portal_trend
            WHERE simulated=? AND activity='SEARCH' AND event_day BETWEEN ? AND ?
            GROUP BY subject_key HAVING COUNT(DISTINCT visitor_hash)>=?
            ORDER BY requests DESC,subject_key LIMIT 5
            """, simulated, start, end, MIN_SEARCH_CLIENTS);
        return Map.of("dataset", dataset, "days", days, "downloads", downloads, "keywords", terms,
            "vocabulary", TERMS, "minSearchClients", MIN_SEARCH_CLIENTS);
    }
}
