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
