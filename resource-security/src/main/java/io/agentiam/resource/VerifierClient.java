package io.agentiam.resource;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Java 8 compatible central verifier adapter. The host supplies its existing JSON mapper. */
public final class VerifierClient {
    public interface JsonCodec {
        String encode(Map<String, Object> value) throws IOException;
        Map<String, Object> decode(String value) throws IOException;
    }
    public static final class Principal {
        public final String agentId, localSubject, authMethod, credentialId;
        public final Set<String> scopes;
        private Principal(Map<String, Object> m) throws IOException {
            if (!Boolean.TRUE.equals(m.get("active"))) throw new IOException("Identity denied");
            agentId = required(m, "agent_id"); localSubject = required(m, "local_subject");
            authMethod = required(m, "auth_method"); credentialId = required(m, "credential_id");
            Object value = m.get("scopes"); if (!(value instanceof Collection)) throw new IOException("Invalid scopes");
            Set<String> s = new HashSet<>(); for (Object x : (Collection<?>) value) { if (!(x instanceof String)) throw new IOException("Invalid scope"); s.add((String)x); }
            scopes = Collections.unmodifiableSet(s);
        }
        public boolean allows(String scope) { return scopes.contains(scope); }
        public void requireDpop() throws IOException { if (!"DPOP".equals(authMethod)) throw new IOException("DPoP required"); }
        private static String required(Map<String,Object> m,String k)throws IOException{Object v=m.get(k);if(!(v instanceof String)||((String)v).isEmpty())throw new IOException("Invalid verifier response");return (String)v;}
    }
    private final URL endpoint;
    private final String appId, appSecret, resource;
    private final JsonCodec codec;
    public VerifierClient(String base, String appId, String appSecret, String resource, JsonCodec codec, boolean devHttp) throws MalformedURLException {
        endpoint = new URL(base.replaceAll("/$", "") + "/api/v1/verify");
        URL r = new URL(resource); check(endpoint,devHttp); check(r,devHttp);
        if (r.getQuery()!=null||r.getRef()!=null||r.getUserInfo()!=null)throw new IllegalArgumentException("Invalid resource");
        this.appId=UUID.fromString(appId).toString(); if(appSecret==null||appSecret.length()<32)throw new IllegalArgumentException("App secret required");
        this.appSecret=appSecret;this.resource=resource;this.codec=Objects.requireNonNull(codec);
    }
    private static void check(URL u,boolean dev){if(u.getUserInfo()!=null||u.getRef()!=null||u.getQuery()!=null||(!"https".equals(u.getProtocol())&&!(dev&&"http".equals(u.getProtocol())&&Arrays.asList("localhost","127.0.0.1").contains(u.getHost()))))throw new IllegalArgumentException("HTTPS required");}
    /** Call only for the configured, matched endpoint. Do not supply untrusted forwarded headers. */
    public Principal verify(String authorization, String proof, String method, String actualExternalUri) throws IOException {
        if(!resource.equals(actualExternalUri)||authorization==null||authorization.length()>16384)throw new IOException("Request denied");
        String[] a=authorization.split(" ",-1);if(a.length!=2||a[1].isEmpty())throw new IOException("Invalid credential");
        if(!("Bearer".equals(a[0])&&a[1].startsWith("agk_")||"DPoP".equals(a[0])&&proof!=null&&!proof.isEmpty()&&proof.length()<=16384))throw new IOException("Invalid authentication scheme");
        Map<String,Object> body=new LinkedHashMap<>();body.put("scheme",a[0]);body.put("token",a[1]);body.put("proof",proof==null?"":proof);body.put("method",method);body.put("uri",actualExternalUri);
        HttpURLConnection c=(HttpURLConnection)endpoint.openConnection();c.setInstanceFollowRedirects(false);c.setConnectTimeout(5000);c.setReadTimeout(5000);c.setRequestMethod("POST");c.setDoOutput(true);c.setRequestProperty("Content-Type","application/json");c.setRequestProperty("X-App-Id",appId);c.setRequestProperty("X-App-Secret",appSecret);
        try {byte[] encoded=codec.encode(body).getBytes(StandardCharsets.UTF_8);c.setFixedLengthStreamingMode(encoded.length);try(OutputStream os=c.getOutputStream()){os.write(encoded);}if(c.getResponseCode()!=200)throw new IOException("Identity denied");try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){byte[] buf=new byte[4096];int n;while((n=in.read(buf))!=-1){if(out.size()+n>65536)throw new IOException("Verifier response too large");out.write(buf,0,n);}return new Principal(codec.decode(new String(out.toByteArray(),StandardCharsets.UTF_8)));}}finally{c.disconnect();}
    }
}
