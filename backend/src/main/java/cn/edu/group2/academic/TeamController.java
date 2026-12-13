package cn.edu.group2.academic;

import java.util.*;
import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.annotation.Transactional;

@RestController
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="app.teams.enabled",matchIfMissing=true)
@RequestMapping("/api/teams")
public class TeamController {
    private final CollaborationService service;
    private final AuthService auth;
    private final Db db;

    TeamController(CollaborationService service,AuthService auth,Db db){this.service=service;this.auth=auth;this.db=db;}
    @ModelAttribute void headers(HttpServletResponse response){response.setHeader("Cache-Control","private, no-store");}
    record Team(@NotBlank @Size(max=120) String title,@Size(max=600) String summary,Boolean discoverable,String dataset){}
    record Change(@NotBlank String action,@NotNull Long version,@Size(max=80) String username,String access,
                  @Size(max=100) List<String> workIds,Long revision,@Size(max=100) String section,
                  String workId,@Size(max=5000) String content,@Size(max=10) String due,String entryId) {
        public Change {section=Objects.toString(section,"").strip();}
    }
    @GetMapping Object groups(HttpServletRequest req,@RequestParam String dataset) {
        return service.groups(auth.require(req).id(),dataset);
    }
    @PostMapping Object create(HttpServletRequest req,@RequestBody @Valid Team team){
        return service.create(auth.require(req).id(),team.dataset(),team.title(),Objects.toString(team.summary(),""),Boolean.TRUE.equals(team.discoverable()));
    }
    @GetMapping("/{id}") Object read(@PathVariable String id,HttpServletRequest req){
        return service.read(id,auth.require(req).id());
    }
    @PostMapping("/{id}") Object modify(@PathVariable String id,@RequestBody @Valid Change c,HttpServletRequest req){
        return service.change(id,auth.require(req).id(),c);
    }
    @DeleteMapping("/{id}") @Transactional
    Object dissolve(@PathVariable String id,@RequestParam long version,HttpServletRequest req){
        if(db.update("DELETE FROM research_team WHERE id=? AND owner_id=? AND version=?",id,auth.require(req).id(),version)!=1)
            throw ApiException.conflict("仅组长可按当前版本解散课题组");
        return Map.of("removed",true);
    }
}
