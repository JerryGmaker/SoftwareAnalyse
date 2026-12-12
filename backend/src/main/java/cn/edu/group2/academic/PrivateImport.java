package cn.edu.group2.academic;

import java.util.*;
import java.util.regex.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class PrivateImport {
    private final Db db;
    PrivateImport(Db db) { this.db=db; }

    record Citation(String title,String doi,String authors,Integer year) {
        String fingerprint() {
            return AuthService.hash(doi.isBlank()?"title:"+normalized(title)+"|"+year+"|"+normalized(authors):"doi:"+doi);
        }
    }
    private static String normalized(String text) {
        return text.strip().toLowerCase(Locale.ROOT).replaceAll("[\\s{}]+","");
    }
    private static final Pattern FIELD = Pattern.compile("(?i)\\s*([a-z][a-z_0-9-]*)\\s*=\\s*");
    private static final Pattern RIS = Pattern.compile("^([A-Z0-9]{2})  -\\s*(.*)$");

    private static Map<String,String> bib(String raw) {
        int first=raw.indexOf(',');
        if (!raw.matches("(?is)@[a-z]+\\s*[{(].+[})]")||first<0) throw ApiException.bad("BibTeX 条目不完整");
        var fields=new HashMap<String,String>();
        int pos=first+1, end=raw.length()-1;
        while (pos<end) {
            if (Character.isWhitespace(raw.charAt(pos))||raw.charAt(pos)==',') {pos++; continue;}
            var m=FIELD.matcher(raw).region(pos,end);
            if (!m.lookingAt()||m.end()>=end) throw ApiException.bad("BibTeX 字段格式错误");
            pos=m.end();
            char open=raw.charAt(pos);
            int start=pos;
            if (open=='{'||open=='"') {
                start=++pos;
                int depth=1;
                while (pos<end) {
                    char ch=raw.charAt(pos);
                    if (ch=='\\') {pos+=2;continue;}
                    if (open=='"' && ch=='"') break;
                    if (open=='{') {
                        if (ch=='{') depth++;
                        if (ch=='}'&&--depth==0) break;
                    }
                    pos++;
                }
                if (pos>=end) throw ApiException.bad("BibTeX 字段未闭合");
            } else while (pos<end&&raw.charAt(pos)!=',') pos++;
            fields.put(m.group(1).toLowerCase(Locale.ROOT),raw.substring(start,pos).strip());
            pos++;
        }
        return fields;
    }
    static Citation parse(String format,String raw) {
        if (raw.length()>32000||raw.indexOf('\0')>=0) throw ApiException.bad("记录过长或含二进制内容");
        String title="",doi="",authors="",year="";
        if ("DOI".equals(format)) doi=raw;
        else if ("RIS".equals(format)) {
            boolean ended=false,started=false;
            for (String line:raw.split("\\R")) {
                var m=RIS.matcher(line.strip());
                if (!m.matches()) continue;
                String value=m.group(2).strip();
                switch (m.group(1)) {
                    case "TY" -> started=true;
                    case "TI","T1" -> title=value;
                    case "DO" -> doi=value;
                    case "AU","A1" -> authors+= (authors.isEmpty()?"":"; ")+value;
                    case "PY","Y1","DA" -> year=value.split("/",2)[0];
                    case "ER" -> ended=true;
                }
            }
            if (!started||!ended) throw ApiException.bad("RIS 记录缺少 TY 或 ER");
        } else {
            var fields=bib(raw);
            title=fields.getOrDefault("title","").replace("{","").replace("}","");
            doi=fields.getOrDefault("doi","");
            authors=fields.getOrDefault("author","");
            year=fields.getOrDefault("year","");
        }
        doi=Objects.toString(ImportService.normalizeDoi(doi),"");
        if (title.isBlank()&&doi.isEmpty()) throw ApiException.bad("缺少题名和 DOI");
        if (title.length()>1000||doi.length()>300||authors.length()>4000) throw ApiException.bad("题名、作者或 DOI 过长");
        if (!year.isEmpty()&&!year.matches("[12][0-9]{3}")) throw ApiException.bad("年份格式错误");
        return new Citation(title.isBlank()?doi:title,doi,authors,year.isEmpty()?null:Integer.valueOf(year));
    }

    @Transactional
    public Object run(String owner,String format,String text,String dataset,boolean confirm) {
        if (!Set.of("BIBTEX","RIS","DOI").contains(format)||!Set.of("demo","real").contains(dataset))
            throw ApiException.bad("请选择有效的导入格式与数据目录");
        if (confirm) db.one("SELECT id FROM app_user WHERE id=? AND closed_at IS NULL FOR UPDATE",owner);
        var raw=text.replace("\ufeff","").strip().split(switch(format) {
            case "DOI" -> "\\R";
            case "RIS" -> "(?m)(?=^TY  -)";
            default -> "(?m)(?=^@)";
        },202);
        if (raw.length>200) throw ApiException.bad("每次最多导入 200 条");
        var results=new ArrayList<Map<String,Object>>();
        var batch=new HashMap<String,String>();
        int added=0,newCount=0;
        for (String input:raw) {
            String source=input.strip();
            if (source.isEmpty()) continue;
            var row=new LinkedHashMap<String,Object>();
            results.add(row);
            try {
                Citation c=parse(format,source);
                row.put("title",c.title());row.put("doi",c.doi());
                String key=c.fingerprint();
                var found=db.rows("SELECT title FROM lab_import WHERE user_id=? AND match_key=?",owner,key);
                var works=c.doi().isEmpty()?List.<Map<String,Object>>of():
                    db.rows("SELECT id,title FROM work WHERE doi=? AND simulated=? AND lifecycle_state<>'DELETED' ORDER BY id LIMIT 2",
                        c.doi(),dataset.equals("demo"));
                String previous=batch.get(key);
                if (!found.isEmpty()) previous=found.getFirst().get("title").toString();
                if (!works.isEmpty()) previous=works.getFirst().get("title").toString();
                boolean conflict=works.size()>1||previous!=null&&!previous.equals(c.doi())&&!c.title().equals(c.doi())&&!normalized(previous).equals(normalized(c.title()));
                boolean matched=!works.isEmpty();
                String work=matched?works.getFirst().get("id").toString():null;
                boolean duplicate=batch.containsKey(key)||!found.isEmpty()||matched&&db.count("SELECT COUNT(*) FROM library_favorite WHERE user_id=? AND work_id=?",owner,work)>0;
                row.put("status",conflict?"CONFLICT":duplicate?"DUPLICATE":"NEW");
                row.put("reason",conflict?"同一标识存在不同题名或多个候选":duplicate?"已存在或批次内重复":matched?"匹配公开题录，加入个人收藏":"仅加入私人库");
                if (conflict||duplicate) continue;
                batch.put(key,c.title());newCount++;
                if (!confirm) continue;
                if (matched) db.update("INSERT INTO library_favorite(user_id,work_id,saved_at) VALUES(?,?,?)",owner,work,Db.now());
                else db.update("""
                    INSERT INTO lab_import(id,user_id,match_key,title,doi,author_text,publication_year,import_format,original_text,created_at)
                    VALUES(?,?,?,?,?,?,?,?,?,?)
                    """,Db.id(),owner,key,c.title(),c.doi(),c.authors(),c.year(),format,source,Db.now());
                added++;
            } catch (ApiException invalid) {
                row.put("status","FAILED");row.put("reason",invalid.getMessage());row.put("title",source.substring(0,Math.min(80,source.length())));
            }
        }
        return Map.of("items",results,"newCount",newCount,"added",added);
    }
}
