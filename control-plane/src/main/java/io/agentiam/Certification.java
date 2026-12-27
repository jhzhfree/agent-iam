package io.agentiam;

import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/admin/certification")
public class Certification {
    private final Api api;
    private final FleetStatus fleet;
    Certification(Api api,FleetStatus fleet){this.api=api;this.fleet=fleet;}

    @GetMapping
    List<Map<String,Object>> applications(){
        return api.db.queryForList("""
            SELECT a.id,a.name,
                (SELECT count(*) FROM certification_sync j WHERE j.app_id=a.id AND j.completed_at IS NULL
                    AND j.next_attempt IS NULL) AS manual,
                (SELECT count(*) FROM certification_sync j WHERE j.app_id=a.id AND j.completed_at IS NULL
                    AND j.next_attempt IS NOT NULL) AS queued,
                count(q.agent_id) FILTER (WHERE q.state IN ('NEW','DUE','CHANGED') OR EXISTS (
                SELECT FROM separation_conflict c WHERE c.app_id=q.app_id AND c.agent_id=q.agent_id)) AS due
            FROM application a LEFT JOIN certification_queue q ON q.app_id=a.id
            GROUP BY a.id ORDER BY manual DESC,queued DESC,due DESC,a.name,a.id
            """);
    }

    // Count IAM decisions only. Execution identifiers and employee data stay server-side.
    @GetMapping("/{app}/usage")
    @Transactional(readOnly=true, timeout=15)
    List<Map<String,Object>> usage(@PathVariable UUID app) {
        return api.db.queryForList("""
            WITH activity AS (
              SELECT actor, split_part(target,':',2)||':'||split_part(target,':',3)||':'||
                     split_part(target,':',4) AS scope, split_part(target,':',5) AS mode,
                     count(*) AS decisions, max(created_at) AS last_seen
              FROM audit_event
              WHERE event_type='GATEWAY_AUTHORIZED' AND split_part(target,':',1)=?
                AND created_at BETWEEN statement_timestamp()-interval '720 hours' AND statement_timestamp()
              GROUP BY 1,2,3
            )
            SELECT r.agent_id,r.scope,r.expected_mode,statement_timestamp() AS sampled_at,
                   coalesce(a.decisions,0) AS decisions,a.last_seen,b.valid_until,
                   CASE WHEN NOT b.enabled THEN 'DISABLED'
                        WHEN b.valid_until<=statement_timestamp() THEN 'EXPIRED'
                        WHEN b.valid_until<=statement_timestamp()+interval '168 hours' THEN 'EXPIRING'
                        WHEN b.valid_until IS NULL THEN 'UNBOUNDED' ELSE 'ACTIVE' END AS lease,
                   CASE WHEN r.expected_mode IS NULL THEN 'UNKNOWN'
                        WHEN a.decisions IS NULL THEN 'NO_RECORD' ELSE 'OBSERVED' END AS activity
            FROM discovered_route r JOIN binding b USING(app_id,agent_id)
            LEFT JOIN activity a ON a.actor=r.agent_id::text AND a.scope=r.scope AND a.mode=r.expected_mode
            WHERE r.app_id=? AND r.declared
            ORDER BY r.agent_id,r.scope
            """,app.toString(),app);
    }

    @GetMapping("/{app}")
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Map<String,Object> inspect(@PathVariable UUID app){
        var members=api.db.queryForList("""
            SELECT agent_id,agent,enabled,scopes,valid_until,linked,role_name,role_scopes,eligibility,
                   reviewed_at,reviewer,ticket,due_at,stamp,state,
                   (SELECT string_agg(DISTINCT c.scope,' ' ORDER BY c.scope) FROM separation_conflict c
                    WHERE c.app_id=q.app_id AND c.agent_id=q.agent_id) AS blocked
            FROM certification_queue q WHERE app_id=? ORDER BY agent,agent_id
            """,app);
        var routes=api.db.queryForList("""
            SELECT r.*,a.name AS agent FROM discovered_route r LEFT JOIN agent a ON a.id=r.agent_id
            WHERE r.app_id=? ORDER BY a.name,r.agent_id,r.scope
            """,app);
        int verified=0;
        for(var row:routes){
            String status="NOT_CHECKED";
            if("VERIFIED".equals(row.get("finding"))){
                var result=(Map<?,?>)fleet.status(app,(UUID)row.get("agent_id"),(String)row.get("scope"));
                status=(String)result.get("state");
                if("CURRENT".equals(status)){
                    var sample=(FleetStatus.Snapshot)result.get("snapshot");
                    status=!sample.pending() && result.get("matched").equals(sample.nodes().size())?"MATCH":"DRIFT";
                }
            }
            row.put("fleet",status);
            boolean covered="MATCH".equals(status)&&Boolean.TRUE.equals(row.get("declared"))
                &&Boolean.TRUE.equals(row.get("policy_enabled"));
            row.put("covered",covered);
            if(covered)verified++;
        }
        return Map.of("members",members,"routes",routes,"verified",verified,"sync",outstanding(app),"completed",completed(app));
    }

    @GetMapping("/{app}/sync/batches/{batch}")
    Map<String,Object> batchStatus(@PathVariable UUID app,@PathVariable UUID batch){
        return api.db.queryForMap("""
            SELECT count(*) AS total,
                count(completed_at) AS completed,
                count(*) FILTER (WHERE completed_at IS NULL AND next_attempt IS NULL) AS manual,
                count(*) FILTER (WHERE completed_at IS NULL AND next_attempt IS NOT NULL) AS queued
            FROM certification_sync WHERE app_id=? AND batch=?
            """,app,batch);
    }

    List<Map<String,Object>> completed(UUID app){
        return api.db.queryForList("""
            SELECT j.id,j.batch,j.agent_id,a.name AS agent,d.ticket,j.attempts,j.completed_at
            FROM certification_sync j JOIN agent a ON a.id=j.agent_id
            JOIN binding_decision d ON d.batch=j.batch AND d.agent_id=j.agent_id AND d.app_id=j.app_id
            WHERE j.app_id=? AND j.completed_at IS NOT NULL
            ORDER BY j.completed_at DESC,j.id LIMIT 20
            """,app);
    }

    List<Map<String,Object>> outstanding(UUID app){
        return api.db.queryForList("""
            SELECT j.id,j.batch,j.agent_id,a.name AS agent,d.ticket,j.attempts,j.next_attempt,j.last_attempt
            FROM certification_sync j JOIN agent a ON a.id=j.agent_id
            JOIN binding_decision d ON d.batch=j.batch AND d.agent_id=j.agent_id
            WHERE j.app_id=? AND j.completed_at IS NULL
            ORDER BY j.next_attempt NULLS FIRST,j.id
            """,app);
    }

    @PostMapping("/{app}/sync/{job}/retry")
    @Transactional
    Object retry(@PathVariable UUID app,@PathVariable UUID job,@AuthenticationPrincipal Jwt admin){
        if(api.db.update("""
            UPDATE certification_sync SET next_attempt=clock_timestamp()
            WHERE id=? AND app_id=? AND completed_at IS NULL AND next_attempt IS NULL
            """,job,app)!=1)throw new ResponseStatusException(HttpStatus.CONFLICT);
        api.audit("CERTIFICATION_REQUEUED",admin.getSubject(),app+":"+job);
        return Map.of("queued",true);
    }

    // A crash after Keycloak accepts the idempotent disable leaves the job eligible for replay.
    boolean attempt(UUID specific){
        return Boolean.TRUE.equals(api.tx.execute(tx->{
            var rows=api.db.queryForList("""
                SELECT * FROM certification_sync WHERE next_attempt<=clock_timestamp()
                AND (?::uuid IS NULL OR id=?) ORDER BY next_attempt,id LIMIT 1 FOR UPDATE SKIP LOCKED
                """,specific,specific);
            if(rows.isEmpty())return false;
            var job=rows.getFirst();
            String client=(String)job.get("client");
            boolean valid=!api.db.queryForList("""
                SELECT id FROM enrollment WHERE id=? AND agent_id=? AND app_id=?
                  AND kc_id=? AND status='REVOKED' FOR SHARE
                """,job.get("enrollment_id"),job.get("agent_id"),job.get("app_id"),client).isEmpty();
            boolean done=false;
            if(valid){
                try{api.kc.disable(client);done=true;}
                catch(RuntimeException ignored){ /* never log provider response bodies */ }
            }
            int count=(int)job.get("attempts")+1;
            boolean retry=valid&&!done&&count<5;
            api.db.update("""
                UPDATE certification_sync SET attempts=?,last_attempt=clock_timestamp(),
                completed_at=CASE WHEN ? THEN clock_timestamp() END,
                next_attempt=CASE WHEN ? THEN clock_timestamp()+? * interval '1 minute' END WHERE id=?
                """,count,done,retry,1<<Math.min(4,count-1),job.get("id"));
            api.audit(done?"CERTIFICATION_SYNCED":retry?"CERTIFICATION_RETRY":"CERTIFICATION_ALERT",
                "system",job.get("app_id")+":"+job.get("batch")+":"+job.get("id")+":"+count);
            return true;
        }));
    }

    record Item(UUID agent,String stamp){}
    record Batch(String action,String ticket,List<Item> items){}
    @PostMapping("/{app}")
    Object decide(@PathVariable UUID app,@RequestBody Batch batch,@AuthenticationPrincipal Jwt admin){
        boolean revoke="REVOKE".equals(batch.action());
        if((!revoke&&!"RETAIN".equals(batch.action()))||batch.ticket()==null||
           !batch.ticket().matches("[a-zA-Z0-9_.:-]{1,128}")||batch.items()==null||
           batch.items().isEmpty()||batch.items().size()>50)throw Api.bad();
        var selection=new TreeMap<UUID,String>();
        for(var item:batch.items()){
            if(item==null||item.agent()==null||item.stamp()==null||
               selection.put(item.agent(),item.stamp())!=null)throw Api.bad();
        }
        UUID id=UUID.randomUUID();
        var clients=api.tx.execute(tx->{
            var disabled=new ArrayList<UUID>();
            for(var item:selection.entrySet()){
                UUID agent=item.getKey();
                api.db.queryForList("SELECT agent_id FROM binding WHERE app_id=? AND agent_id=? FOR UPDATE",app,agent);
                if(api.db.update("""
                    INSERT INTO binding_decision(batch,app_id,agent_id,fingerprint,reviewer,ticket,action,due_at)
                    SELECT ?,app_id,agent_id,fingerprint,?,?,?,
                           CASE WHEN ? THEN NULL ELSE least(valid_until,statement_timestamp()+interval '90 days') END
                    FROM certification_queue q WHERE app_id=? AND agent_id=? AND enabled AND stamp=?
                      AND (? OR (valid_until IS NULL OR valid_until>clock_timestamp()))
                      AND (? OR NOT EXISTS (SELECT FROM separation_conflict c WHERE c.app_id=q.app_id AND c.agent_id=q.agent_id))
                    """,id,admin.getSubject(),batch.ticket(),batch.action(),revoke,app,agent,item.getValue(),revoke,revoke)!=1)
                    throw new ResponseStatusException(HttpStatus.CONFLICT,"STALE_CERTIFICATION");
                if(revoke)for(var client:api.disableBinding(agent,app)){
                    disabled.add(api.db.queryForObject("""
                        INSERT INTO certification_sync(batch,agent_id,app_id,enrollment_id,client)
                        VALUES(?,?,?,?,?) RETURNING id
                        """,UUID.class,id,agent,app,client.get("id"),client.get("kc_id")));
                }
                api.audit("CERTIFICATION_"+batch.action(),admin.getSubject(),app+":"+agent+":"+id+":"+batch.ticket());
            }
            return disabled;
        });
        for(UUID job:clients)attempt(job);
        int failed=api.db.queryForObject("""
            SELECT count(*) FROM certification_sync WHERE batch=? AND completed_at IS NULL
            """,Integer.class,id);
        return Map.of("batch",id,"count",selection.size(),"sync_failed",failed);
    }
}
