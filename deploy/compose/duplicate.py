#!/usr/bin/env python3
"""A duplicated message to a consumer of the SFO Saga changes nothing (WP1 d), against deploy/compose/up.sh.

  deploy/compose/duplicate.py

It needs the pika library (pip install pika). While it runs, a queue of its own listens to the
commands sent to aircraft-maintenance and airports-routes, so it holds a copy of each one. Two Sagas
are sent for one aircraft on a day of their own:
  - A, which is confirmed: T2 reserves the slot, T3 reserves the aircraft, C5 records the copy;
  - B, 20 minutes after A lands, which T3 refuses (37 min turnaround): T2 is compensated (the slot released).

Each command those Sagas sent is then published twice more, exactly as flight-ops sent it (the same
body and headers, as the RabbitMQ user flight-ops, over mutual TLS), and the answers are compared with
the state before: the aircraft's event stream, the departure slots and the two flights.

Everything goes to target/experiments/duplicate-<time>/: summary.md and messages.json (the commands).
"""
import base64
import datetime as dt
import json
import pathlib
import random
import ssl
import subprocess
import sys
import time
import urllib.request

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
sys.dont_write_bytecode = True
import experiment as ex  # noqa: E402

import pika  # noqa: E402

TAP = "demo.duplicate-tap"
RABBIT_API = "https://localhost:10446/api"
VHOST = "%2F"
AIRCRAFT = "CS-TKA"
TARGETS = ["aircraft-maintenance", "airports-routes"]


def rabbit(method, path, password, body=None):
    auth = base64.b64encode(f"admin:{password}".encode()).decode()
    request = urllib.request.Request(RABBIT_API + path, method=method,
                                     data=None if body is None else json.dumps(body).encode(),
                                     headers={"Authorization": "Basic " + auth, "Content-Type": "application/json"})
    with urllib.request.urlopen(request, context=ex.TLS, timeout=15) as response:
        text = response.read().decode()
        return json.loads(text) if text else None


def slots(flights):
    """The rows of the departure-slot store: how many, and those of the given flights."""
    ids = ",".join(f"'{f}'" for f in flights)
    out = subprocess.run(["docker", "compose", "-p", ex.PROJECT, "exec", "-T", "postgres-airports-routes",
                          "psql", "-U", "airports-routes", "-d", "departure_slots", "-tA", "-F", " ", "-c",
                          "SELECT count(*), '' FROM departure_slot UNION ALL "
                          f"SELECT slot_number, flight_operation_id FROM departure_slot WHERE flight_operation_id IN ({ids})"],
                         capture_output=True, text=True, check=True).stdout.split("\n")
    rows = [line.split(" ") for line in out if line.strip()]
    return {"total": int(rows[0][0]), "held": {r[1]: int(r[0]) for r in rows[1:]}}


def state(tokens, flights):
    _, events, _, _ = ex.http("GET", f"{ex.AIRCRAFT_VIP}/api/v3/aircraft/{AIRCRAFT}/events", tokens.get("auditor"))
    _, body, _, _ = ex.http("GET", f"{ex.ENTRY}/api/v3/flights?aircraftId={AIRCRAFT}", tokens.get("planner"))
    status = {str(f["id"]): f["status"]["code"] for f in (body or {}).get("_embedded", {}).get("flightV3ResponseList", [])
              if str(f["id"]) in flights}
    return {"events": len(events), "last_version": events[-1]["version"] if events else 0,
            "last_type": events[-1]["type"] if events else None, "slots": slots(flights), "flights": status}


def schedule(tokens, day, start):
    end = (dt.datetime.combine(day, start) + dt.timedelta(hours=1)).time()
    status, body, headers, _ = ex.http("POST", f"{ex.ENTRY}/api/v3/flights", tokens.get("planner"), {
        "aircraftId": AIRCRAFT, "originIataCode": "OPO", "destinationIataCode": "LIS",
        "departureDateTime": f"{day}T{start:%H:%M}:00Z", "arrivalDateTime": f"{day}T{end:%H:%M}:00Z"})
    return status, body, headers.get("X-Correlation-Id", "")


class Publisher:
    """flight-ops on the broker: its user, its certificate, an answer for each command."""

    def __init__(self, password):
        context = ssl.create_default_context(cafile=str(ex.PKI / "ca.crt"))
        context.load_cert_chain(ex.PKI / "flight-ops.crt", ex.PKI / "flight-ops.key")
        self.connection = pika.BlockingConnection(pika.ConnectionParameters(
            host="localhost", port=5671, credentials=pika.PlainCredentials("flight-ops", password),
            ssl_options=pika.SSLOptions(context, server_hostname="localhost")))
        self.channel = self.connection.channel()
        self.answer = None
        self.channel.basic_consume("amq.rabbitmq.reply-to", self.on_answer, auto_ack=True)

    def on_answer(self, channel, method, properties, body):
        self.answer = json.loads(body)

    def send(self, message):
        """The captured command again, only with our own address for the answer."""
        captured = message["properties"]
        self.answer = None
        self.channel.basic_publish(
            exchange="aisafe.commands", routing_key=message["routing_key"],
            body=base64.b64decode(message["payload"]),
            properties=pika.BasicProperties(
                content_type=captured.get("content_type"), headers=captured.get("headers"),
                correlation_id=captured.get("correlation_id"), user_id="flight-ops",
                expiration="5000", reply_to="amq.rabbitmq.reply-to"))
        deadline = time.time() + 6
        while self.answer is None and time.time() < deadline:
            self.connection.process_data_events(time_limit=0.2)
        return self.answer


def label(message):
    headers = message["properties"].get("headers", {})
    body = json.loads(base64.b64decode(message["payload"]))
    flight = body.get("flightOperationId") or body.get("id")
    status = body.get("status")
    return headers.get("x-command-type"), message["routing_key"], str(flight), status


def main():
    secrets = ex.secrets()
    admin = secrets["RABBITMQ_ADMIN_PASSWORD"]
    tokens = ex.Tokens(secrets["AISAFE_USERS_PASSWORD"])
    out = ex.ROOT / "target" / "experiments" / f"duplicate-{time.strftime('%Y%m%dT%H%M%S')}"
    out.mkdir(parents=True)
    day = dt.date(2031, 1, 1) + dt.timedelta(days=random.randrange(0, 15000))

    rabbit("PUT", f"/queues/{VHOST}/{TAP}", admin, {"durable": True, "auto_delete": False,
                                                       "arguments": {"x-expires": 600000}})
    try:
        for target in TARGETS:
            rabbit("POST", f"/bindings/{VHOST}/e/aisafe.commands/q/{TAP}", admin, {"routing_key": target})
        a = schedule(tokens, day, dt.time(10, 0))
        b = schedule(tokens, day, dt.time(11, 20))
        # A command expires 5 s after it was sent, in this queue too: taken at once
        taken = rabbit("POST", f"/queues/{VHOST}/{TAP}/get", admin,
                       {"count": 100, "ackmode": "ack_requeue_false", "encoding": "base64", "truncate": 1_000_000})
    finally:
        rabbit("DELETE", f"/queues/{VHOST}/{TAP}", admin)

    def body(message):
        return json.loads(base64.b64decode(message["payload"]))

    wanted = {("flightcopy.record", "aircraft-maintenance"), ("slot.reserve", "airports-routes"),
              ("slot.release", "airports-routes"), ("flightcopy.record", "airports-routes")}
    ours = [m for m in taken if label(m)[:2] in wanted]
    # The day is the run's own, so a command for it is one of these two Sagas (B answered 409 without its id)
    flights = sorted({label(m)[2] for m in ours
                      if str(body(m).get("departure") or body(m).get("departureDateTime") or "").startswith(str(day))}, key=int)
    commands = [m for m in ours if label(m)[2] in flights]
    (out / "messages.json").write_text(json.dumps(commands, indent=2))

    time.sleep(2)
    publisher = Publisher(secrets["RABBITMQ_FLIGHT_OPS_PASSWORD"])
    first = state(tokens, flights)
    steps, before = [], first
    for message in commands:
        answers = [publisher.send(message) for _ in (1, 2)]
        time.sleep(1)
        after = state(tokens, flights)
        steps.append((label(message), answers, [k for k in before if before[k] != after[k]], after))
        before = after
    publisher.connection.close()
    lines = [f"# Duplicated messages to the SFO Saga consumers, {time.strftime('%Y-%m-%d %H:%M:%S %Z')}", "",
             f"Aircraft {AIRCRAFT}, day {day}.", "",
             "| Saga | HTTP | Flight | Correlation id |", "|---|---|---|---|"]
    for name, (status, body, correlation) in (("A (10:00)", a), ("B (11:20)", b)):
        flight = body.get("id") if isinstance(body, dict) else ""
        lines.append(f"| {name} | {status} | {flight} | {correlation} |")
    lines += ["", f"{len(commands)} commands captured. Each is published twice more as flight-ops, and the state is",
              "read after each one: the aircraft's events, the departure slots, the flights' v3 status.", "",
              "| Command | To | Flight | Copy status | Answer (both times) | State changed |", "|---|---|---|---|---|---|"]
    for (kind, target, flight, status), answers, changed, after in steps:
        same = answers[0] == answers[1]
        shown = json.dumps(answers[0], separators=(",", ":"))[:150] if answers[0] else "no answer in 6 s"
        what = "no" if not changed else ", ".join(f"{k} now `{json.dumps(after[k])}`" for k in changed)
        lines.append(f"| {kind} | {target} | {flight} | {status or ''} | {'' if same else 'DIFFERENT: '}`{shown}` | {what} |")
    lines += ["", "| State | Before the duplicates | After all of them |", "|---|---|---|"]
    for key in first:
        lines.append(f"| {key} | `{json.dumps(first[key])}` | `{json.dumps(before[key])}` |")
    changed = sorted({k for step in steps for k in step[2]})
    lines += ["", "Result: " + ("no duplicate changed the state." if not changed
                                else "a duplicate CHANGED " + ", ".join(changed) + " (see the step above).")]
    (out / "summary.md").write_text("\n".join(lines) + "\n")
    print("\n".join(lines))
    print(f"\n{out}")
    sys.exit(1 if changed else 0)


if __name__ == "__main__":
    main()
