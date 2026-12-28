package io.agentiam;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.jwk.JWK;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.net.URI;
import java.time.*;
import java.sql.Timestamp;
import java.util.*;

@RestController public class Api {
 final JdbcTemplate db; final Settings s; final ObjectMapper json; final TransactionTemplate tx; final KeycloakProvider kc; final StringRedisTemplate redis; final JwtDecoder agentJwt;
 Api(JdbcTemplate db,Settings s,ObjectMapper json,TransactionTemplate tx,KeycloakProvider kc,StringRedisTemplate redis){this.db=db;this.s=s;this.json=json;this.tx=tx;this.kc=kc;this.redis=redis;this.agentJwt=NimbusJwtDecoder.withJwkSetUri(s.internal+"/realms/agents/protocol/openid-connect/certs").jwsAlgorithm(org.springframework.security.oauth2.jose.jws.SignatureAlgorithm.RS256).build();}
 static ResponseStatusException bad(){return new ResponseStatusException(HttpStatus.BAD_REQUEST,"INVALID_REQUEST");}
 static ResponseStatusException denied(){return new ResponseStatusException(HttpStatus.UNAUTHORIZED,"INVALID_CREDENTIAL");}
 static String str(Map<?,?> m,String k){Object v=m.get(k);if(!(v instanceof String x)||x.isBlank()||x.length()>16384)throw bad();return x;}
 static UUID id(Map<?,?> m,String k){return UUID.fromString(str(m,k));}
 static String mode(Map<?,?> m){String v=str(m,"mode");if(!Set.of("API_KEY","DPOP","BOTH").contains(v))throw bad();return v;}
 static String scopes(Map<?,?> m){String v=str(m,"scopes");if(!v.matches("[a-zA-Z0-9:_./-]+( [a-zA-Z0-9:_./-]+)*")||v.length()>2048)throw bad();return String.join(" ",new TreeSet<>(Arrays.asList(v.split(" "))));}
 static Set<String> scopeSet(String v){return new HashSet<>(Arrays.asList(v.split(" ")));}
 static boolean allows(Object mode,String type){return "BOTH".equals(mode)||type.equals(mode);}
 Map<String,Object> one(String sql,Object... args){var rows=db.queryForList(sql,args);if(rows.size()!=1)throw denied();return rows.getFirst();}
 void audit(String event,String actor,String target){db.update("INSERT INTO audit_event(event_type,actor,target) VALUES(?,?,?)",event,actor,target);}
 String digest(String value){return Crypto.hmac(s.pepper,value);}
 static String name(Map<?,?> m){String n=str(m,"name");if(n.length()>128)throw bad();return n;}
 String resource(Map<?,?> m){String r=str(m,"resource");URI u=URI.create(r);if(u.getHost()==null||!u.getHost().equals(u.getHost().toLowerCase(Locale.ROOT))||u.getRawPath()==null||u.getRawPath().isEmpty()||!u.normalize().equals(u)||u.getPort()==80&&"http".equals(u.getScheme())||u.getPort()==443&&"https".equals(u.getScheme())||u.getRawQuery()!=null||u.getRawFragment()!=null||u.getRawUserInfo()!=null||(!"https".equals(u.getScheme())&&!(s.devHttp&&"http".equals(u.getScheme()))))throw bad();return r;}
 Map<String,Object> grant(UUID a,UUID app,String type){
  var row=one("""
    SELECT b.local_subject,b.scopes,b.binding_epoch,a.mode agent_mode,p.mode app_mode,p.resource,
           (SELECT string_agg(DISTINCT c.scope,' ') FROM separation_conflict c
             WHERE c.app_id=b.app_id AND c.agent_id=b.agent_id) AS blocked,
           b.owner_id,b.group_id,b.assignment_revision,g.enabled group_enabled,g.scopes group_scopes,g.revision group_revision
    FROM binding b JOIN agent a ON a.id=b.agent_id JOIN application p ON p.id=b.app_id
    LEFT JOIN directory_user u ON u.id=b.owner_id
    LEFT JOIN application_group g ON g.app_id=b.app_id AND g.id=b.group_id
    WHERE b.agent_id=? AND b.app_id=? AND b.enabled AND (b.valid_until IS NULL OR b.valid_until>clock_timestamp())
      AND a.enabled AND p.enabled AND (b.owner_id IS NULL OR u.active)
      AND (b.group_id IS NULL OR EXISTS (
        SELECT FROM role_eligibility re WHERE re.app_id=b.app_id AND re.agent_id=b.agent_id
          AND re.group_id=b.group_id AND re.eligibility IN ('MATCH','UNRESTRICTED')))
      AND (g.directory_group_id IS NULL OR EXISTS (
        SELECT 1 FROM organization_path path JOIN directory_member dm ON dm.group_id=path.descendant
        WHERE path.ancestor=g.directory_group_id AND dm.user_id=u.id AND dm.user_revision=u.revision))
    """,a,app);
  if(!allows(row.get("agent_mode"),type)||!allows(row.get("app_mode"),type))throw denied();
  ApplicationGroups.restrict(row);
  if(row.remove("blocked") instanceof String blocked){
   var allowed=new TreeSet<>(scopeSet(str(row,"scopes")));
   allowed.removeAll(scopeSet(blocked));
   if(allowed.isEmpty())throw denied();
   row.put("scopes",String.join(" ",allowed));
  }
  return row;
 }
 @GetMapping("/health") Map<String,Object> health(){return Map.of("status","UP");}
 @GetMapping("/api/v1/admin/agents") Object agents(){return db.queryForList("SELECT id,name,enabled,mode,created_at FROM agent ORDER BY created_at DESC LIMIT 100");}
 @PostMapping("/api/v1/admin/agents") Object createAgent(@RequestBody Map<String,Object> m,@AuthenticationPrincipal Jwt admin){UUID id=UUID.randomUUID();db.update("INSERT INTO agent(id,name,mode) VALUES(?,?,?)",id,name(m),mode(m));audit("AGENT_CREATED",admin.getSubject(),id.toString());return Map.of("id",id);}
 @PatchMapping("/api/v1/admin/agents/{id}") Object agentState(@PathVariable UUID id,@RequestBody Map<String,Object> m,@AuthenticationPrincipal Jwt admin){if(!(m.get("enabled") instanceof Boolean enabled))throw bad();if(db.update("UPDATE agent SET enabled=? WHERE id=?",enabled,id)!=1)throw bad();audit(enabled?"AGENT_ENABLED":"AGENT_DISABLED",admin.getSubject(),id.toString());boolean synced=true;for(var row:db.queryForList("SELECT e.kc_id, p.enabled app_enabled FROM enrollment e JOIN application p ON p.id=e.app_id WHERE e.agent_id=? AND e.status='ACTIVE' AND e.kc_id IS NOT NULL",id)){try{kc.setEnabled((String)row.get("kc_id"),enabled&&Boolean.TRUE.equals(row.get("app_enabled")));}catch(Exception ex){synced=false;}}if(!synced)audit("KEYCLOAK_SYNC_FAILED",admin.getSubject(),id.toString());return Map.of("enabled",enabled,"keycloak_sync",synced?"OK":"FAILED");}
 @GetMapping("/api/v1/admin/applications") Object apps(){return db.queryForList("SELECT id,name,resource,mode,enabled FROM application ORDER BY name LIMIT 100");}
 @PostMapping("/api/v1/admin/applications") Object createApp(@RequestBody Map<String,Object> m,@AuthenticationPrincipal Jwt admin){UUID id=UUID.randomUUID();String secret=Crypto.random();db.update("INSERT INTO application(id,name,resource,mode,verifier_hash) VALUES(?,?,?,?,?)",id,name(m),resource(m),mode(m),digest(secret));audit("APPLICATION_CREATED",admin.getSubject(),id.toString());return Map.of("id",id,"verifier_secret",secret);}
 @PutMapping("/api/v1/admin/agents/{agent}/bindings/{app}") Object bind(@PathVariable UUID agent,@PathVariable UUID app,@RequestBody Map<String,Object> m,@AuthenticationPrincipal Jwt admin){String subject=str(m,"local_subject");if(subject.length()>255)throw bad();if(db.update("INSERT INTO binding(agent_id,app_id,local_subject,scopes,binding_epoch) VALUES(?,?,?,?,?) ON CONFLICT(agent_id,app_id) DO UPDATE SET local_subject=excluded.local_subject,scopes=excluded.scopes,enabled=true,binding_epoch=CASE WHEN binding.enabled THEN binding.binding_epoch ELSE excluded.binding_epoch END WHERE (binding.local_subject=excluded.local_subject OR NOT binding.enabled) AND (binding.owner_id IS NULL OR binding.enabled)",agent,app,subject,scopes(m),UUID.randomUUID())!=1)throw new ResponseStatusException(HttpStatus.CONFLICT,"BINDING_SUBJECT_IMMUTABLE");audit("BINDING_UPDATED",admin.getSubject(),agent+":"+app);return Map.of("status","ACTIVE");}
 @PatchMapping("/api/v1/admin/applications/{id}") Object appState(@PathVariable UUID id,@RequestBody Map<String,Object> m,@AuthenticationPrincipal Jwt admin){
  if(!(m.get("enabled") instanceof Boolean enabled)||db.update("UPDATE application SET enabled=? WHERE id=?",enabled,id)!=1)throw bad();
  boolean synced=true;for(var row:db.queryForList("SELECT e.kc_id,a.enabled agent_enabled FROM enrollment e JOIN agent a ON a.id=e.agent_id WHERE e.app_id=? AND e.status='ACTIVE' AND e.kc_id IS NOT NULL",id)){try{kc.setEnabled((String)row.get("kc_id"),enabled&&Boolean.TRUE.equals(row.get("agent_enabled")));}catch(Exception ex){synced=false;}}
  audit(enabled?"APPLICATION_ENABLED":"APPLICATION_DISABLED",admin.getSubject(),id.toString());return Map.of("enabled",enabled,"keycloak_sync",synced?"OK":"FAILED");
 }
 @DeleteMapping("/api/v1/admin/agents/{agent}/bindings/{app}") Object revokeBinding(@PathVariable UUID agent,@PathVariable UUID app,@AuthenticationPrincipal Jwt admin){
  var clients=tx.execute(st->disableBinding(agent,app));
  boolean synced=true;for(var row:clients){try{kc.disable((String)row.get("kc_id"));}catch(Exception ex){synced=false;}}
  audit("BINDING_REVOKED",admin.getSubject(),agent+":"+app);return Map.of("status","REVOKED","keycloak_sync",synced?"OK":"FAILED");
 }
 List<Map<String,Object>> disableBinding(UUID agent,UUID app){
  if(db.update("UPDATE binding SET enabled=false,assignment_revision=assignment_revision+1 WHERE agent_id=? AND app_id=?",agent,app)!=1)throw bad();
  var rows=db.queryForList("SELECT id,kc_id FROM enrollment WHERE agent_id=? AND app_id=? AND kc_id IS NOT NULL",agent,app);
  db.update("UPDATE enrollment SET status='REVOKED' WHERE agent_id=? AND app_id=?",agent,app);
  db.update("UPDATE api_key SET enabled=false WHERE agent_id=? AND app_id=?",agent,app);
  return rows;
 }
 @GetMapping("/api/v1/admin/bindings") Object bindings(){return db.queryForList("SELECT agent_id,app_id,local_subject,scopes,enabled,valid_until,group_id,assignment_revision,owner_id FROM binding LIMIT 100");}
 // Other controllers read fields on this shared bean. Use explicit transactions to avoid a class proxy.
 private void lockIssuance(UUID agent,UUID app){
  one("SELECT agent_id FROM binding WHERE agent_id=? AND app_id=? FOR SHARE",agent,app);
 }
 @PostMapping("/api/v1/admin/api-keys") Object createKey(@RequestBody Map<String,Object> m,@AuthenticationPrincipal Jwt admin){
  return tx.execute(status->{
   UUID agent=id(m,"agent_id"),app=id(m,"app_id"),id=UUID.randomUUID();
   lockIssuance(agent,app);
   var g=grant(agent,app,"API_KEY");
   String scope=scopes(m);
   if(!scopeSet(str(g,"scopes")).containsAll(scopeSet(scope)))throw bad();
   String secret=Crypto.random();
   db.update("INSERT INTO api_key(id,agent_id,app_id,secret_hash,scopes,binding_epoch,expires_at) VALUES(?,?,?,?,?,?,now()+interval '30 days')",id,agent,app,digest(secret),scope,g.get("binding_epoch"));
   audit("API_KEY_CREATED",admin.getSubject(),id.toString());
   return Map.of("id",id,"api_key","agk_"+id+"."+secret);
  });
 }
 @GetMapping("/api/v1/admin/api-keys") Object keys(){return db.queryForList("SELECT id,agent_id,app_id,scopes,expires_at,enabled FROM api_key ORDER BY expires_at DESC LIMIT 100");}
 @DeleteMapping("/api/v1/admin/api-keys/{id}") Object revokeKey(@PathVariable UUID id,@AuthenticationPrincipal Jwt admin){db.update("UPDATE api_key SET enabled=false WHERE id=?",id);audit("API_KEY_REVOKED",admin.getSubject(),id.toString());return Map.of("status","REVOKED");}
 @PostMapping("/api/v1/admin/enrollments") Object invite(@RequestBody Map<String,Object> m,@AuthenticationPrincipal Jwt admin){
  return tx.execute(status->{
   UUID agent=id(m,"agent_id"),app=id(m,"app_id"),id=UUID.randomUUID();
   lockIssuance(agent,app);
   var g=grant(agent,app,"DPOP");
   String code=Crypto.random();
   db.update("INSERT INTO enrollment(id,agent_id,app_id,code_hash,binding_epoch,expires_at) VALUES(?,?,?,?,?,now()+interval '10 minutes')",id,agent,app,digest(code),g.get("binding_epoch"));
   audit("ENROLLMENT_CREATED",admin.getSubject(),id.toString());
   return Map.of("id",id,"enrollment_code",code);
  });
 }
 @GetMapping("/api/v1/admin/enrollments") Object enrollments(){return db.queryForList("SELECT id,agent_id,app_id,status,expires_at,client_id,dpop_jkt FROM enrollment LIMIT 100");}
 @DeleteMapping("/api/v1/admin/enrollments/{id}") Object revokeEnrollment(@PathVariable UUID id,@AuthenticationPrincipal Jwt admin){var r=one("SELECT kc_id FROM enrollment WHERE id=?",id);db.update("UPDATE enrollment SET status='REVOKED' WHERE id=?",id);audit("ENROLLMENT_REVOKED",admin.getSubject(),id.toString());try{kc.disable((String)r.get("kc_id"));}catch(Exception ignored){return Map.of("status","REVOKED","keycloak_sync","FAILED");}return Map.of("status","REVOKED","keycloak_sync","OK");}
 @PostMapping("/api/v1/enrollment/challenges") Object challenge(@RequestBody Map<String,Object> m)throws Exception{
  String auth=Crypto.publicKey(json.writeValueAsString(m.get("authentication_jwk")),false).toJSONString(),dpop=Crypto.publicKey(json.writeValueAsString(m.get("dpop_jwk")),true).toJSONString();JWK a=Crypto.publicKey(auth,false),d=Crypto.publicKey(dpop,true);if(Crypto.jkt(a).equals(Crypto.jkt(d)))throw bad();String nonce=Crypto.random();String codeHash=digest(str(m,"enrollment_code"));
  var r=tx.execute(st->{var row=one("SELECT id,agent_id,app_id,binding_epoch FROM enrollment WHERE code_hash=? AND expires_at>now() AND status IN ('CREATED','CHALLENGED') FOR UPDATE",codeHash);var g=grant((UUID)row.get("agent_id"),(UUID)row.get("app_id"),"DPOP");if(!g.get("binding_epoch").equals(row.get("binding_epoch")))throw denied();db.update("UPDATE enrollment SET status='CHALLENGED',challenge=?,challenge_expires=now()+interval '60 seconds',auth_jwk=?,dpop_jwk=? WHERE id=?",nonce,auth,dpop,row.get("id"));return row;});
  return Map.of("challenge_id",r.get("id"),"nonce",nonce,"audience",s.publicBase+"/api/v1/enrollment/complete","authentication_jkt",Crypto.jkt(a),"dpop_jkt",Crypto.jkt(d));
 }
 void checkEnrollmentProof(String proof,JWK key,Map<String,Object> r,String authJkt,String dpopJkt)throws Exception{var c=Crypto.verify(proof,key,"agentiam-enrollment+jwt").getJWTClaimsSet();Crypto.time(c,true);Crypto.require(c.getAudience().equals(List.of(s.publicBase+"/api/v1/enrollment/complete"))&&r.get("id").toString().equals(c.getStringClaim("challenge_id"))&&r.get("challenge").equals(c.getStringClaim("nonce"))&&authJkt.equals(c.getStringClaim("authentication_jkt"))&&dpopJkt.equals(c.getStringClaim("dpop_jkt")));}
 @PostMapping("/api/v1/enrollment/complete") Object complete(@RequestBody Map<String,Object> m)throws Exception{
  UUID id=id(m,"challenge_id");var r=one("SELECT * FROM enrollment WHERE id=? AND status='CHALLENGED' AND expires_at>now() AND challenge_expires>now()",id);JWK a=Crypto.publicKey(str(r,"auth_jwk"),false),d=Crypto.publicKey(str(r,"dpop_jwk"),true);String aj=Crypto.jkt(a),dj=Crypto.jkt(d);try{checkEnrollmentProof(str(m,"authentication_proof"),a,r,aj,dj);checkEnrollmentProof(str(m,"dpop_key_proof"),d,r,aj,dj);}catch(Exception e){throw denied();}
  var g=grant((UUID)r.get("agent_id"),(UUID)r.get("app_id"),"DPOP");if(!g.get("binding_epoch").equals(r.get("binding_epoch")))throw denied();String client="ai-"+id;
  if(db.update("UPDATE enrollment SET status='PROVISIONING',client_id=?,dpop_jkt=?,scope_snapshot=? WHERE id=? AND status='CHALLENGED' AND challenge=? AND challenge_expires>now() AND expires_at>now()",client,dj,g.get("scopes"),id,r.get("challenge"))!=1)throw denied();
  KeycloakProvider.Client c=null;try{c=kc.provision(client,str(g,"resource"),a.toJSONString());if(db.update("UPDATE enrollment SET status='ACTIVE',kc_id=?,kc_subject=?,challenge=NULL WHERE id=? AND status='PROVISIONING'",c.id(),c.subject(),id)!=1){kc.disable(c.id());throw new IllegalStateException();}}catch(Exception e){db.update("UPDATE enrollment SET status='FAILED' WHERE id=? AND status='PROVISIONING'",id);if(c!=null){try{kc.disable(c.id());}catch(Exception ignored){}}audit("ENROLLMENT_FAILED","enrollment",id.toString());throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"PROVISIONING_FAILED");}
  audit("ENROLLMENT_ACTIVE","enrollment",id.toString());return Map.of("agent_id",r.get("agent_id"),"client_id",client,"issuer",s.issuer,"resource",g.get("resource"),"scopes",g.get("scopes"));
 }
 @GetMapping("/api/v1/admin/audit") Object events(){return db.queryForList("SELECT * FROM audit_event ORDER BY id DESC LIMIT 100");}
 @PostMapping("/api/v1/verify") Object verify(@RequestHeader("X-App-Id") UUID app,@RequestHeader("X-App-Secret") String secret,@RequestBody Map<String,Object> m){
  try{var p=one("SELECT * FROM application WHERE id=? AND enabled",app);if(!Crypto.same(str(p,"verifier_hash"),digest(secret)))throw denied();if(!p.get("resource").equals(str(m,"uri"))||!Set.of("GET","POST","PUT","PATCH","DELETE","HEAD").contains(str(m,"method")))throw denied();String scheme=str(m,"scheme"),token=str(m,"token");UUID agent;Object epoch;Set<String> granted;String credential;String method;
   if("Bearer".equals(scheme)&&token.startsWith("agk_")){String[] parts=token.substring(4).split("\\.",-1);if(parts.length!=2)throw denied();UUID key=UUID.fromString(parts[0]);var k=one("SELECT * FROM api_key WHERE id=? AND app_id=? AND enabled AND expires_at>now()",key,app);if(!Crypto.same(str(k,"secret_hash"),digest(parts[1])))throw denied();agent=(UUID)k.get("agent_id");epoch=k.get("binding_epoch");granted=scopeSet(str(k,"scopes"));credential=key.toString();method="API_KEY";
   }else if("DPoP".equals(scheme)&&!token.startsWith("agk_")){
    Jwt j=agentJwt.decode(token);Instant now=Instant.now();Crypto.require(j.getIssuer()!=null&&s.issuer.equals(j.getIssuer().toString())&&j.getExpiresAt()!=null&&j.getExpiresAt().isAfter(now)&&j.getIssuedAt()!=null&&j.getIssuedAt().isBefore(now.plusSeconds(10))&&j.getAudience()!=null&&j.getAudience().contains(p.get("resource"))&&Set.of("Bearer","DPoP").contains(j.getClaimAsString("typ")));
    var e=one("SELECT * FROM enrollment WHERE app_id=? AND client_id=? AND kc_subject=? AND status='ACTIVE'",app,j.getClaimAsString("azp"),j.getSubject());String jkt=str(e,"dpop_jkt");Map<String,Object> cnf=j.getClaimAsMap("cnf");Crypto.require(cnf!=null&&jkt.equals(cnf.get("jkt")));
    var proof=com.nimbusds.jwt.SignedJWT.parse(str(m,"proof"));JWK jwk=proof.getHeader().getJWK();Crypto.require(jwk!=null);jwk=Crypto.publicKey(jwk.toJSONString(),true);var c=Crypto.verify(str(m,"proof"),jwk,"dpop+jwt").getJWTClaimsSet();Crypto.time(c,false);Crypto.require(jkt.equals(Crypto.jkt(jwk))&&str(m,"method").equals(c.getStringClaim("htm"))&&p.get("resource").equals(str(m,"uri"))&&p.get("resource").equals(c.getStringClaim("htu"))&&Crypto.same(Crypto.hash(token),c.getStringClaim("ath")));
    String replay="agentiam:dpop:"+Crypto.hash(s.issuer+":"+jkt+":"+c.getJWTID());if(!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(replay,"1",Duration.ofSeconds(80))))throw denied();agent=(UUID)e.get("agent_id");epoch=e.get("binding_epoch");granted=scopeSet(str(e,"scope_snapshot"));credential=e.get("id").toString();method="DPOP";
   }else throw denied();
   var g=grant(agent,app,method);if(!g.get("binding_epoch").equals(epoch))throw denied();Set<String> effective=scopeSet(str(g,"scopes"));if(granted!=null)effective.retainAll(granted);if(effective.isEmpty())throw denied();if(m.containsKey("gateway_scope")){
    String scope=str(m,"gateway_scope");
    var policy=one("SELECT require_dpop,revision FROM gateway_access WHERE app_id=? AND scope=? AND enabled",app,scope);
    if(!GatewayAccess.permits(scope,effective,method,Boolean.TRUE.equals(policy.get("require_dpop"))))throw denied();
    var reply=new HashMap<String,Object>(Map.of("active",true,"agent_id",agent,"app_id",app,"local_subject",g.get("local_subject"),
        "gateway_scope",scope,"revision",policy.get("revision"),"auth_method",method,
        "binding_epoch",epoch,"credential_id",credential));
    if(g.get("group_id")!=null)reply.put("assignment_version",
        g.get("group_id")+":"+g.get("assignment_revision")+":"+g.get("group_revision"));
    else if(g.get("owner_id")!=null)reply.put("assignment_version","directory:"+g.get("assignment_revision"));
    Execution.check(this,agent,app,scope,m,g,reply);
    return reply;
   }
   audit("AUTHENTICATED",agent.toString(),app.toString());return Map.of("active",true,"agent_id",agent,"local_subject",g.get("local_subject"),"scopes",new TreeSet<>(effective),"auth_method",method,"credential_id",credential);
  }catch(Exception e){try{audit("AUTHENTICATION_DENIED","verifier",app.toString());}catch(Exception ignored){}throw denied();}
 }
}
