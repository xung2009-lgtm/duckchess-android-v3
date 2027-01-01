#!/usr/bin/env python3
"""
DuckChess GM Human - UCI chess engine for Windows (.exe via PyInstaller).

Wraps the official Stockfish UCI engine and applies the same four analysis
personalities as the Android app (v3.0.4):
  - stockfish : raw Stockfish NNUE search
  - maia      : human-like move policy (Elo 1100..1900)
  - allie     : human-aligned policy + shallow search / blunder guard
  - human_gm  : hard-vetoes computer-looking moves, then picks the strongest
                natural move (within ~1 pawn of Stockfish #1)

Usage with any UCI GUI (Cute Chess, Arena, Nibbler, Banksia):
  Engine: duckchess-gm.exe
  Options: EngineKind (combo), HumanElo (spin), MultiPV, MoveTime,
           UCI_LimitStrength, UCI_Elo, Skill Level, Hash, Threads
"""

import hashlib
import math
import os
import queue
import re
import shutil
import subprocess
import sys
import threading
from dataclasses import dataclass, field
from typing import Dict, List, Optional, Tuple

ENGINE_NAME = "DuckChess GM Human 1.0"
PIECE_VALUES = {"p": 1.0, "n": 3.0, "b": 3.1, "r": 5.0, "q": 9.0, "k": 0.0}
MAX_PERSONA_CANDIDATES = 8
MAX_PERSONA_SUGGESTIONS = 4
MAX_GM_GAP_CP = 95.0
UCI_MOVE_RE = re.compile(r"^[a-h][1-8][a-h][1-8][qrbn]?$")


# ---------------------------------------------------------------------------
# Minimal board model (candidates are legal UCI moves emitted by Stockfish)
# ---------------------------------------------------------------------------

def sq_name(sq: int) -> str:
    return chr(ord("a") + (sq & 7)) + str((sq >> 3) + 1)


def sq_index(name: str) -> int:
    return (int(name[1]) - 1) * 8 + (ord(name[0]) - ord("a"))


@dataclass
class Move:
    from_sq: int
    to_sq: int
    promotion: str = ""

    def uci(self) -> str:
        return sq_name(self.from_sq) + sq_name(self.to_sq) + self.promotion


class Board:
    def __init__(self, board: List[str], white_to_move: bool, castling: str = "-",
                 ep_sq: int = -1, halfmove: int = 0, fullmove: int = 1):
        self.board = board
        self.white_to_move = white_to_move
        self.castling = castling
        self.ep_sq = ep_sq
        self.halfmove = halfmove
        self.fullmove = fullmove

    @classmethod
    def from_fen(cls, fen: str) -> "Board":
        parts = fen.strip().split()
        if len(parts) < 4:
            raise ValueError("invalid FEN")
        rows = parts[0].split("/")
        if len(rows) != 8:
            raise ValueError("invalid FEN rank count")
        board = ["."] * 64
        for r, row in enumerate(rows):
            file = 0
            for ch in row:
                if ch.isdigit():
                    file += int(ch)
                else:
                    board[(7 - r) * 8 + file] = ch
                    file += 1
            if file != 8:
                raise ValueError("invalid FEN file count")
        ep = sq_index(parts[3]) if parts[3] != "-" else -1
        return cls(
            board=board,
            white_to_move=parts[1] == "w",
            castling=parts[2],
            ep_sq=ep,
            halfmove=int(parts[4]) if len(parts) > 4 else 0,
            fullmove=int(parts[5]) if len(parts) > 5 else 1,
        )

    def to_fen(self) -> str:
        rows = []
        for r in range(7, -1, -1):
            row = ""
            empty = 0
            for f in range(8):
                ch = self.board[r * 8 + f]
                if ch == ".":
                    empty += 1
                else:
                    if empty:
                        row += str(empty)
                        empty = 0
                    row += ch
            if empty:
                row += str(empty)
            rows.append(row)
        ep = sq_name(self.ep_sq) if self.ep_sq >= 0 else "-"
        return " ".join([
            "/".join(rows), "w" if self.white_to_move else "b",
            self.castling if self.castling else "-", ep,
            str(self.halfmove), str(self.fullmove),
        ])

    def piece_at(self, sq: int) -> str:
        return self.board[sq]

    def parse_uci(self, token: str) -> Optional[Move]:
        if not UCI_MOVE_RE.match(token):
            return None
        return Move(sq_index(token[:2]), sq_index(token[2:4]), token[4:] if len(token) == 5 else "")

    def is_capture(self, move: Move) -> bool:
        return self.piece_at(move.to_sq) != "." or (
            self.piece_at(move.from_sq).lower() == "p" and move.to_sq == self.ep_sq
        )

    def apply_move(self, move: Move) -> "Board":
        b = self.board[:]
        piece = b[move.from_sq]
        if piece == ".":
            raise ValueError("empty source square")
        captured = b[move.to_sq]

        # En passant
        if piece.lower() == "p" and move.to_sq == self.ep_sq and captured == ".":
            cap_sq = move.to_sq - 8 if piece.isupper() else move.to_sq + 8
            b[cap_sq] = "."

        b[move.from_sq] = "."
        promoted = piece
        if move.promotion:
            promoted = move.promotion.upper() if piece.isupper() else move.promotion.lower()
        b[move.to_sq] = promoted

        # Castling rook shift
        if piece.lower() == "k" and abs((move.to_sq & 7) - (move.from_sq & 7)) == 2:
            rank = move.from_sq & 56
            if move.to_sq > move.from_sq:
                b[rank + 5] = b[rank + 7]
                b[rank + 7] = "."
            else:
                b[rank + 3] = b[rank + 0]
                b[rank + 0] = "."

        castling = self.castling
        if piece.lower() == "k":
            castling = castling.replace("K" if piece.isupper() else "k", "")
            castling = castling.replace("Q" if piece.isupper() else "q", "")
        if piece.lower() == "r" and move.from_sq in (0, 7, 56, 63):
            castling = castling.replace({0: "Q", 7: "K", 56: "q", 63: "k"}[move.from_sq], "")
        if captured.lower() == "r" and move.to_sq in (0, 7, 56, 63):
            castling = castling.replace({0: "Q", 7: "K", 56: "q", 63: "k"}[move.to_sq], "")
        if not castling:
            castling = "-"

        ep = -1
        if piece.lower() == "p" and abs((move.to_sq >> 3) - (move.from_sq >> 3)) == 2:
            ep = (move.from_sq + move.to_sq) // 2

        return Board(
            board=b,
            white_to_move=not self.white_to_move,
            castling=castling,
            ep_sq=ep,
            halfmove=0 if (piece.lower() == "p" or captured != ".") else self.halfmove + 1,
            fullmove=self.fullmove + (0 if self.white_to_move else 1),
        )

    def attackers_of(self, sq: int, by_white: bool) -> List[int]:
        rank, file = sq >> 3, sq & 7
        b = self.board
        own = str.isupper if by_white else str.islower
        out: List[int] = []

        # Pawns
        pawn_rank = rank - 1 if by_white else rank + 1
        if 0 <= pawn_rank <= 7:
            for df in (-1, 1):
                pf = file + df
                if 0 <= pf <= 7:
                    ch = b[pawn_rank * 8 + pf]
                    if ch != "." and own(ch) and ch.lower() == "p":
                        out.append(pawn_rank * 8 + pf)

        # Knights
        for dr, df in ((-2, -1), (-2, 1), (-1, -2), (-1, 2), (1, -2), (1, 2), (2, -1), (2, 1)):
            r, f = rank + dr, file + df
            if 0 <= r <= 7 and 0 <= f <= 7:
                ch = b[r * 8 + f]
                if ch != "." and own(ch) and ch.lower() == "n":
                    out.append(r * 8 + f)

        # King
        for dr in (-1, 0, 1):
            for df in (-1, 0, 1):
                if dr == 0 and df == 0:
                    continue
                r, f = rank + dr, file + df
                if 0 <= r <= 7 and 0 <= f <= 7:
                    ch = b[r * 8 + f]
                    if ch != "." and own(ch) and ch.lower() == "k":
                        out.append(r * 8 + f)

        # Diagonal sliders
        for dr, df in ((-1, -1), (-1, 1), (1, -1), (1, 1)):
            r, f = rank + dr, file + df
            while 0 <= r <= 7 and 0 <= f <= 7:
                ch = b[r * 8 + f]
                if ch != ".":
                    if own(ch) and ch.lower() in ("b", "q"):
                        out.append(r * 8 + f)
                    break
                r += dr
                f += df

        # Orthogonal sliders
        for dr, df in ((-1, 0), (1, 0), (0, -1), (0, 1)):
            r, f = rank + dr, file + df
            while 0 <= r <= 7 and 0 <= f <= 7:
                ch = b[r * 8 + f]
                if ch != ".":
                    if own(ch) and ch.lower() in ("r", "q"):
                        out.append(r * 8 + f)
                    break
                r += dr
                f += df
        return out

    def is_attacked_by(self, sq: int, by_white: bool) -> bool:
        return bool(self.attackers_of(sq, by_white))

    def in_check(self, white: bool) -> bool:
        king = "K" if white else "k"
        for sq, ch in enumerate(self.board):
            if ch == king:
                return self.is_attacked_by(sq, not white)
        return False

    def gives_check(self, move: Move) -> bool:
        return self.apply_move(move).in_check(not self.white_to_move)


# ---------------------------------------------------------------------------
# Persona ranking (exact port of HumanLikeEngineRanker.kt)
# ---------------------------------------------------------------------------

@dataclass
class EngineLine:
    rank: int
    move: str
    san: str
    white_cp: Optional[float]  # White POV in centipawns (mate -> +/-2000)
    depth: int
    pv: List[str]


@dataclass
class Suggestion:
    move: str
    white_cp: Optional[float]
    depth: int
    rank: int
    pv: List[str]
    reason: str


@dataclass
class PersonaResult:
    suggestions: List[Suggestion]
    reference_cp: Optional[float]
    depth: int
    label: str


def clamp_human_elo(elo: int) -> int:
    return max(1100, min(1900, ((elo - 1100) // 100) * 100 + 1100))


def softmax(logits: List[float], temperature: float) -> List[float]:
    if not logits:
        return []
    t = max(0.05, temperature)
    m = max(logits)
    exps = [math.exp(max(-30.0, (x - m) / t)) for x in logits]
    s = sum(exps)
    if s <= 0.0:
        return [1.0 / len(logits)] * len(logits)
    return [x / s for x in exps]


def relative_cp(board: Board, line: EngineLine) -> float:
    if line.white_cp is None:
        return 0.0
    rel = line.white_cp if board.white_to_move else -line.white_cp
    return max(-2000.0, min(2000.0, rel))


def captured_value_of(board: Board, move: Move) -> float:
    ch = board.piece_at(move.to_sq)
    if ch != ".":
        return PIECE_VALUES.get(ch.lower(), 0.0)
    return 1.0 if board.is_capture(move) else 0.0


def hangs_piece_for_nothing(board: Board, move: Move, mover_is_white: bool, captured_value: float) -> bool:
    moved_value = PIECE_VALUES.get(board.piece_at(move.from_sq).lower(), 0.0)
    if moved_value < 3.0 or captured_value >= moved_value - 0.5:
        return False
    after = board.apply_move(move)
    defended = after.is_attacked_by(move.to_sq, mover_is_white)
    for attacker_sq in after.attackers_of(move.to_sq, not mover_is_white):
        attacker_value = PIECE_VALUES.get(after.piece_at(attacker_sq).lower(), 9.0)
        if not defended or attacker_value < moved_value - 0.5:
            return True
    return False


def stable_hash(text: str) -> int:
    h = -3750763034362895579  # FNV-1a 64-bit offset basis (signed)
    mask = (1 << 64) - 1
    for byte in text.encode("utf-8"):
        h = ((h ^ byte) * 1099511628211) & mask
    if h >= (1 << 63):
        h -= (1 << 64)
    return abs(h) if h != -(1 << 63) else 0


def human_style_bonus(board: Board, line: EngineLine, skill: float, elo: int, position_key: str) -> float:
    move = board.parse_uci(line.move)
    if move is None:
        return 0.0
    piece = board.piece_at(move.from_sq)
    if piece == ".":
        return 0.0
    kind = piece.lower()
    mover_is_white = board.white_to_move
    from_rank, to_rank = move.from_sq >> 3, move.to_sq >> 3
    from_file, to_file = move.from_sq & 7, move.to_sq & 7
    home_rank = 0 if mover_is_white else 7
    is_opening = board.fullmove <= 14
    natural_weight = 1.25 - skill * 0.65
    bonus = 0.0

    if is_opening:
        if kind in ("n", "b") and from_rank == home_rank and abs(to_rank - home_rank) >= 2:
            bonus += (0.45 if kind == "n" else 0.35) * natural_weight
        elif kind == "p":
            central = (from_file in (3, 4) and abs(to_rank - from_rank) >= 1 and
                       ((mover_is_white and to_rank == 3) or (not mover_is_white and to_rank == 4)))
            if central:
                bonus += 0.35 * natural_weight
        elif kind == "k" and abs(to_file - from_file) == 2:
            bonus += 0.60 * natural_weight
        elif kind == "q" and board.fullmove <= 8:
            bonus -= 0.50 * natural_weight
        elif kind == "r" and abs(to_file - from_file) != 2:
            bonus -= 0.25 * natural_weight

    captured_value = captured_value_of(board, move)
    moved_value = PIECE_VALUES.get(kind, 0.0)
    if captured_value > 0.0:
        if captured_value > moved_value:
            bonus += 0.45 + 0.20 * (1.0 - skill)
        elif captured_value >= moved_value - 0.5:
            bonus += 0.18 + 0.15 * (1.0 - skill)
        else:
            bonus -= 0.15
    if board.gives_check(move):
        bonus += 0.18 + 0.14 * (1.0 - skill)
    if move.promotion:
        if move.promotion.lower() == "q":
            bonus += 0.45
        else:
            bonus -= 0.55 * (1.0 - skill)

    if hangs_piece_for_nothing(board, move, mover_is_white, captured_value):
        bonus -= 0.85 + 0.90 * skill
    jitter = (stable_hash(f"{position_key}|{line.move}|{elo}") % 1000) / 1000.0 - 0.5
    bonus += jitter * (0.32 * (1.0 - skill) + 0.06)
    return bonus


def is_unnatural_for_gm(board: Board, line: EngineLine) -> bool:
    move = board.parse_uci(line.move)
    if move is None:
        return True
    if board.in_check(board.white_to_move):
        return False
    piece = board.piece_at(move.from_sq)
    kind = piece.lower()
    mover_is_white = board.white_to_move
    from_rank, to_rank = move.from_sq >> 3, move.to_sq >> 3
    from_file, to_file = move.from_sq & 7, move.to_sq & 7
    home_rank = 0 if mover_is_white else 7
    home_pawn_rank = 1 if mover_is_white else 6
    move_no = board.fullmove
    captured_value = captured_value_of(board, move)
    gives_check = board.gives_check(move)

    if move.promotion and move.promotion.lower() != "q":
        return True
    if kind == "q" and move_no <= 8 and captured_value == 0.0 and not gives_check:
        return True
    if kind == "r" and move_no <= 16 and from_rank == home_rank and captured_value == 0.0 and not gives_check:
        return True
    if kind == "k" and abs(to_file - from_file) != 2 and move_no <= 25 and captured_value == 0.0 and not gives_check:
        return True
    if (kind == "p" and from_rank == home_pawn_rank and abs(to_rank - from_rank) == 2 and
            from_file in (0, 1, 6, 7) and move_no <= 10 and captured_value == 0.0):
        return True
    if (kind in ("n", "b") and to_rank == home_rank and move_no <= 12 and
            captured_value == 0.0 and not gives_check):
        return True
    return hangs_piece_for_nothing(board, move, mover_is_white, captured_value)


def valid_candidates(board: Board, stockfish_lines: List[EngineLine]) -> List[EngineLine]:
    out = []
    seen = set()
    for line in stockfish_lines:
        if not line.move or line.move in seen:
            continue
        mv = board.parse_uci(line.move)
        if mv is None or mv.from_sq < 0 or mv.from_sq > 63 or mv.to_sq < 0 or mv.to_sq > 63:
            continue
        if board.piece_at(mv.from_sq) == "." or board.piece_at(mv.from_sq).isupper() != board.white_to_move:
            continue
        seen.add(line.move)
        out.append(line)
    return out


def rank_human_gm(board: Board, lines: List[EngineLine], limit: int) -> Optional[PersonaResult]:
    candidates = valid_candidates(board, lines)
    if not candidates:
        return None
    scores = [relative_cp(board, ln) for ln in candidates]
    best_cp = max(scores)
    best_idx = scores.index(best_cp)
    key = board.to_fen()

    scored = []
    for idx, line in enumerate(candidates):
        gap = max(0.0, best_cp - scores[idx])
        scored.append({
            "line": line,
            "cp": scores[idx],
            "gap": gap,
            "natural": not is_unnatural_for_gm(board, line),
            "style": human_style_bonus(board, line, skill=1.0, elo=1900, position_key=key),
        })
    strict = [x for x in scored if x["natural"] and x["gap"] <= MAX_GM_GAP_CP]
    if strict:
        pool = strict
    else:
        safe = [x for x in scored if x["gap"] <= 220.0]
        pool = safe if safe else scored
    pool.sort(key=lambda x: (x["cp"] + 12.0 * max(-1.0, min(1.0, x["style"])), -x["line"].rank), reverse=True)
    chosen = pool[:max(1, min(MAX_PERSONA_SUGGESTIONS, limit))]
    suggestions = []
    for i, item in enumerate(chosen):
        loss = max(0, round(item["gap"]))
        reason = "GM Human · nước người tự nhiên · " + ("ngang máy" if loss <= 15 else f"-{loss}cp")
        suggestions.append(Suggestion(
            move=item["line"].move, white_cp=item["line"].white_cp, depth=2,
            rank=i + 1, pv=item["line"].pv, reason=reason,
        ))
    return PersonaResult(
        suggestions=suggestions,
        reference_cp=candidates[best_idx].white_cp,
        depth=2,
        label="GM Human",
    )


def rank_persona(board: Board, lines: List[EngineLine], kind: str, human_elo: int, limit: int) -> Optional[PersonaResult]:
    if kind == "human_gm":
        return rank_human_gm(board, lines, limit)
    if kind == "stockfish" or not lines:
        return None
    elo = clamp_human_elo(human_elo)
    skill = (elo - 1100) / 800.0
    candidates = valid_candidates(board, lines)
    if not candidates:
        return None
    scores = [relative_cp(board, ln) for ln in candidates]
    best_cp = max(scores)
    temperature = 0.55 + (1.0 - skill) * 0.85
    key = board.to_fen()
    human_logits = []
    for idx, line in enumerate(candidates):
        gap = max(0.0, best_cp - scores[idx])
        quality = -gap / (150.0 + (1.0 - skill) * 450.0)
        style = human_style_bonus(board, line, skill, elo, key)
        human_logits.append(quality + style)
    human_probs = softmax(human_logits, temperature)

    is_allie = kind == "allie"
    final_logits = human_logits[:] if not is_allie else [
        0.62 * (human_logits[i] / temperature) + 0.38 * (-min(2.2, max(0.0, best_cp - scores[i]) / 130.0))
        for i in range(len(candidates))
    ]
    final_probs = softmax(final_logits, 1.0)

    scored = []
    for idx, line in enumerate(candidates):
        gap = max(0.0, best_cp - scores[idx])
        scored.append({"line": line, "cp": scores[idx], "gap": gap, "prob": final_probs[idx]})
    scored.sort(key=lambda x: (x["prob"], x["cp"], -x["line"].rank), reverse=True)

    max_gap = (180.0 + (1.0 - skill) * 180.0) if is_allie else (260.0 + (1.0 - skill) * 340.0)
    allowed = [x for x in scored if x["gap"] <= max_gap]
    chosen = (allowed if allowed else scored)[:max(1, min(MAX_PERSONA_SUGGESTIONS, limit))]
    label = ("Allie-" if is_allie else "Maia-") + str(elo)
    depth = 2 if is_allie else 1
    suggestions = []
    for i, item in enumerate(chosen):
        loss = max(0, round(item["gap"]))
        pct = max(1, min(99, round(item["prob"] * 100)))
        suffix = " (đã lọc sai lầm)" if is_allie else ""
        reason = f"{label} · {pct}% người chọn · " + ("ngang máy" if loss == 0 else f"-{loss}cp") + suffix
        suggestions.append(Suggestion(
            move=item["line"].move, white_cp=item["line"].white_cp, depth=depth,
            rank=i + 1, pv=item["line"].pv, reason=reason,
        ))
    return PersonaResult(
        suggestions=suggestions,
        reference_cp=candidates[scores.index(best_cp)].white_cp,
        depth=depth,
        label=label,
    )


# ---------------------------------------------------------------------------
# UCI driver
# ---------------------------------------------------------------------------

def stockfish_executable() -> str:
    candidates = []
    base = getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__)))
    candidates.extend([
        os.path.join(base, "stockfish.exe"),
        os.path.join(base, "stockfish"),
        os.path.join(os.path.dirname(sys.executable), "stockfish.exe"),
        shutil.which("stockfish"),
    ])
    for c in candidates:
        if c and os.path.isfile(c):
            return c
    raise FileNotFoundError("Stockfish binary not found next to duckchess-gm.exe")


class UciEngine:
    def __init__(self):
        self.proc: Optional[subprocess.Popen] = None
        self.reader: Optional[threading.Thread] = None
        self.lines: "queue.Queue[Optional[str]]" = queue.Queue()
        self.lock = threading.Lock()
        self.options: Dict[str, str] = {
            "EngineKind": "human_gm",
            "HumanElo": "1500",
            "MultiPV": "3",
            "MoveTime": "400",
            "UCI_LimitStrength": "false",
            "UCI_Elo": "3190",
            "Skill Level": "20",
            "Hash": "64",
            "Threads": "2",
        }
        self.position_cmd = "position startpos"
        self.generation = 0
        self.stop_event = threading.Event()
        self.worker: Optional[threading.Thread] = None
        self.last_sent_strength: Dict[str, str] = {}

    # --- output ---
    @staticmethod
    def emit(text: str) -> None:
        sys.stdout.write(text + "\n")
        sys.stdout.flush()

    # --- backend lifecycle ---
    def ensure_backend(self) -> None:
        with self.lock:
            if self.proc is not None and self.proc.poll() is None:
                return
            exe = stockfish_executable()
            self.proc = subprocess.Popen(
                [exe], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT, text=True, bufsize=1,
                encoding="utf-8", errors="replace",
            )
            self.reader = threading.Thread(target=self._drain_backend, daemon=True)
            self.reader.start()
            self._send("uci")
            deadline = 6.0
            import time
            end = time.monotonic() + deadline
            while time.monotonic() < end:
                line = self._read(timeout=max(0.05, end - time.monotonic()))
                if line == "uciok":
                    break
            self._send("isready")
            end = time.monotonic() + 12.0
            while time.monotonic() < end:
                line = self._read(timeout=max(0.05, end - time.monotonic()))
                if line == "readyok":
                    break
            self.last_sent_strength.clear()

    def _drain_backend(self) -> None:
        proc = self.proc
        if proc is None or proc.stdout is None:
            return
        try:
            for line in proc.stdout:
                self.lines.put(line.rstrip("\r\n"))
        except Exception:
            pass
        finally:
            self.lines.put(None)

    def _send(self, cmd: str) -> None:
        proc = self.proc
        if proc is None or proc.stdin is None or proc.poll() is not None:
            return
        try:
            proc.stdin.write(cmd + "\n")
            proc.stdin.flush()
        except Exception:
            pass

    def _read(self, timeout: float = 0.1) -> Optional[str]:
        try:
            return self.lines.get(timeout=timeout)
        except queue.Empty:
            return None

    def shutdown(self) -> None:
        self.generation += 1
        self.stop_event.set()
        self._send("quit")
        proc = self.proc
        if proc is not None:
            try:
                proc.wait(timeout=2)
            except Exception:
                try:
                    proc.kill()
                except Exception:
                    pass
            self.proc = None

    # --- UCI command handling ---
    def handle_line(self, raw: str) -> bool:
        line = raw.strip()
        if not line:
            return True
        parts = line.split()
        cmd = parts[0].lower()

        if cmd == "uci":
            self.emit(f"id name {ENGINE_NAME}")
            self.emit("id author DuckChess (Stockfish + GM Human / Maia / Allie)")
            self.emit("option name EngineKind type combo default human_gm var human_gm var stockfish var maia var allie")
            self.emit("option name HumanElo type spin default 1500 min 1100 max 1900")
            self.emit("option name MultiPV type spin default 3 min 1 max 4")
            self.emit("option name MoveTime type spin default 400 min 50 max 30000")
            self.emit("option name UCI_LimitStrength type check default false")
            self.emit("option name UCI_Elo type spin default 3190 min 1320 max 3190")
            self.emit("option name Skill Level type spin default 20 min 0 max 20")
            self.emit("option name Hash type spin default 64 min 16 max 1024")
            self.emit("option name Threads type spin default 2 min 1 max 8")
            self.emit("uciok")
        elif cmd == "isready":
            try:
                self.ensure_backend()
                self.emit("readyok")
            except Exception as exc:
                self.emit(f"info string backend error: {exc}")
                self.emit("readyok")
        elif cmd == "setoption":
            self._set_option(parts[1:])
        elif cmd == "ucinewgame":
            self.generation += 1
            self.stop_event.set()
            self._send("ucinewgame")
        elif cmd == "position":
            self.position_cmd = line
        elif cmd == "go":
            self.stop_event = threading.Event()
            gen = self.generation = self.generation + 1
            self.worker = threading.Thread(target=self._search, args=(parts[1:], gen), daemon=True)
            self.worker.start()
        elif cmd == "stop":
            self.generation += 1
            self.stop_event.set()
            self._send("stop")
        elif cmd == "quit":
            self.shutdown()
            return False
        elif cmd in ("ponderhit", "register", "debug", "setboard"):
            pass
        return True

    def _set_option(self, tokens: List[str]) -> None:
        if len(tokens) < 4 or tokens[0].lower() != "name":
            return
        try:
            val_idx = tokens.index("value")
            name = " ".join(tokens[1:val_idx])
            value = " ".join(tokens[val_idx + 1:])
        except ValueError:
            return
        if name in self.options:
            self.options[name] = value
        if name in ("UCI_LimitStrength", "UCI_Elo", "Skill Level", "Hash", "Threads"):
            self._send(f"setoption name {name} value {value}")
            self.last_sent_strength[name] = value

    def _parse_go(self, tokens: List[str]) -> Tuple[int, Optional[int], Optional[int]]:
        movetime = int(self.options["MoveTime"])
        depth = None
        nodes = None
        for i, tok in enumerate(tokens):
            if tok in ("movetime", "wtime", "btime") and i + 1 < len(tokens):
                try:
                    movetime = int(tokens[i + 1])
                except ValueError:
                    pass
            elif tok == "depth" and i + 1 < len(tokens):
                try:
                    depth = int(tokens[i + 1])
                except ValueError:
                    pass
            elif tok == "nodes" and i + 1 < len(tokens):
                try:
                    nodes = int(tokens[i + 1])
                except ValueError:
                    pass
        return max(50, min(30000, movetime)), depth, nodes

    def _current_board(self) -> Board:
        tokens = self.position_cmd.split()
        fen_idx = tokens.index("fen") + 1 if "fen" in tokens else None
        if fen_idx is not None and fen_idx + 5 < len(tokens):
            fen = " ".join(tokens[fen_idx:fen_idx + 6])
        else:
            fen = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
        board = Board.from_fen(fen)
        if "moves" in tokens:
            mv_idx = tokens.index("moves") + 1
            for tok in tokens[mv_idx:]:
                move = board.parse_uci(tok)
                if move is None:
                    break
                board = board.apply_move(move)
        return board

    def _search(self, go_tokens: List[str], gen: int) -> None:
        try:
            self.ensure_backend()
            kind = self.options["EngineKind"].lower()
            if kind not in ("stockfish", "maia", "allie", "human_gm"):
                kind = "human_gm"
            try:
                human_elo = int(self.options["HumanElo"])
            except ValueError:
                human_elo = 1500
            try:
                multipv = max(1, min(4, int(self.options["MultiPV"])))
            except ValueError:
                multipv = 3
            movetime, depth, nodes = self._parse_go(go_tokens)

            board = self._current_board()
            # Sync strength options once (Stockfish may have restarted).
            for key in ("UCI_LimitStrength", "UCI_Elo", "Skill Level", "Hash", "Threads"):
                if self.last_sent_strength.get(key) != self.options[key]:
                    self._send(f"setoption name {key} value {self.options[key]}")
                    self.last_sent_strength[key] = self.options[key]
            engine_pv = multipv if kind == "stockfish" else max(multipv, MAX_PERSONA_CANDIDATES)
            self._send(f"setoption name MultiPV value {engine_pv}")
            self._send(self.position_cmd)
            go_cmd = f"go movetime {movetime}"
            if depth is not None:
                go_cmd = f"go depth {depth}"
            elif nodes is not None:
                go_cmd = f"go nodes {nodes}"
            self._send(go_cmd)

            import time
            deadline = time.monotonic() + (movetime / 1000.0 if depth is None and nodes is None else 90.0) + 5.0
            lines: Dict[int, EngineLine] = {}
            bestmove_raw = "(none)"
            turn_sign = 1 if board.white_to_move else -1

            while time.monotonic() < deadline and gen == self.generation and not self.stop_event.is_set():
                text = self._read(timeout=0.1)
                if text is None:
                    continue
                if text.startswith("info ") and " pv " in text:
                    parsed = self._parse_info(board, text, turn_sign)
                    if parsed is not None:
                        lines[parsed.rank] = parsed
                elif text.startswith("bestmove "):
                    parts = text.split()
                    if len(parts) >= 2:
                        bestmove_raw = parts[1]
                    break

            if gen != self.generation:
                return
            ordered = [lines[k] for k in sorted(lines.keys())]
            persona = rank_persona(board, ordered, kind, human_elo, multipv)
            if persona is not None and persona.suggestions:
                for s in persona.suggestions:
                    cp_side = s.white_cp if board.white_to_move else (
                        -s.white_cp if s.white_cp is not None else None
                    )
                    pv_tokens = [s.move] + [t for t in s.pv[1:8] if UCI_MOVE_RE.match(t)]
                    score_str = ""
                    if cp_side is not None:
                        if abs(cp_side) >= 1900.0:
                            mate = 1 if cp_side > 0 else -1
                            score_str = f" score mate {mate}"
                        else:
                            score_str = f" score cp {int(round(cp_side))}"
                    ascii_reason = {
                        "human_gm": "GM Human natural move",
                        "maia": "Maia human policy",
                        "allie": "Allie human-aligned hybrid",
                        "stockfish": "Stockfish NNUE",
                    }.get(kind, "persona")
                    self.emit(
                        f"info depth {s.depth} multipv {s.rank}{score_str} "
                        f"string {ascii_reason} pv " + " ".join(pv_tokens)
                    )
                bestmove = persona.suggestions[0].move
            else:
                for rank, ln in enumerate(ordered[:multipv], start=1):
                    cp_side = ln.white_cp if board.white_to_move else (
                        -ln.white_cp if ln.white_cp is not None else None
                    )
                    score_str = f" score cp {int(round(cp_side))}" if cp_side is not None else ""
                    pv_tokens = ln.pv[:8] if ln.pv else [ln.move]
                    self.emit(f"info depth {ln.depth} multipv {rank}{score_str} pv " + " ".join(pv_tokens))
                parsed_best = board.parse_uci(bestmove_raw)
                bestmove = parsed_best.uci() if parsed_best is not None else "(none)"
            self.emit(f"bestmove {bestmove}")
        except Exception as exc:
            self.emit(f"info string search error: {exc}")
            self.emit("bestmove (none)")

    @staticmethod
    def _parse_info(board: Board, line: str, turn_sign: int) -> Optional[EngineLine]:
        tokens = line.split()
        depth = 0
        multipv = 1
        white_cp: Optional[float] = None
        pv_idx = -1
        i = 1
        while i < len(tokens):
            tok = tokens[i]
            if tok == "depth" and i + 1 < len(tokens):
                try:
                    depth = max(0, min(256, int(tokens[i + 1])))
                except ValueError:
                    pass
                i += 2
            elif tok == "multipv" and i + 1 < len(tokens):
                try:
                    multipv = max(1, min(10, int(tokens[i + 1])))
                except ValueError:
                    pass
                i += 2
            elif tok == "score" and i + 2 < len(tokens):
                kind = tokens[i + 1]
                try:
                    val = int(tokens[i + 2])
                    if kind == "mate":
                        white_cp = (100000 - min(9000, abs(val) * 100)) * (1 if val > 0 else -1) * turn_sign
                    elif kind == "cp":
                        white_cp = max(-50000, min(50000, val)) * turn_sign
                except ValueError:
                    pass
                i += 3
            elif tok == "pv":
                pv_idx = i + 1
                break
            else:
                i += 1
        if pv_idx < 0 or pv_idx >= len(tokens):
            return None
        pv = []
        for t in tokens[pv_idx:]:
            if not UCI_MOVE_RE.match(t):
                break
            pv.append(t)
            if len(pv) >= 12:
                break
        if not pv:
            return None
        return EngineLine(rank=multipv, move=pv[0], san=pv[0], white_cp=white_cp, depth=depth, pv=pv)


def main() -> None:
    # Windows consoles default to cp1252, which cannot encode Vietnamese reason strings.
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    engine = UciEngine()
    try:
        for raw in sys.stdin:
            if not engine.handle_line(raw):
                break
    except KeyboardInterrupt:
        pass
    finally:
        engine.shutdown()


if __name__ == "__main__":
    main()
