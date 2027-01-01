# duckchess-live.exe — PC Live Overlay (nhận bàn cờ qua màn hình)

Bản Windows tương đương **Khung Nổi Ngoài App** trên Android: chụp màn hình Chess.com / Lichess, tự nhận diện bàn cờ & quân, vẽ mũi tên gợi ý + thanh đánh giá đè lên bàn cờ thật (cửa sổ trong suốt, xuyên chuột, luôn trên cùng). Chạy **100% offline**, đã đóng gói sẵn Stockfish 19 NNUE và 24 mẫu quân (Chess.com neo + classic).

## Cách dùng

1. Chạy `duckchess-live.exe` → hộp điều khiển `🦆 duckchess PC · Live Overlay` hiện ở góc phải.
2. Mở ván cờ trên Chess.com / Lichess (trình duyệt hoặc app), bấm **🎯 Chọn bàn cờ**, kéo chuột bao quanh bàn cờ rồi thả ra. App tự căn khung 8×8 và định hướng (Trắng/Đen ở dưới).
3. Mũi tên + eval bar hiện ngay trên bàn cờ; mỗi khi bàn cờ đổi quân, FEN được dựng lại và phân tích lại tự động (~0.3s kiểm tra + 0.2–2.5s engine).
4. Nếu nhận sai quân do theme lạ: bấm **✏️ Dạy quân**, chọn ô + quân → lưu mẫu riêng vào `%APPDATA%\duckchess_pc\user_templates.json` (tối đa 12 mẫu/quân).
5. Các nút khác: **↻ Đồng bộ** (ép đọc lại), **📝 FEN** (nhập FEN thủ công dự phòng), **⏹ Thoát**.

**Hộp điều khiển:**
- `Engine`: `GM Human · Người siêu hay` (mặc định) / `Stockfish 19 NNUE` / `Maia · Human-like` / `Allie · Human-aligned`
- `Elo người`: 1100–1900 (chỉ bật cho Maia / Allie)
- `Suy nghĩ`: 0.2s / 0.4s / 1.0s / 2.5s
- `Gợi ý`: 1–3 mũi tên

> Lưu ý: đây là công cụ học tập / phân tích thế cờ, không dùng để gian lận trong các ván đấu có xếp hạng.

## Build lại từ mã nguồn (GitHub Actions)

Workflow `.github/workflows/build-windows-live.yml` tự tải Stockfish (SHA-256), tải mẫu quân, chạy pytest + smoke test headless, đóng gói PyInstaller và xuất artifact `duckchess-live-windows`.

Local (Windows, Python 3.11+):

```bash
pip install PySide6 mss pillow numpy python-chess pyinstaller pytest
python pc/fetch_stockfish.py
python pc/fetch_piece_templates.py
copy pc\stockfish.exe pc\assets\stockfish.exe
python -m pytest pc/tests -q
python pc/smoke_test_live.py pc/assets
pyinstaller --onefile --clean --noconfirm --name duckchess-live --paths pc --add-data "pc/assets;assets" pc/live_main.py
```
