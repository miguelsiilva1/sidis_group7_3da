package aisafe.shared.infrastructure.replication;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReplicaRoleTest {

    @Test
    void ensureTheRoleIsMemberUnlessItSaysQuery() {
        assertFalse(new ReplicaRole("member").isQuery());
        assertFalse(new ReplicaRole("").isQuery());
        assertTrue(new ReplicaRole("query").isQuery());
        assertThrows(IllegalStateException.class, () -> new ReplicaRole("reader"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"POST", "PUT", "PATCH", "DELETE"})
    void ensureAQueryReplicaRefusesWrites(String method) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        new QueryReplicaFilter().doFilter(new MockHttpServletRequest(method, "/api/routes"), response, chain);
        assertEquals(405, response.getStatus());
        assertNull(chain.getRequest());
    }

    @Test
    void ensureAQueryReplicaAnswersReads() throws Exception {
        MockFilterChain chain = new MockFilterChain();
        new QueryReplicaFilter().doFilter(new MockHttpServletRequest("GET", "/api/routes"), new MockHttpServletResponse(), chain);
        assertNotNull(chain.getRequest());
    }
}
