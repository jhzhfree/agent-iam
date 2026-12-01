package io.agentiam.resource;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
public class VerifierClientTest {
 public static void main(String[] args)throws Exception {
  AtomicInteger status=new AtomicInteger(200); AtomicInteger requests=new AtomicInteger();
  HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
  server.createContext("/api/v1/verify",e->{requests.incrementAndGet();if(!"secret-secret-secret-secret-secret-secret".equals(e.getRequestHeaders().getFirst("X-App-Secret")))throw new AssertionError("missing app auth");e.getRequestBody().readAllBytes();byte[] b="fixture".getBytes(StandardCharsets.UTF_8);e.sendResponseHeaders(status.get(),b.length);try(OutputStream o=e.getResponseBody()){o.write(b);}});server.start();
  try{String resource="http://localhost:8090/mcp";VerifierClient c=new VerifierClient("http://127.0.0.1:"+server.getAddress().getPort(),"12345678-1234-1234-1234-123456789012","secret-secret-secret-secret-secret-secret",resource,new VerifierClient.JsonCodec(){public String encode(Map<String,Object> m){if(!m.get("uri").equals(resource))throw new AssertionError();return "fixture";}public Map<String,Object> decode(String s){return Map.of("active",true,"agent_id","a","local_subject","ops","auth_method","API_KEY","credential_id","k","scopes",List.of("asset:read"));}},true);
   var p=c.verify("Bearer agk_test",null,"POST",resource);if(!p.allows("asset:read")||p.allows("asset:write")||!p.localSubject.equals("ops"))throw new AssertionError();
   try{p.requireDpop();throw new AssertionError();}catch(IOException expected){}
   try{c.verify("Bearer ey.fake.jwt",null,"POST",resource);throw new AssertionError();}catch(IOException expected){}
   try{c.verify("Bearer agk_test",null,"POST",resource+"/wrong");throw new AssertionError();}catch(IOException expected){}
   if(requests.get()!=1)throw new AssertionError("unexpected network request");status.set(401);
   try{c.verify("Bearer agk_test",null,"POST",resource);throw new AssertionError();}catch(IOException expected){}
   System.out.println("PASS: Java 8 adapter: identity, scope, DPoP requirement, scheme/URI rejection, fail closed (mock verifier)");
  }finally{server.stop(0);}
 }
}
