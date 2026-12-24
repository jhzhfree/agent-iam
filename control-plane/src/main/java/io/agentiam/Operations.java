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
