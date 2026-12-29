package io.agentiam;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EacInboxTest {
    final ObjectMapper json=new ObjectMapper();
    @Test void disabledAndUnavailableAreDistinct() {
        assertEquals(false,EacInbox.read(json,null,null).get("configured"));
        for(String endpoint:new String[]{"http://example.com/internal/iam/inbox","https://example.com/other","https://example.com/internal/iam/inbox?tenant=x"}) {
            var result=EacInbox.read(json,endpoint,"/missing");
            assertEquals(Map.of("configured",true,"available",false),result);
        }
    }
    @Test void acceptOnlyConsistentCounters() throws Exception {
        assertEquals(Map.of("pending",3L,"urgent",1L),EacInbox.parse(json,"{\"pending\":3,\"urgent\":1}".getBytes()));
        for(String body:new String[]{"{}","{\"pending\":0,\"urgent\":1}","{\"pending\":-1,\"urgent\":0}",
            "{\"pending\":1,\"urgent\":0,\"details\":[]}", "{\"pending\":1.5,\"urgent\":0}"})
            assertTrue(EacInbox.parse(json,body.getBytes()).isEmpty());
    }
}
