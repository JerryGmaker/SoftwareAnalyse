package cn.edu.group2.academic;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.*;

@Service
class OpenAlexQuotaService {
    private static final URI ENDPOINT = URI.create("https://api.openalex.org/rate-limit");
    private static final String PUBLIC_COLUMNS = """
        SELECT q.id,q.status,q.checked_at,q.daily_budget_usd,q.daily_used_usd,q.daily_remaining_usd,q.resets_at,
               q.project_key_digest,u.display_name,u.username
          FROM openalex_quota_account q LEFT JOIN app_user u ON u.id=q.owner_id
        """;
    private final Db db;
    private final OpenAlexTransport transport;
    private final OpenAlexQuotaKeys keys;
    private final ObjectMapper json;
    private final String projectKey;
    private final String projectDigest;

    OpenAlexQuotaService(Db db, OpenAlexTransport transport, OpenAlexQuotaKeys keys, ObjectMapper json,
                         @Value("${app.crawl.openalex-api-key:}") String projectKey) {
        this.db = db;
        this.transport = transport;
        this.keys = keys;
        this.json = json;
        this.projectKey = projectKey.strip();
        this.projectDigest = AuthService.hash(this.projectKey);
    }

    record Snapshot(String status, BigDecimal budget, BigDecimal used, BigDecimal remaining, Long resetsAt) {
        static Snapshot unknown(String status) { return new Snapshot(status,null,null,null,null); }
    }

    Map<String,Object> projectSnapshot() {
        // A local snapshot only. Monitoring must never refresh or expose linked personal accounts.
        return db.rows(PUBLIC_COLUMNS+" WHERE q.id='project'").stream().findFirst().map(this::view)
            .orElse(Map.of("status","UNCHECKED"));
    }

    List<Map<String,Object>> accounts() {
        return db.rows(PUBLIC_COLUMNS+" ORDER BY CASE WHEN q.id='project' THEN 0 ELSE 1 END,u.username")
            .stream().map(this::view).toList();
    }

    Map<String,Object> mine(String owner) {
        var rows = db.rows(PUBLIC_COLUMNS+" WHERE q.owner_id=?",owner);
        return rows.isEmpty() ? Map.of("bound",false) : view(rows.getFirst());
    }

    Map<String,Object> bind(String owner, OpenAlexQuotaController.Binding binding) {
        if (!binding.consent()) throw ApiException.bad("请先授权管理员查询本账户额度");
        String key = binding.apiKey();
        if (key == null || !key.matches("[!-~]{1,2048}")) throw ApiException.bad("OpenAlex API Key 格式无效");
        if (db.count("SELECT COUNT(*) FROM openalex_quota_account WHERE owner_id=?",owner)>0)
            throw ApiException.conflict("已有绑定，请先撤销原授权");

        String id = Db.id();
        String sealed = keys.seal(id,key);
        long checked = Db.now();
        Snapshot quota = query(key,checked);
        if (quota.status().equals("INVALID_KEY"))
            throw new ApiException(422,"INVALID_KEY","OpenAlex 拒绝了此密钥，请核对后重试");
        if (!quota.status().equals("OK"))
            throw new ApiException(503,quota.status(),"暂时无法验证 OpenAlex 额度，本次绑定未保存");
        db.update("""
            INSERT INTO openalex_quota_account(id,owner_id,sealed_key,checked_at,status,daily_budget_usd,
                daily_used_usd,daily_remaining_usd,resets_at) VALUES (?,?,?,?,?,?,?,?,?)
            """,id,owner,sealed,checked,quota.status(),quota.budget(),quota.used(),quota.remaining(),quota.resetsAt());
        return mine(owner);
    }

    Map<String,Object> revoke(String owner) {
        db.update("DELETE FROM openalex_quota_account WHERE owner_id=?",owner);
        return Map.of("bound",false);
    }

    Map<String,Object> refreshMine(String owner) {
        String id = db.one("SELECT id FROM openalex_quota_account WHERE owner_id=?",owner).get("id").toString();
        return refresh(id);
    }

    Map<String,Object> refresh(String id) {
        boolean project = id.equals("project");
        long checked = Db.now();
        Snapshot quota;
        if (project) {
            quota = projectKey.isEmpty() ? Snapshot.unknown("NOT_CONFIGURED") : query(projectKey,checked);
        } else {
            String sealed = db.one("SELECT sealed_key FROM openalex_quota_account WHERE id=?",id).get("sealedKey").toString();
            try { quota = query(keys.open(id,sealed),checked); }
            catch (ApiException unavailable) { quota = Snapshot.unknown(unavailable.code); }
        }
        // A late upstream reply cannot recreate a revoked binding or overwrite a newer check.
        db.update("""
            UPDATE openalex_quota_account SET checked_at=?,status=?,daily_budget_usd=?,daily_used_usd=?,
                daily_remaining_usd=?,resets_at=?,project_key_digest=?
            WHERE id=? AND (checked_at IS NULL OR checked_at<=?)
            """,checked,quota.status(),quota.budget(),quota.used(),quota.remaining(),quota.resetsAt(),
            project ? projectDigest : null,id,checked);
        return view(db.one(PUBLIC_COLUMNS+" WHERE q.id=?",id));
    }

    private Map<String,Object> view(Map<String,Object> row) {
        boolean project = "project".equals(row.get("id"));
        Object digest = row.remove("projectKeyDigest");
        String label = project ? "项目账户" : row.get("displayName")+"（"+row.get("username")+"）";
        row.remove("displayName");
        row.remove("username");
        row.put("label",label);
        row.put("bound",!project);
        if (project && (projectKey.isEmpty() || !projectDigest.equals(digest))) {
            row.put("status",projectKey.isEmpty() ? "NOT_CONFIGURED" : "UNCHECKED");
            row.put("checkedAt",null);
        } else if ("OK".equals(row.get("status")) && ((Number)row.get("resetsAt")).longValue()<=Db.now()) {
            row.put("status","EXPIRED");
        }
        if (!"OK".equals(row.get("status"))) {
            for (String field : List.of("dailyBudgetUsd","dailyUsedUsd","dailyRemainingUsd","resetsAt")) row.put(field,null);
        }
        return row;
    }

    private Snapshot query(String key, long checked) {
        final OpenAlexTransport.Response response;
        try { response = transport.get(ENDPOINT,Map.of("Accept","application/json","Authorization","Bearer "+key)); }
        catch (RuntimeException e) { return Snapshot.unknown("UPSTREAM_UNAVAILABLE"); }
        if (response.status()==401 || response.status()==403) return Snapshot.unknown("INVALID_KEY");
        if (response.status()==429) return Snapshot.unknown("RATE_LIMITED");
        if (response.status()!=200) return Snapshot.unknown("UPSTREAM_UNAVAILABLE");
        // OpenAlex can include a masked key in the envelope. Only parse the required fields.
        try {
            var quota = json.readTree(response.body()).path("rate_limit");
            long resetsAt;
            if (quota.has("resets_at")) {
                resetsAt = Instant.parse(quota.path("resets_at").asText()).toEpochMilli();
            } else {
                var duration = quota.path("resets_in_seconds");
                if (!duration.isIntegralNumber() || !duration.canConvertToInt() ||
                    duration.asInt()<0 || duration.asInt()>86400) return Snapshot.unknown("INVALID_RESPONSE");
                resetsAt = checked+duration.asInt()*1000L;
            }
            return new Snapshot("OK",dollars(quota,"daily_budget_usd"),dollars(quota,"daily_used_usd"),
                dollars(quota,"daily_remaining_usd"),resetsAt);
        } catch (RuntimeException e) { return Snapshot.unknown("INVALID_RESPONSE"); }
    }

    private static BigDecimal dollars(JsonNode quota, String field) {
        JsonNode node = quota.path(field);
        if (!node.isNumber()) throw new IllegalArgumentException();
        BigDecimal value = new BigDecimal(node.asText());
        if (value.signum()<0 || value.precision()-value.scale()>12) throw new IllegalArgumentException();
        return value;
    }
}
