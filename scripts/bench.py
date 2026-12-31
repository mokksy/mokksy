#!/usr/bin/env python3
"""Benchmarks of the `mokksy` server, run by hand: `make bench`, or with a second binary to compare:
`make bench BASELINE=/path/to/other/mokksy`.

Needs only Python and `ab` (ApacheBench; preinstalled on macOS, `apache2-utils` on Debian). It reports the server's
CPU time, not requests per second, because `ab` is slower than the server and would be what is measured.
"""

import http.client
import json
import os
import shutil
import subprocess
import sys
import time
from statistics import median

ROUNDS = 3
REQUESTS = 60_000
JOURNALED = 99_000  # fills the journal: the default byte limit drops the oldest
BODY = "y" * 1_000_000


class Server:
    def __init__(self, binary):
        env = {k: v for k, v in os.environ.items() if not k.startswith("MOKKSY_")}
        command = [binary, "--port", "0", "--quiet"]
        self.process = subprocess.Popen(command, stdout=subprocess.PIPE, env=env, text=True)
        self.port = int(self.process.stdout.readline().rsplit(":", 1)[1])

    def call(self, path, body):
        connection = http.client.HTTPConnection("127.0.0.1", self.port, timeout=30)
        connection.request("POST", path, json.dumps(body), {"content-type": "application/json"})
        response = connection.getresponse()
        reply = response.read()
        connection.close()
        return response.status, reply

    def stub(self, path, **fields):
        """Registers a stub; False if the server is too old for webhooks."""
        respond = {"kind": "raw", "body": "ok"}
        status, reply = self.call("/__mokksy/stubs", {"path": path, "reply": respond, **fields})
        if status == 400 and b"unknown field `reply`" in reply:  # a BASELINE from before the rename
            status, reply = self.call("/__mokksy/stubs", {"path": path, "respond": respond, **fields})
        if status != 201 and b"unknown field `then`" not in reply:
            sys.exit(f"stub refused: {reply.decode()}")
        return status == 201

    def load(self, path, requests):
        url = f"http://127.0.0.1:{self.port}{path}"
        command = ["ab", "-k", "-q", "-n", str(requests), "-c", "32", url]
        out = subprocess.run(command, capture_output=True, text=True, check=True).stdout
        if "Failed requests:        0" not in out or "Non-2xx" in out:
            sys.exit(f"requests failed:\n{out}")

    def stop(self):
        """Ends the server; returns its CPU seconds and peak memory in MB."""
        self.process.terminate()
        _, _, usage = os.wait4(self.process.pid, 0)
        self.process.returncode = 0
        self.process.stdout.close()
        return usage.ru_utime + usage.ru_stime, usage.ru_maxrss / (1 << 20 if sys.platform == "darwin" else 1 << 10)


def webhook(sink, **fields):
    return {"action": "webhook", "url": f"http://127.0.0.1:{sink.port}/hook", **fields}


def request_cpu(binary, _):
    """CPU per request (us)"""
    server = Server(binary)
    server.stub("/x")
    server.load("/x", REQUESTS)
    return server.stop()[0] / REQUESTS * 1e6


def webhook_cpu(binary, sink):
    """CPU per request that sends a webhook (us)"""
    server = Server(binary)
    supported = server.stub("/x", then=[webhook(sink, data={"a": 1})])
    if supported:
        server.load("/x", REQUESTS)
        time.sleep(0.5)  # the last deliveries
    cpu = server.stop()[0]
    return cpu / REQUESTS * 1e6 if supported else None


def register_time(binary, _):
    """Register a stub with an id, 99k journal entries (ms)"""
    server = Server(binary)
    server.stub("/x")
    server.load("/x", JOURNALED)
    times = []
    for i in range(100):
        start = time.perf_counter()
        server.stub(f"/{i}", id=str(i))
        times.append(time.perf_counter() - start)
    server.stop()
    return median(times) * 1e3


def waiting_memory(binary, sink):
    """Peak memory, 1000 waiting webhooks of 1 MB (MB)"""
    server = Server(binary)
    supported = server.stub("/x", then=[webhook(sink, data=BODY, delayMs=600_000)])
    if supported:
        server.load("/x", 1000)
    peak = server.stop()[1]
    return peak if supported else None


def main():
    if not shutil.which("ab"):
        sys.exit("`ab` (ApacheBench) not found; on Debian install apache2-utils")
    binaries = sys.argv[1:]
    if not binaries:
        sys.exit("usage: bench.py MOKKSY_BINARY [BASELINE_BINARY]")
    sink = Server(binaries[0])
    sink.stub("/hook")
    try:
        for benchmark in (request_cpu, webhook_cpu, register_time, waiting_memory):
            # binaries take turns, so a busy moment does not hit only one of them
            rounds = [[benchmark(binary, sink) for binary in binaries] for _ in range(ROUNDS)]
            print(benchmark.__doc__)
            for binary, values in zip(binaries, zip(*rounds)):
                text = "n/a" if None in values else f"{median(values):8.2f}  ({min(values):.2f}-{max(values):.2f})"
                print(f"  {text:32} {binary}", flush=True)
    finally:
        sink.stop()


if __name__ == "__main__":
    main()
