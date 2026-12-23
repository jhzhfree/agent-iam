package io.agentiam;

import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GatewayAccessTest {
    @Test void routeAndCredentialMustMatch() {
        for (var kind : Set.of("llm","mcp","agent")) {
            String name="proxy:"+kind+":research";
            var grant=Set.of(name);
            assertTrue(GatewayAccess.permits(name,grant,"DPOP",true));
            assertTrue(GatewayAccess.permits(name,grant,"API_KEY",false));
            assertFalse(GatewayAccess.permits(name,grant,"API_KEY",true));
            assertFalse(GatewayAccess.permits(name,Set.of("proxy:"+kind+":*"),"DPOP",false));
            assertFalse(GatewayAccess.permits(name+"-other",grant,"DPOP",false));
            assertFalse(GatewayAccess.permits(name,grant,"UNKNOWN",false));
        }
    }
}
