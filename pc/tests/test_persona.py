import chess
import pytest

from duckchess_pc.persona import EngineKind, EngineLine, clamp_human_elo, rank


def lines(*specs):
    out = []
    for rank_no, uci, cp in specs:
        board = chess.Board()
        mv = chess.Move.from_uci(uci)
        out.append(EngineLine(rank_no, uci, board.san(mv), cp, depth=18, pv=[uci]))
    return out


def test_clamp_and_labels():
    assert clamp_human_elo(900) == 1100
    assert clamp_human_elo(1450) == 1400
    assert clamp_human_elo(2200) == 1900
    assert EngineKind.MAIA.model_label(1500) == "Maia-1500"
    assert EngineKind.ALLIE.model_label(2500) == "Allie-1900"
    assert EngineKind.HUMAN_GM.model_label(1500) == "GM Human"
    assert EngineKind.from_id("human_gm") == EngineKind.HUMAN_GM
    assert EngineKind.STOCKFISH.uses_human_elo() is False
    assert EngineKind.MAIA.uses_human_elo() is True


def test_stockfish_returns_none():
    board = chess.Board()
    assert rank(board, lines((1, "e2e4", 25)), EngineKind.STOCKFISH) is None


def test_maia_elo_changes_human_choice():
    board = chess.Board()
    candidates = lines((1, "h2h4", 120), (2, "g1f3", -80), (3, "e2e4", -95))
    low = rank(board, candidates, EngineKind.MAIA, 1100, limit=3)
    high = rank(board, candidates, EngineKind.MAIA, 1900, limit=3)
    assert low is not None and high is not None
    assert low.best_move == "g1f3"
    assert high.best_move == "h2h4"
    assert low.evaluation_cp == 120
    assert low.depth == 1
    assert low.suggestions[0].category == "BEST"


def test_allie_prunes_blunder():
    board = chess.Board()
    candidates = lines((1, "e2e4", 60), (2, "g1f3", 40), (3, "f2f3", -950))
    result = rank(board, candidates, EngineKind.ALLIE, 1500, limit=3)
    assert result is not None
    assert all(s.move != "f2f3" for s in result.suggestions)
    assert result.depth == 2
    assert "đã lọc sai lầm" in result.suggestions[0].reason


def test_human_gm_vetoes_computer_moves_and_picks_strongest_natural():
    board = chess.Board()
    candidates = lines((1, "h2h4", 70), (2, "g1f3", 55), (3, "e2e4", 40), (4, "d2d4", 35))
    result = rank(board, candidates, EngineKind.HUMAN_GM, 1500, limit=3)
    assert result is not None
    assert result.label == "GM Human"
    assert result.best_move == "g1f3"
    assert all(s.move != "h2h4" for s in result.suggestions)
    assert result.evaluation_cp == 70
    assert "nước người tự nhiên" in result.suggestions[0].reason


def test_human_gm_falls_back_to_winning_move():
    board = chess.Board()
    candidates = lines((1, "e2e4", 240), (2, "h2h4", -400), (3, "a2a3", -500))
    result = rank(board, candidates, EngineKind.HUMAN_GM, 1500, limit=2)
    assert result is not None
    assert result.best_move == "e2e4"


def test_ranking_deterministic_and_skips_illegal():
    board = chess.Board()
    candidates = [
        EngineLine(1, "zzzz", "???", 500, 18, ["zzzz"]),
        *lines((2, "e2e4", 25), (3, "d2d4", 20), (4, "g1f3", 10)),
    ]
    a = rank(board, candidates, EngineKind.MAIA, 1500, limit=2)
    b = rank(board, candidates, EngineKind.MAIA, 1500, limit=2)
    assert a is not None and b is not None
    assert [s.move for s in a.suggestions] == [s.move for s in b.suggestions]
    assert len(a.suggestions) == 2
    assert all(s.move != "zzzz" and s.loss_cp >= 0 for s in a.suggestions)
