package io.agentiam;

import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/admin/certification/{app}/separation")
public class Separation {
    private final Api api;
    Separation(Api api){this.api=api;}

    record Pair(String first,String second,String ticket){}
    record Change(String action,UUID request){}

    @GetMapping
    List<Map<String,Object>> list(@PathVariable UUID app,@AuthenticationPrincipal Jwt admin){
        return api.db.queryForList("""
            SELECT id,first_scope,second_scope,ticket,removal_id,removal_by=? AS mine,
                   removal_at+interval '72 hours'<=statement_timestamp() AS expired
            FROM separation_rule WHERE app_id=? ORDER BY first_scope,second_scope
            """,admin.getSubject(),app);
    }

    @PostMapping
    @Transactional
    Object create(@PathVariable UUID app,@RequestBody Pair pair,@AuthenticationPrincipal Jwt admin){
        if(pair.first()==null||pair.second()==null||pair.first().equals(pair.second())||
           !GatewayAccess.ROUTE.matcher(pair.first()).matches()||!GatewayAccess.ROUTE.matcher(pair.second()).matches()||
           pair.ticket()==null||!pair.ticket().matches("[a-zA-Z0-9_.:-]{1,128}"))throw Api.bad();
        var scopes=new TreeSet<>(List.of(pair.first(),pair.second()));
        var rows=api.db.queryForList("""
            INSERT INTO separation_rule(app_id,first_scope,second_scope,ticket,created_by)
            SELECT id,?,?,?,? FROM application WHERE id=? ON CONFLICT DO NOTHING RETURNING id
            """,scopes.first(),scopes.last(),pair.ticket(),admin.getSubject(),app);
        if(rows.isEmpty())throw conflict();
        api.audit("SOD_CREATED",admin.getSubject(),app+":"+rows.getFirst().get("id")+":"+pair.ticket()+":"+String.join(",",scopes));
        return rows.getFirst();
    }

    @PostMapping("/{rule}")
    @Transactional
    Object change(@PathVariable UUID app,@PathVariable UUID rule,@RequestBody Change change,@AuthenticationPrincipal Jwt admin){
        String subject=admin.getSubject();
        UUID request=change.request();
        int updated;
        if("REQUEST".equals(change.action())&&request==null){
            request=UUID.randomUUID();
            updated=api.db.update("""
                UPDATE separation_rule SET removal_id=?,removal_by=?,removal_at=statement_timestamp()
                WHERE app_id=? AND id=? AND (removal_id IS NULL OR removal_at+interval '72 hours'<=statement_timestamp())
                """,request,subject,app,rule);
        }else if("APPROVE".equals(change.action())&&request!=null){
            updated=api.db.update("""
                DELETE FROM separation_rule WHERE app_id=? AND id=? AND removal_id=? AND removal_by<>?
                AND removal_at+interval '72 hours'>statement_timestamp()
                """,app,rule,request,subject);
        }else if("CANCEL".equals(change.action())&&request!=null){
            updated=api.db.update("""
                UPDATE separation_rule SET removal_id=NULL,removal_by=NULL,removal_at=NULL
                WHERE app_id=? AND id=? AND removal_id=?
                """,app,rule,request);
        }else throw Api.bad();
        if(updated!=1)throw conflict();
        api.audit("SOD_REMOVAL_"+change.action(),subject,app+":"+rule+":"+request);
        return Map.of("request",request);
    }

    private static ResponseStatusException conflict(){return new ResponseStatusException(HttpStatus.CONFLICT);}
}
