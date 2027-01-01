#!/usr/bin/env python3
"""Fetch Chess.com piece PNG templates (neo + classic) for live board recognition."""

import os
import urllib.request
from pathlib import Path

OUT = Path(__file__).resolve().parent / "assets" / "pieces"
THEMES = ("neo", "classic")
PIECES = (("wP", "wp"), ("wN", "wn"), ("wB", "wb"), ("wR", "wr"), ("wQ", "wq"), ("wK", "wk"),
          ("bP", "bp"), ("bN", "bn"), ("bB", "bb"), ("bR", "br"), ("bQ", "bq"), ("bK", "bk"))
HEADERS = {"User-Agent": "duckchess-pc-live-builder"}


def main() -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    for theme in THEMES:
        for code, cdn in PIECES:
            url = f"https://images.chesscomfiles.com/chess-themes/pieces/{theme}/150/{cdn}.png"
            dest = OUT / f"{code}_{theme}.png"
            req = urllib.request.Request(url, headers=HEADERS)
            with urllib.request.urlopen(req, timeout=30) as resp:
                payload = resp.read()
            if not payload.startswith(b"\x89PNG"):
                raise RuntimeError(f"Not a PNG: {url}")
            dest.write_bytes(payload)
            print(f"{dest.name}: {len(payload)} bytes")
    print(f"Downloaded {len(THEMES) * len(PIECES)} piece templates into {OUT}")


if __name__ == "__main__":
    main()
