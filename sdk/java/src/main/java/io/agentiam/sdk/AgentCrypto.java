package io.agentiam.sdk;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.interfaces.*;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.*;

/** Dependency-free JDK 21 crypto helpers. Private key persistence is the caller's responsibility. */
public final class AgentCrypto {
    private AgentCrypto() {}
    public interface JsonCodec {
        String encode(Map<String,Object> value) throws Exception;
        Map<String,Object> decode(String value) throws Exception;
    }
    public record Keys(KeyPair authentication, KeyPair dpop) {}
    public static Keys generate() throws GeneralSecurityException {
        KeyPairGenerator rsa=KeyPairGenerator.getInstance("RSA");rsa.initialize(2048);
        KeyPairGenerator ec=KeyPairGenerator.getInstance("EC");ec.initialize(new ECGenParameterSpec("secp256r1"));
        return new Keys(rsa.generateKeyPair(),ec.generateKeyPair());
    }
    public static String base64(byte[] data) {return Base64.getUrlEncoder().withoutPadding().encodeToString(data);}
    static String base64(String data){return base64(data.getBytes(StandardCharsets.UTF_8));}
    public static String hash(String text)throws GeneralSecurityException{return base64(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.US_ASCII)));}
    private static byte[] unsigned(BigInteger i,int length){byte[] b=i.toByteArray();if(b.length>1&&b[0]==0)b=Arrays.copyOfRange(b,1,b.length);if(length==0)return b;if(b.length>length)throw new IllegalArgumentException();byte[] result=new byte[length];System.arraycopy(b,0,result,length-b.length,b.length);return result;}
    public static Map<String,Object> publicJwk(PublicKey key)throws GeneralSecurityException {
        Map<String,Object> m=new LinkedHashMap<>();
        if(key instanceof RSAPublicKey k){m.put("e",base64(unsigned(k.getPublicExponent(),0)));m.put("kty","RSA");m.put("n",base64(unsigned(k.getModulus(),0)));}
        else if(key instanceof ECPublicKey k){m.put("crv","P-256");m.put("kty","EC");m.put("x",base64(unsigned(k.getW().getAffineX(),32)));m.put("y",base64(unsigned(k.getW().getAffineY(),32)));}
        else throw new IllegalArgumentException("Unsupported key");
        m.put("kid",thumbprint(m));return m;
    }
    public static String thumbprint(Map<String,Object> jwk)throws GeneralSecurityException {
        List<String> fields=switch(String.valueOf(jwk.get("kty"))){case "RSA"->List.of("e","kty","n");case "EC"->List.of("crv","kty","x","y");default->throw new IllegalArgumentException("Unsupported JWK");};
        StringJoiner canonical=new StringJoiner(",","{","}");for(String f:fields){Object v=jwk.get(f);if(!(v instanceof String s)||!s.matches("[a-zA-Z0-9_-]+"))throw new IllegalArgumentException("Invalid JWK");canonical.add("\""+f+"\":\""+v+"\"");}return hash(canonical.toString());
    }
    public static String jwt(KeyPair key,String type,Map<String,Object> claims,boolean includeJwk,JsonCodec json)throws Exception {
        Map<String,Object> pub=publicJwk(key.getPublic());boolean rsa="RSA".equals(pub.get("kty"));Map<String,Object> header=new LinkedHashMap<>();header.put("typ",type);header.put("alg",rsa?"RS256":"ES256");header.put("kid",pub.get("kid"));if(includeJwk)header.put("jwk",pub);
        String input=base64(json.encode(header))+"."+base64(json.encode(claims));Signature signer=Signature.getInstance(rsa?"SHA256withRSA":"SHA256withECDSAinP1363Format");signer.initSign(key.getPrivate());signer.update(input.getBytes(StandardCharsets.US_ASCII));return input+"."+base64(signer.sign());
    }
    public static String assertion(KeyPair key,String client,String audience,JsonCodec json)throws Exception{long now=Instant.now().getEpochSecond();return jwt(key,"JWT",Map.of("iss",client,"sub",client,"aud",audience,"iat",now,"exp",now+60,"jti",UUID.randomUUID().toString()),false,json);}
    public static String proof(KeyPair key,String method,String uri,String token,String nonce,JsonCodec json)throws Exception{Map<String,Object> c=new LinkedHashMap<>();c.put("htm",method.toUpperCase(Locale.ROOT));c.put("htu",uri.split("[?#]",2)[0]);c.put("iat",Instant.now().getEpochSecond());c.put("jti",UUID.randomUUID().toString());if(token!=null)c.put("ath",hash(token));if(nonce!=null)c.put("nonce",nonce);return jwt(key,"dpop+jwt",c,true,json);}
}
