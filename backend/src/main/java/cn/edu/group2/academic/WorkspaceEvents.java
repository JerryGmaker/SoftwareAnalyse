package cn.edu.group2.academic;

import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class WorkspaceEvents {
    public record AccountClosed(String userId) {}
    static final Set<String> CATEGORIES = Set.of("SYSTEM","REVIEW","RESEARCH","INTERACTION","INVITE","TASK","SUBSCRIPTION");
    private final Db db;
    private final ObjectMapper json;
    private static final java.util.regex.Pattern DATASET=java.util.regex.Pattern.compile("[?&]dataset=(demo|real)(?=&|#|$)");

    WorkspaceEvents(Db db, ObjectMapper json) { this.db=db; this.json=json; }

    // Send generic titles and local links only. Resource endpoints recheck current access.
    @Transactional
    public void publish(String userId,String category,String objectId,String version,String title,String href) {
        publish(userId,category,objectId,version,title,href,null);
    }

    @Transactional
    public void publish(String userId,String category,String objectId,String version,String title,String href,String reason) {
        if (!CATEGORIES.contains(category)) throw ApiException.bad("消息类型不支持");
        if (db.rows("SELECT id FROM app_user WHERE id=? AND closed_at IS NULL FOR UPDATE",userId).isEmpty()) return;
        if (href == null || href.length()>1000 || !href.matches("(?:\\./|[A-Za-z0-9_-]+\\.html)?(?:[?#][^\\s\\\\]*)?"))
            href="account.html#inbox";
        String key=AuthService.hash(category+"\n"+objectId+"\n"+version);
        var found=db.rows("SELECT id,reasons FROM desk_message WHERE user_id=? AND event_hash=?",userId,key);
        var reasons=new LinkedHashSet<String>();
        if (!found.isEmpty()) for (var n:json.readTree(found.getFirst().get("reasons").toString())) reasons.add(n.asText());
        boolean changed=reason!=null&&!reason.isBlank()&&reasons.add(reason);
        if (!found.isEmpty()) {
            if (changed) db.update("UPDATE desk_message SET reasons=? WHERE id=?",json.writeValueAsString(reasons),found.getFirst().get("id"));
            return;
        }
        if (db.count("SELECT COUNT(*) FROM desk_mute WHERE user_id=? AND category=?",userId,category)>0) return;
        boolean mailed=db.count("SELECT COUNT(*) FROM desk_contact WHERE user_id=? AND digest<>'OFF'",userId)>0;
        var dataset=DATASET.matcher(href);
        db.update("""
            INSERT INTO desk_message(id,user_id,category,event_hash,title,href,reasons,created_at,delivery_state,event_object,event_dataset)
            VALUES(?,?,?,?,?,?,?,?,?,?,?)
            """,Db.id(),userId,category,key,title.substring(0,Math.min(500,title.length())),href,
            json.writeValueAsString(reasons),Db.now(),mailed?"PENDING":"INBOX",objectId,dataset.find()?dataset.group(1):null);
    }
}
