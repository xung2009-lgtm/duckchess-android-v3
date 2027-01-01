"""Entry point for duckchess-live.exe."""

import sys
from pathlib import Path

from .overlay import main

if __name__ == "__main__":
    asset_dir = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(getattr(sys, "_MEIPASS", ".")) / "assets"
    raise SystemExit(main())
