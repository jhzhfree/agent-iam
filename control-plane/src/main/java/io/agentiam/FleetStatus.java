package io.agentiam;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/applications/{app}/coverage/fleet")
public class FleetStatus {
    private final Api api;
    private final String directory;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> STATES=Set.of("READY","WAITING","UNKNOWN","STALE","UNREACHABLE");

    FleetStatus(Api api,@Value("${IAM_FLEET_DIR:}") String directory){
        this.api=api;
        this.directory=directory;
    }

    record Node(String name,String actual,Long ack,String status){}
    record Snapshot(UUID app,UUID agent,String scope,long sampled,Boolean pending,List<Node> nodes){}

    @GetMapping
    Object status(@PathVariable UUID app,@RequestParam UUID agent,@RequestParam String scope){
        if(!GatewayAccess.ROUTE.matcher(scope).matches())throw Api.bad();
        var current=api.one("""
            SELECT revision,expected_hash,finding FROM route_coverage
            WHERE app_id=? AND agent_id=? AND scope=? AND required
            """,app,agent,scope);
        if(directory.isBlank())return Map.of("state","DISABLED");
        var file=Path.of(directory,app+"_"+agent+"_"+scope.replace(':','-')+".json");
        try(var input=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)){
            byte[] payload=input.readNBytes(65537);
            if(payload.length>65536)throw new IOException();
            var data=JSON.readValue(payload,Snapshot.class);
            if(data==null||!app.equals(data.app())||!agent.equals(data.agent())||!scope.equals(data.scope())
                ||data.pending()==null||data.nodes()==null||data.nodes().isEmpty()||data.nodes().size()>128)throw new IOException();
            var names=new HashSet<String>();
            long now=Instant.now().getEpochSecond();
            boolean fresh=data.sampled()>=now-20 && data.sampled()<=now+2;
            int matched=0;
            for(var node:data.nodes()){
                if(node==null||node.name()==null||!node.name().matches("[a-zA-Z0-9_-]{1,64}")||
                    !names.add(node.name())||node.status()==null||!STATES.contains(node.status())||
                    (node.actual()!=null&&!node.actual().matches("[a-f0-9]{64}")))throw new IOException();
                if("READY".equals(node.status())){
                    if(node.actual()==null||node.ack()==null||node.ack()<data.sampled()-8||node.ack()>now+8)
                        throw new IOException();
                    if(fresh&&node.actual().equals(current.get("expected_hash")))matched++;
                }
            }
            return Map.of("state",fresh?"CURRENT":"EXPIRED","snapshot",data,"matched",matched,"ttl",Math.max(0,data.sampled()+21-now),"baseline",current);
        }catch(NoSuchFileException e){
            return Map.of("state","MISSING");
        }catch(IOException e){
            return Map.of("state","INVALID");
        }
    }
}
