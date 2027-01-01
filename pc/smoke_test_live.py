#!/usr/bin/env python3
"""Headless smoke test for the PC live overlay assets + Stockfish + persona pipeline."""

import sys
from pathlib import Path

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

import chess

sys.path.insert(0, str(Path(__file__).resolve().parent))
from duckchess_pc.persona import EngineKind
from duckchess_pc.uci import StockfishUciClient
from duckchess_pc.vision import PieceClassifier


def main() -> None:
    assets = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).resolve().parent / "assets"
    clf = PieceClassifier.load(assets)
    assert len(clf.templates) == 12, f"expected 12 piece classes, got {sorted(clf.templates)}"
    assert all(len(v) >= 2 for v in clf.templates.values()), "expected at least 2 themes per piece"
    print(f"Templates OK: {sum(len(v) for v in clf.templates.values())} across {len(clf.templates)} pieces")

    client = StockfishUciClient(asset_dir=assets)
    assert client.available, f"Stockfish missing in {assets}"
    snap = client.analyze(
        chess.Board(), movetime_ms=250, multipv=3,
        elo=None, kind=EngineKind.HUMAN_GM, human_elo=1500,
    )
    assert not snap.error, snap.error
    assert snap.suggestions, "no suggestions"
    assert snap.engine_label == "GM Human", snap.engine_label
    print(f"Analysis OK: {snap.engine_label} -> {snap.best_san} ({snap.suggestions[0].reason})")
    client.close()
    print("LIVE PIPELINE SMOKE TEST PASSED")


if __name__ == "__main__":
    main()
