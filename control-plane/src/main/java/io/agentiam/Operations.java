package io.agentiam;

import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/admin/operations")
public class Operations {
    private final Api api;
    Operations(Api api) { this.api = api; }

    @GetMapping("/workloads")
    List<Map<String,Object>> workloads() {
        return api.db.queryForList("""
            SELECT b.agent_id,b.app_id,a.name AS application,g.name AS agent
            FROM binding b JOIN agent g ON g.id=b.agent_id JOIN application a ON a.id=b.app_id
            WHERE b.enabled AND a.enabled AND g.enabled AND (b.valid_until IS NULL OR b.valid_until>now())
            ORDER BY a.name,g.name,b.app_id,b.agent_id
            """);
    }

    // Use the same DPoP and directory/group restrictions as protection registration.
    // Return a minimal projection, never raw grant data, keys or binding epochs.
    @GetMapping("/onboarding")
    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    Map<String,Object> onboarding(@RequestParam UUID app,@RequestParam UUID agent) {
        var grant=api.grant(agent,app,"DPOP");
        var scopes=new TreeSet<>(Api.scopeSet(Api.str(grant,"scopes")));
        scopes.removeIf(scope->!GatewayAccess.ROUTE.matcher(scope).matches());
        var routes=api.db.queryForList("""
            SELECT g.scope,g.enabled,g.require_dpop,c.required,c.finding,c.expected_mode
            FROM gateway_access g LEFT JOIN route_coverage c
              ON c.app_id=g.app_id AND c.agent_id=? AND c.scope=g.scope
            WHERE g.app_id=? ORDER BY g.scope
            """,agent,app);
        routes.removeIf(row->!scopes.contains(row.get("scope")));
        return Map.of("app_id",app,"agent_id",agent,"local_subject",grant.get("local_subject"),
            "audience",grant.get("resource"),"owner_linked",grant.get("owner_id")!=null,
            "scopes",scopes,"routes",routes);
    }

    @GetMapping("/eac-inbox")
    Map<String,Object> eacInbox() {
        return EacInbox.read(api.json,System.getenv("IAM_EAC_INBOX_URL"),System.getenv("IAM_EAC_INBOX_TOKEN_FILE"));
    }

    @GetMapping("/gateway-inbox")
    Map<String,Object> gatewayInbox() {
        var counts=HoldReporter.inbox(api);
        return Map.of("available",!counts.isEmpty(),"counts",counts);
    }

    @GetMapping("/overview")
    Map<String,Object> overview(@AuthenticationPrincipal Jwt admin) {
        var gateway=HoldReporter.overview(api);
        var iam=api.db.queryForMap("""
            SELECT now() AS sampled_at,
              (SELECT count(*) FROM audit_event WHERE event_type='AUTHENTICATION_DENIED'
                 AND created_at BETWEEN now()-interval '24 hours' AND now()) AS denied,
              count(*) FILTER(WHERE state='PENDING' AND expires_at>now()) AS pending,
              count(*) FILTER(WHERE state='PENDING' AND expires_at>now() AND requested_by<>?) AS actionable,
              count(*) FILTER(WHERE state='PENDING' AND expires_at>now()
                AND expires_at<=now()+interval '5 minutes') AS urgent,
              count(*) FILTER(WHERE state='REVOKED' AND reviewed_at BETWEEN now()-interval '24 hours' AND now()
                AND (keycloak_sync IS DISTINCT FROM 'OK' OR gateway_receipt='PENDING')) AS sync_issues
            FROM revocation_review
            """,admin.getSubject());
        return Map.of("iam",iam,"gateway",gateway,"gateway_available",!gateway.isEmpty());
    }

    @GetMapping
    List<Map<String,Object>> list(){
        return api.db.queryForList("""
            SELECT c.app_id,c.agent_id,c.scope,c.finding,c.required,c.valid_until,c.expected_mode,
                   a.name AS application,g.name AS agent,r.assignee,r.ticket,r.updated_at,
                   coalesce(r.revision,0) AS revision,
                   CASE WHEN r.closed=false THEN 'OPEN'
                        WHEN c.required AND c.finding<>'VERIFIED' THEN 'TODO'
                        ELSE 'DONE' END AS state
            FROM route_coverage c JOIN application a ON a.id=c.app_id
            JOIN agent g ON g.id=c.agent_id LEFT JOIN route_review r USING(app_id,agent_id,scope)
            ORDER BY (c.finding='BYPASS') DESC, (c.finding='EXPIRED') DESC,
                     c.scope,c.app_id,c.agent_id
            """);
    }

    @GetMapping("/history")
    List<Map<String,Object>> history(@RequestParam UUID app, @RequestParam UUID agent, @RequestParam String scope){
        if(!GatewayAccess.ROUTE.matcher(scope).matches())throw Api.bad();
        String prefix=app+":"+agent+":"+scope+":";
        // Preserve registration links after protection_scope is replaced. Never return raw audit targets.
        return api.db.queryForList("""
            WITH registrations AS (
                SELECT id,split_part(target,':',1) AS registration
                FROM audit_event WHERE event_type='SCOPE_REGISTERED'
                  AND starts_with(substr(target,38),?)
            ), actions AS (
                SELECT id,event_type,actor,created_at,
                    CASE WHEN event_type IN ('ROUTE_CLAIM','ROUTE_CLOSE') THEN substr(target,?) END AS detail
                FROM audit_event
                WHERE (event_type IN ('ROUTE_CLAIM','ROUTE_CLOSE','COVERAGE_REQUIRED') AND starts_with(target,?))
                   OR id IN (SELECT id FROM registrations)
                   OR (event_type='SCOPE_ATTESTED' AND split_part(target,':',1) IN (SELECT registration FROM registrations))
                ORDER BY id DESC LIMIT 30
            ), authorizations AS (
                SELECT id,event_type,actor,created_at,split_part(target,':',5) AS detail
                FROM audit_event WHERE event_type='GATEWAY_AUTHORIZED' AND actor=? AND starts_with(target,?)
                ORDER BY id DESC LIMIT 10
            )
            SELECT * FROM actions UNION ALL SELECT * FROM authorizations ORDER BY id DESC
            """,agent+":"+app+":"+scope+":",prefix.length()+1,prefix,agent.toString(),app+":"+scope+":");
    }

    record Action(UUID app_id, UUID agent_id, String scope, Long revision, String action, String ticket){}

    @PostMapping
    @Transactional
    Object update(@RequestBody Action x,@AuthenticationPrincipal Jwt admin){
        if(x.app_id()==null || x.agent_id()==null || x.scope()==null || x.revision()==null ||
           x.revision()<0 || x.ticket()==null || !x.ticket().matches("[a-zA-Z0-9_.:-]{1,128}"))
            throw Api.bad();
        String actor=admin.getSubject();
        int changed;
        if("CLAIM".equals(x.action())){
            changed=api.db.update("""
                INSERT INTO route_review(app_id,agent_id,scope,assignee,ticket)
                SELECT app_id,agent_id,scope,?,? FROM route_coverage
                WHERE app_id=? AND agent_id=? AND scope=? AND required AND finding<>'VERIFIED'
                AND (?=0 OR EXISTS (SELECT 1 FROM route_review r WHERE r.app_id=route_coverage.app_id
                    AND r.agent_id=route_coverage.agent_id AND r.scope=route_coverage.scope))
                ON CONFLICT (app_id,agent_id,scope) DO UPDATE SET
                  assignee=excluded.assignee,ticket=excluded.ticket,closed=false,
                  updated_at=now(),revision=route_review.revision+1
                WHERE route_review.closed AND route_review.revision=?
                """,actor,x.ticket(),x.app_id(),x.agent_id(),x.scope(),x.revision(),x.revision());
        }else if("CLOSE".equals(x.action())){
            changed=api.db.update("""
                UPDATE route_review r SET closed=true,updated_at=now(),revision=r.revision+1
                FROM route_coverage c WHERE r.app_id=? AND r.agent_id=? AND r.scope=?
                AND r.revision=? AND r.ticket=? AND NOT r.closed AND r.assignee<>?
                AND c.app_id=r.app_id AND c.agent_id=r.agent_id AND c.scope=r.scope AND c.finding='VERIFIED'
                """,x.app_id(),x.agent_id(),x.scope(),x.revision(),x.ticket(),actor);
        }else throw Api.bad();
        if(changed!=1)throw new ResponseStatusException(HttpStatus.CONFLICT);
        api.audit("ROUTE_"+x.action(),actor,x.app_id()+":"+x.agent_id()+":"+x.scope()+":"+x.ticket());
        return Map.of("revision",x.revision()+1);
    }
}
