package io.agentiam;

import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.util.Map;
import javax.net.ssl.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Dedicated client identity and trust root. Never forward the admin token. */
final class HoldReporter {
    private final HttpClient client;
    private final URI endpoint;

    HoldReporter() throws Exception {
        endpoint=URI.create(System.getenv("IAM_HOLD_URL"));
        if (!"https".equals(endpoint.getScheme()) || endpoint.getHost()==null ||
            endpoint.getUserInfo()!=null || endpoint.getQuery()!=null || endpoint.getFragment()!=null ||
            !"/api/v1/security/iam/revocation".equals(endpoint.getPath())) throw new IllegalArgumentException();
        char[] pass=System.getenv("IAM_HOLD_PASSWORD").toCharArray();
        KeyStore keys=KeyStore.getInstance("PKCS12");
        try(var in=Files.newInputStream(Path.of(System.getenv("IAM_HOLD_P12")))) {
            keys.load(in,pass);
        }
        var km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        km.init(keys,pass);
        KeyStore roots=KeyStore.getInstance("PKCS12");
        roots.load(null,null);
        try(var in=Files.newInputStream(Path.of(System.getenv("IAM_HOLD_CA")))) {
            roots.setCertificateEntry("gateway",CertificateFactory.getInstance("X.509").generateCertificate(in));
        }
        var tm=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tm.init(roots);
        var tls=SSLContext.getInstance("TLSv1.3");
        tls.init(km.getKeyManagers(),tm.getTrustManagers(),null);
        client=HttpClient.newBuilder().sslContext(tls).connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    // Aggregate counters only. Do not forward gateway error bodies or arbitrary JSON.
    static Map<String,Long> overview(Api api) {
        return counters(api,"overview","total critical holds llm mcp agent api sent retry failed");
    }

    static Map<String,Long> inbox(Api api) {
        var counts=counters(api,"inbox","pending urgent");
        return !counts.isEmpty() && counts.get("urgent")<=counts.get("pending") ? counts : Map.of();
    }

    private static Map<String,Long> counters(Api api,String resource,String fields) {
        if(System.getenv("IAM_HOLD_URL")==null) return Map.of();
        try {
            var reporter=new HoldReporter();
            try(var client=reporter.client) {
                var request=HttpRequest.newBuilder(reporter.endpoint.resolve("/api/v1/security/iam/"+resource))
                    .timeout(Duration.ofSeconds(4)).GET().build();
                var reply=client.send(request,HttpResponse.BodyHandlers.ofByteArray());
                if(reply.statusCode()!=200 || reply.body().length>4096) return Map.of();
                var json=api.json.readTree(reply.body());
                var counts=new java.util.LinkedHashMap<String,Long>();
                for(String field:fields.split(" ")) {
                    var value=json.path(field);
                    if(!value.isIntegralNumber()||!value.canConvertToLong()||value.longValue()<0) return Map.of();
                    counts.put(field,value.longValue());
                }
                return counts;
            }
        } catch(InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch(Exception ignored) {
            // The IAM queue and protection inventory must remain usable.
        }
        return Map.of();
    }

    static void send(Api api,String reference,String status) {
        try {
            var reporter=new HoldReporter();
            try(var client=reporter.client) {
                var body=api.json.writeValueAsBytes(Map.of("reference",reference,"status",status));
                var req=HttpRequest.newBuilder(reporter.endpoint).timeout(Duration.ofSeconds(4))
                    .header("Content-Type","application/json").header("X-Security-Request","1")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
                int code=client.send(req,HttpResponse.BodyHandlers.discarding()).statusCode();
                if(code==204) return;
                if(code==404||code==409) throw new ResponseStatusException(HttpStatus.CONFLICT,"HOLD_UNAVAILABLE");
            }
        } catch(ResponseStatusException ex) {
            throw ex;
        } catch(InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch(Exception ignored) {
            // Keep sensitive client configuration out of errors.
        }
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"GATEWAY_UNAVAILABLE");
    }
}
