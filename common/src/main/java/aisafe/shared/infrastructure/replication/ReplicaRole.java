package aisafe.shared.infrastructure.replication;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * What a replica is for ({@code aisafe.replica.role}).
 *
 * <ul>
 *   <li><b>{@code member}</b> (the default): one of the ring ({@link ReplicaRing}). It holds its part of the
 *   records, takes commands and answers everything.</li>
 *   <li><b>{@code query}</b> (Assignment 3): only the read side of the CQRS, so that it can be added and
 *   removed at any moment, by the HorizontalPodAutoscaler. It keeps a read model from the events, as every
 *   replica, and a copy of the catalogs; it is not in the ring, so no record is ever only on it, takes no
 *   commands and refuses writes. Its {@code PEERS} are the members, asked for what it does not have.</li>
 * </ul>
 */
@Component("replicaRole")
public class ReplicaRole {

    private final boolean query;

    public ReplicaRole(@Value("${aisafe.replica.role:member}") String role) {
        this.query = switch (role.trim()) {
            case "query" -> true;
            case "member", "" -> false;
            default -> throw new IllegalStateException("aisafe.replica.role is member or query, not " + role);
        };
    }

    public boolean isQuery() {
        return query;
    }
}
