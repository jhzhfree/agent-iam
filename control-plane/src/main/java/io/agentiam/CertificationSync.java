package io.agentiam;

import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods=false)
@EnableScheduling
@ConditionalOnProperty(name="certification.retry.enabled",havingValue="true",matchIfMissing=true)
class CertificationSync {
    private final Certification certification;
    CertificationSync(Certification certification){this.certification=certification;}

    @Scheduled(fixedDelay=15000,initialDelay=15000)
    void poll(){
        for(int i=0;i<10;i++){
            if(!certification.attempt(null))break;
        }
    }
}
