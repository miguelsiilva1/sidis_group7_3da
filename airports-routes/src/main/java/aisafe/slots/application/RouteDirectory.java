package aisafe.slots.application;

import aisafe.routes.domain.RouteStatus;

import java.util.Optional;

/**
 * The status of a route, wherever it is held: routes are spread over the replicas (Assignment 1),
 * and a Saga command reaches any of them.
 */
public interface RouteDirectory {
    Optional<RouteStatus> statusOf(String origin, String destination);
}
