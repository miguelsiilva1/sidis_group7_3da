package aisafe.shared.infrastructure.messaging;

import aisafe.shared.infrastructure.replication.ReplicaRole;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class MessagingConfigTest {

    private final MessagingConfig config = new MessagingConfig("airports-routes");

    /** Its arguments cannot change: RabbitMQ refuses to declare an existing queue with others. */
    @Test
    void ensureTheQueueOfAMemberNeverExpires() {
        Queue queue = config.readModelQueue("airports-routes-0", new ReplicaRole("member"));
        assertEquals("airports-routes.read-model.airports-routes-0", queue.getName());
        assertFalse(queue.getArguments().containsKey("x-expires"));
    }

    @Test
    void ensureTheQueueOfAQueryReplicaGoesSomeTimeAfterIt() {
        assertEquals(MessagingConfig.QUERY_REPLICA_QUEUE_EXPIRES_MS,
                config.readModelQueue("airports-routes-read-0", new ReplicaRole("query")).getArguments().get("x-expires"));
    }
}
