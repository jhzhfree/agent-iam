package io.agentiam;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DirectoryTest {
    static Map<String,Object> active(boolean value){
        return Map.of("schemas",List.of(Directory.PROTOCOL+"PatchOp"),
            "Operations",List.of(Map.of("op","replace","path","active","value",value)));
    }

    @Test
    @EnabledIfEnvironmentVariable(named="IAM_TEST_JDBC",matches="jdbc:postgresql:.*")
    void offboardingIsScopedAndCannotReviveCredentials() throws Exception {
        try(var source=new SingleConnectionDataSource(System.getenv("IAM_TEST_JDBC"),true)){
            var db=new JdbcTemplate(source);
            String schema="directory_"+UUID.randomUUID().toString().replace("-","");
            db.execute("CREATE SCHEMA "+schema);
            try{
                db.execute("SET search_path TO "+schema);
                var migrations=new ResourceDatabasePopulator();
                for(String name:List.of("V1__initial","V2__gateway_access","V3__application_groups","V4__directory_users","V5__directory_groups","V6__organization","V7__execution","V8__workforce","V9__workforce_apps","V10__workforce_policy","V11__delegated_access","V12__identity_events","V13__disable_retry","V14__directory_runs","V15__coverage","V16__review_queue"))
                    migrations.addScript(new ClassPathResource("db/migration/"+name+".sql"));
                migrations.addScript(new ClassPathResource("db/migration/V21__role_conditions.sql"));
                migrations.addScript(new ClassPathResource("db/migration/V27__separation.sql"));
                migrations.addScript(new ClassPathResource("db/migration/V28__scope_review.sql"));
                migrations.execute(source);
                var settings=new Settings();
                settings.internal="https://issuer.invalid";
                settings.pepper=Crypto.random();
                var kc=mock(KeycloakProvider.class);
                var api=new Api(db,settings,null,new TransactionTemplate(new DataSourceTransactionManager(source)),kc,null);
                var admin=Jwt.withTokenValue("test").header("alg","RS256").subject("operator").build();
                var directory=new Directory(api);
                var sync=new DirectorySync(directory,api);
                var sources=new DirectorySources(api);
                var machine=Jwt.withTokenValue("test").header("alg","RS256").subject("connector")
                    .claim("azp","agentiam-sync-east").claim("directory_source","east")
                    .expiresAt(java.time.Instant.now().plusSeconds(60)).build();
                var start=new DirectorySync.Start(false);
                UUID oldRun=(UUID)((Map<?,?>)sync.start(start,machine)).get("id");
                db.update("UPDATE directory_run SET started_at=now()-interval '46 minutes'");
                var stale=(Map<?,?>)((List<?>)sources.list()).getFirst();
                assertEquals(true,stale.get("overdue"));
                assertEquals("STALE",stale.get("status"));
                var finish=new DirectorySync.Finish("SUCCESS","USERS",0,0,0);
                assertThrows(ResponseStatusException.class,()->sync.finish(oldRun,finish,machine));
                UUID newRun=(UUID)((Map<?,?>)sync.start(start,machine)).get("id");
                assertThrows(ResponseStatusException.class,()->sync.finish(newRun,
                    new DirectorySync.Finish("SUCCESS","USERS",1,0,1),machine));
                sync.finish(newRun,finish,machine);
                assertEquals("SUCCESS",((Map<?,?>)((List<?>)sources.history("east")).getFirst()).get("status"));
                var person=Map.<String,Object>of("schemas",List.of(Directory.CORE),"externalId","hr-001","userName","Alice","active",true);
                var created=directory.create(person,admin);
                UUID owner=(UUID)((Map<?,?>)created.getBody()).get("id");
                assertThrows(ResponseStatusException.class,()->directory.create(person,admin));
                assertEquals(1,((Map<?,?>)directory.list(1,10,"userName eq \"alice\"")).get("totalResults"));
                assertThrows(ResponseStatusException.class,()->directory.list(1,10,"invalid"));
                UUID agent=UUID.randomUUID(), app=UUID.randomUUID(), other=UUID.randomUUID(), untouched=UUID.randomUUID();
                db.update("INSERT INTO agent(id,name,mode) VALUES (?,'bot','BOTH')",agent);
                var binding=Map.<String,Object>of("local_subject","alice","scopes","read");
                for(UUID a:List.of(app,other,untouched)){
                    db.update("INSERT INTO application(id,name,resource,mode,verifier_hash) VALUES (?,'app',?,'BOTH',?)",a,"https://example.org/"+a,api.digest("secret"));
                    api.bind(agent,a,binding,admin);
                    api.createKey(Map.of("agent_id",agent.toString(),"app_id",a.toString(),"scopes","read"),admin);
                }
                var link=new Directory.Link("alice",0L,1L);
                assertThrows(ResponseStatusException.class,()->directory.link(owner,agent,app,new Directory.Link("wrong",0L,1L),admin));
                directory.link(owner,agent,app,link,admin);
                directory.link(owner,agent,other,link,admin);
                db.update("INSERT INTO enrollment(id,agent_id,app_id,code_hash,binding_epoch,expires_at,status,kc_id) VALUES(?,?,?,'fixture',?,now(),'ACTIVE','client')",UUID.randomUUID(),agent,app,UUID.randomUUID());
                var version=created.getHeaders().getETag();
                assertThrows(ResponseStatusException.class,()->directory.patch(owner,"stale",active(false),admin));
                db.execute("ALTER TABLE audit_event ADD CONSTRAINT no_offboarding CHECK (event_type <> 'DIRECTORY_OFFBOARDED')");
                assertThrows(org.springframework.dao.DataAccessException.class,()->directory.patch(owner,version,active(false),admin));
                verifyNoInteractions(kc);
                assertTrue(((List<?>)directory.pending(owner)).isEmpty());
                UUID colleague=UUID.randomUUID();
                api.audit("TASK_REQUESTED","operator",UUID.randomUUID()+":"+UUID.randomUUID()+":"+colleague+":"+owner);
                assertTrue(((List<?>)directory.events(owner,null,"TASK_REQUESTED")).isEmpty());
                assertFalse(directory.events(colleague,null,"TASK_REQUESTED").toString().contains(owner.toString()));
                for(int i=0;i<51;i++)api.audit("WORKFORCE_ACCESS_DENIED",owner.toString(),"crm:REVIEW_REQUIRED");
                var page=(List<?>)directory.events(owner,null,"WORKFORCE_ACCESS_DENIED");
                assertEquals(50,page.size());
                long before=Long.parseLong((String)((Map<?,?>)page.getLast()).get("id"));
                var older=(List<?>)directory.events(owner,before,"WORKFORCE_ACCESS_DENIED");
                assertEquals(1,older.size());
                assertFalse(page.contains(older.getFirst()));
                api.grant(agent,app,"API_KEY");
                assertEquals(3,db.queryForObject("SELECT count(*) FROM api_key WHERE enabled",Integer.class));
                db.execute("ALTER TABLE audit_event DROP CONSTRAINT no_offboarding");
                doThrow(new IllegalStateException()).doNothing().when(kc).disable("client");
                var disabled=directory.patch(owner,version,active(false),admin);
                assertEquals("FAILED",disabled.getHeaders().getFirst("X-Keycloak-Sync"));
                for(UUID a:List.of(app,other)){
                    assertThrows(ResponseStatusException.class,()->api.grant(agent,a,"API_KEY"));
                    assertThrows(ResponseStatusException.class,()->api.bind(agent,a,binding,admin));
                }
                api.grant(agent,untouched,"API_KEY");
                assertEquals(1,db.queryForObject("SELECT count(*) FROM api_key WHERE enabled",Integer.class));
                var off=disabled.getHeaders().getETag();
                var jobs=(List<?>)directory.pending(owner);
                assertEquals(1,jobs.size());
                UUID job=(UUID)((Map<?,?>)jobs.getFirst()).get("id");
                assertEquals(1,((Map<?,?>)jobs.getFirst()).get("attempts"));
                assertTrue(((List<?>)directory.pending(UUID.randomUUID())).isEmpty());
                var failures=(List<?>)directory.events(owner,null,"DIRECTORY_SYNC_FAILED");
                assertEquals(1,failures.size());
                long cursor=Long.parseLong((String)((Map<?,?>)failures.getFirst()).get("id"));
                assertTrue(((List<?>)directory.events(owner,cursor,"DIRECTORY_SYNC_FAILED")).isEmpty());
                // Verify backoff, concurrent polling and manual recovery.
                assertFalse(directory.retryDue());
                doThrow(new IllegalStateException()).when(kc).disable("client");
                try(var otherSource=new SingleConnectionDataSource(System.getenv("IAM_TEST_JDBC"),true)){
                    var otherDb=new JdbcTemplate(otherSource);
                    otherDb.execute("SET search_path TO "+schema);
                    var otherTx=new TransactionTemplate(new DataSourceTransactionManager(otherSource));
                    var worker=new Directory(new Api(otherDb,settings,null,otherTx,kc,null));
                    db.update("UPDATE directory_disable SET next_attempt=now()");
                    api.tx.executeWithoutResult(status->{
                        db.queryForList("SELECT id FROM directory_disable FOR UPDATE");
                        assertFalse(worker.retryDue());
                    });
                    for(int attempt=2;attempt<=5;attempt++){
                        db.update("UPDATE directory_disable SET next_attempt=now()");
                        assertTrue(worker.retryDue());
                        assertFalse(directory.retryDue());
                        assertEquals(attempt,db.queryForObject("SELECT attempts FROM directory_disable",Integer.class));
                    }
                }
                assertTrue((Boolean)((Map<?,?>)((List<?>)directory.pending(owner)).getFirst()).get("alert"));
                assertEquals(1,((List<?>)directory.events(owner,null,"DIRECTORY_SYNC_ALERT")).size());
                assertEquals(1L,((Map<?,?>)directory.summary(owner)).get("alerts"));
                doNothing().when(kc).disable("client");
                assertEquals(Map.of("completed",true),directory.retry(job,admin));
                assertTrue(((List<?>)directory.pending(null)).isEmpty());
                assertEquals(409,assertThrows(ResponseStatusException.class,()->directory.retry(job,admin)).getStatusCode().value());
                verify(kc,times(6)).disable("client");
                assertEquals(1,((List<?>)directory.events(owner,null,"DIRECTORY_SYNC_COMPLETED")).size());
                assertEquals("OK",directory.patch(owner,off,active(false),admin).getHeaders().getFirst("X-Keycloak-Sync"));
                verify(kc,times(7)).disable("client");
                db.update("INSERT INTO directory_disable(owner_id,client,next_attempt) VALUES (?,'client',now())",owner);
                new DisableWorker(directory).poll();
                verify(kc,times(8)).disable("client");
                assertEquals(0L,((Map<?,?>)directory.summary(null)).get("total"));
                directory.patch(owner,off,active(true),admin);
                assertThrows(ResponseStatusException.class,()->api.grant(agent,app,"DPOP"));
                assertThrows(ResponseStatusException.class,()->directory.link(owner,agent,app,link,admin));
                directory.link(owner,agent,app,new Directory.Link("alice",2L,3L),admin);
                api.grant(agent,app,"API_KEY");
                assertThrows(ResponseStatusException.class,()->api.grant(agent,other,"API_KEY"));
                assertEquals(0,db.queryForObject("SELECT count(*) FROM api_key WHERE enabled AND app_id=?",Integer.class,app));
                assertEquals(1,db.queryForObject("SELECT count(*) FROM audit_event WHERE event_type='DIRECTORY_OFFBOARDED'",Integer.class));
            }finally{db.execute("DROP SCHEMA "+schema+" CASCADE");}
        }
    }
}
