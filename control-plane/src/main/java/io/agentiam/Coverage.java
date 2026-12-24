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
              updated_at=clock_timestamp(),revision=revision+1
            WHERE app_id=? AND agent_id=? AND scope=? AND revision=? RETURNING revision
            """,e.execution_mode(),e.route_hash(),e.bypass_risk(),e.reference(),admin.getSubject(),
            app,e.agent_id(),e.scope(),e.revision());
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
}
