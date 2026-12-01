package io.agentiam;
import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.*;
import com.nimbusds.jose.jwk.*;
import com.nimbusds.jwt.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
final class Crypto {
 private static final SecureRandom RNG=new SecureRandom();
 static String random(){byte[] b=new byte[32];RNG.nextBytes(b);return Base64.getUrlEncoder().withoutPadding().encodeToString(b);}
 static String hash(String v){try{return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(v.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
 static String hmac(String pepper,String v){try{Mac m=Mac.getInstance("HmacSHA256");m.init(new SecretKeySpec(pepper.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));return Base64.getUrlEncoder().withoutPadding().encodeToString(m.doFinal(v.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
 static boolean same(String a,String b){return a!=null&&b!=null&&MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8),b.getBytes(StandardCharsets.UTF_8));}
 static JWK publicKey(String json,boolean ecOnly)throws Exception{if(json.length()>8192)throw new IllegalArgumentException();JWK k=JWK.parse(json);if(k.isPrivate())throw new IllegalArgumentException();if(k instanceof ECKey ec&&Curve.P_256.equals(ec.getCurve()))return new ECKey.Builder(Curve.P_256,ec.getX(),ec.getY()).keyID(jkt(k)).build();if(!ecOnly&&k instanceof RSAKey rsa&&rsa.size()>=2048&&rsa.size()<=4096)return new RSAKey.Builder(rsa.getModulus(),rsa.getPublicExponent()).keyID(jkt(k)).build();throw new IllegalArgumentException("key type");}
 static SignedJWT verify(String token,JWK k,String typ)throws Exception{
  if(token==null||token.length()>16384)throw new IllegalArgumentException();SignedJWT j=SignedJWT.parse(token);
  if(!typ.equals(String.valueOf(j.getHeader().getType()))||j.getHeader().getCriticalParams()!=null&&!j.getHeader().getCriticalParams().isEmpty())throw new IllegalArgumentException();
  boolean valid=k instanceof ECKey ec&&JWSAlgorithm.ES256.equals(j.getHeader().getAlgorithm())?j.verify(new ECDSAVerifier(ec)):k instanceof RSAKey rsa&&JWSAlgorithm.RS256.equals(j.getHeader().getAlgorithm())&&j.verify(new RSASSAVerifier(rsa));
  if(!valid)throw new IllegalArgumentException();return j;
 }
 static void time(JWTClaimsSet c,boolean exp)throws Exception{Instant n=Instant.now();if(c.getIssueTime()==null||c.getIssueTime().toInstant().isBefore(n.minusSeconds(60))||c.getIssueTime().toInstant().isAfter(n.plusSeconds(10))||c.getJWTID()==null||c.getJWTID().length()>128||c.getJWTID().isBlank())throw new IllegalArgumentException();if(exp&&(c.getExpirationTime()==null||!c.getExpirationTime().toInstant().isAfter(n)||c.getExpirationTime().toInstant().isAfter(c.getIssueTime().toInstant().plusSeconds(60))))throw new IllegalArgumentException();}
 static void require(boolean ok){if(!ok)throw new IllegalArgumentException();}
 static String jkt(JWK k)throws Exception{return k.computeThumbprint().toString();}
}
