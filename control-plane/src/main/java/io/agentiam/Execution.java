package io.agentiam;

import java.util.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/execution")
public class Execution {
    private final Api api;
    Execution(Api api){this.api=api;}
    private static final String USER="on_behalf_of";
    private static boolean mode(String value){return USER.equals(value)||"autonomous".equals(value);}
    private static String reference(String value){
        if(value==null||!value.matches("[A-Za-z0-9_.:-]{1,128}"))throw Api.bad();
        return value;
    }

    record Scope(UUID agent_id,UUID app_id,String scope,String execution_mode,String route_hash,String workforce_client_id) {}
    record Evidence(Boolean proxy_allowed,Boolean direct_denied,Boolean policy_blocked,String evidence,int hours) {}
    record Mandate(UUID owner_id,String execution_id,String mandate,int minutes) {}

    @GetMapping("/scopes")
    Object list(@RequestParam UUID app_id){
        return api.db.queryForList("""
            SELECT *,CASE WHEN verified_by IS NULL THEN 'PENDING'
                          WHEN valid_until<=now() THEN 'EXPIRED' ELSE 'ATTESTED' END AS status
            FROM protection_scope WHERE app_id=? ORDER BY scope,agent_id
            """,app_id);
    }

    @Transactional
    @PostMapping("/scopes")
    Object register(@RequestBody Scope s,@AuthenticationPrincipal Jwt admin){
        if(!mode(s.execution_mode())||s.route_hash()==null||!s.route_hash().matches("[0-9a-f]{64}"))throw Api.bad();
        if(s.workforce_client_id()!=null){
            if(!USER.equals(s.execution_mode()))throw Api.bad();
            api.one("SELECT client_id FROM workforce_app WHERE client_id=? AND enabled FOR SHARE",s.workforce_client_id());
        }
        var g=api.grant(s.agent_id(),s.app_id(),"DPOP");
        if(!GatewayAccess.permits(s.scope(),Api.scopeSet(Api.str(g,"scopes")),"DPOP",true))throw Api.bad();
        UUID id=UUID.randomUUID();
        api.db.update("DELETE FROM protection_scope WHERE agent_id=? AND app_id=? AND scope=?",s.agent_id(),s.app_id(),s.scope());
        api.one("""
            INSERT INTO protection_scope(id,agent_id,app_id,scope,execution_mode,route_hash,registered_by,workforce_client_id)
            SELECT ?,?,?,?,?,?,?,? FROM gateway_access WHERE app_id=? AND scope=? AND enabled RETURNING id
            """,id,s.agent_id(),s.app_id(),s.scope(),s.execution_mode(),s.route_hash(),admin.getSubject(),s.workforce_client_id(),s.app_id(),s.scope());
        api.audit("SCOPE_REGISTERED",admin.getSubject(),id+":"+s.agent_id()+":"+s.app_id()+":"+s.scope()+":"+s.route_hash());
        return Map.of("id",id);
    }

    @Transactional
    @PostMapping("/scopes/{id}/attest")
    Object attest(@PathVariable UUID id,@RequestBody Evidence e,@AuthenticationPrincipal Jwt admin){
        if(!Boolean.TRUE.equals(e.proxy_allowed())||!Boolean.TRUE.equals(e.direct_denied())||
            !Boolean.TRUE.equals(e.policy_blocked())||e.hours()<1||e.hours()>720)throw Api.bad();
        var row=api.one("""
            UPDATE protection_scope SET verified_by=?,evidence=?,valid_until=now()+? * interval '1 hour'
            WHERE id=? AND registered_by<>? AND verified_by IS NULL RETURNING id,valid_until
            """,admin.getSubject(),reference(e.evidence()),e.hours(),id,admin.getSubject());
        api.audit("SCOPE_ATTESTED",admin.getSubject(),id+":"+e.evidence());
        return row;
    }

    @Transactional
    @PostMapping("/scopes/{id}/delegations")
    Object delegate(@PathVariable UUID id,@RequestBody Mandate d,@AuthenticationPrincipal Jwt admin){
        if(d.minutes()<1||d.minutes()>60||d.owner_id()==null)throw Api.bad();
        api.one("SELECT id FROM directory_user WHERE id=? AND active FOR SHARE",d.owner_id());
        api.one("""
            SELECT b.agent_id FROM protection_scope p JOIN binding b USING(agent_id,app_id)
            WHERE p.id=? FOR SHARE OF b
            """,id);
        var row=api.one("""
            INSERT INTO task_delegation(id,protection_id,owner_id,binding_epoch,assignment_revision,
              group_revision,execution_id,mandate,valid_until,workforce_revision,review_revision)
            SELECT ?,s.id,b.owner_id,b.binding_epoch,b.assignment_revision,g.revision,?,?,
              least(s.valid_until,b.valid_until,e.valid_until,now()+? * interval '1 minute'),e.revision,e.review_revision
            FROM protection_scope s JOIN binding b USING(agent_id,app_id)
            JOIN directory_user u ON u.id=b.owner_id
            JOIN workforce_identity w ON w.owner_id=u.id
            LEFT JOIN workforce_entitlement e ON e.client_id=s.workforce_client_id AND e.owner_id=u.id
            LEFT JOIN application_group g ON g.app_id=b.app_id AND g.id=b.group_id
            WHERE s.id=? AND s.execution_mode='on_behalf_of' AND s.valid_until>now()
              AND (s.workforce_client_id IS NULL OR e.owner_id IS NOT NULL)
              AND u.active AND b.enabled AND b.owner_id=?
              AND (b.valid_until IS NULL OR b.valid_until>clock_timestamp())
              AND s.scope=ANY(string_to_array(b.scopes,' '))
            ON CONFLICT DO NOTHING RETURNING id,valid_until
            """,UUID.randomUUID(),reference(d.execution_id()),reference(d.mandate()),d.minutes(),id,d.owner_id());
        api.audit("TASK_REQUESTED",admin.getSubject(),row.get("id")+":"+id+":"+d.owner_id()+":"+d.mandate());
        return row;
    }

    @Transactional
    @DeleteMapping("/delegations/{id}")
    Object revoke(@PathVariable UUID id,@AuthenticationPrincipal Jwt admin){
        var row=api.one("UPDATE task_delegation SET revoked=true WHERE id=? RETURNING id,owner_id",id);
        api.audit("TASK_REVOKED",admin.getSubject(),id+":"+row.get("owner_id"));
        return row;
    }

    static void check(Api api,UUID agent,UUID app,String scope,Map<String,Object> request,
                      Map<String,Object> binding,Map<String,Object> reply){
        String mode=Api.str(request,"execution_mode"),execution=reference(Api.str(request,"execution_id"));
        if(!mode(mode)||!(request.get("mandatory") instanceof Boolean required))throw Api.denied();
        // Only IAM resolves the owner and delegation from the authenticated binding.
        if(request.containsKey("on_behalf_of") || request.containsKey("delegation_id")
            || request.containsKey("delegation_ref"))throw Api.denied();
        var rows=api.db.queryForList("""
            SELECT *,valid_until>statement_timestamp() AS current_evidence FROM route_coverage
            WHERE agent_id=? AND app_id=? AND scope=?
            """,agent,app,scope);
        reply.put("execution_mode",mode);
        if(required||USER.equals(mode)||scope.startsWith("proxy:api:")||!rows.isEmpty()){
            if(rows.isEmpty()||!"DPOP".equals(reply.get("auth_method")))throw Api.denied();
            var s=rows.getFirst();
            if(Boolean.TRUE.equals(s.get("required"))&&!"VERIFIED".equals(s.get("finding")))throw Api.denied();
            if(!Boolean.TRUE.equals(s.get("current_evidence"))||!mode.equals(s.get("execution_mode"))
                ||!s.get("route_hash").equals(request.get("route_hash")))throw Api.denied();
            reply.put("protection_id",s.get("id"));
            if(USER.equals(mode)){
                var grant=api.one("""
                    SELECT id,owner_id FROM eligible_delegation WHERE protection_id=? AND execution_id=?
                      AND consented_at IS NOT NULL AND NOT revoked AND valid_until>now() AND owner_id=? AND binding_epoch=?
                      AND assignment_revision=? AND group_revision IS NOT DISTINCT FROM ?
                    """,s.get("id"),execution,binding.get("owner_id"),binding.get("binding_epoch"),
                    binding.get("assignment_revision"),binding.get("group_revision"));
                reply.put("on_behalf_of",grant.get("owner_id"));
                reply.put("delegation_id",grant.get("id"));
            }
        }
        api.audit("GATEWAY_AUTHORIZED",agent.toString(),app+":"+scope+":"+mode+":"+execution+":"+reply.get("delegation_id"));
    }
}
