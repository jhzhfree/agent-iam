package io.agentiam;

import java.util.UUID;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

@Configuration(proxyBeanMethods=false)
@EnableScheduling
@ConditionalOnProperty(name="lease.cleanup.enabled",havingValue="true",matchIfMissing=true)
class LeaseExpiry {
    private final Api api;
    LeaseExpiry(Api api){this.api=api;}

    @Scheduled(initialDelay=30000,fixedDelay=60000)
    void poll(){
        for(int i=0;i<50;i++)if(!next())break;
    }

    boolean next(){
        return Boolean.TRUE.equals(api.tx.execute(tx->{
            var rows=api.db.queryForList("""
                SELECT b.app_id,b.agent_id FROM binding b
                WHERE b.enabled AND b.valid_until<=statement_timestamp() AND (
                    EXISTS(SELECT FROM api_key k WHERE k.app_id=b.app_id AND k.agent_id=b.agent_id AND k.enabled)
                    OR EXISTS(SELECT FROM enrollment e WHERE e.app_id=b.app_id AND e.agent_id=b.agent_id
                              AND e.status NOT IN ('REVOKED','FAILED'))
                    OR EXISTS(SELECT FROM task_delegation d JOIN protection_scope p ON p.id=d.protection_id
                              WHERE p.app_id=b.app_id AND p.agent_id=b.agent_id AND NOT d.revoked))
                ORDER BY b.valid_until,b.app_id,b.agent_id LIMIT 1 FOR UPDATE OF b SKIP LOCKED
                """);
            if(rows.isEmpty())return false;
            var row=rows.getFirst();
            retire(api,(UUID)row.get("app_id"),(UUID)row.get("agent_id"));
            return true;
        }));
    }

    // Caller holds the expired binding lock. Keep the lease for explicit renewal.
    static void retire(Api api,UUID app,UUID agent){
        int keys=api.db.update("UPDATE api_key SET enabled=false WHERE app_id=? AND agent_id=? AND enabled",app,agent);
        int tasks=api.db.update("""
            UPDATE task_delegation d SET revoked=true FROM protection_scope p
            WHERE d.protection_id=p.id AND p.app_id=? AND p.agent_id=? AND NOT d.revoked
            """,app,agent);
        var devices=api.db.queryForList("""
            UPDATE enrollment SET status='REVOKED' WHERE app_id=? AND agent_id=?
              AND status NOT IN ('REVOKED','FAILED') RETURNING id,kc_id
            """,app,agent);
        if(keys==0&&tasks==0&&devices.isEmpty())return;
        UUID batch=UUID.randomUUID();
        if(api.db.update("""
            INSERT INTO binding_decision(batch,app_id,agent_id,fingerprint,reviewer,ticket,action)
            SELECT ?,app_id,agent_id,fingerprint,'system:lease','LEASE-EXPIRED','REVOKE'
            FROM certification_queue WHERE app_id=? AND agent_id=? AND enabled AND valid_until<=clock_timestamp()
            """,batch,app,agent)!=1)throw Api.denied();
        for(var device:devices)if(device.get("kc_id")!=null){
            api.db.update("""
                INSERT INTO certification_sync(batch,agent_id,app_id,enrollment_id,client) VALUES(?,?,?,?,?)
                """,batch,agent,app,device.get("id"),device.get("kc_id"));
        }
        api.audit("LEASE_RETIRED","system:lease",app+":"+agent+":"+batch+":"+keys+":"+devices.size()+":"+tasks);
    }
}
