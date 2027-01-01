"""Pure-Python port of the Android app's 4 engine personalities (no Qt/UI dependencies)."""

from __future__ import annotations

import math
from dataclasses import dataclass, field
from enum import Enum
from typing import Iterable, Optional

import chess

PIECE_VALUES = {"p": 1.0, "n": 3.0, "b": 3.1, "r": 5.0, "q": 9.0, "k": 0.0}
MIN_HUMAN_ELO = 1100
MAX_HUMAN_ELO = 1900
HUMAN_ELO_STEP = 100
DEFAULT_HUMAN_ELO = 1500
MAX_PERSONA_SUGGESTIONS = 4


class EngineKind(str, Enum):
    STOCKFISH = "stockfish"
    MAIA = "maia"
    ALLIE = "allie"
    HUMAN_GM = "human_gm"

    @property
    def title(self) -> str:
        return {
            EngineKind.STOCKFISH: "Stockfish 19 NNUE",
            EngineKind.MAIA: "Maia · Human-like",
            EngineKind.ALLIE: "Allie · Human-aligned",
            EngineKind.HUMAN_GM: "GM Human · Người siêu hay",
        }[self]

    def uses_human_elo(self) -> bool:
        return self in (EngineKind.MAIA, EngineKind.ALLIE)

    def model_label(self, human_elo: int) -> str:
        if self == EngineKind.STOCKFISH:
            return "Stockfish"
        if self == EngineKind.HUMAN_GM:
            return "GM Human"
        band = ((clamp_human_elo(human_elo) - MIN_HUMAN_ELO) // HUMAN_ELO_STEP) * HUMAN_ELO_STEP + MIN_HUMAN_ELO
        return f"{self.name.title()}-{band}"

    @classmethod
    def from_id(cls, raw: Optional[str]) -> "EngineKind":
        try:
            return cls(raw or "")
        except ValueError:
            return cls.STOCKFISH


def clamp_human_elo(elo: int) -> int:
    stepped = (elo - MIN_HUMAN_ELO) // HUMAN_ELO_STEP
    return min(MAX_HUMAN_ELO, MIN_HUMAN_ELO + max(0, min(8, stepped)) * HUMAN_ELO_STEP)


@dataclass
class EngineLine:
    rank: int
    move: str
    san: str
    score_cp: int          # UCI score from the side to move; mate mapped to +/-100_000
    depth: int = 0
    pv: list[str] = field(default_factory=list)

    def white_cp(self, board: chess.Board) -> int:
        return self.score_cp if board.turn == chess.WHITE else -self.score_cp


@dataclass
class MoveSuggestion:
    move: str
    san: str
    category: str          # BEST | GOOD
    eval_cp: int           # White POV
    depth: int
    loss_cp: int
    reason: str = ""


@dataclass
class PersonaResult:
    suggestions: list[MoveSuggestion]
    best_move: Optional[str]
    best_san: Optional[str]
    evaluation_cp: int     # Stockfish best line, White POV
    depth: int
    label: str


def softmax(logits: list[float], temperature: float) -> list[float]:
    if not logits:
        return []
    t = max(0.05, temperature)
    m = max(logits)
    exps = [math.exp(max(-30.0, (x - m) / t)) for x in logits]
    total = sum(exps)
    if total <= 0.0:
        return [1.0 / len(logits)] * len(logits)
    return [e / total for e in exps]


def stable_hash(text: str) -> int:
    h = 0xCBF29CE484222325
    for byte in text.encode("utf-8"):
        h = ((h ^ byte) * 0x100000001B3) & 0xFFFFFFFFFFFFFFFF
    return h


def relative_cp(board: chess.Board, line: EngineLine) -> float:
    """UCI score relative to the side to move, bounded for ranking."""
    cp = line.score_cp
    if abs(cp) >= 90_000:
        return 2_000.0 if cp > 0 else -2_000.0
    return float(max(-2_000, min(2_000, cp)))


def captured_value_of(board: chess.Board, move: chess.Move) -> float:
    victim = board.piece_at(move.to_square)
    if victim is not None:
        return PIECE_VALUES.get(victim.symbol().lower(), 0.0)
    if board.is_en_passant(move):
        return 1.0
    return 0.0


def hangs_piece_for_nothing(board: chess.Board, move: chess.Move, captured_value: float) -> bool:
    mover_piece = board.piece_at(move.from_square)
    if mover_piece is None:
        return False
    moved_value = PIECE_VALUES.get(mover_piece.symbol().lower(), 0.0)
    if moved_value < 3.0 or captured_value >= moved_value - 0.5:
        return False
    mover_color = board.turn
    board.push(move)
    try:
        defended = board.is_attacked_by(mover_color, move.to_square)
        for reply in board.legal_moves:
            if reply.to_square != move.to_square or not board.is_capture(reply):
                continue
            attacker = board.piece_at(reply.from_square)
            attacker_value = PIECE_VALUES.get(attacker.symbol().lower(), 9.0) if attacker else 9.0
            if not defended or attacker_value < moved_value - 0.5:
                return True
        return False
    finally:
        board.pop()


def human_style_bonus(
    board: chess.Board, line: EngineLine, skill: float, elo: int, position_key: str
) -> float:
    try:
        move = chess.Move.from_uci(line.move)
    except ValueError:
        return 0.0
    if move not in board.legal_moves:
        return 0.0
    piece = board.piece_at(move.from_square)
    if piece is None:
        return 0.0
    kind = piece.symbol().lower()
    mover_is_white = board.turn == chess.WHITE
    from_rank = chess.square_rank(move.from_square)
    to_rank = chess.square_rank(move.to_square)
    from_file = chess.square_file(move.from_square)
    to_file = chess.square_file(move.to_square)
    home_rank = 0 if mover_is_white else 7
    is_opening = board.fullmove_number <= 14
    natural_weight = 1.25 - skill * 0.65
    bonus = 0.0

    if is_opening:
        if kind in ("n", "b") and from_rank == home_rank and abs(to_rank - home_rank) >= 2:
            bonus += (0.45 if kind == "n" else 0.35) * natural_weight
        elif kind == "p":
            central_pawn = (
                from_file in (3, 4)
                and abs(to_rank - from_rank) >= 1
                and ((mover_is_white and to_rank == 3) or (not mover_is_white and to_rank == 4))
            )
            if central_pawn:
                bonus += 0.35 * natural_weight
        elif kind == "k" and abs(to_file - from_file) == 2:
            bonus += 0.60 * natural_weight
        elif kind == "q" and board.fullmove_number <= 8:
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
        if move.promotion == chess.QUEEN:
            bonus += 0.45
        else:
            bonus -= 0.55 * (1.0 - skill)

    if hangs_piece_for_nothing(board, move, captured_value):
        bonus -= 0.85 + 0.90 * skill

    jitter = (stable_hash(f"{position_key}|{line.move}|{elo}") % 1000) / 1000.0 - 0.5
    bonus += jitter * (0.32 * (1.0 - skill) + 0.06)
    return bonus


def is_unnatural_for_gm(board: chess.Board, line: EngineLine) -> bool:
    try:
        move = chess.Move.from_uci(line.move)
    except ValueError:
        return True
    if move not in board.legal_moves:
        return True
    if board.is_check():
        return False  # Forced check evasions are always human.

    piece = board.piece_at(move.from_square)
    if piece is None:
        return True
    kind = piece.symbol().lower()
    mover_is_white = board.turn == chess.WHITE
    from_rank = chess.square_rank(move.from_square)
    to_rank = chess.square_rank(move.to_square)
    from_file = chess.square_file(move.from_square)
    to_file = chess.square_file(move.to_square)
    home_rank = 0 if mover_is_white else 7
    home_pawn_rank = 1 if mover_is_white else 6
    move_no = board.fullmove_number
    captured_value = captured_value_of(board, move)
    gives_check = board.gives_check(move)

    if move.promotion and move.promotion != chess.QUEEN:
        return True
    if kind == "q" and move_no <= 8 and captured_value == 0.0 and not gives_check:
        return True
    if kind == "r" and move_no <= 16 and from_rank == home_rank and captured_value == 0.0 and not gives_check:
        return True
    if kind == "k" and abs(to_file - from_file) != 2 and move_no <= 25 and captured_value == 0.0 and not gives_check:
        return True
    if (
        kind == "p"
        and from_rank == home_pawn_rank
        and abs(to_rank - from_rank) == 2
        and from_file in (0, 1, 6, 7)
        and move_no <= 10
        and captured_value == 0.0
    ):
        return True
    if (kind in ("n", "b") and to_rank == home_rank and move_no <= 12 and captured_value == 0.0 and not gives_check):
        return True
    return hangs_piece_for_nothing(board, move, captured_value)


def _valid_candidates(board: chess.Board, lines: Iterable[EngineLine]) -> list[EngineLine]:
    seen: set[str] = set()
    out: list[EngineLine] = []
    for line in lines:
        if not line.move or line.move in seen:
            continue
        try:
            move = chess.Move.from_uci(line.move)
        except ValueError:
            continue
        if move not in board.legal_moves:
            continue
        seen.add(line.move)
        out.append(line)
    return out


def rank(
    board: chess.Board,
    stockfish_lines: Iterable[EngineLine],
    kind: EngineKind,
    human_elo: int = DEFAULT_HUMAN_ELO,
    limit: int = 3,
    white_eval_cp: Optional[int] = None,
) -> Optional[PersonaResult]:
    """Re-order Stockfish MultiPV candidates according to the selected engine personality."""
    candidates = _valid_candidates(board, stockfish_lines)
    if not candidates or kind == EngineKind.STOCKFISH:
        return None
    limit = max(1, min(MAX_PERSONA_SUGGESTIONS, limit))
    relative = [relative_cp(board, line) for line in candidates]
    best_cp = max(relative)
    best_idx = relative.index(best_cp)
    ref_white_cp = white_eval_cp if white_eval_cp is not None else candidates[best_idx].white_cp(board)
    position_key = board.fen()

    if kind == EngineKind.HUMAN_GM:
        scored_gm = []
        for idx, line in enumerate(candidates):
            gap = max(0.0, best_cp - relative[idx])
            scored_gm.append(
                (line, relative[idx], gap, not is_unnatural_for_gm(board, line),
                 human_style_bonus(board, line, 1.0, 1900, position_key))
            )
        strict = [s for s in scored_gm if s[3] and s[2] <= 95.0]
        if strict:
            pool = strict
        else:
            safe = [s for s in scored_gm if s[2] <= 220.0]
            pool = safe if safe else scored_gm
        pool.sort(key=lambda s: (-(s[1] + 12.0 * max(-1.0, min(1.0, s[4]))), s[0].rank))
        chosen = pool[:limit]
        suggestions = [
            MoveSuggestion(
                move=item[0].move,
                san=item[0].san,
                category="BEST" if index == 0 else "GOOD",
                eval_cp=item[0].white_cp(board),
                depth=2,
                loss_cp=max(0, round(item[2])),
                reason=f"GM Human · nước người tự nhiên · {'ngang máy' if item[2] <= 15 else f'-{round(item[2])}cp'}",
            )
            for index, item in enumerate(chosen)
        ]
        return PersonaResult(
            suggestions=suggestions,
            best_move=suggestions[0].move if suggestions else None,
            best_san=suggestions[0].san if suggestions else None,
            evaluation_cp=ref_white_cp,
            depth=2,
            label=EngineKind.HUMAN_GM.model_label(1900),
        )

    elo = clamp_human_elo(human_elo)
    skill = (elo - MIN_HUMAN_ELO) / float(MAX_HUMAN_ELO - MIN_HUMAN_ELO)
    temperature = 0.55 + (1.0 - skill) * 0.85
    human_logits = []
    for idx, line in enumerate(candidates):
        gap = max(0.0, best_cp - relative[idx])
        quality_term = -gap / (150.0 + (1.0 - skill) * 450.0)
        human_logits.append(quality_term + human_style_bonus(board, line, skill, elo, position_key))
    human_probs = softmax(human_logits, temperature)
    scored = [
        (candidates[i], relative[i], max(0.0, best_cp - relative[i]), human_logits[i], human_probs[i])
        for i in range(len(candidates))
    ]

    is_allie = kind == EngineKind.ALLIE
    if is_allie:
        final_logits = [
            0.62 * (item[3] / temperature) + 0.38 * (-min(2.2, item[2] / 130.0))
            for item in scored
        ]
        final_probs = softmax(final_logits, 1.0)
    else:
        final_probs = softmax([item[3] / temperature for item in scored], 1.0)

    ranked = [
        (scored[i][0], scored[i][1], scored[i][2], final_probs[i], scored[i][0].rank)
        for i in range(len(scored))
    ]
    ranked.sort(key=lambda item: (-item[3], -item[1], item[4]))
    max_gap = 180.0 + (1.0 - skill) * 180.0 if is_allie else 260.0 + (1.0 - skill) * 340.0
    allowed = [item for item in ranked if item[2] <= max_gap]
    chosen = (allowed if allowed else ranked)[:limit]
    model_name = kind.model_label(elo)
    depth = 2 if is_allie else 1

    suggestions = []
    for index, item in enumerate(chosen):
        pct = max(1, min(99, round(item[3] * 100.0)))
        loss = max(0, round(item[2]))
        loss_txt = "ngang máy" if loss == 0 else f"-{loss}cp"
        reason = (
            f"{model_name} · {pct}% người chọn · {loss_txt} (đã lọc sai lầm)"
            if is_allie else f"{model_name} · {pct}% người chọn · {loss_txt}"
        )
        suggestions.append(
            MoveSuggestion(
                move=item[0].move,
                san=item[0].san,
                category="BEST" if index == 0 else "GOOD",
                eval_cp=item[0].white_cp(board),
                depth=depth,
                loss_cp=loss,
                reason=reason,
            )
        )
    return PersonaResult(
        suggestions=suggestions,
        best_move=suggestions[0].move if suggestions else None,
        best_san=suggestions[0].san if suggestions else None,
        evaluation_cp=ref_white_cp,
        depth=depth,
        label=model_name,
    )
