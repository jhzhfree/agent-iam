package io.agentiam.sdk;
import java.util.*;import java.security.*;import java.nio.charset.StandardCharsets;
public class AgentCryptoTest {
 public static void main(String[] args)throws Exception {
  var keys=AgentCrypto.generate();var a=AgentCrypto.publicJwk(keys.authentication().getPublic());var d=AgentCrypto.publicJwk(keys.dpop().getPublic());if(a.get("kid").equals(d.get("kid"))||!a.get("kid").equals(AgentCrypto.thumbprint(a))||!d.get("kid").equals(AgentCrypto.thumbprint(d)))throw new AssertionError("thumbprint");
  // Fixture codec only: production callers provide Jackson or another JSON codec.
  AgentCrypto.JsonCodec codec=new AgentCrypto.JsonCodec(){public String encode(Map<String,Object> m){return "{\"fixture\":true}";}public Map<String,Object> decode(String s){throw new UnsupportedOperationException();}};
  for(var k:List.of(keys.authentication(),keys.dpop())){String jwt=AgentCrypto.jwt(k,"JWT",Map.of(),false,codec);String[] p=jwt.split("\\.");var verifier=Signature.getInstance(k==keys.authentication()?"SHA256withRSA":"SHA256withECDSAinP1363Format");verifier.initVerify(k.getPublic());verifier.update((p[0]+"."+p[1]).getBytes(StandardCharsets.US_ASCII));if(!verifier.verify(Base64.getUrlDecoder().decode(p[2])))throw new AssertionError("signature");if(k==keys.dpop()&&Base64.getUrlDecoder().decode(p[2]).length!=64)throw new AssertionError("P1363");}
  if(!AgentCrypto.hash("abc").equals("ungWv48Bz-pBQUDeXa4iI7ADYaOWF3qctBD_YfIAFa0"))throw new AssertionError("SHA256");
  try{AgentClient.safe("http://not-local.example",true);throw new AssertionError();}catch(IllegalArgumentException expected){}
  System.out.println("PASS: Java 21 Agent SDK compilation; RSA/ES256 signature, JWK thumbprint, SHA-256, URL policy (fixture codec)");
 }
}
