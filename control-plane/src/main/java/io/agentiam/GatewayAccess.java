package io.agentiam;

import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.sql.Timestamp;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin")
public class GatewayAccess {
    private final Api api;
    static final Pattern ROUTE = Pattern.compile("proxy:(llm|mcp|agent|api):[a-z][a-z0-9_-]{0,62}");

    GatewayAccess(Api api) { this.api = api; }

    record Policy(Boolean enabled, Boolean require_dpop) {}
    record Lease(Instant valid_until) {}

    @GetMapping("/applications/{app}/gateway-access")
    Object list(@PathVariable UUID app) {
        return api.db.queryForList("SELECT scope, enabled, require_dpop, revision FROM gateway_access WHERE app_id=? ORDER BY scope",app);
    }

    @Transactional
    @PutMapping("/applications/{app}/gateway-access/{scope}")
    Object set(@PathVariable UUID app, @PathVariable String scope,
               @RequestBody Policy policy, @AuthenticationPrincipal Jwt admin) {
        if (!ROUTE.matcher(scope).matches() || policy.enabled()==null || policy.require_dpop()==null) throw Api.bad();
        var row=api.one("""
            INSERT INTO gateway_access (app_id,scope,enabled,require_dpop)
            SELECT id,?,?,? FROM application WHERE id=?
            ON CONFLICT (app_id,scope) DO UPDATE SET enabled=excluded.enabled,
            require_dpop=excluded.require_dpop,revision=gateway_access.revision+1
            RETURNING scope,enabled,require_dpop,revision
            """,scope,policy.enabled(),policy.require_dpop(),app);
        api.audit("GATEWAY_POLICY_UPDATED",admin.getSubject(),app+":"+scope+":"+row.get("revision"));
        return row;
    }

    @Transactional
    @PutMapping("/agents/{agent}/bindings/{app}/lease")
    Object limit(@PathVariable UUID agent, @PathVariable UUID app,
                 @RequestBody Lease lease, @AuthenticationPrincipal Jwt admin) {
        Instant until=lease.valid_until();
        if(until==null || !until.isAfter(Instant.now())) throw Api.bad();
        api.one("SELECT agent_id FROM binding WHERE agent_id=? AND app_id=? AND enabled FOR UPDATE",agent,app);
        var expiry=Timestamp.from(until);
        boolean expired=Boolean.TRUE.equals(api.db.queryForObject("""
            SELECT valid_until<=clock_timestamp() FROM binding WHERE agent_id=? AND app_id=?
            """,Boolean.class,agent,app));
        if(expired)LeaseExpiry.retire(api,app,agent);
        // Reject a lease that elapsed between checking the clock and applying the change.
        var row=api.one("""
            UPDATE binding SET valid_until=?, binding_epoch=CASE WHEN ? THEN gen_random_uuid() ELSE binding_epoch END
            WHERE agent_id=? AND app_id=? AND ? > clock_timestamp()
              AND (? OR valid_until IS NULL OR valid_until>clock_timestamp())
            RETURNING valid_until
            """,expiry,expired,agent,app,expiry,expired);
        api.db.update("""
            UPDATE task_delegation d SET valid_until=? FROM protection_scope p
            WHERE d.protection_id=p.id AND p.app_id=? AND p.agent_id=? AND NOT d.revoked AND d.valid_until>?
            """,expiry,app,agent,expiry);
        api.audit("LEASE_CHANGED",admin.getSubject(),agent+":"+app+":"+until);
        return row;
    }

    static boolean permits(String scope, Set<String> effective, String method, boolean requireDpop) {
        return ROUTE.matcher(scope).matches() && effective.contains(scope)
                && ("DPOP".equals(method) || (!requireDpop && "API_KEY".equals(method)));
    }

    record Revoked(int keys, int enrollments, List<String> clients) {}

    record RevocationReference(String reference) {}

    private void validateReference(UUID agent,RevocationReference request) {
        if(request==null || request.reference()==null ||
            !request.reference().matches(agent+"/[A-Za-z0-9][A-Za-z0-9._-]{0,127}/[A-Za-z0-9][A-Za-z0-9_.:-]{0,127}")) throw Api.bad();
    }

    @PostMapping("/agents/{agent}/revocation-receipt")
    Object resend(@PathVariable UUID agent,@RequestBody RevocationReference request,@AuthenticationPrincipal Jwt admin) {
        validateReference(agent,request);
        var results=api.db.queryForList("""
            SELECT event_type FROM audit_event WHERE target=? AND event_type IN ('HOLD_SYNC_OK','HOLD_SYNC_FAILED')
            """,String.class,request.reference());
        if(results.size()!=1) throw new ResponseStatusException(HttpStatus.CONFLICT,"RESULT_UNAVAILABLE");
        String sync=results.getFirst().equals("HOLD_SYNC_OK")?"OK":"FAILED";
        HoldReporter.send(api,request.reference(),sync);
        api.db.update("UPDATE revocation_review SET gateway_receipt='OK' WHERE reference=? AND state='REVOKED'",request.reference());
        api.audit("HOLD_RECEIPT_RESENT",admin.getSubject(),request.reference());
        return Map.of("gateway_receipt","OK","keycloak_sync",sync);
    }

    @PostMapping("/agents/{agent}/revoke-credentials")
    Object revoke(@PathVariable UUID agent,@AuthenticationPrincipal Jwt admin,
                  @RequestBody(required=false) RevocationReference request) {
        if(request!=null) {
            validateReference(agent,request);
            HoldReporter.send(api,request.reference(),"CHECK");
        }
        return api.tx.execute(tx -> {
            if(api.db.queryForList("SELECT id FROM agent WHERE id=? FOR UPDATE",UUID.class,agent).isEmpty()) throw Api.bad();
            api.db.update("""
                UPDATE revocation_review SET state='EXPIRED'
                WHERE agent_id=? AND state='PENDING' AND expires_at<=clock_timestamp()
                """,agent);
            UUID id=UUID.randomUUID();
            int created=api.db.update("""
                INSERT INTO revocation_review(id,agent_id,requested_by,reference)
                VALUES(?,?,?,?) ON CONFLICT DO NOTHING
                """,id,agent,admin.getSubject(),request==null?null:request.reference());
            if(created!=1) throw conflict();
            api.audit("REVOCATION_REQUESTED",admin.getSubject(),id.toString());
            return Map.of("id",id,"state","PENDING");
        });
    }

    private static ResponseStatusException conflict() {
        return new ResponseStatusException(HttpStatus.CONFLICT,"REVIEW_UNAVAILABLE");
    }

    @GetMapping("/revocations")
    Object reviews(@AuthenticationPrincipal Jwt admin) {
        return api.db.queryForList("""
            SELECT r.id,r.agent_id,a.name,r.reference,r.requested_by,r.reviewed_by,r.created_at,
                   r.expires_at,r.reviewed_at,r.keycloak_sync,r.gateway_receipt,r.requested_by=? AS mine,
                   CASE WHEN r.state='PENDING' AND r.expires_at<=now() THEN 'EXPIRED' ELSE r.state END AS status
            FROM revocation_review r JOIN agent a ON a.id=r.agent_id
            ORDER BY (r.state='PENDING' AND r.expires_at>now()) DESC, r.created_at DESC LIMIT 200
            """,admin.getSubject());
    }

    record Pending(UUID agent,String reference,String requester) {}

    @PostMapping("/revocations/{id}/{action}")
    Object review(@PathVariable UUID id,@PathVariable String action,@AuthenticationPrincipal Jwt admin) {
        String state=switch(action) {
            case "approve" -> "REVOKED";
            case "reject" -> "REJECTED";
            case "cancel" -> "CANCELLED";
            default -> throw Api.bad();
        };
        Pending item=api.db.query("""
            SELECT agent_id,reference,requested_by FROM revocation_review
            WHERE id=? AND state='PENDING' AND expires_at>clock_timestamp()
            """,(rs,i)->new Pending(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3)),id)
            .stream().findFirst().orElseThrow(GatewayAccess::conflict);
        if(item.requester().equals(admin.getSubject())!=action.equals("cancel"))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,"INDEPENDENT_REVIEW_REQUIRED");
        UUID agent=item.agent();
        RevocationReference request=item.reference()==null?null:new RevocationReference(item.reference());
        boolean approve=action.equals("approve");
        if(approve && request!=null) HoldReporter.send(api,request.reference(),"CHECK");
        // The conditional transition and all local credential changes commit together.
        Revoked local=api.tx.execute(tx -> {
            api.db.queryForObject("SELECT id FROM agent WHERE id=? FOR UPDATE",UUID.class,agent);
            if(api.db.update("""
                UPDATE revocation_review SET state=?,reviewed_by=?,reviewed_at=clock_timestamp()
                WHERE id=? AND state='PENDING' AND expires_at>clock_timestamp()
                """,state,admin.getSubject(),id)!=1) throw conflict();
            api.audit("REVOCATION_"+state,admin.getSubject(),id.toString());
            if(!approve) return null;
            if(request!=null && Boolean.TRUE.equals(api.db.queryForObject(
                "SELECT EXISTS(SELECT FROM audit_event WHERE event_type='GATEWAY_REVOCATION_REFERENCE' AND target=?)",
                Boolean.class,request.reference()))) throw conflict();
            if(api.db.update("UPDATE binding SET binding_epoch=gen_random_uuid() WHERE agent_id=?",agent)==0) throw Api.bad();
            int keys=api.db.update("UPDATE api_key SET enabled=false WHERE agent_id=? AND enabled",agent);
            int clients=api.db.update("UPDATE enrollment SET status='REVOKED' WHERE agent_id=? AND status<>'REVOKED'",agent);
            if (request!=null) api.audit("GATEWAY_REVOCATION_REFERENCE",admin.getSubject(),request.reference());
            api.audit("CREDENTIALS_REVOKED",admin.getSubject(),agent.toString());
            return new Revoked(keys,clients,api.db.queryForList(
                "SELECT DISTINCT kc_id FROM enrollment WHERE agent_id=? AND status='REVOKED' AND kc_id IS NOT NULL",
                String.class,agent));
        });
        if(!approve) return Map.of("state",state);
        int failed=0;
        for (String clientId : local.clients()) {
            try { api.kc.disable(clientId); }
            catch(Exception ex) { failed++; }
        }
        if(failed>0) api.audit("CLIENT_DISABLE_FAILED",admin.getSubject(),agent.toString());
        String receipt="NONE";
        if(request!=null) {
            String sync=failed==0?"OK":"FAILED";
            api.audit("HOLD_SYNC_"+sync,admin.getSubject(),request.reference());
            try {
                HoldReporter.send(api,request.reference(),sync);
                receipt="OK";
            } catch(ResponseStatusException unavailable) {
                receipt="PENDING";
                api.audit("HOLD_RECEIPT_PENDING",admin.getSubject(),request.reference());
            }
        }
        api.db.update("""
            UPDATE revocation_review SET keycloak_sync=?,gateway_receipt=coalesce(gateway_receipt,?) WHERE id=?
            """,failed==0?"OK":"FAILED",receipt,id);
        return Map.of("state",state,"gateway_receipt",receipt,"api_keys",local.keys(),"enrollments",local.enrollments(),
            "keycloak_sync",failed==0?"OK":"FAILED","failed_clients",failed);
    }
}
