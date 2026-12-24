package io.agentiam;

import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1")
public class Workforce {
    private final Api api;
    private final Settings settings;

    Workforce(Api api,Settings settings){
        this.api=api;
        this.settings=settings;
    }

    record Link(String subject,Long revision) {}
    record Choice(Boolean approve) {}

    @Transactional
    @PostMapping("/admin/directory/{owner}/identity")
    Object link(@PathVariable UUID owner,@RequestBody Link link,@AuthenticationPrincipal Jwt admin){
        if(link.subject()==null || !link.subject().matches("[a-zA-Z0-9_.:@-]{1,255}") || link.revision()==null)
            throw Api.bad();
        var rows=api.db.queryForList("""
            INSERT INTO workforce_identity(owner_id,issuer,subject)
            SELECT id,?,? FROM directory_user WHERE id=? AND active AND revision=? FOR UPDATE
            ON CONFLICT DO NOTHING RETURNING owner_id,issuer,subject
            """,settings.workforceIssuer,link.subject(),owner,link.revision());
        if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.CONFLICT);
        api.audit("WORKFORCE_LINKED",admin.getSubject(),owner.toString());
        return rows.getFirst();
    }

    @Transactional
    @DeleteMapping("/admin/directory/{owner}/identity")
    Object unlink(@PathVariable UUID owner,@RequestParam String subject,@AuthenticationPrincipal Jwt admin){
        api.one("SELECT id FROM directory_user WHERE id=? FOR UPDATE",owner);
        var row=api.one("DELETE FROM workforce_identity WHERE owner_id=? AND subject=? RETURNING owner_id",owner,subject);
        api.db.update("UPDATE task_delegation SET revoked=true WHERE owner_id=? AND NOT revoked",owner);
        api.audit("WORKFORCE_UNLINKED",admin.getSubject(),owner.toString());
        return row;
    }

    @GetMapping("/admin/directory/{owner}/identity")
    Object identity(@PathVariable UUID owner){
        return api.db.queryForList("SELECT issuer,subject,linked_at FROM workforce_identity WHERE owner_id=?",owner);
    }

    record Application(String name,String login_url,UUID directory_group_id,Boolean enabled,Long revision) {}

    @GetMapping("/admin/workforce/apps")
    Object applications(){
        return api.db.queryForList("SELECT * FROM workforce_app ORDER BY client_id");
    }

    @Transactional
    @PutMapping("/admin/workforce/apps/{client}")
    Object configure(@PathVariable String client,@RequestBody Application app,@AuthenticationPrincipal Jwt admin){
        if(!client.matches("[a-zA-Z0-9_-]{1,100}") || client.startsWith("agentiam-") ||
            app.name()==null || app.name().isBlank() || app.name().length()>128 ||
            app.login_url()==null || app.login_url().length()>1024 || app.directory_group_id()==null ||
            app.enabled()==null || app.revision()==null || app.revision()<0)throw Api.bad();
        var url=java.net.URI.create(app.login_url());
        if(!"https".equals(url.getScheme()) || url.getHost()==null || url.getRawUserInfo()!=null ||
            url.getRawQuery()!=null || url.getRawFragment()!=null)throw Api.bad();
        Organization.advance(api);
        api.one("SELECT id FROM directory_group WHERE id=?",app.directory_group_id());
        var rows=app.revision()==0 ? api.db.queryForList("""
            INSERT INTO workforce_app(client_id,name,login_url,directory_group_id,enabled)
            VALUES(?,?,?,?,?) ON CONFLICT DO NOTHING RETURNING *
            """,client,app.name(),app.login_url(),app.directory_group_id(),app.enabled())
            : api.db.queryForList("""
            UPDATE workforce_app SET name=?,login_url=?,directory_group_id=?,enabled=?,changed_by=?,revision=revision+1
            WHERE client_id=? AND revision=? RETURNING *
            """,app.name(),app.login_url(),app.directory_group_id(),app.enabled(),admin.getSubject(),client,app.revision());
        if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.CONFLICT);
        api.audit("WORKFORCE_APP_UPDATED",admin.getSubject(),client+":"+rows.getFirst().get("revision"));
        return rows.getFirst();
    }

    record Policy(long revision,String required_acr,Integer max_age_seconds,Integer review_days) {}
    record Review(long revision,UUID binding_id,long user_revision,Long review_revision,Boolean approve) {}

    @Transactional
    @PutMapping("/admin/workforce/apps/{client}/policy")
    Object policy(@PathVariable String client,@RequestBody Policy p,@AuthenticationPrincipal Jwt admin){
        if(p.required_acr()==null || !p.required_acr().matches("[!-~]{0,255}") ||
            p.max_age_seconds()==null || p.max_age_seconds()<0 || p.max_age_seconds()>86400 ||
            p.review_days()==null || p.review_days()<0 || p.review_days()>90)throw Api.bad();
        var rows=api.db.queryForList("""
            UPDATE workforce_app SET required_acr=?,max_age_seconds=?,review_days=?,changed_by=?,revision=revision+1
            WHERE client_id=? AND revision=? RETURNING *
            """,p.required_acr(),p.max_age_seconds(),p.review_days(),admin.getSubject(),client,p.revision());
        if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.CONFLICT);
        api.audit("WORKFORCE_POLICY_UPDATED",admin.getSubject(),client+":"+rows.getFirst().get("revision"));
        return rows.getFirst();
    }

    private static final String ELIGIBLE="""
        SELECT a.client_id,a.name,a.login_url,a.revision,a.required_acr,a.max_age_seconds,a.review_days,
          w.binding_id,u.id AS owner_id,u.user_name,u.revision AS user_revision,
          coalesce(r.review_revision,0) AS review_revision,r.valid_until,
          CASE WHEN a.review_days=0 THEN 'EXEMPT'
               WHEN r.app_revision IS DISTINCT FROM a.revision OR r.user_revision<>u.revision THEN 'PENDING'
               WHEN NOT r.approved THEN 'DENIED'
               WHEN r.valid_until<=statement_timestamp() THEN 'EXPIRED' ELSE 'APPROVED' END AS status
        FROM workforce_app a CROSS JOIN directory_user u INNER JOIN workforce_identity w ON w.owner_id=u.id
        LEFT JOIN workforce_review r ON r.binding_id=w.binding_id AND r.client_id=a.client_id
        WHERE a.enabled AND u.active AND EXISTS (
            SELECT 1 FROM organization_path p JOIN directory_member m ON m.group_id=p.descendant
            WHERE p.ancestor=a.directory_group_id AND m.user_id=u.id AND m.user_revision=u.revision)
        """;

    @GetMapping("/admin/workforce/apps/{client}/reviews")
    Object roster(@PathVariable String client){
        return api.db.queryForList(ELIGIBLE+" AND a.client_id=? AND a.review_days>0 ORDER BY u.user_name",client);
    }

    @Transactional
    @PutMapping("/admin/workforce/apps/{client}/reviews/{owner}")
    Object review(@PathVariable String client,@PathVariable UUID owner,@RequestBody Review v,@AuthenticationPrincipal Jwt admin){
        if(v.approve()==null || v.review_revision()==null || v.binding_id()==null)throw Api.bad();
        api.one("SELECT revision FROM organization_state FOR SHARE");
        var app=api.one("SELECT changed_by FROM workforce_app WHERE client_id=? FOR UPDATE",client);
        if(admin.getSubject().equals(app.get("changed_by")))throw Api.denied();
        var rows=api.db.queryForList(ELIGIBLE+"""
             AND a.client_id=? AND a.review_days>0 AND u.id=? AND a.revision=? AND w.binding_id=?
             AND u.revision=? AND coalesce(r.review_revision,0)=? FOR SHARE OF u,w
            """,client,owner,v.revision(),v.binding_id(),v.user_revision(),v.review_revision());
        if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.CONFLICT);
        var result=api.one("""
            INSERT INTO workforce_review(client_id,binding_id,app_revision,user_revision,review_revision,approved,reviewed_by,valid_until)
            VALUES(?,?,?,?,?,?,?,clock_timestamp()+make_interval(days=>?))
            ON CONFLICT(client_id,binding_id) DO UPDATE SET app_revision=excluded.app_revision,
              user_revision=excluded.user_revision,review_revision=excluded.review_revision,approved=excluded.approved,
              reviewed_by=excluded.reviewed_by,valid_until=excluded.valid_until RETURNING *
            """,client,v.binding_id(),v.revision(),v.user_revision(),v.review_revision()+1,v.approve(),admin.getSubject(),rows.getFirst().get("review_days"));
        api.audit(v.approve()?"WORKFORCE_RETAINED":"WORKFORCE_REMOVED",admin.getSubject(),client+":"+owner+":"+v.revision());
        return result;
    }

    static String evaluate(Map<String,Object> row,Jwt user,long now){
        if(!Set.of("EXEMPT","APPROVED").contains(row.get("status")))return "REVIEW_REQUIRED";
        var acr=(String)row.get("required_acr");
        if(!acr.isEmpty() && !acr.equals(user.getClaims().get("acr")))return "ACR_REQUIRED";
        int age=(int)row.get("max_age_seconds");
        if(age>0){
            Object value=user.getClaims().get("auth_time");
            long time=value instanceof java.time.Instant i?i.getEpochSecond():
                value instanceof Long || value instanceof Integer ? ((Number)value).longValue():-1;
            if(time<=now-age || time>now)return "REAUTH_REQUIRED";
        }
        return "ALLOWED";
    }

    @Transactional
    @GetMapping("/workforce/access/{client}")
    Object access(@PathVariable String client,@AuthenticationPrincipal Jwt user){
        if(!client.equals(user.getClaimAsString("azp")) || !user.getExpiresAt().isAfter(java.time.Instant.now()))
            throw Api.denied();
        var owner=person(user).get("id");
        var assigned=api.db.queryForList(ELIGIBLE+" AND u.id=? AND a.client_id=?",owner,client);
        String reason=assigned.isEmpty()?"NOT_ASSIGNED":evaluate(assigned.getFirst(),user,java.time.Instant.now().getEpochSecond());
        boolean allowed=reason.equals("ALLOWED");
        api.audit(allowed?"WORKFORCE_ACCESS_GRANTED":"WORKFORCE_ACCESS_DENIED",owner.toString(),client+":"+reason);
        return Map.of("active",allowed,"reason",reason,"client_id",client,"owner_id",owner);
    }

    private Map<String,Object> person(Jwt user){
        if(user.getSubject()==null||user.getSubject().isBlank())throw Api.denied();
        return api.one("""
            SELECT u.id,u.user_name,u.department FROM directory_user u
            JOIN workforce_identity w ON w.owner_id=u.id
            WHERE u.active AND w.issuer=? AND w.subject=? FOR SHARE OF u,w
            """,user.getIssuer().toString(),user.getSubject());
    }

    @Transactional
    @GetMapping("/me")
    Object profile(@AuthenticationPrincipal Jwt user){
        var profile=person(user);
        var rows=api.db.queryForList("""
            SELECT d.id,d.execution_id,d.mandate,d.valid_until,s.agent_id,s.app_id,s.scope,
              a.name AS agent_name,p.name AS app_name,d.consented_at
            FROM eligible_delegation d JOIN protection_scope s ON d.protection_id=s.id
            JOIN agent a ON s.agent_id=a.id JOIN application p ON s.app_id=p.id
            WHERE d.owner_id=? AND NOT d.revoked AND d.valid_until>now()
            ORDER BY d.valid_until,d.id
            """,profile.get("id"));
        return Map.of("profile",profile,"delegations",rows,"applications",api.db.queryForList("SELECT client_id,name,login_url,revision,required_acr,max_age_seconds,review_days FROM ("+ELIGIBLE+" AND u.id=?) e WHERE status IN ('EXEMPT','APPROVED') ORDER BY name",profile.get("id")));
    }

    @Transactional
    @PostMapping("/me/delegations/{id}")
    Object decide(@PathVariable UUID id,@RequestBody Choice choice,@AuthenticationPrincipal Jwt user){
        if(choice.approve()==null)throw Api.bad();
        Object owner=person(user).get("id");
        if(choice.approve() && !settings.consentAcr.isBlank() &&
                !settings.consentAcr.equals(user.getClaimAsString("acr")))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        // Revocation is always available, including when a tool or application was suspended.
        String sql=choice.approve()?"""
            UPDATE task_delegation d SET consented_at=now()
            FROM protection_scope s JOIN binding b USING(agent_id,app_id)
            LEFT JOIN application_group g ON g.app_id=b.app_id AND g.id=b.group_id
            WHERE d.id=? AND d.owner_id=? AND NOT d.revoked AND d.consented_at IS NULL
              AND EXISTS (SELECT 1 FROM eligible_delegation e WHERE e.id=d.id)
              AND d.protection_id=s.id AND d.valid_until>now() AND s.valid_until>now()
              AND b.enabled AND b.owner_id=d.owner_id AND b.binding_epoch=d.binding_epoch
              AND b.assignment_revision=d.assignment_revision
              AND g.revision IS NOT DISTINCT FROM d.group_revision
            RETURNING d.id
            """:"UPDATE task_delegation SET revoked=true WHERE id=? AND owner_id=? AND NOT revoked RETURNING id";
        var rows=api.db.queryForList(sql,id,owner);
        if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        api.audit(choice.approve()?"TASK_CONSENTED":"TASK_WITHDRAWN",owner.toString(),id.toString());
        return rows.getFirst();
    }
}
