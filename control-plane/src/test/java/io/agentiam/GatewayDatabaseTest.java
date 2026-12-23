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
                    new ClassPathResource("db/migration/V2__gateway_access.sql")).execute(source);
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
                var issue=Map.<String,Object>of("agent_id",agent.toString(),"app_id",app.toString(),"scopes",scope);
                var request=new HashMap<String,Object>(Map.of("method","POST","uri",audience,"gateway_scope",scope,"scheme","Bearer"));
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
                controller.set(app,scope,new GatewayAccess.Policy(false,false),admin);
                denied.run();
                controller.set(app,scope,new GatewayAccess.Policy(true,false),admin);
                db.update("UPDATE binding SET valid_until=now()-interval '1 second'");
                denied.run();
                controller.limit(agent,app,new GatewayAccess.Lease(Instant.now().plusSeconds(300)),admin);
                denied.run();
                rotate.run();
                api.verify(app,secret,request);
                db.update("INSERT INTO enrollment(id,agent_id,app_id,code_hash,binding_epoch,expires_at,status,kc_id) VALUES(?,?,?,'fixture',?,now(),'ACTIVE','client')",UUID.randomUUID(),agent,app,UUID.randomUUID());
                doThrow(new IllegalStateException()).when(kc).disable("client");
                var revoke=(Map<?,?>)controller.revoke(agent,admin);
                assertEquals("FAILED",revoke.get("keycloak_sync"));
                verify(kc).disable("client");
                denied.run();
                assertEquals(1,db.queryForObject("SELECT count(*) FROM audit_event WHERE event_type='CREDENTIALS_REVOKED'",Integer.class));
            } finally {
                db.execute("DROP SCHEMA "+schema+" CASCADE");
            }
        }
    }
}
