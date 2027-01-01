# duckchess-gm.exe — UCI Engine cho Windows

Engine UCI độc lập cho PC (Cute Chess, Arena, Nibbler, Banksia, Lichess local…), dùng chung 4 chế độ phân tích với bản Android v3.0.4:

| EngineKind | Hành vi |
| :--- | :--- |
| `human_gm` (mặc định) | **Chỉ nước tự nhiên 100% + thắng**: loại nước "máy" (h4/g4/a4/b4 sớm, Hậu ra sớm, Xe lên hàng 7, Vua đi lang thang, phong cấp dưới, treo quân), rồi chọn nước mạnh nhất trong số đó (trong ~1 tốt của Stockfish #1). |
| `maia` | Chính sách người theo `HumanElo` 1100–1900. |
| `allie` | Human-aligned + lọc sai lầm. |
| `stockfish` | Stockfish 19 NNUE nguyên bản (không lọc). |

Bên trong `duckchess-gm.exe` đã đóng gói sẵn **Stockfish 19 Windows x86-64 Universal** (tự chọn AVX2/AVX/SSE theo CPU), không cần cài thêm gì, chạy offline.

## Cài vào GUI cờ

- **Cute Chess**: `Tools → Engines → + → Add`, chọn `duckchess-gm.exe`, sau đó `Engine → Options` để đổi `EngineKind` / `HumanElo`.
- **Arena**: `Engines → Install New Engine…`, chọn `duckchess-gm.exe`.
- **Nibbler / Banksia**: khai đường dẫn tới `duckchess-gm.exe` trong phần UCI engine.

## UCI options

```
EngineKind       combo   human_gm | stockfish | maia | allie   (default human_gm)
HumanElo         spin    1100..1900                            (default 1500)
MultiPV          spin    1..4                                  (default 3)
MoveTime         spin    50..30000 ms                          (default 400)
UCI_LimitStrength / UCI_Elo / Skill Level / Hash / Threads    (chuyển tiếp cho Stockfish)
```

Ví dụ nhập tay (console):

```
uci
isready
setoption name EngineKind value human_gm
position startpos
go movetime 500
```

## Build lại từ mã nguồn (GitHub Actions)

Workflow `.github/workflows/build-windows-uci.yml` tự tải Stockfish chính thức (kiểm tra SHA-256), đóng gói bằng PyInstaller, chạy smoke test UCI và xuất artifact `duckchess-gm-windows-uci`.

Local (Python 3.11+):

```bash
python pc/fetch_stockfish.py
pip install pyinstaller
pyinstaller --onefile --name duckchess-gm --add-binary "pc/stockfish.exe;." pc/duckchess_uci.py
python pc/smoke_test.py dist/duckchess-gm.exe
```
