package io.agentiam;

import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/admin/directory/sources")
public class DirectorySources {
    private final Api api;
    DirectorySources(Api api){this.api=api;}

    @GetMapping
    Object list(){
        return api.db.queryForList("""
            SELECT s.source,s.enabled,s.revision,r.status,r.started_at,r.finished_at,r.applying,
              r.started_at<now()-interval '45 minutes' AS overdue,
              (SELECT count(*) FROM directory_user WHERE starts_with(external_id,s.source||':')) AS people,
              (SELECT count(*) FROM directory_group WHERE starts_with(external_id,s.source||':group:')) AS groups
            FROM directory_source s LEFT JOIN LATERAL (
              SELECT * FROM directory_run_status WHERE source=s.source ORDER BY started_at DESC LIMIT 1
            ) r ON true ORDER BY s.source
            """);
    }

    @GetMapping("/{source}/runs")
    Object history(@PathVariable String source){
        return api.db.queryForList("SELECT * FROM directory_run_status WHERE source=? ORDER BY started_at DESC LIMIT 50",source);
    }

    // Inventory only. A current registration alone never proves a request is authorized.
    @GetMapping("/{source}/relations")
    List<Map<String,Object>> relations(@PathVariable String source,
            @RequestParam(required=false) UUID owner,@RequestParam(defaultValue="0") int offset){
        if(offset<0||!source.matches("[a-z][a-z0-9_-]{0,31}"))throw Api.bad();
        return api.db.queryForList("""
            SELECT u.id owner_id,u.user_name,u.active,b.agent_id,a.name agent_name,b.app_id,
              p.name application_name,g.name permission_group,d.display_name directory_group,
              s.id protection_id,s.scope,s.execution_mode,s.workforce_client_id,s.valid_until,
              CASE WHEN b.agent_id IS NULL THEN 'UNBOUND'
                WHEN NOT(u.active AND b.enabled AND a.enabled AND p.enabled AND coalesce(g.enabled,true))
                  OR b.valid_until<=statement_timestamp() THEN 'DISABLED'
                WHEN g.directory_group_id IS NOT NULL AND NOT EXISTS (
                  SELECT 1 FROM organization_path path JOIN directory_member dm ON dm.group_id=path.descendant
                  WHERE path.ancestor=g.directory_group_id AND dm.user_id=u.id AND dm.user_revision=u.revision
                ) THEN 'MEMBERSHIP'
                WHEN s.id IS NULL THEN 'UNREGISTERED'
                WHEN NOT ga.enabled THEN 'ROUTE_DISABLED'
                WHEN s.verified_by IS NULL OR s.valid_until IS NULL THEN 'PENDING'
                WHEN s.valid_until<=statement_timestamp() THEN 'EXPIRED'
                WHEN s.workforce_client_id IS NOT NULL AND NOT EXISTS (
                  SELECT 1 FROM workforce_entitlement e WHERE e.client_id=s.workforce_client_id AND e.owner_id=u.id
                ) THEN 'ENTITLEMENT'
                WHEN s.execution_mode='on_behalf_of' AND s.workforce_client_id IS NULL THEN 'UNLINKED'
                ELSE 'ONLINE_CHECK' END AS finding
            FROM directory_source ds JOIN directory_user u ON starts_with(u.external_id,ds.source||':')
            LEFT JOIN binding b ON b.owner_id=u.id
            LEFT JOIN agent a ON a.id=b.agent_id LEFT JOIN application p ON p.id=b.app_id
            LEFT JOIN application_group g ON g.id=b.group_id AND g.app_id=b.app_id
            LEFT JOIN directory_group d ON d.id=g.directory_group_id
            LEFT JOIN protection_scope s ON s.agent_id=b.agent_id AND s.app_id=b.app_id
            LEFT JOIN gateway_access ga ON ga.app_id=s.app_id AND ga.scope=s.scope
            WHERE ds.source=? AND (?::uuid IS NULL OR u.id=?)
            ORDER BY u.id,b.agent_id,b.app_id,s.scope LIMIT 51 OFFSET ?
            """,source,owner,owner,offset);
    }

    record Switch(Boolean enabled,long revision){}
    @Transactional
    @PutMapping("/{source}")
    Object toggle(@PathVariable String source,@RequestBody Switch change,@AuthenticationPrincipal Jwt admin){
        if(change.enabled()==null)throw Api.bad();
        var rows=api.db.queryForList("""
            UPDATE directory_source SET enabled=?,revision=revision+1 WHERE source=? AND revision=?
            RETURNING enabled,revision
            """,change.enabled(),source,change.revision());
        if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.CONFLICT);
        api.audit(change.enabled()?"SOURCE_RESUMED":"SOURCE_PAUSED",admin.getSubject(),source);
        return rows.getFirst();
    }
}
