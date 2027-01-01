#!/usr/bin/env python3
"""UCI smoke test for the packaged duckchess-gm(.exe)."""

import os
import queue
import shlex
import subprocess
import sys
import threading
import time

EXE = sys.argv[1] if len(sys.argv) > 1 else "duckchess-gm.exe"


def main() -> None:
    cmd = [EXE] if os.path.isfile(EXE) else shlex.split(EXE)
    proc = subprocess.Popen(
        cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT, text=True, bufsize=1, encoding="utf-8", errors="replace",
    )
    lines: "queue.Queue[str]" = queue.Queue()
    assert proc.stdin is not None and proc.stdout is not None

    def drain() -> None:
        try:
            for line in proc.stdout:
                lines.put(line.rstrip("\r\n"))
        except Exception:
            pass

    threading.Thread(target=drain, daemon=True).start()
    collected = []

    def wait_for(marker: str, timeout_s: float) -> None:
        end = time.monotonic() + timeout_s
        while time.monotonic() < end:
            try:
                line = lines.get(timeout=max(0.05, end - time.monotonic()))
            except queue.Empty:
                break
            collected.append(line)
            if marker in line:
                return
        raise AssertionError(f"Timed out waiting for '{marker}'. Got:\n" + "\n".join(collected))

    try:
        for cmd_str, marker in [
            ("uci", "uciok"),
            ("isready", "readyok"),
            ("setoption name EngineKind value human_gm", None),
            ("position startpos", None),
            ("go movetime 300", "bestmove "),
        ]:
            proc.stdin.write(cmd_str + "\n")
            proc.stdin.flush()
            if marker:
                wait_for(marker, 20.0)
        proc.stdin.write("quit\n")
        proc.stdin.flush()
        proc.wait(timeout=10)
    finally:
        if proc.poll() is None:
            proc.kill()

    out = "\n".join(collected)
    print(out)
    print("UCI SMOKE TEST PASSED")


if __name__ == "__main__":
    main()
