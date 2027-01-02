<div align="center">

<img src="app/src/main/res/drawable-nodpi/duckchess_logo.png" alt="duckchess logo" width="96" />

# duckchess — Android Live Analyzer (`v3.0.6` · Stockfish + Maia + Allie + Allie 2.0 + GM Human + Nhịp nghĩ người)

**Trợ lý phân tích cờ vua thời gian thực sử dụng Native C++ Stockfish mới nhất theo kiến trúc DroidFish trên Android 7.0 – 16+**

![Platform](https://img.shields.io/badge/Platform-Android%207.0--16%2B-3DDC84?style=flat-square&logo=android&logoColor=white)
![Language](https://img.shields.io/badge/Kotlin-1.9%2B-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![Engine](https://img.shields.io/badge/Engine-Native%20Stockfish%20NNUE-black?style=flat-square)
![Release](https://img.shields.io/badge/Version-v3.0-D9FF61?style=flat-square)

</div>

> [!NOTE]
> **Phạm vi sử dụng:** Học tập, phân tích thế cờ, luyện khai cuộc và rèn tư duy chiến thuật. Không sử dụng để gian lận trong các ván đấu trực tuyến có xếp hạng.

---

## Điểm mới ở phiên bản `v3.0.6` (Nhịp nghĩ kiểu người)

| Tính năng | Chi tiết |
| :--- | :--- |
| **Nhịp nghĩ theo thế cờ** | Các engine người (Maia / Allie / Allie 2.0 / GM Human) không trả lời tức thì cố định: nước bắt buộc & sách khai cuộc ~0,2–0,4s, thế tĩnh ~0,5–1s, thế trung cuộc có ăn/chiếu/treo quân ~1,5–3s. HUD hiển thị `Đang nghĩ… <phase> · ~Xs` trước khi mũi tên hiện. |
| **Nhịp nghĩ theo thời gian còn lại** | Chọn mức đồng hồ gần đúng (**Bullet ~1 phút / Blitz ~3 phút / Rapid ~10 phút / Classical ~30 phút**); thời gian nghĩ luôn nằm **dưới ~10% đồng hồ** (áp lực giờ càng chặt), có jitter xác định ±12% để không máy móc. Có thể tắt bằng checkbox. |

> Chạy 100% offline; Stockfish vẫn là nền tảng tính toán, chỉ thay nhịp hiển thị & ngân sách tìm kiếm.

---

## Điểm mới ở phiên bản `v3.0.5` (Allie 2.0 · Strong Human)

| Engine | Hành vi | Cấu hình |
| :--- | :--- | :--- |
| **Allie 2.0 · Strong Human** ⭐ | Phiên bản on-device của ý tưởng **Allie 2.2S** (*human policy + search*): loại cứng nước "máy móc" giống GM Human, sau đó **chỉ chọn trong cửa sổ thắng chặt** (50cp ở 2000 Elo → ~26cp ở 2800 Elo) và ưu tiên nước tự nhiên nhất. Nước đi trông như đại kiên tướng nhưng vẫn giữ ưu thế thắng. Không phải checkpoint 11 GB của Allie 2.0 gốc (không thể chạy trên Android), mà là mô hình chính sách tương đương chạy offline trên NNUE. | Thanh **ELO PHONG CÁCH** 2000–2800 (mặc định 2500) |

> *Bản gốc `yimingzhang/allie-2.0` nặng ~11 GB (MoE 5,6B tham số, cần Python/PyTorch + ~10 GB RAM), nên không thể đóng gói hay chạy trên điện thoại.*

---

## Điểm mới ở phiên bản `v3.0.4` (4 Engine lựa chọn: Stockfish · Maia · Allie · GM Human)

| Engine | Hành vi | Cấu hình |
| :--- | :--- | :--- |
| **GM Human · Người siêu hay** ⭐ | **Chỉ nước tự nhiên 100% + sức mạnh thắng**: loại cứng các nước "máy móc" (đẩy tốt cánh h4/g4/a4/b4 sớm, Hậu ra sớm, Xe lên hàng 7, Vua đi lang thang, phong cấp dưới, treo quân), rồi trong số nước *người thật sự sẽ đi* chọn nước **mạnh nhất** (trong vòng ~1 tốt của Stockfish #1). Đúng phong cách Đại kiệm tướng: tự nhiên mà vẫn thắng. | Không cần chỉnh Elo |
| **Stockfish 19 NNUE** | Tìm nước mạnh nhất tuyệt đối (giữ nguyên v3.0–v3.0.2). | Elo 1320..3190 / Tối đa |
| **Maia (`Maia-1100` … `Maia-1900`)** | Chính sách *người chơi*: xếp hạng các ứng viên MultiPV theo sở thích tự nhiên (phát triển quân, nhập thành, ăn quân đơn giản, chiếu) với nhiệt độ phụ thuộc Elo — càng thấp càng dễ chọn nước sai lầm như con người. Đánh giá vẫn lấy từ Stockfish NNUE. | Thanh **ELO PHONG CÁCH** 1100–1900 (bước 100) |
| **Allie (`Allie-1100` … `Allie-1900`)** | *Human-aligned + một chút tìm kiếm*: kết hợp xu hướng người với `-gap/130` từ MultiPV và **lọc sai lầm** (loại ứng viên thua quá ~180–360cp), phù hợp gợi ý vừa tự nhiên vừa an toàn. | Thanh **ELO PHONG CÁCH** 1100–1900 (bước 100) |

> Chọn engine ở thẻ **CHỌN ENGINE PHÂN TÍCH** trên màn hình chính hoặc trong `⚙ Cài đặt`. GM Human / Maia / Allie chạy **100% offline** trên cùng binary native Stockfish (không tải checkpoint PyTorch/Lc0 cỡ GB), vẫn tôn trọng sách khai cuộc Alien Gambit và premove chiến thuật.

---

## Điểm mới ở phiên bản `v3.0` (Kiến trúc Stockfish kiểu DroidFish)

| Thành phần | Chi tiết kỹ thuật |
| :--- | :--- |
| **1. Chạy Stockfish Native C++ trực tiếp trên CPU** | • Biên dịch trực tiếp từ **`official-stockfish/Stockfish` (`master` mới nhất)** qua Android NDK (`COMP=ndk`, API 24+, hỗ trợ trang nhớ 16 KB Android 15/16+) cho **`arm64-v8a`**, **`armeabi-v7a`**, **`x86_64`**.<br>• Tự động chọn cặp nhị phân tối ưu phần cứng giống **DroidFish**: ưu tiên `libstockfish.so` (`DOTPROD` trên ARMv8.2+, `NEON` trên ARMv7, `SSE4.1+POPCNT` trên x86_64) và tự rơi về `libstockfish_nosimd.so` nếu CPU cũ không hỗ trợ.<br>• Không còn bị giới hạn RAM / OOM / timeout của WebView khi chạy mạng NNUE Full (~138 MB) và chạy đa luồng (tối đa 4 luồng phần cứng). |
| **2. Tách mạng NNUE ngoài (`-DNNUE_EMBEDDING_OFF`) giống DroidFish** | • File thực thi native `libstockfish.so` chỉ nặng **~1–1.5 MB / ABI**, còn mạng NNUE dùng chung **1 bản duy nhất** (`nn-36f9fbc7c134.nnue`), tự giải nén an toàn 1 lần ra `filesDir/engine/` (kiểm tra SHA-256) và nạp qua UCI `setoption name EvalFile value ...`.<br>• Hoàn toàn tương thích `targetSdk 34` (SELinux W^X): file chạy đặt trong `jniLibs/<abi>/` (`nativeLibraryDir`), file dữ liệu `.nnue` đặt trong `filesDir/engine/`. |
| **3. 2 gói phát hành linh hoạt từ CI** | • **`duckchess-3.0-droidfish-full.apk`**: đóng gói sẵn mạng NNUE dùng chung trong APK — cài xong dùng ngay **100% offline**.<br>• **`duckchess-3.0-native-lite.apk` (~8 MB)**: cài siêu nhẹ, chạy tạm SF19 Lite WASM và tự tải/kiểm tra SHA-256 mạng NNUE về `filesDir/engine/` + kiểm thử tương thích `go nodes 1` trước khi kích hoạt. |
| **4. Giữ nguyên toàn bộ tính năng & bảo mật `v2.4–v2.5`** | • Chế độ **Chơi Ngay Trong App** (Google/Apple 2FA mượt, tự xóa cookie SSO, `FLAG_SECURE`) và **Khung Nổi Ngoài App** (Android 12–16+).<br>• Nhận diện Lichess ô-liu, tàn cuộc 2 Vua, quân phong cấp `=Q/=N/=R/=B`, **45+ Khai cuộc** (Alien Gambit, London, Stafford...). |

---

## Tự build từ mã nguồn

Yêu cầu: **JDK 17–21**, **Android SDK (`compileSdk 35`)** và **Android NDK r27+** (`sdkmanager "ndk;27.2.12479018"`).

```bash
# 1. Biên dịch Stockfish C++ mới nhất cho arm64-v8a, armeabi-v7a, x86_64 (-DNNUE_EMBEDDING_OFF)
#    và tải + kiểm tra SHA-256 mạng NNUE mặc định (BUNDLE_NNUE=1: Full offline; BUNDLE_NNUE=0: Lite)
chmod +x ./scripts/build-native-stockfish.sh
BUNDLE_NNUE=1 ./scripts/build-native-stockfish.sh

# 2. Chạy bộ kiểm thử JUnit
chmod +x ./gradlew
./gradlew testDebugUnitTest

# 3. Đóng gói APK Release
./gradlew assembleRelease
```
