#!/usr/bin/env python3
"""The failure experiments of Assignment 3 (WP3), against deploy/compose/up.sh or the k3s cluster of one node.

  deploy/compose/experiment.py participant   an aircraft-maintenance replica stopped in the middle of SFO Sagas
  deploy/compose/experiment.py database      the database of aircraft-maintenance stopped during SFO Sagas (F2)

With --k3s, against the cluster of CONFIG=deploy/config.laptop.sh deploy/setup.sh (same ports as compose):
the replica is a pod deleted at once (as a node or process failure), and the database a StatefulSet
scaled to none and back.

Sagas are sent without pause by a few workers, each one for its own aircraft and day, so in the steady
state every one is confirmed (201). The fault comes at --fault-at seconds and goes at --restore-at;
the run ends at --duration. Meanwhile one aircraft is read every second through the entry.

Then it waits for no Saga to be left halfway and checks, for every flight the run made, that what
flight-ops says (v3 status) and what the aircraft's stream says (its reservation) agree:
  - no flight left AWAITING_CONFIRMATION;
  - a flight CONFIRMED has its aircraft reserved for it, and one ABORTED has not;
  - every 201 is a CONFIRMED flight.

Everything goes to target/experiments/<experiment>-<time>/: requests.csv (one line per Saga),
reads.csv, summary.md (hypothesis, steady state, fault, observations, evidence with the trace ids of
the Sagas that failed), and the logs of the containers around the fault.
"""
import argparse
import http.client as http_client
import base64
import collections
import csv
import datetime as dt
import json
import os
import pathlib
import re
import ssl
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[2]
PKI = ROOT / "deploy" / "pki" / "out"
# The addresses of one node; on three machines, the virtual IPs (deploy/README.md)
ENTRY = os.environ.get("FLIGHT_OPS_URL", "https://localhost:10443")
AIRCRAFT_VIP = os.environ.get("AIRCRAFT_MAINTENANCE_URL", "https://localhost:10441")
KEYCLOAK = os.environ.get("LOGIN_URL", "https://localhost:10445")
AIRCRAFT = ["CS-TKA", "CS-TKC"]
PROJECT = "aisafe-a3"

EXPERIMENTS = {
    "participant": {
        "title": "A participant instance stopped in the middle of SFO Sagas",
        "container": f"{PROJECT}-aircraft-maintenance-1-1",
        "fault": "docker pause of the replica aircraft-maintenance-1 (every process of it stopped, SIGSTOP), "
                 "which takes the T3 commands with the two others: the command it had taken when it stopped "
                 "stays with it, unanswered, in the middle of its Saga; docker unpause at the restore time",
        "hypothesis": "The orchestrator gets no answer to that T3 in 5 s and sends it once more; another replica "
                      "takes it and decides it on the aircraft's stream, so the Saga goes on, about 5 s late. "
                      "When the stopped replica comes back (or the broker gives its command to another one), "
                      "the first copy is decided again and changes nothing (idempotent). Every Saga ends "
                      "CONFIRMED with its aircraft reserved, or ABORTED with it not reserved; none stays "
                      "halfway, and the steady state comes back without any action.",
        "inject": lambda c: run("docker", "pause", c),
        "restore": lambda c: run("docker", "unpause", c),
    },
    "database": {
        "title": "F2: the database of Aircraft & Maintenance unavailable during SFO Sagas",
        "container": f"{PROJECT}-postgres-aircraft-maintenance-1",
        "fault": "docker stop of postgres-aircraft-maintenance (the event store shared by the three replicas); "
                 "docker start of it at the restore time",
        "hypothesis": "Without its database, aircraft-maintenance cannot decide T3 and answers it with an "
                      "error; the orchestrator compensates T2 and T1, and the client gets a refusal (503) within the "
                      "5 s the orchestrator waits for T3, with no flight left PENDING. The release of T3 that cannot be stored either is kept by "
                      "flight-ops and sent again until it is. Reading an aircraft still answers, from the "
                      "replica's projection. When the database is back, new Sagas are confirmed again without "
                      "any action, and no reservation is left without its confirmed flight.",
        "inject": lambda c: run("docker", "stop", "-t", "5", c),
        "restore": lambda c: run("docker", "start", c),
    },
}


def run(*command):
    return subprocess.run(command, capture_output=True, text=True, check=True).stdout


# kubectl on the cluster of CONFIG, in a container or on the nodes (deploy/lib.sh)
KUBE, LIB = 'source "$0"; kube -n aisafe "$@" < /dev/null', str(ROOT / "deploy" / "lib.sh")


def kube(*args):
    return run("bash", "-c", KUBE, LIB, *args)


CLUSTER_EXPERIMENTS = {
    "participant": {
        "title": "A participant instance stopped in the middle of SFO Sagas",
        "container": "aircraft-maintenance-1",
        "fault": "kubectl delete pod aircraft-maintenance-1 --grace-period=0 --force: the replica, which takes "
                 "the T3 commands with the two others, is killed at once (SIGKILL), with the command it had "
                 "taken and not answered; its StatefulSet starts it again by itself",
        "hypothesis": "The command the killed replica had taken goes back to the queue when its connection drops, "
                      "and another replica decides it on the aircraft's stream (or the orchestrator, without an "
                      "answer in 5 s, sends it once more); the Saga goes on, a few seconds late. A command decided "
                      "twice changes nothing (idempotent). Every Saga ends CONFIRMED with its aircraft reserved, "
                      "or ABORTED with it not reserved; none stays halfway, and the replica comes back without "
                      "any action.",
        "inject": lambda c: kube("delete", "pod", c, "--grace-period=0", "--force", "--wait=false"),
        "restore": lambda c: kube("wait", "--for=condition=Ready", f"pod/{c}", "--timeout=300s"),
    },
    "database": {
        "title": "F2: the database of Aircraft & Maintenance unavailable during SFO Sagas",
        "container": "statefulset/postgres-aircraft-maintenance",
        "fault": "kubectl scale statefulset/postgres-aircraft-maintenance --replicas=0 (the event store shared by "
                 "the three replicas); --replicas=1 at the restore time",
        "hypothesis": "Without its database, aircraft-maintenance cannot decide T3 and answers it with an error; "
                      "the orchestrator compensates T2 and T1, and the client gets a refusal (503) within the 5 s "
                      "the orchestrator waits for T3, with no flight left PENDING. The readiness of the three "
                      "replicas goes down (sharedStore), so the entry stops sending them requests: reading an "
                      "aircraft is refused by the entry (503) while the database is down, and the pods are not "
                      "restarted (liveness stays up). When the database is back, the replicas are ready again and "
                      "new Sagas are confirmed without any action; no reservation is left without its confirmed "
                      "flight.",
        "inject": lambda c: kube("scale", c, "--replicas=0"),
        "restore": lambda c: kube("scale", c, "--replicas=1"),
    },
}


def secrets():
    if CLUSTER:
        def secret(name, key):
            return run(str(ROOT / "deploy" / "secret.sh"), name, key).strip()
        return {"AISAFE_USERS_PASSWORD": secret("keycloak-realm", "users-password"),
                "RABBITMQ_ADMIN_PASSWORD": secret("aisafe-rabbitmq", "admin-password")}
    values = {}
    for line in (ROOT / "deploy" / "compose" / ".run" / "secrets.env").read_text().splitlines():
        if "=" in line and not line.startswith("#"):
            key, value = line.split("=", 1)
            values[key.strip()] = value.strip().strip("'\"")
    return values


CLUSTER = False
TLS = ssl.create_default_context(cafile=str(PKI / "ca.crt"))


def http(method, url, token=None, body=None, form=None, timeout=30):
    headers = {}
    data = None
    if token:
        headers["Authorization"] = "Bearer " + token
    if body is not None:
        headers["Content-Type"] = "application/json"
        data = json.dumps(body).encode()
    if form is not None:
        headers["Content-Type"] = "application/x-www-form-urlencoded"
        data = "&".join(f"{k}={urllib.request.quote(v)}" for k, v in form.items()).encode()
    request = urllib.request.Request(url, data=data, method=method, headers=headers)
    start = time.monotonic()
    try:
        with urllib.request.urlopen(request, context=TLS, timeout=timeout) as response:
            status, answer, got = response.status, response.read(), response.headers
    except urllib.error.HTTPError as e:
        status, answer, got = e.code, e.read(), e.headers
    except (OSError, http_client.HTTPException) as e:
        status, answer, got = 0, f"{type(e).__name__}: {e}".encode(), {}
    took = (time.monotonic() - start) * 1000
    try:
        parsed = json.loads(answer) if answer else None
    except ValueError:
        parsed = answer.decode(errors="replace")
    return status, parsed, got, took


class Tokens:
    """The users' tokens, renewed before they expire (Keycloak gives 5 minutes)."""

    def __init__(self, password):
        self.password = password
        self.cache = {}
        self.lock = threading.Lock()

    def get(self, user):
        # One login at a time: the clients start together and share the token
        with self.lock:
            token, until = self.cache.get(user, (None, 0))
            if time.time() > until:
                status, body, _, _ = http("POST", f"{KEYCLOAK}/realms/aisafe/protocol/openid-connect/token", form={
                    "grant_type": "password", "client_id": "aisafe-cli", "username": user, "password": self.password})
                if status != 200:
                    raise RuntimeError(f"Login of {user}: {status} {body}")
                token, until = body["access_token"], time.time() + body["expires_in"] - 30
                self.cache[user] = (token, until)
            return token


def iso(at):
    return dt.datetime.fromtimestamp(at, dt.timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("experiment", choices=EXPERIMENTS)
    parser.add_argument("--duration", type=int, default=90)
    parser.add_argument("--fault-at", type=int, default=20)
    parser.add_argument("--restore-at", type=int, default=50)
    parser.add_argument("--workers", type=int, default=4)
    parser.add_argument("--k3s", action="store_true", help="against the k3s cluster of CONFIG, not compose")
    args = parser.parse_args()
    global CLUSTER
    CLUSTER = args.k3s
    if CLUSTER:
        os.environ.setdefault("CONFIG", str(ROOT / "deploy" / "config.laptop.sh"))
    experiment = (CLUSTER_EXPERIMENTS if CLUSTER else EXPERIMENTS)[args.experiment]
    tokens = Tokens(secrets()["AISAFE_USERS_PASSWORD"])
    out = ROOT / "target" / "experiments" / f"{args.experiment}{'-k3s' if CLUSTER else ''}-{time.strftime('%Y%m%dT%H%M%S')}"
    out.mkdir(parents=True)

    # Each Saga has its own day: no rule of T2 or T3 refuses it in the steady state. The days start
    # after the last flight of the aircraft, so that a cluster kept from an earlier run (k3s) has
    # none of them
    last_day = dt.date(2029, 12, 31)
    for aircraft in AIRCRAFT:
        _, body, _, _ = http("GET", f"{ENTRY}/api/v3/flights?aircraftId={aircraft}", tokens.get("planner"))
        for f in (body or {}).get("_embedded", {}).get("flightV3ResponseList", []):
            last_day = max(last_day, dt.date.fromisoformat(f["departureDateTime"][:10]))
    first_day = last_day + dt.timedelta(days=1)
    counter = iter(range(10 ** 6))
    lock = threading.Lock()
    sagas, reads, timeline = [], [], []
    start = time.time()
    stop = threading.Event()

    def phase(at):
        offset = at - start
        return "steady" if offset < args.fault_at else "fault" if offset < args.restore_at else "recovery"

    def worker():
        while not stop.is_set():
            with lock:
                i = next(counter)
            aircraft = AIRCRAFT[i % len(AIRCRAFT)]
            day = first_day + dt.timedelta(days=i // len(AIRCRAFT))
            sent = time.time()
            try:
                status, body, headers, took = http("POST", f"{ENTRY}/api/v3/flights", tokens.get("planner"), {
                    "aircraftId": aircraft, "originIataCode": "OPO", "destinationIataCode": "LIS",
                    "departureDateTime": f"{day}T10:00:00Z", "arrivalDateTime": f"{day}T11:00:00Z"})
            except Exception as e:  # recorded, and the client goes on
                status, body, headers, took = -1, {"message": f"{type(e).__name__}: {e}"}, {}, (time.time() - sent) * 1000
            record = {"sent": iso(sent), "client": threading.current_thread().name, "phase": phase(sent),
                      "aircraft": aircraft, "day": str(day),
                      "status": status, "ms": round(took), "node": headers.get("X-Node-Id", ""),
                      "correlation": headers.get("X-Correlation-Id", ""),
                      "flight": body.get("id", "") if isinstance(body, dict) else "",
                      "message": (body.get("message", "") if isinstance(body, dict) else str(body))[:160]}
            with lock:
                sagas.append(record)

    def reader():
        while not stop.is_set():
            sent = time.time()
            try:
                status, _, headers, took = http("GET", f"{AIRCRAFT_VIP}/api/aircrafts/{AIRCRAFT[0]}", tokens.get("atcc"))
            except Exception:
                status, headers, took = -1, {}, (time.time() - sent) * 1000
            reads.append({"sent": iso(sent), "phase": phase(sent), "status": status, "ms": round(took),
                          "node": headers.get("X-Node-Id", "")})
            time.sleep(max(0.0, 1 - (time.time() - sent)))

    threading.excepthook = lambda e: print(f"  client {e.thread.name} died: {e.exc_type.__name__}: {e.exc_value}",
                                           file=sys.stderr)
    threads = ([threading.Thread(target=worker, name=f"client-{n}") for n in range(1, args.workers + 1)]
               + [threading.Thread(target=reader, name="reader")])
    print(f"{experiment['title']}: {args.duration} s, fault from {args.fault_at} s to {args.restore_at} s")
    for thread in threads:
        thread.start()
    time.sleep(args.fault_at)
    timeline.append(("fault injection started", time.time()))
    experiment["inject"](experiment["container"])
    timeline.append(("fault injected", time.time()))
    print(f"  {iso(time.time())} fault injected")
    time.sleep(max(0, start + args.restore_at - time.time()))
    timeline.append(("fault removal started", time.time()))
    experiment["restore"](experiment["container"])
    timeline.append(("fault removed", time.time()))
    print(f"  {iso(time.time())} fault removed")
    time.sleep(max(0, args.duration - args.restore_at))
    stop.set()
    for thread in threads:
        thread.join()
    timeline.append(("traffic stopped", time.time()))

    # No Saga halfway, then the two sides compared
    days = {s["day"] for s in sagas}
    deadline = time.time() + 120
    while True:
        flights = {}
        for aircraft in AIRCRAFT:
            _, body, _, _ = http("GET", f"{ENTRY}/api/v3/flights?aircraftId={aircraft}", tokens.get("planner"))
            for f in (body or {}).get("_embedded", {}).get("flightV3ResponseList", []):
                if f["departureDateTime"][:10] in days:
                    flights[str(f["id"])] = {"aircraft": aircraft, "status": f["status"]["code"],
                                             "departure": f["departureDateTime"]}
        halfway = [i for i, f in flights.items() if f["status"] == "AWAITING_CONFIRMATION"]
        if not halfway or time.time() > deadline:
            break
        time.sleep(5)
    timeline.append(("checked", time.time()))
    # The last decision of each aircraft on each flight of the run (ids are only unique per aircraft
    # stream together with the flight's day, so both are compared)
    decisions = {}
    for aircraft in AIRCRAFT:
        _, events, _, _ = http("GET", f"{AIRCRAFT_VIP}/api/v3/aircraft/{aircraft}/events", tokens.get("auditor"))
        for event in events or []:
            flight = str((event.get("data") or {}).get("flightId"))
            if flight in flights and flights[flight]["aircraft"] == aircraft:
                decisions[flight] = event["type"]
    reserved = {f for f, t in decisions.items() if t == "AircraftReserved"}
    confirmed = {i for i, f in flights.items() if f["status"] == "CONFIRMED"}
    created = {str(s["flight"]) for s in sagas if s["status"] == 201}
    run_reserved = reserved
    problems = []
    if halfway:
        problems.append(f"flights left AWAITING_CONFIRMATION: {sorted(halfway)}")
    if confirmed - reserved:
        problems.append(f"CONFIRMED without the aircraft reserved: {sorted(confirmed - reserved)}")
    if run_reserved - confirmed:
        problems.append(f"aircraft reserved for a flight not CONFIRMED: {sorted(run_reserved - confirmed)}")
    if created - confirmed:
        problems.append(f"answered 201 but not CONFIRMED: {sorted(created - confirmed)}")

    write(out, args, experiment, sagas, reads, timeline, start, flights, decisions, problems)
    print(f"  {len(sagas)} Sagas, {len(flights)} flights, problems: {len(problems)}")
    for problem in problems:
        print("  " + problem)
    print(f"  {out / 'summary.md'}")
    sys.exit(1 if problems else 0)


def percentile(values, p):
    values = sorted(values)
    return values[min(len(values) - 1, int(round(p / 100 * (len(values) - 1))))] if values else 0


def trace_of(correlation, logs):
    """The trace id of the request with this correlation id, from the flight-ops logs."""
    for line in logs:
        if correlation and correlation in line:
            # Plain lines (compose) carry [trace-span]; JSON lines (the cluster) a traceId field
            found = re.search(r"\[([0-9a-f]{32})-[0-9a-f]{16}\]|\"traceId\":\"([0-9a-f]{32})\"", line)
            if found:
                return found.group(1) or found.group(2)
    return ""


def write(out, args, experiment, sagas, reads, timeline, start, flights, decisions, problems):
    with open(out / "requests.csv", "w", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=list(sagas[0]))
        writer.writeheader()
        writer.writerows(sorted(sagas, key=lambda s: s["sent"]))
    with open(out / "reads.csv", "w", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=list(reads[0]))
        writer.writeheader()
        writer.writerows(reads)
    since = iso(start - 5)
    logs = []
    t3 = collections.Counter()  # (flight, status) of each T3 or release run by aircraft-maintenance
    if CLUSTER:
        containers = [p.removeprefix("pod/") for p in kube("get", "pods", "-o", "name").split()]
        def logs_of(name):
            return subprocess.run(["bash", "-c", KUBE, LIB, "logs", "--since-time", since, name],
                                  capture_output=True, text=True)
    else:
        containers = [c for c in run("docker", "ps", "-a", "--format", "{{.Names}}").split() if c.startswith(PROJECT)]
        def logs_of(name):
            return subprocess.run(["docker", "logs", "--since", since, name], capture_output=True, text=True)
    for container in containers:
        if any(s in container for s in ("flight-ops", "aircraft-maintenance")):
            text = logs_of(container)
            (out / f"{container}.log").write_text(text.stdout + text.stderr)
            if "flight-ops" in container and "postgres" not in container:
                logs += (text.stdout + text.stderr).splitlines()
            if "aircraft-maintenance" in container and "postgres" not in container:
                for line in (text.stdout + text.stderr).splitlines():
                    found = re.search(r"Executing use case: class aisafe\.flightcopies\.application\.RecordFlightCopyUseCase"
                                      r".*RecordFlightCopyRequest\[id=(\d+), .*status=([A-Z]+)", line)
                    if found:
                        t3[found.groups()] += 1

    lines = [f"# {experiment['title']}", "",
             f"Run of `deploy/compose/experiment.py {args.experiment}{' --k3s' if CLUSTER else ''}` on {iso(start)[:10]}, "
             f"{'on the k3s cluster' if CLUSTER else 'in compose'}: "
             f"{args.workers} clients sending SFO Sagas without pause for {args.duration} s, each for its own "
             f"aircraft ({', '.join(AIRCRAFT)}) and day, and one read of {AIRCRAFT[0]} per second.", "",
             "**Hypothesis.** " + experiment["hypothesis"], "",
             "**Fault.** " + experiment["fault"] + ".", "", "**Timeline (UTC).**", ""]
    lines += [f"- run started {iso(start)}"] + [f"- {name} {iso(at)} (+{at - start:.1f} s)" for name, at in timeline]
    lines += ["", "**Sagas by phase.**", "", "| Phase | Sagas | Answers | p50 ms | p95 ms | max ms |", "|---|---|---|---|---|---|"]
    for name in ("steady", "fault", "recovery"):
        group = [s for s in sagas if s["phase"] == name]
        answers = ", ".join(f"{k}: {v}" for k, v in sorted(collections.Counter(s["status"] for s in group).items()))
        ms = [s["ms"] for s in group]
        lines.append(f"| {name} | {len(group)} | {answers} | {percentile(ms, 50)} | {percentile(ms, 95)} | {max(ms, default=0)} |")
    lines += ["", f"**Reads of {AIRCRAFT[0]}** (`GET /api/aircrafts/{{id}}` through the entry).", "",
              "| Phase | Reads | Answers | p95 ms |", "|---|---|---|---|"]
    for name in ("steady", "fault", "recovery"):
        group = [r for r in reads if r["phase"] == name]
        answers = ", ".join(f"{k}: {v}" for k, v in sorted(collections.Counter(r["status"] for r in group).items()))
        lines.append(f"| {name} | {len(group)} | {answers} | {percentile([r['ms'] for r in group], 95)} |")
    statuses = collections.Counter(f["status"] for f in flights.values())
    lines += ["", "**State after the run.**", "",
              f"- flights of the run in flight-ops: {dict(statuses)}",
              f"- decisions in the aircraft streams for them: "
              f"{dict(collections.Counter(t for f, t in decisions.items() if f in flights))}",
              "- " + ("the invariants hold: no flight halfway, every CONFIRMED flight has its aircraft reserved, "
                      "no reservation without a CONFIRMED flight, every 201 is CONFIRMED"
                      if not problems else "**problems:** " + "; ".join(problems))]
    run_flights = {str(s["flight"]) for s in sagas if s["flight"] != ""}
    repeated = sorted((f, st, n) for (f, st), n in t3.items() if n > 1 and f in run_flights)
    lines += [f"- T3 commands of the run decided more than once by aircraft-maintenance (a repeated message): "
              f"{len(repeated)}" + (", e.g. " + ", ".join(f"flight {f} {st} x{n}" for f, st, n in repeated[:5])
                                    if repeated else "")]
    slow = sorted((s for s in sagas if s["ms"] >= 4000), key=lambda s: s["sent"])
    lines += ["", "**Evidence: Sagas that waited for an answer** (4 s or more; the first 10).", "",
              "| Sent (UTC) | Aircraft | Answer | ms | Flight | Correlation id | Trace id |", "|---|---|---|---|---|---|---|"]
    for s in slow[:10]:
        lines.append(f"| {s['sent']} | {s['aircraft']} | {s['status']} | {s['ms']} | {s['flight']} | "
                     f"`{s['correlation']}` | `{trace_of(s['correlation'], logs)}` |")
    if not slow:
        lines.append("| none | | | | | | |")
    failed = [s for s in sorted(sagas, key=lambda s: s["sent"]) if s["status"] != 201]
    lines += ["", "**Evidence: Sagas not confirmed** (the first 10; trace id from the flight-ops logs, "
              "to open in Jaeger).", "", "| Sent (UTC) | Aircraft | Answer | ms | Correlation id | Trace id | Message |",
              "|---|---|---|---|---|---|---|"]
    for s in failed[:10]:
        lines.append(f"| {s['sent']} | {s['aircraft']} | {s['status']} | {s['ms']} | `{s['correlation']}` | "
                     f"`{trace_of(s['correlation'], logs)}` | {s['message'].replace('|', '/')} |")
    if not failed:
        lines.append("| none | | | | | | |")
    lines += ["", "The requests and the reads of the run are beside this file; the runner keeps the containers' logs in target/experiments.", ""]
    (out / "summary.md").write_text("\n".join(lines))


if __name__ == "__main__":
    main()
