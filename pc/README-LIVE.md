# duckchess-live.exe — Phân tích cờ trực tiếp qua màn hình (Windows)

Bản PC tương đương **Khung Nổi Android**: chụp màn hình bàn cờ đang mở (Chess.com, Lichess, app cờ…), nhận diện quân & dựng FEN, rồi vẽ mũi tên gợi ý + thanh đánh giá đè lên bàn cờ theo thời gian thực.

Bên trong đã đóng gói sẵn **Stockfish 19 Windows x86-64 Universal** và bộ template quân `assets/pieces/` (2 theme: neo + classic) → chạy offline, không cần cài thêm.

## Cách dùng

1. Chạy `duckchess-live.exe`.
2. Kéo chuột **bao quanh bàn cờ** trên màn hình rồi thả ra (Esc để huỷ chọn vùng).
3. Cửa sổ overlay trong suốt, **không bắt chuột** (click-through) hiện mũi tên & eval bar ngay trên bàn cờ thật.
4. HUD góc phải cho phép đổi:
   - **Engine**: `Stockfish 19 NNUE` / `Maia · Human-like` / `Allie · Human-aligned` / `GM Human · Người siêu hay`
   - **Elo người** (1100–1900, chỉ bật cho Maia / Allie)
   - **Suy nghĩ**: 0.2s / 0.4s / 1.0s / 2.5s
   - **Gợi ý**: 1–3 mũi tên
   - **Dạy quân**: bấm nút calibration, chọn ô + quân để app học theme bàn cờ của bạn (lưu tại `%APPDATA%\duckchess_pc\user_templates.json`).

> Lưu ý: nhận diện cần bàn cờ nhìn rõ, không bị che bởi chính overlay (overlay tự ẩn trong lúc chụp). Nếu theme cờ lạ, dùng nút "Dạy quân" vài ô là nhận diện rất chính xác.

## Build lại từ mã nguồn

```bash
python pc/fetch_stockfish.py
python -m pip install pyinstaller PySide6 mss pillow numpy python-chess pytest
python -m pytest pc/tests -q
cd pc
pyinstaller --onefile --windowed --clean --noconfirm --name duckchess-live --paths . \
  --hidden-import mss --add-data "assets/pieces;assets/pieces" --add-binary "stockfish.exe;assets" \
  duckchess_live_entry.py
```

GitHub Actions `.github/workflows/build-windows-uci.yml` tự làm toàn bộ các bước trên và xuất 2 artifact: `duckchess-gm-windows-uci` (UCI engine) và `duckchess-live-windows-overlay` (live overlay).
