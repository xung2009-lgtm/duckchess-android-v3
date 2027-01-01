import chess
from PIL import Image, ImageDraw

from duckchess_pc.vision import BoardGeometry, PieceClassifier, build_fen_placement, detect_geometry, infer_castling


def test_build_fen_placement_and_castling():
    chars = ["."] * 64
    chars[chess.E1] = "K"
    chars[chess.A1] = "R"
    chars[chess.H1] = "R"
    chars[chess.E8] = "k"
    placement = build_fen_placement(chars)
    assert placement == "4k3/8/8/8/8/8/8/R3K2R"
    assert infer_castling(placement) == "KQ"


def test_square_mapping_orientation():
    white_bottom = BoardGeometry(100, 100, 800, white_on_bottom=True)
    black_bottom = BoardGeometry(100, 100, 800, white_on_bottom=False)
    assert white_bottom.screen_to_square(7, 0) == chess.A1
    assert white_bottom.screen_to_square(0, 7) == chess.H8
    assert black_bottom.screen_to_square(0, 7) == chess.A1
    assert black_bottom.screen_to_square(7, 0) == chess.H8
    x0, y0, x1, y1 = white_bottom.square_rect(chess.A1)
    assert x0 == 100 and y0 == 800 and x1 == 200 and y1 == 900


def test_detect_geometry_snaps_to_checkerboard():
    cell = 80
    left, top, size = 120, 90, cell * 8
    img = Image.new("RGB", (1100, 900), (40, 40, 40))
    draw = ImageDraw.Draw(img)
    for row in range(8):
        for col in range(8):
            light = (row + col) % 2 == 0
            color = (238, 238, 210) if light else (118, 150, 86)
            draw.rectangle(
                (left + col * cell, top + row * cell, left + (col + 1) * cell - 1, top + (row + 1) * cell - 1),
                fill=color,
            )
    # Rough rectangle is deliberately offset by ~15px.
    geom = detect_geometry(img, (left - 12, top - 10, left + size + 14, top + size + 12))
    assert abs(geom.size - size) <= cell // 2
    assert abs(geom.left - left) <= cell // 2
    assert abs(geom.top - top) <= cell // 2
    assert geom.white_on_bottom is True


def test_classifier_distinguishes_piece_templates():
    # Build a light and a dark silhouette template and verify similarity ordering.
    dark_piece = Image.new("RGBA", (48, 48), (0, 0, 0, 0))
    ImageDraw.Draw(dark_piece).ellipse((8, 6, 40, 42), fill=(25, 25, 25, 255))
    bright_piece = Image.new("RGBA", (48, 48), (0, 0, 0, 0))
    ImageDraw.Draw(bright_piece).ellipse((8, 6, 40, 42), fill=(245, 245, 235, 255))
    clf = PieceClassifier(
        templates={"q": [PieceClassifier.feature_from_rgba(dark_piece)]},
        threshold=0.35,
    )
    dark_board = Image.new("RGB", (64, 64), (120, 150, 80))
    ImageDraw.Draw(dark_board).ellipse((10, 8, 54, 56), fill=(25, 25, 25))
    assert clf.classify(dark_board).piece == "q"
    bright_board = Image.new("RGB", (64, 64), (238, 238, 210))
    ImageDraw.Draw(bright_board).ellipse((10, 8, 54, 56), fill=(245, 245, 235))
    assert clf.classify(bright_board).piece == "."
