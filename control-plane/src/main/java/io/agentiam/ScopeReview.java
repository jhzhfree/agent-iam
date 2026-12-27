package io.agentiam;

import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/admin/certification/{app}/scope-reviews")
public class ScopeReview {
    private final Api api;
    ScopeReview(Api api){this.api=api;}
    record Request(UUID agent,String scope,String stamp,String ticket){}
    record Decision(String action){}

    @GetMapping
    List<Map<String,Object>> list(@PathVariable UUID app,@AuthenticationPrincipal Jwt admin){
        return api.db.queryForList("""
            SELECT r.id,r.agent_id,r.stamp,r.scope,r.ticket,r.requester,r.reviewer,r.requested_at,r.expires_at,
                   r.requester=? AS mine,r.stamp=q.stamp AS unchanged,
                   r.scope=ANY(string_to_array(q.scopes,' ')) AS declared,
                   CASE WHEN r.state='PENDING' AND r.expires_at<=now() THEN 'EXPIRED' ELSE r.state END AS state
            FROM scope_review r JOIN certification_queue q USING(app_id,agent_id)
            WHERE r.app_id=? ORDER BY (r.state='PENDING' AND r.expires_at>now()) DESC,r.requested_at DESC
            LIMIT 200
            """,admin.getSubject(),app);
    }

    @PostMapping
    @Transactional
    Object submit(@PathVariable UUID app,@RequestBody Request req,@AuthenticationPrincipal Jwt admin){
        if(req.agent()==null||req.scope()==null||!req.scope().matches("proxy:(api|mcp):[a-z][a-z0-9_-]{0,62}")
            ||req.ticket()==null||!req.ticket().matches("[a-zA-Z0-9_.:-]{1,128}"))throw Api.bad();
        remaining(app,req.agent(),req.scope(),req.stamp());
        api.db.update("""
            UPDATE scope_review SET state='EXPIRED' WHERE app_id=? AND agent_id=? AND scope=?
            AND state='PENDING' AND expires_at<=clock_timestamp()
            """,app,req.agent(),req.scope());
        UUID id=UUID.randomUUID();
        if(api.db.update("""
            INSERT INTO scope_review(id,app_id,agent_id,scope,stamp,ticket,requester)
            VALUES(?,?,?,?,?,?,?) ON CONFLICT DO NOTHING
            """,id,app,req.agent(),req.scope(),req.stamp(),req.ticket(),admin.getSubject())!=1)throw conflict();
        api.audit("SCOPE_REQUESTED",admin.getSubject(),id+":"+app+":"+req.agent()+":"+req.scope()+":"+req.ticket());
        return Map.of("id",id,"state","PENDING");
    }

    private Set<String> remaining(UUID app,UUID agent,String scope,String stamp){
        // Removing one side of a separation rule could silently unlock the other side.
        var result=api.db.queryForList("""
            SELECT q.scopes FROM certification_queue q JOIN binding b USING(app_id,agent_id)
            WHERE q.app_id=? AND q.agent_id=? AND q.stamp=? AND q.enabled
            AND NOT EXISTS(SELECT FROM separation_rule WHERE app_id=q.app_id AND ? IN (first_scope,second_scope))
            FOR UPDATE OF b
            """,String.class,app,agent,stamp,scope);
        if(result.isEmpty())throw conflict();
        var keep=new TreeSet<>(Api.scopeSet(result.getFirst()));
        if(!keep.remove(scope)||keep.isEmpty())throw conflict();
        return keep;
    }

    @PostMapping("/{id}")
    @Transactional
    Object decide(@PathVariable UUID app,@PathVariable UUID id,@RequestBody Decision decision,
                  @AuthenticationPrincipal Jwt admin){
        String actor=admin.getSubject();
        String state=switch(Objects.toString(decision.action(),"")){
            case "APPROVE" -> "REMOVED";
            case "REJECT" -> "REJECTED";
            case "CANCEL" -> "CANCELLED";
            default -> throw Api.bad();
        };
        var rows=api.db.queryForList("""
            UPDATE scope_review SET state=?,reviewer=?,decided_at=clock_timestamp()
            WHERE app_id=? AND id=? AND state='PENDING' AND expires_at>clock_timestamp()
              AND (requester=?)=? RETURNING agent_id,scope,stamp
            """,state,actor,app,id,actor,state.equals("CANCELLED"));
        if(rows.size()!=1)throw conflict();
        var row=rows.getFirst();
        UUID agent=(UUID)row.get("agent_id");
        String scope=(String)row.get("scope");
        int revoked=0;
        if(state.equals("REMOVED")){
            api.db.execute("LOCK TABLE separation_rule IN SHARE MODE");
            api.one("SELECT scopes FROM binding WHERE app_id=? AND agent_id=? FOR UPDATE",app,agent);
            var keep=remaining(app,agent,scope,(String)row.get("stamp"));
            if(api.db.update("UPDATE binding SET scopes=? WHERE app_id=? AND agent_id=?",
                    String.join(" ",keep),app,agent)!=1)throw conflict();
            revoked=api.db.update("""
                UPDATE task_delegation d SET revoked=true FROM protection_scope p
                WHERE d.protection_id=p.id AND p.app_id=? AND p.agent_id=? AND p.scope=? AND NOT d.revoked
                """,app,agent,scope);
            if(!Boolean.TRUE.equals(api.db.queryForObject("""
                SELECT NOT (?=ANY(string_to_array(scopes,' '))) FROM binding WHERE app_id=? AND agent_id=?
                """,Boolean.class,scope,app,agent)))throw conflict();
        }
        api.audit("SCOPE_"+state,actor,id+":"+app+":"+agent+":"+scope);
        return Map.of("state",state,"delegations_revoked",revoked);
    }
    private static ResponseStatusException conflict(){return new ResponseStatusException(HttpStatus.CONFLICT);}
}
