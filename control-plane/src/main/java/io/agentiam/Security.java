package io.agentiam;
import org.springframework.context.annotation.*;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
@Configuration public class Security {
 static JwtDecoder decoder(String issuer,String jwks,String aud){
  NimbusJwtDecoder d=NimbusJwtDecoder.withJwkSetUri(jwks).jwsAlgorithm(SignatureAlgorithm.RS256).build();
  d.setJwtValidator(new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(issuer),new JwtClaimValidator<java.util.List<String>>(JwtClaimNames.AUD,a->a!=null&&a.contains(aud)),new JwtClaimValidator<java.time.Instant>(JwtClaimNames.EXP,java.util.Objects::nonNull),new JwtClaimValidator<String>("typ","Bearer"::equals)));return d;
 }
 @Bean @org.springframework.core.annotation.Order(1)
 SecurityFilterChain workforceChain(HttpSecurity http,Settings s)throws Exception{
  var decoder=decoder(s.workforceIssuer,s.internal+"/realms/workforce/protocol/openid-connect/certs","agentiam-self");
  return http.securityMatcher("/api/v1/me","/api/v1/me/**").csrf(c->c.disable())
   .sessionManagement(x->x.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
   .authorizeHttpRequests(x->x.anyRequest().access((authentication,context)->{
    var auth=authentication.get();
    return new org.springframework.security.authorization.AuthorizationDecision(
     auth instanceof org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken jwt
     && "agentiam-portal".equals(jwt.getToken().getClaimAsString("azp"))
     && jwt.getToken().getExpiresAt().isAfter(java.time.Instant.now()));
   })).oauth2ResourceServer(x->x.jwt(j->j.decoder(decoder))).build();
 }
 @Bean @org.springframework.core.annotation.Order(2)
 SecurityFilterChain workforceAppsChain(HttpSecurity http,Settings s)throws Exception{
  var decoder=decoder(s.workforceIssuer,s.internal+"/realms/workforce/protocol/openid-connect/certs","agentiam-app-access");
  return http.securityMatcher("/api/v1/workforce/access/**").csrf(c->c.disable())
   .sessionManagement(x->x.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
   .authorizeHttpRequests(x->x.anyRequest().authenticated())
   .oauth2ResourceServer(x->x.jwt(j->j.decoder(decoder))).build();
 }
 @Bean @org.springframework.core.annotation.Order(3)
 SecurityFilterChain syncChain(HttpSecurity http,Settings s)throws Exception{
  var decoder=decoder(s.adminIssuer,s.internal+"/realms/management/protocol/openid-connect/certs","agentiam-sync");
  return http.securityMatcher("/api/v1/sync/scim/v2/**").csrf(c->c.disable())
   .sessionManagement(x->x.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
   .authorizeHttpRequests(x->x.anyRequest().authenticated())
   .oauth2ResourceServer(x->x.jwt(j->j.decoder(decoder))).build();
 }
 @Bean SecurityFilterChain chain(HttpSecurity http,Settings s)throws Exception{
  JwtDecoder admin=decoder(s.adminIssuer,s.internal+"/realms/management/protocol/openid-connect/certs","agentiam-control");
  http.csrf(c->c.disable()).sessionManagement(x->x.sessionCreationPolicy(SessionCreationPolicy.STATELESS)).authorizeHttpRequests(x->x.requestMatchers("/api/v1/admin/**").access((authentication,context)->{var a=authentication.get(); if(!(a instanceof org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken t))return new org.springframework.security.authorization.AuthorizationDecision(false);var roles=t.getToken().getClaimAsMap("realm_access");return new org.springframework.security.authorization.AuthorizationDecision("agentiam-console".equals(t.getToken().getClaimAsString("azp"))&&roles!=null&&roles.get("roles") instanceof java.util.Collection<?> r&&r.contains("platform-admin"));}).requestMatchers("/api/v1/enrollment/**","/api/v1/verify","/health").permitAll().anyRequest().denyAll()).oauth2ResourceServer(x->x.jwt(j->j.decoder(admin)));
  // Application verification uses X-App-Secret, not Authorization, to avoid the admin JWT filter.
  return http.build();
 }
}
