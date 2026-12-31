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
                    new ClassPathResource("db/migration/V9__workforce_apps.sql"),new ClassPathResource("db/migration/V10__workforce_policy.sql"),new ClassPathResource("db/migration/V11__delegated_access.sql"),new ClassPathResource("db/migration/V12__identity_events.sql"),new ClassPathResource("db/migration/V13__disable_retry.sql"),new ClassPathResource("db/migration/V14__directory_runs.sql"),new ClassPathResource("db/migration/V15__coverage.sql"),new ClassPathResource("db/migration/V16__review_queue.sql"),new ClassPathResource("db/migration/V17__revocation_reviews.sql"),new ClassPathResource("db/migration/V18__route_release.sql"),new ClassPathResource("db/migration/V19__connector.sql"),new ClassPathResource("db/migration/V20__connector_history.sql"),new ClassPathResource("db/migration/V21__role_conditions.sql"),new ClassPathResource("db/migration/V22__role_review.sql"),new ClassPathResource("db/migration/V23__role_impact.sql"),new ClassPathResource("db/migration/V24__role_history.sql"),new ClassPathResource("db/migration/V25__access_certification.sql"),new ClassPathResource("db/migration/V26__certification_sync.sql"),new ClassPathResource("db/migration/V27__separation.sql"),new ClassPathResource("db/migration/V28__scope_review.sql")).execute(source);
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
                var connectors=new Connectors(api);
                var key="proxy:api:orders";
                var profile=new Connectors.Profile("https://erp.example/orders","list","orders","oauth2",0);
                assertThrows(ResponseStatusException.class,()->connectors.save(app,agent,key,profile,admin));
                db.update("UPDATE binding SET scopes=?",scope+" "+key);
                var single=new ScopeReview(api);
                var scopeReviewer=Jwt.withTokenValue("test").header("alg","RS256").subject("independent").build();
                java.util.function.Supplier<String> stampNow=()->db.queryForObject(
                    "SELECT stamp FROM certification_queue WHERE app_id=? AND agent_id=?",String.class,app,agent);
                var cut=new ScopeReview.Request(agent,key,stampNow.get(),"SEC-527");
                java.util.function.Supplier<UUID> delegationFixture=()->{
                    var principal=UUID.randomUUID();
                    db.update("INSERT INTO directory_user(id,external_id,user_name,active) VALUES(?,'scope-test','scope-test',true)",principal);
                    for(String route:List.of(key,scope)){
                        db.update("INSERT INTO gateway_access(app_id,scope) VALUES(?,?)",app,route);
                        var protectionId=UUID.randomUUID();
                        db.update("""
                            INSERT INTO protection_scope(id,agent_id,app_id,scope,execution_mode,route_hash,registered_by)
                            VALUES(?,?,?,?,'on_behalf_of',?,'fixture')
                            """,protectionId,agent,app,route,"a".repeat(64));
                        db.update("""
                            INSERT INTO task_delegation(id,protection_id,owner_id,binding_epoch,assignment_revision,execution_id,mandate,valid_until)
                            VALUES(gen_random_uuid(),?,?,gen_random_uuid(),1,'task','test',now()+interval '1 hour')
                            """,protectionId,principal);
                    }
                    return principal;
                };
                tx.executeWithoutResult(status -> {
                    status.setRollbackOnly();
                    var principal=delegationFixture.get();
                    db.update("UPDATE binding SET owner_id=?,valid_until=now()+interval '10 minutes'",principal);
                    db.update("INSERT INTO workforce_identity(owner_id,issuer,subject) VALUES(?,'issuer','fixture')",principal);
                    db.update("UPDATE protection_scope SET valid_until=now()+interval '1 hour'");
                    UUID pId=db.queryForObject("SELECT id FROM protection_scope WHERE scope=?",UUID.class,key);
                    var execution=new Execution(api);
                    execution.delegate(pId,new Execution.Mandate(principal,"short","ticket",60),admin);
                    assertTrue(db.queryForObject("""
                        SELECT d.valid_until<=b.valid_until FROM task_delegation d
                        JOIN protection_scope p ON p.id=d.protection_id JOIN binding b USING(agent_id,app_id)
                        WHERE d.execution_id='short'
                        """,Boolean.class));
                    controller.limit(agent,app,new GatewayAccess.Lease(Instant.now().plusSeconds(90)),admin);
                    controller.limit(agent,app,new GatewayAccess.Lease(Instant.now().plusSeconds(600)),admin);
                    assertEquals(3,db.queryForObject("SELECT count(*) FROM task_delegation WHERE valid_until<now()+interval '2 minutes'",Integer.class));
                    db.update("UPDATE binding SET valid_until=now()-interval '1 second'");
                    assertThrows(ResponseStatusException.class,()->execution.delegate(pId,new Execution.Mandate(principal,"late","ticket",5),admin));
                    db.update("""
                        INSERT INTO enrollment(id,agent_id,app_id,code_hash,binding_epoch,expires_at,status,kc_id)
                        SELECT gen_random_uuid(),agent_id,app_id,'expired-device',binding_epoch,now(),'ACTIVE','lease-client' FROM binding
                        """);
                    var cleaner=new LeaseExpiry(api);
                    assertTrue(cleaner.next());
                    assertFalse(cleaner.next());
                    assertEquals(0,db.queryForObject("SELECT count(*) FROM task_delegation WHERE NOT revoked",Integer.class));
                    assertEquals(1,db.queryForObject("SELECT count(*) FROM certification_sync WHERE client='lease-client'",Integer.class));
                    assertEquals("REVOKED",db.queryForObject("SELECT status FROM enrollment WHERE kc_id='lease-client'",String.class));
                    controller.limit(agent,app,new GatewayAccess.Lease(Instant.now().plusSeconds(300)),admin);
                    assertEquals(1,db.queryForObject("SELECT count(*) FROM certification_sync",Integer.class));
                });
                tx.executeWithoutResult(status -> {
                    status.setRollbackOnly();
                    delegationFixture.get();
                    var taskCut=new ScopeReview.Request(agent,key,stampNow.get(),"TEST-527");
                    UUID taskId=(UUID)((Map<?,?>)single.submit(app,taskCut,admin)).get("id");
                    var receipt=(Map<?,?>)single.decide(app,taskId,new ScopeReview.Decision("APPROVE"),scopeReviewer);
                    assertEquals(1,receipt.get("delegations_revoked"));
                    assertEquals(scope,db.queryForObject("""
                        SELECT p.scope FROM task_delegation d JOIN protection_scope p ON p.id=d.protection_id
                        WHERE NOT d.revoked
                        """,String.class));
                });
                UUID cutId=(UUID)((Map<?,?>)tx.execute(st->single.submit(app,cut,admin))).get("id");
                assertThrows(ResponseStatusException.class,()->tx.execute(st->single.submit(app,cut,admin)));
                var approveCut=new ScopeReview.Decision("APPROVE");
                assertThrows(ResponseStatusException.class,()->tx.execute(st->single.decide(app,cutId,approveCut,admin)));
                db.update("UPDATE binding SET scopes=?",scope+" "+key+" proxy:mcp:test");
                assertThrows(ResponseStatusException.class,()->tx.execute(st->single.decide(app,cutId,approveCut,scopeReviewer)));
                assertEquals("PENDING",single.list(app,admin).getFirst().get("state"));
                tx.execute(st->single.decide(app,cutId,new ScopeReview.Decision("CANCEL"),admin));
                var fresh=new ScopeReview.Request(agent,key,stampNow.get(),"SEC-528");
                UUID freshId=(UUID)((Map<?,?>)tx.execute(st->single.submit(app,fresh,admin))).get("id");
                db.update("INSERT INTO separation_rule(app_id,first_scope,second_scope,ticket,created_by) VALUES(?,?,?,'TEST','fixture')",app,key,scope);
                assertThrows(ResponseStatusException.class,()->tx.execute(st->single.decide(app,freshId,approveCut,scopeReviewer)));
                db.update("DELETE FROM separation_rule WHERE ticket='TEST'");
                tx.execute(st->single.decide(app,freshId,approveCut,scopeReviewer));
                assertThrows(ResponseStatusException.class,()->tx.execute(st->single.decide(app,freshId,approveCut,scopeReviewer)));
                assertEquals(false,single.list(app,admin).getFirst().get("declared"));
                assertEquals(Set.of(scope,"proxy:mcp:test"),Api.scopeSet((String)api.grant(agent,app,"DPOP").get("scopes")));
                var lastScope=new ScopeReview.Request(agent,"proxy:mcp:test",stampNow.get(),"SEC-529");
                UUID expiringCut=(UUID)((Map<?,?>)tx.execute(st->single.submit(app,lastScope,admin))).get("id");
                db.update("UPDATE scope_review SET expires_at=now()-interval '1 minute' WHERE id=?",expiringCut);
                assertThrows(ResponseStatusException.class,()->tx.execute(st->single.decide(app,expiringCut,approveCut,scopeReviewer)));
                db.update("UPDATE binding SET scopes=?",key);
                var finalScope=new ScopeReview.Request(agent,key,stampNow.get(),"SEC-530");
                assertThrows(ResponseStatusException.class,()->tx.execute(st->single.submit(app,finalScope,admin)));
                db.update("UPDATE binding SET scopes=?",scope+" "+key);
                assertThrows(ResponseStatusException.class,()->connectors.save(app,agent,key,new Connectors.Profile(
                    "https://erp.example/orders?token=bad","list","orders","api_key",0),admin));
                connectors.save(app,agent,key,profile,admin);
                assertThrows(ResponseStatusException.class,()->connectors.save(app,agent,key,profile,admin));
                assertEquals("oauth2",((Map<?,?>)connectors.read(app,agent,key)).get("auth"));
                connectors.archive(app,agent,key,1,admin);
                assertNull(((Map<?,?>)connectors.read(app,agent,key)).get("endpoint"));
                assertNull(connectors.history(app,agent,key).getFirst().get("endpoint"));
                connectors.restore(app,agent,key,1,2,admin);
                assertEquals(3L,((Map<?,?>)connectors.read(app,agent,key)).get("revision"));
                assertEquals(1L,connectors.history(app,agent,key).getFirst().get("source_revision"));
                assertThrows(ResponseStatusException.class,()->connectors.restore(app,agent,key,1,2,admin));
                assertThrows(ResponseStatusException.class,()->connectors.restore(app,agent,key,2,3,admin));
                assertEquals(3,connectors.history(app,agent,key).size());
                db.update("UPDATE binding SET scopes=?",scope);
                assertThrows(ResponseStatusException.class,()->connectors.history(app,agent,key));
                var setup=new Operations(api);
                assertEquals(1,setup.workloads().size());
                var assets=new Assets(api);
                var unlisted=assets.list("chat","llm",true,1);
                assertEquals(1L,unlisted.get("total"));
                assertTrue(unlisted.get("items").toString().contains("UNLISTED"));
                assertFalse(unlisted.toString().contains("alice"));
                assertEquals(0L,assets.list("%","",false,1).get("total"));
                assertThrows(ResponseStatusException.class,()->assets.list("","",false,0));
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
                for (String field : List.of("on_behalf_of", "delegation_id", "delegation_ref")) {
                    request.put(field, UUID.randomUUID().toString());
                    denied.run();
                    request.remove(field);
                }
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
                tx.executeWithoutResult(st->controller.limit(agent,app,new GatewayAccess.Lease(Instant.now().plusSeconds(300)),admin));
                assertEquals(0,db.queryForObject("SELECT count(*) FROM api_key WHERE enabled",Integer.class));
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
                UUID position=UUID.randomUUID(),employee=UUID.randomUUID();
                db.update("INSERT INTO directory_group(id,external_id,display_name) VALUES (?,'job','Analyst')",position);
                db.update("INSERT INTO directory_user(id,external_id,user_name,department,active) VALUES (?,'employee','alice','Sales',true)",employee);
                var gate=new ApplicationGroups.Conditions(1,"Sales",position,1L,false);
                groups.conditions(app,nextId,gate,admin);
                assertThrows(ResponseStatusException.class,()->groups.conditions(app,nextId,gate,admin));
                var peer=Jwt.withTokenValue("peer").header("alg","RS256").subject("peer").build();
                var roleChange=(UUID)groups.pending(app,nextId,admin).getFirst().get("id");
                db.update("UPDATE binding SET group_id=NULL WHERE app_id=? AND agent_id=?",app,agent);
                var empty=groups.preview(app,nextId,roleChange);
                assertTrue(empty.rows().isEmpty());
                db.update("UPDATE binding SET group_id=? WHERE app_id=? AND agent_id=?",nextId,app,agent);
                assertThrows(ResponseStatusException.class,()->groups.decide(app,nextId,roleChange,new ApplicationGroups.Decision(true,empty.stamp()),peer));
                var before=groups.preview(app,nextId,roleChange);
                assertEquals(1,before.rows().size());
                assertThrows(ResponseStatusException.class,()->groups.decide(app,nextId,roleChange,new ApplicationGroups.Decision(true,null),peer));
                db.update("UPDATE binding SET enabled=false WHERE app_id=? AND agent_id=?",app,agent);
                var outdated=new ApplicationGroups.Decision(true,before.stamp());
                assertThrows(ResponseStatusException.class,()->groups.decide(app,nextId,roleChange,outdated,peer));
                db.update("UPDATE binding SET enabled=true WHERE app_id=? AND agent_id=?",app,agent);
                var yes=new ApplicationGroups.Decision(true,groups.preview(app,nextId,roleChange).stamp());
                var forecast=groups.eligibility(app,nextId).getFirst();
                assertEquals(roleChange,forecast.get("review_id"));
                assertEquals("UNLINKED",forecast.get("proposed"));
                assertEquals("UNRESTRICTED",groups.eligibility(app,nextId).getFirst().get("eligibility"));
                assertThrows(ResponseStatusException.class,()->groups.decide(app,nextId,roleChange,yes,admin));
                groups.decide(app,nextId,roleChange,yes,peer);
                assertNull(groups.eligibility(app,nextId).getFirst().get("proposed"));
                assertThrows(ResponseStatusException.class,()->groups.decide(app,nextId,roleChange,yes,peer));
                denied.run();
                assertEquals("UNLINKED",groups.eligibility(app,nextId).getFirst().get("eligibility"));
                db.update("UPDATE binding SET owner_id=? WHERE app_id=?",employee,app);
                denied.run();
                assertEquals("POSITION",groups.eligibility(app,nextId).getFirst().get("eligibility"));
                db.update("INSERT INTO directory_member VALUES(?,?,1)",position,employee);
                assertEquals(nextId+":2:2",((Map<?,?>)api.verify(app,secret,request)).get("assignment_version"));
                db.update("UPDATE directory_user SET department='Finance' WHERE id=?",employee);
                denied.run();
                assertEquals("DEPARTMENT",groups.eligibility(app,nextId).getFirst().get("eligibility"));
                db.update("UPDATE directory_user SET department='Sales',revision=2 WHERE id=?",employee);
                denied.run();
                assertThrows(ResponseStatusException.class,()->api.grant(agent,app,"DPOP"));
                groups.conditions(app,nextId,new ApplicationGroups.Conditions(2,null,null,null,true),admin);
                denied.run();
                assertEquals("UNRESTRICTED",groups.eligibility(app,nextId).getFirst().get("proposed"));
                groups.decide(app,nextId,(UUID)groups.pending(app,nextId,peer).getFirst().get("id"),new ApplicationGroups.Decision(false,null),peer);
                assertTrue(groups.pending(app,nextId,admin).isEmpty());
                groups.conditions(app,nextId,new ApplicationGroups.Conditions(2,"Other",position,1L,false),admin);
                var staleRole=(UUID)groups.pending(app,nextId,peer).getFirst().get("id");
                db.update("UPDATE directory_group SET revision=2 WHERE id=?",position);
                assertThrows(ResponseStatusException.class,()->groups.decide(app,nextId,staleRole,yes,peer));
                groups.decide(app,nextId,staleRole,new ApplicationGroups.Decision(false,null),admin);
                denied.run();
                groups.conditions(app,nextId,new ApplicationGroups.Conditions(2,null,null,null,true),admin);
                var expiredId=(UUID)groups.pending(app,nextId,peer).getFirst().get("id");
                var expiring=new ApplicationGroups.Decision(true,groups.preview(app,nextId,expiredId).stamp());
                db.update("UPDATE role_review_record SET created_at=now()-interval '72 hours' WHERE id=?",expiredId);
                assertTrue(groups.pending(app,nextId,admin).isEmpty());
                assertThrows(ResponseStatusException.class,()->groups.preview(app,nextId,expiredId));
                assertThrows(ResponseStatusException.class,()->groups.decide(app,nextId,expiredId,expiring,peer));
                assertTrue(groups.history(UUID.randomUUID(),nextId).isEmpty());
                assertEquals(Set.of("APPROVED","REJECTED","WITHDRAWN","EXPIRED"),
                    groups.history(app,nextId).stream().map(row->row.get("outcome")).collect(java.util.stream.Collectors.toSet()));
                denied.run();
                groups.conditions(app,nextId,new ApplicationGroups.Conditions(2,null,null,null,true),admin);
                var clearId=(UUID)groups.pending(app,nextId,peer).getFirst().get("id");
                var original=groups.preview(app,nextId,clearId);
                db.update("UPDATE directory_user SET revision=revision+1 WHERE id=?",employee);
                assertThrows(ResponseStatusException.class,()->groups.decide(app,nextId,clearId,new ApplicationGroups.Decision(true,original.stamp()),peer));
                groups.decide(app,nextId,clearId,new ApplicationGroups.Decision(true,groups.preview(app,nextId,clearId).stamp()),peer);
                var cleared=groups.history(app,nextId).stream().filter(row->clearId.equals(row.get("id"))).findFirst().orElseThrow();
                assertEquals("Sales",cleared.get("prior_department"));
                assertNull(cleared.get("department"));
                assertEquals("peer",cleared.get("decided_by"));
                db.update("UPDATE binding SET owner_id=NULL WHERE app_id=?",app);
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
                var inventory=assets.list("","",false,1);
                var stats=(Map<?,?>)inventory.get("summary");
                assertEquals(1L,stats.get("verified"));
                assertEquals(1L,stats.get("required"));
                assertEquals(2L,assets.list(agent.toString(),"llm",false,1).get("total"));
                assertEquals(1L,assets.list(app.toString(),"llm",false,1).get("total"));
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
                var folder=java.nio.file.Files.createTempDirectory("fleet");
                var fleet=new FleetStatus(api,folder.toString());
                var file=folder.resolve(app+"_"+agent+"_proxy-llm-chat.json");
                java.util.function.Supplier<Map<?,?>> readFleet=()->(Map<?,?>)fleet.status(app,agent,scope);
                assertEquals("MISSING",readFleet.get().get("state"));
                var now=Instant.now().getEpochSecond();
                var node=new FleetStatus.Node("east","a".repeat(64),now,"READY");
                var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
                mapper.writeValue(file.toFile(),new FleetStatus.Snapshot(app,agent,scope,now,false,List.of(node)));
                assertEquals(1,readFleet.get().get("matched"));
                var cert=new Certification(api,fleet);
                tx.executeWithoutResult(status -> {
                    status.setRollbackOnly();
                    java.util.function.Supplier<Map<String,Object>> usage=()->cert.usage(app).stream()
                        .filter(r->scope.equals(r.get("scope"))&&agent.equals(r.get("agent_id"))).findFirst().orElseThrow();
                    assertEquals("OBSERVED",usage.get().get("activity"));
                    db.update("UPDATE audit_event SET created_at=now()-interval '31 days' WHERE event_type='GATEWAY_AUTHORIZED'");
                    for(String target:List.of(UUID.randomUUID()+":"+scope+":autonomous:x:null",app+":"+scope+":on_behalf_of:x:null",
                            app+":"+scope+"_other:autonomous:x:null"))
                        api.audit("GATEWAY_AUTHORIZED",agent.toString(),target);
                    api.audit("GATEWAY_AUTHORIZED",UUID.randomUUID().toString(),app+":"+scope+":autonomous:x:null");
                    assertEquals("NO_RECORD",usage.get().get("activity"));
                    api.audit("GATEWAY_AUTHORIZED",agent.toString(),app+":"+scope+":autonomous:x:null");
                    assertEquals(1L,usage.get().get("decisions"));
                    db.update("UPDATE binding SET valid_until=now()+interval '2 days'");
                    assertEquals("EXPIRING",usage.get().get("lease"));
                    db.update("UPDATE binding SET valid_until=now()-interval '1 day'");
                    assertEquals("EXPIRED",usage.get().get("lease"));
                });
                assertEquals(0,cert.inspect(app).get("verified"));
                db.update("UPDATE protection_scope SET valid_until=now()+interval '1 hour'");
                assertEquals(1,cert.inspect(app).get("verified"));
                mapper.writeValue(file.toFile(),new FleetStatus.Snapshot(app,agent,scope,now-30,false,List.of(node)));
                assertEquals(0,readFleet.get().get("matched"));
                mapper.writeValue(file.toFile(),new FleetStatus.Snapshot(app,UUID.randomUUID(),scope,now,false,List.of(node)));
                assertEquals("INVALID",readFleet.get().get("state"));
                mapper.writeValue(file.toFile(),new FleetStatus.Snapshot(app,agent,scope,now,false,List.of(node,node)));
                assertEquals("INVALID",readFleet.get().get("state"));
                assertEquals(0,cert.inspect(app).get("verified"));
                db.update("UPDATE protection_scope SET valid_until=now()-interval '1 second'");
                java.nio.file.Files.delete(file);
                java.nio.file.Files.delete(folder);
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
                UUID secondAgent=UUID.randomUUID();
                db.update("INSERT INTO agent(id,name,mode) VALUES (?,'second','BOTH')",secondAgent);
                api.bind(secondAgent,other,Map.of("local_subject","bob","scopes","proxy:api:orders proxy:mcp:ticket"),admin);
                assertEquals(2,cert.applications().size());
                var discovered=cert.inspect(other).get("routes").toString();
                assertTrue(discovered.contains("proxy:mcp:ticket") && discovered.contains("proxy:api:orders"));
                assertFalse(discovered.contains("alice"));
                java.util.function.Function<UUID,Certification.Item> item=x->new Certification.Item(x,
                    db.queryForObject("SELECT stamp FROM certification_queue WHERE app_id=? AND agent_id=?",String.class,other,x));
                var sod=new Separation(api);
                var pair=new Separation.Pair("proxy:mcp:ticket","proxy:api:orders","SEC-12");
                var rule=(UUID)((Map<?,?>)sod.create(other,pair,admin)).get("id");
                assertThrows(ResponseStatusException.class,()->sod.create(other,new Separation.Pair(pair.second(),pair.first(),"SEC-13"),admin));
                assertThrows(ResponseStatusException.class,()->api.grant(secondAgent,other,"DPOP"));
                assertThrows(ResponseStatusException.class,()->cert.decide(other,new Certification.Batch("RETAIN","SEC-12",List.of(item.apply(secondAgent))),admin));
                db.update("UPDATE binding SET owner_id=?,scopes=? WHERE app_id=? AND agent_id=?",employee,pair.first(),other,secondAgent);
                db.update("UPDATE binding SET owner_id=?,scopes=? WHERE app_id=? AND agent_id=?",employee,pair.second()+" "+scope,other,agent);
                assertEquals(scope,api.grant(agent,other,"API_KEY").get("scopes"));
                assertThrows(ResponseStatusException.class,()->api.grant(secondAgent,other,"DPOP"));
                assertTrue(cert.inspect(other).get("members").toString().contains("blocked=proxy:mcp:ticket"));
                var expiredRemoval=(UUID)((Map<?,?>)sod.change(other,rule,new Separation.Change("REQUEST",null),admin)).get("request");
                db.update("UPDATE separation_rule SET removal_at=now()-interval '73 hours' WHERE id=?",rule);
                assertThrows(ResponseStatusException.class,()->sod.change(other,rule,new Separation.Change("APPROVE",expiredRemoval),peer));
                assertTrue((Boolean)sod.list(other,peer).getFirst().get("expired"));
                var removal=(UUID)((Map<?,?>)sod.change(other,rule,new Separation.Change("REQUEST",null),admin)).get("request");
                assertThrows(ResponseStatusException.class,()->sod.change(other,rule,new Separation.Change("APPROVE",expiredRemoval),peer));
                var approveRule=new Separation.Change("APPROVE",removal);
                assertThrows(ResponseStatusException.class,()->sod.change(other,rule,approveRule,admin));
                assertThrows(ResponseStatusException.class,()->sod.change(app,rule,approveRule,peer));
                sod.change(other,rule,approveRule,peer);
                assertEquals(pair.first(),api.grant(secondAgent,other,"DPOP").get("scopes"));
                tx.executeWithoutResult(st->{
                    st.setRollbackOnly();
                    db.update("UPDATE binding SET valid_until=now()+interval '3 days' WHERE app_id=? AND agent_id=?",other,agent);
                    cert.decide(other,new Certification.Batch("RETAIN","LEASE-1",List.of(item.apply(agent))),admin);
                    assertTrue(db.queryForObject("SELECT due_at=valid_until FROM certification_queue WHERE app_id=? AND agent_id=?",Boolean.class,other,agent));
                    db.update("UPDATE binding SET valid_until=now()-interval '1 second' WHERE app_id=? AND agent_id=?",other,agent);
                    assertThrows(ResponseStatusException.class,()->cert.decide(other,
                        new Certification.Batch("RETAIN","LEASE-2",List.of(item.apply(agent))),admin));
                });
                var retain=new Certification.Batch("RETAIN","IAM-9",List.of(item.apply(agent),item.apply(secondAgent)));
                cert.decide(other,retain,admin);
                assertThrows(ResponseStatusException.class,()->cert.decide(other,retain,admin));
                assertEquals(2,db.queryForObject("SELECT count(*) FROM certification_queue WHERE state='CURRENT' AND app_id=?",Integer.class,other));
                db.update("UPDATE binding_decision SET due_at=now()-interval '1 hour' WHERE app_id=?",other);
                assertEquals(2,db.queryForObject("SELECT count(*) FROM certification_queue WHERE state='DUE' AND app_id=?",Integer.class,other));
                var batch=new Certification.Batch("REVOKE","IAM-10",List.of(item.apply(agent),item.apply(secondAgent)));
                UUID last=agent.compareTo(secondAgent)>0?agent:secondAgent;
                db.update("UPDATE binding SET scopes=scopes||' more' WHERE app_id=? AND agent_id=?",other,last);
                assertThrows(ResponseStatusException.class,()->cert.decide(other,batch,admin));
                assertEquals(2,db.queryForObject("SELECT count(*) FROM binding WHERE app_id=? AND enabled",Integer.class,other));
                assertEquals("CHANGED",db.queryForObject("SELECT state FROM certification_queue WHERE app_id=? AND agent_id=?",String.class,other,last));
                db.update("INSERT INTO enrollment(id,agent_id,app_id,code_hash,binding_epoch,expires_at,status,kc_id) VALUES(?,?,?,'batch',?,now(),'ACTIVE','batch-client')",UUID.randomUUID(),secondAgent,other,UUID.randomUUID());
                doThrow(new IllegalStateException()).when(kc).disable("batch-client");
                var batchResult=(Map<?,?>)cert.decide(other,new Certification.Batch("REVOKE","IAM-11",List.of(item.apply(agent),item.apply(secondAgent))),admin);
                assertEquals(1,batchResult.get("sync_failed"));
                var job=(UUID)cert.outstanding(other).getFirst().get("id");
                assertFalse(cert.outstanding(other).toString().contains("batch-client"));
                assertFalse(cert.attempt(job));
                for(int i=0;i<4;i++){
                    db.update("UPDATE certification_sync SET next_attempt=now() WHERE id=?",job);
                    assertTrue(cert.attempt(null));
                }
                assertNull(cert.outstanding(other).getFirst().get("next_attempt"));
                assertFalse(cert.attempt(null));
                assertThrows(ResponseStatusException.class,()->cert.retry(app,job,admin));
                var syncBatch=(UUID)batchResult.get("batch");
                assertEquals(0L,cert.batchStatus(app,syncBatch).get("total"));
                assertEquals(1L,cert.batchStatus(other,syncBatch).get("manual"));
                var syncSummary=cert.applications().stream().filter(r->other.equals(r.get("id"))).findFirst().orElseThrow();
                assertEquals(1L,syncSummary.get("manual"));
                cert.retry(other,job,admin);
                assertEquals(1L,cert.applications().stream().filter(r->other.equals(r.get("id"))).findFirst().orElseThrow().get("queued"));
                assertThrows(ResponseStatusException.class,()->cert.retry(other,job,admin));
                doNothing().when(kc).disable("batch-client");
                assertTrue(cert.attempt(null));
                assertFalse(cert.attempt(job));
                assertTrue(cert.outstanding(other).isEmpty());
                assertEquals(1L,cert.batchStatus(other,syncBatch).get("completed"));
                tx.executeWithoutResult(status->{
                    db.update("""
                        INSERT INTO certification_sync(batch,agent_id,app_id,enrollment_id,client,completed_at)
                        SELECT ?,?,?,gen_random_uuid(),'fixture',CASE WHEN n<=21 THEN now() END
                        FROM generate_series(1,22) n
                        """,syncBatch,secondAgent,other);
                    assertEquals(20,cert.completed(other).size());
                    assertEquals(Map.of("total",23L,"completed",22L,"queued",1L,"manual",0L),cert.batchStatus(other,syncBatch));
                    status.setRollbackOnly();
                });
                assertEquals(job,cert.completed(other).getFirst().get("id"));
                assertFalse(cert.completed(other).toString().contains("batch-client"));
                assertTrue(cert.completed(app).stream().noneMatch(r->job.equals(r.get("id"))));
                // Reproduce a queued job whose enrollment no longer maps to the original client.
                db.update("UPDATE certification_sync SET completed_at=NULL,next_attempt=now() WHERE id=?",job);
                db.update("UPDATE enrollment SET kc_id='replacement' WHERE kc_id='batch-client'");
                new CertificationSync(cert).poll();
                assertNull(cert.outstanding(other).getFirst().get("next_attempt"));
                verify(kc,never()).disable("replacement");
                verify(kc,times(6)).disable("batch-client");
                assertEquals(0,db.queryForObject("SELECT count(*) FROM binding WHERE app_id=? AND enabled",Integer.class,other));
                assertThrows(ResponseStatusException.class,()->api.grant(secondAgent,other,"DPOP"));
                assertTrue(db.queryForObject("SELECT enabled FROM binding WHERE app_id=? AND agent_id=?",Boolean.class,app,agent));
            } finally {
                db.execute("DROP SCHEMA "+schema+" CASCADE");
            }
        }
    }
}
