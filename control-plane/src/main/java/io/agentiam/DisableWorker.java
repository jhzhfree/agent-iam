package io.agentiam;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods=false)
@EnableScheduling
@ConditionalOnProperty(name="directory.retry.enabled",havingValue="true",matchIfMissing=true)
class DisableWorker {
    private final Directory directory;

    DisableWorker(Directory directory){
        this.directory=directory;
    }

    @Scheduled(fixedDelay=15000,initialDelay=15000)
    void poll(){
        for(int i=0;i<10;i++){
            if(!directory.retryDue())break;
        }
    }
}
