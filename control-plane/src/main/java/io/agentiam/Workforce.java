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
            UPDATE workforce_app SET name=?,login_url=?,directory_group_id=?,enabled=?,revision=revision+1
            WHERE client_id=? AND revision=? RETURNING *
            """,app.name(),app.login_url(),app.directory_group_id(),app.enabled(),client,app.revision());
        if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.CONFLICT);
        api.audit("WORKFORCE_APP_UPDATED",admin.getSubject(),client+":"+rows.getFirst().get("revision"));
        return rows.getFirst();
    }

    private static final String ASSIGNED="""
        SELECT a.client_id,a.name,a.login_url,a.revision FROM workforce_app a
        WHERE a.enabled AND EXISTS (
            SELECT 1 FROM organization_path p JOIN directory_member m ON m.group_id=p.descendant
            JOIN directory_user u ON u.id=m.user_id AND u.active AND u.revision=m.user_revision
            WHERE p.ancestor=a.directory_group_id AND u.id=?)
        """;

    @Transactional
    @GetMapping("/workforce/access/{client}")
    Object access(@PathVariable String client,@AuthenticationPrincipal Jwt user){
        if(!client.equals(user.getClaimAsString("azp")) || !user.getExpiresAt().isAfter(java.time.Instant.now()))
            throw Api.denied();
        var owner=person(user).get("id");
        var assigned=api.db.queryForList(ASSIGNED+" AND a.client_id=?",owner,client);
        boolean allowed=!assigned.isEmpty();
        api.audit(allowed?"WORKFORCE_ACCESS_GRANTED":"WORKFORCE_ACCESS_DENIED",owner.toString(),client);
        return Map.of("active",allowed,"client_id",client,"owner_id",owner);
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
            FROM task_delegation d JOIN protection_scope s ON d.protection_id=s.id
            JOIN agent a ON s.agent_id=a.id JOIN application p ON s.app_id=p.id
            WHERE d.owner_id=? AND NOT d.revoked AND d.valid_until>now()
            ORDER BY d.valid_until,d.id
            """,profile.get("id"));
        return Map.of("profile",profile,"delegations",rows,"applications",api.db.queryForList(ASSIGNED+" ORDER BY a.name",profile.get("id")));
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
