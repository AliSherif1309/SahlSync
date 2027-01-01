"""Cloud Sync engine for Sahl Sync for PC (v2.1.1).

Wraps rclone with:
- Native Win32 OneDrive Files On-Demand metadata scanning & dehydration (ctypes, no content reads)
- Native Win32 volume-label detection & sequential per-drive queues for external USB drives
- Profile storage in %LOCALAPPDATA%\\SahlSync\\cloud_profiles.json
- Multi-stage state machine: SEEDING -> INIT_BISYNC -> BISYNC_ACTIVE, ONE_WAY, and PULL
- Live stats parsing, log ring buffer, cancel/pause/safe-eject support
- Cloud Heartbeat (_sahl_pc_status.json) & Remote Commands (_sahl_pc_command.json)
- Background scheduler thread
"""
from __future__ import annotations

from collections import deque
import ctypes
from dataclasses import asdict, dataclass, field
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import re
import shutil
import socket
import subprocess
import sys
import threading
import time
from typing import Callable, Optional
import uuid

APP_VERSION = "2.1.1"
SENTINEL_NAME = "RCLONE_TEST"
STATUS_FILE_NAME = "_sahl_pc_status.json"
COMMAND_FILE_NAME = "_sahl_pc_command.json"

STATE_DIR = Path(os.environ.get("LOCALAPPDATA", Path.home())) / "SahlSync"
PROFILES_FILE = STATE_DIR / "cloud_profiles.json"
CLOUD_SETTINGS_FILE = STATE_DIR / "cloud_settings.json"
FILTERS_DIR = STATE_DIR / "filters"
LOGS_DIR = STATE_DIR / "logs"

# Windows file attribute flags (OneDrive Files On-Demand)
FILE_ATTRIBUTE_DIRECTORY = 0x00000010
FILE_ATTRIBUTE_REPARSE_POINT = 0x00000400
FILE_ATTRIBUTE_OFFLINE = 0x00001000
FILE_ATTRIBUTE_PINNED = 0x00080000
FILE_ATTRIBUTE_UNPINNED = 0x00100000
FILE_ATTRIBUTE_RECALL_ON_DATA_ACCESS = 0x00400000
INVALID_FILE_ATTRIBUTES = 0xFFFFFFFF

UNIT_FACTORS = {
    "b": 1,
    "kib": 1024,
    "kb": 1000,
    "mib": 1024 ** 2,
    "mb": 1000 ** 2,
    "gib": 1024 ** 3,
    "gb": 1000 ** 3,
    "tib": 1024 ** 4,
    "tb": 1000 ** 4,
}

# Standard rclone filter presets
STANDARD_FILTERS = [
    "- ~$*",
    "- *.tmp",
    "- *.temp",
    "- Thumbs.db",
    "- thumbs.db",
    "- desktop.ini",
    "- Desktop.ini",
    "- .DS_Store",
    "- ._*",
    "- *.lnk",
    "- $RECYCLE.BIN/**",
    "- System Volume Information/**",
    "- *.partial",
    "- *.crdownload",
]

OBSIDIAN_EXTRA_FILTERS = [
    "- .obsidian/workspace.json",
    "- .obsidian/workspace-mobile.json",
    "- .obsidian/workspace*.json",
    "- .trash/**",
]

VALID_MODES = ("two_way", "one_way", "pull")
VALID_STAGES = ("SEEDING", "INIT_BISYNC", "BISYNC_ACTIVE", "ONE_WAY", "PULL")
VALID_FILTER_PRESETS = ("standard", "obsidian", "custom")

_QUOTA_RE = re.compile(
    r"userRateLimitExceeded|dailyLimitExceeded|quotaExceeded|upload limit|750\s*GB",
    re.IGNORECASE,
)


def utc_now_iso() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z")


def _extended_path(path: str | Path) -> str:
    raw = os.path.abspath(str(path))
    if os.name != "nt":
        return raw
    if raw.startswith("\\\\?\\"):
        return raw
    if raw.startswith("\\\\"):
        return "\\\\?\\UNC\\" + raw[2:]
    return "\\\\?\\" + raw


# ---------------------------------------------------------------------------
# Win32 Files On-Demand metadata scanner & dehydrator (zero content reads)
# ---------------------------------------------------------------------------

if os.name == "nt":
    from ctypes import wintypes

    class _WIN32_FIND_DATAW(ctypes.Structure):
        _fields_ = [
            ("dwFileAttributes", wintypes.DWORD),
            ("ftCreationTime", wintypes.FILETIME),
            ("ftLastAccessTime", wintypes.FILETIME),
            ("ftLastWriteTime", wintypes.FILETIME),
            ("nFileSizeHigh", wintypes.DWORD),
            ("nFileSizeLow", wintypes.DWORD),
            ("dwReserved0", wintypes.DWORD),
            ("dwReserved1", wintypes.DWORD),
            ("cFileName", wintypes.WCHAR * 260),
            ("cAlternateFileName", wintypes.WCHAR * 14),
        ]

    _kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
    _INVALID_HANDLE_VALUE = wintypes.HANDLE(-1).value
    _kernel32.FindFirstFileW.argtypes = [wintypes.LPCWSTR, ctypes.POINTER(_WIN32_FIND_DATAW)]
    _kernel32.FindFirstFileW.restype = wintypes.HANDLE
    _kernel32.FindNextFileW.argtypes = [wintypes.HANDLE, ctypes.POINTER(_WIN32_FIND_DATAW)]
    _kernel32.FindNextFileW.restype = wintypes.BOOL
    _kernel32.FindClose.argtypes = [wintypes.HANDLE]
    _kernel32.FindClose.restype = wintypes.BOOL
    _kernel32.SetFileAttributesW.argtypes = [wintypes.LPCWSTR, wintypes.DWORD]
    _kernel32.SetFileAttributesW.restype = wintypes.BOOL
    _kernel32.GetFileAttributesW.argtypes = [wintypes.LPCWSTR]
    _kernel32.GetFileAttributesW.restype = wintypes.DWORD
    _kernel32.GetLogicalDrives.argtypes = []
    _kernel32.GetLogicalDrives.restype = wintypes.DWORD
    _kernel32.GetVolumeInformationW.argtypes = [
        wintypes.LPCWSTR,
        wintypes.LPWSTR,
        wintypes.DWORD,
        ctypes.POINTER(wintypes.DWORD),
        ctypes.POINTER(wintypes.DWORD),
        ctypes.POINTER(wintypes.DWORD),
        wintypes.LPWSTR,
        wintypes.DWORD,
    ]
    _kernel32.GetVolumeInformationW.restype = wintypes.BOOL


def list_mounted_volumes() -> dict[str, str]:
    """Return {drive_root: volume_label} for all mounted Windows drives (zero subprocesses)."""
    if os.name != "nt":
        return {}
    volumes: dict[str, str] = {}
    bitmask = int(_kernel32.GetLogicalDrives())
    for i in range(26):
        if not (bitmask & (1 << i)):
            continue
        root = f"{chr(ord('A') + i)}:\\"
        name_buf = ctypes.create_unicode_buffer(261)
        fs_buf = ctypes.create_unicode_buffer(261)
        serial = wintypes.DWORD(0)
        max_comp = wintypes.DWORD(0)
        flags = wintypes.DWORD(0)
        ok = _kernel32.GetVolumeInformationW(
            root,
            name_buf,
            len(name_buf),
            ctypes.byref(serial),
            ctypes.byref(max_comp),
            ctypes.byref(flags),
            fs_buf,
            len(fs_buf),
        )
        if ok:
            volumes[root] = name_buf.value.strip()
    return volumes


def find_drive_by_volume_label(label: str) -> Optional[str]:
    """Find a mounted drive root matching volume label case-insensitively (e.g. 'F:\\')."""
    target = (label or "").strip().lower()
    if not target:
        return None
    for root, vol_label in list_mounted_volumes().items():
        if vol_label.strip().lower() == target:
            return root
    return None


def extract_relative_path(local_path: str) -> str:
    """Strip drive root from a local path ('F:\\foo\\bar' -> 'foo\\bar')."""
    raw = (local_path or "").strip()
    if not raw:
        return ""
    # Strip Windows drive prefix like F:\ or F:/
    if len(raw) >= 2 and raw[1] == ":":
        return raw[2:].lstrip("\\/")
    return raw.lstrip("\\/")


def _iter_win32_entries(root_path: str | Path, sentinel_name: str = SENTINEL_NAME):
    """Yield (full_path, attrs, size) recursively using FindFirstFileW/FindNextFileW.

    Zero file contents are ever read, so OneDrive cloud placeholders never hydrate.
    Directory symlinks/junctions are skipped while recursing OneDrive cloud folders.
    """
    if os.name != "nt":
        return
    stack = [_extended_path(root_path)]
    sentinel_lower = sentinel_name.lower()
    data = _WIN32_FIND_DATAW()
    while stack:
        current_dir = stack.pop()
        pattern = current_dir.rstrip("\\") + "\\*"
        handle = _kernel32.FindFirstFileW(pattern, ctypes.byref(data))
        if handle == _INVALID_HANDLE_VALUE or handle is None:
            continue
        try:
            while True:
                name = data.cFileName
                if name not in (".", ".."):
                    attrs = int(data.dwFileAttributes)
                    full = current_dir.rstrip("\\") + "\\" + name
                    if attrs & FILE_ATTRIBUTE_DIRECTORY:
                        # Skip directory symlinks/junctions (reparse point with no recall/cloud tag)
                        is_cloud_dir = bool(
                            attrs & (FILE_ATTRIBUTE_RECALL_ON_DATA_ACCESS | FILE_ATTRIBUTE_OFFLINE | FILE_ATTRIBUTE_UNPINNED)
                        )
                        if (attrs & FILE_ATTRIBUTE_REPARSE_POINT) and not is_cloud_dir:
                            pass
                        else:
                            stack.append(full)
                            yield full, attrs, 0
                    else:
                        if name.lower() != sentinel_lower:
                            size = (int(data.nFileSizeHigh) << 32) | int(data.nFileSizeLow)
                            yield full, attrs, size
                if not _kernel32.FindNextFileW(handle, ctypes.byref(data)):
                    break
        finally:
            _kernel32.FindClose(handle)


def scan_folder_placeholders(path: str | Path, sentinel_name: str = SENTINEL_NAME) -> dict:
    """Scan a folder without hydrating OneDrive Files On-Demand placeholders."""
    stats = {
        "total_dirs": 0,
        "total_files": 0,
        "total_bytes": 0,
        "online_only_files": 0,
        "online_only_bytes": 0,
        "hydrated_files": 0,
        "hydrated_bytes": 0,
        "pinned_files": 0,
        "pinned_bytes": 0,
    }
    target = Path(path)
    if not target.exists():
        return stats

    if os.name == "nt":
        for _full, attrs, size in _iter_win32_entries(target, sentinel_name):
            if attrs & FILE_ATTRIBUTE_DIRECTORY:
                stats["total_dirs"] += 1
                continue
            stats["total_files"] += 1
            stats["total_bytes"] += size
            is_online_only = bool(attrs & (FILE_ATTRIBUTE_RECALL_ON_DATA_ACCESS | FILE_ATTRIBUTE_OFFLINE))
            is_pinned = bool(attrs & FILE_ATTRIBUTE_PINNED)
            if is_pinned:
                stats["pinned_files"] += 1
                stats["pinned_bytes"] += size
            if is_online_only:
                stats["online_only_files"] += 1
                stats["online_only_bytes"] += size
            else:
                stats["hydrated_files"] += 1
                stats["hydrated_bytes"] += size
        return stats

    # Non-Windows fallback (for CI / unit tests)
    sentinel_lower = sentinel_name.lower()
    for root, dirs, files in os.walk(target):
        dirs[:] = [d for d in dirs if not os.path.islink(os.path.join(root, d))]
        stats["total_dirs"] += len(dirs)
        for fname in files:
            if fname.lower() == sentinel_lower:
                continue
            fpath = os.path.join(root, fname)
            try:
                size = os.lstat(fpath).st_size
            except OSError:
                continue
            stats["total_files"] += 1
            stats["total_bytes"] += size
            stats["hydrated_files"] += 1
            stats["hydrated_bytes"] += size
    return stats


def dehydrate_unpinned_files(path: str | Path, sentinel_name: str = SENTINEL_NAME) -> dict:
    """Mark hydrated unpinned files as FILE_ATTRIBUTE_UNPINNED so OneDrive reclaims space.

    Skips pinned files, already online-only files, and sentinel_name.
    Safe no-op on non-Windows platforms.
    """
    result = {"dehydrated": 0, "skipped_pinned": 0, "skipped_online": 0, "failed": 0}
    if os.name != "nt":
        return result
    target = Path(path)
    if not target.exists():
        return result

    for full, attrs, _size in _iter_win32_entries(target, sentinel_name):
        if attrs & FILE_ATTRIBUTE_DIRECTORY:
            continue
        if attrs & FILE_ATTRIBUTE_PINNED:
            result["skipped_pinned"] += 1
            continue
        if attrs & (FILE_ATTRIBUTE_RECALL_ON_DATA_ACCESS | FILE_ATTRIBUTE_OFFLINE):
            result["skipped_online"] += 1
            continue
        if attrs & FILE_ATTRIBUTE_UNPINNED:
            result["skipped_online"] += 1
            continue
        new_attrs = attrs | FILE_ATTRIBUTE_UNPINNED
        if _kernel32.SetFileAttributesW(full, new_attrs):
            result["dehydrated"] += 1
        else:
            result["failed"] += 1
    return result


# ---------------------------------------------------------------------------
# Data models & storage
# ---------------------------------------------------------------------------

@dataclass
class CloudProfile:
    id: str = field(default_factory=lambda: uuid.uuid4().hex[:12])
    name: str = "New Cloud Sync"
    enabled: bool = True
    local_path: str = ""
    remote_path: str = ""
    archive_remote_path: str = ""
    mode: str = "two_way"  # "two_way" | "one_way" | "pull"
    online_only_dehydrate: bool = False
    volume_label: str = ""
    relative_path: str = ""
    batch_size_gb: int = 10
    min_free_gb: int = 25
    interval_minutes: int = 30
    max_delete_percent: int = 10
    filter_preset: str = "standard"  # "standard" | "obsidian" | "custom"
    custom_filters: list[str] = field(default_factory=list)
    stage: str = "SEEDING"  # "SEEDING" | "INIT_BISYNC" | "BISYNC_ACTIVE" | "ONE_WAY" | "PULL"

    # Runtime tracking fields
    last_run_at: str = ""
    last_status: str = "idle"  # "idle" | "syncing" | "ok" | "paused" | "error" | "unplugged" | "queued"
    last_error: str = ""
    percent: float = 0.0
    uploaded_gb: float = 0.0
    total_gb: float = 0.0
    files_done: int = 0
    files_total: int = 0
    speed_text: str = ""
    eta_text: str = ""
    batch_num: int = 0
    current_action: str = ""

    def normalized(self) -> "CloudProfile":
        if self.mode not in VALID_MODES:
            self.mode = "two_way"
        if self.filter_preset not in VALID_FILTER_PRESETS:
            self.filter_preset = "standard"
        self.volume_label = str(self.volume_label or "").strip()
        self.relative_path = str(self.relative_path or "").strip().strip("\\/")
        if self.mode == "one_way":
            self.stage = "ONE_WAY"
        elif self.mode == "pull":
            self.stage = "PULL"
        elif self.stage not in ("SEEDING", "INIT_BISYNC", "BISYNC_ACTIVE"):
            self.stage = "SEEDING"
        self.batch_size_gb = max(1, int(self.batch_size_gb or 10))
        self.min_free_gb = max(1, int(self.min_free_gb or 25))
        self.interval_minutes = max(1, int(self.interval_minutes or 30))
        self.max_delete_percent = max(1, min(100, int(self.max_delete_percent or 10)))
        self.percent = max(0.0, min(100.0, float(self.percent or 0.0)))
        return self

    def to_dict(self) -> dict:
        return asdict(self)

    @classmethod
    def from_dict(cls, data: dict) -> "CloudProfile":
        known = {f.name for f in cls.__dataclass_fields__.values()}  # type: ignore[attr-defined]
        filtered = {k: v for k, v in data.items() if k in known}
        if isinstance(filtered.get("custom_filters"), str):
            filtered["custom_filters"] = [
                line.strip() for line in filtered["custom_filters"].splitlines() if line.strip()
            ]
        return cls(**filtered).normalized()


@dataclass
class CloudSettings:
    rclone_path: str = ""
    heartbeat_enabled: bool = False
    heartbeat_remote_dir: str = ""
    heartbeat_interval_minutes: int = 2
    last_command_ts: str = ""

    def to_dict(self) -> dict:
        return asdict(self)

    @classmethod
    def from_dict(cls, data: dict) -> "CloudSettings":
        known = {f.name for f in cls.__dataclass_fields__.values()}  # type: ignore[attr-defined]
        filtered = {k: v for k, v in data.items() if k in known}
        return cls(**filtered)


def load_profiles(path: Path = PROFILES_FILE) -> list[CloudProfile]:
    try:
        raw = json.loads(path.read_text(encoding="utf-8"))
        items = raw.get("profiles", []) if isinstance(raw, dict) else raw
        if not isinstance(items, list):
            return []
        return [CloudProfile.from_dict(item) for item in items if isinstance(item, dict)]
    except (OSError, ValueError):
        return []


def save_profiles(profiles: list[CloudProfile], path: Path = PROFILES_FILE) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    payload = {"schema_version": 1, "profiles": [p.normalized().to_dict() for p in profiles]}
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(payload, indent=2), encoding="utf-8")
    tmp.replace(path)


def load_cloud_settings(path: Path = CLOUD_SETTINGS_FILE) -> CloudSettings:
    try:
        raw = json.loads(path.read_text(encoding="utf-8"))
        if isinstance(raw, dict):
            return CloudSettings.from_dict(raw)
    except (OSError, ValueError):
        pass
    return CloudSettings()


def save_cloud_settings(settings: CloudSettings, path: Path = CLOUD_SETTINGS_FILE) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(settings.to_dict(), indent=2), encoding="utf-8")
    tmp.replace(path)


def build_filter_rules(profile: CloudProfile) -> list[str]:
    rules = list(STANDARD_FILTERS)
    if profile.filter_preset == "obsidian":
        rules.extend(OBSIDIAN_EXTRA_FILTERS)
    elif profile.filter_preset == "custom":
        for line in profile.custom_filters:
            stripped = line.strip()
            if stripped and not stripped.startswith("#"):
                rules.append(stripped)
    return rules


def write_filter_file(profile: CloudProfile, filters_dir: Path = FILTERS_DIR) -> Path:
    filters_dir.mkdir(parents=True, exist_ok=True)
    safe_id = re.sub(r"[^A-Za-z0-9_-]+", "_", profile.id)
    out = filters_dir / f"{safe_id}.txt"
    rules = build_filter_rules(profile)
    out.write_text("\n".join(rules) + "\n", encoding="utf-8")
    return out


# ---------------------------------------------------------------------------
# rclone discovery & stats parsing
# ---------------------------------------------------------------------------

def _no_window_flags() -> int:
    return getattr(subprocess, "CREATE_NO_WINDOW", 0) if os.name == "nt" else 0


def find_rclone(configured_path: str = "") -> Optional[str]:
    candidates: list[str] = []
    if configured_path:
        candidates.append(configured_path)
    which = shutil.which("rclone")
    if which:
        candidates.append(which)
    if os.name == "nt":
        local = Path(os.environ.get("LOCALAPPDATA", ""))
        home = Path.home()
        program_files = Path(os.environ.get("ProgramFiles", r"C:\Program Files"))
        candidates.extend([
            str(local / "Microsoft" / "WinGet" / "Links" / "rclone.exe"),
            str(home / "scoop" / "shims" / "rclone.exe"),
            str(Path(r"C:\ProgramData\chocolatey\bin\rclone.exe")),
            str(program_files / "rclone" / "rclone.exe"),
            str(home / "rclone" / "rclone.exe"),
        ])
        winget_pkgs = local / "Microsoft" / "WinGet" / "Packages"
        if winget_pkgs.is_dir():
            for match in winget_pkgs.glob("Rclone.Rclone_*/*/rclone.exe"):
                candidates.append(str(match))
    for cand in candidates:
        if cand and Path(cand).is_file():
            return cand
    return None


def get_rclone_version(rclone_exe: Optional[str] = None) -> str:
    exe = rclone_exe or find_rclone()
    if not exe:
        return ""
    try:
        proc = subprocess.run(
            [exe, "version"],
            capture_output=True,
            text=True,
            timeout=10,
            creationflags=_no_window_flags(),
        )
        if proc.returncode == 0 and proc.stdout:
            return proc.stdout.splitlines()[0].strip()
    except (OSError, subprocess.SubprocessError):
        pass
    return ""


def list_rclone_remotes(rclone_exe: Optional[str] = None) -> list[str]:
    exe = rclone_exe or find_rclone()
    if not exe:
        return []
    try:
        proc = subprocess.run(
            [exe, "listremotes"],
            capture_output=True,
            text=True,
            timeout=10,
            creationflags=_no_window_flags(),
        )
        if proc.returncode == 0:
            return [line.strip() for line in proc.stdout.splitlines() if line.strip()]
    except (OSError, subprocess.SubprocessError):
        pass
    return []


def _size_to_bytes(value: float, unit: str) -> float:
    return value * UNIT_FACTORS.get(unit.lower(), 1)


_STATS_RE = re.compile(
    r"(?P<done>[\d.]+)\s*(?P<done_unit>[KMGT]?i?B)\s*/\s*"
    r"(?P<total>[\d.]+)\s*(?P<total_unit>[KMGT]?i?B),\s*"
    r"(?P<pct>\d+)%(?:,\s*(?P<speed>[\d.]+\s*[KMGT]?i?B/s))?"
    r"(?:,\s*ETA\s*(?P<eta>[^,(]+))?",
    re.IGNORECASE,
)
_XFR_RE = re.compile(r"xfr#(?P<xfr_done>\d+)/(?P<xfr_total>\d+)", re.IGNORECASE)


def parse_rclone_stats_line(line: str) -> Optional[dict]:
    """Parse an rclone `--stats-one-line` line into structured metrics."""
    if not line or "/" not in line or "%" not in line:
        return None
    m = _STATS_RE.search(line)
    if not m:
        return None
    done_val = float(m.group("done"))
    done_unit = m.group("done_unit")
    total_val = float(m.group("total"))
    total_unit = m.group("total_unit")
    done_bytes = _size_to_bytes(done_val, done_unit)
    total_bytes = _size_to_bytes(total_val, total_unit)
    pct = max(0, min(100, int(m.group("pct"))))
    speed = (m.group("speed") or "").strip()
    eta = (m.group("eta") or "").strip()
    xm = _XFR_RE.search(line)
    xfr_done = int(xm.group("xfr_done")) if xm else 0
    xfr_total = int(xm.group("xfr_total")) if xm else 0
    return {
        "done_bytes": done_bytes,
        "total_bytes": total_bytes,
        "done_gb": done_bytes / (1024 ** 3),
        "total_gb": total_bytes / (1024 ** 3),
        "percent": pct,
        "speed_text": speed,
        "eta_text": eta,
        "files_done": xfr_done,
        "files_total": xfr_total,
    }


def resolve_profile_local_path(
    profile: CloudProfile,
    volume_resolver: Optional[Callable[[str], Optional[str]]] = None,
) -> tuple[Optional[Path], Optional[str]]:
    """Resolve effective local path and drive root for a profile."""
    if not profile.volume_label:
        return (Path(profile.local_path) if profile.local_path else None, None)
    resolver = volume_resolver or find_drive_by_volume_label
    drive_root = resolver(profile.volume_label)
    if not drive_root:
        return (None, None)
    rel = profile.relative_path.strip("\\/") or extract_relative_path(profile.local_path)
    root_path = Path(drive_root)
    return ((root_path / rel) if rel else root_path, drive_root)


def compute_overall_progress(
    stage: str,
    batch_percent: float = 0.0,
    uploaded_gb: float = 0.0,
    total_gb: float = 0.0,
) -> float:
    """Compute clamped 0..100 overall progress across sync stages."""
    bp = max(0.0, min(100.0, float(batch_percent or 0.0)))
    if stage == "SEEDING":
        if total_gb > 0:
            ratio = (max(0.0, float(uploaded_gb)) / float(total_gb)) * 100.0
            return round(max(0.0, min(99.0, ratio)), 1)
        return round(max(0.0, min(99.0, bp)), 1)
    if stage == "INIT_BISYNC":
        return round(max(0.0, min(99.0, 50.0 + bp * 0.49)), 1)
    if stage in ("BISYNC_ACTIVE", "ONE_WAY", "PULL"):
        return round(bp, 1)
    return round(bp, 1)


def get_free_disk_gb(path: str | Path) -> float:
    try:
        target = Path(path)
        probe = target if target.exists() else Path(target.anchor or os.path.abspath(os.sep))
        usage = shutil.disk_usage(probe)
        return round(usage.free / (1024 ** 3), 1)
    except OSError:
        return 0.0


# ---------------------------------------------------------------------------
# rclone command builders
# ---------------------------------------------------------------------------

def build_seeding_command(
    rclone_exe: str,
    profile: CloudProfile,
    filter_file: Path,
    local_path: Optional[str] = None,
) -> list[str]:
    effective_local = local_path if local_path is not None else profile.local_path
    return [
        rclone_exe,
        "copy",
        effective_local,
        profile.remote_path,
        "--update",
        f"--max-transfer={profile.batch_size_gb}G",
        "--cutoff-mode=soft",
        "--transfers", "4",
        "--checkers", "8",
        "--no-update-dir-modtime",
        "--retries", "1",
        "--drive-stop-on-upload-limit",
        "--drive-skip-gdocs",
        "--filter-from", str(filter_file),
        "--exclude", SENTINEL_NAME,
        "--stats", "15s",
        "--stats-one-line",
        "--stats-log-level", "NOTICE",
    ]


def _safe_profile_id(profile_id: str) -> str:
    return re.sub(r"[^A-Za-z0-9_-]+", "_", profile_id or "default")


def _same_remote(remote_a: str, remote_b: str) -> bool:
    """Return True when both paths share the same rclone remote prefix (e.g. 'gdrive:')."""
    if not remote_a or not remote_b or ":" not in remote_a or ":" not in remote_b:
        return False
    prefix_a = remote_a.split(":", 1)[0].strip().lower()
    prefix_b = remote_b.split(":", 1)[0].strip().lower()
    return bool(prefix_a) and prefix_a == prefix_b


def _resolve_local_backup_dir(profile: CloudProfile, stamp: str, local_path: Optional[str] = None) -> str:
    """Return a local backup directory on the same drive/volume as profile.local_path."""
    safe_id = _safe_profile_id(profile.id)
    effective_local = local_path if local_path is not None else profile.local_path
    local_anchor = Path(effective_local).anchor if effective_local else ""
    state_anchor = STATE_DIR.anchor
    if os.name != "nt" or not local_anchor or local_anchor.lower() == state_anchor.lower():
        return str(STATE_DIR / "local_archive" / safe_id / stamp)
    return str(Path(local_anchor) / ".SahlSyncArchive" / safe_id / stamp)


def build_bisync_command(
    rclone_exe: str,
    profile: CloudProfile,
    filter_file: Path,
    resync: bool = False,
    stamp: Optional[str] = None,
    local_path: Optional[str] = None,
) -> list[str]:
    run_stamp = stamp or datetime.now(timezone.utc).strftime("%Y%m%d-%H%M%S")
    effective_local = local_path if local_path is not None else profile.local_path
    local_backup_dir = _resolve_local_backup_dir(profile, run_stamp, local_path=effective_local)
    cmd = [
        rclone_exe,
        "bisync",
        effective_local,
        profile.remote_path,
    ]
    if resync:
        cmd.extend(["--resync", "--resync-mode", "newer"])
    else:
        cmd.extend(["--resilient", "--recover"])
    cmd.extend([
        "--compare", "size,modtime",
        "--check-access",
        "--check-filename", SENTINEL_NAME,
        "--max-delete", str(profile.max_delete_percent),
        "--conflict-resolve", "newer",
        "--conflict-loser", "num",
        "--drive-skip-gdocs",
        "--filters-file", str(filter_file),
        "--backup-dir1", local_backup_dir,
    ])
    if profile.archive_remote_path and _same_remote(profile.remote_path, profile.archive_remote_path):
        archive = profile.archive_remote_path.rstrip("/")
        cmd.extend(["--backup-dir2", f"{archive}/{run_stamp}"])
    cmd.extend([
        "--stats", "15s",
        "--stats-one-line",
        "--stats-log-level", "NOTICE",
    ])
    return cmd


def build_one_way_command(
    rclone_exe: str,
    profile: CloudProfile,
    filter_file: Path,
    local_path: Optional[str] = None,
) -> list[str]:
    effective_local = local_path if local_path is not None else profile.local_path
    cmd = [
        rclone_exe,
        "copy",
        effective_local,
        profile.remote_path,
        "--update",
        "--fast-list",
        "--transfers", "4",
        "--checkers", "8",
        "--no-update-dir-modtime",
        "--drive-stop-on-upload-limit",
        "--drive-skip-gdocs",
        "--filter-from", str(filter_file),
        "--exclude", SENTINEL_NAME,
        "--stats", "15s",
        "--stats-one-line",
        "--stats-log-level", "NOTICE",
    ]
    if profile.online_only_dehydrate:
        cmd.extend([f"--max-transfer={profile.batch_size_gb}G", "--cutoff-mode=soft"])
    return cmd


def build_pull_command(
    rclone_exe: str,
    profile: CloudProfile,
    filter_file: Path,
    local_path: Optional[str] = None,
) -> list[str]:
    effective_local = local_path if local_path is not None else profile.local_path
    return [
        rclone_exe,
        "copy",
        profile.remote_path,
        effective_local,
        "--update",
        "--fast-list",
        "--transfers", "8",
        "--checkers", "16",
        "--buffer-size", "64M",
        "--multi-thread-streams", "4",
        "--order-by", "size,mixed,50",
        "--drive-skip-gdocs",
        "--filter-from", str(filter_file),
        "--exclude", SENTINEL_NAME,
        "--stats", "15s",
        "--stats-one-line",
        "--stats-log-level", "NOTICE",
    ]


# ---------------------------------------------------------------------------
# Cloud Heartbeat & Remote Commands
# ---------------------------------------------------------------------------

def build_heartbeat_payload(
    profiles: list[CloudProfile],
    paused: bool = False,
    disk_free_gb: Optional[float] = None,
    pc_name: Optional[str] = None,
) -> dict:
    if disk_free_gb is None:
        disk_free_gb = get_free_disk_gb("C:\\" if os.name == "nt" else "/")
    if pc_name is None:
        pc_name = socket.gethostname() or "Windows PC"

    states = [p.last_status for p in profiles if p.enabled]
    if paused:
        overall_state = "paused"
    elif "syncing" in states:
        overall_state = "syncing"
    elif "error" in states:
        overall_state = "error"
    else:
        overall_state = "idle"

    serialized_profiles = [
        {
            "id": p.id,
            "name": p.name,
            "enabled": p.enabled,
            "mode": p.mode,
            "stage": p.stage,
            "volume_label": p.volume_label,
            "online_only_dehydrate": p.online_only_dehydrate,
            "status": p.last_status,
            "percent": round(p.percent, 1),
            "uploaded_gb": round(p.uploaded_gb, 2),
            "total_gb": round(p.total_gb, 2),
            "files_done": p.files_done,
            "files_total": p.files_total,
            "speed_text": p.speed_text,
            "eta_text": p.eta_text,
            "batch_num": p.batch_num,
            "current_action": p.current_action,
            "last_run_at": p.last_run_at,
            "last_error": p.last_error,
        }
        for p in profiles
    ]

    return {
        "schema_version": 1,
        "pc_name": pc_name,
        "app_version": APP_VERSION,
        "updated_at": utc_now_iso(),
        "disk_free_gb": round(float(disk_free_gb), 1),
        "overall_state": overall_state,
        "paused": bool(paused),
        "profiles": serialized_profiles,
    }


def parse_remote_command(raw_json: str, last_processed_ts: str = "") -> Optional[dict]:
    """Parse _sahl_pc_command.json and return it only if newer than last_processed_ts."""
    try:
        data = json.loads(raw_json)
    except (TypeError, ValueError):
        return None
    if not isinstance(data, dict):
        return None
    cmd = str(data.get("command", "")).strip().lower()
    issued_at = str(data.get("issued_at", "")).strip()
    if cmd not in ("sync_now", "pause", "resume") or not issued_at:
        return None
    if last_processed_ts and issued_at <= last_processed_ts:
        return None
    return {"command": cmd, "issued_at": issued_at, "source": str(data.get("source", "android"))}


# ---------------------------------------------------------------------------
# Background Sync Runner & Scheduler
# ---------------------------------------------------------------------------

class CloudSyncRunner:
    """Manages profile execution, live trace logs, scheduler loop, and cloud heartbeat."""

    def __init__(
        self,
        on_update: Optional[Callable[[], None]] = None,
        profiles_file: Path = PROFILES_FILE,
        settings_file: Path = CLOUD_SETTINGS_FILE,
        volume_resolver: Optional[Callable[[str], Optional[str]]] = None,
    ):
        self.on_update = on_update
        self.profiles_file = profiles_file
        self.settings_file = settings_file
        self._volume_resolver = volume_resolver
        self._lock = threading.RLock()
        self._profile_locks: dict[str, threading.Lock] = {}
        self._active_procs: dict[str, subprocess.Popen] = {}
        self._logs: dict[str, deque[str]] = {}
        self._last_started: dict[str, float] = {}
        self._cancel_events: dict[str, threading.Event] = {}
        self._drive_queues: dict[str, deque[str]] = {}
        self._drive_workers: dict[str, threading.Thread] = {}
        self._drive_active_pid: dict[str, str] = {}
        self._ejected_drives: set[str] = set()
        self._quota_hit_drives: set[str] = set()
        self._paused = False
        self.solo_profile_id: Optional[str] = None
        self._stop_event = threading.Event()
        self._scheduler_thread: Optional[threading.Thread] = None
        self._last_heartbeat = 0.0

        self.profiles: list[CloudProfile] = load_profiles(self.profiles_file)
        self.settings: CloudSettings = load_cloud_settings(self.settings_file)

    @property
    def paused(self) -> bool:
        with self._lock:
            return self._paused

    def set_paused(self, paused: bool) -> None:
        with self._lock:
            self._paused = bool(paused)
            if self._paused:
                for ev in self._cancel_events.values():
                    ev.set()
                for proc in list(self._active_procs.values()):
                    try:
                        proc.terminate()
                    except OSError:
                        pass
                for p in self.profiles:
                    if p.last_status == "syncing":
                        p.last_status = "paused"
                        p.current_action = "Paused by user"
            else:
                for p in self.profiles:
                    if p.last_status == "paused":
                        p.last_status = "idle"
                        p.current_action = ""
            save_profiles(self.profiles, self.profiles_file)
        self._notify()

    def _notify(self) -> None:
        if self.on_update:
            try:
                self.on_update()
            except Exception:
                pass

    def _get_lock(self, profile_id: str) -> threading.Lock:
        with self._lock:
            if profile_id not in self._profile_locks:
                self._profile_locks[profile_id] = threading.Lock()
            return self._profile_locks[profile_id]

    def log_file_for(self, profile_id: str) -> Path:
        LOGS_DIR.mkdir(parents=True, exist_ok=True)
        safe = re.sub(r"[^A-Za-z0-9_-]+", "_", profile_id)
        return LOGS_DIR / f"cloud_{safe}.log"

    def append_log(self, profile_id: str, line: str) -> None:
        stamp = datetime.now().strftime("%H:%M:%S")
        entry = f"[{stamp}] {line.rstrip()}"
        with self._lock:
            buf = self._logs.setdefault(profile_id, deque(maxlen=150))
            buf.append(entry)
        try:
            with self.log_file_for(profile_id).open("a", encoding="utf-8") as fh:
                fh.write(entry + "\n")
        except OSError:
            pass

    def get_logs(self, profile_id: str) -> list[str]:
        with self._lock:
            return list(self._logs.get(profile_id, ()))

    def clear_logs(self, profile_id: str) -> None:
        with self._lock:
            if profile_id in self._logs:
                self._logs[profile_id].clear()

    def list_profiles(self) -> list[CloudProfile]:
        with self._lock:
            return [CloudProfile.from_dict(p.to_dict()) for p in self.profiles]

    def get_profile(self, profile_id: str) -> Optional[CloudProfile]:
        with self._lock:
            for p in self.profiles:
                if p.id == profile_id:
                    return p
        return None

    def upsert_profile(self, profile: CloudProfile) -> None:
        profile.normalized()
        with self._lock:
            for idx, existing in enumerate(self.profiles):
                if existing.id == profile.id:
                    self.profiles[idx] = profile
                    break
            else:
                self.profiles.append(profile)
            save_profiles(self.profiles, self.profiles_file)
        self._notify()

    def delete_profile(self, profile_id: str) -> None:
        self.cancel_profile(profile_id)
        with self._lock:
            self.profiles = [p for p in self.profiles if p.id != profile_id]
            save_profiles(self.profiles, self.profiles_file)
        self._notify()

    def update_settings(self, settings: CloudSettings) -> None:
        with self._lock:
            self.settings = settings
            save_cloud_settings(settings, self.settings_file)
        self._notify()

    def external_drive_labels(self) -> list[str]:
        seen: dict[str, str] = {}
        with self._lock:
            for p in self.profiles:
                if p.volume_label:
                    key = p.volume_label.lower()
                    if key not in seen:
                        seen[key] = p.volume_label
        return list(seen.values())

    def has_ejected_drives(self) -> bool:
        with self._lock:
            return bool(self._ejected_drives)

    def set_profile_enabled(self, profile_id: str, enabled: bool) -> bool:
        """Enable or disable a single profile, cancelling active/queued work when disabled."""
        proc_to_stop: Optional[subprocess.Popen] = None
        with self._lock:
            profile = self.get_profile(profile_id)
            if not profile:
                return False
            profile.enabled = bool(enabled)
            if not profile.enabled:
                if self.solo_profile_id == profile_id:
                    self.solo_profile_id = None
                ev = self._cancel_events.get(profile_id)
                if ev:
                    ev.set()
                proc_to_stop = self._active_procs.get(profile_id)
                for q in self._drive_queues.values():
                    while profile_id in q:
                        q.remove(profile_id)
                profile.last_status = "paused"
                profile.speed_text = ""
                profile.eta_text = ""
                profile.current_action = "Disabled"
            else:
                if profile.last_status == "paused" or profile.current_action == "Disabled":
                    profile.last_status = "idle"
                    profile.current_action = "Enabled — ready"
            save_profiles(self.profiles, self.profiles_file)
        if proc_to_stop is not None:
            try:
                proc_to_stop.terminate()
            except OSError:
                pass
        self._notify()
        return True

    def set_all_enabled(self, enabled: bool) -> None:
        """Enable or disable all profiles in one atomic save."""
        procs_to_stop: list[subprocess.Popen] = []
        flag = bool(enabled)
        with self._lock:
            if not flag:
                self.solo_profile_id = None
                for ev in self._cancel_events.values():
                    ev.set()
                procs_to_stop = list(self._active_procs.values())
                for q in self._drive_queues.values():
                    q.clear()
                for p in self.profiles:
                    p.enabled = False
                    p.last_status = "paused"
                    p.speed_text = ""
                    p.eta_text = ""
                    p.current_action = "Disabled"
            else:
                for p in self.profiles:
                    p.enabled = True
                    if p.last_status == "paused" or p.current_action == "Disabled":
                        p.last_status = "idle"
                        p.current_action = "Enabled — ready"
            save_profiles(self.profiles, self.profiles_file)
        for proc in procs_to_stop:
            try:
                proc.terminate()
            except OSError:
                pass
        self._notify()

    def start_solo(self, profile_id: str) -> bool:
        """Run ONLY the specified profile without modifying other profiles' enabled flags."""
        procs_to_stop: list[subprocess.Popen] = []
        with self._lock:
            target = self.get_profile(profile_id)
            if not target:
                return False
            self.solo_profile_id = profile_id
            self._paused = False
            if not target.enabled:
                target.enabled = True
            if target.last_status == "paused" or target.current_action in ("Disabled", "Held (Solo mode active)"):
                target.last_status = "idle"
                target.current_action = "Enabled — ready"
            for q in self._drive_queues.values():
                if q:
                    keep = deque(pid for pid in q if pid == profile_id)
                    q.clear()
                    q.extend(keep)
            for p in self.profiles:
                if p.id == profile_id:
                    continue
                ev = self._cancel_events.get(p.id)
                if ev:
                    ev.set()
                proc = self._active_procs.get(p.id)
                if proc is not None:
                    procs_to_stop.append(proc)
                if p.enabled and p.last_status in ("syncing", "queued"):
                    p.last_status = "paused"
                    p.speed_text = ""
                    p.eta_text = ""
                    p.current_action = "Held (Solo mode active)"
            save_profiles(self.profiles, self.profiles_file)
        for proc in procs_to_stop:
            try:
                proc.terminate()
            except OSError:
                pass
        self._notify()
        self.trigger_sync(profile_id, manual=True)
        return True

    def clear_solo(self) -> None:
        """Exit Solo mode and restore held profiles back to ready/idle state."""
        with self._lock:
            self.solo_profile_id = None
            for p in self.profiles:
                if p.current_action == "Held (Solo mode active)":
                    if p.enabled:
                        p.last_status = "idle"
                    p.current_action = "Ready"
            save_profiles(self.profiles, self.profiles_file)
        self._notify()

    def overall_summary(self) -> dict:
        with self._lock:
            enabled = [p for p in self.profiles if p.enabled]
            active_syncing = sum(1 for p in enabled if p.last_status == "syncing")
            errors = sum(1 for p in enabled if p.last_status == "error")
            mounted_enabled = [p for p in enabled if p.last_status != "unplugged"]
            pct_pool = mounted_enabled if mounted_enabled else enabled
            avg_pct = (sum(p.percent for p in pct_pool) / len(pct_pool)) if pct_pool else 0.0
            speed = next((p.speed_text for p in enabled if p.last_status == "syncing" and p.speed_text), "")
            if self._paused:
                state = "paused"
            elif active_syncing > 0:
                state = "syncing"
            elif errors > 0:
                state = "error"
            else:
                state = "idle"
            solo_id = self.solo_profile_id
            solo_name = ""
            if solo_id:
                sp = next((p for p in self.profiles if p.id == solo_id), None)
                solo_name = sp.name if sp else ""
            return {
                "state": state,
                "percent": round(avg_pct, 1),
                "active_profiles": len(enabled),
                "total_profiles": len(self.profiles),
                "syncing_count": active_syncing,
                "error_count": errors,
                "speed_text": speed,
                "solo_profile_id": solo_id,
                "solo_profile_name": solo_name,
            }

    def start_scheduler(self) -> None:
        if self._scheduler_thread and self._scheduler_thread.is_alive():
            return
        self._stop_event.clear()
        self._scheduler_thread = threading.Thread(target=self._scheduler_loop, daemon=True)
        self._scheduler_thread.start()

    def stop(self) -> None:
        self._stop_event.set()
        with self._lock:
            for ev in self._cancel_events.values():
                ev.set()
            for proc in list(self._active_procs.values()):
                try:
                    proc.terminate()
                except OSError:
                    pass

    def cancel_profile(self, profile_id: str) -> None:
        with self._lock:
            ev = self._cancel_events.get(profile_id)
            if ev:
                ev.set()
            proc = self._active_procs.get(profile_id)
            if proc:
                try:
                    proc.terminate()
                except OSError:
                    pass

    def stop_drive_sync(self, volume_label: Optional[str] = None) -> dict:
        """Stop all active/queued external drive sync jobs so the drive can be safely ejected."""
        target_key = volume_label.strip().lower() if volume_label else None
        stopped_count = 0
        cleared_queue = 0
        labels: list[str] = []
        procs_to_stop: list[subprocess.Popen] = []

        with self._lock:
            target_profiles = [
                p
                for p in self.profiles
                if p.volume_label and (target_key is None or p.volume_label.lower() == target_key)
            ]
            target_vol_keys = set()
            seen_labels: set[str] = set()
            for p in target_profiles:
                vk = p.volume_label.lower()
                target_vol_keys.add(vk)
                self._ejected_drives.add(vk)
                if vk not in seen_labels:
                    seen_labels.add(vk)
                    labels.append(p.volume_label)

            # Clear pending queues for targeted drives
            for vk in target_vol_keys:
                q = self._drive_queues.get(vk)
                if q:
                    cleared_queue += len(q)
                    q.clear()

            # Cancel active processes for targeted profiles
            for p in target_profiles:
                ev = self._cancel_events.get(p.id)
                if ev:
                    ev.set()
                proc = self._active_procs.get(p.id)
                if proc is not None:
                    procs_to_stop.append(proc)
                    stopped_count += 1
                if p.last_status in ("syncing", "queued"):
                    p.last_status = "paused"
                    p.speed_text = ""
                    p.eta_text = ""
                    p.current_action = "Stopped for safe eject"
            save_profiles(self.profiles, self.profiles_file)

        # Terminate & wait outside lock so file handles are released
        for proc in procs_to_stop:
            try:
                proc.terminate()
            except OSError:
                continue
        for proc in procs_to_stop:
            try:
                proc.wait(timeout=3.0)
            except subprocess.TimeoutExpired:
                try:
                    proc.kill()
                except OSError:
                    pass
            except OSError:
                pass

        self._notify()
        return {"stopped_count": stopped_count, "cleared_queue": cleared_queue, "labels": labels}

    def resume_drive_sync(self, volume_label: Optional[str] = None) -> None:
        target_key = volume_label.strip().lower() if volume_label else None
        to_trigger: list[str] = []
        with self._lock:
            if target_key is None:
                resumed_keys = set(self._ejected_drives)
                self._ejected_drives.clear()
            else:
                resumed_keys = {target_key} if target_key in self._ejected_drives else set()
                self._ejected_drives.discard(target_key)
            for p in self.profiles:
                if p.enabled and p.volume_label and p.volume_label.lower() in resumed_keys:
                    if p.last_status == "paused":
                        p.last_status = "idle"
                        p.current_action = ""
                    to_trigger.append(p.id)
            save_profiles(self.profiles, self.profiles_file)
        self._notify()
        for pid in to_trigger:
            self.trigger_sync(pid, manual=False)

    def _drive_worker_loop(self, vol_key: str) -> None:
        while not self._stop_event.is_set():
            with self._lock:
                q = self._drive_queues.get(vol_key)
                if not q:
                    self._drive_workers.pop(vol_key, None)
                    self._drive_active_pid.pop(vol_key, None)
                    self._quota_hit_drives.discard(vol_key)
                    return
                pid = q.popleft()
                self._drive_active_pid[vol_key] = pid
            try:
                self._run_profile(pid)
            finally:
                with self._lock:
                    if self._drive_active_pid.get(vol_key) == pid:
                        self._drive_active_pid.pop(vol_key, None)

    def trigger_sync(self, profile_id: str, manual: bool = True) -> bool:
        profile = self.get_profile(profile_id)
        if not profile:
            return False
        if not profile.volume_label:
            t = threading.Thread(target=self._run_profile, args=(profile_id,), daemon=True)
            t.start()
            return True

        vol_key = profile.volume_label.lower()
        if manual:
            with self._lock:
                self._ejected_drives.discard(vol_key)
                self._quota_hit_drives.discard(vol_key)

        effective_local, _drive_root = resolve_profile_local_path(profile, self._volume_resolver)
        if effective_local is None:
            with self._lock:
                profile.last_status = "unplugged"
                profile.last_error = ""
                profile.speed_text = ""
                profile.eta_text = ""
                profile.current_action = f"Waiting for drive '{profile.volume_label}'"
                save_profiles(self.profiles, self.profiles_file)
            self._notify()
            return False

        with self._lock:
            q = self._drive_queues.setdefault(vol_key, deque())
            active_pid = self._drive_active_pid.get(vol_key)
            if pid_already := (profile_id == active_pid or profile_id in q):
                return True
            worker = self._drive_workers.get(vol_key)
            worker_alive = bool(worker and worker.is_alive())
            q.append(profile_id)
            if worker_alive:
                profile.last_status = "queued"
                profile.last_error = ""
                profile.current_action = f"Queued for {profile.volume_label}…"
                save_profiles(self.profiles, self.profiles_file)
            else:
                new_worker = threading.Thread(target=self._drive_worker_loop, args=(vol_key,), daemon=True)
                self._drive_workers[vol_key] = new_worker
                new_worker.start()
        self._notify()
        return True

    def trigger_sync_all(self) -> None:
        with self._lock:
            solo_id = self.solo_profile_id
        if solo_id:
            self.trigger_sync(solo_id, manual=True)
            return
        for p in self.list_profiles():
            if p.enabled:
                self.trigger_sync(p.id, manual=True)

    def _scheduler_loop(self) -> None:
        while not self._stop_event.is_set():
            now = time.time()
            # Check cloud heartbeat & remote commands
            if self.settings.heartbeat_enabled and self.settings.heartbeat_remote_dir:
                interval_s = max(30, int(self.settings.heartbeat_interval_minutes or 2) * 60)
                if now - self._last_heartbeat >= interval_s:
                    self._last_heartbeat = now
                    try:
                        self.poll_remote_command()
                        self.publish_heartbeat()
                    except Exception:
                        pass

            # Check external drive mount/unmount transitions & schedule due profiles
            if not self.paused:
                with self._lock:
                    solo_id = self.solo_profile_id
                profiles_snapshot = self.list_profiles()
                for p in profiles_snapshot:
                    if not p.enabled:
                        continue
                    if solo_id and p.id != solo_id:
                        continue
                    if p.volume_label:
                        vol_key = p.volume_label.lower()
                        effective_local, _root = resolve_profile_local_path(p, self._volume_resolver)
                        if effective_local is None:
                            changed = False
                            with self._lock:
                                target = self.get_profile(p.id)
                                self._ejected_drives.discard(vol_key)
                                if target and target.last_status != "unplugged":
                                    target.last_status = "unplugged"
                                    target.last_error = ""
                                    target.speed_text = ""
                                    target.eta_text = ""
                                    target.current_action = f"Waiting for drive '{target.volume_label}'"
                                    save_profiles(self.profiles, self.profiles_file)
                                    changed = True
                            if changed:
                                self._notify()
                            continue

                        with self._lock:
                            is_ejected = vol_key in self._ejected_drives
                        if is_ejected:
                            continue

                        if p.last_status == "unplugged":
                            self.trigger_sync(p.id, manual=False)
                            continue

                    last = self._last_started.get(p.id, 0.0)
                    due_s = max(60, p.interval_minutes * 60)
                    if last == 0.0 or (now - last) >= due_s:
                        lock = self._get_lock(p.id)
                        if not lock.locked():
                            self.trigger_sync(p.id, manual=False)

            self._stop_event.wait(10.0)

    def _ensure_sentinel(self, rclone_exe: str, profile: CloudProfile, local_path: Optional[str] = None) -> None:
        effective_local = local_path if local_path is not None else profile.local_path
        local_sentinel = Path(effective_local) / SENTINEL_NAME
        if not local_sentinel.exists():
            local_sentinel.write_text("Sahl Sync access check sentinel.\n", encoding="utf-8")
        remote_target = profile.remote_path.rstrip("/") + "/" + SENTINEL_NAME
        subprocess.run(
            [rclone_exe, "copyto", str(local_sentinel), remote_target],
            capture_output=True,
            text=True,
            timeout=60,
            creationflags=_no_window_flags(),
        )

    def _run_rclone_stream(
        self, profile: CloudProfile, cmd: list[str], cancel_ev: threading.Event
    ) -> tuple[int, bool, bool]:
        """Run rclone subprocess, streaming output lines to trace log & updating stats."""
        hit_max_transfer = False
        hit_quota_limit = False
        self.append_log(profile.id, "Running: " + " ".join(cmd[:6]) + " ...")
        proc = subprocess.Popen(
            cmd,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            encoding="utf-8",
            errors="replace",
            creationflags=_no_window_flags(),
        )
        with self._lock:
            self._active_procs[profile.id] = proc
        try:
            assert proc.stdout is not None
            for raw_line in proc.stdout:
                if cancel_ev.is_set():
                    proc.terminate()
                    break
                line = raw_line.strip()
                if not line:
                    continue
                low = line.lower()
                if "max transfer limit reached" in low:
                    hit_max_transfer = True
                if _QUOTA_RE.search(line):
                    hit_quota_limit = True
                stats = parse_rclone_stats_line(line)
                if stats:
                    with self._lock:
                        profile.speed_text = stats["speed_text"]
                        profile.eta_text = stats["eta_text"]
                        profile.files_done = stats["files_done"]
                        profile.files_total = stats["files_total"]
                        profile.uploaded_gb = round(stats["done_gb"], 2)
                        if stats["total_gb"] > 0:
                            profile.total_gb = round(stats["total_gb"], 2)
                        profile.percent = compute_overall_progress(
                            profile.stage,
                            batch_percent=stats["percent"],
                            uploaded_gb=profile.uploaded_gb,
                            total_gb=profile.total_gb,
                        )
                    self._notify()
                self.append_log(profile.id, line)
            code = proc.wait()
            if code == 7:
                hit_quota_limit = True
            return code, hit_max_transfer, hit_quota_limit
        finally:
            with self._lock:
                self._active_procs.pop(profile.id, None)

    def _clear_queued_push_jobs(self, vol_key: str) -> None:
        with self._lock:
            q = self._drive_queues.get(vol_key)
            if not q:
                return
            keep = deque()
            for pid in q:
                p = self.get_profile(pid)
                if p and p.mode == "one_way":
                    p.last_status = "paused"
                    p.speed_text = ""
                    p.eta_text = ""
                    p.current_action = "Google Drive daily upload limit reached — will resume next cycle"
                else:
                    keep.append(pid)
            self._drive_queues[vol_key] = keep
            save_profiles(self.profiles, self.profiles_file)

    def _run_profile(self, profile_id: str) -> None:
        lock = self._get_lock(profile_id)
        if not lock.acquire(blocking=False):
            return
        cancel_ev = threading.Event()
        with self._lock:
            self._cancel_events[profile_id] = cancel_ev
            self._last_started[profile_id] = time.time()

        profile = self.get_profile(profile_id)
        if not profile:
            lock.release()
            return

        effective_local: Optional[Path] = None
        try:
            if self.paused:
                return
            with self._lock:
                if self.solo_profile_id and self.solo_profile_id != profile_id:
                    return
            if profile.volume_label:
                with self._lock:
                    if profile.volume_label.lower() in self._ejected_drives:
                        return

            effective_local, drive_root = resolve_profile_local_path(profile, self._volume_resolver)
            if profile.volume_label and effective_local is None:
                with self._lock:
                    profile.last_status = "unplugged"
                    profile.last_error = ""
                    profile.speed_text = ""
                    profile.eta_text = ""
                    profile.current_action = f"Waiting for drive '{profile.volume_label}'"
                    save_profiles(self.profiles, self.profiles_file)
                self._notify()
                return

            rclone_exe = find_rclone(self.settings.rclone_path)
            if not rclone_exe:
                raise RuntimeError("rclone not found. Install rclone or set its path in Settings.")
            if not profile.remote_path:
                raise RuntimeError("Remote path is not configured.")

            if profile.mode == "pull":
                if effective_local is None:
                    raise RuntimeError(f"Local folder missing: {profile.local_path or '(not set)'}")
                if not drive_root or Path(drive_root).exists():
                    effective_local.mkdir(parents=True, exist_ok=True)
            elif profile.mode == "one_way" and profile.volume_label and (not effective_local or not effective_local.is_dir()):
                self.append_log(profile.id, f"Source folder not found on {profile.volume_label}, skipping.")
                self._finish_ok(profile, "Source folder not on drive (skipped)")
                return
            elif not effective_local or not effective_local.is_dir():
                raise RuntimeError(f"Local folder missing: {effective_local or profile.local_path or '(not set)'}")

            effective_local_str = str(effective_local)

            with self._lock:
                profile.last_status = "syncing"
                profile.last_error = ""
                profile.last_run_at = utc_now_iso()
                save_profiles(self.profiles, self.profiles_file)
            self._notify()

            filter_file = write_filter_file(profile)

            if profile.mode == "pull":
                self._update_action(profile, "Cloud -> Local pull…")
                code, _hit, _quota = self._run_rclone_stream(
                    profile, build_pull_command(rclone_exe, profile, filter_file, local_path=effective_local_str), cancel_ev
                )
                if cancel_ev.is_set():
                    self._finish_cancelled(profile)
                    return
                if code != 0:
                    raise RuntimeError(f"rclone pull exited with code {code}")
                self._finish_ok(profile, "Cloud -> Local pull complete")
                return

            if profile.mode == "one_way":
                self._update_action(profile, "One-way cloud copy…")
                code, _hit, hit_quota = self._run_rclone_stream(
                    profile, build_one_way_command(rclone_exe, profile, filter_file, local_path=effective_local_str), cancel_ev
                )
                if cancel_ev.is_set():
                    self._finish_cancelled(profile)
                    return
                if hit_quota:
                    msg = "Google Drive daily upload limit reached — will resume next cycle"
                    with self._lock:
                        profile.last_status = "paused"
                        profile.last_error = ""
                        profile.speed_text = ""
                        profile.eta_text = ""
                        profile.current_action = msg
                        save_profiles(self.profiles, self.profiles_file)
                        if profile.volume_label:
                            self._quota_hit_drives.add(profile.volume_label.lower())
                    self.append_log(profile.id, msg)
                    if profile.volume_label:
                        self._clear_queued_push_jobs(profile.volume_label.lower())
                    self._notify()
                    return
                if code != 0 and code != 10:
                    raise RuntimeError(f"rclone copy exited with code {code}")
                self._finish_ok(profile, "One-way copy complete")
                return

            # Two-way state machine
            if profile.stage == "SEEDING":
                batch = max(1, profile.batch_num)
                while not cancel_ev.is_set():
                    free_gb = get_free_disk_gb(effective_local_str)
                    if free_gb < profile.min_free_gb:
                        raise RuntimeError(
                            f"Free disk space ({free_gb:.1f} GB) is below safety floor ({profile.min_free_gb} GB)"
                        )
                    profile.batch_num = batch
                    self._update_action(profile, f"Seeding batch #{batch}…")
                    cmd = build_seeding_command(rclone_exe, profile, filter_file, local_path=effective_local_str)
                    code, hit_limit, _quota = self._run_rclone_stream(profile, cmd, cancel_ev)
                    if profile.online_only_dehydrate:
                        self._update_action(profile, f"Dehydrating local files after batch #{batch}…")
                        res = dehydrate_unpinned_files(effective_local_str)
                        self.append_log(
                            profile.id,
                            f"Dehydrate: {res['dehydrated']} freed, {res['skipped_pinned']} pinned, {res['skipped_online']} online-only",
                        )
                    if cancel_ev.is_set():
                        self._finish_cancelled(profile)
                        return
                    if code == 10 or hit_limit:
                        batch += 1
                        continue
                    if code == 0:
                        profile.stage = "INIT_BISYNC"
                        save_profiles(self.profiles, self.profiles_file)
                        break
                    raise RuntimeError(f"Seeding batch #{batch} failed (exit {code})")

            if profile.stage == "INIT_BISYNC" and not cancel_ev.is_set():
                self._update_action(profile, "Preparing two-way baseline sentinel…")
                self._ensure_sentinel(rclone_exe, profile, local_path=effective_local_str)
                self._update_action(profile, "Initializing two-way bisync (--resync)…")
                cmd = build_bisync_command(
                    rclone_exe, profile, filter_file, resync=True, local_path=effective_local_str
                )
                code, _hit, _quota = self._run_rclone_stream(profile, cmd, cancel_ev)
                if cancel_ev.is_set():
                    self._finish_cancelled(profile)
                    return
                if code != 0:
                    raise RuntimeError(f"Initial bisync failed (exit {code})")
                with self._lock:
                    profile.stage = "BISYNC_ACTIVE"
                    profile.percent = 100.0
                    profile.last_error = ""
                    profile.last_status = "idle"
                    profile.speed_text = ""
                    profile.eta_text = ""
                    profile.current_action = "Two-way sync active"
                    profile.last_run_at = utc_now_iso()
                    save_profiles(self.profiles, self.profiles_file)
                self.append_log(profile.id, "Two-way sync active")
                self._notify()
                return

            if profile.stage == "BISYNC_ACTIVE" and not cancel_ev.is_set():
                self._update_action(profile, "Running two-way bisync…")
                cmd = build_bisync_command(
                    rclone_exe, profile, filter_file, resync=False, local_path=effective_local_str
                )
                code, _hit, _quota = self._run_rclone_stream(profile, cmd, cancel_ev)
                if cancel_ev.is_set():
                    self._finish_cancelled(profile)
                    return
                if code != 0:
                    raise RuntimeError(f"Bisync failed (exit {code})")
                self._finish_ok(profile, "Two-way sync up to date")

        except Exception as exc:
            with self._lock:
                profile.last_status = "error"
                profile.last_error = str(exc)
                profile.current_action = "Error"
                profile.speed_text = ""
                save_profiles(self.profiles, self.profiles_file)
            self.append_log(profile.id, f"ERROR: {exc}")
            self._notify()
        finally:
            if profile.online_only_dehydrate and effective_local and effective_local.is_dir():
                try:
                    dehydrate_unpinned_files(effective_local)
                except Exception:
                    pass
            with self._lock:
                self._cancel_events.pop(profile_id, None)
            lock.release()

    def _update_action(self, profile: CloudProfile, action: str) -> None:
        with self._lock:
            profile.current_action = action
        self.append_log(profile.id, action)
        self._notify()

    def _finish_cancelled(self, profile: CloudProfile) -> None:
        with self._lock:
            profile.last_status = "paused" if self._paused else "idle"
            profile.current_action = "Paused" if self._paused else "Cancelled"
            profile.speed_text = ""
            save_profiles(self.profiles, self.profiles_file)
        self._notify()

    def _finish_ok(self, profile: CloudProfile, message: str) -> None:
        with self._lock:
            profile.last_status = "ok"
            profile.last_error = ""
            profile.percent = 100.0
            profile.speed_text = ""
            profile.eta_text = ""
            profile.current_action = message
            profile.last_run_at = utc_now_iso()
            save_profiles(self.profiles, self.profiles_file)
        self.append_log(profile.id, message)
        self._notify()

    def publish_heartbeat(self) -> tuple[bool, str]:
        """Upload _sahl_pc_status.json to configured remote directory."""
        remote_dir = self.settings.heartbeat_remote_dir.strip().rstrip("/")
        if not remote_dir:
            return False, "Heartbeat remote folder is not configured."
        rclone_exe = find_rclone(self.settings.rclone_path)
        if not rclone_exe:
            return False, "rclone not found."
        STATE_DIR.mkdir(parents=True, exist_ok=True)
        local_json = STATE_DIR / STATUS_FILE_NAME
        payload = build_heartbeat_payload(self.list_profiles(), paused=self.paused)
        local_json.write_text(json.dumps(payload, indent=2), encoding="utf-8")
        target = f"{remote_dir}/{STATUS_FILE_NAME}"
        proc = subprocess.run(
            [rclone_exe, "copyto", str(local_json), target],
            capture_output=True,
            text=True,
            timeout=60,
            creationflags=_no_window_flags(),
        )
        if proc.returncode == 0:
            return True, f"Published status to {target}"
        return False, (proc.stderr or proc.stdout or f"rclone exited {proc.returncode}").strip()

    def poll_remote_command(self) -> Optional[str]:
        """Check _sahl_pc_command.json on remote and execute newer commands once."""
        remote_dir = self.settings.heartbeat_remote_dir.strip().rstrip("/")
        if not remote_dir:
            return None
        rclone_exe = find_rclone(self.settings.rclone_path)
        if not rclone_exe:
            return None
        source = f"{remote_dir}/{COMMAND_FILE_NAME}"
        proc = subprocess.run(
            [rclone_exe, "cat", source],
            capture_output=True,
            text=True,
            timeout=45,
            creationflags=_no_window_flags(),
        )
        if proc.returncode != 0 or not proc.stdout.strip():
            return None
        parsed = parse_remote_command(proc.stdout, self.settings.last_command_ts)
        if not parsed:
            return None
        self.settings.last_command_ts = parsed["issued_at"]
        save_cloud_settings(self.settings, self.settings_file)
        cmd = parsed["command"]
        if cmd == "pause":
            self.set_paused(True)
        elif cmd == "resume":
            self.set_paused(False)
        elif cmd == "sync_now":
            self.set_paused(False)
            self.trigger_sync_all()
        return cmd
