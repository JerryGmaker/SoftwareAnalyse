package cn.edu.group2.academic;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import jakarta.servlet.http.*;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/research-files")
@Transactional
public class ResearchFileController {
    static final int LIMIT=5*1024*1024;
    private final Db db;
    private final AuthService auth;
    private final CollaborationService groups;
    private final boolean enabled;
    @Value("${app.teams.enabled:true}") private boolean teamsEnabled;
    ResearchFileController(Db db,AuthService auth,CollaborationService groups,
                           @Value("${app.research-files.enabled:true}") boolean enabled) {
        this.db=db;this.auth=auth;this.groups=groups;this.enabled=enabled;
    }
    @ModelAttribute void headers(HttpServletResponse response){
        response.setHeader("Cache-Control","private, no-store");
        response.setHeader("X-Content-Type-Options","nosniff");
        if(!enabled)throw ApiException.notFound();
    }
    private void access(String team,String user,boolean write) {
        if(team!=null) {
            if(!teamsEnabled)throw ApiException.notFound();
            db.one("SELECT id FROM research_team WHERE id=? FOR UPDATE",team);
            groups.require(team,user,write);
            if(write)groups.canInteract(user);
        }
    }
    private void work(String team,String id) {
        db.one("SELECT id FROM work WHERE id=? AND lifecycle_state<>'DELETED'",id);
        if(team!=null)db.one("SELECT work_id FROM team_work WHERE team_id=? AND work_id=?",team,id);
    }
    @GetMapping Object list(HttpServletRequest req,@RequestParam(required=false) String team,
                            @RequestParam String workId) {
        var user=auth.require(req).id();
        access(team,user,false);work(team,workId);
        return db.rows("""
            SELECT id,file_name,revision,created_at,checksum,permission_note,CASE WHEN owner_id=? THEN TRUE ELSE FALSE END AS mine
            FROM research_file WHERE active=TRUE AND work_id=? AND
            """+(team==null?"team_id IS NULL AND owner_id=?":"team_id=?")+" ORDER BY created_at DESC",
            user,workId,team==null?user:team);
    }
    static String header(HttpServletRequest req,String name,int max) {
        try {
            String text=URLDecoder.decode(Objects.toString(req.getHeader(name),""),StandardCharsets.UTF_8).strip();
            if(!text.isEmpty() && text.length()<=max && text.codePoints().noneMatch(Character::isISOControl))return text;
        }catch(IllegalArgumentException ignored){}
        throw ApiException.bad("请提供有效的文件名和授权说明");
    }
    static int validate(byte[] bytes) {
        if(bytes.length>LIMIT || !new String(bytes,0,Math.min(bytes.length,5),StandardCharsets.US_ASCII).equals("%PDF-"))
            throw ApiException.bad("仅限不超过 5 MiB 的 PDF");
        try(var pdf=Loader.loadPDF(bytes)) {
            if(pdf.isEncrypted() || pdf.getNumberOfPages()<1 || pdf.getNumberOfPages()>250)
                throw ApiException.bad("需要 1 至 250 页的非加密 PDF");
            for (var key:pdf.getDocument().getXrefTable().keySet()) {
                if(pdf.getDocument().getObjectFromPool(key).getObject() instanceof COSDictionary dict &&
                    (dict.containsKey(COSName.JS) || dict.containsKey(COSName.OPEN_ACTION) ||
                     dict.containsKey(COSName.EMBEDDED_FILES) || dict.containsKey(COSName.AA) ||
                     Set.of("JavaScript","Launch","SubmitForm").contains(dict.getNameAsString(COSName.S,""))))
                    throw ApiException.bad("请移除脚本、嵌入附件和自动操作");
            }
            return pdf.getNumberOfPages();
        }catch(IOException|IllegalArgumentException e){throw ApiException.bad("无法读取 PDF，请检查加密状态或文件格式");}
    }
    @PostMapping Object upload(HttpServletRequest req,@RequestParam(required=false) String team,
                               @RequestParam String workId) throws IOException,NoSuchAlgorithmException {
        var user=auth.require(req).id();
        if(!"application/pdf".equalsIgnoreCase(req.getContentType()) || req.getContentLengthLong()>LIMIT)
            throw ApiException.bad("仅接受不超过 5 MiB 的 PDF 文件");
        String name=header(req,"X-File-Name",150),permission=header(req,"X-Permission",600);
        if(!name.toLowerCase(Locale.ROOT).endsWith(".pdf") || name.contains("/") || name.contains("\\"))
            throw ApiException.bad("请检查 PDF 文件名");
        byte[] data=req.getInputStream().readNBytes(LIMIT+1);
        int pages=validate(data);
        access(team,user,true);work(team,workId);
        db.one("SELECT id FROM app_user WHERE id=? FOR UPDATE",user);
        if(db.count("SELECT COUNT(*) FROM research_file WHERE owner_id=? AND active",user)>=30)
            throw ApiException.bad("已达到每人 30 个有效文件版本的上限");
        long revision=db.count("SELECT COALESCE(MAX(revision),0) FROM research_file WHERE owner_id=? AND work_id=? AND COALESCE(team_id,'')=?",
            user,workId,Objects.toString(team,""))+1;
        var id=Db.id();
        String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        db.update("""
            INSERT INTO research_file(id,owner_id,team_id,work_id,revision,file_name,permission_note,active,checksum,blob_data,created_at,page_count)
            VALUES(?,?,?,?,?,?,?,TRUE,?,?,?,?)
            """,id,user,team,workId,revision,name,permission,hash,data,Db.now(),pages);
        return Map.of("id",id,"revision",revision,"checksum",hash);
    }
    private Map<String,Object> readable(String id,String user) {
        if(!enabled)throw ApiException.notFound();
        var info=db.one("SELECT owner_id,team_id,work_id,revision,page_count FROM research_file WHERE id=? AND active",id);
        String team=(String)info.get("teamId");
        if(team==null && !user.equals(info.get("ownerId")))throw ApiException.notFound();
        access(team,user,false);work(team,info.get("workId").toString());
        return info;
    }
    @GetMapping("/{id}") ResponseEntity<byte[]> download(HttpServletRequest req,@PathVariable String id) {
        readable(id,auth.require(req).id());
        var row=db.one("SELECT file_name,blob_data FROM research_file WHERE id=? AND active",id);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
            .header("Content-Disposition",ContentDisposition.attachment().filename((String)row.get("fileName"),StandardCharsets.UTF_8).build().toString())
            .body((byte[])row.get("blobData"));
    }
    // Release member/attachment locks before rendering or returning image bytes.
    @Transactional public byte[] pageBytes(HttpServletRequest req,String id) {
        readable(id,auth.require(req).id());
        return (byte[])db.one("SELECT blob_data FROM research_file WHERE id=? AND active",id).get("blobData");
    }
    @Transactional public Map<String,Object> annotations(HttpServletRequest req,String id,int page){
        String user=auth.require(req).id();
        var info=readable(id,user);
        boolean newer=db.count("""
            SELECT COUNT(*) FROM research_file WHERE owner_id=? AND work_id=? AND COALESCE(team_id,'')=?
            AND active AND revision>?
            """,info.get("ownerId"),info.get("workId"),Objects.toString(info.get("teamId"),""),info.get("revision"))>0;
        var marks=db.rows("""
            SELECT id,left_pos AS x,top_pos AS y,rect_width AS width,rect_height AS height,note
            FROM private_pdf_mark WHERE file_id=? AND user_id=? AND page_number=? ORDER BY created_at,id
            """,id,user,page);
        return Map.of("revision",info.get("revision"),"newer",newer,"marks",marks);
    }
    record Mark(int x,int y,int width,int height,String note){}
    @PostMapping("/{id}/pages/{page}")
    Object mark(HttpServletRequest req,@PathVariable String id,@PathVariable int page,@RequestBody Mark mark) {
        String user=auth.require(req).id();
        readable(id,user);
        if(page<1 || page>250 || mark.width()<1 || mark.height()<1 || mark.x()<0 || mark.y()<0 ||
           mark.x()>1000-mark.width() || mark.y()>1000-mark.height() || mark.note()==null || mark.note().length()>1000)
            throw ApiException.bad("请核对页码、选区和批注长度");
        var file=db.one("SELECT page_count FROM research_file WHERE id=? AND active FOR UPDATE",id);
        if(file.get("pageCount")==null){
            int pages=validate((byte[])db.one("SELECT blob_data FROM research_file WHERE id=?",id).get("blobData"));
            db.update("UPDATE research_file SET page_count=? WHERE id=?",pages,id);
            file.put("pageCount",pages);
        }
        if(page>((Number)file.get("pageCount")).intValue())throw ApiException.bad("页码超出范围");
        if(db.count("SELECT COUNT(*) FROM private_pdf_mark WHERE file_id=? AND user_id=?",id,user)>=300)
            throw ApiException.bad("每个版本至多保存 300 条个人标注");
        String key=Db.id();
        db.update("""
            INSERT INTO private_pdf_mark(id,file_id,user_id,page_number,left_pos,top_pos,rect_width,rect_height,note,created_at)
            VALUES(?,?,?,?,?,?,?,?,?,?)
            """,key,id,user,page,mark.x(),mark.y(),mark.width(),mark.height(),mark.note().strip(),Db.now());
        return Map.of("id",key);
    }
    @DeleteMapping("/{id}/marks/{markId}")
    Object removeMark(HttpServletRequest req,@PathVariable String id,@PathVariable String markId) {
        String user=auth.require(req).id();
        readable(id,user);
        if(db.update("DELETE FROM private_pdf_mark WHERE id=? AND file_id=? AND user_id=?",markId,id,user)!=1)
            throw ApiException.notFound();
        return Map.of("removed",true);
    }
    @DeleteMapping("/{id}") Object expire(HttpServletRequest req,@PathVariable String id) {
        var user=auth.require(req).id();
        if(db.update("UPDATE research_file SET active=FALSE,blob_data=? WHERE id=? AND owner_id=? AND active",new byte[0],id,user)!=1)
            throw ApiException.notFound();
        db.update("DELETE FROM private_pdf_mark WHERE file_id=?",id);
        return Map.of("expired",true);
    }
}
