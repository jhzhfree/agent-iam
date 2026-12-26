package io.agentiam;

import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/admin/applications/{app}/groups")
public class ApplicationGroups {
    private final Api api;

    ApplicationGroups(Api api) { this.api = api; }

    private static ResponseStatusException conflict() {
        return new ResponseStatusException(HttpStatus.CONFLICT,"GROUP_CONFLICT");
    }

    @GetMapping
    Object list(@PathVariable UUID app) {
        return api.db.queryForList("""
            SELECT g.id,g.name,g.scopes,g.enabled,g.revision,g.directory_group_id,g.required_department,g.position_group_id,count(b.agent_id) AS members
            FROM application_group g LEFT JOIN binding b
              ON b.app_id=g.app_id AND b.group_id=g.id AND b.enabled
            WHERE g.app_id=? GROUP BY g.app_id,g.id ORDER BY g.name
            """,app);
    }

    @Transactional
    @PostMapping
    Object create(@PathVariable UUID app,@RequestBody Map<String,Object> body,
                  @AuthenticationPrincipal Jwt admin) {
        var rows=api.db.queryForList("""
            INSERT INTO application_group(app_id,id,name,scopes)
            SELECT id,?,?,? FROM application WHERE id=?
            ON CONFLICT DO NOTHING RETURNING id,name,scopes,enabled,revision
            """,UUID.randomUUID(),Api.name(body).strip(),Api.scopes(body),app);
        if(rows.isEmpty()) throw conflict();
        var row=rows.getFirst();
        api.audit("GROUP_CREATED",admin.getSubject(),app+":"+row.get("id"));
        return row;
    }

    record Update(Long revision,Boolean enabled,String scopes) {}

    @Transactional
    @PutMapping("/{group}")
    Object update(@PathVariable UUID app,@PathVariable UUID group,
                  @RequestBody Update body,@AuthenticationPrincipal Jwt admin) {
        if(body.revision()==null || body.revision()<1 || body.enabled()==null || body.scopes()==null)
            throw Api.bad();
        String scopes=Api.scopes(Map.of("scopes",body.scopes()));
        var rows=api.db.queryForList("""
            UPDATE application_group SET scopes=?,enabled=?,revision=revision+1
            WHERE app_id=? AND id=? AND revision=? AND (scopes<>? OR enabled<>?)
            RETURNING id,name,scopes,enabled,revision
            """,scopes,body.enabled(),app,group,body.revision(),scopes,body.enabled());
        if(rows.isEmpty()) throw conflict();
        var row=rows.getFirst();
        api.audit(body.enabled()?"GROUP_UPDATED":"GROUP_SUSPENDED",admin.getSubject(),
                  app+":"+group+":"+row.get("revision"));
        return row;
    }

    record Conditions(long revision,String department,UUID position,Long position_revision,boolean clear) {}

    @GetMapping("/positions")
    Object positions(@PathVariable UUID app){
        api.one("SELECT id FROM application WHERE id=?",app);
        return api.db.queryForList("SELECT id,display_name,external_id,revision FROM directory_group ORDER BY display_name,id");
    }

    @GetMapping("/{group}/eligibility")
    List<Map<String,Object>> eligibility(@PathVariable UUID app,@PathVariable UUID group){
        return api.db.queryForList("""
            SELECT r.agent_id,a.name,r.eligibility FROM role_eligibility r
            JOIN agent a ON a.id=r.agent_id WHERE r.app_id=? AND r.group_id=? ORDER BY a.name,r.agent_id
            """,app,group);
    }

    @PutMapping("/{group}/conditions")
    @Transactional
    Object conditions(@PathVariable UUID app,@PathVariable UUID group,@RequestBody Conditions c,
                      @AuthenticationPrincipal Jwt admin){
        String dept=c.department()==null?null:c.department().strip();
        if(dept!=null&&dept.isEmpty())dept=null;
        if(c.revision()<1||(dept!=null&&dept.length()>128)||c.clear()!=(dept==null&&c.position()==null))
            throw Api.bad();
        if(c.position()!=null){
            var position=api.one("SELECT revision FROM directory_group WHERE id=? FOR SHARE",c.position());
            if(!position.get("revision").equals(c.position_revision()))throw conflict();
        }
        var rows=api.db.queryForList("""
            UPDATE application_group SET required_department=?,position_group_id=?,revision=revision+1
            WHERE app_id=? AND id=? AND revision=?
              AND (required_department IS DISTINCT FROM ? OR position_group_id IS DISTINCT FROM ?)
            RETURNING revision
            """,dept,c.position(),app,group,c.revision(),dept,c.position());
        if(rows.isEmpty())throw conflict();
        api.audit(c.clear()?"ROLE_CONDITIONS_CLEARED":"ROLE_CONDITIONS_UPDATED",admin.getSubject(),
            app+":"+group+":"+rows.getFirst().get("revision"));
        return rows.getFirst();
    }

    record Assignment(Long assignment_revision,Long group_revision) {}

    @Transactional
    @PutMapping("/{group}/members/{agent}")
    Object assign(@PathVariable UUID app,@PathVariable UUID group,@PathVariable UUID agent,
                  @RequestBody Assignment body,@AuthenticationPrincipal Jwt admin) {
        if(body.assignment_revision()==null || body.assignment_revision()<0 ||
           body.group_revision()==null || body.group_revision()<1) throw Api.bad();
        var groups=api.db.queryForList("""
            SELECT scopes FROM application_group
            WHERE app_id=? AND id=? AND revision=? AND enabled FOR SHARE
            """,app,group,body.group_revision());
        if(groups.isEmpty()) throw conflict();
        var rows=api.db.queryForList("""
            UPDATE binding SET group_id=?,assignment_revision=assignment_revision+1
            WHERE app_id=? AND agent_id=? AND enabled AND assignment_revision=?
              AND group_id IS DISTINCT FROM ?
              AND string_to_array(scopes,' ') && string_to_array(?,' ')
            RETURNING group_id,agent_id,app_id,assignment_revision
            """,group,app,agent,body.assignment_revision(),group,groups.getFirst().get("scopes"));
        if(rows.isEmpty()) throw conflict();
        var row=rows.getFirst();
        api.audit("GROUP_ASSIGNED",admin.getSubject(),app+":"+group+":"+agent+":"+row.get("assignment_revision"));
        return row;
    }

    // The same ceiling applies to issuance and verification, including non-proxy scopes.
    static void restrict(Map<String,Object> grant) {
        if(grant.get("group_id")==null) return;
        if(!Boolean.TRUE.equals(grant.get("group_enabled"))) throw Api.denied();
        var scopes=new TreeSet<>(Api.scopeSet(Api.str(grant,"scopes")));
        scopes.retainAll(Api.scopeSet(Api.str(grant,"group_scopes")));
        if(scopes.isEmpty()) throw Api.denied();
        grant.put("scopes",String.join(" ",scopes));
    }
}
