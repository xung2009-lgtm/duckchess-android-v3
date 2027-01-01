"""UCI Stockfish driver + persona analysis pipeline for the PC live overlay."""

from __future__ import annotations

import os
import queue
import shutil
import subprocess
import threading
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Optional

import chess

from .persona import (
    DEFAULT_HUMAN_ELO,
    EngineKind,
    EngineLine,
    MoveSuggestion,
    PersonaResult,
    clamp_human_elo,
    rank,
)

MAX_MULTIPV = 10
MAX_PERSONA_CANDIDATES = 8
MAX_UCI_LINE = 8192


@dataclass
class AnalysisSnapshot:
    fen: str
    best_move: Optional[str]
    best_san: Optional[str]
    evaluation_cp: int
    depth: int
    suggestions: list[MoveSuggestion] = field(default_factory=list)
    engine_label: str = "Stockfish"
    error: str = ""


def resolve_stockfish_path(asset_dir: Optional[Path] = None) -> Optional[str]:
    if asset_dir is not None and asset_dir.is_dir():
        for pattern in ("stockfish*.exe", "stockfish*"):
            for path in sorted(asset_dir.glob(pattern)):
                if path.is_file():
                    return str(path)
    return shutil.which("stockfish") or shutil.which("stockfish.exe")


class StockfishUciClient:
    """Single persistent Stockfish UCI process, usable from one analyzer thread at a time."""

    def __init__(self, executable: Optional[str] = None, asset_dir: Optional[Path] = None):
        self.executable = executable or resolve_stockfish_path(asset_dir)
        self._proc: Optional[subprocess.Popen[str]] = None
        self._lines: "queue.Queue[Optional[str]]" = queue.Queue()
        self._reader: Optional[threading.Thread] = None
        self._lock = threading.RLock()
        self._cache: dict[tuple, AnalysisSnapshot] = {}
        self._cache_order: list[tuple] = []
        self._max_cache = 48
        self.engine_name = "Stockfish"
        self.last_error = ""

    @property
    def available(self) -> bool:
        return bool(self.executable and os.path.isfile(self.executable))

    def start(self) -> bool:
        with self._lock:
            if self._proc is not None and self._proc.poll() is None:
                return True
            if not self.available:
                self.last_error = "Không tìm thấy file stockfish.exe trong thư mục assets"
                return False
            try:
                kwargs = dict(
                    stdin=subprocess.PIPE,
                    stdout=subprocess.PIPE,
                    stderr=subprocess.STDOUT,
                    text=True,
                    encoding="utf-8",
                    errors="replace",
                    bufsize=1,
                )
                if os.name == "nt":
                    si = subprocess.STARTUPINFO()
                    si.dwFlags |= subprocess.STARTF_USESHOWWINDOW
                    si.wShowWindow = 0
                    kwargs["startupinfo"] = si
                    kwargs["creationflags"] = getattr(subprocess, "CREATE_NO_WINDOW", 0)
                self._proc = subprocess.Popen([self.executable], **kwargs)
                self._lines = queue.Queue()
                self._reader = threading.Thread(target=self._drain_stdout, daemon=True)
                self._reader.start()
                self._send("uci")
                deadline = time.monotonic() + 8.0
                while time.monotonic() < deadline:
                    line = self._read_line(deadline)
                    if line is None:
                        break
                    if line.startswith("id name "):
                        self.engine_name = line[len("id name "):].strip()
                    elif line == "uciok":
                        self._send("setoption name Threads value 2")
                        self._send("setoption name Hash value 64")
                        self._ready(8.0)
                        self.last_error = ""
                        return True
                self.close()
                self.last_error = "Stockfish không phản hồi UCI"
                return False
            except Exception as exc:
                self.close()
                self.last_error = str(exc)
                return False

    def _drain_stdout(self) -> None:
        proc = self._proc
        if proc is None or proc.stdout is None:
            return
        try:
            for line in proc.stdout:
                self._lines.put(line.rstrip("\r\n")[:MAX_UCI_LINE])
        except Exception:
            pass
        finally:
            self._lines.put(None)

    def close(self) -> None:
        with self._lock:
            proc = self._proc
            self._proc = None
            if proc is None:
                return
            try:
                if proc.stdin:
                    proc.stdin.write("quit\n")
                    proc.stdin.flush()
            except Exception:
                pass
            try:
                proc.kill()
            except Exception:
                pass
            try:
                proc.wait(timeout=1.0)
            except Exception:
                pass

    def _send(self, cmd: str) -> None:
        proc = self._proc
        if proc is None or proc.stdin is None or proc.poll() is not None:
            raise RuntimeError("Stockfish process unavailable")
        proc.stdin.write(cmd + "\n")
        proc.stdin.flush()

    def _read_line(self, deadline: float) -> Optional[str]:
        # Queue-backed read guarantees deadline enforcement even when the engine is silent.
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            return None
        try:
            return self._lines.get(timeout=remaining)
        except queue.Empty:
            return None

    def _ready(self, timeout_s: float = 4.0) -> bool:
        self._send("isready")
        deadline = time.monotonic() + timeout_s
        while time.monotonic() < deadline:
            line = self._read_line(deadline)
            if line is None:
                return False
            if line.startswith("bestmove "):
                continue
            if line.strip() == "readyok":
                return True
        return False

    def _drain_pending_bestmove(self, timeout_s: float = 2.0) -> None:
        self._send("stop")
        deadline = time.monotonic() + timeout_s
        while time.monotonic() < deadline:
            line = self._read_line(deadline)
            if line is None:
                return
            if line.startswith("bestmove "):
                return

    @staticmethod
    def _parse_info(board: chess.Board, line: str) -> Optional[EngineLine]:
        tokens = line.split()
        if not tokens or tokens[0] != "info" or " pv " not in line:
            return None
        depth = 0
        multipv = 1
        score_cp: Optional[int] = None
        pv_start = -1
        i = 1
        while i < len(tokens):
            tok = tokens[i]
            if tok == "depth" and i + 1 < len(tokens):
                depth = int(tokens[i + 1]) if tokens[i + 1].lstrip("-").isdigit() else depth
                i += 2
            elif tok == "multipv" and i + 1 < len(tokens):
                multipv = int(tokens[i + 1]) if tokens[i + 1].isdigit() else 1
                i += 2
            elif tok == "score" and i + 2 < len(tokens):
                kind, raw = tokens[i + 1], tokens[i + 2]
                if raw.lstrip("-").isdigit():
                    val = int(raw)
                    if kind == "mate":
                        score_cp = 100_000 if val > 0 else (-100_000 if val < 0 else 0)
                    elif kind == "cp":
                        score_cp = val
                i += 3
            elif tok == "pv":
                pv_start = i + 1
                break
            else:
                i += 1
        if pv_start < 0 or pv_start >= len(tokens) or score_cp is None:
            return None
        pv: list[str] = []
        for token in tokens[pv_start:]:
            try:
                chess.Move.from_uci(token)
            except ValueError:
                break
            pv.append(token)
            if len(pv) >= 12:
                break
        if not pv:
            return None
        try:
            move = chess.Move.from_uci(pv[0])
        except ValueError:
            return None
        if move not in board.legal_moves:
            return None
        return EngineLine(
            rank=max(1, min(MAX_MULTIPV, multipv)),
            move=move.uci(),
            san=board.san(move),
            score_cp=score_cp,
            depth=max(0, min(256, depth)),
            pv=pv,
        )

    def analyze(
        self,
        board: chess.Board,
        movetime_ms: int = 400,
        multipv: int = 3,
        elo: Optional[int] = None,
        kind: EngineKind = EngineKind.STOCKFISH,
        human_elo: int = DEFAULT_HUMAN_ELO,
    ) -> AnalysisSnapshot:
        if board.is_game_over():
            return AnalysisSnapshot(board.fen(), None, None, 0, 0, [], "Stockfish")
        resolved_human = clamp_human_elo(human_elo)
        requested_pv = max(1, min(4, multipv))
        clamped_time = max(50, min(30_000, movetime_ms))
        key = (board.fen(), clamped_time, requested_pv, elo, kind, resolved_human)
        cached = self._cache.get(key)
        if cached is not None:
            return cached

        with self._lock:
            if not self.start():
                return AnalysisSnapshot(board.fen(), None, None, 0, 0, [], "Stockfish", self.last_error)
            try:
                self._drain_pending_bestmove()
                if not self._ready(3.0):
                    raise RuntimeError("Stockfish isready timeout")
                if elo is None:
                    self._send("setoption name UCI_LimitStrength value false")
                    self._send("setoption name Skill Level value 20")
                else:
                    self._send("setoption name UCI_LimitStrength value true")
                    self._send(f"setoption name UCI_Elo value {max(1320, min(3190, elo))}")
                engine_pv = requested_pv if kind == EngineKind.STOCKFISH else max(requested_pv, MAX_PERSONA_CANDIDATES)
                engine_pv = min(MAX_MULTIPV, engine_pv, sum(1 for _ in board.legal_moves))
                self._send(f"setoption name MultiPV value {max(1, engine_pv)}")
                self._send(f"position fen {board.fen()}")
                self._send(f"go movetime {clamped_time}")

                lines: dict[int, EngineLine] = {}
                deadline = time.monotonic() + clamped_time / 1000.0 + 4.0
                got_bestmove = False
                while time.monotonic() < deadline:
                    line = self._read_line(deadline)
                    if line is None:
                        break
                    if line.startswith("info "):
                        parsed = self._parse_info(board, line)
                        if parsed is not None:
                            lines[parsed.rank] = parsed
                    elif line.startswith("bestmove "):
                        got_bestmove = True
                        break
                if not lines and not got_bestmove:
                    raise RuntimeError("Stockfish không trả về phân tích")
                ordered = [lines[k] for k in sorted(lines)]
                white_eval = ordered[0].white_cp(board) if ordered else 0
                persona: Optional[PersonaResult] = rank(
                    board, ordered, kind, resolved_human, requested_pv, white_eval_cp=white_eval
                )
                if persona is not None:
                    snap = AnalysisSnapshot(
                        fen=board.fen(),
                        best_move=persona.best_move,
                        best_san=persona.best_san,
                        evaluation_cp=persona.evaluation_cp,
                        depth=persona.depth,
                        suggestions=persona.suggestions,
                        engine_label=persona.label,
                    )
                else:
                    best_score = relative_side_cp(board, ordered[0]) if ordered else 0
                    suggestions: list[MoveSuggestion] = []
                    for idx, item in enumerate(ordered[:requested_pv]):
                        loss = max(0, best_score - relative_side_cp(board, item))
                        if idx > 0 and loss > 100:
                            continue
                        suggestions.append(
                            MoveSuggestion(
                                move=item.move,
                                san=item.san,
                                category="BEST",
                                eval_cp=item.white_cp(board),
                                depth=item.depth,
                                loss_cp=loss,
                                reason="Stockfish NNUE",
                            )
                        )
                    snap = AnalysisSnapshot(
                        fen=board.fen(),
                        best_move=suggestions[0].move if suggestions else None,
                        best_san=suggestions[0].san if suggestions else None,
                        evaluation_cp=white_eval,
                        depth=ordered[0].depth if ordered else 0,
                        suggestions=suggestions,
                        engine_label=kind.model_label(resolved_human),
                    )
                self._cache_put(key, snap)
                return snap
            except Exception as exc:
                self.close()
                return AnalysisSnapshot(board.fen(), None, None, 0, 0, [], "Lỗi", str(exc))

    def _cache_put(self, key: tuple, snap: AnalysisSnapshot) -> None:
        if key in self._cache:
            self._cache_order.remove(key)
        self._cache[key] = snap
        self._cache_order.append(key)
        while len(self._cache_order) > self._max_cache:
            old = self._cache_order.pop(0)
            self._cache.pop(old, None)


def relative_side_cp(board: chess.Board, line: EngineLine) -> int:
    return line.score_cp
