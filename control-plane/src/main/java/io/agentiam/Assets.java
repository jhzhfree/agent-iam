package io.agentiam;

import java.util.*;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/assets")
public class Assets {
    private final Api api;
    Assets(Api api){this.api=api;}

    // Keep policy-only and unassigned records visible. Never expand a policy
    // to all agents of an application: that would invent binding permissions.
    private static final String INVENTORY="""
        WITH declared AS (
            SELECT DISTINCT b.app_id,b.agent_id,s.scope
            FROM binding b CROSS JOIN LATERAL unnest(string_to_array(b.scopes,' ')) s(scope)
            WHERE s.scope ~ '^proxy:(llm|agent|api|mcp):[a-z][a-z0-9_-]{0,62}$'
        ), routes AS (
            SELECT app_id,agent_id,scope FROM declared
            UNION SELECT app_id,agent_id,scope FROM route_coverage
        ), catalog AS (
            SELECT 'application' AS kind,id AS app_id,NULL::uuid AS agent_id,NULL::text AS scope FROM application
            UNION ALL SELECT 'identity',NULL,id,NULL FROM agent
            UNION ALL SELECT 'binding',app_id,agent_id,NULL FROM binding
            UNION ALL SELECT split_part(scope,':',2),app_id,agent_id,scope FROM routes
            UNION ALL SELECT split_part(g.scope,':',2),g.app_id,NULL,g.scope FROM gateway_access g
                WHERE NOT EXISTS(SELECT FROM routes r WHERE r.app_id=g.app_id AND r.scope=g.scope)
        ), inventory AS (
            SELECT k.*,a.name AS application,g.name AS agent,
                (coalesce(a.enabled,true) AND coalesce(g.enabled,true) AND
                 (k.app_id IS NULL OR k.agent_id IS NULL OR
                  (coalesce(b.enabled,false) AND (b.valid_until IS NULL OR b.valid_until>now())))) AS active,
                b.owner_id IS NOT NULL AS linked, d.scope IS NOT NULL AS declared,
                coalesce(p.enabled,false) AS policy_enabled,coalesce(c.required,false) AS required,
                coalesce(c.expected_mode,c.execution_mode) AS mode,
                CASE WHEN k.scope IS NULL THEN NULL WHEN k.agent_id IS NULL THEN 'UNASSIGNED'
                     ELSE coalesce(c.finding,'UNLISTED') END AS finding
            FROM catalog k LEFT JOIN application a ON a.id=k.app_id LEFT JOIN agent g ON g.id=k.agent_id
            LEFT JOIN binding b ON b.app_id=k.app_id AND b.agent_id=k.agent_id
            LEFT JOIN gateway_access p ON p.app_id=k.app_id AND p.scope=k.scope
            LEFT JOIN declared d ON d.app_id=k.app_id AND d.agent_id=k.agent_id AND d.scope=k.scope
            LEFT JOIN route_coverage c ON c.app_id=k.app_id AND c.agent_id=k.agent_id AND c.scope=k.scope
        ), assets AS (
            SELECT *, (NOT active OR (scope IS NOT NULL AND
                (NOT declared OR NOT policy_enabled OR finding<>'VERIFIED' OR
                 (mode IS NOT DISTINCT FROM 'on_behalf_of' AND NOT linked)))) AS issue FROM inventory
        )
        """;
    @GetMapping
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Map<String,Object> list(@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="") String kind,
                            @RequestParam(defaultValue="false") boolean issues,@RequestParam(defaultValue="1") int page){
        if(q.length()>128||page<1||!Set.of("","identity","application","binding","api","llm","mcp","agent").contains(kind))
            throw Api.bad();
        var summary=api.one(INVENTORY+"""
            SELECT count(*) FILTER(WHERE kind='application') AS applications,
             count(*) FILTER(WHERE kind='identity') AS agents,count(*) FILTER(WHERE kind='binding') AS bindings,
             count(scope) AS routes,count(*) FILTER(WHERE required) AS required,
             count(*) FILTER(WHERE required AND finding='VERIFIED') AS verified,
             count(*) FILTER(WHERE issue) AS issues FROM assets
            """);
        String filter="""
            FROM assets WHERE (?='' OR kind=?) AND (NOT ? OR issue)
              AND strpos(lower(concat_ws(' ',application,agent,scope,app_id,agent_id)),lower(?))>0
            """;
        var total=api.one(INVENTORY+"SELECT count(*) AS total "+filter,kind,kind,issues,q.trim());
        var rows=api.db.queryForList(INVENTORY+"SELECT * "+filter+
            " ORDER BY issue DESC,application,agent,kind,scope,app_id,agent_id LIMIT 25 OFFSET ?",
            kind,kind,issues,q.trim(),25L*(page-1));
        return Map.of("summary",summary,"total",total.get("total"),"items",rows);
    }
}
