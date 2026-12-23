# API v2 → v3 Deprecation Plan (Flight Operations, Variant A3)

## Summary

Version 3 of the Flight Operations API (`/api/v3/flights`) introduces the breaking change assigned
to **Group 7 (`A = 7 mod 4 = 3`)**: the `status` field changes from a plain string to a structured
object containing a renamed status code, a reason and a change timestamp.

Version 2 (`/api/flights` and alias `/api/v2/flights`) remains available during the deprecation
period, carrying standard deprecation headers on every response:

```http
Deprecation: @1797984000
Sunset: Wed, 30 Jun 2027 23:59:59 GMT
Link: </api/v3/flights>; rel="successor-version"
```

## Breaking Change (A3)

| Field | v2 (`/api/flights`, `/api/v2/flights`) | v3 (`/api/v3/flights`) |
|---|---|---|
| `status` | String enum (e.g. `"SCHEDULED"`) | Object `{ "code", "reason", "changedAt" }` |

### Status Code Mapping

| v2 Code | v3 `status.code` | `status.reason` |
|---|---|---|
| `PENDING` | `AWAITING_CONFIRMATION` | Saga in progress awaiting route and aircraft reservations |
| `SCHEDULED` | `CONFIRMED` | All Saga reservations confirmed |
| `DELAYED` | `RESCHEDULED` | Flight departure or arrival rescheduled |
| `IN_FLIGHT` | `AIRBORNE` | Flight currently airborne |
| `COMPLETED` | `LANDED` | Flight completed |
| `CANCELED` | `ABORTED` | Flight operation canceled or Saga compensated |

## Deprecation Timeline

| Milestone | Date | Action |
|---|---|---|
| v3 Release & v2 Deprecated | 2026-12-23 | `/api/v3/flights` goes live; `/api/flights` and `/api/v2/flights` emit `Deprecation`, `Sunset` and `Link` headers |
| Client Migration Window | 2027-01 – 2027-05 | Consumers migrate to `/api/v3/flights`; usage tracked via Envoy/Prometheus metrics |
| Final Warning | 2027-06-01 | Stakeholders notified 30 days prior to removal |
| v2 Sunset | 2027-06-30 | `/api/flights` and `/api/v2/flights` removed (`410 Gone`) |

## Migration Checklist for Consumers

1. Switch request base path from `/api/flights` (or `/api/v2/flights`) to `/api/v3/flights`.
2. Replace `response.status` string comparisons with `response.status.code` using the mapping table above.
3. Optionally display `response.status.reason` and `response.status.changedAt` (ISO-8601 UTC offset).
