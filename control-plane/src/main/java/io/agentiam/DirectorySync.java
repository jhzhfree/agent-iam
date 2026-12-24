package io.agentiam;

import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Narrow machine endpoint. All mutations reuse the audited SCIM lifecycle transactions. */
@RestController
@RequestMapping("/api/v1/sync/scim/v2")
public class DirectorySync {
    private final Directory directory;
    private final Api api;
    DirectorySync(Directory directory,Api api){this.directory=directory;this.api=api;}

    private static ResponseStatusException forbidden(){return new ResponseStatusException(HttpStatus.FORBIDDEN);}
    static String source(Jwt token){
        String source=token.getClaimAsString("directory_source");
        if(source==null || !source.matches("[a-z][a-z0-9_-]{0,31}") ||
           !("agentiam-sync-"+source).equals(token.getClaimAsString("azp")) ||
           token.getSubject()==null || !token.getExpiresAt().isAfter(java.time.Instant.now()))throw forbidden();
        return source;
    }
    private static void check(String source,Object external,boolean group){
        String prefix=source+(group?":group:":":");
        if(!(external instanceof String key)||!key.startsWith(prefix)||
           !key.substring(prefix.length()).matches("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}"))throw forbidden();
    }
    private static String lookup(String source,String filter,boolean group){
        var m=java.util.regex.Pattern.compile("externalId eq \"([^\"]+)\"").matcher(filter);
        if(!m.matches())throw forbidden();
        check(source,m.group(1),group);
        return filter;
    }

    @GetMapping("/Users")
    Object users(@RequestParam String filter,@AuthenticationPrincipal Jwt token){
        String src=source(token);
        if(filter.startsWith("userName eq \"")){
            // Cross-source name collisions reveal occupancy only.
            var result=(Map<?,?>)directory.list(1,1,filter);
            boolean taken=!((List<?>)result.get("Resources")).isEmpty();
            return Map.of("totalResults",taken?1:0,"Resources",taken?List.of(Map.of("occupied",true)):List.of());
        }
        return directory.list(1,1,lookup(src,filter,false));
    }
    @PostMapping("/Users")
    Object create(@RequestBody Map<String,Object> body,@AuthenticationPrincipal Jwt token){
        check(source(token),body.get("externalId"),false);
        return directory.create(body,token);
    }
    private static Map<?,?> operation(Map<String,Object> body){
        if(!(body.get("Operations") instanceof List<?> ops)||ops.size()!=1||
           !(ops.getFirst() instanceof Map<?,?> op))throw Api.bad();
        return op;
    }
    @PatchMapping("/Users/{id}")
    Object patch(@PathVariable UUID id,@RequestHeader("If-Match") String version,
                 @RequestBody Map<String,Object> body,@AuthenticationPrincipal Jwt token){
        check(source(token),api.one("SELECT external_id FROM directory_user WHERE id=?",id).get("external_id"),false);
        var op=operation(body);
        if(!((Directory.ENTERPRISE+":department").equals(op.get("path")) ||
             ("active".equals(op.get("path"))&&Boolean.FALSE.equals(op.get("value")))))throw forbidden();
        return directory.patch(id,version,body,token);
    }

    private void members(String src,Object value,UUID group){
        if(!(value instanceof List<?> list)||list.size()>1000)throw Api.bad();
        for(Object item:list){
            if(!(item instanceof Map<?,?> member)||!(member.get("version") instanceof String))throw Api.bad();
            UUID user=UUID.fromString(String.valueOf(member.get("value")));
            var row=api.one("""
                SELECT u.external_id,EXISTS(SELECT 1 FROM directory_member m WHERE m.user_id=u.id
                  AND m.group_id=? AND m.user_revision<>u.revision) AS stale FROM directory_user u WHERE u.id=?
                """,group,user);
            check(src,row.get("external_id"),false);
            if(Boolean.TRUE.equals(row.get("stale")))throw forbidden();
        }
    }
    private void existing(String src,UUID group){
        for(var id:api.db.queryForList("""
            SELECT u.external_id FROM directory_member m JOIN directory_user u ON u.id=m.user_id
            WHERE m.group_id=?
            """,String.class,group))check(src,id,false);
    }
    @Transactional
    @GetMapping("/Groups")
    Object groups(@RequestParam String filter,@AuthenticationPrincipal Jwt token){
        String src=source(token);
        var result=(Map<?,?>)directory.groups(lookup(src,filter,true),true);
        for(Object row:(List<?>)result.get("Resources"))existing(src,(UUID)((Map<?,?>)row).get("id"));
        return result;
    }
    @Transactional
    @PostMapping("/Groups")
    Object createGroup(@RequestBody Map<String,Object> body,@AuthenticationPrincipal Jwt token){
        String src=source(token);
        check(src,body.get("externalId"),true);
        members(src,body.get("members"),null);
        return directory.createGroup(body,token);
    }
    @Transactional
    @PatchMapping("/Groups/{id}")
    Object replace(@PathVariable UUID id,@RequestHeader("If-Match") String version,
                   @RequestBody Map<String,Object> body,@AuthenticationPrincipal Jwt token){
        String src=source(token);
        api.one("SELECT revision FROM organization_state FOR UPDATE");
        check(src,api.one("SELECT external_id FROM directory_group WHERE id=? FOR UPDATE",id).get("external_id"),true);
        existing(src,id);
        members(src,operation(body).get("value"),id);
        return directory.patchGroup(id,version,body,token);
    }
}
