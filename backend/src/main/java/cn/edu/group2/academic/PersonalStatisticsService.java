package cn.edu.group2.academic;

import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
public class PersonalStatisticsService {
    private final Db db;
    private final CatalogService catalog;
    private final InstitutionDirectoryService institutions;
    PersonalStatisticsService(Db db,CatalogService catalog,InstitutionDirectoryService institutions) {this.db=db;this.catalog=catalog;this.institutions=institutions;}

    // Confirmation is live authorization, not a historical claim about the selected catalog release.
    static final String CONFIRMED="""
        EXISTS(SELECT 1 FROM outcome_binding b JOIN app_user u ON u.id=b.user_id
          JOIN portal_binding p ON p.user_id=b.user_id AND p.scholar_id=b.scholar_id
          WHERE b.work_id=w.id AND b.scholar_id=? AND u.role='RESEARCHER')
        """;
    CatalogService.Filter filter(CatalogService.Query query,String scholar,String section) {
        var base=catalog.filter(query);var args=new ArrayList<>(base.args());
        String condition=CONFIRMED;
        if(section.equals("candidates")) {
            condition="EXISTS(SELECT 1 FROM contributor_revision c WHERE c.work_id=w.id AND c.revision=w.revision AND c.scholar_id=?) AND NOT ("+CONFIRMED+")";
            args.add(scholar);
        }
        args.add(scholar);
        return new CatalogService.Filter(base.sql()+" AND ("+condition+")",args);
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Object portal(String id,String section,int page,int size,Long revision) {
        if(!Set.of("confirmed","candidates").contains(section)) throw ApiException.bad("成果分区不合法");
        var scholar=db.one("""
            SELECT s.id,s.name,s.bio,s.simulated,s.institution_id,i.name AS institution_name,sp.orcid,sp.source_url
            FROM scholar s LEFT JOIN institution i ON i.id=s.institution_id LEFT JOIN scholar_profile sp ON sp.scholar_id=s.id WHERE s.id=?
            """,id);
        var query=catalog.query("","","","","",null,null,Boolean.TRUE.equals(scholar.get("simulated"))?"demo":"real","year",page,size,revision);
        String rawInstitution=Objects.toString(scholar.get("institutionId"),"");if(!rawInstitution.isBlank()) {String canonical=institutions.canonical(rawInstitution,query.revision());scholar.put("rawInstitutionId",rawInstitution);scholar.put("institutionId",canonical);scholar.put("canonicalInstitutionId",canonical);try {var institution=institutions.profile(canonical,query.revision());scholar.put("institutionName",institution.get("name"));scholar.put("institutionState",institution.get("state"));} catch(ApiException ex) {if(ex.status!=404) throw ex;scholar.put("institutionName","该目录版本尚未登记此机构");scholar.put("institutionState","UNAVAILABLE");}}
        var confirmed=filter(query,id,"confirmed");var candidates=filter(query,id,"candidates");
        var result=new LinkedHashMap<String,Object>();result.put("scholar",scholar);result.put("section",section);
        result.put("works",catalog.search(query,section.equals("confirmed")?confirmed:candidates));
        result.put("statistics",catalog.aggregate(query,confirmed));
        result.put("candidateTotal",db.count("SELECT COUNT(*) FROM work_revision w WHERE "+candidates.sql(),candidates.args().toArray()));
        result.put("confirmationAsOf",Db.now());
        result.put("cardPublished",db.count("SELECT COUNT(*) FROM desk_resume r JOIN portal_binding p ON p.user_id=r.user_id WHERE p.scholar_id=? AND r.published=TRUE",id)>0);
        result.put("notes","确认关系按当前有效科研身份、门户授权及成果关联计算；候选仅为来源署名，不代表已确认贡献。目录题录固定在所选版本，撤销关联立即影响分区和个人统计。私有标签、说明和申请材料不公开。");
        return result;
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Object mine(AuthService.Actor actor,String dataset) {
        if(!Set.of("USER","RESEARCHER").contains(actor.role())) throw ApiException.forbidden();
        // Do not accept a user ID: authentication selects the entire private scope.
        var query=catalog.query("","","","","",null,null,dataset,"year",0,20,null);
        var base=catalog.filter(query);var args=new ArrayList<>(base.args());args.add(actor.id());
        var own=new CatalogService.Filter(base.sql()+" AND EXISTS(SELECT 1 FROM outcome_binding b JOIN app_user u ON u.id=b.user_id JOIN portal_binding p ON p.user_id=b.user_id AND p.scholar_id=b.scholar_id WHERE b.work_id=w.id AND b.user_id=? AND u.role='RESEARCHER')",args);
        var result=new LinkedHashMap<String,Object>();result.put("outcomes",catalog.aggregate(query,own));
        result.put("applications",db.rows("SELECT kind,state,COUNT(*) AS count FROM claim WHERE user_id=? GROUP BY kind,state ORDER BY kind,state",actor.id()));
        result.put("applicationTotal",db.count("SELECT COUNT(*) FROM claim WHERE user_id=?",actor.id()));
        result.put("feedback",db.rows("SELECT state,COUNT(*) AS count FROM public_feedback WHERE user_id=? GROUP BY state ORDER BY state",actor.id()));
        result.put("generatedAt",Db.now());
        result.put("notes","成果按所选真实/模拟资料及当前有效确认关系去重；申请和反馈状态涵盖本人全部私有记录，不限成果数据集。引用未知不按零处理。");
        return result;
    }
}
