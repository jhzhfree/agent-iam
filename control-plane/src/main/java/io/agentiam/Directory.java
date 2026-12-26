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

    record Change(Map<String,Object> row,List<UUID> jobs) {}

    @PatchMapping(value=USERS+"/{id}",produces=MEDIA)
    ResponseEntity<?> patch(@PathVariable UUID id,@RequestHeader(value="If-Match",required=false) String match,
                            @RequestBody Map<String,Object> body,@AuthenticationPrincipal Jwt admin){
        if(!List.of(PROTOCOL+"PatchOp").equals(body.get("schemas"))
            ||!(body.get("Operations") instanceof List<?> ops)||ops.size()!=1
            ||!(ops.getFirst() instanceof Map<?,?> op)||!"replace".equalsIgnoreCase(text(op,"op")))throw Api.bad();
        boolean transfer=(ENTERPRISE+":department").equalsIgnoreCase(text(op,"path"));
        if(!transfer && (!"active".equalsIgnoreCase(text(op,"path"))||!(op.get("value") instanceof Boolean)))
            throw Api.bad();
        Change change=api.tx.execute(status->{
            var row=read(id,true);
            if(!version(row).equals(match))throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED);
            boolean active=(Boolean)row.get("active");
            String department=transfer?text(op,"value"):(String)row.get("department");
            if(!transfer)active=(Boolean)op.get("value");
            boolean moved=!department.equals(row.get("department"));
            if(moved || !Boolean.valueOf(active).equals(row.get("active"))){
                row=api.one("UPDATE directory_user SET active=?,department=?,revision=revision+1 WHERE id=? RETURNING *",active,department,id);
                if(moved || !active){
                    api.db.update("UPDATE task_delegation SET revoked=true WHERE owner_id=? AND NOT revoked",id);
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
                api.audit(moved?"DIRECTORY_TRANSFERRED":active?"DIRECTORY_REACTIVATED":"DIRECTORY_OFFBOARDED",admin.getSubject(),id+":"+row.get("revision"));
            }
            if(!active || transfer){
                api.db.update("""
                    INSERT INTO directory_disable(owner_id,client)
                    SELECT DISTINCT b.owner_id,e.kc_id FROM enrollment e JOIN binding b
                      ON b.agent_id=e.agent_id AND b.app_id=e.app_id
                    WHERE b.owner_id=? AND e.status='REVOKED' AND e.kc_id IS NOT NULL
                    ON CONFLICT DO NOTHING
                    """,id);
            }
            return new Change(row,!active || transfer ? api.db.queryForList(
                "SELECT id FROM directory_disable WHERE owner_id=?",UUID.class,id):List.of());
        });
        int failed=0;
        for(UUID job:change.jobs()){
            if(!disable(job,admin.getSubject(),false))failed++;
        }
        return ResponseEntity.ok().eTag(version(change.row()))
            .header("X-Keycloak-Sync",failed==0?"OK":"FAILED")
            .header("X-Failed-Clients",Integer.toString(failed)).body(user(change.row()));
    }

    boolean retryDue(){
        return Boolean.TRUE.equals(api.tx.execute(status->{
            var ids=api.db.queryForList("""
                SELECT id FROM directory_disable WHERE next_attempt<=now()
                ORDER BY next_attempt,id LIMIT 1 FOR UPDATE SKIP LOCKED
                """,UUID.class);
            if(ids.isEmpty())return false;
            disable(ids.getFirst(),"system:directory-retry",false);
            return true;
        }));
    }

    // One job per transaction. A crash after the remote PUT can safely repeat the disable.
    private boolean disable(UUID job,String actor,boolean manual){
        return Boolean.TRUE.equals(api.tx.execute(status->{
            var rows=api.db.queryForList("SELECT owner_id,client FROM directory_disable WHERE id=? FOR UPDATE",job);
            if(rows.isEmpty()){
                if(manual)throw new ResponseStatusException(HttpStatus.CONFLICT);
                return true;
            }
            var row=rows.getFirst();
            String client=(String)row.get("client");
            boolean ok=false;
            if(Boolean.TRUE.equals(api.db.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM enrollment WHERE kc_id=? AND status='REVOKED')
                AND NOT EXISTS (SELECT 1 FROM enrollment WHERE kc_id=? AND status<>'REVOKED')
                """,Boolean.class,client,client))){
                try{api.kc.disable(client);ok=true;}catch(Exception unavailable){ /* retain for retry */ }
            }
            if(ok)api.db.update("DELETE FROM directory_disable WHERE id=?",job);
            else {
                var updated=api.one("""
                    UPDATE directory_disable SET attempts=attempts+1,last_attempt=clock_timestamp(),
                      next_attempt=CASE WHEN attempts<4 THEN clock_timestamp() +
                        interval '1 minute' * (1 << attempts) END
                    WHERE id=? RETURNING attempts
                    """,job);
                if(updated.get("attempts").equals(5))
                    api.audit("DIRECTORY_SYNC_ALERT",actor,row.get("owner_id")+":"+job);
            }
            api.audit(ok?"DIRECTORY_SYNC_COMPLETED":"DIRECTORY_SYNC_FAILED",actor,row.get("owner_id")+":"+job);
            return ok;
        }));
    }

    @PostMapping("/directory/pending/{job}/retry")
    Object retry(@PathVariable UUID job,@AuthenticationPrincipal Jwt admin){
        return Map.of("completed",disable(job,admin.getSubject(),true));
    }

    @GetMapping("/directory/pending/summary")
    Object summary(@RequestParam(required=false) UUID owner){
        return api.one("""
            SELECT count(*) AS total,count(*) FILTER (WHERE next_attempt IS NULL) AS alerts,
                   count(*) FILTER (WHERE next_attempt<=now()) AS due,min(created_at) AS oldest
            FROM directory_disable WHERE (?::uuid IS NULL OR owner_id=?)
            """,owner,owner);
    }

    @GetMapping("/directory/pending")
    Object pending(@RequestParam(required=false) UUID owner){
        return api.db.queryForList("""
            SELECT id,owner_id,attempts,created_at,last_attempt,next_attempt,
                   next_attempt IS NULL AS alert FROM directory_disable
            WHERE (?::uuid IS NULL OR owner_id=?) ORDER BY alert DESC,created_at,id LIMIT 100
            """,owner,owner);
    }

    @GetMapping("/directory/events")
    Object events(@RequestParam(required=false) UUID owner,@RequestParam(required=false) Long before,
                  @RequestParam(required=false) String type){
        if((before!=null && before<1)||(type!=null&&!type.matches("[A-Z_]{1,64}")))throw Api.bad();
        return api.db.queryForList("""
            SELECT id::text AS id,created_at,event_type,owner_id,actor,detail FROM identity_event e
            WHERE owner_id IS NOT NULL AND (?::text IS NULL OR owner_id=?)
              AND (?::bigint IS NULL OR e.id<?) AND (?::text IS NULL OR event_type=?)
            ORDER BY e.id DESC LIMIT 50
            """,owner==null?null:owner.toString(),owner==null?null:owner.toString(),before,before,type,type);
    }

    static final String GROUPS="/scim/v2/Groups";
    static final String GROUP="urn:ietf:params:scim:schemas:core:2.0:Group";

    private Map<String,Object> group(UUID id,boolean lock){
        var rows=api.db.queryForList("SELECT * FROM directory_group WHERE id=?"+(lock?" FOR UPDATE":" FOR SHARE"),id);
        if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return rows.getFirst();
    }

    private Map<String,Object> resource(Map<String,Object> row){
        var members=api.db.queryForList("SELECT user_id AS value FROM directory_member WHERE group_id=? ORDER BY user_id",row.get("id"));
        return Map.of("schemas",List.of(GROUP),"id",row.get("id"),"displayName",row.get("display_name"),
            "externalId",row.get("external_id"),"members",members,
            "meta",Map.of("resourceType","Group","version",version(row)));
    }

    private void replaceMembers(UUID id,Object members){
        if(!(members instanceof List<?> list)||list.size()>1000)throw Api.bad();
        Set<UUID> ids=new TreeSet<>();
        Map<UUID,String> versions=new HashMap<>();
        for(Object item:list){
            if(!(item instanceof Map<?,?> entry)||(entry.containsKey("type")&&!"User".equals(entry.get("type"))))throw Api.bad();
            try{
                UUID user=UUID.fromString(text(entry,"value"));
                if(!ids.add(user))throw Api.bad();
                if(entry.containsKey("version"))versions.put(user,text(entry,"version"));
            }catch(IllegalArgumentException e){throw Api.bad();}
        }
        api.db.update("DELETE FROM directory_member WHERE group_id=?",id);
        for(UUID user:ids){
            var person=read(user,true);
            if(versions.containsKey(user)&&!version(person).equals(versions.get(user)))
                throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED);
            if(!Boolean.TRUE.equals(person.get("active")))throw new ResponseStatusException(HttpStatus.CONFLICT);
            api.db.update("INSERT INTO directory_member(group_id,user_id,user_revision) VALUES(?,?,?)",id,user,person.get("revision"));
        }
    }

    @Transactional
    @PostMapping(value=GROUPS,produces=MEDIA)
    ResponseEntity<?> createGroup(@RequestBody Map<String,Object> body,@AuthenticationPrincipal Jwt admin){
        if(!List.of(GROUP).equals(body.get("schemas")))throw Api.bad();
        UUID id=UUID.randomUUID();
        if(api.db.update("INSERT INTO directory_group(id,external_id,display_name) VALUES(?,?,?) ON CONFLICT DO NOTHING",
            id,text(body,"externalId"),text(body,"displayName"))!=1)throw new ResponseStatusException(HttpStatus.CONFLICT);
        api.db.update("INSERT INTO organization_path VALUES(?,?,0)",id,id);
        replaceMembers(id,body.getOrDefault("members",List.of()));
        api.audit("DIRECTORY_GROUP_CREATED",admin.getSubject(),id.toString());
        var row=group(id,false);
        return ResponseEntity.status(201).eTag(version(row)).body(resource(row));
    }

    @Transactional
    @GetMapping(value=GROUPS+"/{id}",produces=MEDIA)
    ResponseEntity<?> getGroup(@PathVariable UUID id){
        var row=group(id,false);
        return ResponseEntity.ok().eTag(version(row)).body(resource(row));
    }

    @Transactional
    @GetMapping(value=GROUPS,produces=MEDIA)
    Object groups(@RequestParam String filter,@RequestParam(defaultValue="false") boolean includeVersions){
        var match=java.util.regex.Pattern.compile("(?i)externalId +eq +\"([^\"]{1,128})\"").matcher(filter);
        if(!match.matches())throw Api.bad();
        var rows=api.db.queryForList("SELECT * FROM directory_group WHERE external_id=? FOR SHARE",match.group(1));
        return Map.of("schemas",List.of(PROTOCOL+"ListResponse"),"startIndex",1,"totalResults",rows.size(),
            "itemsPerPage",rows.size(),"Resources",rows.stream().map(row->{
                var result=resource(row);
                if(!includeVersions)return result;
                var detailed=new HashMap<>(result);
                detailed.put("members",api.db.queryForList("""
                    SELECT m.user_id AS value,u.external_id AS "externalId",
                      m.user_revision=u.revision AND u.active AS current
                    FROM directory_member m JOIN directory_user u ON m.user_id=u.id
                    WHERE m.group_id=? ORDER BY m.user_id
                    """,row.get("id")));
                return detailed;
            }).toList());
    }

    @Transactional
    @PatchMapping(value=GROUPS+"/{id}",produces=MEDIA)
    ResponseEntity<?> patchGroup(@PathVariable UUID id,@RequestHeader(value="If-Match",required=false) String match,
                                 @RequestBody Map<String,Object> body,@AuthenticationPrincipal Jwt admin){
        if(!List.of(PROTOCOL+"PatchOp").equals(body.get("schemas"))
            ||!(body.get("Operations") instanceof List<?> ops)||ops.size()!=1
            ||!(ops.getFirst() instanceof Map<?,?> op)||!"replace".equalsIgnoreCase(text(op,"op"))
            ||!"members".equalsIgnoreCase(text(op,"path")))throw Api.bad();
        Organization.advance(api);
        if(!version(group(id,true)).equals(match))throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED);
        replaceMembers(id,op.get("value"));
        api.db.update("UPDATE directory_group SET revision=revision+1 WHERE id=?",id);
        // Invalidate approvals even if a user leaves and subsequently rejoins.
        api.db.update("UPDATE application_group SET revision=revision+1 WHERE position_group_id=? OR directory_group_id IN (SELECT ancestor FROM organization_path WHERE descendant=?)",id,id);
        api.db.update("UPDATE workforce_app SET revision=revision+1 WHERE (review_days>0 OR EXISTS (SELECT 1 FROM protection_scope WHERE workforce_client_id=workforce_app.client_id)) AND directory_group_id IN (SELECT ancestor FROM organization_path WHERE descendant=?)",id);
        var row=group(id,false);
        api.audit("DIRECTORY_MEMBERS_REPLACED",admin.getSubject(),id+":"+row.get("revision"));
        return ResponseEntity.ok().eTag(version(row)).body(resource(row));
    }

    record Requirement(UUID directory_group_id,Long revision,Long directory_revision) {}

    @Transactional
    @PutMapping("/applications/{app}/groups/{id}/directory")
    Object requireMembership(@PathVariable UUID app,@PathVariable UUID id,@RequestBody Requirement request,
                             @AuthenticationPrincipal Jwt admin){
        Organization.advance(api);
        if(!group(request.directory_group_id(),false).get("revision").equals(request.directory_revision()))
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED);
        var rows=api.db.queryForList("""
            UPDATE application_group SET directory_group_id=?,revision=revision+1
            WHERE app_id=? AND id=? AND revision=? RETURNING id,revision,directory_group_id
            """,request.directory_group_id(),app,id,request.revision());
        if(rows.isEmpty())throw new ResponseStatusException(HttpStatus.CONFLICT);
        api.audit("DIRECTORY_REQUIRED",admin.getSubject(),app+":"+id+":"+request.directory_group_id());
        return rows.getFirst();
    }

    @GetMapping("/directory/groups/{id}/reconciliation")
    Object reconciliation(@PathVariable UUID id){
        group(id,false);
        return api.db.queryForList("""
            SELECT g.app_id,g.id AS group_id,b.agent_id,b.owner_id,m.group_id AS source_group_id,
              CASE WHEN b.owner_id IS NULL THEN 'UNLINKED'
                   WHEN NOT u.active THEN 'INACTIVE'
                   WHEN m.user_id IS NULL THEN 'NOT_MEMBER'
                   WHEN m.user_revision<>u.revision THEN 'STALE'
                   ELSE 'MATCH' END AS membership
            FROM application_group g JOIN binding b ON b.app_id=g.app_id AND b.group_id=g.id
            LEFT JOIN directory_user u ON u.id=b.owner_id
            LEFT JOIN LATERAL (
                SELECT dm.user_id,dm.user_revision,dm.group_id FROM organization_path p
                JOIN directory_member dm ON dm.group_id=p.descendant
                WHERE p.ancestor=g.directory_group_id AND dm.user_id=b.owner_id
                ORDER BY dm.user_revision DESC,p.depth,dm.group_id LIMIT 1
            ) m ON true
            WHERE g.directory_group_id=? ORDER BY g.app_id,g.id,b.agent_id
            """,id);
    }
}
