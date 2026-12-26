package io.agentiam;

import java.net.URI;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/admin/applications/{app}/connectors/{agent}/{scope}")
public class Connectors {
    private final Api api;
    Connectors(Api api){this.api=api;}

    record Profile(String endpoint,String target,String resource,String auth,long revision){}

    private void authorize(UUID app,UUID agent,String scope){
        if(!scope.matches("proxy:(api|mcp):[a-z][a-z0-9_-]{0,62}")||
           Set.of("ticket","passages").contains(scope.split(":")[2]))throw Api.bad();
        var grant=api.grant(agent,app,"DPOP");
        if(!Api.scopeSet(Api.str(grant,"scopes")).contains(scope))throw Api.denied();
    }

    @GetMapping
    Object read(@PathVariable UUID app,@PathVariable UUID agent,@PathVariable String scope){
        authorize(app,agent,scope);
        var rows=api.db.queryForList("""
            SELECT revision,archived,CASE WHEN NOT archived THEN endpoint END AS endpoint,
             CASE WHEN NOT archived THEN target END AS target,CASE WHEN NOT archived THEN resource END AS resource,
             CASE WHEN NOT archived THEN auth END AS auth
            FROM connector_profile WHERE app_id=? AND agent_id=? AND scope=?
            """,app,agent,scope);
        return rows.isEmpty()?Map.of("revision",0L):rows.getFirst();
    }

    private boolean valid(String endpoint){
        if(endpoint==null||endpoint.length()>1024)return false;
        try{
            URI uri=URI.create(endpoint);
            return "https".equals(uri.getScheme())&&uri.getHost()!=null&&uri.getRawUserInfo()==null&&
                uri.getRawQuery()==null&&uri.getRawFragment()==null&&uri.getPort()!=0&&uri.getPort()<=65535&&
                uri.getRawPath().matches("[a-zA-Z0-9/._~-]*")&&uri.normalize().equals(uri);
        }catch(IllegalArgumentException e){return false;}
    }

    @PutMapping
    @Transactional
    Object save(@PathVariable UUID app,@PathVariable UUID agent,@PathVariable String scope,
                @RequestBody Profile profile,@AuthenticationPrincipal Jwt admin){
        authorize(app,agent,scope);
        if(!valid(profile.endpoint())||profile.target()==null||profile.resource()==null||
            !profile.target().matches("[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}")||
            !profile.resource().matches("[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}")||
            profile.auth()==null||!Set.of("bearer","api_key","oauth2").contains(profile.auth())||profile.revision()<0)throw Api.bad();
        int count=profile.revision()==0?api.db.update("""
            INSERT INTO connector_profile(app_id,agent_id,scope,endpoint,target,resource,auth)
            VALUES(?,?,?,?,?,?,?) ON CONFLICT DO NOTHING
            """,app,agent,scope,profile.endpoint(),profile.target(),profile.resource(),profile.auth()):
            api.db.update("""
            UPDATE connector_profile SET endpoint=?,target=?,resource=?,auth=?,revision=revision+1,
              archived=false,updated_at=now() WHERE app_id=? AND agent_id=? AND scope=? AND revision=?
            """,profile.endpoint(),profile.target(),profile.resource(),profile.auth(),app,agent,scope,profile.revision());
        return result(count,admin,app,agent,scope,profile.revision(),"CONNECTOR_SAVED",null);
    }

    @DeleteMapping
    @Transactional
    Object archive(@PathVariable UUID app,@PathVariable UUID agent,@PathVariable String scope,
                   @RequestParam long revision,@AuthenticationPrincipal Jwt admin){
        int count=api.db.update("""
            UPDATE connector_profile SET archived=true,revision=revision+1,updated_at=now()
            WHERE app_id=? AND agent_id=? AND scope=? AND revision=? AND NOT archived
            """,app,agent,scope,revision);
        return result(count,admin,app,agent,scope,revision,"CONNECTOR_ARCHIVED",null);
    }

    @GetMapping("/history")
    List<Map<String,Object>> history(@PathVariable UUID app,@PathVariable UUID agent,@PathVariable String scope){
        authorize(app,agent,scope);
        return api.db.queryForList("""
            SELECT revision,actor,event,source_revision,updated_at,archived,
                CASE WHEN NOT archived THEN endpoint END AS endpoint,
                CASE WHEN NOT archived THEN target END AS target,
                CASE WHEN NOT archived THEN resource END AS resource,
                CASE WHEN NOT archived THEN auth END AS auth
            FROM connector_history WHERE app_id=? AND agent_id=? AND scope=?
            ORDER BY revision DESC LIMIT 30
            """,app,agent,scope);
    }

    @PostMapping("/restore/{source}")
    @Transactional
    Object restore(@PathVariable UUID app,@PathVariable UUID agent,@PathVariable String scope,
                   @PathVariable long source,@RequestParam long revision,@AuthenticationPrincipal Jwt admin){
        authorize(app,agent,scope);
        if(source<1||source>=revision)throw Api.bad();
        int count=api.db.update("""
            UPDATE connector_profile p SET endpoint=h.endpoint,target=h.target,resource=h.resource,auth=h.auth,
              revision=p.revision+1,archived=false,updated_at=now()
            FROM connector_history h WHERE p.app_id=? AND p.agent_id=? AND p.scope=? AND p.revision=?
              AND h.app_id=p.app_id AND h.agent_id=p.agent_id AND h.scope=p.scope
              AND h.revision=? AND NOT h.archived
            """,app,agent,scope,revision,source);
        return result(count,admin,app,agent,scope,revision,"CONNECTOR_RESTORED",source);
    }

    private Object result(int count,Jwt admin,UUID app,UUID agent,String scope,long revision,String event,Long source){
        if(count!=1)throw new ResponseStatusException(HttpStatus.CONFLICT);
        int recorded=api.db.update("""
            INSERT INTO connector_history(app_id,agent_id,scope,revision,actor,event,source_revision,
              endpoint,target,resource,auth,archived,updated_at)
            SELECT app_id,agent_id,scope,revision,?,?,?,endpoint,target,resource,auth,archived,updated_at
            FROM connector_profile WHERE app_id=? AND agent_id=? AND scope=? AND revision=?
            """,admin.getSubject(),event,source,app,agent,scope,revision+1);
        if(recorded!=1)throw new ResponseStatusException(HttpStatus.CONFLICT);
        api.audit(event,admin.getSubject(),app+":"+agent+":"+scope+":"+(revision+1));
        return Map.of("revision",revision+1);
    }
}
