package io.agentiam;

import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/admin/directory/organization")
public class Organization {
    private final Api api;
    Organization(Api api){this.api=api;}

    // Serialize changes to the tree, direct rosters and application mappings.
    static void advance(Api api){
        api.db.update("UPDATE organization_state SET revision=revision+1");
    }

    private long revision(boolean write){
        return api.db.queryForObject("SELECT revision FROM organization_state FOR "+(write?"UPDATE":"SHARE"),Long.class);
    }

    private static ResponseStatusException conflict(){
        return new ResponseStatusException(HttpStatus.CONFLICT);
    }

    @Transactional
    @GetMapping
    Object tree(){
        long rev=revision(false);
        var nodes=api.db.queryForList("""
            SELECT g.id,g.external_id,g.display_name,p.ancestor AS parent_id
            FROM directory_group g LEFT JOIN organization_path p ON p.descendant=g.id AND p.depth=1
            ORDER BY g.external_id
            """);
        return Map.of("revision",rev,"nodes",nodes);
    }

    record Move(UUID child,UUID parent,Boolean detach,Long revision) {}
    record Review(Boolean approve) {}

    @Transactional
    @PostMapping("/moves")
    Object propose(@RequestBody Move move,@AuthenticationPrincipal Jwt admin){
        if(move.child()==null || move.detach()==null || move.detach()!=(move.parent()==null))throw Api.bad();
        if(!Objects.equals(move.revision(),revision(true)))throw conflict();
        var current=api.db.queryForList("SELECT ancestor FROM organization_path WHERE descendant=? AND depth=1",
            UUID.class,move.child());
        if(Objects.equals(current.isEmpty()?null:current.getFirst(),move.parent()))throw conflict();
        Integer height=api.db.queryForObject("SELECT max(depth) FROM organization_path WHERE ancestor=?",Integer.class,move.child());
        if(height==null)throw Api.bad();
        if(move.parent()!=null){
            Integer depth=api.db.queryForObject("SELECT max(depth) FROM organization_path WHERE descendant=?",Integer.class,move.parent());
            if(depth==null || depth+height+1>7 || api.db.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM organization_path WHERE ancestor=? AND descendant=?)",
                Boolean.class,move.child(),move.parent()))throw Api.bad();
        }
        UUID id=UUID.randomUUID();
        api.db.update("INSERT INTO organization_move(id,child,parent,revision,proposer) VALUES(?,?,?,?,?)",
            id,move.child(),move.parent(),move.revision(),admin.getSubject());
        api.audit("ORG_PROPOSED",admin.getSubject(),id+":"+move.child()+":"+move.parent());
        return Map.of("id",id);
    }

    @Transactional
    @GetMapping("/moves/{id}")
    Object preview(@PathVariable UUID id){
        long rev=revision(false);
        var move=pending(id,rev);
        String changes="""
            WITH changed AS (
              SELECT ancestor,-1 AS delta FROM organization_path WHERE descendant=? AND depth>0
              UNION ALL SELECT ancestor,1 FROM organization_path WHERE descendant=?
            )
            """;
        var impact=api.db.queryForList(changes+"""
            SELECT g.app_id,g.id AS group_id,g.directory_group_id,sum(c.delta) AS direction
            FROM changed c JOIN application_group g ON g.directory_group_id=c.ancestor
            GROUP BY g.app_id,g.id HAVING sum(c.delta)<>0
            """,move.get("child"),move.get("parent"));
        var apps=api.db.queryForList(changes+"""
            SELECT a.client_id,a.name,sum(c.delta) AS direction FROM changed c
            JOIN workforce_app a ON a.directory_group_id=c.ancestor AND a.enabled
            GROUP BY a.client_id HAVING sum(c.delta)<>0 ORDER BY a.client_id
            """,move.get("child"),move.get("parent"));
        return Map.of("move",move,"affected_groups",impact,"affected_apps",apps);
    }

    private Map<String,Object> pending(UUID id,long rev){
        var rows=api.db.queryForList("""
            SELECT * FROM organization_move WHERE id=? AND decision IS NULL
              AND revision=? AND expires_at>clock_timestamp()
            """,id,rev);
        if(rows.isEmpty())throw conflict();
        return rows.getFirst();
    }

    @Transactional
    @PostMapping("/moves/{id}/review")
    Object review(@PathVariable UUID id,@RequestBody Review review,@AuthenticationPrincipal Jwt admin){
        if(review.approve()==null)throw Api.bad();
        var move=pending(id,revision(true));
        if(admin.getSubject().equals(move.get("proposer")))throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        String decision=review.approve()?"APPROVED":"REJECTED";
        api.db.update("UPDATE organization_move SET reviewer=?,decision=? WHERE id=?",admin.getSubject(),decision,id);
        if(review.approve()){
            Object child=move.get("child"),parent=move.get("parent");
            // Invalidate approvals on both sides, including shared ancestors.
            api.db.update("""
                UPDATE application_group SET revision=revision+1 WHERE directory_group_id IN
                (SELECT ancestor FROM organization_path WHERE (descendant=? AND depth>0) OR descendant=?)
                """,child,parent);
            api.db.update("""
                UPDATE workforce_app SET revision=revision+1 WHERE (review_days>0 OR EXISTS (SELECT 1 FROM protection_scope WHERE workforce_client_id=workforce_app.client_id)) AND directory_group_id IN
                (SELECT ancestor FROM organization_path WHERE (descendant=? AND depth>0) OR descendant=?)
                """,child,parent);
            api.db.update("""
                DELETE FROM organization_path WHERE ancestor IN
                  (SELECT ancestor FROM organization_path WHERE descendant=? AND depth>0)
                AND descendant IN (SELECT descendant FROM organization_path WHERE ancestor=?)
                """,child,child);
            if(parent!=null)api.db.update("""
                INSERT INTO organization_path
                SELECT a.ancestor,d.descendant,a.depth+d.depth+1
                FROM organization_path a CROSS JOIN organization_path d
                WHERE a.descendant=? AND d.ancestor=?
                """,parent,child);
            advance(api);
        }
        api.audit("ORG_"+decision,admin.getSubject(),id.toString());
        return Map.of("decision",decision);
    }
}
