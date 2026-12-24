# Duplicated messages to the SFO Saga consumers, 2026-12-24 10:44:59 WET

Aircraft CS-TKA, day 2049-02-20.

| Saga | HTTP | Flight | Correlation id |
|---|---|---|---|
| A (10:00) | 201 | 2 | 9caa9312-f70b-44aa-b277-6289cbd772d1 |
| B (11:20) | 409 | None | 24ff8a3f-7108-4265-aa18-3e48231d6ac2 |

6 commands captured. Each is published twice more as flight-ops, and the state is
read after each one: the aircraft's events, the departure slots, the flights' v3 status.

| Command | To | Flight | Copy status | Answer (both times) | State changed |
|---|---|---|---|---|---|
| slot.reserve | airports-routes | 2 |  | `{"status":200,"body":{"outcome":"RESERVED","flightOperationId":"2","airport":"OPO","hour":"2049-02-20T10:00:00Z","slotNumber":1,"reason":null,"detail"` | no |
| flightcopy.record | aircraft-maintenance | 2 | SCHEDULED | `{"status":200,"body":{"id":"2","departureDateTime":"2049-02-20T10:00:00Z","arrivalDateTime":"2049-02-20T11:00:00Z","status":"SCHEDULED","originIataCod` | no |
| flightcopy.record | airports-routes | 2 | SCHEDULED | `{"status":200,"body":{"id":"2","departureDateTime":"2049-02-20T10:00:00Z","arrivalDateTime":"2049-02-20T11:00:00Z","status":"SCHEDULED","originIataCod` | no |
| slot.reserve | airports-routes | 3 |  | `{"status":200,"body":{"outcome":"REJECTED","flightOperationId":"3","airport":null,"hour":null,"slotNumber":null,"reason":"ALREADY_RELEASED","detail":"` | no |
| flightcopy.record | aircraft-maintenance | 3 | SCHEDULED | `{"status":409,"body":null,"error":"Aircraft CS-TKA is not available for this flight: Less than 37 minutes from flight 2 of the same aircraft (2049-02-` | no |
| slot.release | airports-routes | 3 |  | `{"status":200,"body":{"outcome":"RELEASED","flightOperationId":"3","airport":null,"hour":null,"slotNumber":null,"reason":null,"detail":"No slot held"}` | no |

| State | Before the duplicates | After all of them |
|---|---|---|
| events | `6` | `6` |
| last_version | `6` | `6` |
| last_type | `"AircraftReservationRefused"` | `"AircraftReservationRefused"` |
| slots | `{"total": 1, "held": {"2": 1}}` | `{"total": 1, "held": {"2": 1}}` |
| flights | `{"2": "CONFIRMED", "3": "ABORTED"}` | `{"2": "CONFIRMED", "3": "ABORTED"}` |

Result: no duplicate changed the state.
