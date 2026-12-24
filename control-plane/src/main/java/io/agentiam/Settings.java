package io.agentiam;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
@Component public class Settings {
 @Value("${agentiam.pepper}") String pepper;
 @Value("${agentiam.public-base}") String publicBase;
 @Value("${agentiam.keycloak-internal}") String internal;
 @Value("${agentiam.issuer}") String issuer;
 @Value("${agentiam.admin-issuer}") String adminIssuer;
 @Value("${agentiam.workforce-issuer}") String workforceIssuer;
 @Value("${agentiam.consent-acr}") String consentAcr;
 @Value("${agentiam.provision-secret}") String provisionSecret;
 @Value("${agentiam.dev-http}") boolean devHttp;
 @jakarta.annotation.PostConstruct void check(){ if(pepper.length()<43||provisionSecret.length()<32) throw new IllegalStateException("Secrets too short"); if(!devHttp && (!workforceIssuer.startsWith("https://")||!issuer.startsWith("https://")||!adminIssuer.startsWith("https://")||!publicBase.startsWith("https://")||!internal.startsWith("https://"))) throw new IllegalStateException("HTTPS required"); }
}
