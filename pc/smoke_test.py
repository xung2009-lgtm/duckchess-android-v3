#!/usr/bin/env python3
"""UCI smoke test for the packaged duckchess-gm(.exe)."""

import os
import shlex
import subprocess
import sys
import time

EXE = sys.argv[1] if len(sys.argv) > 1 else "duckchess-gm.exe"


def main() -> None:
    cmd = [EXE] if os.path.isfile(EXE) else shlex.split(EXE)
    proc = subprocess.Popen(
        cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT, text=True, bufsize=1, encoding="utf-8", errors="replace",
    )
    try:
        assert proc.stdin is not None and proc.stdout is not None
        for cmd in [
            "uci",
            "isready",
            "setoption name EngineKind value human_gm",
            "position startpos",
            "go movetime 300",
        ]:
            proc.stdin.write(cmd + "\n")
            proc.stdin.flush()
            time.sleep(0.2 if cmd != "go movetime 300" else 1.5)
        proc.stdin.write("quit\n")
        proc.stdin.flush()
        out, _ = proc.communicate(timeout=15)
    finally:
        if proc.poll() is None:
            proc.kill()
    print(out)
    assert "uciok" in out, "missing uciok"
    assert "readyok" in out, "missing readyok"
    assert "bestmove " in out, "missing bestmove"
    print("UCI SMOKE TEST PASSED")


if __name__ == "__main__":
    main()
