package io.agentiam;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
@Service public class KeycloakProvider {
 private final Settings s; private final ObjectMapper json; private final RestClient http;
 KeycloakProvider(Settings s,ObjectMapper json){this.s=s;this.json=json;var f=new org.springframework.http.client.SimpleClientHttpRequestFactory();f.setConnectTimeout(5000);f.setReadTimeout(10000);http=RestClient.builder().requestFactory(f).build();}
 String token(){var f=new LinkedMultiValueMap<String,String>();f.add("grant_type","client_credentials");f.add("client_id","agentiam-provisioner");f.add("scope","kc-admin-api");f.add("client_secret",s.provisionSecret);Map r=http.post().uri(s.internal+"/realms/agents/protocol/openid-connect/token").contentType(MediaType.APPLICATION_FORM_URLENCODED).body(f).retrieve().body(Map.class);return (String)r.get("access_token");}
 record Client(String id,String subject){}
 Client provision(String clientId,String resource,String authJwk)throws Exception{
  String token=token(), base=s.internal+"/admin/realms/agents/clients";
  Map<String,Object> config=new LinkedHashMap<>();config.put("clientId",clientId);config.put("enabled",false);config.put("protocol","openid-connect");config.put("publicClient",false);config.put("clientAuthenticatorType","client-jwt");config.put("serviceAccountsEnabled",true);config.put("standardFlowEnabled",false);config.put("directAccessGrantsEnabled",false);config.put("implicitFlowEnabled",false);config.put("fullScopeAllowed",false);config.put("defaultClientScopes",List.of("basic"));config.put("optionalClientScopes",List.of());
  // Keycloak 26.8 requires an explicit use for locally stored signing keys.
  var key=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(authJwk);
  String algorithm=switch(key.path("kty").asText()){
   case "RSA" -> "RS256";
   case "EC" -> "ES256";
   default -> throw new IllegalArgumentException("Unsupported authentication key");
  };
  key.put("use","sig");
  key.put("alg",algorithm);
  config.put("attributes",Map.of(
      "dpop.bound.access.tokens","true",
      "use.jwks.string","true",
      "jwks.string",json.writeValueAsString(Map.of("keys",List.of(key))),
      "use.jwks.url","false","access.token.lifespan","300",
      "token.endpoint.auth.signing.alg",algorithm,
      "client_credentials.use_refresh_token","false"));
  config.put("protocolMappers",List.of(Map.of("name","agentiam-audience","protocol","openid-connect","protocolMapper","oidc-audience-mapper","config",Map.of("included.custom.audience",resource,"access.token.claim","true","id.token.claim","false"))));
  List<?> existing=http.get().uri(base+"?clientId={id}&exact=true",clientId).headers(h->h.setBearerAuth(token)).retrieve().body(List.class);String id;
  if(existing.isEmpty()){var response=http.post().uri(base).headers(h->h.setBearerAuth(token)).contentType(MediaType.APPLICATION_JSON).body(config).retrieve().toBodilessEntity();var location=response.getHeaders().getLocation();if(location==null)throw new IllegalStateException("missing location");id=location.getPath().substring(location.getPath().lastIndexOf('/')+1);}else{if(existing.size()!=1||!clientId.equals(((Map<?,?>)existing.getFirst()).get("clientId")))throw new IllegalStateException("client collision");id=(String)((Map<?,?>)existing.getFirst()).get("id");}
  // No externally supplied IDs; generated client names are reserved to this control plane.
  config.put("enabled",true);http.put().uri(base+"/{id}",id).headers(h->h.setBearerAuth(token)).contentType(MediaType.APPLICATION_JSON).body(config).retrieve().toBodilessEntity();
  Map user=http.get().uri(base+"/{id}/service-account-user",id).headers(h->h.setBearerAuth(token)).retrieve().body(Map.class);return new Client(id,(String)user.get("id"));
 }
 void disable(String id){setEnabled(id,false);}
 void setEnabled(String id,boolean enabled){if(id==null)return;String token=token();http.put().uri(s.internal+"/admin/realms/agents/clients/{id}",id).headers(h->h.setBearerAuth(token)).contentType(MediaType.APPLICATION_JSON).body(Map.of("enabled",enabled)).retrieve().toBodilessEntity();}
}
