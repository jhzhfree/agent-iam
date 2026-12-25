package io.agentiam;

import java.time.Instant;
import java.util.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class GatewayDatabaseTest {
    @Test
    @EnabledIfEnvironmentVariable(named="IAM_TEST_JDBC",matches="jdbc:postgresql:.*")
    void grantsCannotOutliveBindingOrCredential() throws Exception {
        try (var source=new SingleConnectionDataSource(System.getenv("IAM_TEST_JDBC"),true)) {
            var db=new JdbcTemplate(source);
            String schema="iamtest_"+UUID.randomUUID().toString().replace("-","");
            db.execute("CREATE SCHEMA "+schema);
            try {
                db.execute("SET search_path TO "+schema);
                new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__initial.sql"),
                    new ClassPathResource("db/migration/V2__gateway_access.sql"),
                    new ClassPathResource("db/migration/V3__application_groups.sql"),
                    new ClassPathResource("db/migration/V4__directory_users.sql"),
                    new ClassPathResource("db/migration/V5__directory_groups.sql"),
                    new ClassPathResource("db/migration/V6__organization.sql"),
                    new ClassPathResource("db/migration/V7__execution.sql"),
                    new ClassPathResource("db/migration/V8__workforce.sql"),
                    new ClassPathResource("db/migration/V9__workforce_apps.sql"),new ClassPathResource("db/migration/V10__workforce_policy.sql"),new ClassPathResource("db/migration/V11__delegated_access.sql"),new ClassPathResource("db/migration/V12__identity_events.sql"),new ClassPathResource("db/migration/V13__disable_retry.sql"),new ClassPathResource("db/migration/V14__directory_runs.sql"),new ClassPathResource("db/migration/V15__coverage.sql"),new ClassPathResource("db/migration/V16__review_queue.sql"),new ClassPathResource("db/migration/V17__revocation_reviews.sql"),new ClassPathResource("db/migration/V18__route_release.sql")).execute(source);
                var s=new Settings();
                s.pepper=Crypto.random();
                s.internal="https://issuer.invalid";
                var kc=mock(KeycloakProvider.class);
                var tx=new TransactionTemplate(new DataSourceTransactionManager(source));
                var api=new Api(db,s,null,tx,kc,null);
                var admin=Jwt.withTokenValue("test").header("alg","RS256").subject("operator").build();
                var controller=new GatewayAccess(api);
                UUID agent=UUID.randomUUID(),app=UUID.randomUUID();
                String audience="https://gateway.example/api/v1/security/proxy",secret=Crypto.random();
                String scope="proxy:llm:chat";
                db.update("INSERT INTO agent(id,name,mode) VALUES (?,'bot','BOTH')",agent);
                db.update("INSERT INTO application(id,name,resource,mode,verifier_hash) VALUES (?,'proxy',?,'BOTH',?)",app,audience,api.digest(secret));
                api.bind(agent,app,Map.of("local_subject","alice","scopes",scope),admin);
                var setup=new Operations(api);
                assertEquals(1,setup.workloads().size());
                var draft=setup.onboarding(app,agent);
                assertEquals(Set.of(scope),draft.get("scopes"));
                assertFalse(draft.containsKey("binding_epoch"));
                db.update("UPDATE binding SET valid_until=now() WHERE agent_id=?",agent);
                assertTrue(setup.workloads().isEmpty());
                assertThrows(ResponseStatusException.class,()->setup.onboarding(app,agent));
                db.update("UPDATE binding SET valid_until=NULL WHERE agent_id=?",agent);
                var issue=Map.<String,Object>of("agent_id",agent.toString(),"app_id",app.toString(),"scopes",scope);
                var request=new HashMap<String,Object>(Map.of("method","POST","uri",audience,"gateway_scope",scope,"scheme","Bearer","execution_mode","autonomous","execution_id","fixture","route_hash","a".repeat(64),"mandatory",false));
                Runnable rotate=()->request.put("token",((Map<?,?>)api.createKey(issue,admin)).get("api_key"));
                rotate.run();
                Runnable denied=()->assertThrows(ResponseStatusException.class,()->api.verify(app,secret,request));
                denied.run();
                controller.set(app,scope,new GatewayAccess.Policy(true,true),admin);
                denied.run();
                controller.set(app,scope,new GatewayAccess.Policy(true,false),admin);
                var result=(Map<?,?>)api.verify(app,secret,request);
                assertEquals(2L,result.get("revision"));
                assertEquals(scope,result.get("gateway_scope"));
                assertEquals("autonomous",result.get("execution_mode"));
                request.remove("execution_mode");
                denied.run();
                request.put("execution_mode","on_behalf_of");
                denied.run();
                request.put("execution_mode","autonomous");
                request.put("mandatory",true);
                denied.run();
                request.put("mandatory",false);
                controller.set(app,scope,new GatewayAccess.Policy(false,false),admin);
                denied.run();
                controller.set(app,scope,new GatewayAccess.Policy(true,false),admin);
                db.update("UPDATE binding SET valid_until=now()-interval '1 second'");
                denied.run();
                controller.limit(agent,app,new GatewayAccess.Lease(Instant.now().plusSeconds(300)),admin);
                denied.run();
                rotate.run();
                api.verify(app,secret,request);
                var groups=new ApplicationGroups(api);
                var group=(Map<?,?>)groups.create(app,Map.of("name","Support","scopes",scope+" export"),admin);
                UUID gid=(UUID)group.get("id");
                var assignment=new ApplicationGroups.Assignment(0L,1L);
                UUID other=UUID.randomUUID();
                db.update("INSERT INTO application(id,name,resource,mode,verifier_hash) VALUES (?,'other',?,'BOTH',?)",other,audience+"/other",api.digest(secret));
                api.bind(agent,other,Map.of("local_subject","alice","scopes",scope),admin);
                assertThrows(ResponseStatusException.class,()->groups.assign(other,gid,agent,assignment,admin));
                groups.assign(app,gid,agent,assignment,admin);
                assertThrows(ResponseStatusException.class,()->groups.assign(app,gid,agent,assignment,admin));
                assertEquals(scope,api.grant(agent,app,"API_KEY").get("scopes"));
                assertEquals(gid+":1:1",((Map<?,?>)api.verify(app,secret,request)).get("assignment_version"));
                groups.update(app,gid,new ApplicationGroups.Update(1L,true,"export"),admin);
                denied.run();
                assertThrows(ResponseStatusException.class,()->api.createKey(issue,admin));
                api.bind(agent,app,Map.of("local_subject","alice","scopes",scope+" export"),admin);
                denied.run(); // the old key has no export scope
                assertEquals("export",api.grant(agent,app,"API_KEY").get("scopes"));
                assertThrows(ResponseStatusException.class,()->groups.update(app,gid,new ApplicationGroups.Update(1L,true,scope),admin));
                groups.update(app,gid,new ApplicationGroups.Update(2L,false,scope),admin);
                denied.run();
                assertThrows(ResponseStatusException.class,()->api.invite(issue,admin));
                groups.update(app,gid,new ApplicationGroups.Update(3L,true,scope),admin);
                assertEquals(gid+":1:4",((Map<?,?>)api.verify(app,secret,request)).get("assignment_version"));
                var next=(Map<?,?>)groups.create(app,Map.of("name","Review","scopes",scope),admin);
                var nextId=(UUID)next.get("id");
                var oldAssignment=new ApplicationGroups.Assignment(0L,1L);
                assertThrows(ResponseStatusException.class,()->groups.assign(app,nextId,agent,oldAssignment,admin));
                groups.assign(app,nextId,agent,new ApplicationGroups.Assignment(1L,1L),admin);
                assertEquals(nextId+":2:1",((Map<?,?>)api.verify(app,secret,request)).get("assignment_version"));
                api.revokeBinding(agent,app,admin);
                denied.run();
                api.bind(agent,app,Map.of("local_subject","alice","scopes",scope+" export"),admin);
                denied.run();
                assertEquals(scope,api.grant(agent,app,"API_KEY").get("scopes"));
                var stale=new ApplicationGroups.Assignment(2L,4L);
                assertThrows(ResponseStatusException.class,()->groups.assign(app,gid,agent,stale,admin));
                rotate.run();
                api.verify(app,secret,request);
                assertEquals(2,db.queryForObject("SELECT count(*) FROM audit_event WHERE event_type='GROUP_ASSIGNED'",Integer.class));
                var protection=new Execution(api);
                var coverage=new Coverage(api);
                var expected=new Coverage.Entry(agent,scope,"autonomous","a".repeat(64),false,"ORDERS-1",0L);
                assertEquals(0L,coverage.report(app).get("required"));
                coverage.save(app,expected,admin);
                assertThrows(ResponseStatusException.class,()->coverage.save(app,expected,admin));
                java.util.function.Supplier<Object> finding=()->((Map<?,?>)((List<?>)coverage.report(app).get("items")).getFirst()).get("finding");
                assertEquals("MISSING",finding.get());
                denied.run();
                var reviewer=Jwt.withTokenValue("review").header("alg","RS256").subject("independent").build();
                var ops=new Operations(api);
                var claim=new Operations.Action(app,agent,scope,0L,"CLAIM","SEC-1");
                var close=new Operations.Action(app,agent,scope,1L,"CLOSE","SEC-1");
                assertEquals("TODO",ops.list().getFirst().get("state"));
                ops.update(claim,admin);
                assertThrows(ResponseStatusException.class,()->ops.update(claim,reviewer));
                assertThrows(ResponseStatusException.class,()->ops.update(close,reviewer));
                var registration=(Map<?,?>)protection.register(new Execution.Scope(agent,app,scope,"autonomous","a".repeat(64),null),admin);
                UUID id=(UUID)registration.get("id");
                assertEquals("PENDING",finding.get());
                var reply=new HashMap<String,Object>();
                reply.put("auth_method","DPOP");
                Runnable check=()->Execution.check(api,agent,app,scope,request,api.grant(agent,app,"DPOP"),reply);
                assertThrows(ResponseStatusException.class,check::run);
                var evidence=new Execution.Evidence(true,true,true,"SEC-123",1);
                assertThrows(ResponseStatusException.class,()->protection.attest(id,evidence,admin));
                assertThrows(ResponseStatusException.class,()->protection.attest(id,new Execution.Evidence(true,false,true,"SEC-123",1),reviewer));
                protection.attest(id,evidence,reviewer);
                assertEquals("OPEN",ops.list().getFirst().get("state"));
                assertThrows(ResponseStatusException.class,()->ops.update(close,admin));
                ops.update(close,reviewer);
                assertEquals("DONE",ops.list().getFirst().get("state"));
                assertEquals(1L,coverage.report(app).get("verified"));
                check.run();
                assertEquals(id,reply.get("protection_id"));
                var history=ops.history(app,agent,scope);
                assertEquals(List.of("GATEWAY_AUTHORIZED","ROUTE_CLOSE","SCOPE_ATTESTED",
                        "SCOPE_REGISTERED","ROUTE_CLAIM","COVERAGE_REQUIRED"),
                        history.stream().limit(6).map(e->e.get("event_type")).toList());
                assertEquals("autonomous",history.getFirst().get("detail"));
                assertEquals("SEC-1",history.get(1).get("detail"));
                assertFalse(history.toString().contains("SEC-123"));
                for(int i=0;i<12;i++)check.run();
                assertEquals(15,ops.history(app,agent,scope).size());
                assertTrue(ops.history(app,UUID.randomUUID(),scope).isEmpty());
                assertTrue(ops.history(UUID.randomUUID(),agent,scope).isEmpty());
                assertTrue(ops.history(app,agent,scope+"x").isEmpty());
                assertThrows(ResponseStatusException.class,()->ops.history(app,agent,"proxy:api:*"));
                denied.run(); // API keys cannot bypass a registered scope.
                request.put("route_hash","b".repeat(64));
                assertThrows(ResponseStatusException.class,check::run);
                request.put("route_hash","a".repeat(64));
                db.update("UPDATE protection_scope SET valid_until=now()-interval '1 second'");
                assertEquals("EXPIRED",finding.get());
                assertEquals("TODO",ops.list().getFirst().get("state"));
                assertThrows(ResponseStatusException.class,()->ops.update(claim,admin));
                ops.update(new Operations.Action(app,agent,scope,2L,"CLAIM","SEC-2"),admin);
                coverage.save(app,new Coverage.Entry(agent,scope,"autonomous","b".repeat(64),false,"REF",1L),admin);
                assertEquals("HASH",finding.get());
                coverage.save(app,new Coverage.Entry(agent,scope,"on_behalf_of",null,true,"REF",2L),admin);
                assertEquals("BYPASS",finding.get());
                assertThrows(ResponseStatusException.class,check::run);
                coverage.save(app,new Coverage.Entry(agent,scope,"on_behalf_of","a".repeat(64),false,"REF",3L),admin);
                assertEquals("MODE",finding.get());
                coverage.save(app,new Coverage.Entry(agent,scope,"autonomous",null,false,"REF",4L),admin);
                assertEquals("UNKNOWN_HASH",finding.get());
                coverage.save(app,new Coverage.Entry(agent,scope,"autonomous","a".repeat(64),false,"REF",5L),admin);
                assertEquals("EXPIRED",finding.get());
                db.update("UPDATE protection_scope SET valid_until=now()+interval '1 hour'");
                check.run();
                coverage.save(app,new Coverage.Entry(agent,scope,"autonomous","a".repeat(64),true,"REF",6L),admin);
                assertThrows(ResponseStatusException.class,check::run);
                coverage.save(app,new Coverage.Entry(agent,scope,"autonomous","a".repeat(64),false,"REF",7L),admin);
                assertEquals("EXPIRED",finding.get());
                var staleBaseline=new Coverage.Entry(agent,scope,"autonomous","b".repeat(64),false,"OLD",7L);
                assertThrows(ResponseStatusException.class,()->coverage.propose(app,staleBaseline,admin));
                var change=new Coverage.Entry(agent,scope,"autonomous","b".repeat(64),false,"NEW",8L);
                var release=(UUID)((Map<?,?>)coverage.propose(app,change,admin)).get("id");
                assertThrows(ResponseStatusException.class,()->coverage.propose(app,change,admin));
                assertThrows(ResponseStatusException.class,()->coverage.decide(app,release,"approve",admin));
                coverage.decide(app,release,"approve",reviewer);
                assertEquals("HASH",finding.get());
                assertThrows(ResponseStatusException.class,()->coverage.decide(app,release,"approve",reviewer));
                var back=new Coverage.Entry(agent,scope,"autonomous","a".repeat(64),false,"BACK",9L);
                assertThrows(ResponseStatusException.class,()->coverage.save(app,back,admin));
                var undo=(UUID)((Map<?,?>)coverage.propose(app,back,admin)).get("id");
                coverage.decide(app,undo,"approve",reviewer);
                assertEquals("EXPIRED",finding.get());
                assertEquals(2,((List<?>)((Map<?,?>)coverage.history(app,agent,scope)).get("items")).size());
                db.update("INSERT INTO enrollment(id,agent_id,app_id,code_hash,binding_epoch,expires_at,status,kc_id) VALUES(?,?,?,'fixture',?,now(),'ACTIVE','client')",UUID.randomUUID(),agent,app,UUID.randomUUID());
                doThrow(new IllegalStateException()).when(kc).disable("client");
                assertThrows(ResponseStatusException.class,()->controller.revoke(agent,admin,
                    new GatewayAccess.RevocationReference(UUID.randomUUID()+"/hold1/SEC-45")));
                var voter=Jwt.withTokenValue("second").header("alg","RS256").subject("second").build();
                java.util.function.Supplier<UUID> submit=()->(UUID)((Map<?,?>)controller.revoke(agent,admin,null)).get("id");
                UUID cancelled=submit.get();
                assertThrows(ResponseStatusException.class,submit::get);
                assertThrows(ResponseStatusException.class,()->controller.review(cancelled,"approve",admin));
                assertThrows(ResponseStatusException.class,()->controller.review(cancelled,"cancel",voter));
                controller.review(cancelled,"cancel",admin);
                UUID rejected=submit.get();
                controller.review(rejected,"reject",voter);
                assertThrows(ResponseStatusException.class,()->controller.review(rejected,"approve",voter));
                UUID expired=submit.get();
                db.update("UPDATE revocation_review SET expires_at=now() WHERE id=?",expired);
                assertThrows(ResponseStatusException.class,()->controller.review(expired,"approve",voter));
                UUID pending=submit.get();
                var summary=ops.overview(admin);
                assertEquals(1L,((Map<?,?>)summary.get("iam")).get("pending"));
                assertEquals(0L,((Map<?,?>)summary.get("iam")).get("actionable"));
                assertEquals(1L,((Map<?,?>)ops.overview(voter).get("iam")).get("actionable"));
                assertEquals("ACTIVE",db.queryForObject("SELECT status FROM enrollment WHERE kc_id='client'",String.class));
                var revoke=(Map<?,?>)controller.review(pending,"approve",voter);
                assertThrows(ResponseStatusException.class,()->controller.review(pending,"approve",voter));
                assertEquals("FAILED",revoke.get("keycloak_sync"));
                assertEquals(1L,((Map<?,?>)ops.overview(admin).get("iam")).get("sync_issues"));
                verify(kc).disable("client");
                denied.run();
                assertEquals(1,db.queryForObject("SELECT count(*) FROM audit_event WHERE event_type='CREDENTIALS_REVOKED'",Integer.class));
            } finally {
                db.execute("DROP SCHEMA "+schema+" CASCADE");
            }
        }
    }
}
