#!/usr/bin/env python3
"""Shows the autoscaler of airports-routes at work (deploy/manifests/autoscaling.yaml), on the cluster of one node:

  CONFIG=deploy/config.laptop.sh deploy/setup.sh autoscaling
  deploy/autoscaling-test.py

Clients list routes and airports without pause for --load seconds, after a quiet --quiet seconds. Every 5 s
it writes down how many query replicas the autoscaler wants, how many are ready, their CPU, and what the clients
got. Then it waits for the autoscaler to go back to its minimum (at most --settle seconds).

It checks that:
  - the replicas went above the minimum with the load, and back to it without the load;
  - the new replicas answered part of the requests;
  - the failed requests are below 0.5%, the error budget of the SLO of airports-routes (docs/slis-slos.md), also while
    replicas were added and removed: a client keeps asking, once per second. Each one that failed is written down.

Everything goes to target/experiments/autoscaling-<time>/: samples.csv, summary.md and the autoscaler's events. A query
replica that was ready and stops being so during the load leaves what its threads were doing in <replica>-threads.txt.
"""
import argparse
import collections
import csv
import http.client
import importlib.util
import json
import os
import pathlib
import sys
import threading
import time

ROOT = pathlib.Path(__file__).resolve().parents[1]
os.environ.setdefault("CONFIG", str(ROOT / "deploy" / "config.laptop.sh"))
# What this shares with the failure experiments: the cluster, the passwords, the logins and the CA
spec = importlib.util.spec_from_file_location("experiment", ROOT / "deploy" / "compose" / "experiment.py")
experiment = importlib.util.module_from_spec(spec)
spec.loader.exec_module(experiment)

# One node: localhost:10442; on three machines, the virtual IP of airports-routes, port 443
HOST = os.environ.get("AIRPORTS_ROUTES_HOST", "localhost")
PORT = int(os.environ.get("AIRPORTS_ROUTES_PORT", "10442"))
NAME = "airports-routes-read"
ERROR_BUDGET = 0.005
PATHS = ["/api/routes/search?size=50", "/api/routes?sortBy=distance", "/api/routes?sortBy=popularity",
         "/api/routes/airport/OPO", "/api/network/total-distance", "/api/routes/alternatives?origin=OPO&destination=LHR",
         "/api/airports/search?country=Portugal", "/api/airports/grouped?groupBy=country"]


def percentile(values, p):
    ordered = sorted(values)
    return round(ordered[min(len(ordered) - 1, int(len(ordered) * p))]) if ordered else ""


def autoscaler():
    hpa = json.loads(experiment.kube("get", "hpa", NAME, "-o", "json"))
    pods = json.loads(experiment.kube("get", "statefulset", NAME, "-o", "json"))
    cpu = next((m["resource"]["current"].get("averageUtilization") for m in hpa["status"].get("currentMetrics") or []
                if m.get("type") == "Resource"), None)
    return {"minimum": hpa["spec"]["minReplicas"], "maximum": hpa["spec"]["maxReplicas"],
            "target": hpa["spec"]["metrics"][0]["resource"]["target"]["averageUtilization"],
            "wanted": hpa["status"].get("desiredReplicas", 0), "ready": pods["status"].get("readyReplicas", 0),
            "cpu": cpu}


class StuckReplicas:
    """Asks the query replicas that stopped being ready for a thread dump, once each, before they are restarted."""

    def __init__(self, out):
        self.out, self.was_ready, self.dumped = out, set(), []

    def look(self):
        for pod in json.loads(experiment.kube("get", "pods", "-l", f"app={NAME}", "-o", "json"))["items"]:
            name = pod["metadata"]["name"]
            container = (pod["status"].get("containerStatuses") or [{}])[0]
            if container.get("ready"):
                self.was_ready.add(name)
            elif name in self.was_ready and name not in self.dumped and "deletionTimestamp" not in pod["metadata"]:
                self.dumped.append(name)
                try:
                    experiment.kube("exec", name, "--", "sh", "-c", "kill -QUIT 1")
                    time.sleep(2)
                    log = experiment.kube("logs", name, "--since=30s")
                    (self.out / f"{name}-threads.txt").write_text(log[max(log.find("Full thread dump"), 0):], encoding="utf-8")
                except Exception as e:  # the test goes on without it
                    print(f"      no thread dump of {name}: {e}", flush=True)


class Clients:
    def __init__(self, tokens):
        self.tokens = tokens
        self.lock = threading.Lock()
        self.window = []                       # (status, ms) since the last sample
        self.nodes = collections.Counter()
        self.total = 0
        self.failures = []

    def run(self, stop, pause):
        """One client, with its own connection, until told to stop."""
        connection, i = None, 0
        while not stop.is_set():
            path = PATHS[i % len(PATHS)]
            i += 1
            start = time.monotonic()
            node = ""
            try:
                if connection is None:
                    connection = http.client.HTTPSConnection(HOST, PORT, context=experiment.TLS, timeout=30)
                connection.request("GET", path, headers={"Authorization": "Bearer " + self.tokens.get("planner")})
                response = connection.getresponse()
                response.read()
                status, node = response.status, response.headers.get("X-Node-Id", "")
            except (OSError, http.client.HTTPException) as e:
                status, connection = f"{type(e).__name__}: {e}", None
            took = (time.monotonic() - start) * 1000
            with self.lock:
                self.total += 1
                self.window.append((status, took))
                self.nodes[node] += 1
                if status != 200:
                    self.failures.append((experiment.iso(time.time()), path, status, node))
            if pause:
                stop.wait(pause)

    def sample(self):
        with self.lock:
            window, self.window = self.window, []
        return window


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--quiet", type=int, default=30)
    parser.add_argument("--load", type=int, default=240)
    parser.add_argument("--settle", type=int, default=420)
    parser.add_argument("--workers", type=int, default=16)
    args = parser.parse_args()
    experiment.CLUSTER = True
    first = autoscaler()
    clients = Clients(experiment.Tokens(experiment.secrets()["AISAFE_USERS_PASSWORD"]))
    out = ROOT / "target" / "experiments" / f"autoscaling-{time.strftime('%Y%m%dT%H%M%S')}"
    out.mkdir(parents=True)
    samples, timeline = [], []
    stuck = StuckReplicas(out)
    begin = last = time.monotonic()
    done, no_load = threading.Event(), threading.Event()
    threading.Thread(target=clients.run, args=(done, 1), daemon=True).start()

    def note(what):
        timeline.append((round(time.monotonic() - begin), what))
        print(f"{timeline[-1][0]:4d} s  {what}", flush=True)

    def watch(phase, seconds, until=None):
        nonlocal last
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            time.sleep(5)
            now, window = time.monotonic(), clients.sample()
            state = autoscaler()
            before = samples[-1] if samples else {"wanted": first["wanted"], "ready": first["ready"]}
            samples.append({"second": round(now - begin), "phase": phase, "wanted": state["wanted"], "ready": state["ready"],
                            "cpu_percent_of_request": "" if state["cpu"] is None else state["cpu"],
                            "requests_per_s": round(len(window) / (now - last), 1),
                            "p50_ms": percentile([ms for _, ms in window], 0.5),
                            "p95_ms": percentile([ms for _, ms in window], 0.95),
                            "failed": sum(1 for status, _ in window if status != 200)})
            last = now
            if phase == "load":
                stuck.look()
            for key, what in (("wanted", "the autoscaler wants"), ("ready", "ready:")):
                if samples[-1][key] != before[key]:
                    note(f"{what} {samples[-1][key]} query replicas (before: {before[key]}; CPU {state['cpu']}% of the request)")
            if until and until(state):
                return True
        return False

    note(f"quiet: 1 request/s, {first['ready']} query replicas")
    watch("quiet", args.quiet)
    note(f"load: {args.workers} clients without pause")
    for _ in range(args.workers):
        threading.Thread(target=clients.run, args=(no_load, 0), daemon=True).start()
    watch("load", args.load)
    no_load.set()
    note("the load stops")
    back = watch("after", args.settle, lambda s: s["wanted"] == s["minimum"] and s["ready"] == s["minimum"])
    done.set()

    peak = max(s["ready"] for s in samples)
    by_new = sum(n for node, n in clients.nodes.items() if node.startswith(NAME + "-") and not node.endswith("-0"))
    checks = [(f"more replicas with the load: from {first['ready']} to {peak} ready", peak > first["minimum"]),
              (f"back to the minimum ({first['minimum']}) without it", back),
              (f"the added replicas answered: {by_new} of {clients.total} requests", by_new > 0),
              (f"failed requests below {ERROR_BUDGET:.1%}: {len(clients.failures)} of {clients.total}",
               len(clients.failures) < ERROR_BUDGET * clients.total)]

    with open(out / "samples.csv", "w", newline="", encoding="utf-8") as f:
        writer = csv.DictWriter(f, samples[0])
        writer.writeheader()
        writer.writerows(samples)
    (out / "events.txt").write_text(experiment.kube("describe", "hpa", NAME), encoding="utf-8")
    lines = [f"# Autoscaling of airports-routes, {time.strftime('%Y-%m-%d %H:%M')}", "",
             f"HorizontalPodAutoscaler `{NAME}`: {first['minimum']} to {first['maximum']} query replicas, {first['target']}% of the "
             f"CPU they request. Load: {args.workers} clients for {args.load} s.", "",
             "| Check | Result |", "|---|---|"]
    lines += [f"| {what} | {'yes' if ok else '**NO**'} |" for what, ok in checks]
    lines += ["", "| Second | What happened |", "|---:|---|"] + [f"| {at} | {what} |" for at, what in timeline]
    lines += ["", "| Phase | Ready replicas | Requests/s | p95 (median of the samples) | Failed |", "|---|---|---:|---:|---:|"]
    for phase in ("quiet", "load", "after"):
        of = [s for s in samples if s["phase"] == phase]
        if of:
            p95 = percentile([s["p95_ms"] for s in of if s["p95_ms"] != ""], 0.5)
            lines.append(f"| {phase} | {min(s['ready'] for s in of)} to {max(s['ready'] for s in of)} | "
                         f"{sum(s['requests_per_s'] for s in of) / len(of):.1f} | {p95} ms | {sum(s['failed'] for s in of)} |")
    lines += ["", "| Replica | Requests answered |", "|---|---:|"]
    lines += [f"| {node or '(none: refused or failed)'} | {n} |" for node, n in sorted(clients.nodes.items())]
    if stuck.dumped:
        lines += ["", f"Stopped being ready during the load: {', '.join(stuck.dumped)}"]
    if clients.failures:
        lines += ["", "Failed requests (the first 20):", ""] + [f"- {' '.join(map(str, f))}" for f in clients.failures[:20]]
    (out / "summary.md").write_text("\n".join(lines) + "\n", encoding="utf-8")

    print()
    for what, ok in checks:
        print(("ok    " if ok else "FAILED"), what)
    print(f"\n{out}")
    return 0 if all(ok for _, ok in checks) else 1


if __name__ == "__main__":
    sys.exit(main())
