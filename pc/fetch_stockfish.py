#!/usr/bin/env python3
"""Download and SHA-256 verify the latest official Stockfish Windows x86-64 binary."""

import hashlib
import json
import os
import sys
import urllib.request
import zipfile

API = "https://api.github.com/repos/official-stockfish/Stockfish/releases/latest"
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "stockfish.exe")
HEADERS = {"User-Agent": "duckchess-gm-windows-builder", "Accept": "application/vnd.github+json"}


def fetch(url: str) -> bytes:
    req = urllib.request.Request(url, headers=HEADERS)
    with urllib.request.urlopen(req, timeout=120) as resp:
        return resp.read()


def main() -> None:
    with urllib.request.urlopen(urllib.request.Request(API, headers=HEADERS), timeout=30) as resp:
        release = json.load(resp)
    assets = release.get("assets", [])
    asset = next((a for a in assets if a["name"] == "stockfish-windows-x86-64-universal.zip"), None)
    if asset is None:
        asset = next((a for a in assets if a["name"] == "stockfish-windows-x86-64-avx2.exe"), None)
    if asset is None:
        raise RuntimeError("No compatible Stockfish Windows x86-64 asset found")

    digest = (asset.get("digest") or "").removeprefix("sha256:").lower()
    print(f"Downloading {asset['name']} ({asset['size']} bytes) from {release['tag_name']}")
    payload = fetch(asset["browser_download_url"])
    actual = hashlib.sha256(payload).hexdigest()
    if digest and actual != digest:
        raise RuntimeError(f"SHA-256 mismatch: expected {digest}, got {actual}")
    print(f"SHA-256 verified: {actual}")

    tmp_zip = OUT + ".zip"
    if asset["name"].endswith(".zip"):
        with open(tmp_zip, "wb") as f:
            f.write(payload)
        with zipfile.ZipFile(tmp_zip) as zf:
            names = [
                n for n in zf.namelist()
                if n.lower().endswith(".exe") and "stockfish" in os.path.basename(n).lower()
            ]
            if not names:
                raise RuntimeError("Stockfish .exe not found inside zip")
            with zf.open(names[0]) as src, open(OUT, "wb") as dst:
                dst.write(src.read())
        os.remove(tmp_zip)
    else:
        with open(OUT, "wb") as f:
            f.write(payload)
    print(f"Ready: {OUT} ({os.path.getsize(OUT)} bytes)")


if __name__ == "__main__":
    main()
