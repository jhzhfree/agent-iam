package io.agentiam;

import java.util.*;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

// A deliberately limited SCIM Users profile for the authenticated admin realm.
@RestController
@RequestMapping("/api/v1/admin")
public class Directory {
    static final String USERS="/scim/v2/Users";
    static final String CORE="urn:ietf:params:scim:schemas:core:2.0:User";
    static final String ENTERPRISE="urn:ietf:params:scim:schemas:extension:enterprise:2.0:User";
    static final String PROTOCOL="urn:ietf:params:scim:api:messages:2.0:";
    static final String MEDIA="application/scim+json";
    private final Api api;

    Directory(Api api) { this.api=api; }

    private static String text(Map<?,?> data,String key){
        var value=Api.str(data,key);
        if(value.length()>128 || !value.equals(value.strip()) || value.chars().anyMatch(Character::isISOControl))
            throw Api.bad();
        return value;
    }

    private static String version(Map<String,Object> row){
        return "W/\""+row.get("revision")+"\"";
    }

    private static Map<String,Object> user(Map<String,Object> row){
        return Map.of("schemas",List.of(CORE,ENTERPRISE),"id",row.get("id"),
            "externalId",row.get("external_id"),"userName",row.get("user_name"),
            "active",row.get("active"),ENTERPRISE,Map.of("department",row.get("department")),
            "meta",Map.of("resourceType","User","version",version(row)));
    }

    private Map<String,Object> read(UUID id,boolean lock){
        var rows=api.db.queryForList("SELECT * FROM directory_user WHERE id=?"+(lock?" FOR UPDATE":""),id);
        if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return rows.getFirst();
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<?> error(ResponseStatusException e){
        int status=e.getStatusCode().value();
        return ResponseEntity.status(status).contentType(MediaType.parseMediaType(MEDIA)).body(
            Map.of("schemas",List.of(PROTOCOL+"Error"),"status",Integer.toString(status),
                   "detail",switch(status){
                       case 409 -> "Duplicate identity or stale assignment";
                       case 412 -> "Directory version changed";
                       case 404 -> "Unknown user";
                       default -> "Invalid directory request";
                   }));
    }

    @Transactional
    @PostMapping(value=USERS,produces=MEDIA)
    ResponseEntity<?> create(@RequestBody Map<String,Object> body,@AuthenticationPrincipal Jwt admin){
        if(!(body.get("schemas") instanceof List<?> schemas) || !schemas.contains(CORE)
            || !(body.get("active") instanceof Boolean active))throw Api.bad();
        String department="";
        if(body.containsKey(ENTERPRISE)){
            if(!(body.get(ENTERPRISE) instanceof Map<?,?> ext))throw Api.bad();
            department=text(ext,"department");
        }
        UUID id=UUID.randomUUID();
        var rows=api.db.queryForList("""
            INSERT INTO directory_user(id,external_id,user_name,department,active) VALUES(?,?,?,?,?)
            ON CONFLICT DO NOTHING RETURNING *
            """,id,text(body,"externalId"),text(body,"userName"),department,active);
        if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.CONFLICT);
        api.audit("DIRECTORY_CREATED",admin.getSubject(),id.toString());
        return ResponseEntity.status(201).eTag(version(rows.getFirst())).body(user(rows.getFirst()));
    }

    @GetMapping(value=USERS+"/{id}",produces=MEDIA)
    ResponseEntity<?> get(@PathVariable UUID id){
        var row=read(id,false);
        return ResponseEntity.ok().eTag(version(row)).body(user(row));
    }

    @GetMapping(value=USERS,produces=MEDIA)
    Object list(@RequestParam(defaultValue="1") int startIndex,@RequestParam(defaultValue="50") int count,
                @RequestParam(required=false) String filter){
        if(startIndex<1||count<0||count>100)throw Api.bad();
        if(filter!=null){
            var match=java.util.regex.Pattern.compile("(?i)(userName|externalId) +eq +\"([^\"]{1,128})\"").matcher(filter);
            if(!match.matches())throw Api.bad();
            String sql=match.group(1).equalsIgnoreCase("userName")
                    ?"SELECT * FROM directory_user WHERE lower(user_name)=lower(?)"
                    :"SELECT * FROM directory_user WHERE external_id=?";
            var matches=api.db.queryForList(sql,match.group(2));
            var page=matches.stream().skip(startIndex-1L).limit(count).map(Directory::user).toList();
            return Map.of("schemas",List.of(PROTOCOL+"ListResponse"),"startIndex",startIndex,
                "itemsPerPage",page.size(),"totalResults",matches.size(),"Resources",page);
        }
        var rows=api.db.queryForList("SELECT * FROM directory_user ORDER BY id LIMIT ? OFFSET ?",count,startIndex-1);
        return Map.of("schemas",List.of(PROTOCOL+"ListResponse"),"startIndex",startIndex,
            "itemsPerPage",rows.size(),"totalResults",api.db.queryForObject("SELECT count(*) FROM directory_user",Long.class),
            "Resources",rows.stream().map(Directory::user).toList());
    }

    record Link(String local_subject,Long assignment_revision,Long user_revision) {}

    @Transactional
    @PutMapping("/directory/{id}/bindings/{agent}/{app}")
    Object link(@PathVariable UUID id,@PathVariable UUID agent,@PathVariable UUID app,
                @RequestBody Link link,@AuthenticationPrincipal Jwt admin){
        var row=read(id,true);
        if(!Boolean.TRUE.equals(row.get("active"))||!row.get("revision").equals(link.user_revision()))
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED);
        // Never transfer an existing owner or activate an unmanaged disabled binding.
        var rows=api.db.queryForList("""
            UPDATE binding SET owner_id=?, assignment_revision=assignment_revision+1,
                binding_epoch=CASE WHEN enabled THEN binding_epoch ELSE gen_random_uuid() END,enabled=true
            WHERE agent_id=? AND app_id=? AND local_subject=? AND assignment_revision=?
              AND ((owner_id IS NULL AND enabled) OR (owner_id=? AND NOT enabled))
            RETURNING owner_id,agent_id,app_id,assignment_revision
            """,id,agent,app,link.local_subject(),link.assignment_revision(),id);
        if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.CONFLICT);
        api.audit("DIRECTORY_LINKED",admin.getSubject(),id+":"+agent+":"+app);
        return rows.getFirst();
    }

    record Change(Map<String,Object> row,List<String> clients) {}

    @PatchMapping(value=USERS+"/{id}",produces=MEDIA)
    ResponseEntity<?> patch(@PathVariable UUID id,@RequestHeader(value="If-Match",required=false) String match,
                            @RequestBody Map<String,Object> body,@AuthenticationPrincipal Jwt admin){
        if(!List.of(PROTOCOL+"PatchOp").equals(body.get("schemas"))
            ||!(body.get("Operations") instanceof List<?> ops)||ops.size()!=1
            ||!(ops.getFirst() instanceof Map<?,?> op)||!"replace".equalsIgnoreCase(text(op,"op"))
            ||!"active".equalsIgnoreCase(text(op,"path"))||!(op.get("value") instanceof Boolean active))
            throw Api.bad();
        Change change=api.tx.execute(status->{
            var row=read(id,true);
            if(!version(row).equals(match))throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED);
            if(!active.equals(row.get("active"))){
                row=api.one("UPDATE directory_user SET active=?,revision=revision+1 WHERE id=? RETURNING *",active,id);
                if(!active){
                    api.db.update("""
                        UPDATE binding SET enabled=false,binding_epoch=gen_random_uuid(),
                          assignment_revision=assignment_revision+1 WHERE owner_id=?
                        """,id);
                    api.db.update("""
                        UPDATE api_key k SET enabled=false FROM binding b
                        WHERE b.owner_id=? AND b.agent_id=k.agent_id AND b.app_id=k.app_id AND k.enabled
                        """,id);
                    api.db.update("""
                        UPDATE enrollment e SET status='REVOKED' FROM binding b
                        WHERE b.owner_id=? AND b.agent_id=e.agent_id AND b.app_id=e.app_id AND e.status<>'REVOKED'
                        """,id);
                }
                api.audit(active?"DIRECTORY_REACTIVATED":"DIRECTORY_OFFBOARDED",admin.getSubject(),id+":"+row.get("revision"));
            }
            // Repeating a deactivation retries only already-revoked clients.
            List<String> clients=active?List.of():api.db.queryForList("""
                SELECT DISTINCT e.kc_id FROM enrollment e JOIN binding b
                  ON b.agent_id=e.agent_id AND b.app_id=e.app_id
                WHERE b.owner_id=? AND e.status='REVOKED' AND e.kc_id IS NOT NULL
                """,String.class,id);
            return new Change(row,clients);
        });
        int failed=0;
        for(String client:change.clients()){
            try{api.kc.disable(client);}catch(Exception e){failed++;}
        }
        if(failed>0)api.audit("DIRECTORY_SYNC_FAILED",admin.getSubject(),id+":"+failed);
        return ResponseEntity.ok().eTag(version(change.row()))
            .header("X-Keycloak-Sync",failed==0?"OK":"FAILED")
            .header("X-Failed-Clients",Integer.toString(failed)).body(user(change.row()));
    }
}
