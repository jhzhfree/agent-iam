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

class WorkforceTest {
    @Test
    void authenticationTimeIsIndependentOfTokenRefresh(){
        Map<String,Object> row=Map.of("status","APPROVED","required_acr","2","max_age_seconds",60);
        var jwt=employee("https://issuer.example","2");
        assertEquals("REAUTH_REQUIRED",Workforce.evaluate(row,jwt,1000));
        for(Object time:List.of(940L,1001,"999",false))
            assertEquals("REAUTH_REQUIRED",Workforce.evaluate(row,Jwt.withTokenValue("test").header("alg","RS256")
                .claim("acr","2").claim("auth_time",time).issuedAt(java.time.Instant.ofEpochSecond(999)).build(),1000));
        for(Object time:List.of(941,999L,java.time.Instant.ofEpochSecond(1000)))
            assertEquals("ALLOWED",Workforce.evaluate(row,Jwt.withTokenValue("test").header("alg","RS256")
                .claim("acr","2").claim("auth_time",time).build(),1000));
    }

    private Jwt employee(String issuer,String level){
        return Jwt.withTokenValue("test").header("alg","RS256").issuer(issuer)
            .subject("subject-1").claim("acr",level).build();
    }

    @Test
    @EnabledIfEnvironmentVariable(named="IAM_TEST_JDBC",matches="jdbc:postgresql:.*")
    void consentRequiresConfiguredAssuranceAndCurrentIdentity() throws Exception {
        try(var source=new SingleConnectionDataSource(System.getenv("IAM_TEST_JDBC"),true)){
            var db=new JdbcTemplate(source);
            String schema="workforce_test_"+UUID.randomUUID().toString().replace("-","");
            db.execute("CREATE SCHEMA "+schema);
            try{
                db.execute("SET search_path TO "+schema);
                var migrations=new ResourceDatabasePopulator();
                for(String name:List.of("V1__initial","V2__gateway_access","V3__application_groups","V4__directory_users","V5__directory_groups","V6__organization","V7__execution","V8__workforce","V9__workforce_apps","V10__workforce_policy"))
                    migrations.addScript(new ClassPathResource("db/migration/"+name+".sql"));
                migrations.execute(source);
                var settings=new Settings();
                settings.internal="https://issuer.invalid";
                settings.pepper=Crypto.random();
                var kc=mock(KeycloakProvider.class);
                var api=new Api(db,settings,null,new TransactionTemplate(new DataSourceTransactionManager(source)),kc,null);
                var admin=Jwt.withTokenValue("test").header("alg","RS256").subject("operator").build();
                var directory=new Directory(api);
                var person=Map.<String,Object>of("schemas",List.of(Directory.CORE),"externalId","hr-001","userName","Alice","active",true);
                var created=directory.create(person,admin);
                UUID owner=(UUID)((Map<?,?>)created.getBody()).get("id");

                settings.workforceIssuer="https://id.example.org/realms/workforce";
                settings.consentAcr="2";
                var staff=new Workforce(api,settings);
                var low=employee(settings.workforceIssuer,"1");
                var strong=employee(settings.workforceIssuer,"2");
                staff.link(owner,new Workforce.Link("subject-1",1L),admin);
                assertThrows(ResponseStatusException.class,()->staff.profile(employee("https://other.example.org","2")));

                UUID agent=UUID.randomUUID(),app=UUID.randomUUID(),scope=UUID.randomUUID();
                db.update("INSERT INTO agent(id,name,mode) VALUES (?,'bot','DPOP')",agent);
                db.update("INSERT INTO application(id,name,resource,mode,verifier_hash) VALUES (?,'app','https://example.org','DPOP','test')",app);
                api.bind(agent,app,Map.of("local_subject","alice","scopes","proxy:api:orders"),admin);
                directory.link(owner,agent,app,new Directory.Link("alice",0L,1L),admin);
                db.update("INSERT INTO gateway_access(app_id,scope) VALUES (?,'proxy:api:orders')",app);
                db.update("INSERT INTO protection_scope VALUES (?,?,?,'proxy:api:orders','on_behalf_of','test','op','reviewer','REF',now()+interval '1 hour')",scope,agent,app);
                var execution=new Execution(api);
                var request=new Execution.Mandate(owner,"order-1","REF",10);
                var id=(UUID)((Map<?,?>)execution.delegate(scope,request,admin)).get("id");
                var approve=new Workforce.Choice(true);
                assertEquals(403,assertThrows(ResponseStatusException.class,()->staff.decide(id,approve,low)).getStatusCode().value());
                staff.decide(id,approve,strong);
                staff.decide(id,new Workforce.Choice(false),low);
                assertThrows(ResponseStatusException.class,()->staff.decide(id,approve,strong));
                var next=new Execution.Mandate(owner,"order-2","REF",10);
                var pending=(UUID)((Map<?,?>)execution.delegate(scope,next,admin)).get("id");
                staff.unlink(owner,"subject-1",admin);
                assertThrows(ResponseStatusException.class,()->staff.profile(strong));
                staff.link(owner,new Workforce.Link("subject-1",1L),admin);
                assertThrows(ResponseStatusException.class,()->staff.decide(pending,approve,strong));
                assertEquals(0,db.queryForObject("SELECT count(*) FROM task_delegation WHERE NOT revoked",Integer.class));
            }finally{db.execute("DROP SCHEMA "+schema+" CASCADE");}
        }
    }
}
