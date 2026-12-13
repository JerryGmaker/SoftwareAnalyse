package cn.edu.group2.academic;

import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.mail.*;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class DeskMail {
    final JavaMailSender sender;
    final String from;
    final Db db;
    final TransactionTemplate tx;
    DeskMail(ObjectProvider<JavaMailSender> provider,Environment env,Db db,TransactionTemplate tx) {
        this.sender=provider.getIfAvailable();this.db=db;this.tx=tx;
        from=env.getProperty("APP_MAIL_FROM",env.getProperty("spring.mail.username",""));
    }
    boolean ready() {return sender!=null&&!from.isBlank();}
    ApiException offline() {return new ApiException(503,"MAIL_OFFLINE","邮件服务未配置，暂不可用");}
    void send(String to,String subject,String body) {
        if (!ready()) throw offline();
        var message=new SimpleMailMessage();
        message.setFrom(from);message.setTo(to);message.setSubject("学术成果平台 · "+subject);message.setText(body);
        try { sender.send(message); }
        catch (MailException ex) {throw new ApiException(503,"MAIL_FAILED","邮件发送失败，请稍后重试");}
    }

    @Scheduled(fixedDelay=60000,initialDelay=60000)
    void deliver() {
        if (!ready()) return;
        long now=Db.now();
        var due=db.rows("""
            SELECT c.user_id,MIN(m.created_at) AS first_time FROM desk_contact c
            JOIN desk_message m ON m.user_id=c.user_id
            WHERE c.digest<>'OFF' AND m.delivery_state IN ('PENDING','FAILED') AND m.attempts<5
              AND (m.last_attempt IS NULL OR m.last_attempt<?)
            GROUP BY c.user_id,c.digest
            HAVING MIN(m.created_at)<=CASE c.digest WHEN 'WEEKLY' THEN ? WHEN 'DAILY' THEN ? ELSE ? END
            ORDER BY first_time LIMIT 25
            """,now-300000,now-604800000,now-86400000,now);
        for (var user:due) tx.executeWithoutResult(status -> {
            var contact=db.rows("SELECT email FROM desk_contact WHERE user_id=? AND digest<>'OFF' FOR UPDATE",user.get("userId"));
            if (contact.isEmpty()) return;
            var msgs=db.rows("""
                SELECT id FROM desk_message WHERE user_id=? AND delivery_state IN ('PENDING','FAILED')
                AND attempts<5 AND (last_attempt IS NULL OR last_attempt<?) LIMIT 200 FOR UPDATE
                """,user.get("userId"),now-300000);
            if (msgs.isEmpty()) return;
            String state="SENT";
            try {
                send(contact.getFirst().get("email").toString(),"站内消息摘要",
                    "你有 "+msgs.size()+" 条新消息。请登录工作台查看详情。可在账号安全中随时关闭邮件提醒。");
            } catch(ApiException ex) {state="FAILED";}
            for (var item:msgs) db.update("UPDATE desk_message SET delivery_state=?,last_attempt=?,attempts=attempts+1 WHERE id=?",state,now,item.get("id"));
        });
    }
}
