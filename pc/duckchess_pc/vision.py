"""Screen board localization, piece template recognition and FEN reconstruction."""

from __future__ import annotations

import base64
import io
import json
import os
from dataclasses import dataclass, field
from pathlib import Path
from typing import Optional

import chess
import numpy as np
from PIL import Image

PIECE_CHARS = ("P", "N", "B", "R", "Q", "K", "p", "n", "b", "r", "q", "k")
FEATURE_SIZE = 48


@dataclass
class BoardGeometry:
    left: int
    top: int
    size: int
    white_on_bottom: bool = True

    def square_rect(self, square: int) -> tuple[int, int, int, int]:
        rank, file = divmod(square, 8)
        row = (7 - rank) if self.white_on_bottom else rank
        col = file if self.white_on_bottom else (7 - file)
        cell = self.size / 8.0
        x0 = int(round(self.left + col * cell))
        y0 = int(round(self.top + row * cell))
        x1 = int(round(self.left + (col + 1) * cell))
        y1 = int(round(self.top + (row + 1) * cell))
        return x0, y0, x1, y1

    def screen_to_square(self, row: int, col: int) -> int:
        if not (0 <= row < 8 and 0 <= col < 8):
            return -1
        rank = (7 - row) if self.white_on_bottom else row
        file = col if self.white_on_bottom else (7 - col)
        return rank * 8 + file


@dataclass
class Classification:
    piece: str  # '.' or PNBRQKpnbrqk
    score: float


@dataclass
class PieceClassifier:
    """Theme-independent signed-background-difference template matcher."""
    templates: dict[str, list[np.ndarray]] = field(default_factory=dict)
    threshold: float = 0.42

    @classmethod
    def load(cls, asset_dir: Optional[Path] = None, user_path: Optional[Path] = None) -> "PieceClassifier":
        obj = cls()
        if asset_dir is not None and asset_dir.is_dir():
            root = asset_dir / "pieces"
            if root.is_dir():
                for png in sorted(root.rglob("*.png")):
                    name = png.stem  # e.g. wP_cburnett or bQ_alpha
                    piece = name[:2]
                    if piece in ("wP", "wN", "wB", "wR", "wQ", "wK"):
                        key = piece[1]
                    elif piece in ("bP", "bN", "bB", "bR", "bQ", "bK"):
                        key = piece[1].lower()
                    else:
                        continue
                    try:
                        feat = cls.feature_from_rgba(Image.open(png).convert("RGBA"))
                        obj.templates.setdefault(key, []).append(feat)
                    except Exception:
                        continue
        if user_path is not None and user_path.is_file():
            try:
                data = json.loads(user_path.read_text(encoding="utf-8"))
                for key, items in data.items():
                    if key not in PIECE_CHARS:
                        continue
                    for raw in items:
                        img = Image.open(io.BytesIO(base64.b64decode(raw))).convert("RGBA")
                        obj.templates.setdefault(key, []).append(cls.feature_from_rgba(img))
            except Exception:
                pass
        return obj

    @staticmethod
    def feature_from_rgb(rgb: np.ndarray) -> np.ndarray:
        """Signed luminance difference from square background, normalized."""
        gray = rgb.astype(np.float32).mean(axis=2)
        h, w = gray.shape
        border = np.concatenate(
            [gray[:4, :].ravel(), gray[-4:, :].ravel(), gray[:, :4].ravel(), gray[:, -4:].ravel()]
        )
        bg = float(np.median(border)) if border.size else 128.0
        signed = np.clip((gray - bg) / 128.0, -1.0, 1.0)
        ink = np.abs(signed)
        # Encode both ink strength and polarity (white vs black piece).
        vec = np.concatenate([signed.ravel(), ink.ravel()])
        norm = float(np.linalg.norm(vec))
        return vec / norm if norm > 1e-6 else vec

    @staticmethod
    def feature_from_rgba(img: Image.Image) -> np.ndarray:
        """Render a transparent piece PNG over a neutral square, then extract the same feature."""
        rgba = np.asarray(img.resize((FEATURE_SIZE, FEATURE_SIZE), Image.Resampling.LANCZOS))
        alpha = rgba[:, :, 3:4].astype(np.float32) / 255.0
        color = rgba[:, :, :3].astype(np.float32)
        bg = np.array([184.0, 194.0, 150.0], dtype=np.float32)
        blended = color * alpha + bg * (1.0 - alpha)
        return PieceClassifier.feature_from_rgb(blended)

    def classify(self, crop: Image.Image) -> Classification:
        rgb = np.asarray(crop.convert("RGB").resize((FEATURE_SIZE, FEATURE_SIZE), Image.Resampling.LANCZOS))
        feat = self.feature_from_rgb(rgb)
        best_char = "."
        best_score = -1.0
        for char, variants in self.templates.items():
            for tmpl in variants:
                score = float(np.dot(feat, tmpl))
                if score > best_score:
                    best_score = score
                    best_char = char
        if best_score < self.threshold:
            return Classification(".", best_score)
        return Classification(best_char, best_score)

    def add_user_template(self, piece: str, crop: Image.Image, user_path: Path) -> None:
        if piece not in PIECE_CHARS:
            return
        buf = io.BytesIO()
        crop.convert("RGBA").resize((FEATURE_SIZE, FEATURE_SIZE), Image.Resampling.LANCZOS).save(buf, format="PNG")
        raw = base64.b64encode(buf.getvalue()).decode("ascii")
        data: dict[str, list[str]] = {}
        if user_path.is_file():
            try:
                data = json.loads(user_path.read_text(encoding="utf-8"))
            except Exception:
                data = {}
        items = data.setdefault(piece, [])
        if len(items) >= 12:
            items.pop(0)
        items.append(raw)
        user_path.parent.mkdir(parents=True, exist_ok=True)
        user_path.write_text(json.dumps(data), encoding="utf-8")
        feat = self.feature_from_rgba(Image.open(io.BytesIO(base64.b64decode(raw))).convert("RGBA"))
        self.templates.setdefault(piece, []).append(feat)


def _square_profile(gray: np.ndarray, axis: int) -> np.ndarray:
    band = gray[gray.shape[0] // 3 : 2 * gray.shape[0] // 3, :] if axis == 0 else gray[:, gray.shape[1] // 3 : 2 * gray.shape[1] // 3]
    profile = band.mean(axis=0 if axis == 0 else 1)
    kernel = np.ones(5, dtype=np.float32) / 5.0
    return np.convolve(profile, kernel, mode="same")


def _refine_axis(profile: np.ndarray, rough_start: int, rough_size: int) -> tuple[int, int]:
    """Fit the 8-square alternating light/dark grid inside a rough selection."""
    n = len(profile)
    best_start, best_size, best_err = rough_start, rough_size, float("inf")
    for scale in (0.92, 0.96, 1.0, 1.04, 1.08):
        size = int(round(rough_size * scale))
        if size < 64 or size > n:
            continue
        for delta in range(-max(4, rough_size // 20), max(5, rough_size // 20) + 1, 2):
            start = rough_start + delta
            if start < 0 or start + size > n:
                continue
            step = size / 8.0
            # Average luminance of each of the 8 squares should alternate light/dark.
            means = []
            for k in range(8):
                a = max(0, int(round(start + k * step)) + 2)
                b = min(n, int(round(start + (k + 1) * step)) - 2)
                if b <= a:
                    means = []
                    break
                means.append(float(profile[a:b].mean()))
            if len(means) != 8:
                continue
            diffs = [abs(means[k] - means[k + 1]) for k in range(7)]
            err = -sum(diffs) + 0.05 * sum(abs(means[k] - means[k ^ 1]) for k in range(8))
            if err < best_err:
                best_err, best_start, best_size = err, start, size
    return best_start, best_size


def detect_geometry(full_img: Image.Image, rough_rect: tuple[int, int, int, int]) -> BoardGeometry:
    """Snap a user-dragged rectangle to the exact 8x8 board and infer orientation."""
    x1, y1, x2, y2 = rough_rect
    cx, cy = (x1 + x2) / 2.0, (y1 + y2) / 2.0
    half = max(abs(x2 - x1), abs(y2 - y1)) / 2.0
    half = max(48.0, half)
    left = int(max(0, round(cx - half)))
    top = int(max(0, round(cy - half)))
    size = int(round(half * 2))
    w, h = full_img.size
    right, bottom = min(w, left + size), min(h, top + size)
    left, top = max(0, right - size), max(0, bottom - size)
    crop = full_img.crop((left, top, right, bottom))
    gray = np.asarray(crop.convert("L"), dtype=np.float32)

    hprof = _square_profile(gray, axis=0)
    vprof = _square_profile(gray, axis=1)
    rel_x, size_x = _refine_axis(hprof, 0, crop.width)
    rel_y, size_y = _refine_axis(vprof, 0, crop.height)
    size = max(64, (size_x + size_y) // 2)
    left = max(0, min(w - size, left + (rel_x + rel_y) // 2))
    top = max(0, min(h - size, top + (rel_x + rel_y) // 2))
    geom = BoardGeometry(left, top, size, white_on_bottom=True)

    def square_luma(sq: int) -> float:
        x0, y0, x1, y1 = geom.square_rect(sq)
        region = np.asarray(full_img.crop((x0, y0, x1, y1)).convert("L"), dtype=np.float32)
        return float(np.median(region)) if region.size else 128.0

    # With White at bottom, h1 (sq 7) is light and a1 (sq 0) is dark.
    bottom_right = square_luma(7 if geom.white_on_bottom else 56)
    bottom_left = square_luma(0 if geom.white_on_bottom else 63)
    geom.white_on_bottom = bottom_right >= bottom_left
    return geom


def build_fen_placement(chars: list[str]) -> str:
    ranks = []
    for rank in range(7, -1, -1):
        row = ""
        empty = 0
        for file in range(8):
            ch = chars[rank * 8 + file]
            if ch == ".":
                empty += 1
            else:
                if empty:
                    row += str(empty)
                    empty = 0
                row += ch
        if empty:
            row += str(empty)
        ranks.append(row)
    return "/".join(ranks)


def infer_castling(placement: str, white_on_bottom: bool = True) -> str:
    """Best-effort castling rights from home squares (sufficient for live analysis)."""
    try:
        board = chess.Board(placement + " w - - 0 1")
    except ValueError:
        return "-"
    rights = ""
    if board.piece_at(chess.E1) == chess.Piece(chess.KING, chess.WHITE):
        if board.piece_at(chess.H1) == chess.Piece(chess.ROOK, chess.WHITE):
            rights += "K"
        if board.piece_at(chess.A1) == chess.Piece(chess.ROOK, chess.WHITE):
            rights += "Q"
    if board.piece_at(chess.E8) == chess.Piece(chess.KING, chess.BLACK):
        if board.piece_at(chess.H8) == chess.Piece(chess.ROOK, chess.BLACK):
            rights += "k"
        if board.piece_at(chess.A8) == chess.Piece(chess.ROOK, chess.BLACK):
            rights += "q"
    return rights or "-"


class BoardReader:
    def __init__(self, classifier: PieceClassifier):
        self.classifier = classifier
        self.last_board: Optional[chess.Board] = None
        self.last_confidence = 0.0

    def read(self, img: Image.Image, geom: BoardGeometry) -> tuple[chess.Board, float]:
        chars = ["."] * 64
        scores: list[float] = []
        for sq in range(64):
            x0, y0, x1, y1 = geom.square_rect(sq)
            pad = max(2, (x1 - x0) // 10)
            crop = img.crop((x0 + pad, y0 + pad, max(x0 + pad + 4, x1 - pad), max(y0 + pad + 4, y1 - pad)))
            res = self.classifier.classify(crop)
            chars[sq] = res.piece
            scores.append(max(0.0, min(1.0, res.score)))
        placement = build_fen_placement(chars)
        castling = infer_castling(placement)
        confidence = sum(scores) / 64.0

        # Prefer a legal transition from the last known position to filter misreads.
        try:
            board = chess.Board(f"{placement} w {castling} - 0 1")
        except ValueError:
            board = self.last_board.copy() if self.last_board is not None else chess.Board()
            self.last_confidence = 0.0
            return board, 0.0
        prev = self.last_board
        if prev is not None:
            prev_placement = prev.board_fen()
            diff = [sq for sq in range(64) if prev.piece_at(sq) != board.piece_at(sq)]
            if 1 <= len(diff) <= 4:
                for move in prev.legal_moves:
                    candidate = prev.copy(stack=False)
                    candidate.push(move)
                    if candidate.board_fen() == placement:
                        board = candidate
                        board.halfmove_clock = 0
                        break
                else:
                    board.turn = not prev.turn
                    board.fullmove_number = prev.fullmove_number
            else:
                board.turn = not prev.turn if len(diff) > 4 else prev.turn
        if not board.is_valid():
            if prev is not None:
                board = prev.copy()
            else:
                board = chess.Board()
            confidence = 0.0
        else:
            self.last_board = board.copy(stack=False)
        self.last_confidence = confidence
        return board, confidence

    def reset(self) -> None:
        self.last_board = None
        self.last_confidence = 0.0


def user_template_path() -> Path:
    base = os.environ.get("APPDATA") or str(Path.home())
    return Path(base) / "duckchess_pc" / "user_templates.json"
