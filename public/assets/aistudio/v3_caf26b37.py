#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
CODM USB Aim Assist (Rewritten)
================================
Connects to an Android device over ADB, streams frames via scrcpy or screencap,
detects targets, and injects touch movements/taps safely and thread-safely.
"""

from __future__ import annotations

import json
import os
import queue
import subprocess
import sys
import threading
import time
from dataclasses import asdict, dataclass, field
from typing import Any, Dict, List, Optional, Tuple

import cv2
import numpy as np

# ---------------------------------------------------------------- optional deps
try:
    from scrcpy_client import Client as _ScrcpyClient
except Exception:
    _ScrcpyClient = None

try:
    import keyboard as _keyboard
except Exception:
    _keyboard = None

try:
    from ultralytics import YOLO as _YOLO
except Exception:
    _YOLO = None

_NO_WINDOW = 0x08000000 if os.name == "nt" else 0


def _clamp(val: float, lo: float, hi: float) -> float:
    return max(lo, min(hi, val))


def _parse_hsv(raw: str, fallback: Tuple[int, int, int]) -> Tuple[int, int, int]:
    try:
        parts = [int(p.strip()) for p in raw.split(",")]
        if len(parts) != 3:
            return fallback
        h = int(_clamp(parts[0], 0, 180))
        s = int(_clamp(parts[1], 0, 255))
        v = int(_clamp(parts[2], 0, 255))
        return (h, s, v)
    except Exception:
        return fallback


# =============================================================== CONFIGURATION
@dataclass
class Config:
    # --- connection
    adb_path: str = "adb"
    serial: str = ""

    # --- capture
    capture_mode: str = "screencap"    # scrcpy | screencap
    target_fps: int = 30
    detect_scale: float = 0.45        # [0.15 .. 1.0]

    # --- injection
    inject_mode: str = "swipe"        # swipe | motionevent
    aim_duration_ms: int = 45

    # --- detection
    det_mode: str = "nametag"         # nametag | template | yolo | hybrid
    hsv_low1: Tuple[int, int, int] = (0, 120, 80)
    hsv_high1: Tuple[int, int, int] = (10, 255, 255)
    hsv_low2: Tuple[int, int, int] = (170, 120, 80)
    hsv_high2: Tuple[int, int, int] = (180, 255, 255)
    min_area: int = 55
    max_area: int = 45000
    max_box_h_ratio: float = 0.30
    template_path: str = ""
    template_thresh: float = 0.62
    yolo_model: str = "models/codm.pt"
    yolo_conf: float = 0.35

    # --- aim
    aimbot_enabled: bool = False
    aimlock_enabled: bool = False
    fov_mode: str = "circle"          # circle | box
    fov_radius: int = 420
    sens_x: float = 1.0
    sens_y: float = 1.0
    smooth: float = 0.40              # [0.05 .. 1.0]
    max_step: int = 200
    head_offset: float = -0.35        # fraction of box height
    crosshair_off_x: int = 0
    crosshair_off_y: int = 0
    deadzone: int = 5
    bot_cooldown_ms: int = 130

    # --- fire
    fire_enabled: bool = False
    fire_button: Tuple[int, int] = (0, 0)
    fire_after_ms: int = 40
    fire_hold_ms: int = 60

    # --- hotkeys
    hotkey_arm: str = "f1"
    hotkey_touch: str = "f2"
    hotkey_quit: str = "f9"

    def save(self, path: str) -> None:
        with open(path, "w", encoding="utf-8") as f:
            json.dump(asdict(self), f, indent=2, ensure_ascii=False)

    @classmethod
    def load(cls, path: str) -> "Config":
        with open(path, "r", encoding="utf-8") as f:
            data = json.load(f)
        cfg = cls()
        for k, val in data.items():
            if hasattr(cfg, k):
                cur = getattr(cfg, k)
                if isinstance(cur, tuple) and isinstance(val, (list, tuple)) and len(val) == len(cur):
                    val = tuple(int(x) for x in val)
                setattr(cfg, k, val)
        return cfg


class ThreadSafeConfig:
    """Thread-safe snapshot & update wrapper around Config."""

    def __init__(self, initial: Optional[Config] = None):
        self._lock = threading.Lock()
        self._cfg = initial or Config()

    def snapshot(self) -> Config:
        with self._lock:
            return Config(**asdict(self._cfg))

    def update(self, fn) -> None:
        with self._lock:
            fn(self._cfg)

    def replace(self, new_cfg: Config) -> None:
        with self._lock:
            self._cfg = Config(**asdict(new_cfg))


# ======================================================================== ADB
class Adb:
    """Thin ADB command wrapper."""

    def __init__(self, adb_path: str = "adb", serial: str = ""):
        self.adb_path = adb_path or "adb"
        self.serial = serial or ""

    def _base(self) -> List[str]:
        cmd = [self.adb_path]
        if self.serial:
            cmd += ["-s", self.serial]
        return cmd

    def run(self, args: List[str], timeout: float = 10.0, binary: bool = False):
        res = subprocess.run(
            self._base() + args,
            capture_output=True,
            timeout=timeout,
            creationflags=_NO_WINDOW,
        )
        if res.returncode != 0:
            err = res.stderr.decode("utf-8", "ignore").strip()
            raise RuntimeError(err or f"adb command failed: {' '.join(args)}")
        return res.stdout if binary else res.stdout.decode("utf-8", "ignore")

    def shell(self, cmd: str, timeout: float = 10.0) -> str:
        return self.run(["shell", cmd], timeout=timeout)

    def list_devices(self) -> List[str]:
        out = self.run(["devices"])
        devs: List[str] = []
        for line in out.splitlines()[1:]:
            parts = line.split()
            if len(parts) >= 2 and parts[1] == "device":
                devs.append(parts[0])
        return devs

    def screen_size(self) -> Tuple[int, int]:
        out = self.shell("wm size")
        override_size: Optional[Tuple[int, int]] = None
        physical_size: Optional[Tuple[int, int]] = None

        for line in out.splitlines():
            if ":" not in line:
                continue
            label, dims = line.split(":", 1)
            dims = dims.strip().lower()
            if "x" not in dims:
                continue
            try:
                w_str, h_str = dims.split("x", 1)
                w, h = int(w_str.strip()), int(h_str.strip())
                if w > 0 and h > 0:
                    if "override" in label.lower():
                        override_size = (w, h)
                    elif "physical" in label.lower():
                        physical_size = (w, h)
                    elif physical_size is None:
                        physical_size = (w, h)
            except ValueError:
                continue

        chosen = override_size or physical_size
        if not chosen:
            raise RuntimeError("could not read screen size")
        return chosen

    def screencap(self) -> np.ndarray:
        raw = self.run(["exec-out", "screencap", "-p"], timeout=8.0, binary=True)
        img = cv2.imdecode(np.frombuffer(raw, np.uint8), cv2.IMREAD_COLOR)
        if img is None:
            raise RuntimeError("screencap decode failed")
        return img

    def tap(self, x: int, y: int) -> None:
        self.shell(f"input tap {int(x)} {int(y)}", timeout=4.0)

    def swipe(self, x1: int, y1: int, x2: int, y2: int, ms: int) -> None:
        self.shell(
            f"input swipe {int(x1)} {int(y1)} {int(x2)} {int(y2)} {max(1, int(ms))}",
            timeout=4.0,
        )

    def motionevent(self, action: str, x: int, y: int) -> None:
        self.shell(f"input motionevent {action} {int(x)} {int(y)}", timeout=4.0)


# ================================================================ CAPTURE
class ScrcpyStream(threading.Thread):
    """High-rate screen stream via scrcpy-client."""

    def __init__(self, serial: str, max_fps: int, log):
        super().__init__(daemon=True)
        self.serial = serial
        self.max_fps = max(1, int(max_fps))
        self.log = log
        self._latest: Optional[np.ndarray] = None
        self._lock = threading.Lock()
        self._stop_evt = threading.Event()
        self.client = None
        self.error: Optional[str] = None

    @staticmethod
    def _decode_frame(frame: Any) -> Optional[np.ndarray]:
        if frame is None:
            return None
        if isinstance(frame, np.ndarray):
            return frame if frame.size > 0 else None
        arr = getattr(frame, "array", None)
        if isinstance(arr, np.ndarray):
            return arr if arr.size > 0 else None
        try:
            buf = np.frombuffer(frame, np.uint8)
            decoded = cv2.imdecode(buf, cv2.IMREAD_COLOR)
            return decoded if decoded is not None and decoded.size > 0 else None
        except Exception:
            return None

    def _on_frame(self, frame: Any) -> None:
        if self._stop_evt.is_set():
            return
        arr = self._decode_frame(frame)
        if arr is not None:
            with self._lock:
                self._latest = arr.copy()

    def _start_client(self) -> bool:
        if _ScrcpyClient is None:
            self.error = "scrcpy-client not installed"
            return False

        base_kwargs: Dict[str, Any] = {
            "device": self.serial or None,
            "max_fps": self.max_fps,
            "max_size": 1280,
            "bitrate": 16_000_000,
        }
        attempts = [
            {**base_kwargs, "stay_awake": True},
            base_kwargs,
        ]
        for kwargs in attempts:
            try:
                client = _ScrcpyClient(**kwargs)
                if hasattr(client, "add_listener"):
                    client.add_listener("frame", self._on_frame)
                client.start(threaded=True)
                self.client = client
                self.error = None
                return True
            except TypeError as exc:
                self.error = str(exc)
                self.client = None
            except Exception as exc:
                self.error = str(exc)
                self.client = None
                return False
        return False

    def run(self) -> None:
        if not self._start_client():
            self.log(f"[capture] scrcpy unavailable: {self.error}")
            return
        try:
            if hasattr(self.client, "add_listener"):
                while not self._stop_evt.is_set():
                    if hasattr(self.client, "alive") and not self.client.alive:
                        break
                    self._stop_evt.wait(0.1)
            elif hasattr(self.client, "__iter__"):
                for frame in self.client:
                    if self._stop_evt.is_set():
                        break
                    self._on_frame(frame)
            else:
                period = 1.0 / self.max_fps
                while not self._stop_evt.is_set():
                    if hasattr(self.client, "alive") and not self.client.alive:
                        break
                    self._on_frame(getattr(self.client, "last_frame", None))
                    self._stop_evt.wait(period)
        except Exception as exc:
            if not self._stop_evt.is_set():
                self.error = str(exc)
                self.log(f"[capture] stream stopped: {exc}")
        finally:
            self._cleanup_client()

    def latest(self) -> Optional[np.ndarray]:
        with self._lock:
            return self._latest

    def _cleanup_client(self) -> None:
        client = self.client
        self.client = None
        if client is not None:
            try:
                client.stop()
            except Exception:
                pass

    def stop(self) -> None:
        self._stop_evt.set()
        self._cleanup_client()


class ScreencapStream(threading.Thread):
    """Fallback stream using repeated adb screencap."""

    def __init__(self, adb: Adb, max_fps: int, log):
        super().__init__(daemon=True)
        self.adb = adb
        self.period = 1.0 / max(1, int(max_fps))
        self.log = log
        self._latest: Optional[np.ndarray] = None
        self._lock = threading.Lock()
        self._stop_evt = threading.Event()

    def run(self) -> None:
        while not self._stop_evt.is_set():
            t0 = time.perf_counter()
            try:
                img = self.adb.screencap()
                if img is not None and img.size > 0:
                    with self._lock:
                        self._latest = img
            except Exception as exc:
                if not self._stop_evt.is_set():
                    self.log(f"[capture] {exc}")
                self._stop_evt.wait(0.4)
            elapsed = time.perf_counter() - t0
            rem = self.period - elapsed
            if rem > 0 and not self._stop_evt.is_set():
                self._stop_evt.wait(rem)

    def latest(self) -> Optional[np.ndarray]:
        with self._lock:
            return self._latest

    def stop(self) -> None:
        self._stop_evt.set()


# ================================================================ DETECTOR
@dataclass
class Target:
    x1: int
    y1: int
    x2: int
    y2: int
    score: float
    label: str = "enemy"

    @property
    def cx(self) -> float:
        return (self.x1 + self.x2) / 2.0

    @property
    def cy(self) -> float:
        return (self.y1 + self.y2) / 2.0

    @property
    def area(self) -> int:
        return max(1, (self.x2 - self.x1) * (self.y2 - self.y1))


class Detector:
    def __init__(self, log):
        self.log = log
        self._yolo = None
        self._yolo_path = ""
        self._template = None
        self._template_path = ""
        self._template_scaled: List[np.ndarray] = []

    def _ensure_assets(self, cfg: Config) -> None:
        mode = cfg.det_mode

        if mode in ("yolo", "hybrid"):
            if cfg.yolo_model != self._yolo_path:
                self._yolo_path = cfg.yolo_model
                self._yolo = None
                if _YOLO is not None and cfg.yolo_model and os.path.isfile(cfg.yolo_model):
                    try:
                        self._yolo = _YOLO(cfg.yolo_model)
                        self.log(f"[detect] YOLO loaded: {cfg.yolo_model}")
                    except Exception as exc:
                        self.log(f"[detect] YOLO load failed: {exc}")
                        self._yolo = None
        else:
            self._yolo = None
            self._yolo_path = ""

        if mode in ("template", "hybrid"):
            if cfg.template_path != self._template_path:
                self._template_path = cfg.template_path
                self._template = None
                self._template_scaled = []
                if cfg.template_path and os.path.isfile(cfg.template_path):
                    tpl = cv2.imread(cfg.template_path, cv2.IMREAD_COLOR)
                    if tpl is not None and tpl.size > 0:
                        self._template = tpl
                        tgray = cv2.cvtColor(tpl, cv2.COLOR_BGR2GRAY)
                        for scale in np.linspace(0.55, 1.6, 7):
                            tw = int(tgray.shape[1] * scale)
                            th = int(tgray.shape[0] * scale)
                            if tw >= 8 and th >= 8:
                                self._template_scaled.append(cv2.resize(tgray, (tw, th)))
                        self.log(f"[detect] template loaded: {tpl.shape[1]}x{tpl.shape[0]}")
        else:
            self._template = None
            self._template_path = ""
            self._template_scaled = []

    def _nametag(self, frame: np.ndarray, cfg: Config) -> List[Target]:
        hsv = cv2.cvtColor(frame, cv2.COLOR_BGR2HSV)
        m1 = cv2.inRange(hsv, np.array(cfg.hsv_low1, dtype=np.uint8), np.array(cfg.hsv_high1, dtype=np.uint8))
        m2 = cv2.inRange(hsv, np.array(cfg.hsv_low2, dtype=np.uint8), np.array(cfg.hsv_high2, dtype=np.uint8))
        mask = cv2.bitwise_or(m1, m2)
        mask = cv2.dilate(mask, np.ones((3, 9), np.uint8), iterations=2)

        fh, _ = frame.shape[:2]
        contours, _ = cv2.findContours(mask, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
        out: List[Target] = []
        for cnt in contours:
            x, y, w, h = cv2.boundingRect(cnt)
            area = w * h
            if not (cfg.min_area <= area <= cfg.max_area):
                continue
            if h <= 0 or h > fh * cfg.max_box_h_ratio:
                continue
            ratio = w / float(h)
            if not (1.3 <= ratio <= 14.0):
                continue
            score = min(1.0, area / 1200.0) * 0.7 + min(1.0, ratio / 8.0) * 0.3
            out.append(Target(x, y, x + w, y + h, score, "nametag"))
        return out

    def _template_match(self, frame: np.ndarray, cfg: Config) -> List[Target]:
        if not self._template_scaled:
            return []
        gray = cv2.cvtColor(frame, cv2.COLOR_BGR2GRAY)
        candidates: List[Target] = []
        for resized in self._template_scaled:
            th, tw = resized.shape[:2]
            if tw >= gray.shape[1] or th >= gray.shape[0]:
                continue
            res = cv2.matchTemplate(gray, resized, cv2.TM_CCOEFF_NORMED)
            ys, xs = np.where(res >= cfg.template_thresh)
            for y, x in zip(ys, xs):
                candidates.append(
                    Target(int(x), int(y), int(x + tw), int(y + th), float(res[y, x]), "tpl")
                )
        candidates.sort(key=lambda t: t.score, reverse=True)
        kept: List[Target] = []
        for t in candidates:
            if all(abs(t.cx - k.cx) > 14 or abs(t.cy - k.cy) > 14 for k in kept):
                kept.append(t)
            if len(kept) >= 24:
                break
        return kept

    def _yolo_detect(self, frame: np.ndarray, cfg: Config) -> List[Target]:
        if self._yolo is None:
            return []
        try:
            res = self._yolo.predict(frame, conf=cfg.yolo_conf, verbose=False)[0]
        except Exception as exc:
            self.log(f"[detect] yolo inference: {exc}")
            return []
        out: List[Target] = []
        if res.boxes is None:
            return out
        for box in res.boxes:
            x1, y1, x2, y2 = (int(v) for v in box.xyxy[0].tolist())
            out.append(Target(x1, y1, x2, y2, float(box.conf[0]), "yolo"))
        return out

    @staticmethod
    def _nms(targets: List[Target], iou_thresh: float = 0.45) -> List[Target]:
        if len(targets) <= 1:
            return targets
        ordered = sorted(targets, key=lambda t: t.score, reverse=True)
        kept: List[Target] = []
        for t in ordered:
            overlap = False
            for k in kept:
                ix1 = max(t.x1, k.x1)
                iy1 = max(t.y1, k.y1)
                ix2 = min(t.x2, k.x2)
                iy2 = min(t.y2, k.y2)
                iw = max(0, ix2 - ix1)
                ih = max(0, iy2 - iy1)
                inter = iw * ih
                if inter > 0:
                    union = t.area + k.area - inter
                    if union > 0 and (inter / float(union)) > iou_thresh:
                        overlap = True
                        break
            if not overlap:
                kept.append(t)
        return kept

    def detect(self, frame: np.ndarray, cfg: Config) -> List[Target]:
        self._ensure_assets(cfg)
        mode = cfg.det_mode
        if mode == "nametag":
            return self._nametag(frame, cfg)
        if mode == "template":
            return self._template_match(frame, cfg)
        if mode == "yolo":
            return self._yolo_detect(frame, cfg)
        combined = (
            self._nametag(frame, cfg)
            + self._template_match(frame, cfg)
            + self._yolo_detect(frame, cfg)
        )
        return self._nms(combined)


# =================================================================== ENGINE
class AimEngine(threading.Thread):
    def __init__(
        self,
        cfg_store: ThreadSafeConfig,
        adb: Adb,
        stream,
        log,
        preview_q: queue.Queue,
    ):
        super().__init__(daemon=True)
        self.cfg_store = cfg_store
        self.adb = adb
        self.stream = stream
        self.log = log
        self.preview_q = preview_q
        self.detector = Detector(log)

        self._state_lock = threading.Lock()
        self._armed = False
        self._touch_enabled = True
        self._stop_evt = threading.Event()

        self.screen: Tuple[int, int] = (0, 0)
        self._last_bot = 0.0
        self._last_fire = 0.0
        self._lock_since: Optional[float] = None
        self._last_target_key: Optional[Tuple[int, int]] = None
        self.fps = 0.0

    @property
    def armed(self) -> bool:
        with self._state_lock:
            return self._armed

    @armed.setter
    def armed(self, val: bool) -> None:
        with self._state_lock:
            self._armed = bool(val)
            if not self._armed:
                self._lock_since = None
                self._last_target_key = None

    @property
    def touch_enabled(self) -> bool:
        with self._state_lock:
            return self._touch_enabled

    @touch_enabled.setter
    def touch_enabled(self, val: bool) -> None:
        with self._state_lock:
            self._touch_enabled = bool(val)
            if not self._touch_enabled:
                self._lock_since = None

    @staticmethod
    def _match_orientation(screen_wh: Tuple[int, int], frame_wh: Tuple[int, int]) -> Tuple[int, int]:
        sw, sh = screen_wh
        fw, fh = frame_wh
        if sw <= 0 or sh <= 0:
            return fw, fh
        if fw > 0 and fh > 0 and (fw > fh) != (sw > sh):
            return sh, sw
        return sw, sh

    def _refresh_geometry(self, force: bool = False) -> None:
        if not force and self.screen != (0, 0):
            return
        try:
            w, h = self.adb.screen_size()
            if w > 0 and h > 0:
                self.screen = (w, h)
        except Exception:
            pass

    @staticmethod
    def _frame_to_screen_coords(
        x_det: float,
        y_det: float,
        det_scale: float,
        frame_wh: Tuple[int, int],
        screen_wh: Tuple[int, int],
    ) -> Tuple[float, float]:
        fw, fh = frame_wh
        sw, sh = screen_wh
        x_frame = x_det / det_scale
        y_frame = y_det / det_scale
        if fw <= 0 or fh <= 0 or sw <= 0 or sh <= 0:
            return x_frame, y_frame
        sx = (x_frame / float(fw)) * float(sw)
        sy = (y_frame / float(fh)) * float(sh)
        return sx, sy

    def _in_fov(self, sx: float, sy: float, crosshair: Tuple[int, int], cfg: Config) -> bool:
        cx, cy = crosshair
        r = max(1, cfg.fov_radius)
        if cfg.fov_mode == "box":
            return abs(sx - cx) <= r and abs(sy - cy) <= r
        return ((sx - cx) ** 2 + (sy - cy) ** 2) <= r ** 2

    def _pick(
        self,
        targets: List[Target],
        det_scale: float,
        frame_wh: Tuple[int, int],
        screen_wh: Tuple[int, int],
        crosshair: Tuple[int, int],
        cfg: Config,
    ) -> Optional[Tuple[Target, float, float, float]]:
        cx, cy = crosshair
        best = None
        best_score = -1e9
        for t in targets:
            sx, sy = self._frame_to_screen_coords(t.cx, t.cy, det_scale, frame_wh, screen_wh)
            if not self._in_fov(sx, sy, crosshair, cfg):
                continue
            dist = ((sx - cx) ** 2 + (sy - cy) ** 2) ** 0.5
            screen_area = (t.area / (det_scale ** 2)) * (
                (screen_wh[0] / max(1.0, float(frame_wh[0])))
                * (screen_wh[1] / max(1.0, float(frame_wh[1])))
            )
            score = -dist + min(screen_area, 6000.0) * 0.012
            if score > best_score:
                best_score = score
                best = (t, sx, sy, dist)
        return best

    def _nudge(
        self,
        dx: float,
        dy: float,
        duration: int,
        crosshair: Tuple[int, int],
        screen_wh: Tuple[int, int],
        cfg: Config,
    ) -> None:
        w, h = screen_wh
        if w <= 0 or h <= 0:
            return
        cx, cy = crosshair
        move_x = dx * cfg.sens_x
        move_y = dy * cfg.sens_y

        # Clamp movement vector rather than clamping to screen corners
        mag = (move_x * move_x + move_y * move_y) ** 0.5
        max_drag = min(w, h) * 0.35
        if mag > max_drag and mag > 1e-6:
            ratio = max_drag / mag
            move_x *= ratio
            move_y *= ratio

        # Keep anchor within right/safe region if possible, without clipping direction
        anchor_x = int(_clamp(cx, w * 0.25, w * 0.85))
        anchor_y = int(_clamp(cy, h * 0.15, h * 0.85))
        tx = int(_clamp(anchor_x + move_x, 2, w - 2))
        ty = int(_clamp(anchor_y + move_y, 2, h - 2))

        if tx == anchor_x and ty == anchor_y:
            return

        if cfg.inject_mode == "motionevent":
            try:
                self.adb.motionevent("DOWN", anchor_x, anchor_y)
                self.adb.motionevent("MOVE", tx, ty)
                self.adb.motionevent("UP", tx, ty)
                return
            except Exception:
                pass
        self.adb.swipe(anchor_x, anchor_y, tx, ty, max(1, int(duration)))

    def _maybe_fire(self, dist: float, target_key: Tuple[int, int], cfg: Config) -> None:
        if not cfg.fire_enabled:
            self._lock_since = None
            return
        bx, by = cfg.fire_button
        if bx <= 0 or by <= 0:
            return

        lock_threshold_px = 45.0
        now = time.perf_counter()

        if dist > lock_threshold_px or self._last_target_key != target_key:
            self._lock_since = now
            return

        if self._lock_since is None:
            self._lock_since = now
            return

        elapsed_after_ms = (now - self._lock_since) * 1000.0
        if elapsed_after_ms < cfg.fire_after_ms:
            return

        min_interval_ms = max(20, cfg.fire_hold_ms) + 60
        if (now - self._last_fire) * 1000.0 < min_interval_ms:
            return

        self._last_fire = now
        try:
            hold = max(15, int(cfg.fire_hold_ms))
            # Short press/hold via swipe of 0px or tap
            if hold <= 60:
                self.adb.tap(bx, by)
            else:
                self.adb.swipe(bx, by, bx, by, hold)
        except Exception:
            pass

    def _push_preview(self, item) -> None:
        # Keep only the freshest frame in preview queue to avoid lag
        try:
            while self.preview_q.qsize() >= 2:
                self.preview_q.get_nowait()
        except queue.Empty:
            pass
        try:
            self.preview_q.put_nowait(item)
        except queue.Full:
            pass

    def run(self) -> None:
        self._refresh_geometry(force=True)
        frames = 0
        t_last = time.perf_counter()

        while not self._stop_evt.is_set():
            try:
                self._tick()
                frames += 1
            except Exception as exc:
                if not self._stop_evt.is_set():
                    self.log(f"[engine] {exc}")
                self._stop_evt.wait(0.05)

            now = time.perf_counter()
            dt = now - t_last
            if dt >= 1.0:
                self.fps = frames / dt
                frames = 0
                t_last = now
                if self.screen == (0, 0):
                    self._refresh_geometry(force=True)

            cfg = self.cfg_store.snapshot()
            if cfg.capture_mode == "screencap":
                self._stop_evt.wait(0.01)

    def _tick(self) -> None:
        frame = self.stream.latest()
        if frame is None:
            self._stop_evt.wait(0.01)
            return

        cfg = self.cfg_store.snapshot()
        fh, fw = frame.shape[:2]
        if self.screen == (0, 0):
            self.screen = (fw, fh)
        sw, sh = self._match_orientation(self.screen, (fw, fh))
        crosshair = (sw // 2 + cfg.crosshair_off_x, sh // 2 + cfg.crosshair_off_y)

        scale = _clamp(cfg.detect_scale, 0.15, 1.0)
        small = (
            cv2.resize(frame, None, fx=scale, fy=scale, interpolation=cv2.INTER_AREA)
            if scale < 1.0
            else frame
        )

        targets = self.detector.detect(small, cfg)
        picked = self._pick(targets, scale, (fw, fh), (sw, sh), crosshair, cfg)

        # Convert boxes to frame coordinates for preview
        boxes = [
            (
                int(_clamp(t.x1 / scale, 0, fw)),
                int(_clamp(t.y1 / scale, 0, fh)),
                int(_clamp(t.x2 / scale, 0, fw)),
                int(_clamp(t.y2 / scale, 0, fh)),
                t.label,
            )
            for t in targets
        ]

        is_armed = self.armed
        locked = picked is not None
        self._push_preview((frame, boxes, locked, (fw, fh), (sw, sh)))

        if not (is_armed and picked is not None):
            self._lock_since = None
            return

        # F2 disables all ADB touch injection while keeping capture/detection alive.
        if not self.touch_enabled:
            self._lock_since = None
            return

        chosen, sx_center, sy_center, dist = picked
        box_h_frame = max(1.0, float(chosen.y2 - chosen.y1)) / scale
        box_h_screen = box_h_frame * (sh / max(1.0, float(fh)))

        aim_x = sx_center
        aim_y = sy_center + box_h_screen * cfg.head_offset
        dx = aim_x - crosshair[0]
        dy = aim_y - crosshair[1]
        aim_dist = (dx * dx + dy * dy) ** 0.5

        target_key = (int(sx_center // 25), int(sy_center // 25))
        self._last_target_key = target_key

        if aim_dist > cfg.deadzone:
            max_step = max(1, cfg.max_step)
            if cfg.aimlock_enabled:
                k = _clamp(cfg.smooth, 0.05, 1.0)
                step_x = _clamp(dx * k, -max_step, max_step)
                step_y = _clamp(dy * k, -max_step, max_step)
                self._nudge(step_x, step_y, cfg.aim_duration_ms, crosshair, (sw, sh), cfg)
            elif cfg.aimbot_enabled:
                now = time.perf_counter()
                if (now - self._last_bot) * 1000.0 >= cfg.bot_cooldown_ms:
                    self._last_bot = now
                    step_x = _clamp(dx, -max_step, max_step)
                    step_y = _clamp(dy, -max_step, max_step)
                    self._nudge(step_x, step_y, cfg.aim_duration_ms, crosshair, (sw, sh), cfg)

        self._maybe_fire(aim_dist, target_key, cfg)

    def stop(self) -> None:
        self._stop_evt.set()


# ====================================================================== GUI
def run_gui() -> None:
    import tkinter as tk
    from tkinter import filedialog, messagebox, ttk

    cfg_store = ThreadSafeConfig(Config())
    log_q: queue.Queue = queue.Queue()
    preview_q: queue.Queue = queue.Queue(maxsize=4)

    state: Dict[str, Any] = {
        "adb": None,
        "stream": None,
        "engine": None,
        "photo": None,
        "prev_screen_timeout": None,
        "hotkeys_registered": False,
    }

    root = tk.Tk()
    root.title("CODM USB Aim Assist")
    root.geometry("1260x800")
    root.minsize(1020, 660)

    def log(msg: str) -> None:
        log_q.put(f"{time.strftime('%H:%M:%S')}  {msg}")

    v: Dict[str, Any] = {}
    entry_keys = {
        "adb_path",
        "serial",
        "template_path",
        "yolo_model",
        "hsv_low1",
        "hsv_high1",
        "hsv_low2",
        "hsv_high2",
    }
    syncing_vars = False
    base_cfg = cfg_store.snapshot()

    def make_var(name: str, kind=tk.StringVar, value=None):
        val = getattr(base_cfg, name) if value is None else value
        v[name] = kind(value=val)
        return v[name]

    # ------------------------------------------------------------ layout
    left = ttk.Frame(root, padding=8)
    left.pack(side="left", fill="y")
    right = ttk.Frame(root, padding=8)
    right.pack(side="right", fill="both", expand=True)

    nb = ttk.Notebook(left)
    nb.pack(fill="both", expand=True)

    # ---------- TAB: connection
    t_conn = ttk.Frame(nb, padding=10)
    nb.add(t_conn, text="Connection")

    ttk.Label(t_conn, text="ADB path").grid(row=0, column=0, sticky="w")
    ttk.Entry(t_conn, textvariable=make_var("adb_path"), width=26).grid(row=0, column=1, sticky="we")

    ttk.Label(t_conn, text="Serial").grid(row=1, column=0, sticky="w")
    serial_cb = ttk.Combobox(t_conn, textvariable=make_var("serial"), width=24)
    serial_cb.grid(row=1, column=1, sticky="we")

    def refresh_devices() -> None:
        try:
            adb = Adb(v["adb_path"].get().strip(), "")
            devs = adb.list_devices()
            serial_cb["values"] = devs
            if devs and not v["serial"].get().strip():
                v["serial"].set(devs[0])
            log(f"devices: {devs or 'none'}")
        except Exception as exc:
            log(f"adb error: {exc}")

    ttk.Button(t_conn, text="Refresh devices", command=refresh_devices).grid(
        row=2, column=0, columnspan=2, sticky="we", pady=(6, 0)
    )

    ttk.Label(t_conn, text="Capture mode").grid(row=3, column=0, sticky="w", pady=(12, 0))
    ttk.Combobox(
        t_conn,
        textvariable=make_var("capture_mode"),
        state="readonly",
        values=["scrcpy", "screencap"],
    ).grid(row=3, column=1, sticky="we", pady=(12, 0))

    ttk.Label(t_conn, text="Inject mode").grid(row=4, column=0, sticky="w")
    ttk.Combobox(
        t_conn,
        textvariable=make_var("inject_mode"),
        state="readonly",
        values=["swipe", "motionevent"],
    ).grid(row=4, column=1, sticky="we")

    ttk.Label(t_conn, text="Target FPS").grid(row=5, column=0, sticky="w")
    ttk.Spinbox(
        t_conn, from_=5, to=60, textvariable=make_var("target_fps", tk.IntVar)
    ).grid(row=5, column=1, sticky="we")

    ttk.Label(t_conn, text="Detection scale").grid(row=6, column=0, sticky="w")
    ttk.Scale(
        t_conn, from_=0.15, to=1.0, variable=make_var("detect_scale", tk.DoubleVar), orient="horizontal"
    ).grid(row=6, column=1, sticky="we")

    conn_btn = ttk.Button(t_conn, text="Connect")
    conn_btn.grid(row=7, column=0, columnspan=2, sticky="we", pady=(14, 4))

    def test_tap() -> None:
        adb = state["adb"]
        if not adb:
            messagebox.showwarning("CODM Assist", "Connect first")
            return
        try:
            w, h = adb.screen_size()
            adb.tap(w // 2, h // 2)
            log(f"test tap @ {w // 2},{h // 2}")
        except Exception as exc:
            log(f"tap failed: {exc}")

    ttk.Button(t_conn, text="Test tap (screen centre)", command=test_tap).grid(
        row=8, column=0, columnspan=2, sticky="we"
    )

    # ---------- TAB: detection
    t_det = ttk.Frame(nb, padding=10)
    nb.add(t_det, text="Detection")

    ttk.Label(t_det, text="Mode").grid(row=0, column=0, sticky="w")
    ttk.Combobox(
        t_det,
        textvariable=make_var("det_mode"),
        state="readonly",
        values=["nametag", "template", "yolo", "hybrid"],
    ).grid(row=0, column=1, sticky="we")

    ttk.Label(t_det, text="Min area").grid(row=1, column=0, sticky="w")
    ttk.Spinbox(
        t_det, from_=10, to=10000, textvariable=make_var("min_area", tk.IntVar)
    ).grid(row=1, column=1, sticky="we")

    ttk.Label(t_det, text="Max area").grid(row=2, column=0, sticky="w")
    ttk.Spinbox(
        t_det, from_=500, to=500000, increment=1000, textvariable=make_var("max_area", tk.IntVar)
    ).grid(row=2, column=1, sticky="we")

    ttk.Label(t_det, text="Template file").grid(row=3, column=0, sticky="w", pady=(10, 0))
    tpl_row = ttk.Frame(t_det)
    tpl_row.grid(row=3, column=1, sticky="we", pady=(10, 0))
    ttk.Entry(tpl_row, textvariable=make_var("template_path"), width=18).pack(
        side="left", fill="x", expand=True
    )
    ttk.Button(
        tpl_row,
        text="…",
        width=3,
        command=lambda: v["template_path"].set(
            filedialog.askopenfilename(filetypes=[("image", "*.png *.jpg *.jpeg")])
        ),
    ).pack(side="left")

    ttk.Label(t_det, text="Template threshold").grid(row=4, column=0, sticky="w")
    ttk.Scale(
        t_det,
        from_=0.3,
        to=0.95,
        variable=make_var("template_thresh", tk.DoubleVar),
        orient="horizontal",
    ).grid(row=4, column=1, sticky="we")

    ttk.Label(t_det, text="YOLO model").grid(row=5, column=0, sticky="w", pady=(10, 0))
    yolo_row = ttk.Frame(t_det)
    yolo_row.grid(row=5, column=1, sticky="we", pady=(10, 0))
    ttk.Entry(yolo_row, textvariable=make_var("yolo_model"), width=18).pack(
        side="left", fill="x", expand=True
    )
    ttk.Button(
        yolo_row,
        text="…",
        width=3,
        command=lambda: v["yolo_model"].set(
            filedialog.askopenfilename(filetypes=[("model", "*.pt *.onnx")])
        ),
    ).pack(side="left")

    ttk.Label(t_det, text="YOLO confidence").grid(row=6, column=0, sticky="w")
    ttk.Scale(
        t_det,
        from_=0.1,
        to=0.9,
        variable=make_var("yolo_conf", tk.DoubleVar),
        orient="horizontal",
    ).grid(row=6, column=1, sticky="we")

    ttk.Separator(t_det, orient="horizontal").grid(row=7, column=0, columnspan=2, sticky="we", pady=10)

    ttk.Label(t_det, text="HSV1 low (H,S,V)").grid(row=8, column=0, sticky="w")
    v["hsv_low1"] = tk.StringVar(value=",".join(map(str, base_cfg.hsv_low1)))
    ttk.Entry(t_det, textvariable=v["hsv_low1"], width=14).grid(row=8, column=1, sticky="we")

    ttk.Label(t_det, text="HSV1 high (H,S,V)").grid(row=9, column=0, sticky="w")
    v["hsv_high1"] = tk.StringVar(value=",".join(map(str, base_cfg.hsv_high1)))
    ttk.Entry(t_det, textvariable=v["hsv_high1"], width=14).grid(row=9, column=1, sticky="we")

    ttk.Label(t_det, text="HSV2 low (H,S,V)").grid(row=10, column=0, sticky="w")
    v["hsv_low2"] = tk.StringVar(value=",".join(map(str, base_cfg.hsv_low2)))
    ttk.Entry(t_det, textvariable=v["hsv_low2"], width=14).grid(row=10, column=1, sticky="we")

    ttk.Label(t_det, text="HSV2 high (H,S,V)").grid(row=11, column=0, sticky="w")
    v["hsv_high2"] = tk.StringVar(value=",".join(map(str, base_cfg.hsv_high2)))
    ttk.Entry(t_det, textvariable=v["hsv_high2"], width=14).grid(row=11, column=1, sticky="we")

    # ---------- TAB: aim
    t_aim = ttk.Frame(nb, padding=10)
    nb.add(t_aim, text="Aim")

    v["aimbot_enabled"] = tk.BooleanVar(value=base_cfg.aimbot_enabled)
    v["aimlock_enabled"] = tk.BooleanVar(value=base_cfg.aimlock_enabled)
    v["fire_enabled"] = tk.BooleanVar(value=base_cfg.fire_enabled)

    ttk.Checkbutton(t_aim, text="Aimbot (flick snap)", variable=v["aimbot_enabled"]).grid(
        row=0, column=0, columnspan=2, sticky="w"
    )
    ttk.Checkbutton(t_aim, text="Aimlock (continuous track)", variable=v["aimlock_enabled"]).grid(
        row=1, column=0, columnspan=2, sticky="w"
    )
    ttk.Checkbutton(t_aim, text="Auto fire on lock", variable=v["fire_enabled"]).grid(
        row=2, column=0, columnspan=2, sticky="w", pady=(0, 8)
    )

    aim_rows = [
        ("FOV mode", "fov_mode", tk.StringVar, None, None, None),
        ("FOV radius", "fov_radius", tk.IntVar, 80, 1400, 20),
        ("Sensitivity X", "sens_x", tk.DoubleVar, 0.2, 3.0, None),
        ("Sensitivity Y", "sens_y", tk.DoubleVar, 0.2, 3.0, None),
        ("Smoothing (lock)", "smooth", tk.DoubleVar, 0.05, 1.0, None),
        ("Max step px", "max_step", tk.IntVar, 20, 800, 10),
        ("Head offset", "head_offset", tk.DoubleVar, -1.0, 1.0, None),
        ("Deadzone px", "deadzone", tk.IntVar, 0, 60, 1),
        ("Aimbot cooldown ms", "bot_cooldown_ms", tk.IntVar, 30, 1000, 10),
        ("Drag duration ms", "aim_duration_ms", tk.IntVar, 10, 400, 5),
        ("Crosshair offset X", "crosshair_off_x", tk.IntVar, -400, 400, 1),
        ("Crosshair offset Y", "crosshair_off_y", tk.IntVar, -400, 400, 1),
    ]
    for idx, (label, key, kind, lo, hi, step) in enumerate(aim_rows, start=3):
        ttk.Label(t_aim, text=label).grid(row=idx, column=0, sticky="w")
        v[key] = kind(value=getattr(base_cfg, key))
        if kind is tk.StringVar:
            ttk.Combobox(
                t_aim, textvariable=v[key], width=12, state="readonly", values=["circle", "box"]
            ).grid(row=idx, column=1, sticky="we")
        elif kind is tk.DoubleVar:
            ttk.Scale(t_aim, from_=lo, to=hi, variable=v[key], orient="horizontal").grid(
                row=idx, column=1, sticky="we"
            )
        else:
            ttk.Spinbox(
                t_aim, textvariable=v[key], width=12, from_=lo, to=hi, increment=step
            ).grid(row=idx, column=1, sticky="we")

    # ---------- TAB: fire
    t_fire = ttk.Frame(nb, padding=10)
    nb.add(t_fire, text="Fire")

    ttk.Label(t_fire, text="Fire button X").grid(row=0, column=0, sticky="w")
    v["fire_button_x"] = tk.IntVar(value=base_cfg.fire_button[0])
    ttk.Spinbox(t_fire, from_=0, to=4000, textvariable=v["fire_button_x"]).grid(row=0, column=1, sticky="we")

    ttk.Label(t_fire, text="Fire button Y").grid(row=1, column=0, sticky="w")
    v["fire_button_y"] = tk.IntVar(value=base_cfg.fire_button[1])
    ttk.Spinbox(t_fire, from_=0, to=4000, textvariable=v["fire_button_y"]).grid(row=1, column=1, sticky="we")

    ttk.Label(t_fire, text="Fire after ms").grid(row=2, column=0, sticky="w")
    v["fire_after_ms"] = tk.IntVar(value=base_cfg.fire_after_ms)
    ttk.Spinbox(t_fire, from_=0, to=1000, increment=10, textvariable=v["fire_after_ms"]).grid(
        row=2, column=1, sticky="we"
    )

    ttk.Label(t_fire, text="Fire hold ms").grid(row=3, column=0, sticky="w")
    v["fire_hold_ms"] = tk.IntVar(value=base_cfg.fire_hold_ms)
    ttk.Spinbox(t_fire, from_=20, to=500, increment=10, textvariable=v["fire_hold_ms"]).grid(
        row=3, column=1, sticky="we"
    )

    def test_fire_coord() -> None:
        adb = state["adb"]
        if not adb:
            messagebox.showwarning("CODM Assist", "Connect first")
            return
        bx, by = int(v["fire_button_x"].get()), int(v["fire_button_y"].get())
        try:
            adb.tap(bx, by)
            log(f"fire tap @ {bx},{by}")
        except Exception as exc:
            log(f"fire tap failed: {exc}")

    ttk.Button(t_fire, text="Test fire button", command=test_fire_coord).grid(
        row=4, column=0, columnspan=2, sticky="we", pady=(12, 0)
    )

    # ---------- TAB: profiles
    t_prof = ttk.Frame(nb, padding=10)
    nb.add(t_prof, text="Profiles")

    def apply_to_store(*_args) -> None:
        if syncing_vars:
            return

        def mutator(c: Config) -> None:
            for key, var_obj in v.items():
                if key in ("fire_button_x", "fire_button_y"):
                    continue
                if key in ("hsv_low1", "hsv_high1", "hsv_low2", "hsv_high2"):
                    setattr(c, key, _parse_hsv(str(var_obj.get()), getattr(c, key)))
                    continue
                if hasattr(c, key):
                    try:
                        val = var_obj.get()
                        cur = getattr(c, key)
                        if isinstance(cur, int) and not isinstance(cur, bool):
                            val = int(val)
                        elif isinstance(cur, float):
                            val = float(val)
                        elif isinstance(cur, bool):
                            val = bool(val)
                        elif isinstance(cur, str):
                            val = str(val)
                        setattr(c, key, val)
                    except Exception:
                        pass
            try:
                fx = int(v["fire_button_x"].get())
                fy = int(v["fire_button_y"].get())
                c.fire_button = (fx, fy)
            except Exception:
                pass

        cfg_store.update(mutator)

    for _key, _var in v.items():
        if _key not in entry_keys:
            _var.trace_add("write", apply_to_store)

    def _bind_entry_commits(widget: tk.Widget) -> None:
        for child in widget.winfo_children():
            if isinstance(child, (ttk.Entry, ttk.Combobox)):
                child.bind("<FocusOut>", apply_to_store, add="+")
                child.bind("<Return>", apply_to_store, add="+")
            _bind_entry_commits(child)

    _bind_entry_commits(nb)

    def save_profile() -> None:
        apply_to_store()
        path = filedialog.asksaveasfilename(
            defaultextension=".json", filetypes=[("profile", "*.json")]
        )
        if path:
            cfg_store.snapshot().save(path)
            log(f"profile saved: {path}")

    def load_profile() -> None:
        nonlocal syncing_vars
        path = filedialog.askopenfilename(filetypes=[("profile", "*.json")])
        if not path:
            return
        try:
            loaded = Config.load(path)
        except Exception as exc:
            log(f"profile load failed: {exc}")
            return

        cfg_store.replace(loaded)
        syncing_vars = True
        try:
            for key, var_obj in v.items():
                if key in ("fire_button_x", "fire_button_y"):
                    continue
                if key in ("hsv_low1", "hsv_high1", "hsv_low2", "hsv_high2"):
                    var_obj.set(",".join(map(str, getattr(loaded, key))))
                    continue
                if hasattr(loaded, key):
                    var_obj.set(getattr(loaded, key))
            v["fire_button_x"].set(loaded.fire_button[0])
            v["fire_button_y"].set(loaded.fire_button[1])
        finally:
            syncing_vars = False

        register_hotkeys(loaded)
        sync_button_labels(loaded)
        log(f"profile loaded: {path}")

    ttk.Button(t_prof, text="Save profile…", command=save_profile).pack(fill="x", pady=4)
    ttk.Button(t_prof, text="Load profile…", command=load_profile).pack(fill="x", pady=4)
    ttk.Button(t_prof, text="Apply settings now", command=apply_to_store).pack(fill="x", pady=4)

    ttk.Label(t_prof, text="Hotkeys", font=("TkDefaultFont", 9, "bold")).pack(pady=(14, 2))
    arm_hk_lbl = ttk.Label(t_prof, text=f"{base_cfg.hotkey_arm.upper()} = arm / disarm")
    arm_hk_lbl.pack(anchor="w")
    touch_hk_lbl = ttk.Label(t_prof, text=f"{base_cfg.hotkey_touch.upper()} = pause / resume touch injection")
    touch_hk_lbl.pack(anchor="w")
    quit_hk_lbl = ttk.Label(t_prof, text=f"{base_cfg.hotkey_quit.upper()} = quit")
    quit_hk_lbl.pack(anchor="w")

    # ---------- ARM button
    arm_btn = tk.Button(
        left,
        text=f"ARM  ({base_cfg.hotkey_arm.upper()})",
        font=("TkDefaultFont", 12, "bold"),
        bg="#2f4f2f",
        fg="white",
        relief="flat",
        height=2,
    )
    arm_btn.pack(fill="x", pady=(8, 0))
    touch_btn = tk.Button(
        left,
        text=f"PAUSE TOUCH  ({base_cfg.hotkey_touch.upper()})",
        font=("TkDefaultFont", 10, "bold"),
        bg="#8a6a20",
        fg="white",
        relief="flat",
        height=2,
    )
    touch_btn.pack(fill="x", pady=(5, 0))

    # ------------------------------------------------------------ preview
    canvas = tk.Canvas(right, bg="#101010", highlightthickness=0)
    canvas.pack(fill="both", expand=True)

    status = ttk.Label(right, text="idle", anchor="w")
    status.pack(fill="x")

    logbox = tk.Text(
        right, height=9, bg="#0b0b0b", fg="#9fe08f", font=("Consolas", 9), relief="flat"
    )
    logbox.pack(fill="x", pady=(6, 0))

    # ------------------------------------------------------------ lifecycle
    def stop_active_workers() -> None:
        eng = state.get("engine")
        st = state.get("stream")
        state["engine"] = None
        state["stream"] = None
        if eng is not None:
            eng.stop()
        if st is not None:
            st.stop()
        if eng is not None:
            eng.join(timeout=4.5)
        if st is not None:
            st.join(timeout=4.5)
        while True:
            try:
                preview_q.get_nowait()
            except queue.Empty:
                break

    def restore_screen_timeout() -> None:
        adb = state.get("adb")
        prev_val = state.get("prev_screen_timeout")
        if adb is not None and prev_val:
            try:
                adb.shell(f"settings put system screen_off_timeout {prev_val}", timeout=4.0)
            except Exception:
                pass
        state["prev_screen_timeout"] = None

    def connect() -> None:
        apply_to_store()
        stop_active_workers()
        restore_screen_timeout()

        cfg = cfg_store.snapshot()
        try:
            adb = Adb(cfg.adb_path, cfg.serial)
            devs = adb.list_devices()
            if cfg.serial and cfg.serial not in devs:
                raise RuntimeError(f"device '{cfg.serial}' not connected")
            if not devs:
                raise RuntimeError("no device with USB debugging enabled")

            active_serial = cfg.serial or devs[0]
            if not cfg.serial:
                v["serial"].set(active_serial)
                adb = Adb(cfg.adb_path, active_serial)

            w, h = adb.screen_size()
            state["adb"] = adb

            try:
                cur_timeout = adb.shell("settings get system screen_off_timeout", timeout=4.0).strip()
                if cur_timeout.isdigit():
                    state["prev_screen_timeout"] = cur_timeout
                adb.shell("settings put system screen_off_timeout 1800000", timeout=4.0)
            except Exception:
                pass

            if cfg.capture_mode == "scrcpy":
                stream = ScrcpyStream(active_serial, cfg.target_fps, log)
            else:
                stream = ScreencapStream(adb, cfg.target_fps, log)
            stream.start()
            state["stream"] = stream

            engine = AimEngine(cfg_store, adb, stream, log, preview_q)
            engine.start()
            state["engine"] = engine

            conn_btn.configure(text="Reconnect")
            log(f"connected {active_serial}  {w}x{h}")
        except Exception as exc:
            log(f"connect failed: {exc}")

    conn_btn.configure(command=connect)

    def sync_button_labels(cfg: Config) -> None:
        hk_arm = cfg.hotkey_arm.upper()
        hk_touch = cfg.hotkey_touch.upper()
        hk_quit = cfg.hotkey_quit.upper()
        arm_hk_lbl.configure(text=f"{hk_arm} = arm / disarm")
        touch_hk_lbl.configure(text=f"{hk_touch} = pause / resume touch injection")
        quit_hk_lbl.configure(text=f"{hk_quit} = quit")

        eng = state.get("engine")
        armed_now = bool(eng and eng.armed)
        touch_now = True if eng is None else eng.touch_enabled
        arm_btn.configure(
            bg="#8a2020" if armed_now else "#2f4f2f",
            text=f"DISARM  ({hk_arm})" if armed_now else f"ARM  ({hk_arm})",
        )
        touch_btn.configure(
            text=f"PAUSE TOUCH  ({hk_touch})" if touch_now else f"RESUME TOUCH  ({hk_touch})",
            bg="#8a6a20" if touch_now else "#2f4f2f",
        )

    def toggle_arm(_evt=None) -> None:
        eng = state.get("engine")
        if not eng:
            return
        eng.armed = not eng.armed
        sync_button_labels(cfg_store.snapshot())
        log("ARMED" if eng.armed else "disarmed")

    arm_btn.configure(command=toggle_arm)

    def toggle_touch(_evt=None) -> None:
        eng = state.get("engine")
        if not eng:
            log("connect first to toggle touch injection")
            return
        eng.touch_enabled = not eng.touch_enabled
        sync_button_labels(cfg_store.snapshot())
        log("touch injection ENABLED" if eng.touch_enabled else "touch injection PAUSED — manual camera control")

    touch_btn.configure(command=toggle_touch)

    def register_hotkeys(cfg: Config) -> None:
        if _keyboard is None:
            return
        if state.get("hotkeys_registered"):
            try:
                _keyboard.unhook_all_hotkeys()
            except Exception:
                pass
            state["hotkeys_registered"] = False
        try:
            _keyboard.add_hotkey(cfg.hotkey_arm, lambda: root.after(0, toggle_arm))
            _keyboard.add_hotkey(cfg.hotkey_touch, lambda: root.after(0, toggle_touch))
            _keyboard.add_hotkey(cfg.hotkey_quit, lambda: root.after(0, on_close))
            state["hotkeys_registered"] = True
        except Exception as exc:
            log(f"hotkeys unavailable: {exc}")

    def on_close() -> None:
        stop_active_workers()
        restore_screen_timeout()
        if _keyboard is not None and state.get("hotkeys_registered"):
            try:
                _keyboard.unhook_all_hotkeys()
            except Exception:
                pass
        root.destroy()

    # ------------------------------------------------------------ pump
    def pump() -> None:
        cfg = cfg_store.snapshot()

        try:
            while True:
                logbox.insert("end", log_q.get_nowait() + "\n")
                logbox.see("end")
        except queue.Empty:
            pass

        latest_item = None
        try:
            while True:
                latest_item = preview_q.get_nowait()
        except queue.Empty:
            pass

        if latest_item is not None:
            try:
                frame, boxes, locked, frame_wh, screen_wh = latest_item
                ch, cw = canvas.winfo_height(), canvas.winfo_width()
                if ch > 10 and cw > 10 and frame is not None and frame.size > 0:
                    fh, fw = frame.shape[:2]
                    s = min(cw / float(fw), ch / float(fh))
                    disp_w = max(1, int(fw * s))
                    disp_h = max(1, int(fh * s))
                    disp = cv2.resize(frame, (disp_w, disp_h), interpolation=cv2.INTER_LINEAR)

                    for x1, y1, x2, y2, label in boxes:
                        col = (0, 255, 0) if label == "nametag" else (255, 160, 0)
                        cv2.rectangle(
                            disp,
                            (int(x1 * s), int(y1 * s)),
                            (int(x2 * s), int(y2 * s)),
                            col,
                            1,
                        )

                    sw, sh = AimEngine._match_orientation(screen_wh, (fw, fh))
                    cx_screen = sw / 2.0 + cfg.crosshair_off_x
                    cy_screen = sh / 2.0 + cfg.crosshair_off_y

                    cx_disp = int((cx_screen / max(1.0, float(sw))) * disp_w)
                    cy_disp = int((cy_screen / max(1.0, float(sh))) * disp_h)
                    fov_disp_r = max(1, int((cfg.fov_radius / max(1.0, float(sw))) * disp_w))

                    cv2.drawMarker(disp, (cx_disp, cy_disp), (0, 255, 255), cv2.MARKER_CROSS, 16, 1)
                    if cfg.fov_mode == "box":
                        cv2.rectangle(
                            disp,
                            (cx_disp - fov_disp_r, cy_disp - fov_disp_r),
                            (cx_disp + fov_disp_r, cy_disp + fov_disp_r),
                            (90, 90, 255),
                            1,
                        )
                    else:
                        cv2.circle(disp, (cx_disp, cy_disp), fov_disp_r, (90, 90, 255), 1)

                    rgb = cv2.cvtColor(disp, cv2.COLOR_BGR2RGB)
                    ppm = f"P6 {disp_w} {disp_h} 255 ".encode("ascii") + rgb.tobytes()
                    photo = tk.PhotoImage(data=ppm, format="PPM")
                    state["photo"] = photo
                    canvas.delete("all")
                    canvas.create_image(cw // 2, ch // 2, image=photo)

                    eng = state.get("engine")
                    fps_str = f"{eng.fps:4.1f}" if eng else "-"
                    armed_now = bool(eng and eng.armed)
                    status.configure(
                        text=(
                            f"fps {fps_str} | targets {len(boxes)} | "
                            f"{'LOCKED' if locked else '—'} | "
                            f"{'ARMED' if armed_now else 'idle'} | "
                            f"touch {'ON' if (eng and eng.touch_enabled) else 'PAUSED'}"
                        )
                    )
            except Exception as exc:
                log(f"preview: {exc}")

        root.after(33, pump)

    root.protocol("WM_DELETE_WINDOW", on_close)
    register_hotkeys(base_cfg)
    refresh_devices()
    pump()
    root.mainloop()


# ===================================================================== main
def main() -> int:
    if "--check" in sys.argv:
        print("opencv", cv2.__version__)
        print("numpy", np.__version__)
        print("scrcpy-client", "ok" if _ScrcpyClient else "missing")
        print("ultralytics", "ok" if _YOLO else "missing")
        print("keyboard", "ok" if _keyboard else "missing")
        try:
            print("devices", Adb().list_devices())
        except Exception as exc:
            print("adb error:", exc)
        return 0
    run_gui()
    return 0


if __name__ == "__main__":
    sys.exit(main())