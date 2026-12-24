# Duplicated messages to the SFO Saga consumers, 2026-12-24 10:36:18 WET

Aircraft CS-TKA, day 2050-09-01.

| Saga | HTTP | Flight | Correlation id |
|---|---|---|---|
| A (10:00) | 201 | 41 | db9e8e45-1630-4932-90f2-e14a477c6798 |
| B (11:20) | 409 | None | 84f7177f-84fb-42b0-9880-78ee46d783d2 |

6 commands captured. Each is published twice more as flight-ops, and the state is
read after each one: the aircraft's events, the departure slots, the flights' v3 status.

| Command | To | Flight | Copy status | Answer (both times) | State changed |
|---|---|---|---|---|---|
| slot.reserve | airports-routes | 41 |  | `{"status":200,"body":{"outcome":"RESERVED","flightOperationId":"41","airport":"OPO","hour":"2050-09-01T10:00:00Z","slotNumber":1,"reason":null,"detail` | no |
| flightcopy.record | aircraft-maintenance | 41 | SCHEDULED | `{"status":200,"body":{"id":"41","departureDateTime":"2050-09-01T10:00:00Z","arrivalDateTime":"2050-09-01T11:00:00Z","status":"SCHEDULED","originIataCo` | no |
| flightcopy.record | airports-routes | 41 | SCHEDULED | `{"status":200,"body":{"id":"41","departureDateTime":"2050-09-01T10:00:00Z","arrivalDateTime":"2050-09-01T11:00:00Z","status":"SCHEDULED","originIataCo` | no |
| slot.reserve | airports-routes | 13 |  | `{"status":200,"body":{"outcome":"RESERVED","flightOperationId":"13","airport":"OPO","hour":"2050-09-01T11:00:00Z","slotNumber":1,"reason":null,"detail` | slots now `{"total": 5, "held": {"41": 1, "13": 1}}` |
| flightcopy.record | aircraft-maintenance | 13 | SCHEDULED | `{"status":409,"body":null,"error":"Aircraft CS-TKA is not available for this flight: Less than 37 minutes from flight 41 of the same aircraft (2050-09` | no |
| slot.release | airports-routes | 13 |  | `{"status":200,"body":{"outcome":"RELEASED","flightOperationId":"13","airport":null,"hour":null,"slotNumber":null,"reason":null,"detail":"No slot held"` | slots now `{"total": 4, "held": {"41": 1}}` |

| State | Before the duplicates | After all of them |
|---|---|---|
| events | `11` | `11` |
| last_version | `11` | `11` |
| last_type | `"AircraftReservationRefused"` | `"AircraftReservationRefused"` |
| slots | `{"total": 4, "held": {"41": 1}}` | `{"total": 4, "held": {"41": 1}}` |
| flights | `{"41": "CONFIRMED", "13": "ABORTED"}` | `{"41": "CONFIRMED", "13": "ABORTED"}` |

Result: a duplicate CHANGED slots (see the step above).
