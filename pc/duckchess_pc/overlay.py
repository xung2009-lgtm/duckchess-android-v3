"""PySide6 always-on-top click-through live overlay + HUD controls (Windows)."""

from __future__ import annotations

import ctypes
import sys
import threading
from pathlib import Path
from typing import Optional

import chess
from PIL import Image

from .persona import DEFAULT_HUMAN_ELO, EngineKind
from .uci import AnalysisSnapshot, StockfishUciClient
from .vision import BoardGeometry, BoardReader, PieceClassifier, detect_geometry, user_template_path

try:
    import mss
except ImportError:  # pragma: no cover - present in Windows build
    mss = None

from PySide6.QtCore import QObject, QPoint, QRect, Qt, QTimer, Signal
from PySide6.QtGui import QBrush, QColor, QFont, QLinearGradient, QPainter, QPen, QPolygonF
from PySide6.QtWidgets import (
    QApplication,
    QComboBox,
    QDialog,
    QFormLayout,
    QHBoxLayout,
    QInputDialog,
    QLabel,
    QLineEdit,
    QMessageBox,
    QPushButton,
    QVBoxLayout,
    QWidget,
)

PIECE_CHOICES = ["P", "N", "B", "R", "Q", "K", "p", "n", "b", "r", "q", "k"]


def _enable_win32_click_through(hwnd: int) -> None:
    if sys.platform != "win32":
        return
    try:
        gwl_exstyle = -20
        ws_ex_layered = 0x00080000
        ws_ex_transparent = 0x00000020
        user32 = ctypes.windll.user32
        style = user32.GetWindowLongW(hwnd, gwl_exstyle)
        user32.SetWindowLongW(hwnd, gwl_exstyle, style | ws_ex_layered | ws_ex_transparent)
    except Exception:
        pass


class OverlayWindow(QWidget):
    """Transparent, click-through window that paints arrows and the eval bar."""

    def __init__(self, screen_rect: QRect):
        super().__init__(None, Qt.FramelessWindowHint | Qt.WindowStaysOnTopHint | Qt.Tool)
        self.setAttribute(Qt.WA_TranslucentBackground)
        self.setAttribute(Qt.WA_TransparentForMouseEvents)
        self.setGeometry(screen_rect)
        self.geometry: Optional[BoardGeometry] = None
        self.snapshot: Optional[AnalysisSnapshot] = None
        self.show_arrows = True
        self.show_eval_bar = True
        _enable_win32_click_through(int(self.winId()))

    def set_analysis(self, geom: BoardGeometry, snapshot: AnalysisSnapshot) -> None:
        self.geometry = geom
        self.snapshot = snapshot
        self.update()

    def clear(self) -> None:
        self.snapshot = None
        self.update()

    def paintEvent(self, _event) -> None:
        if self.geometry is None or self.snapshot is None:
            return
        geom = self.geometry
        snap = self.snapshot
        p = QPainter(self)
        p.setRenderHint(QPainter.Antialiasing)

        if self.show_eval_bar:
            margin = max(8, geom.size // 50)
            bar_w = max(10, geom.size // 26)
            bar_x = max(0, geom.left - bar_w - margin)
            bar_y, bar_h = geom.top, geom.size
            frac = 0.5
            cp = snap.evaluation_cp
            if abs(cp) >= 90_000:
                frac = 0.98 if cp > 0 else 0.02
            else:
                import math
                frac = 1.0 / (1.0 + math.exp(-max(-1000, min(1000, cp)) / 250.0))
                frac = max(0.02, min(0.98, frac))
            white_h = int(bar_h * frac)
            p.fillRect(QRect(bar_x, bar_y, bar_w, bar_h), QColor("#20241D"))
            p.fillRect(QRect(bar_x, bar_y + (bar_h - white_h), bar_w, white_h), QColor("#F2F4EB"))
            p.setPen(QPen(QColor("#87906F"), 1))
            p.drawRect(QRect(bar_x, bar_y, bar_w, bar_h))
            p.setPen(QColor("#0F120D"))
            p.setFont(QFont("Segoe UI", max(7, bar_w // 2)))
            label = "M" if abs(cp) >= 90_000 else f"{abs(cp) / 100:.1f}"
            p.drawText(QRect(bar_x - 2, bar_y + (bar_h - white_h) // 2 - 10, bar_w + 4, 20), Qt.AlignCenter, label)

        if self.show_arrows:
            for idx, sug in enumerate(snap.suggestions[:3]):
                try:
                    mv = chess.Move.from_uci(sug.move)
                except ValueError:
                    continue
                x0, y0, x1, y1 = geom.square_rect(mv.from_square)
                a0, b0, a1, b1 = geom.square_rect(mv.to_square)
                start = QPoint((x0 + x1) // 2, (y0 + y1) // 2)
                end = QPoint((a0 + a1) // 2, (b0 + b1) // 2)
                color = QColor("#D9FF61" if idx == 0 else ("#66D9FF" if idx == 1 else "#A5B4FC"))
                color.setAlpha(205 if idx == 0 else 165)
                self._draw_arrow(p, start, end, color, max(5, geom.size // 80))
        p.end()

    @staticmethod
    def _draw_arrow(painter: QPainter, start: QPoint, end: QPoint, color: QColor, width: int) -> None:
        dx, dy = end.x() - start.x(), end.y() - start.y()
        length = max(1.0, (dx * dx + dy * dy) ** 0.5)
        ux, uy = dx / length, dy / length
        head_len = width * 3.4
        shaft_end = QPoint(int(end.x() - ux * head_len * 0.65), int(end.y() - uy * head_len * 0.65))
        painter.setPen(QPen(color, width, Qt.SolidLine, Qt.RoundCap))
        painter.setBrush(QBrush(color))
        painter.drawLine(start, shaft_end)
        bx, by = end.x() - ux * head_len, end.y() - uy * head_len
        px, py = -uy * width * 1.7, ux * width * 1.7
        painter.drawPolygon(QPolygonF([
            end,
            QPoint(int(bx + px), int(by + py)),
            QPoint(int(bx - px), int(by - py)),
        ]))


class RegionSelectWidget(QWidget):
    """Transparent full-screen widget used to drag-select the chessboard rectangle."""

    def __init__(self, screen_rect: QRect, on_selected):
        super().__init__(None, Qt.FramelessWindowHint | Qt.WindowStaysOnTopHint | Qt.Tool)
        self.setAttribute(Qt.WA_TranslucentBackground)
        self.setGeometry(screen_rect)
        self.on_selected = on_selected
        self.origin: Optional[QPoint] = None
        self.current: Optional[QPoint] = None
        self.setCursor(Qt.CrossCursor)

    def mousePressEvent(self, event):
        self.origin = event.position().toPoint() if hasattr(event, "position") else event.pos()
        self.current = self.origin
        self.update()

    def mouseMoveEvent(self, event):
        if self.origin is not None:
            self.current = event.position().toPoint() if hasattr(event, "position") else event.pos()
            self.update()

    def mouseReleaseEvent(self, event):
        if self.origin is None:
            return
        end = event.position().toPoint() if hasattr(event, "position") else event.pos()
        x1, y1 = min(self.origin.x(), end.x()), min(self.origin.y(), end.y())
        x2, y2 = max(self.origin.x(), end.x()), max(self.origin.y(), end.y())
        self.origin = None
        self.close()
        if x2 - x1 >= 80 and y2 - y1 >= 80:
            self.on_selected((self.x() + x1, self.y() + y1, self.x() + x2, self.y() + y2))

    def keyPressEvent(self, event):
        if event.key() == Qt.Key_Escape:
            self.close()

    def paintEvent(self, _event):
        if self.origin is None or self.current is None:
            return
        p = QPainter(self)
        p.setPen(QPen(QColor("#D9FF61"), 3))
        p.setBrush(QBrush(QColor(217, 255, 97, 38)))
        p.drawRect(QRect(self.origin, self.current).normalized())
        p.end()


class HudWindow(QWidget):
    """Small always-on-top control panel (draggable, interactive)."""

    def __init__(self, controller: "Controller"):
        super().__init__(None, Qt.FramelessWindowHint | Qt.WindowStaysOnTopHint | Qt.Tool)
        self.controller = controller
        self.setMinimumWidth(330)
        self.setStyleSheet(
            "QWidget { background: #171B14; color: #E8EBE2; font-family: 'Segoe UI'; }"
            "QPushButton { background: #222B1B; border: 1px solid #5E7429; border-radius: 6px; padding: 6px; }"
            "QPushButton:hover { background: #2B3822; }"
            "QComboBox, QLineEdit { background: #20261C; border: 1px solid #313C28; border-radius: 5px; padding: 4px; }"
            "QLabel#title { color: #D9FF61; font-weight: bold; font-size: 13px; }"
            "QLabel#status { color: #9DA893; font-size: 10px; }"
        )
        self._drag_pos: Optional[QPoint] = None
        self._build()

    def _build(self) -> None:
        root = QVBoxLayout(self)
        title = QLabel("🦆 duckchess PC · Live Overlay")
        title.setObjectName("title")
        root.addWidget(title)

        form = QFormLayout()
        self.engine_combo = QComboBox()
        for kind in EngineKind:
            self.engine_combo.addItem(kind.title, kind.value)
        self.engine_combo.currentIndexChanged.connect(self._on_engine_changed)
        form.addRow("Engine", self.engine_combo)

        self.human_elo_combo = QComboBox()
        self.human_elo_combo.addItems([f"{elo} Elo" for elo in range(1100, 2000, 100)])
        self.human_elo_combo.setCurrentText("1500 Elo")
        form.addRow("Elo người", self.human_elo_combo)

        self.time_combo = QComboBox()
        self.time_combo.addItems(["0.2s", "0.4s", "1.0s", "2.5s"])
        self.time_combo.setCurrentIndex(1)
        form.addRow("Suy nghĩ", self.time_combo)

        self.count_combo = QComboBox()
        self.count_combo.addItems(["1 mũi tên", "2 mũi tên", "3 mũi tên"])
        self.count_combo.setCurrentIndex(2)
        form.addRow("Gợi ý", self.count_combo)
        root.addLayout(form)

        row1 = QHBoxLayout()
        region_btn = QPushButton("🎯 Chọn bàn cờ")
        region_btn.clicked.connect(self.controller.start_region_selection)
        cal_btn = QPushButton("✏️ Dạy quân")
        cal_btn.clicked.connect(self.controller.start_piece_calibration)
        row1.addWidget(region_btn)
        row1.addWidget(cal_btn)
        root.addLayout(row1)

        row2 = QHBoxLayout()
        sync_btn = QPushButton("↻ Đồng bộ")
        sync_btn.clicked.connect(self.controller.force_sync)
        fen_btn = QPushButton("📝 FEN")
        fen_btn.clicked.connect(self.open_fen_dialog)
        exit_btn = QPushButton("⏹ Thoát")
        exit_btn.clicked.connect(QApplication.instance().quit)
        row2.addWidget(sync_btn)
        row2.addWidget(fen_btn)
        row2.addWidget(exit_btn)
        root.addLayout(row2)

        self.status = QLabel("Kéo chọn vùng bàn cờ trên Chess.com / Lichess để bắt đầu")
        self.status.setObjectName("status")
        self.status.setWordWrap(True)
        root.addWidget(self.status)
        self._on_engine_changed()

    def _on_engine_changed(self) -> None:
        kind = EngineKind.from_id(self.engine_combo.currentData())
        self.human_elo_combo.setEnabled(kind.uses_human_elo())

    def set_status(self, text: str) -> None:
        self.status.setText(text)

    def open_fen_dialog(self) -> None:
        dialog = QDialog(self)
        dialog.setWindowTitle("Nhập FEN thủ công (dự phòng)")
        layout = QVBoxLayout(dialog)
        edit = QLineEdit(self.controller.current_fen or chess.STARTING_FEN)
        layout.addWidget(edit)
        btn = QPushButton("Phân tích FEN này")
        btn.clicked.connect(lambda: (self.controller.analyze_fen_text(edit.text()), dialog.accept()))
        layout.addWidget(btn)
        dialog.exec()

    def mousePressEvent(self, event):
        if event.button() == Qt.LeftButton and event.pos().y() <= 28:
            self._drag_pos = event.globalPosition().toPoint() - self.frameGeometry().topLeft()

    def mouseMoveEvent(self, event):
        if self._drag_pos is not None:
            self.move(event.globalPosition().toPoint() - self._drag_pos)

    def mouseReleaseEvent(self, _event):
        self._drag_pos = None


class Controller(QObject):
    analysis_ready = Signal(object)

    def __init__(self, asset_dir: Path):
        super().__init__()
        self.asset_dir = asset_dir
        self.classifier = PieceClassifier.load(asset_dir, user_template_path())
        self.reader = BoardReader(self.classifier)
        self.engine = StockfishUciClient(asset_dir=asset_dir)
        self.geometry: Optional[BoardGeometry] = None
        self.current_fen: str = chess.STARTING_FEN
        self.calibrating_piece = False
        self.capture = mss.mss() if mss is not None else None
        self._last_thumbs: Optional[list[tuple[int, int, int]]] = None
        self._busy = False
        self._capturing = False

        screen = QApplication.primaryScreen()
        rect = screen.availableGeometry() if screen else QRect(0, 0, 1920, 1080)
        self.overlay = OverlayWindow(rect)
        self.hud = HudWindow(self)
        self.selector: Optional[RegionSelectWidget] = None
        self.overlay.show()
        self.hud.move(rect.right() - 360, rect.top() + 40)
        self.hud.show()

        self.analysis_ready.connect(self._on_analysis_ready)
        self.timer = QTimer(self)
        self.timer.timeout.connect(self._tick)
        self.timer.start(300)
        QTimer.singleShot(500, self.start_region_selection)

    def current_settings(self) -> tuple[EngineKind, int, int, int]:
        hud = self.hud
        kind = EngineKind.from_id(hud.engine_combo.currentData())
        human_elo = 1100 + hud.human_elo_combo.currentIndex() * 100
        movetime = [200, 400, 1000, 2500][hud.time_combo.currentIndex()]
        count = hud.count_combo.currentIndex() + 1
        return kind, human_elo, movetime, count

    def start_region_selection(self) -> None:
        screen = QApplication.primaryScreen()
        rect = screen.geometry() if screen else QRect(0, 0, 1920, 1080)
        self.selector = RegionSelectWidget(rect, self._on_region_selected)
        self.selector.showFullScreen()
        self.hud.set_status("Kéo chuột bao quanh bàn cờ rồi thả ra (Esc để huỷ)")

    def _on_region_selected(self, rect: tuple[int, int, int, int]) -> None:
        self.selector = None
        img = self._grab_region((rect[0], rect[1], rect[2] + 1, rect[3] + 1))
        if img is None:
            return
        self.geometry = detect_geometry(img, rect)
        self.reader.reset()
        self._last_thumbs = None
        self.overlay.clear()
        self.hud.set_status(
            f"Đã khoá bàn cờ: {self.geometry.size}px · "
            f"{'Trắng' if self.geometry.white_on_bottom else 'Đen'} ở dưới · "
            "Nếu nhận sai quân, bấm 'Dạy quân'"
        )
        self.force_sync()

    def start_piece_calibration(self) -> None:
        if self.geometry is None:
            self.hud.set_status("Chọn vùng bàn cờ trước khi dạy quân")
            return
        self.hud.set_status("Chọn ô và quân để dạy nhận diện cho theme của bạn…")
        # Calibrate by asking for square coordinate & piece type (robust on fullscreen games).
        sq_name, ok = QInputDialog.getItem(
            self.hud, "Dạy quân", "Chọn ô cần dạy (vd e2, g1):",
            [chess.square_name(sq) for sq in range(64)], 0, False
        )
        if not ok:
            return
        piece, ok2 = QInputDialog.getItem(
            self.hud, "Dạy quân", "Quân nào đang đứng ở ô đó?",
            PIECE_CHOICES, 0, False
        )
        if not ok2:
            return
        img = self._grab_board()
        if img is None or self.geometry is None:
            return
        x0, y0, x1, y1 = self.geometry.square_rect(chess.parse_square(sq_name))
        pad = max(2, (x1 - x0) // 10)
        crop = img.crop((x0 + pad, y0 + pad, max(x0 + pad + 4, x1 - pad), max(y0 + pad + 4, y1 - pad)))
        self.classifier.add_user_template(piece, crop, user_template_path())
        self._last_thumbs = None
        self.reader.reset()
        self.hud.set_status(f"Đã học quân {piece} tại ô {sq_name} · đang đồng bộ lại…")
        self.force_sync()

    def _grab_region(self, box: tuple[int, int, int, int]) -> Optional[Image.Image]:
        if self.capture is None or self._capturing:
            return None
        self._capturing = True
        old_opacity = self.overlay.windowOpacity()
        self.overlay.setWindowOpacity(0.0)
        QApplication.processEvents()
        try:
            raw = self.capture.grab({"left": box[0], "top": box[1], "width": max(1, box[2] - box[0]), "height": max(1, box[3] - box[1])})
            return Image.frombytes("RGB", (raw.width, raw.height), raw.bgra, "raw", "BGRX")
        except Exception:
            return None
        finally:
            self.overlay.setWindowOpacity(old_opacity)
            self._capturing = False

    def _grab_board(self) -> Optional[Image.Image]:
        if self.geometry is None:
            return None
        g = self.geometry
        return self._grab_region((g.left, g.top, g.left + g.size + 1, g.top + g.size + 1))

    @staticmethod
    def _square_thumb(img: Image.Image, geom: BoardGeometry, sq: int) -> tuple[int, int, int]:
        x0, y0, x1, y1 = geom.square_rect(sq)
        cell = img.crop((x0, y0, max(x0 + 2, x1), max(y0 + 2, y1)))
        small = cell.resize((4, 4), Image.Resampling.BILINEAR)
        px = list(small.getdata())
        return tuple(sum(c[i] for c in px) // len(px) for i in range(3))

    def _tick(self) -> None:
        if self.geometry is None or self._busy or self.selector is not None:
            return
        img = self._grab_board()
        if img is None:
            return
        thumbs = [self._square_thumb(img, self.geometry, sq) for sq in range(64)]
        changed = self._last_thumbs is None or any(
            sum(abs(a - b) for a, b in zip(thumbs[sq], self._last_thumbs[sq])) > 36
            for sq in range(64)
        )
        self._last_thumbs = thumbs
        if changed:
            self._run_analysis(img)

    def force_sync(self) -> None:
        img = self._grab_board()
        if img is not None:
            self._run_analysis(img)

    def analyze_fen_text(self, text: str) -> None:
        try:
            board = chess.Board(text.strip())
        except ValueError as exc:
            self.hud.set_status(f"FEN không hợp lệ: {exc}")
            return
        self.reader.last_board = board
        self.current_fen = board.fen()
        self._dispatch_analysis(board)

    def _run_analysis(self, img: Image.Image) -> None:
        if self.geometry is None:
            return
        board, confidence = self.reader.read(img, self.geometry)
        self.current_fen = board.fen()
        label = EngineKind.from_id(self.hud.engine_combo.currentData()).model_label(1100 + self.hud.human_elo_combo.currentIndex() * 100)
        self.hud.set_status(f"Đang phân tích ({label}) · FEN: {board.board_fen()} · độ tin cậy {confidence * 100:.0f}%")
        self._dispatch_analysis(board)

    def _dispatch_analysis(self, board: chess.Board) -> None:
        if self._busy:
            return
        self._busy = True
        kind, human_elo, movetime, count = self.current_settings()

        def worker():
            try:
                snap = self.engine.analyze(board, movetime, count, elo=None, kind=kind, human_elo=human_elo)
                self.analysis_ready.emit(snap)
            except Exception as exc:
                self.analysis_ready.emit(AnalysisSnapshot(board.fen(), None, None, 0, 0, [], "Lỗi", str(exc)))
            finally:
                self._busy = False

        threading.Thread(target=worker, daemon=True).start()

    def _on_analysis_ready(self, snap: AnalysisSnapshot) -> None:
        if snap.error:
            self.hud.set_status(f"Lỗi engine: {snap.error}")
        elif snap.suggestions:
            top = snap.suggestions[0]
            self.hud.set_status(
                f"{snap.engine_label} · {'Trắng' if ' w ' in snap.fen else 'Đen'} · "
                f"Gợi ý: {top.san} ({top.reason}) · Điểm {snap.evaluation_cp / 100:+.1f}"
            )
        if self.geometry is not None:
            self.overlay.set_analysis(self.geometry, snap)


def main() -> int:
    app = QApplication(sys.argv)
    asset_dir = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(getattr(sys, "_MEIPASS", ".")) / "assets"
    controller = Controller(asset_dir)
    return app.exec()
