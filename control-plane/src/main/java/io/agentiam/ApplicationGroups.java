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
            SELECT g.id,g.name,g.scopes,g.enabled,g.revision,g.directory_group_id,g.required_department,g.position_group_id,count(b.agent_id) AS members,
                   EXISTS(SELECT FROM role_review r WHERE r.app_id=g.app_id AND r.group_id=g.id) AS pending_review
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
        return api.db.queryForList(IMPACT_QUERY + """
            SELECT agent_id,name,eligibility,review_id,proposed FROM impact ORDER BY name,agent_id
            """,app,group);
    }

    private static final String IMPACT_QUERY="""
        WITH impact AS (
            SELECT r.agent_id,a.name,r.eligibility,q.id AS review_id,
                   CASE WHEN q.id IS NOT NULL THEN
                     role_check(q.department,q.position_id,u.id,u.active,u.department,u.revision)
                   END AS proposed,b.owner_id,b.assignment_revision,b.enabled,b.scopes,u.revision AS employee_revision
            FROM role_eligibility r
            JOIN binding b ON b.app_id=r.app_id AND b.agent_id=r.agent_id
            LEFT JOIN directory_user u ON u.id=b.owner_id
            LEFT JOIN role_review q ON q.app_id=r.app_id AND q.group_id=r.group_id
            JOIN agent a ON a.id=r.agent_id WHERE r.app_id=? AND r.group_id=?
        )
        """;

    // Include the request ID even for an empty group. Never expose owner or scope data.
    private static final String PREVIEW_QUERY=IMPACT_QUERY+"""
        , snapshot AS (
          SELECT encode(sha256(convert_to(jsonb_build_array(CAST(? AS uuid),
                   jsonb_agg(to_jsonb(i) ORDER BY agent_id))::text,'UTF8')),'hex') AS stamp
          FROM impact i
        )
        """;

    @GetMapping("/{group}/conditions/{id}/preview")
    Preview preview(@PathVariable UUID app,@PathVariable UUID group,@PathVariable UUID id){
        var rows=api.db.queryForList(PREVIEW_QUERY+"""
            SELECT s.stamp,i.agent_id,i.name,i.eligibility,i.review_id,i.proposed
            FROM snapshot s LEFT JOIN impact i ON true
            WHERE EXISTS (SELECT FROM role_review WHERE app_id=? AND group_id=? AND id=?)
            ORDER BY i.name,i.agent_id
            """,app,group,id,app,group,id);
        if(rows.isEmpty())throw conflict();
        String stamp=(String)rows.getFirst().get("stamp");
        rows.forEach(row->row.remove("stamp"));
        return new Preview(stamp,rows.getFirst().get("agent_id")==null?List.of():rows);
    }

    record Preview(String stamp,List<Map<String,Object>> rows) {}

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
        var locked=api.db.queryForList("""
            SELECT id,required_department,position_group_id FROM application_group WHERE app_id=? AND id=? AND revision=?
              AND (required_department IS DISTINCT FROM ? OR position_group_id IS DISTINCT FROM ?)
            FOR UPDATE
            """,app,group,c.revision(),dept,c.position());
        if(locked.isEmpty())throw conflict();
        // Expiry is enforced by the live view even before the next submission.
        api.db.update("""
            UPDATE role_review_record SET outcome='EXPIRED',decided_at=created_at+interval '72 hours'
            WHERE app_id=? AND group_id=? AND outcome IS NULL
              AND created_at+interval '72 hours'<=statement_timestamp()
            """,app,group);
        var prior=locked.getFirst();
        UUID id=UUID.randomUUID();
        if(api.db.update("""
            INSERT INTO role_review_record(app_id,group_id,id,revision,department,position_id,position_revision,
                                           requester,prior_department,prior_position,baseline_known)
            VALUES(?,?,?,?,?,?,?,?,?,?,true) ON CONFLICT DO NOTHING
            """,app,group,id,c.revision(),dept,c.position(),c.position_revision(),admin.getSubject(),
            prior.get("required_department"),prior.get("position_group_id"))!=1)throw conflict();
        api.audit("ROLE_CHANGE_REQUESTED",admin.getSubject(),app+":"+group+":"+id);
        return Map.of("pending",id,"revision",c.revision());
    }

    @GetMapping("/{group}/conditions")
    List<Map<String,Object>> pending(@PathVariable UUID app,@PathVariable UUID group,@AuthenticationPrincipal Jwt admin){
        return api.db.queryForList("""
            SELECT r.*,r.requester=? AS mine FROM role_review r JOIN application_group g ON g.id=r.group_id AND g.app_id=r.app_id
            WHERE g.app_id=? AND g.id=?
            """,admin.getSubject(),app,group);
    }

    @GetMapping("/{group}/conditions/history")
    List<Map<String,Object>> history(@PathVariable UUID app,@PathVariable UUID group){
        return api.db.queryForList("""
            SELECT id,revision,created_at,requester,prior_department,prior_position,baseline_known,
                   department,position_id,decided_by,coalesce(outcome,'EXPIRED') AS outcome,
                   coalesce(decided_at,created_at+interval '72 hours') AS completed_at
            FROM role_review_record WHERE app_id=? AND group_id=?
              AND (outcome IS NOT NULL OR created_at+interval '72 hours'<=statement_timestamp())
            ORDER BY completed_at DESC,id DESC LIMIT 50
            """,app,group);
    }

    record Decision(Boolean approve,String stamp) {}

    @PostMapping("/{group}/conditions/{id}")
    @Transactional
    Object decide(@PathVariable UUID app,@PathVariable UUID group,@PathVariable UUID id,
                  @RequestBody Decision decision,@AuthenticationPrincipal Jwt admin){
        if(decision.approve()==null)throw Api.bad();
        var pending=api.db.queryForList("""
            SELECT r.* FROM role_review r JOIN application_group g ON g.id=r.group_id AND g.app_id=r.app_id
            WHERE g.app_id=? AND g.id=? AND r.id=? FOR UPDATE OF r
            """,app,group,id);
        if(pending.isEmpty())throw conflict();
        var r=pending.getFirst();
        boolean mine=admin.getSubject().equals(r.get("requester"));
        String event=mine?"ROLE_CHANGE_WITHDRAWN":"ROLE_CHANGE_REJECTED";
        if(decision.approve()){
            if(mine||decision.stamp()==null)throw conflict();
            if(r.get("position_id")!=null && api.db.queryForList("""
                SELECT id FROM directory_group WHERE id=? AND revision=? FOR SHARE
                """,r.get("position_id"),r.get("position_revision")).isEmpty())throw conflict();
            if(api.db.update(PREVIEW_QUERY+"""
                UPDATE application_group SET required_department=?,position_group_id=?,revision=revision+1
                WHERE app_id=? AND id=? AND revision=?
                    AND EXISTS (SELECT FROM role_review WHERE id=?) AND (SELECT stamp FROM snapshot)=?
                """,app,group,id,r.get("department"),r.get("position_id"),app,group,r.get("revision"),id,decision.stamp())!=1)throw conflict();
            event="ROLE_CHANGE_APPROVED";
        }
        String outcome=event.substring("ROLE_CHANGE_".length());
        if(api.db.update("""
            UPDATE role_review_record SET outcome=?,decided_by=?,decided_at=statement_timestamp(),preview_stamp=?
            WHERE id=? AND outcome IS NULL AND created_at+interval '72 hours'>statement_timestamp()
            """,outcome,admin.getSubject(),decision.approve()?decision.stamp():null,id)!=1)throw conflict();
        api.audit(event,admin.getSubject(),app+":"+group+":"+id);
        return Map.of("event",event);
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
