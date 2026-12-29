package io.agentiam;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

/** Single operator-configured deployment. No request parameters or user credentials. */
final class EacInbox {
    private static final HttpClient CLIENT = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER).build();

    static Map<String,Object> read(ObjectMapper json, String endpoint, String file) {
        if (endpoint == null && file == null) return Map.of("configured",false,"available",false);
        try {
            URI uri=URI.create(endpoint);
            Path path=Path.of(file);
            if (!"https".equals(uri.getScheme()) || uri.getHost()==null ||
                uri.getUserInfo()!=null || uri.getQuery()!=null || uri.getFragment()!=null ||
                !"/internal/iam/inbox".equals(uri.getRawPath()) || !path.isAbsolute() ||
                !Files.isRegularFile(path) || Files.size(path)>8192) throw new IllegalArgumentException();
            String key=Files.readString(path).strip();
            if (!key.matches("[A-Za-z0-9_-]{32,256}")) throw new IllegalArgumentException();
            var request=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(4))
                .header("Authorization","Bearer "+key).GET().build();
            var response=CLIENT.send(request,HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode()==200) {
                var counts=parse(json,response.body());
                if (!counts.isEmpty()) return Map.of("configured",true,"available",true,"counts",counts);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception ignored) {
            // Do not forward response bodies, credentials or configuration errors.
        }
        return Map.of("configured",true,"available",false);
    }

    static Map<String,Long> parse(ObjectMapper json,byte[] body) throws java.io.IOException {
        if (body.length>4096) return Map.of();
        var data=json.readTree(body);
        if (data==null || !data.isObject() || data.size()!=2) return Map.of();
        for(String key: new String[]{"pending","urgent"}) {
            var value=data.path(key);
            if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue()<0) return Map.of();
        }
        long pending=data.get("pending").longValue(),urgent=data.get("urgent").longValue();
        return urgent<=pending ? Map.of("pending",pending,"urgent",urgent) : Map.of();
    }
}
