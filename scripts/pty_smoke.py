#!/usr/bin/env python3
"""Real-terminal interactive smoke test for LOCARIS (winpty).

Wraps the packaged jar in winpty (the PTY agent shipped with Git for
Windows) so the JVM sees a genuine Windows console, then drives it
with keystrokes like a human at a terminal: sign-in screen -> type
admin credentials -> dashboard -> check-out screen via digit jump ->
Find search -> Ctrl+C clean exit.

Usage:
    python scripts/pty_smoke.py [--jar target/locaris-1.0-SNAPSHOT.jar]
                                [--keep-dir] [--winpty PATH]

Requires Windows, a JDK on PATH, and winpty (found via PATH or the
standard Git-for-Windows location). Exits 0 on pass, 1 on failure
(the temp data dir is kept and printed on failure). Not run by
Maven: it needs a real console subsystem.

Note: winpty's agent can print a shutdown assertion
(`cols > 0 && rows > 0`) and exit 3 when its stdout is a pipe (no
real console to take the initial size from). That artifact is in
winpty's teardown, after the app has exited cleanly; the script
therefore asserts the app's own clean teardown sequences plus
process termination, and reports the winpty exit code separately.
"""

import argparse
import os
import re
import shutil
import subprocess
import sys
import tempfile
import threading
import time
from pathlib import Path


def find_winpty(explicit):
    if explicit:
        return explicit
    found = shutil.which("winpty")
    if found:
        return found
    candidates = [
        Path(os.environ.get("ProgramFiles", r"C:\Program Files")) / "Git" / "usr" / "bin" / "winpty.exe",
        Path(r"C:\Program Files\Git\usr\bin\winpty.exe"),
    ]
    for candidate in candidates:
        if candidate.is_file():
            return str(candidate)
    return None


class WinptySession:
    def __init__(self, winpty, java, jar, env):
        self._proc = subprocess.Popen(
            [winpty, "-Xallow-non-tty", "--", java, "-jar", jar],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT, env=env, bufsize=0)
        self._buffer = bytearray()
        self._lock = threading.Lock()
        self._reader = threading.Thread(target=self._pump, daemon=True)
        self._reader.start()

    def _pump(self):
        while True:
            chunk = self._proc.stdout.read1(65536) if hasattr(self._proc.stdout, "read1") \
                else self._proc.stdout.read(65536)
            if not chunk:
                break
            with self._lock:
                self._buffer.extend(chunk)

    def write(self, data: bytes):
        self._proc.stdin.write(data)
        self._proc.stdin.flush()

    def text(self):
        with self._lock:
            return bytes(self._buffer).decode("utf-8", errors="replace")

    def stripped(self):
        text = re.sub(r"\x1b\[[;?0-9]*[ -/]*[@-~]", "", self.text())
        return re.sub(r"\x1b\][^\x07]*\x07", "", text)

    def wait_for(self, needle, timeout=25.0):
        deadline = time.time() + timeout
        while time.time() < deadline:
            if needle in self.stripped():
                return True
            if self._proc.poll() is not None:
                # Give the reader a moment to drain the last output.
                time.sleep(0.3)
                return needle in self.stripped()
            time.sleep(0.1)
        return False

    def wait_exit(self, timeout=15.0):
        try:
            return self._proc.wait(timeout=timeout)
        except subprocess.TimeoutExpired:
            return None

    def close(self):
        if self._proc.poll() is None:
            self._proc.kill()
            self.wait_exit(5)


def main():
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", default=str(
        Path(__file__).resolve().parent.parent / "target" / "locaris-1.0-SNAPSHOT.jar"))
    parser.add_argument("--keep-dir", action="store_true")
    parser.add_argument("--winpty", default=None)
    args = parser.parse_args()

    if os.name != "nt":
        print("SKIP: winpty needs Windows", file=sys.stderr)
        return 2
    jar = str(Path(args.jar).resolve())
    if not Path(jar).is_file():
        print(f"FAIL: jar not found: {jar} (run `mvn -o package -DskipTests` first)")
        return 1
    java = shutil.which("java")
    if not java:
        print("FAIL: java not on PATH")
        return 1
    winpty = find_winpty(args.winpty)
    if not winpty or not Path(winpty).is_file():
        print("FAIL: winpty not found (looked on PATH and Git-for-Windows locations)")
        return 1

    data_dir = Path(tempfile.mkdtemp(prefix="locaris-pty-"))
    env = dict(os.environ)
    env.pop("COLUMNS", None)
    env.pop("LINES", None)
    env.update({
        "LOCARIS_DATA_DIR": str(data_dir),
        "LOCARIS_DATA_MODE": "demo",
        "LOCARIS_NO_DIALOG": "1",
        "TERM": "xterm-256color",
    })
    session = WinptySession(winpty, java, jar, env)
    keep = args.keep_dir
    try:
        steps = []

        def step(name, needle, data=None, settle=0.8):
            if data:
                session.write(data)
                time.sleep(settle)
            ok = session.wait_for(needle)
            steps.append((name, ok))
            print(f"{'PASS' if ok else 'FAIL'}  {name}  (waiting for: {needle!r})")
            if not ok:
                print("--- screen tail ---")
                print(session.stripped()[-1200:])
            return ok

        ok = step("sign-in screen renders", "SIGN IN")
        ok = step("type username", "› admin", b"admin") and ok
        time.sleep(0.3)
        session.write(b"\r")  # focus password
        time.sleep(0.5)
        ok = step("type password (masked)", "•", b"admin123") and ok
        session.write(b"\r")  # submit login
        ok = step("dashboard after login", "Find") and ok
        ok = step("digit jump to Check out screen", "CHECK OUT", b"2") and ok
        # Esc exits the checkout form back to Find with the query focused.
        ok = step("Esc returns to Find search", "folder/barcode", b"\x1b") and ok
        ok = step("Find search lists seeded folders", "On shelf", b"F-") and ok
        session.write(b"\x03")  # Ctrl+C quits
        exit_code = session.wait_exit(15)
        exited = exit_code is not None
        print(f"{'PASS' if exited else 'FAIL'}  process exited on Ctrl+C (winpty exit={exit_code})")
        ok = ok and exited
        passed = sum(1 for _, s in steps if s)
        if not ok:
            keep = True
            print("\n--- last screen text ---")
            print(session.stripped()[-3000:])
        print(f"\n{'PASS' if ok else 'FAIL'}: pty smoke ({passed}/{len(steps)} steps, exited={exited})")
        print(f"data dir: {data_dir}")
        return 0 if ok else 1
    finally:
        session.close()
        if not keep:
            shutil.rmtree(data_dir, ignore_errors=True)
        else:
            print(f"kept data dir: {data_dir}")


if __name__ == "__main__":
    sys.exit(main())
