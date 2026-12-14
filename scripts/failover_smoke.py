#!/usr/bin/env python3
"""Multi-process centralized failover smoke test (packaged jar).

Spawns real `java -jar` master and standby processes (separate JVMs,
separate data dirs), drives them with the wire protocol over TCP:

1. master serves (hello/election), standby replicates records + audit
2. kill the master process (crash simulation)
3. standby promotes itself (epoch bumps), serves replicated data
4. restarted ex-master rejoins as replica without duplicating audit

Usage:
    python scripts/failover_smoke.py [--jar target/locaris-1.0-SNAPSHOT.jar]
                                     [--keep-dir]

Exits 0 on pass, 1 on failure (temp dirs kept + printed on failure).
Not run by Maven: it needs the packaged jar and process control.
"""

import argparse
import hashlib
import json
import os
import shutil
import socket
import subprocess
import sys
import tempfile
import time
from pathlib import Path

TOKEN = "smoke-token"


def free_port(used):
    while True:
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as probe:
            probe.bind(("127.0.0.1", 0))
            port = probe.getsockname()[1]
        if port not in used:
            used.add(port)
            return port


class Client:
    """Minimal wire-protocol client (hello + one request per connection helper)."""

    def __init__(self, port):
        self.port = port
        self.sock = socket.create_connection(("127.0.0.1", port), timeout=5)
        self.file = self.sock.makefile("rwb", buffering=0)

    def close(self):
        try:
            self.file.close()
        except OSError:
            pass
        try:
            self.sock.close()
        except OSError:
            pass

    def hello(self):
        request = {"v": 1, "op": "hello", "nodeId": "pty-smoke",
                   "tokenHash": hashlib.sha256(TOKEN.encode()).hexdigest()}
        self.file.write((json.dumps(request) + "\n").encode())
        line = self.file.readline()
        if not line:
            raise ConnectionError("server closed during hello")
        return json.loads(line)

    def request(self, payload):
        self.file.write((json.dumps(payload) + "\n").encode())
        line = self.file.readline()
        if not line:
            raise ConnectionError("server closed during request")
        return json.loads(line)


def election(port):
    """(role, epoch) via hello, or None when unreachable/refused."""
    try:
        client = Client(port)
    except OSError:
        return None
    try:
        response = client.hello()
        if not response.get("ok"):
            return None
        body = response.get("body") or {}
        return body.get("role"), body.get("epoch", 0)
    except (OSError, ConnectionError, ValueError):
        return None
    finally:
        client.close()


def wait_election(port, predicate, what, timeout=45.0):
    deadline = time.time() + timeout
    last = None
    while time.time() < deadline:
        last = election(port)
        if last is not None and predicate(last):
            return last
        time.sleep(0.25)
    raise AssertionError(f"timed out waiting for {what}; last election probe: {last}")


def spawn(java, jar, env, log_path):
    log = open(log_path, "wb")
    proc = subprocess.Popen([java, "-jar", jar], stdout=log, stderr=subprocess.STDOUT, env=env)
    return proc, log


def main():
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", default=str(
        Path(__file__).resolve().parent.parent / "target" / "locaris-1.0-SNAPSHOT.jar"))
    parser.add_argument("--keep-dir", action="store_true")
    args = parser.parse_args()

    jar = str(Path(args.jar).resolve())
    if not Path(jar).is_file():
        print(f"FAIL: jar not found: {jar} (run `mvn -o package -DskipTests` first)")
        return 1
    java = shutil.which("java")
    if not java:
        print("FAIL: java not on PATH")
        return 1

    used = set()
    port_a, port_b = free_port(used), free_port(used)
    hosts = f"127.0.0.1:{port_a},127.0.0.1:{port_b}"
    root = Path(tempfile.mkdtemp(prefix="locaris-failover-"))
    dir_a = root / "a"
    dir_b = root / "b"
    processes = []
    logs = []
    keep = args.keep_dir
    ok = True

    def step(name, fn):
        nonlocal ok
        try:
            fn()
            print(f"PASS  {name}")
        except Exception as failure:  # noqa: BLE001 - smoke harness reports any failure
            ok = False
            print(f"FAIL  {name}: {failure}")

    def env_for(role, data_dir, node_port, node_id):
        env = dict(os.environ)
        env.pop("COLUMNS", None)
        env.pop("LINES", None)
        env.update({
            "LOCARIS_MODE": "centralized",
            "LOCARIS_CENTRALIZED_ROLE": role,
            "LOCARIS_DATA_DIR": str(data_dir),
            "LOCARIS_DATA_MODE": "production",
            "LOCARIS_NODE_ID": node_id,
            "LOCARIS_NODE_IP": "127.0.0.1",
            "LOCARIS_NODE_PORT": str(node_port),
            "LOCARIS_MASTER_HOSTS": hosts,
            "LOCARIS_MASTER_TOKEN": TOKEN,
            "LOCARIS_FAILOVER_TIMEOUT_MS": "1500",
            "LOCARIS_REPLICATION_INTERVAL_MS": "200",
            "LOCARIS_NO_DIALOG": "1",
            "TERM": "xterm-256color",
        })
        return env

    def write_employees(port, username):
        client = Client(port)
        try:
            assert client.hello().get("ok"), "hello refused"
            body = [{"id": "e1", "username": username}]
            response = client.request(
                {"v": 1, "op": "writeList", "file": "employees.json", "body": body})
            assert response.get("ok"), f"writeList refused: {response}"
        finally:
            client.close()

    def append_audit(port, action):
        client = Client(port)
        try:
            assert client.hello().get("ok"), "hello refused"
            response = client.request({"v": 1, "op": "appendEvent", "body": {
                "action": action, "actor": "failover-smoke",
                "timestamp": "2026-12-14T00:00:00Z"}})
            assert response.get("ok"), f"appendEvent refused: {response}"
        finally:
            client.close()

    def wait_file_contains(path, needle, what, timeout=30.0):
        deadline = time.time() + timeout
        while time.time() < deadline:
            try:
                if needle in path.read_text(encoding="utf-8", errors="replace"):
                    return
            except OSError:
                pass
            time.sleep(0.25)
        raise AssertionError(f"timed out waiting for {what} in {path}")

    master = standby = restarted = None
    epoch_a = epoch_b = None
    try:
        master, log_a = spawn(java, jar, env_for("master", dir_a, port_a, "node-a"), root / "a.log")
        processes.append(master); logs.append(log_a)
        standby, log_b = spawn(java, jar, env_for("standby", dir_b, port_b, "node-b"), root / "b.log")
        processes.append(standby); logs.append(log_b)

        def check_leader():
            nonlocal epoch_a
            _, epoch_a = wait_election(port_a, lambda s: s[0] == "leader", "A leader")
        step("master A serves as leader", check_leader)

        def check_standby():
            wait_election(port_b, lambda s: s[0] == "standby", "B standby listener")
        step("standby B election listener answers role=standby", check_standby)

        step("write record via A", lambda: write_employees(port_a, "smokeadmin"))
        step("B replicates record file", lambda: wait_file_contains(
            dir_b / "records/employees.json", "smokeadmin", "replicated employees"))
        step("append audit via A", lambda: append_audit(port_a, "SMOKE_ONE"))
        step("B replicates audit line", lambda: wait_file_contains(
            dir_b / "events/audit.jsonl", "SMOKE_ONE", "replicated audit"))

        def kill_master():
            master.kill()
            master.wait(timeout=10)
        step("kill master process (crash)", kill_master)

        def check_promotion():
            nonlocal epoch_b
            _, epoch_b = wait_election(
                port_b, lambda s: s[0] == "leader" and s[1] > (epoch_a or 0), "B promoted")
        step("standby B promotes with higher epoch", check_promotion)

        step("write record via promoted B", lambda: write_employees(port_b, "afterfailover"))
        step("promoted B persists write", lambda: wait_file_contains(
            dir_b / "records/employees.json", "afterfailover", "promoted write"))
        step("append audit via promoted B", lambda: append_audit(port_b, "SMOKE_TWO"))

        def restart_a():
            nonlocal restarted
            restarted, log_a2 = spawn(java, jar, env_for("master", dir_a, port_a, "node-a"),
                                      root / "a2.log")
            processes.append(restarted); logs.append(log_a2)
        step("restart ex-master A process", restart_a)

        def check_rejoin():
            wait_election(port_a, lambda s: s[0] == "standby", "A rejoined as standby")
            wait_file_contains(dir_a / "records/employees.json", "afterfailover",
                               "A re-replicated B's write")
            wait_file_contains(dir_a / "events/audit.jsonl", "SMOKE_TWO",
                               "A replicated SMOKE_TWO")
        step("returning A rejoins as replica and catches up", check_rejoin)

        def check_no_dup():
            text = (dir_a / "events/audit.jsonl").read_text(encoding="utf-8", errors="replace")
            assert text.count("SMOKE_ONE") == 1 and text.count("SMOKE_TWO") == 1, \
                f"returning node audit duplicated lines:\n{text}"
        step("returning A audit has no duplicates", check_no_dup)
    finally:
        for proc in processes:
            if proc.poll() is None:
                proc.kill()
                proc.wait(timeout=10)
        for log in logs:
            log.close()
        if not ok:
            keep = True
        if keep:
            print(f"kept work dir: {root}")
            for name in ("a.log", "b.log", "a2.log"):
                path = root / name
                if path.exists():
                    print(f"--- {name} (tail) ---")
                    print(path.read_text(encoding="utf-8", errors="replace")[-1500:])
        else:
            shutil.rmtree(root, ignore_errors=True)
    print(f"\n{'PASS' if ok else 'FAIL'}: multi-process failover smoke")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
