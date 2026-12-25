package io.agentiam;

import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/admin/applications/{app}/coverage")
public class Coverage {
    private final Api api;
    Coverage(Api api){this.api=api;}

    record Entry(UUID agent_id,String scope,String execution_mode,String route_hash,
                 Boolean bypass_risk,String reference,Long revision){}

    @GetMapping
    Map<String,Object> report(@PathVariable UUID app){
        var rows=api.db.queryForList("""
            SELECT c.*,a.name agent_name FROM route_coverage c JOIN agent a ON a.id=c.agent_id
            WHERE c.app_id=? ORDER BY c.scope,c.agent_id
            """,app);
        long expected=rows.stream().filter(r->Boolean.TRUE.equals(r.get("required"))).count();
        long verified=rows.stream().filter(r->"VERIFIED".equals(r.get("finding"))).count();
        return Map.of("required",expected,"verified",verified,"extra",rows.size()-expected,"items",rows);
    }

    @Transactional
    @PutMapping
    Object save(@PathVariable UUID app,@RequestBody Entry e,@AuthenticationPrincipal Jwt admin){
        return apply(app,e,admin,false);
    }

    private Object apply(UUID app,Entry e,Jwt admin,boolean reviewed){
        if(e.agent_id()==null || e.scope()==null || !GatewayAccess.ROUTE.matcher(e.scope()).matches() ||
           !("autonomous".equals(e.execution_mode())||"on_behalf_of".equals(e.execution_mode())) ||
           (e.route_hash()!=null&&!e.route_hash().matches("[0-9a-f]{64}")) ||
           e.reference()==null || !e.reference().matches("[a-zA-Z0-9_.:-]{1,128}") ||
           e.bypass_risk()==null || e.revision()==null || e.revision()<0)throw Api.bad();
        api.one("SELECT id FROM application WHERE id=?",app);
        api.one("SELECT id FROM agent WHERE id=?",e.agent_id());
        var rows=e.revision()==0?api.db.queryForList("""
            INSERT INTO required_route(app_id,agent_id,scope,execution_mode,route_hash,bypass_risk,reference,updated_by)
            VALUES (?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING RETURNING revision
            """,app,e.agent_id(),e.scope(),e.execution_mode(),e.route_hash(),e.bypass_risk(),e.reference(),admin.getSubject()):
            api.db.queryForList("""
            UPDATE required_route SET execution_mode=?,route_hash=?,bypass_risk=?,reference=?,updated_by=?,
              updated_at=clock_timestamp(),revision=revision+1,managed=managed OR ?
            WHERE app_id=? AND agent_id=? AND scope=? AND revision=? AND (NOT managed OR ? OR ?) RETURNING revision
            """,e.execution_mode(),e.route_hash(),e.bypass_risk(),e.reference(),admin.getSubject(),reviewed,
            app,e.agent_id(),e.scope(),e.revision(),reviewed,e.bypass_risk());
        if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.CONFLICT);
        // A reported bypass or changed baseline must not reuse an earlier attestation.
        if(e.bypass_risk()||e.revision()>0)
            api.db.update("""
                UPDATE protection_scope SET valid_until=clock_timestamp()
                WHERE app_id=? AND agent_id=? AND scope=? AND valid_until>clock_timestamp()
                """,app,e.agent_id(),e.scope());
        api.audit("COVERAGE_REQUIRED",admin.getSubject(),app+":"+e.agent_id()+":"+e.scope()+":"+
            rows.getFirst().get("revision")+":"+e.reference()+":"+e.bypass_risk());
        return rows.getFirst();
    }

    @GetMapping("/releases")
    Object history(@PathVariable UUID app,@RequestParam UUID agent,@RequestParam String scope){
        var baseline=api.one("""
            SELECT revision,execution_mode,route_hash,managed,bypass_risk FROM required_route
            WHERE app_id=? AND agent_id=? AND scope=?
            """,app,agent,scope);
        return Map.of("baseline",baseline,"items",api.db.queryForList("""
            SELECT * FROM route_release WHERE app_id=? AND agent_id=? AND scope=?
            ORDER BY created_at DESC LIMIT 30
            """,app,agent,scope));
    }

    @PostMapping("/releases")
    @Transactional
    Object propose(@PathVariable UUID app,@RequestBody Entry e,@AuthenticationPrincipal Jwt admin){
        if(!Boolean.FALSE.equals(e.bypass_risk()) || e.route_hash()==null ||
            !e.route_hash().matches("[0-9a-f]{64}") || e.reference()==null ||
            !e.reference().matches("[a-zA-Z0-9_.:-]{1,128}") ||
            !("autonomous".equals(e.execution_mode())||"on_behalf_of".equals(e.execution_mode())))throw Api.bad();
        var id=UUID.randomUUID();
        int n=api.db.update("""
            INSERT INTO route_release(id,app_id,agent_id,scope,base_revision,old_mode,old_hash,
                execution_mode,route_hash,reference,proposer)
            SELECT ?,app_id,agent_id,scope,revision,execution_mode,route_hash,?,?,?,?
            FROM required_route WHERE app_id=? AND agent_id=? AND scope=? AND revision=?
            ON CONFLICT DO NOTHING
            """,id,e.execution_mode(),e.route_hash(),e.reference(),admin.getSubject(),
            app,e.agent_id(),e.scope(),e.revision());
        if(n!=1)throw new ResponseStatusException(HttpStatus.CONFLICT);
        api.audit("RELEASE_PROPOSED",admin.getSubject(),id.toString());
        return Map.of("id",id);
    }

    @PostMapping("/releases/{id}/{action}")
    @Transactional
    Object decide(@PathVariable UUID app,@PathVariable UUID id,@PathVariable String action,
                  @AuthenticationPrincipal Jwt admin){
        var row=api.one("SELECT * FROM route_release WHERE app_id=? AND id=? AND state='PENDING' FOR UPDATE",app,id);
        String state=switch(action){
            case "approve" -> "APPROVED";
            case "reject" -> "REJECTED";
            case "withdraw" -> "WITHDRAWN";
            default -> throw Api.bad();
        };
        if(admin.getSubject().equals(row.get("proposer"))!=action.equals("withdraw"))throw Api.denied();
        if(action.equals("approve")){
            apply(app,new Entry((UUID)row.get("agent_id"),(String)row.get("scope"),
                (String)row.get("execution_mode"),(String)row.get("route_hash"),false,
                (String)row.get("reference"),(Long)row.get("base_revision")),admin,true);
        }
        api.db.update("UPDATE route_release SET state=?,reviewer=?,decided_at=now() WHERE id=?",state,admin.getSubject(),id);
        api.audit("RELEASE_"+state,admin.getSubject(),id.toString());
        return Map.of("state",state);
    }
}
