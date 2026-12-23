#!/usr/bin/env python3
"""The dead-letter queues of AISafe: see what is in them, and send their events back to be processed.

A message that a service could not handle after 3 attempts goes to the dead-letter queue of that
service, <service>.dead-letter (an event that kept failing, or a command nobody took in time). This
script reads those queues through the RabbitMQ management API:

  deploy/dead-letters.py list                      how many messages each dead-letter queue holds
                                                   (counted by RabbitMQ every 5 s)
  deploy/dead-letters.py show SERVICE [-n N]       the first N messages: why, from which queue, what
  deploy/dead-letters.py reprocess SERVICE [-n N]  the events back to the queue they came from
  deploy/dead-letters.py discard SERVICE           empty the queue (after reading it with show)

Reprocess sends each event back to the read-model queue of the one replica that could not apply
it, not to every replica again; a read model applies an event only when it is newer than what it
holds, so an event applied twice changes nothing. Fix the cause first: an event that fails again
comes back to the dead-letter queue after its 3 attempts. Commands are not sent again: whoever sent
one waited 5 s for the answer and then gave up (and compensated, in a Saga), so nobody waits for its
result; reprocess leaves them in the queue, for show and discard. Each message taken from the queue
is first written to a backup folder, so a failure halfway loses none.

Against compose (deploy/compose/up.sh) it needs nothing more. Against the cluster:

  RABBIT_API=https://<VIP_RABBITMQ>/api RABBIT_PASSWORD="$(deploy/secret.sh aisafe-rabbitmq admin-password)" \\
  deploy/dead-letters.py list
"""
import argparse
import base64
import json
import os
import pathlib
import ssl
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

DEPLOY = pathlib.Path(__file__).resolve().parent
SERVICES = ["aircraft-maintenance", "airports-routes", "flight-ops"]
VHOST = "%2F"


def compose_password():
    secrets = DEPLOY / "compose" / ".run" / "secrets.env"
    if secrets.exists():
        for line in secrets.read_text().splitlines():
            if line.startswith("RABBITMQ_ADMIN_PASSWORD="):
                return line.split("=", 1)[1].strip().strip("'\"")
    return None


class Api:
    def __init__(self):
        self.base = os.environ.get("RABBIT_API", "https://localhost:10446/api").rstrip("/")
        user = os.environ.get("RABBIT_USER", "admin")
        password = os.environ.get("RABBIT_PASSWORD") or compose_password()
        if not password:
            sys.exit("No password: set RABBIT_PASSWORD (or start compose, which writes it)")
        self.auth = "Basic " + base64.b64encode(f"{user}:{password}".encode()).decode()
        self.tls = ssl.create_default_context(cafile=os.environ.get("RABBIT_CA", str(DEPLOY / "pki" / "out" / "ca.crt")))

    def call(self, method, path, body=None):
        request = urllib.request.Request(self.base + path, method=method,
                                         data=None if body is None else json.dumps(body).encode(),
                                         headers={"Authorization": self.auth, "Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(request, context=self.tls, timeout=15) as response:
                text = response.read().decode()
                return json.loads(text) if text else None
        except urllib.error.HTTPError as e:
            sys.exit(f"{method} {path}: {e.code} {e.read().decode()[:300]}")

    def queue(self, name):
        return self.call("GET", f"/queues/{VHOST}/{urllib.parse.quote(name, safe='')}")

    def take(self, queue, count, keep):
        """Up to count messages of queue: left in it (keep) or taken out."""
        return self.call("POST", f"/queues/{VHOST}/{urllib.parse.quote(queue, safe='')}/get", {
            "count": count, "ackmode": "ack_requeue_true" if keep else "ack_requeue_false",
            "encoding": "base64", "truncate": 1_000_000})

    def publish(self, queue, message, back=False):
        """To queue only (the default exchange routes by queue name); whether it got there.

        back: to the dead-letter queue it was taken from, still saying where it died.
        """
        properties = {k: v for k, v in message["properties"].items()
                      if k not in ("user_id", "expiration", "headers")}
        headers = {k: v for k, v in message["properties"].get("headers", {}).items()
                   if not k.startswith(("x-death", "x-first-death", "x-last-death"))}
        if back:
            d = describe(message)
            headers.update({"x-first-death-queue": d["queue"], "x-first-death-reason": d["reason"]})
        else:
            headers["x-reprocessed-from"] = message["dead_letter_queue"]
        properties["headers"] = headers
        result = self.call("POST", f"/exchanges/{VHOST}/amq.default/publish", {
            "properties": properties, "routing_key": queue,
            "payload": message["payload"], "payload_encoding": message["payload_encoding"]})
        return bool(result and result.get("routed"))


def dead_letter_queue(service):
    if service not in SERVICES:
        sys.exit(f"Unknown service {service}: one of {', '.join(SERVICES)}")
    return f"{service}.dead-letter"


def describe(message):
    """Where a dead message came from and what it is."""
    headers = message["properties"].get("headers", {})
    deaths = headers.get("x-death") or [{}]
    death = deaths[0]
    queue = death.get("queue") or headers.get("x-first-death-queue")
    reason = death.get("reason") or headers.get("x-first-death-reason")
    body = base64.b64decode(message["payload"]).decode(errors="replace")
    command = f"{headers.get('x-command-type')} from {headers.get('x-sender')}"
    kind = "command" if queue and queue.endswith(".commands") else "event"
    what = command
    if kind == "event":
        try:
            event = json.loads(body)
            what = f"{event.get('type')} {event.get('key')} (version {event.get('version')})"
        except ValueError:
            what = "not JSON: " + body[:80]
    return {"kind": kind, "queue": queue, "reason": reason, "count": death.get("count", 1),
            "time": death.get("time"), "what": what, "correlation": headers.get("x-correlation-id"),
            "reprocessed": headers.get("x-reprocessed-from") is not None, "body": body}


def show_time(value):
    return time.strftime("%Y-%m-%d %H:%M:%S", time.gmtime(value)) + "Z" if isinstance(value, (int, float)) else "?"


def cmd_list(api, args):
    for service in args.services or SERVICES:
        queue = api.queue(dead_letter_queue(service))
        print(f"{queue['name']:<34} {queue.get('messages', 0):>5} messages")


def cmd_show(api, args):
    queue = dead_letter_queue(args.service)
    messages = api.take(queue, args.n, keep=True)
    if not messages:
        print(f"{queue} is empty")
    for i, message in enumerate(messages, 1):
        d = describe(message)
        print(f"{i}. {d['kind']} {d['what']}")
        print(f"   from {d['queue']}, {d['reason']} at {show_time(d['time'])}"
              f"{', sent back before' if d['reprocessed'] else ''}"
              f"{', correlation ' + d['correlation'] if d['correlation'] else ''}")
        if args.body:
            print("   " + d["body"][:2000])


def cmd_reprocess(api, args):
    queue = dead_letter_queue(args.service)
    messages = [dict(m, dead_letter_queue=queue) for m in api.take(queue, args.n, keep=False)]
    if not messages:
        print(f"{queue} is empty")
        return
    backup = DEPLOY / ".dead-letters" / f"{time.strftime('%Y%m%dT%H%M%S')}-{queue}-{os.getpid()}"
    backup.mkdir(parents=True)
    for i, message in enumerate(messages, 1):
        (backup / f"{i:04}.json").write_text(json.dumps(message, indent=2))
    sent = kept = 0
    for message in messages:
        d = describe(message)
        if d["kind"] == "event" and d["queue"] and api.publish(d["queue"], message):
            sent += 1
            print(f"sent back to {d['queue']}: {d['what']}")
        else:
            api.publish(queue, message, back=True)  # a command, or its queue is gone: back where it was
            kept += 1
            print(f"kept in {queue}: {d['kind']} {d['what']}"
                  + ("" if d["kind"] == "command" else f" ({d['queue']} does not exist)"))
    print(f"{sent} sent back, {kept} kept; copies in {backup}")


def cmd_discard(api, args):
    queue = dead_letter_queue(args.service)
    api.call("DELETE", f"/queues/{VHOST}/{urllib.parse.quote(queue, safe='')}/contents")
    print(f"{queue} emptied")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    p = commands.add_parser("list")
    p.add_argument("services", nargs="*")
    p.set_defaults(run=cmd_list)
    p = commands.add_parser("show")
    p.add_argument("service")
    p.add_argument("-n", type=int, default=20)
    p.add_argument("--body", action="store_true", help="print each message's body too")
    p.set_defaults(run=cmd_show)
    p = commands.add_parser("reprocess")
    p.add_argument("service")
    p.add_argument("-n", type=int, default=10_000, help="at most N messages")
    p.set_defaults(run=cmd_reprocess)
    p = commands.add_parser("discard")
    p.add_argument("service")
    p.set_defaults(run=cmd_discard)
    args = parser.parse_args()
    args.run(Api(), args)


if __name__ == "__main__":
    main()
