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
                for(String name:List.of("V1__initial","V2__gateway_access","V3__application_groups","V4__directory_users","V5__directory_groups","V6__organization","V7__execution","V8__workforce","V9__workforce_apps","V10__workforce_policy","V11__delegated_access","V12__identity_events","V13__disable_retry","V14__directory_runs","V15__coverage","V16__review_queue"))
                    migrations.addScript(new ClassPathResource("db/migration/"+name+".sql"));
                migrations.execute(source);
                var settings=new Settings();
                settings.internal="https://issuer.invalid";
                settings.pepper=Crypto.random();
                var kc=mock(KeycloakProvider.class);
                var api=new Api(db,settings,null,new TransactionTemplate(new DataSourceTransactionManager(source)),kc,null);
                var admin=Jwt.withTokenValue("test").header("alg","RS256").subject("operator").build();
                var directory=new Directory(api);
                var person=Map.<String,Object>of("schemas",List.of(Directory.CORE),"externalId","east:"+UUID.randomUUID(),"userName","Alice","active",true);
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
                db.update("INSERT INTO directory_source(source) VALUES ('east'),('west')");
                var sources=new DirectorySources(api);
                assertTrue(sources.relations("west",owner,0).isEmpty());
                java.util.function.Supplier<Object> finding=()->sources.relations("east",owner,0).getFirst().get("finding");
                assertEquals("UNLINKED",finding.get());
                var execution=new Execution(api);
                var invalid=new Execution.Scope(agent,app,"proxy:api:orders","autonomous","a".repeat(64),"crm");
                assertEquals(400,assertThrows(ResponseStatusException.class,()->execution.register(invalid,admin)).getStatusCode().value());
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
                UUID dept=UUID.randomUUID();
                db.update("INSERT INTO directory_group(id,external_id,display_name) VALUES (?,'D','Sales')",dept);
                db.update("INSERT INTO organization_path VALUES (?,?,0)",dept,dept);
                db.update("INSERT INTO directory_member VALUES (?,?,1)",dept,owner);
                staff.configure("crm",new Workforce.Application("CRM","https://crm.example.org",dept,true,0L),admin);
                staff.policy("crm",new Workforce.Policy(1,"",0,7),admin);
                db.update("UPDATE protection_scope SET workforce_client_id='crm' WHERE id=?",scope);
                assertEquals("ENTITLEMENT",finding.get());
                var linked=new Execution.Mandate(owner,"order-3","REF",10);
                assertThrows(ResponseStatusException.class,()->execution.delegate(scope,linked,admin));
                var reviewer=Jwt.withTokenValue("test").header("alg","RS256").subject("reviewer").build();
                var identity=db.queryForObject("SELECT binding_id FROM workforce_identity WHERE owner_id=?",UUID.class,owner);
                staff.review("crm",owner,new Workforce.Review(2,identity,1,0L,true),reviewer);
                assertEquals("ONLINE_CHECK",finding.get());
                var grant=(UUID)((Map<?,?>)execution.delegate(scope,linked,admin)).get("id");
                staff.decide(grant,approve,strong);
                String eligible="SELECT count(*) FROM eligible_delegation WHERE id=?";
                assertEquals(1,db.queryForObject(eligible,Integer.class,grant));
                staff.review("crm",owner,new Workforce.Review(2,identity,1,1L,false),reviewer);
                assertEquals(0,db.queryForObject(eligible,Integer.class,grant));
                staff.review("crm",owner,new Workforce.Review(2,identity,1,2L,true),reviewer);
                assertEquals(0,db.queryForObject(eligible,Integer.class,grant));
                execution.delegate(scope,new Execution.Mandate(owner,"order-4","REF",10),admin);
                var transfer=Map.<String,Object>of("schemas",List.of(Directory.PROTOCOL+"PatchOp"),
                    "Operations",List.of(Map.of("op","replace","path",Directory.ENTERPRISE+":department","value","Engineering")));
                String version=created.getHeaders().getETag();
                var moved=directory.patch(owner,version,transfer,admin);
                assertEquals("DISABLED",finding.get());
                assertThrows(ResponseStatusException.class,()->directory.patch(owner,version,transfer,admin));
                assertEquals(moved.getHeaders().getETag(),directory.patch(owner,moved.getHeaders().getETag(),transfer,admin).getHeaders().getETag());
                assertTrue(db.queryForObject("SELECT active FROM directory_user WHERE id=?",Boolean.class,owner));
                assertEquals(0,db.queryForObject("SELECT count(*) FROM binding WHERE enabled AND owner_id=?",Integer.class,owner));
                assertEquals(0,db.queryForObject("SELECT count(*) FROM task_delegation WHERE NOT revoked",Integer.class));
                assertEquals(1,db.queryForObject("SELECT count(*) FROM audit_event WHERE event_type='DIRECTORY_TRANSFERRED'",Integer.class));
            }finally{db.execute("DROP SCHEMA "+schema+" CASCADE");}
        }
    }
}
