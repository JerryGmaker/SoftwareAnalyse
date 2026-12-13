package cn.edu.group2.academic;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.LinkedMultiValueMap;
import tools.jackson.databind.ObjectMapper;

@Service
public class LibraryService {
    private static final int PAGE_SIZE = 12;
    private static final Set<String> DISPLAY_ONLY = Set.of("sort", "size", "dataset", "keyword", "complete");
    private final Db db;
    private final CatalogService catalog;
    private final ObjectMapper json;

    LibraryService(Db db, CatalogService catalog, ObjectMapper json) {
        this.db = db;
        this.catalog = catalog;
        this.json = json;
    }

    @Transactional(readOnly=true)
    public Map<String,Object> list(String user, String section, int page, String folder, String tag) {
        if (page < 0 || (long)page * PAGE_SIZE > Integer.MAX_VALUE) throw ApiException.bad("页码超出范围");
        if ((folder != null && folder.length() > 80) || tag.length() > 40) throw ApiException.bad("文件夹或标签超长");
        var counts = Map.of(
            "favorites", db.count("SELECT COUNT(*) FROM library_favorite WHERE user_id=?", user),
            "reading", db.count("SELECT COUNT(*) FROM library_reading WHERE user_id=?", user),
            "search", db.count("SELECT COUNT(*) FROM library_search WHERE user_id=?", user));
        if (!counts.containsKey(section)) throw ApiException.bad("文献库栏目无效");
        var result = new LinkedHashMap<String,Object>();
        result.put("counts", counts);
        result.put("total", counts.get(section));
        result.put("page", page);
        result.put("size", PAGE_SIZE);
        if ("search".equals(section)) {
            result.put("items", db.rows("""
                SELECT query_hash AS id,query_string,searched_at FROM library_search WHERE user_id=?
                ORDER BY searched_at DESC,query_hash LIMIT ? OFFSET ?
                """, user, PAGE_SIZE, page * PAGE_SIZE));
            return result;
        }

        boolean favorites = "favorites".equals(section);
        var args = new ArrayList<Object>();
        args.add(user);
        String filter = " WHERE l.user_id=?";
        if (favorites) {
            result.put("folders", db.rows("""
                SELECT folder,COUNT(*) AS total FROM library_favorite WHERE user_id=? GROUP BY folder ORDER BY folder
                """, user));
            if (folder != null) {
                filter += " AND l.folder=?";
                args.add(folder);
            }
            if (!tag.isBlank()) {
                filter += " AND (',' || l.tags || ',') LIKE ? ESCAPE '!'";
                args.add("%," + tag.strip().replace("!", "!!").replace("%", "!%").replace("_", "!_") + ",%");
            }
            if (args.size() > 1)
                result.put("total", db.count("SELECT COUNT(*) FROM library_favorite l" + filter, args.toArray()));
        }
        args.add(PAGE_SIZE);
        args.add(page * PAGE_SIZE);
        // Use the current canonical record for display. Keep the original key so a withdrawn
        // or merged work can still be removed without exposing withdrawn metadata.
        String projection = favorites ? "l.folder,l.tags,l.saved_at" : "l.progress,l.read_at";
        String table = favorites ? "library_favorite" : "library_reading";
        String order = favorites ? "l.saved_at" : "l.read_at";
        var rows = db.rows("""
            SELECT l.work_id AS entry_id, %s, w.id,w.title,w.type,w.doi,w.venue,w.year,w.date_value,w.simulated,w.lifecycle_state,
                   w.identifier,w.identifier_type,w.oa_status,w.citation_count,w.details_json,w.primary_source_name,
                   w.revision AS content_revision,(SELECT revision FROM catalog_release WHERE id=1) AS revision
            FROM %s l LEFT JOIN work_redirect_current r ON r.source_id=l.work_id
            LEFT JOIN work w ON w.id=COALESCE(r.target_id,l.work_id) AND w.lifecycle_state<>'DELETED'
            %s ORDER BY %s DESC,l.work_id LIMIT ? OFFSET ?
            """.formatted(projection, table, filter, order), args.toArray());
        var ids = rows.stream().map(row -> row.get("id")).filter(Objects::nonNull).distinct().toList();
        var authors = new HashMap<Object,List<Map<String,Object>>>();
        if (!ids.isEmpty()) {
            for (var item : db.rows("SELECT work_id,name,role FROM contributor WHERE work_id IN (" + marks(ids) + ") ORDER BY work_id,position", ids.toArray())) {
                authors.computeIfAbsent(item.remove("workId"), key -> new ArrayList<>()).add(item);
            }
        }
        for (var row : rows) {
            row.put("contributors", authors.getOrDefault(row.get("id"), List.of()));
            Object raw = row.remove("detailsJson");
            if (raw == null || !favorites) continue;
            row.put("details", PaperMetadata.citationFields(json.readTree(raw.toString())));
        }
        result.put("items", rows);
        return result;
    }

    private static String marks(List<?> ids) { return String.join(",", Collections.nCopies(ids.size(), "?")); }

    public List<String> selection(String user, List<String> ids) {
        var args = new ArrayList<>(ids);
        args.add(user);
        return db.rows("SELECT work_id FROM library_favorite WHERE work_id IN (" + marks(ids) + ") AND user_id=?", args.toArray())
            .stream().map(row -> row.get("workId").toString()).toList();
    }

    // Serialize writes to one account only. Duplicate clicks, concurrent tabs and clear-history
    // operations cannot race a read/insert sequence or reset an existing classification.
    private void lock(String user) { db.one("SELECT id FROM app_user WHERE id=? FOR UPDATE", user); }

    private void visible(String work) {
        db.one("SELECT id FROM work WHERE id=? AND lifecycle_state<>'DELETED'", work);
    }

    private static String folderName(String text) {
        if (text.codePoints().anyMatch(Character::isISOControl)) throw ApiException.bad("文件夹名不能包含控制字符");
        return text.strip();
    }

    private static String tags(String text) {
        var values = new LinkedHashSet<String>();
        for (String raw : text.split("[,，、]")) {
            String tag = raw.strip();
            if (tag.length() > 40 || tag.codePoints().anyMatch(Character::isISOControl))
                throw ApiException.bad("每个标签最多 40 字，不能包含控制字符");
            if (!tag.isEmpty()) values.add(tag);
        }
        if (values.size() > 20) throw ApiException.bad("每条收藏最多 20 个标签");
        return String.join(",", values);
    }

    @Transactional
    public Object favorite(String user, String work, String folder, String tags) {
        lock(user);
        visible(work);
        boolean existing = !selection(user, List.of(work)).isEmpty();
        if (folder == null && tags == null) {
            if (!existing)
                db.update("INSERT INTO library_favorite(user_id,work_id,saved_at) VALUES(?,?,?)", user, work, Db.now());
        } else {
            if (folder == null || tags == null) throw ApiException.bad("请同时提交文件夹和标签");
            if (!existing) throw ApiException.notFound();
            db.update("UPDATE library_favorite SET folder=?,tags=? WHERE user_id=? AND work_id=?",
                folderName(folder), tags(tags), user, work);
        }
        return Map.of("saved", true);
    }

    @Transactional
    public Object moveFolder(String user, String from, String to) {
        lock(user);
        int changed = db.update("UPDATE library_favorite SET folder=? WHERE user_id=? AND folder=?",
            folderName(to), user, folderName(from));
        if (changed == 0) throw ApiException.notFound();
        return Map.of("changed", changed);
    }

    @Transactional
    public Object reading(String user, String work, Integer progress) {
        lock(user);
        visible(work);
        if (progress != null) {
            if (db.update("UPDATE library_reading SET progress=? WHERE user_id=? AND work_id=?", progress, user, work) == 0)
                throw ApiException.notFound();
            db.update("UPDATE lab_plan SET progress=?,updated_at=? WHERE user_id=? AND entry_id=?",progress,Db.now(),user,work);
        } else {
            long now = Db.now();
            if (db.update("UPDATE library_reading SET read_at=? WHERE user_id=? AND work_id=?", now, user, work) == 0)
                db.update("INSERT INTO library_reading(user_id,work_id,read_at) VALUES(?,?,?)", user, work, now);
        }
        return Map.of("progress", db.count("SELECT progress FROM library_reading WHERE user_id=? AND work_id=?", user, work),
            "saved", !selection(user, List.of(work)).isEmpty());
    }

    @Transactional
    public Object search(String user, Map<String,List<String>> input) {
        String query = validatedQuery(input);
        String hash = AuthService.hash(query);
        lock(user);
        long now = Db.now();
        if (db.update("UPDATE library_search SET searched_at=? WHERE user_id=? AND query_hash=?", now, user, hash) == 0) {
            db.update("INSERT INTO library_search(user_id,query_hash,query_string,searched_at) VALUES(?,?,?,?)", user, hash, query, now);
            db.update("""
                DELETE FROM library_search WHERE user_id=? AND query_hash IN (
                    SELECT query_hash FROM library_search WHERE user_id=? ORDER BY searched_at DESC,query_hash OFFSET 100 ROWS
                )
                """, user, user);
        }
        return Map.of("saved", true);
    }

    String validatedQuery(Map<String,List<String>> input) {
        // Only store validated catalog controls, never an arbitrary destination, token, page
        // or pinned release. Replaying the search always starts from the latest first page.
        var filters = new LinkedMultiValueMap<String,String>();
        var query = new StringJoiner("&");
        for (var entry : new TreeMap<>(input).entrySet()) {
            String key = entry.getKey();
            if ("page".equals(key) || "revision".equals(key)) continue;
            var values = entry.getValue();
            if (values == null || values.size() > 100) throw ApiException.bad("检索历史参数无效");
            for (String value : values) {
                if (value == null || value.indexOf('\0') >= 0) throw ApiException.bad("检索历史参数无效");
                if (value.isBlank()) continue;
                filters.add(key, value);
                query.add(URLEncoder.encode(key, StandardCharsets.UTF_8) + "=" + URLEncoder.encode(value, StandardCharsets.UTF_8));
                if (query.length() > 8000) throw ApiException.bad("检索条件过长，无法记录历史");
            }
        }
        if (DISPLAY_ONLY.containsAll(filters.keySet())) throw ApiException.bad("未指定检索条件");
        for (String key : List.of("keyword", "complete")) {
            SearchCriteria.bool(filters, key, false);
            filters.remove(key);
        }
        catalog.requestQuery(filters);
        return query.toString();
    }

    @Transactional
    public Object remove(String user, String section, String key) {
        lock(user);
        int removed = switch (section) {
            case "favorites" -> db.update("DELETE FROM library_favorite WHERE user_id=? AND work_id=?", user, key);
            case "reading" -> db.update("DELETE FROM library_reading WHERE user_id=? AND work_id=?", user, key);
            case "search" -> db.update("DELETE FROM library_search WHERE user_id=? AND query_hash=?", user, key);
            default -> throw ApiException.bad("文献库栏目无效");
        };
        return Map.of("removed", removed);
    }

    @Transactional
    public Object clear(String user, String section) {
        lock(user);
        int removed = switch (section) {
            case "reading" -> db.update("DELETE FROM library_reading WHERE user_id=?", user);
            case "search" -> db.update("DELETE FROM library_search WHERE user_id=?", user);
            default -> throw ApiException.bad("只能清空检索或阅读记录");
        };
        return Map.of("removed", removed);
    }
}
