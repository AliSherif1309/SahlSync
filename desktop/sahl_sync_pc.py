"""Sahl Sync for PC (v2.1.1) — Premium Emerald & Gold Sync & Automation Hub.

Features:
- Cloud Sync Engine (rclone + OneDrive Files On-Demand auto-dehydration + External Drive Support)
- Generic Automations Hub (.ps1, .bat, .cmd, .vbs, .py, .exe scripts with live logs & scheduler)
- Live Trace Terminal & per-profile progress cards
- Phone Wi-Fi LAN Sync (100% compatible with Sahl Sync Android & sahl_sync_lan.py)
- Optional Google Drive Cloud Heartbeat & Remote Commands for Sahl Sync Android
- Dynamic system tray icon with 1-click Safe Eject stop
"""
from __future__ import annotations

import ctypes
import ipaddress
import json
import os
from pathlib import Path
import socket
import subprocess
import sys
import threading
import tkinter as tk
from tkinter import filedialog, messagebox

import customtkinter as ctk

import automation_engine as ae
import cloud_engine as ce

APP = "Sahl Sync"
VERSION = "2.1.1"
STATE = Path(os.environ.get("LOCALAPPDATA", Path.home())) / "SahlSync"
SETTINGS = STATE / "pc.json"
PAIRING = STATE / "pairing.json"
STATUS = STATE / "status.json"
LOG = STATE / "server.log"
STARTUP = (
    Path(os.environ.get("APPDATA", Path.home()))
    / "Microsoft"
    / "Windows"
    / "Start Menu"
    / "Programs"
    / "Startup"
    / "Sahl Sync for PC.cmd"
)

# Sahl Emerald & Gold palette
CANVAS = "#081216"
SIDEBAR = "#0B171B"
CARD = "#0F1E22"
CARD_ALT = "#12262B"
BORDER = "#1C3532"
TERMINAL = "#060D10"
TEXT = "#EEF3F1"
MUTED = "#8FA39C"
GOLD = "#E3B85C"
GOLD_HOVER = "#F0CB7A"
DARK = "#0B1E1A"
EMERALD = "#1E8A70"
EMERALD_BRIGHT = "#2ECC71"
BLUE = "#3B82F6"
AMBER = "#F59E0B"
CORAL = "#EF4444"

STATE_COLORS = {
    "syncing": (BLUE, "#102845", "SYNCING"),
    "ok": (EMERALD_BRIGHT, "#0F2E22", "OK"),
    "idle": (EMERALD_BRIGHT, "#0F2E22", "IDLE"),
    "paused": (AMBER, "#33250B", "PAUSED"),
    "error": (CORAL, "#3B1518", "ERROR"),
    "unplugged": ("#94A3B8", "#1E293B", "UNPLUGGED"),
    "queued": (AMBER, "#2A2411", "QUEUED"),
}

AUTO_STATE_COLORS = {
    "idle": (MUTED, CARD_ALT, "IDLE"),
    "running": (BLUE, "#102845", "RUNNING"),
    "ok": (EMERALD_BRIGHT, "#0F2E22", "OK"),
    "stopped": (AMBER, "#33250B", "STOPPED"),
    "error": (CORAL, "#3B1518", "ERROR"),
}


def serve(arguments: list[str]) -> None:
    """Server mode: the same exe runs the Wi-Fi sync server in the background."""
    STATE.mkdir(parents=True, exist_ok=True)
    log = open(LOG, "a", encoding="utf-8")
    sys.stdout = sys.stdout or log
    sys.stderr = log
    import sahl_sync_lan
    import traceback

    sys.argv = ["sahl_sync_lan"] + arguments
    try:
        sahl_sync_lan.main()
    except BaseException:
        traceback.print_exc(file=log)
        log.flush()
        os._exit(1)


def apply_dark_title_bar(window) -> None:
    """Enable native Windows 11 immersive dark title bar via DWM."""
    if os.name != "nt":
        return
    try:
        window.update_idletasks()
        hwnd = ctypes.windll.user32.GetParent(window.winfo_id())
        val = ctypes.c_int(1)
        # DWMWA_USE_IMMERSIVE_DARK_MODE = 20 (fallback 19 for older Win10 builds)
        for attr in (20, 19):
            res = ctypes.windll.dwmapi.DwmSetWindowAttribute(
                hwnd, attr, ctypes.byref(val), ctypes.sizeof(val)
            )
            if res == 0:
                break
    except Exception:
        pass


def private_addresses() -> list[str]:
    found: list[str] = []
    try:
        probe = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        probe.connect(("192.168.0.1", 9))
        found.append(probe.getsockname()[0])
        probe.close()
    except OSError:
        pass
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            found.append(info[4][0])
    except OSError:
        pass
    result: list[str] = []
    for address in found:
        try:
            ip = ipaddress.IPv4Address(address)
        except ValueError:
            continue
        if ip.is_private and not ip.is_loopback and address not in result:
            result.append(address)
    return result


def load_lan_settings() -> dict:
    try:
        return json.loads(SETTINGS.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return {}


class ProfileDialog(ctk.CTkToplevel):
    """Sleek Add/Edit modal dialog for a CloudProfile."""

    def __init__(self, parent, profile: ce.CloudProfile | None, on_save):
        super().__init__(parent)
        self.on_save = on_save
        self.editing = profile
        p = profile or ce.CloudProfile()

        self.title("Edit Cloud Profile" if profile else "Add Cloud Sync Profile")
        self.geometry("560x660")
        self.minsize(520, 580)
        self.configure(fg_color=CANVAS)
        self.transient(parent)
        self.grab_set()
        apply_dark_title_bar(self)
        apply_window_icon(self)

        scroll = ctk.CTkScrollableFrame(self, fg_color=CANVAS)
        scroll.pack(fill="both", expand=True, padx=18, pady=(16, 8))

        ctk.CTkLabel(
            scroll,
            text="Edit Cloud Profile" if profile else "New Cloud Sync Profile",
            font=ctk.CTkFont("Segoe UI", 20, "bold"),
            text_color=GOLD,
        ).pack(anchor="w", pady=(0, 12))

        self.name_var = tk.StringVar(value=p.name)
        self.local_var = tk.StringVar(value=p.local_path)
        self.volume_var = tk.StringVar(value=p.volume_label)
        self.rel_var = tk.StringVar(value=p.relative_path)
        self.remote_var = tk.StringVar(value=p.remote_path)
        self.archive_var = tk.StringVar(value=p.archive_remote_path)
        mode_map = {"two_way": "Two-Way", "one_way": "One-Way", "pull": "Pull"}
        self.mode_var = tk.StringVar(value=mode_map.get(p.mode, "Two-Way"))
        self.dehydrate_var = tk.BooleanVar(value=p.online_only_dehydrate)
        self.enabled_var = tk.BooleanVar(value=p.enabled)
        self.batch_var = tk.StringVar(value=str(p.batch_size_gb))
        self.min_free_var = tk.StringVar(value=str(p.min_free_gb))
        self.interval_var = tk.StringVar(value=str(p.interval_minutes))
        self.max_del_var = tk.StringVar(value=str(p.max_delete_percent))
        preset_map = {"standard": "Standard", "obsidian": "Obsidian Vault", "custom": "Custom"}
        self.preset_var = tk.StringVar(value=preset_map.get(p.filter_preset, "Standard"))

        self._field(scroll, "Profile Name", self.name_var, "e.g. Work Documents")

        local_row = ctk.CTkFrame(scroll, fg_color="transparent")
        local_row.pack(fill="x", pady=(6, 2))
        ctk.CTkLabel(local_row, text="Local Folder", text_color=TEXT, font=ctk.CTkFont("Segoe UI", 12, "bold")).pack(anchor="w")
        entry_row = ctk.CTkFrame(local_row, fg_color="transparent")
        entry_row.pack(fill="x", pady=(2, 4))
        ctk.CTkEntry(
            entry_row, textvariable=self.local_var, fg_color=CARD, border_color=BORDER, text_color=TEXT, height=34
        ).pack(side="left", fill="x", expand=True, padx=(0, 8))
        ctk.CTkButton(
            entry_row, text="Browse", width=84, height=34, fg_color=CARD_ALT, hover_color=BORDER,
            text_color=TEXT, command=self._browse_local
        ).pack(side="right")

        vol_row = ctk.CTkFrame(scroll, fg_color="transparent")
        vol_row.pack(fill="x", pady=(6, 2))
        ctk.CTkLabel(
            vol_row, text="External Drive Volume Label (optional)",
            text_color=TEXT, font=ctk.CTkFont("Segoe UI", 12, "bold")
        ).pack(anchor="w")
        vol_entry_row = ctk.CTkFrame(vol_row, fg_color="transparent")
        vol_entry_row.pack(fill="x", pady=(2, 4))
        ctk.CTkEntry(
            vol_entry_row, textvariable=self.volume_var, placeholder_text="e.g. HardDisk Ali",
            fg_color=CARD, border_color=BORDER, text_color=TEXT, height=34
        ).pack(side="left", fill="x", expand=True, padx=(0, 8))
        ctk.CTkButton(
            vol_entry_row, text="Detect", width=84, height=34, fg_color=CARD_ALT, hover_color=BORDER,
            text_color=GOLD, command=self._detect_volume
        ).pack(side="right")

        self._field(scroll, "Relative Path on Drive (optional)", self.rel_var, r"e.g. 01_Work_Live_Mirror\Obsidian_Work")

        self._field(scroll, "Remote Path (rclone)", self.remote_var, "e.g. gdrive:Work_Hub/Documents")
        self._field(scroll, "Archive Remote Path (optional)", self.archive_var, "e.g. gdrive:Work_Hub/_Archive/Documents")

        # Switches
        sw_card = ctk.CTkFrame(scroll, fg_color=CARD, border_color=BORDER, border_width=1, corner_radius=12)
        sw_card.pack(fill="x", pady=8)
        ctk.CTkSwitch(
            sw_card, text="Profile Enabled", variable=self.enabled_var, progress_color=EMERALD, text_color=TEXT
        ).pack(anchor="w", padx=14, pady=(10, 6))
        ctk.CTkSwitch(
            sw_card, text="Online-Only Auto-Dehydrate (OneDrive Files On-Demand)",
            variable=self.dehydrate_var, progress_color=GOLD, text_color=TEXT
        ).pack(anchor="w", padx=14, pady=(4, 10))

        # Mode & Filter preset
        opt_row = ctk.CTkFrame(scroll, fg_color="transparent")
        opt_row.pack(fill="x", pady=6)
        left = ctk.CTkFrame(opt_row, fg_color="transparent")
        left.pack(side="left", fill="x", expand=True, padx=(0, 8))
        ctk.CTkLabel(left, text="Sync Mode", text_color=TEXT, font=ctk.CTkFont("Segoe UI", 12, "bold")).pack(anchor="w")
        ctk.CTkSegmentedButton(
            left, values=["Two-Way", "One-Way", "Pull"], variable=self.mode_var,
            selected_color=GOLD, selected_hover_color=GOLD_HOVER, unselected_color=CARD, text_color=DARK
        ).pack(fill="x", pady=(4, 0))

        right = ctk.CTkFrame(opt_row, fg_color="transparent")
        right.pack(side="right", fill="x", expand=True, padx=(8, 0))
        ctk.CTkLabel(right, text="Filter Preset", text_color=TEXT, font=ctk.CTkFont("Segoe UI", 12, "bold")).pack(anchor="w")
        ctk.CTkOptionMenu(
            right, values=["Standard", "Obsidian Vault", "Custom"], variable=self.preset_var,
            fg_color=CARD, button_color=EMERALD, text_color=TEXT
        ).pack(fill="x", pady=(4, 0))

        # Numeric grid
        grid = ctk.CTkFrame(scroll, fg_color="transparent")
        grid.pack(fill="x", pady=6)
        for i in range(4):
            grid.grid_columnconfigure(i, weight=1)
        self._mini_num(grid, 0, "Batch GB", self.batch_var)
        self._mini_num(grid, 1, "Min Free GB", self.min_free_var)
        self._mini_num(grid, 2, "Interval (m)", self.interval_var)
        self._mini_num(grid, 3, "Max Del %", self.max_del_var)

        ctk.CTkLabel(
            scroll, text="Custom Filter Rules (one rclone rule per line)", text_color=MUTED, font=ctk.CTkFont("Segoe UI", 11)
        ).pack(anchor="w", pady=(8, 2))
        self.custom_box = ctk.CTkTextbox(
            scroll, height=76, fg_color=TERMINAL, border_color=BORDER, border_width=1, text_color=TEXT,
            font=ctk.CTkFont("Consolas", 11)
        )
        self.custom_box.pack(fill="x", pady=(0, 8))
        if p.custom_filters:
            self.custom_box.insert("1.0", "\n".join(p.custom_filters))

        # Footer buttons
        footer = ctk.CTkFrame(self, fg_color=SIDEBAR, corner_radius=0)
        footer.pack(fill="x", side="bottom")
        ctk.CTkButton(
            footer, text="Cancel", width=110, fg_color=CARD_ALT, hover_color=BORDER, text_color=TEXT,
            command=self.destroy
        ).pack(side="right", padx=(8, 18), pady=12)
        ctk.CTkButton(
            footer, text="Save Profile", width=140, fg_color=GOLD, hover_color=GOLD_HOVER, text_color=DARK,
            font=ctk.CTkFont("Segoe UI", 13, "bold"), command=self._save
        ).pack(side="right", pady=12)

    def _field(self, parent, label: str, var: tk.StringVar, placeholder: str) -> None:
        ctk.CTkLabel(parent, text=label, text_color=TEXT, font=ctk.CTkFont("Segoe UI", 12, "bold")).pack(
            anchor="w", pady=(6, 2)
        )
        ctk.CTkEntry(
            parent, textvariable=var, placeholder_text=placeholder, fg_color=CARD,
            border_color=BORDER, text_color=TEXT, height=34
        ).pack(fill="x", pady=(0, 2))

    def _mini_num(self, parent, col: int, label: str, var: tk.StringVar) -> None:
        box = ctk.CTkFrame(parent, fg_color="transparent")
        box.grid(row=0, column=col, sticky="ew", padx=4)
        ctk.CTkLabel(box, text=label, text_color=MUTED, font=ctk.CTkFont("Segoe UI", 11)).pack(anchor="w")
        ctk.CTkEntry(box, textvariable=var, fg_color=CARD, border_color=BORDER, text_color=TEXT, height=32).pack(fill="x")

    def _browse_local(self) -> None:
        chosen = filedialog.askdirectory(title="Choose local folder", parent=self)
        if chosen:
            path_str = str(Path(chosen))
            self.local_var.set(path_str)
            if self.volume_var.get().strip() and not self.rel_var.get().strip():
                self.rel_var.set(ce.extract_relative_path(path_str))

    def _detect_volume(self) -> None:
        vols = ce.list_mounted_volumes()
        labeled = [(root, lbl) for root, lbl in sorted(vols.items()) if lbl]
        if not labeled:
            messagebox.showinfo(APP, "No labeled volumes detected.", parent=self)
            return
        local_val = self.local_var.get().strip()
        selected_label = ""
        if len(local_val) >= 2 and local_val[1] == ":":
            target_root = (local_val[:2] + "\\").upper()
            for root, lbl in labeled:
                if root.upper() == target_root:
                    selected_label = lbl
                    break
        if not selected_label:
            # Prefer a non-C: drive if present
            for root, lbl in labeled:
                if not root.upper().startswith("C:"):
                    selected_label = lbl
                    break
        if not selected_label:
            selected_label = labeled[0][1]
        self.volume_var.set(selected_label)
        if local_val and not self.rel_var.get().strip():
            self.rel_var.set(ce.extract_relative_path(local_val))
        listing = "\n".join(f"• {root}  →  {lbl}" for root, lbl in labeled)
        messagebox.showinfo(APP, f"Selected volume label: {selected_label}\n\nDetected drives:\n{listing}", parent=self)

    def _save(self) -> None:
        name = self.name_var.get().strip() or "Cloud Sync"
        local = self.local_var.get().strip()
        volume = self.volume_var.get().strip()
        rel = self.rel_var.get().strip().strip("\\/")
        remote = self.remote_var.get().strip()
        if volume and not rel and local:
            rel = ce.extract_relative_path(local)
        if not remote or (not local and not (volume and rel)):
            messagebox.showwarning(
                APP,
                "Please provide a Remote Path and either a Local Folder or an External Drive Volume Label + Relative Path.",
                parent=self,
            )
            return
        preset_rev = {"Standard": "standard", "Obsidian Vault": "obsidian", "Custom": "custom"}
        custom_lines = [
            line.strip() for line in self.custom_box.get("1.0", "end").splitlines() if line.strip()
        ]
        try:
            batch_gb = int(self.batch_var.get() or 10)
            min_free = int(self.min_free_var.get() or 25)
            interval = int(self.interval_var.get() or 30)
            max_del = int(self.max_del_var.get() or 10)
        except ValueError:
            messagebox.showwarning(APP, "Numeric settings must be whole numbers.", parent=self)
            return

        mode_rev = {"Two-Way": "two_way", "One-Way": "one_way", "Pull": "pull"}
        mode = mode_rev.get(self.mode_var.get(), "two_way")
        if self.editing:
            p = ce.CloudProfile.from_dict(self.editing.to_dict())
        else:
            p = ce.CloudProfile()
        p.name = name
        p.local_path = local
        p.volume_label = volume
        p.relative_path = rel
        p.remote_path = remote
        p.archive_remote_path = self.archive_var.get().strip()
        p.mode = mode
        p.online_only_dehydrate = bool(self.dehydrate_var.get())
        p.enabled = bool(self.enabled_var.get())
        p.batch_size_gb = batch_gb
        p.min_free_gb = min_free
        p.interval_minutes = interval
        p.max_delete_percent = max_del
        p.filter_preset = preset_rev.get(self.preset_var.get(), "standard")
        p.custom_filters = custom_lines
        p.normalized()
        self.on_save(p)
        self.destroy()


class AutomationDialog(ctk.CTkToplevel):
    """Modal dialog to create or edit a generic AutomationJob."""

    _SCHEDULE_TO_LABEL = {
        "manual": "Manual",
        "startup": "On Startup",
        "interval": "Interval",
        "startup_and_interval": "Startup + Interval",
    }
    _LABEL_TO_SCHEDULE = {v: k for k, v in _SCHEDULE_TO_LABEL.items()}

    def __init__(self, parent, job: ae.AutomationJob | None, on_save):
        super().__init__(parent)
        self.on_save = on_save
        self.editing = job
        j = job or ae.AutomationJob()

        self.title("Edit Automation" if job else "Add Automation Script")
        self.geometry("540x560")
        self.minsize(500, 500)
        self.configure(fg_color=CANVAS)
        self.transient(parent)
        self.grab_set()
        apply_dark_title_bar(self)
        apply_window_icon(self)

        scroll = ctk.CTkScrollableFrame(self, fg_color=CANVAS)
        scroll.pack(fill="both", expand=True, padx=18, pady=(16, 8))

        ctk.CTkLabel(
            scroll,
            text="Edit Automation" if job else "New Automation Script",
            font=ctk.CTkFont("Segoe UI", 20, "bold"),
            text_color=GOLD,
        ).pack(anchor="w", pady=(0, 12))

        self.name_var = tk.StringVar(value=j.name)
        self.script_var = tk.StringVar(value=j.script_path)
        self.args_var = tk.StringVar(value=j.arguments)
        self.workdir_var = tk.StringVar(value=j.working_dir)
        self.sched_var = tk.StringVar(value=self._SCHEDULE_TO_LABEL.get(j.schedule, "Manual"))
        self.interval_var = tk.StringVar(value=str(j.interval_minutes))
        self.enabled_var = tk.BooleanVar(value=j.enabled)
        self.hidden_var = tk.BooleanVar(value=j.hidden)

        self._field(scroll, "Name", self.name_var, "e.g. Desktop Auto-Organizer")

        sp_lbl = ctk.CTkLabel(scroll, text="Script File Path", text_color=TEXT, font=ctk.CTkFont("Segoe UI", 12, "bold"))
        sp_lbl.pack(anchor="w", pady=(6, 2))
        sp_row = ctk.CTkFrame(scroll, fg_color="transparent")
        sp_row.pack(fill="x", pady=(0, 4))
        ctk.CTkEntry(
            sp_row, textvariable=self.script_var, placeholder_text="C:\\path\\to\\script.ps1",
            fg_color=CARD, border_color=BORDER, text_color=TEXT, height=34
        ).pack(side="left", fill="x", expand=True, padx=(0, 8))
        ctk.CTkButton(
            sp_row, text="Browse…", width=88, height=34, fg_color=CARD_ALT, hover_color=BORDER,
            text_color=TEXT, command=self._browse_script
        ).pack(side="right")

        self._field(scroll, "Arguments (optional)", self.args_var, "e.g. -GraceMinutes 10")

        wd_lbl = ctk.CTkLabel(scroll, text="Working Directory (optional)", text_color=TEXT, font=ctk.CTkFont("Segoe UI", 12, "bold"))
        wd_lbl.pack(anchor="w", pady=(6, 2))
        wd_row = ctk.CTkFrame(scroll, fg_color="transparent")
        wd_row.pack(fill="x", pady=(0, 4))
        ctk.CTkEntry(
            wd_row, textvariable=self.workdir_var, placeholder_text="Defaults to script folder",
            fg_color=CARD, border_color=BORDER, text_color=TEXT, height=34
        ).pack(side="left", fill="x", expand=True, padx=(0, 8))
        ctk.CTkButton(
            wd_row, text="Browse…", width=88, height=34, fg_color=CARD_ALT, hover_color=BORDER,
            text_color=TEXT, command=self._browse_workdir
        ).pack(side="right")

        opt_row = ctk.CTkFrame(scroll, fg_color="transparent")
        opt_row.pack(fill="x", pady=8)
        left = ctk.CTkFrame(opt_row, fg_color="transparent")
        left.pack(side="left", fill="x", expand=True, padx=(0, 8))
        ctk.CTkLabel(left, text="Schedule", text_color=TEXT, font=ctk.CTkFont("Segoe UI", 12, "bold")).pack(anchor="w")
        ctk.CTkOptionMenu(
            left, values=list(self._SCHEDULE_TO_LABEL.values()), variable=self.sched_var,
            fg_color=CARD, button_color=EMERALD, text_color=TEXT
        ).pack(fill="x", pady=(4, 0))

        right = ctk.CTkFrame(opt_row, fg_color="transparent")
        right.pack(side="right", fill="x", expand=True, padx=(8, 0))
        ctk.CTkLabel(right, text="Interval (minutes)", text_color=TEXT, font=ctk.CTkFont("Segoe UI", 12, "bold")).pack(anchor="w")
        ctk.CTkEntry(
            right, textvariable=self.interval_var, fg_color=CARD, border_color=BORDER, text_color=TEXT, height=32
        ).pack(fill="x", pady=(4, 0))

        sw_card = ctk.CTkFrame(scroll, fg_color=CARD, border_color=BORDER, border_width=1, corner_radius=12)
        sw_card.pack(fill="x", pady=10)
        ctk.CTkSwitch(
            sw_card, text="Enabled", variable=self.enabled_var, progress_color=EMERALD, text_color=TEXT
        ).pack(anchor="w", padx=14, pady=(10, 6))
        ctk.CTkSwitch(
            sw_card, text="Run Hidden (no console window)", variable=self.hidden_var, progress_color=GOLD, text_color=TEXT
        ).pack(anchor="w", padx=14, pady=(4, 10))

        footer = ctk.CTkFrame(self, fg_color=SIDEBAR, corner_radius=0)
        footer.pack(fill="x", side="bottom")
        ctk.CTkButton(
            footer, text="Cancel", width=110, fg_color=CARD_ALT, hover_color=BORDER, text_color=TEXT,
            command=self.destroy
        ).pack(side="right", padx=(8, 18), pady=12)
        ctk.CTkButton(
            footer, text="Save Automation", width=150, fg_color=GOLD, hover_color=GOLD_HOVER, text_color=DARK,
            font=ctk.CTkFont("Segoe UI", 13, "bold"), command=self._save
        ).pack(side="right", pady=12)

    def _field(self, parent, label: str, var: tk.StringVar, placeholder: str) -> None:
        ctk.CTkLabel(parent, text=label, text_color=TEXT, font=ctk.CTkFont("Segoe UI", 12, "bold")).pack(
            anchor="w", pady=(6, 2)
        )
        ctk.CTkEntry(
            parent, textvariable=var, placeholder_text=placeholder, fg_color=CARD,
            border_color=BORDER, text_color=TEXT, height=34
        ).pack(fill="x", pady=(0, 2))

    def _browse_script(self) -> None:
        chosen = filedialog.askopenfilename(
            title="Select script or executable",
            parent=self,
            filetypes=[
                ("Scripts & Executables", "*.ps1 *.bat *.cmd *.vbs *.exe *.py"),
                ("All Files", "*.*"),
            ],
        )
        if chosen:
            path_str = str(Path(chosen))
            self.script_var.set(path_str)
            if not self.workdir_var.get().strip():
                self.workdir_var.set(str(Path(path_str).parent))

    def _browse_workdir(self) -> None:
        chosen = filedialog.askdirectory(title="Choose working directory", parent=self)
        if chosen:
            self.workdir_var.set(str(Path(chosen)))

    def _save(self) -> None:
        name = self.name_var.get().strip() or "New Automation"
        script = self.script_var.get().strip()
        if not script:
            messagebox.showwarning(APP, "Please select a Script File Path.", parent=self)
            return
        try:
            interval = max(1, int(self.interval_var.get() or 60))
        except ValueError:
            messagebox.showwarning(APP, "Interval must be a whole number of minutes.", parent=self)
            return

        if self.editing:
            job = ae.AutomationJob.from_dict(self.editing.to_dict())
        else:
            job = ae.AutomationJob()
        job.name = name
        job.script_path = script
        job.arguments = self.args_var.get().strip()
        job.working_dir = self.workdir_var.get().strip()
        job.schedule = self._LABEL_TO_SCHEDULE.get(self.sched_var.get(), "manual")
        job.interval_minutes = interval
        job.enabled = bool(self.enabled_var.get())
        job.hidden = bool(self.hidden_var.get())
        job.normalized()
        self.on_save(job)
        self.destroy()


def _resolve_icon_path() -> Path | None:
    """Resolve sahl_sync.ico from PyInstaller bundle, source folder, or STATE fallback."""
    candidates: list[Path] = []
    if getattr(sys, "frozen", False) and hasattr(sys, "_MEIPASS"):
        candidates.append(Path(sys._MEIPASS) / "sahl_sync.ico")  # type: ignore[attr-defined]
    candidates.append(Path(__file__).with_name("sahl_sync.ico"))
    for path in candidates:
        if path.is_file():
            return path
    return _ensure_app_icon()


def _ensure_app_icon() -> Path | None:
    """Generate a crisp Emerald & Gold .ico file in STATE as a fallback."""
    ico_path = STATE / "sahl_sync.ico"
    try:
        import math
        from PIL import Image, ImageDraw

        STATE.mkdir(parents=True, exist_ok=True)
        size = 512
        img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
        draw = ImageDraw.Draw(img)
        draw.rounded_rectangle((16, 16, size - 16, size - 16), radius=112, fill="#0B3D32", outline=GOLD, width=18)
        draw.rounded_rectangle((58, 58, size - 58, size - 58), radius=82, fill=EMERALD)
        cx, cy = size // 2, size // 2
        draw.ellipse((cx - 152, cy - 152, cx + 152, cy + 152), fill="#0B3D32")
        r_arc, w_arc = 102, 30
        bbox = (cx - r_arc, cy - r_arc, cx + r_arc, cy + r_arc)
        draw.arc(bbox, start=205, end=342, fill=GOLD, width=w_arc)
        draw.arc(bbox, start=25, end=162, fill=GOLD, width=w_arc)
        for angle_deg in (342, 162):
            a = math.radians(angle_deg)
            px = cx + (r_arc - w_arc * 0.45) * math.cos(a)
            py = cy + (r_arc - w_arc * 0.45) * math.sin(a)
            tx, ty = -math.sin(a), math.cos(a)
            nx, ny = math.cos(a), math.sin(a)
            s = 50
            draw.polygon([
                (px + tx * s * 0.95, py + ty * s * 0.95),
                (px - tx * s * 0.35 + nx * s * 0.72, py - ty * s * 0.35 + ny * s * 0.72),
                (px - tx * s * 0.35 - nx * s * 0.72, py - ty * s * 0.35 - ny * s * 0.72),
            ], fill=GOLD)
        draw.ellipse((cx - 20, cy - 20, cx + 20, cy + 20), fill=GOLD)
        sizes = [(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)]
        frames = [img.resize(sz, Image.LANCZOS) for sz in sizes]
        frames[-1].save(ico_path, format="ICO", append_images=frames[:-1], sizes=sizes)
        return ico_path
    except Exception:
        return None


def apply_window_icon(window, ico_path: Path | None = None, *, propagate: bool = False) -> None:
    """Apply embedded .ico via both wm_iconbitmap and iconphoto, beating CTk's 200ms timer."""
    try:
        resolved = ico_path or _resolve_icon_path()
        if not resolved or not resolved.is_file():
            return
        path_str = str(resolved)
        try:
            window.wm_iconbitmap(path_str)
        except Exception:
            pass
        try:
            from PIL import Image, ImageTk

            img = Image.open(resolved).convert("RGBA").resize((64, 64), Image.LANCZOS)
            photo = ImageTk.PhotoImage(img)
            window._icon_photo = photo
            window.iconphoto(propagate, photo)
        except Exception:
            pass
        for delay_ms in (250, 600):
            window.after(delay_ms, lambda w=window, p=path_str: _reapply_iconbitmap(w, p))
    except Exception:
        pass


def _reapply_iconbitmap(window, path_str: str) -> None:
    try:
        if window.winfo_exists():
            window.wm_iconbitmap(path_str)
    except Exception:
        pass


class SahlSyncApp(ctk.CTk):
    def __init__(self, minimized: bool = False):
        super().__init__()
        ctk.set_appearance_mode("dark")
        self.title(f"{APP} v{VERSION}")
        self.geometry("980x680")
        self.minsize(860, 580)
        self.configure(fg_color=CANVAS)
        self.protocol("WM_DELETE_WINDOW", self.hide)
        apply_dark_title_bar(self)
        self._icon_photo = None
        apply_window_icon(self, propagate=True)

        # LAN state
        self.lan_settings = load_lan_settings()
        self.lan_worker: subprocess.Popen | None = None
        self.lan_codes: dict[str, str] = {}
        self.lan_folders: list[str] = list(self.lan_settings.get("folders", []))
        self.lan_activity_text = "Idle"
        self.lan_status_text = "Not sharing"
        self.tray = None
        self._told_tray = False
        self._active_page = "dashboard"
        self._selected_profile_id: str | None = None
        self._qr_image_ref = None
        self._refresh_pending = False
        # Zero-flicker widget & state caches
        self._dash_cards: dict[str, dict] = {}
        self._dash_card_signature: list[tuple] = []
        self._auto_cards: dict[str, dict] = {}
        self._auto_card_signature: list[tuple] = []
        self._selected_auto_id: str | None = None
        self._last_auto_log_key: tuple | None = None
        self._last_metrics: dict[str, object] = {}
        self._last_trace_key: tuple | None = None
        self._last_tray_key: tuple | None = None
        self._last_sb_key: tuple | None = None
        self._last_lan_activity: str | None = None

        # Cloud & Automation engines
        self.engine = ce.CloudSyncRunner(on_update=self._schedule_ui_refresh)
        self.automations = ae.AutomationRunner(on_update=self._schedule_ui_refresh)
        profiles = self.engine.list_profiles()
        if profiles:
            self._selected_profile_id = profiles[0].id
        auto_jobs = self.automations.list_jobs()
        if auto_jobs:
            self._selected_auto_id = auto_jobs[0].id

        # Layout: left sidebar + main container
        self.grid_columnconfigure(1, weight=1)
        self.grid_rowconfigure(0, weight=1)

        self._build_sidebar()
        self.main_area = ctk.CTkFrame(self, fg_color=CANVAS, corner_radius=0)
        self.main_area.grid(row=0, column=1, sticky="nsew", padx=0, pady=0)
        self.main_area.grid_rowconfigure(0, weight=1)
        self.main_area.grid_columnconfigure(0, weight=1)

        self.pages: dict[str, ctk.CTkFrame] = {}
        self._build_dashboard_page()
        self._build_cloud_page()
        self._build_automations_page()
        self._build_wifi_page()
        self._build_settings_page()

        self.show_page("dashboard")
        self.engine.start_scheduler()
        self.automations.start_scheduler()
        self._start_tray()
        self._periodic_tick()

        if minimized:
            if self.tray:
                self.withdraw()
            else:
                self.iconify()
            if self.lan_folders:
                self.after(600, self.toggle_lan)

    # ------------------------------------------------------------------
    # Sidebar
    # ------------------------------------------------------------------
    def _build_sidebar(self) -> None:
        sb = ctk.CTkFrame(self, width=210, fg_color=SIDEBAR, corner_radius=0, border_width=0)
        sb.grid(row=0, column=0, sticky="nsew")
        sb.grid_propagate(False)

        brand = ctk.CTkFrame(sb, fg_color="transparent")
        brand.pack(fill="x", padx=18, pady=(22, 18))
        ctk.CTkLabel(
            brand, text="SAHL SYNC", font=ctk.CTkFont("Segoe UI", 18, "bold"), text_color=GOLD
        ).pack(anchor="w")
        badge = ctk.CTkLabel(
            brand, text=f"v{VERSION}  •  Suite", font=ctk.CTkFont("Segoe UI", 11, "bold"),
            text_color=EMERALD_BRIGHT, fg_color="#0F2E22", corner_radius=8, padx=8, pady=2
        )
        badge.pack(anchor="w", pady=(4, 0))

        self.nav_buttons: dict[str, ctk.CTkButton] = {}
        nav_items = [
            ("dashboard", "  Dashboard"),
            ("cloud", "  Cloud Sync"),
            ("automations", "  Automations"),
            ("wifi", "  Phone Wi-Fi Sync"),
            ("settings", "  Settings & Tools"),
        ]
        for key, label in nav_items:
            btn = ctk.CTkButton(
                sb, text=label, anchor="w", height=40, corner_radius=10,
                fg_color="transparent", hover_color=CARD, text_color=MUTED,
                font=ctk.CTkFont("Segoe UI", 13, "bold"),
                command=lambda k=key: self.show_page(k),
            )
            btn.pack(fill="x", padx=12, pady=3)
            self.nav_buttons[key] = btn

        # Footer live status
        footer = ctk.CTkFrame(sb, fg_color=CARD, border_color=BORDER, border_width=1, corner_radius=12)
        footer.pack(side="bottom", fill="x", padx=12, pady=14)
        self.sb_dot = ctk.CTkLabel(footer, text="●", text_color=EMERALD_BRIGHT, font=ctk.CTkFont("Segoe UI", 12))
        self.sb_dot.pack(side="left", padx=(10, 6), pady=10)
        self.sb_status = ctk.CTkLabel(
            footer, text="All idle", text_color=TEXT, font=ctk.CTkFont("Segoe UI", 12)
        )
        self.sb_status.pack(side="left", pady=10)

    def show_page(self, key: str) -> None:
        self._active_page = key
        for name, frame in self.pages.items():
            if name == key:
                frame.grid(row=0, column=0, sticky="nsew")
            else:
                frame.grid_forget()
        for name, btn in self.nav_buttons.items():
            if name == key:
                btn.configure(fg_color=CARD_ALT, text_color=GOLD)
            else:
                btn.configure(fg_color="transparent", text_color=MUTED)
        self.refresh_all_views()

    # ------------------------------------------------------------------
    # Page 1: Dashboard
    # ------------------------------------------------------------------
    def _build_dashboard_page(self) -> None:
        page = ctk.CTkFrame(self.main_area, fg_color=CANVAS)
        self.pages["dashboard"] = page

        hdr = ctk.CTkFrame(page, fg_color="transparent")
        hdr.pack(fill="x", padx=24, pady=(20, 12))
        ctk.CTkLabel(
            hdr, text="Dashboard", font=ctk.CTkFont("Segoe UI", 24, "bold"), text_color=TEXT
        ).pack(side="left")
        ctk.CTkButton(
            hdr, text="Sync All Now", width=130, height=34, fg_color=GOLD, hover_color=GOLD_HOVER,
            text_color=DARK, font=ctk.CTkFont("Segoe UI", 12, "bold"),
            command=self.engine.trigger_sync_all,
        ).pack(side="right", padx=(8, 0))
        self.dash_pause_btn = ctk.CTkButton(
            hdr, text="Pause Cloud", width=116, height=34, fg_color=CARD, hover_color=CARD_ALT,
            border_color=BORDER, border_width=1, text_color=TEXT,
            command=self.toggle_cloud_pause,
        )
        self.dash_pause_btn.pack(side="right", padx=(8, 0))
        self.dash_eject_btn = ctk.CTkButton(
            hdr, text="Stop Drive Sync (Safe Eject)", width=210, height=34,
            fg_color="#2D2614", hover_color="#3F3318", border_color=AMBER, border_width=1,
            text_color=AMBER, font=ctk.CTkFont("Segoe UI", 12, "bold"),
            command=self._handle_safe_eject_click,
        )

        # 4 Hero Metric Cards
        metrics = ctk.CTkFrame(page, fg_color="transparent")
        metrics.pack(fill="x", padx=24, pady=(0, 14))
        for i in range(4):
            metrics.grid_columnconfigure(i, weight=1)

        self.metric_overall = self._metric_card(metrics, 0, "CLOUD SYNC OVERALL", "0%", GOLD)
        self.metric_disk = self._metric_card(metrics, 1, "PC DISK FREE (C:)", "— GB", EMERALD_BRIGHT)
        self.metric_profiles = self._metric_card(metrics, 2, "ACTIVE PROFILES", "0", TEXT)
        self.metric_wifi = self._metric_card(metrics, 3, "PHONE WI-FI SHARE", "OFF", MUTED)

        # Top Solo Mode Banner (shown only when solo_profile_id is active)
        self.solo_banner = ctk.CTkFrame(
            page, fg_color="#262010", border_color=GOLD, border_width=1, corner_radius=10
        )
        self.solo_banner_lbl = ctk.CTkLabel(
            self.solo_banner,
            text="",
            font=ctk.CTkFont("Segoe UI", 12, "bold"),
            text_color=GOLD,
        )
        self.solo_banner_lbl.pack(side="left", padx=14, pady=9)
        ctk.CTkButton(
            self.solo_banner,
            text="Restore All Profiles",
            width=146,
            height=30,
            fg_color=GOLD,
            hover_color=GOLD_HOVER,
            text_color=DARK,
            font=ctk.CTkFont("Segoe UI", 12, "bold"),
            command=self._clear_solo_mode,
        ).pack(side="right", padx=12, pady=7)

        # Scrollable Profile Cards section header + bulk Enable/Disable controls
        self.dash_section_hdr = ctk.CTkFrame(page, fg_color="transparent")
        self.dash_section_hdr.pack(fill="x", padx=24, pady=(4, 6))
        ctk.CTkLabel(
            self.dash_section_hdr, text="Live Cloud Profiles", font=ctk.CTkFont("Segoe UI", 14, "bold"), text_color=MUTED
        ).pack(side="left")
        ctk.CTkButton(
            self.dash_section_hdr, text="Disable All", width=90, height=28,
            fg_color=CARD, hover_color=CARD_ALT, border_color=BORDER, border_width=1,
            text_color=MUTED, font=ctk.CTkFont("Segoe UI", 11, "bold"),
            command=lambda: self._set_all_profiles_enabled(False),
        ).pack(side="right", padx=(6, 0))
        ctk.CTkButton(
            self.dash_section_hdr, text="Enable All", width=86, height=28,
            fg_color=CARD, hover_color=CARD_ALT, border_color=BORDER, border_width=1,
            text_color=EMERALD_BRIGHT, font=ctk.CTkFont("Segoe UI", 11, "bold"),
            command=lambda: self._set_all_profiles_enabled(True),
        ).pack(side="right")
        self.dash_profiles_scroll = ctk.CTkScrollableFrame(page, fg_color=CANVAS)
        self.dash_profiles_scroll.pack(fill="both", expand=True, padx=20, pady=(0, 14))

    def _metric_card(self, parent, col: int, title: str, initial: str, value_color: str) -> ctk.CTkLabel:
        card = ctk.CTkFrame(parent, fg_color=CARD, border_color=BORDER, border_width=1, corner_radius=14)
        card.grid(row=0, column=col, sticky="ew", padx=5)
        ctk.CTkLabel(
            card, text=title, font=ctk.CTkFont("Segoe UI", 10, "bold"), text_color=MUTED
        ).pack(anchor="w", padx=14, pady=(12, 2))
        val = ctk.CTkLabel(
            card, text=initial, font=ctk.CTkFont("Segoe UI", 22, "bold"), text_color=value_color
        )
        val.pack(anchor="w", padx=14, pady=(0, 12))
        return val

    def _render_dashboard(self) -> None:
        summary = self.engine.overall_summary()
        disk_gb = ce.get_free_disk_gb("C:\\" if os.name == "nt" else "/")
        overall_txt = f"{summary['percent']:.0f}%"
        disk_txt = f"{disk_gb:.1f} GB"
        profiles_txt = str(summary["active_profiles"])
        wifi_val = ("SHARING", GOLD) if self.lan_worker else ("OFF", MUTED)
        pause_txt = "Resume Cloud" if self.engine.paused else "Pause Cloud"

        if self._last_metrics.get("overall") != overall_txt:
            self._last_metrics["overall"] = overall_txt
            self.metric_overall.configure(text=overall_txt)
        if self._last_metrics.get("disk") != disk_txt:
            self._last_metrics["disk"] = disk_txt
            self.metric_disk.configure(text=disk_txt)
        if self._last_metrics.get("profiles") != profiles_txt:
            self._last_metrics["profiles"] = profiles_txt
            self.metric_profiles.configure(text=profiles_txt)
        if self._last_metrics.get("wifi") != wifi_val:
            self._last_metrics["wifi"] = wifi_val
            self.metric_wifi.configure(text=wifi_val[0], text_color=wifi_val[1])
        if self._last_metrics.get("pause") != pause_txt:
            self._last_metrics["pause"] = pause_txt
            self.dash_pause_btn.configure(text=pause_txt)

        has_ext = bool(self.engine.external_drive_labels())
        ejected = self.engine.has_ejected_drives()
        eject_state = (has_ext, ejected)
        if self._last_metrics.get("eject") != eject_state:
            self._last_metrics["eject"] = eject_state
            if has_ext:
                if ejected:
                    self.dash_eject_btn.configure(
                        text="Resume Drive Sync", fg_color="#0F2E22", hover_color="#174534",
                        border_color=EMERALD_BRIGHT, text_color=EMERALD_BRIGHT,
                    )
                else:
                    self.dash_eject_btn.configure(
                        text="Stop Drive Sync (Safe Eject)", fg_color="#2D2614", hover_color="#3F3318",
                        border_color=AMBER, text_color=AMBER,
                    )
                self.dash_eject_btn.pack(side="right")
            else:
                self.dash_eject_btn.pack_forget()

        solo_id = summary.get("solo_profile_id")
        solo_name = summary.get("solo_profile_name") or ""
        solo_state = (solo_id, solo_name)
        if self._last_metrics.get("solo") != solo_state:
            self._last_metrics["solo"] = solo_state
            if solo_id:
                banner_text = (
                    f"Solo Mode Active — Running ONLY: {solo_name or solo_id} (all other profiles paused)"
                )
                self.solo_banner_lbl.configure(text=banner_text)
                self.solo_banner.pack(fill="x", padx=24, pady=(0, 10), before=self.dash_section_hdr)
            else:
                self.solo_banner.pack_forget()

        profiles = self.engine.list_profiles()
        if not profiles:
            empty_sig = [("__empty__",)]
            if self._dash_card_signature != empty_sig:
                for child in self.dash_profiles_scroll.winfo_children():
                    child.destroy()
                self._dash_cards.clear()
                self._dash_card_signature = empty_sig
                empty = ctk.CTkFrame(
                    self.dash_profiles_scroll, fg_color=CARD, border_color=BORDER, border_width=1, corner_radius=14
                )
                empty.pack(fill="x", padx=4, pady=8)
                ctk.CTkLabel(
                    empty, text="No Cloud Sync Profiles Yet",
                    font=ctk.CTkFont("Segoe UI", 16, "bold"), text_color=GOLD
                ).pack(pady=(24, 6))
                ctk.CTkLabel(
                    empty,
                    text="Connect OneDrive or any local folder to Google Drive with optional Files On-Demand auto-dehydration.",
                    text_color=MUTED, wraplength=480, justify="center"
                ).pack(pady=(0, 14))
                ctk.CTkButton(
                    empty, text="+ Add Your First Cloud Sync Profile", fg_color=GOLD, hover_color=GOLD_HOVER,
                    text_color=DARK, font=ctk.CTkFont("Segoe UI", 13, "bold"), height=38,
                    command=lambda: ProfileDialog(self, None, self._save_profile),
                ).pack(pady=(0, 24))
            return

        signature = [(p.id, p.name, p.mode, p.online_only_dehydrate, p.volume_label) for p in profiles]
        if signature != self._dash_card_signature:
            for child in self.dash_profiles_scroll.winfo_children():
                child.destroy()
            self._dash_cards.clear()
            self._dash_card_signature = signature
            for p in profiles:
                self._dash_cards[p.id] = self._build_profile_card(self.dash_profiles_scroll, p, solo_id=solo_id)
        else:
            for p in profiles:
                entry = self._dash_cards.get(p.id)
                if entry is not None:
                    self._update_profile_card(entry, p, solo_id=solo_id)

    @staticmethod
    def _profile_meta_text(p: ce.CloudProfile) -> str:
        meta_parts = [f"{p.percent:.0f}%", p.stage]
        if p.total_gb > 0:
            meta_parts.append(f"{p.uploaded_gb:.2f} / {p.total_gb:.2f} GB")
        if p.files_total > 0:
            meta_parts.append(f"{p.files_done}/{p.files_total} files")
        if p.speed_text:
            meta_parts.append(p.speed_text)
        if p.eta_text:
            meta_parts.append(f"ETA {p.eta_text}")
        return "  •  ".join(meta_parts)

    @staticmethod
    def _profile_detail(p: ce.CloudProfile) -> tuple[str, str]:
        if p.last_error:
            return (f"⚠ {p.last_error}", CORAL)
        if p.current_action:
            return (p.current_action, TEXT)
        return ("", TEXT)

    def _build_profile_card(self, parent, p: ce.CloudProfile, solo_id: str | None = None) -> dict:
        fg, bg, pill_text = STATE_COLORS.get(p.last_status, STATE_COLORS["idle"])
        is_solo = bool(solo_id and solo_id == p.id)
        card_border = GOLD if is_solo else BORDER
        card = ctk.CTkFrame(parent, fg_color=CARD, border_color=card_border, border_width=1, corner_radius=14)
        card.pack(fill="x", padx=4, pady=6)

        top = ctk.CTkFrame(card, fg_color="transparent")
        top.pack(fill="x", padx=16, pady=(12, 4))
        name_lbl = ctk.CTkLabel(top, text=p.name, font=ctk.CTkFont("Segoe UI", 15, "bold"), text_color=TEXT)
        name_lbl.pack(side="left")
        mode_label_map = {"two_way": "Two-Way", "one_way": "One-Way", "pull": "Cloud → Local"}
        mode_text = mode_label_map.get(p.mode, "One-Way")
        mode_lbl = ctk.CTkLabel(
            top, text=mode_text, font=ctk.CTkFont("Segoe UI", 10, "bold"),
            text_color=TEXT, fg_color=CARD_ALT, corner_radius=6, padx=8, pady=2
        )
        mode_lbl.pack(side="left", padx=(10, 4))
        if p.volume_label:
            vol_lbl = ctk.CTkLabel(
                top, text=f"USB: {p.volume_label}", font=ctk.CTkFont("Segoe UI", 10, "bold"),
                text_color=EMERALD_BRIGHT, fg_color="#102C2A", corner_radius=6, padx=8, pady=2
            )
            vol_lbl.pack(side="left", padx=4)
        online_lbl: ctk.CTkLabel | None = None
        if p.online_only_dehydrate:
            online_lbl = ctk.CTkLabel(
                top, text="Online-Only", font=ctk.CTkFont("Segoe UI", 10, "bold"),
                text_color=GOLD, fg_color="#2D2614", corner_radius=6, padx=8, pady=2
            )
            online_lbl.pack(side="left", padx=4)

        enabled_var = tk.BooleanVar(value=bool(p.enabled))
        sw_text = "ON" if p.enabled else "OFF"
        sw_color = EMERALD_BRIGHT if p.enabled else MUTED
        enabled_switch = ctk.CTkSwitch(
            top,
            text=sw_text,
            width=44,
            switch_width=36,
            switch_height=18,
            variable=enabled_var,
            progress_color=EMERALD,
            button_color=TEXT,
            text_color=sw_color,
            font=ctk.CTkFont("Segoe UI", 10, "bold"),
            command=lambda pid=p.id, v=enabled_var: self._on_toggle_profile_enabled(pid, v),
        )
        enabled_switch.pack(side="right", padx=(10, 0))

        pill_lbl = ctk.CTkLabel(
            top, text=pill_text, font=ctk.CTkFont("Segoe UI", 10, "bold"),
            text_color=fg, fg_color=bg, corner_radius=6, padx=8, pady=2
        )
        pill_lbl.pack(side="right")

        bar_color = GOLD if p.last_status == "syncing" else EMERALD
        bar_val = max(0.0, min(1.0, p.percent / 100.0))
        bar = ctk.CTkProgressBar(card, height=8, progress_color=bar_color, fg_color="#1A2E33")
        bar.pack(fill="x", padx=16, pady=(6, 6))
        bar.set(bar_val)

        meta_text = self._profile_meta_text(p)
        meta_lbl = ctk.CTkLabel(
            card, text=meta_text, text_color=MUTED, font=ctk.CTkFont("Segoe UI", 11)
        )
        meta_lbl.pack(anchor="w", padx=16)

        detail_text, detail_color = self._profile_detail(p)
        detail_lbl = ctk.CTkLabel(
            card, text=detail_text, text_color=detail_color, font=ctk.CTkFont("Segoe UI", 11),
            wraplength=660, justify="left"
        )
        detail_lbl.pack(anchor="w", padx=16, pady=(2, 0))
        if not detail_text:
            detail_lbl.pack_forget()

        btns = ctk.CTkFrame(card, fg_color="transparent")
        btns.pack(fill="x", padx=16, pady=(8, 12))
        ctk.CTkButton(
            btns, text="Sync Now", width=94, height=30, fg_color=EMERALD, hover_color=EMERALD_BRIGHT,
            text_color=DARK, font=ctk.CTkFont("Segoe UI", 11, "bold"),
            command=lambda pid=p.id: self.engine.trigger_sync(pid),
        ).pack(side="left", padx=(0, 6))
        ctk.CTkButton(
            btns, text="Stop", width=70, height=30, fg_color=CARD_ALT, hover_color=BORDER,
            text_color=TEXT, font=ctk.CTkFont("Segoe UI", 11),
            command=lambda pid=p.id: self.engine.cancel_profile(pid),
        ).pack(side="left", padx=(0, 6))
        ctk.CTkButton(
            btns, text="Trace", width=74, height=30, fg_color=CARD_ALT, hover_color=BORDER,
            text_color=GOLD, font=ctk.CTkFont("Segoe UI", 11),
            command=lambda pid=p.id: self._open_trace(pid),
        ).pack(side="left", padx=(0, 6))
        solo_btn = ctk.CTkButton(
            btns,
            text="Exit Solo" if is_solo else "Solo",
            width=82,
            height=30,
            fg_color=GOLD if is_solo else CARD_ALT,
            hover_color=GOLD_HOVER if is_solo else BORDER,
            text_color=DARK if is_solo else GOLD,
            font=ctk.CTkFont("Segoe UI", 11, "bold" if is_solo else "normal"),
            command=lambda pid=p.id: self._toggle_solo_mode(pid),
        )
        solo_btn.pack(side="left")

        return {
            "card": card,
            "name_lbl": name_lbl,
            "mode_lbl": mode_lbl,
            "online_lbl": online_lbl,
            "enabled_var": enabled_var,
            "enabled_switch": enabled_switch,
            "pill_lbl": pill_lbl,
            "bar": bar,
            "meta_lbl": meta_lbl,
            "detail_lbl": detail_lbl,
            "btns": btns,
            "solo_btn": solo_btn,
            "last_values": {
                "enabled": bool(p.enabled),
                "is_solo": is_solo,
                "pill": (pill_text, fg, bg),
                "bar_color": bar_color,
                "bar_val": round(bar_val, 4),
                "meta": meta_text,
                "detail": (detail_text, detail_color),
            },
        }

    def _update_profile_card(self, entry: dict, p: ce.CloudProfile, solo_id: str | None = None) -> None:
        last = entry["last_values"]
        is_enabled = bool(p.enabled)
        if last["enabled"] != is_enabled:
            last["enabled"] = is_enabled
            entry["enabled_var"].set(is_enabled)
            entry["enabled_switch"].configure(
                text="ON" if is_enabled else "OFF",
                text_color=EMERALD_BRIGHT if is_enabled else MUTED,
            )

        is_solo = bool(solo_id and solo_id == p.id)
        if last["is_solo"] != is_solo:
            last["is_solo"] = is_solo
            entry["card"].configure(border_color=GOLD if is_solo else BORDER)
            entry["solo_btn"].configure(
                text="Exit Solo" if is_solo else "Solo",
                fg_color=GOLD if is_solo else CARD_ALT,
                hover_color=GOLD_HOVER if is_solo else BORDER,
                text_color=DARK if is_solo else GOLD,
                font=ctk.CTkFont("Segoe UI", 11, "bold" if is_solo else "normal"),
            )

        fg, bg, pill_text = STATE_COLORS.get(p.last_status, STATE_COLORS["idle"])
        pill_key = (pill_text, fg, bg)
        if last["pill"] != pill_key:
            last["pill"] = pill_key
            entry["pill_lbl"].configure(text=pill_text, text_color=fg, fg_color=bg)

        bar_color = GOLD if p.last_status == "syncing" else EMERALD
        if last["bar_color"] != bar_color:
            last["bar_color"] = bar_color
            entry["bar"].configure(progress_color=bar_color)

        bar_val = max(0.0, min(1.0, p.percent / 100.0))
        bar_val_r = round(bar_val, 4)
        if last["bar_val"] != bar_val_r:
            last["bar_val"] = bar_val_r
            entry["bar"].set(bar_val)

        meta_text = self._profile_meta_text(p)
        if last["meta"] != meta_text:
            last["meta"] = meta_text
            entry["meta_lbl"].configure(text=meta_text)

        detail_key = self._profile_detail(p)
        if last["detail"] != detail_key:
            was_empty = not last["detail"][0]
            last["detail"] = detail_key
            detail_text, detail_color = detail_key
            if detail_text:
                entry["detail_lbl"].configure(text=detail_text, text_color=detail_color)
                if was_empty:
                    entry["detail_lbl"].pack(anchor="w", padx=16, pady=(2, 0), before=entry["btns"])
            else:
                entry["detail_lbl"].pack_forget()

    def _on_toggle_profile_enabled(self, profile_id: str, var: tk.BooleanVar) -> None:
        self.engine.set_profile_enabled(profile_id, bool(var.get()))
        self.refresh_all_views()

    def _set_all_profiles_enabled(self, enabled: bool) -> None:
        self.engine.set_all_enabled(enabled)
        self.refresh_all_views()

    def _toggle_solo_mode(self, profile_id: str) -> None:
        if self.engine.solo_profile_id == profile_id:
            self.engine.clear_solo()
        else:
            self.engine.start_solo(profile_id)
        self.refresh_all_views()

    def _clear_solo_mode(self) -> None:
        self.engine.clear_solo()
        self.refresh_all_views()

    def _open_trace(self, profile_id: str) -> None:
        self._selected_profile_id = profile_id
        self.show_page("cloud")

    def _handle_safe_eject_click(self) -> None:
        if self.engine.has_ejected_drives():
            self.engine.resume_drive_sync()
            self.refresh_all_views()
            return
        self._stop_drives_safe_eject()

    def _stop_drives_safe_eject(self) -> None:
        def worker():
            self.engine.stop_drive_sync()
            self.after(
                0,
                lambda: (
                    self.refresh_all_views(),
                    messagebox.showinfo(
                        APP,
                        "All external drive sync jobs stopped and file handles closed.\n"
                        "You can now safely eject your drive.",
                    ),
                ),
            )

        threading.Thread(target=worker, daemon=True).start()

    # ------------------------------------------------------------------
    # Page 2: Cloud Sync (Profiles & Live Trace)
    # ------------------------------------------------------------------
    def _build_cloud_page(self) -> None:
        page = ctk.CTkFrame(self.main_area, fg_color=CANVAS)
        self.pages["cloud"] = page

        hdr = ctk.CTkFrame(page, fg_color="transparent")
        hdr.pack(fill="x", padx=24, pady=(20, 10))
        ctk.CTkLabel(
            hdr, text="Cloud Sync", font=ctk.CTkFont("Segoe UI", 24, "bold"), text_color=TEXT
        ).pack(side="left")

        toolbar = ctk.CTkFrame(page, fg_color="transparent")
        toolbar.pack(fill="x", padx=24, pady=(0, 10))
        ctk.CTkButton(
            toolbar, text="+ Add Profile", width=116, height=32, fg_color=GOLD, hover_color=GOLD_HOVER,
            text_color=DARK, font=ctk.CTkFont("Segoe UI", 12, "bold"),
            command=lambda: ProfileDialog(self, None, self._save_profile),
        ).pack(side="left", padx=(0, 6))
        ctk.CTkButton(
            toolbar, text="Edit", width=70, height=32, fg_color=CARD, hover_color=CARD_ALT,
            border_color=BORDER, border_width=1, text_color=TEXT, command=self._edit_selected_profile
        ).pack(side="left", padx=(0, 6))
        ctk.CTkButton(
            toolbar, text="Delete", width=76, height=32, fg_color=CARD, hover_color="#3B1518",
            border_color=BORDER, border_width=1, text_color=CORAL, command=self._delete_selected_profile
        ).pack(side="left", padx=(0, 6))
        ctk.CTkButton(
            toolbar, text="Sync All", width=86, height=32, fg_color=EMERALD, hover_color=EMERALD_BRIGHT,
            text_color=DARK, font=ctk.CTkFont("Segoe UI", 12, "bold"), command=self.engine.trigger_sync_all
        ).pack(side="right", padx=(6, 0))
        ctk.CTkButton(
            toolbar, text="Pause All", width=86, height=32, fg_color=CARD, hover_color=CARD_ALT,
            border_color=BORDER, border_width=1, text_color=TEXT, command=self.toggle_cloud_pause
        ).pack(side="right")

        self.cloud_selector = ctk.CTkOptionMenu(
            page, values=["(No profiles)"], fg_color=CARD, button_color=EMERALD, text_color=TEXT,
            command=self._on_cloud_select_change,
        )
        self.cloud_selector.pack(fill="x", padx=24, pady=(0, 10))

        # Live Trace Terminal Card
        term_card = ctk.CTkFrame(page, fg_color=CARD, border_color=BORDER, border_width=1, corner_radius=14)
        term_card.pack(fill="both", expand=True, padx=24, pady=(0, 18))
        term_hdr = ctk.CTkFrame(term_card, fg_color="transparent")
        term_hdr.pack(fill="x", padx=14, pady=(10, 6))
        ctk.CTkLabel(
            term_hdr, text="Live Trace Terminal", font=ctk.CTkFont("Segoe UI", 13, "bold"), text_color=GOLD
        ).pack(side="left")
        ctk.CTkButton(
            term_hdr, text="Clear View", width=84, height=28, fg_color=CARD_ALT, hover_color=BORDER,
            text_color=TEXT, command=self._clear_selected_logs
        ).pack(side="right", padx=(6, 0))
        ctk.CTkButton(
            term_hdr, text="Open Log File", width=104, height=28, fg_color=CARD_ALT, hover_color=BORDER,
            text_color=TEXT, command=self._open_selected_log_file
        ).pack(side="right")

        self.trace_box = ctk.CTkTextbox(
            term_card, fg_color=TERMINAL, text_color="#C7D9D4",
            font=ctk.CTkFont("Consolas", 10), border_color=BORDER, border_width=1
        )
        self.trace_box.pack(fill="both", expand=True, padx=14, pady=(0, 14))

    def _save_profile(self, profile: ce.CloudProfile) -> None:
        self.engine.upsert_profile(profile)
        self._selected_profile_id = profile.id
        self.refresh_all_views()

    def _edit_selected_profile(self) -> None:
        p = self.engine.get_profile(self._selected_profile_id or "")
        if not p:
            messagebox.showinfo(APP, "Select or add a profile first.")
            return
        ProfileDialog(self, p, self._save_profile)

    def _delete_selected_profile(self) -> None:
        p = self.engine.get_profile(self._selected_profile_id or "")
        if not p:
            return
        if messagebox.askyesno(APP, f"Delete profile '{p.name}'?\n(Your files are NOT deleted.)"):
            self.engine.delete_profile(p.id)
            remaining = self.engine.list_profiles()
            self._selected_profile_id = remaining[0].id if remaining else None
            self.refresh_all_views()

    def _on_cloud_select_change(self, label: str) -> None:
        for p in self.engine.list_profiles():
            if f"{p.name} ({p.stage})" == label:
                self._selected_profile_id = p.id
                self._render_cloud_page()
                return

    def _clear_selected_logs(self) -> None:
        if self._selected_profile_id:
            self.engine.clear_logs(self._selected_profile_id)
            self._render_cloud_page()

    def _open_selected_log_file(self) -> None:
        if not self._selected_profile_id:
            return
        log_path = self.engine.log_file_for(self._selected_profile_id)
        log_path.touch(exist_ok=True)
        if os.name == "nt":
            os.startfile(str(log_path))  # type: ignore[attr-defined]

    def _render_cloud_page(self) -> None:
        profiles = self.engine.list_profiles()
        if not profiles:
            trace_key = ("__empty__",)
            if trace_key == self._last_trace_key:
                return
            self._last_trace_key = trace_key
            self.cloud_selector.configure(values=["(No profiles)"])
            self.cloud_selector.set("(No profiles)")
            self.trace_box.delete("1.0", "end")
            self.trace_box.insert("1.0", "No cloud profiles configured yet.\nClick '+ Add Profile' to start.\n")
            return
        labels = tuple(f"{p.name} ({p.stage})" for p in profiles)
        current = next((p for p in profiles if p.id == self._selected_profile_id), profiles[0])
        self._selected_profile_id = current.id
        logs = self.engine.get_logs(current.id)
        trace_key = (current.id, len(logs), logs[-1] if logs else "", labels)
        if trace_key == self._last_trace_key:
            return
        prev_key = self._last_trace_key
        prev_profile_id = prev_key[0] if prev_key and len(prev_key) == 4 else None
        prev_labels = prev_key[3] if prev_key and len(prev_key) == 4 else None
        self._last_trace_key = trace_key

        if labels != prev_labels:
            self.cloud_selector.configure(values=list(labels))
        selected_label = f"{current.name} ({current.stage})"
        if self.cloud_selector.get() != selected_label:
            self.cloud_selector.set(selected_label)

        switched_profile = prev_profile_id != current.id
        try:
            at_bottom = self.trace_box.yview()[1] >= 0.95
        except Exception:
            at_bottom = True

        arrow = "↔" if current.mode == "two_way" else ("←" if current.mode == "pull" else "→")
        vol_note = f"  [USB: {current.volume_label}]" if current.volume_label else ""
        text = "\n".join(logs) if logs else f"Ready{vol_note} — {current.local_path}  {arrow}  {current.remote_path}\n"
        self.trace_box.delete("1.0", "end")
        self.trace_box.insert("1.0", text)
        if switched_profile or at_bottom:
            self.trace_box.see("end")

    # ------------------------------------------------------------------
    # Page 2b: Automations Hub
    # ------------------------------------------------------------------
    def _build_automations_page(self) -> None:
        page = ctk.CTkFrame(self.main_area, fg_color=CANVAS)
        self.pages["automations"] = page

        hdr = ctk.CTkFrame(page, fg_color="transparent")
        hdr.pack(fill="x", padx=24, pady=(20, 10))
        ctk.CTkLabel(
            hdr, text="Automations", font=ctk.CTkFont("Segoe UI", 24, "bold"), text_color=TEXT
        ).pack(side="left")
        ctk.CTkButton(
            hdr, text="Run Enabled", width=116, height=34, fg_color=EMERALD, hover_color=EMERALD_BRIGHT,
            text_color=DARK, font=ctk.CTkFont("Segoe UI", 12, "bold"),
            command=self.automations.trigger_all_enabled,
        ).pack(side="right", padx=(8, 0))
        ctk.CTkButton(
            hdr, text="+ Add Script", width=124, height=34, fg_color=GOLD, hover_color=GOLD_HOVER,
            text_color=DARK, font=ctk.CTkFont("Segoe UI", 12, "bold"),
            command=lambda: AutomationDialog(self, None, self._save_automation),
        ).pack(side="right")

        self.auto_scroll = ctk.CTkScrollableFrame(page, fg_color=CANVAS, height=260)
        self.auto_scroll.pack(fill="both", expand=True, padx=20, pady=(0, 10))

        # Lower Live Script Log Viewer
        log_card = ctk.CTkFrame(page, fg_color=CARD, border_color=BORDER, border_width=1, corner_radius=14)
        log_card.pack(fill="x", padx=24, pady=(0, 16))
        log_hdr = ctk.CTkFrame(log_card, fg_color="transparent")
        log_hdr.pack(fill="x", padx=14, pady=(10, 6))
        self.auto_log_title = ctk.CTkLabel(
            log_hdr, text="Live Script Log Viewer", font=ctk.CTkFont("Segoe UI", 13, "bold"), text_color=GOLD
        )
        self.auto_log_title.pack(side="left")
        ctk.CTkButton(
            log_hdr, text="Clear View", width=84, height=28, fg_color=CARD_ALT, hover_color=BORDER,
            text_color=TEXT, command=self._clear_selected_auto_logs
        ).pack(side="right", padx=(6, 0))
        ctk.CTkButton(
            log_hdr, text="Open Log File", width=104, height=28, fg_color=CARD_ALT, hover_color=BORDER,
            text_color=TEXT, command=self._open_selected_auto_log_file
        ).pack(side="right")
        self.auto_log_box = ctk.CTkTextbox(
            log_card, height=150, fg_color=TERMINAL, text_color="#C7D9D4",
            font=ctk.CTkFont("Consolas", 10), border_color=BORDER, border_width=1
        )
        self.auto_log_box.pack(fill="x", padx=14, pady=(0, 12))

    @staticmethod
    def _format_auto_schedule(job: ae.AutomationJob) -> str:
        mins = max(1, int(job.interval_minutes or 60))
        if mins % 60 == 0 and mins >= 60:
            unit = f"{mins // 60}h"
        else:
            unit = f"{mins}m"
        if job.schedule == "startup":
            return "On Startup"
        if job.schedule == "interval":
            return f"Every {unit}"
        if job.schedule == "startup_and_interval":
            return f"Startup + Every {unit}"
        return "Manual"

    @staticmethod
    def _auto_meta_text(job: ae.AutomationJob) -> str:
        parts = [job.script_path or "(no script)"]
        if job.last_run_at:
            parts.append(f"Last: {job.last_run_at.replace('T', ' ').replace('Z', '')}")
        if job.last_exit_code is not None:
            parts.append(f"Exit {job.last_exit_code}")
        if job.last_duration_sec > 0:
            parts.append(f"{job.last_duration_sec:.1f}s")
        return "  •  ".join(parts)

    def _save_automation(self, job: ae.AutomationJob) -> None:
        self.automations.upsert_job(job)
        self._selected_auto_id = job.id
        self.refresh_all_views()

    def _delete_automation(self, job_id: str) -> None:
        job = self.automations.get_job(job_id)
        if not job:
            return
        if messagebox.askyesno(APP, f"Delete automation '{job.name}'?\n(The script file is NOT deleted.)"):
            self.automations.delete_job(job_id)
            remaining = self.automations.list_jobs()
            self._selected_auto_id = remaining[0].id if remaining else None
            self.refresh_all_views()

    def _select_auto_logs(self, job_id: str) -> None:
        self._selected_auto_id = job_id
        self._render_automations_page()

    def _clear_selected_auto_logs(self) -> None:
        if self._selected_auto_id:
            self.automations.clear_logs(self._selected_auto_id)
            self._last_auto_log_key = None
            self._render_automations_page()

    def _open_selected_auto_log_file(self) -> None:
        if not self._selected_auto_id:
            return
        log_path = self.automations.log_file_for(self._selected_auto_id)
        log_path.touch(exist_ok=True)
        if os.name == "nt":
            os.startfile(str(log_path))  # type: ignore[attr-defined]

    def _build_automation_card(self, parent, job: ae.AutomationJob) -> dict:
        fg, bg, pill_text = AUTO_STATE_COLORS.get(job.last_status, AUTO_STATE_COLORS["idle"])
        ext = Path(job.script_path).suffix.upper() or "SCRIPT"
        sched_text = self._format_auto_schedule(job)

        card = ctk.CTkFrame(parent, fg_color=CARD, border_color=BORDER, border_width=1, corner_radius=14)
        card.pack(fill="x", padx=4, pady=6)

        top = ctk.CTkFrame(card, fg_color="transparent")
        top.pack(fill="x", padx=16, pady=(12, 4))
        ctk.CTkLabel(top, text=job.name, font=ctk.CTkFont("Segoe UI", 15, "bold"), text_color=TEXT).pack(side="left")
        ctk.CTkLabel(
            top, text=ext, font=ctk.CTkFont("Segoe UI", 10, "bold"),
            text_color=GOLD, fg_color="#2D2614", corner_radius=6, padx=7, pady=2
        ).pack(side="left", padx=(8, 4))
        ctk.CTkLabel(
            top, text=sched_text, font=ctk.CTkFont("Segoe UI", 10, "bold"),
            text_color=TEXT, fg_color=CARD_ALT, corner_radius=6, padx=8, pady=2
        ).pack(side="left", padx=4)

        pill_lbl = ctk.CTkLabel(
            top, text=pill_text, font=ctk.CTkFont("Segoe UI", 10, "bold"),
            text_color=fg, fg_color=bg, corner_radius=6, padx=8, pady=2
        )
        pill_lbl.pack(side="right", padx=(8, 0))

        sw_var = tk.BooleanVar(value=job.enabled)
        ctk.CTkSwitch(
            top, text="", width=42, variable=sw_var, progress_color=EMERALD,
            command=lambda jid=job.id, v=sw_var: self.automations.set_enabled(jid, v.get()),
        ).pack(side="right")

        meta_text = self._auto_meta_text(job)
        meta_lbl = ctk.CTkLabel(
            card, text=meta_text, text_color=MUTED, font=ctk.CTkFont("Segoe UI", 11),
            wraplength=680, justify="left"
        )
        meta_lbl.pack(anchor="w", padx=16)

        err_lbl = ctk.CTkLabel(
            card, text=f"⚠ {job.last_error}" if job.last_error else "", text_color=CORAL,
            font=ctk.CTkFont("Segoe UI", 11), wraplength=680, justify="left"
        )
        if job.last_error:
            err_lbl.pack(anchor="w", padx=16, pady=(2, 0))

        btns = ctk.CTkFrame(card, fg_color="transparent")
        btns.pack(fill="x", padx=16, pady=(8, 12))
        ctk.CTkButton(
            btns, text="Run Now", width=88, height=30, fg_color=EMERALD, hover_color=EMERALD_BRIGHT,
            text_color=DARK, font=ctk.CTkFont("Segoe UI", 11, "bold"),
            command=lambda jid=job.id: (self._select_auto_logs(jid), self.automations.trigger_run(jid)),
        ).pack(side="left", padx=(0, 6))
        ctk.CTkButton(
            btns, text="Stop", width=66, height=30, fg_color=CARD_ALT, hover_color=BORDER,
            text_color=TEXT, font=ctk.CTkFont("Segoe UI", 11),
            command=lambda jid=job.id: self.automations.stop_job(jid),
        ).pack(side="left", padx=(0, 6))
        ctk.CTkButton(
            btns, text="Logs", width=66, height=30, fg_color=CARD_ALT, hover_color=BORDER,
            text_color=GOLD, font=ctk.CTkFont("Segoe UI", 11),
            command=lambda jid=job.id: self._select_auto_logs(jid),
        ).pack(side="left", padx=(0, 6))
        ctk.CTkButton(
            btns, text="Edit", width=64, height=30, fg_color=CARD_ALT, hover_color=BORDER,
            text_color=TEXT, font=ctk.CTkFont("Segoe UI", 11),
            command=lambda jid=job.id: AutomationDialog(self, self.automations.get_job(jid), self._save_automation),
        ).pack(side="left", padx=(0, 6))
        ctk.CTkButton(
            btns, text="Delete", width=72, height=30, fg_color=CARD_ALT, hover_color="#3B1518",
            text_color=CORAL, font=ctk.CTkFont("Segoe UI", 11),
            command=lambda jid=job.id: self._delete_automation(jid),
        ).pack(side="left")

        return {
            "pill_lbl": pill_lbl,
            "sw_var": sw_var,
            "meta_lbl": meta_lbl,
            "err_lbl": err_lbl,
            "btns": btns,
            "last": {
                "pill": (pill_text, fg, bg),
                "enabled": job.enabled,
                "meta": meta_text,
                "error": job.last_error,
            },
        }

    def _update_automation_card(self, entry: dict, job: ae.AutomationJob) -> None:
        last = entry["last"]
        fg, bg, pill_text = AUTO_STATE_COLORS.get(job.last_status, AUTO_STATE_COLORS["idle"])
        pill_key = (pill_text, fg, bg)
        if last["pill"] != pill_key:
            last["pill"] = pill_key
            entry["pill_lbl"].configure(text=pill_text, text_color=fg, fg_color=bg)
        if last["enabled"] != job.enabled:
            last["enabled"] = job.enabled
            entry["sw_var"].set(job.enabled)
        meta_text = self._auto_meta_text(job)
        if last["meta"] != meta_text:
            last["meta"] = meta_text
            entry["meta_lbl"].configure(text=meta_text)
        if last["error"] != job.last_error:
            was_empty = not last["error"]
            last["error"] = job.last_error
            if job.last_error:
                entry["err_lbl"].configure(text=f"⚠ {job.last_error}")
                if was_empty:
                    entry["err_lbl"].pack(anchor="w", padx=16, pady=(2, 0), before=entry["btns"])
            else:
                entry["err_lbl"].pack_forget()

    def _render_automations_page(self) -> None:
        jobs = self.automations.list_jobs()
        if not jobs:
            empty_sig = [("__empty__",)]
            if self._auto_card_signature != empty_sig:
                for child in self.auto_scroll.winfo_children():
                    child.destroy()
                self._auto_cards.clear()
                self._auto_card_signature = empty_sig
                empty = ctk.CTkFrame(
                    self.auto_scroll, fg_color=CARD, border_color=BORDER, border_width=1, corner_radius=14
                )
                empty.pack(fill="x", padx=4, pady=8)
                ctk.CTkLabel(
                    empty, text="No Automation Scripts Yet",
                    font=ctk.CTkFont("Segoe UI", 16, "bold"), text_color=GOLD
                ).pack(pady=(22, 6))
                ctk.CTkLabel(
                    empty,
                    text="Add any .ps1, .bat, .cmd, .vbs, .py, or .exe script to run on demand, at startup, or on a schedule.",
                    text_color=MUTED, wraplength=480, justify="center"
                ).pack(pady=(0, 14))
                ctk.CTkButton(
                    empty, text="+ Add Your First Script", fg_color=GOLD, hover_color=GOLD_HOVER,
                    text_color=DARK, font=ctk.CTkFont("Segoe UI", 13, "bold"), height=36,
                    command=lambda: AutomationDialog(self, None, self._save_automation),
                ).pack(pady=(0, 22))
            log_key = ("__empty__",)
            if self._last_auto_log_key != log_key:
                self._last_auto_log_key = log_key
                self.auto_log_title.configure(text="Live Script Log Viewer")
                self.auto_log_box.delete("1.0", "end")
                self.auto_log_box.insert("1.0", "No automation scripts configured yet.\n")
            return

        sig = [(j.id, j.name, j.script_path, j.schedule, j.interval_minutes) for j in jobs]
        if sig != self._auto_card_signature:
            for child in self.auto_scroll.winfo_children():
                child.destroy()
            self._auto_cards.clear()
            self._auto_card_signature = sig
            for j in jobs:
                self._auto_cards[j.id] = self._build_automation_card(self.auto_scroll, j)
        else:
            for j in jobs:
                entry = self._auto_cards.get(j.id)
                if entry is not None:
                    self._update_automation_card(entry, j)

        current = next((j for j in jobs if j.id == self._selected_auto_id), jobs[0])
        self._selected_auto_id = current.id
        logs = self.automations.get_logs(current.id)
        log_key = (current.id, len(logs), logs[-1] if logs else "")
        if log_key != self._last_auto_log_key:
            prev_id = self._last_auto_log_key[0] if self._last_auto_log_key else None
            self._last_auto_log_key = log_key
            self.auto_log_title.configure(text=f"Live Script Log Viewer — {current.name}")
            try:
                at_bottom = self.auto_log_box.yview()[1] >= 0.95
            except Exception:
                at_bottom = True
            text = "\n".join(logs) if logs else f"Ready — {current.script_path}\nClick 'Run Now' to execute and stream output.\n"
            self.auto_log_box.delete("1.0", "end")
            self.auto_log_box.insert("1.0", text)
            if prev_id != current.id or at_bottom:
                self.auto_log_box.see("end")

    # ------------------------------------------------------------------
    # Page 3: Phone Wi-Fi Sync (100% compatible with sahl_sync_lan.py)
    # ------------------------------------------------------------------
    def _build_wifi_page(self) -> None:
        page = ctk.CTkFrame(self.main_area, fg_color=CANVAS)
        self.pages["wifi"] = page

        hdr = ctk.CTkFrame(page, fg_color="transparent")
        hdr.pack(fill="x", padx=24, pady=(20, 10))
        ctk.CTkLabel(
            hdr, text="Phone Wi-Fi Sync", font=ctk.CTkFont("Segoe UI", 24, "bold"), text_color=TEXT
        ).pack(side="left")
        self.lan_pill = ctk.CTkLabel(
            hdr, text="OFF", font=ctk.CTkFont("Segoe UI", 11, "bold"),
            text_color=MUTED, fg_color=CARD, corner_radius=8, padx=10, pady=3
        )
        self.lan_pill.pack(side="right")

        body = ctk.CTkFrame(page, fg_color="transparent")
        body.pack(fill="both", expand=True, padx=24, pady=(0, 18))
        body.grid_columnconfigure(0, weight=3)
        body.grid_columnconfigure(1, weight=2)
        body.grid_rowconfigure(1, weight=1)

        # Network Card
        net_card = ctk.CTkFrame(body, fg_color=CARD, border_color=BORDER, border_width=1, corner_radius=14)
        net_card.grid(row=0, column=0, sticky="ew", padx=(0, 10), pady=(0, 10))
        ctk.CTkLabel(net_card, text="Network", font=ctk.CTkFont("Segoe UI", 13, "bold"), text_color=GOLD).pack(
            anchor="w", padx=16, pady=(12, 6)
        )
        net_row = ctk.CTkFrame(net_card, fg_color="transparent")
        net_row.pack(fill="x", padx=16, pady=(0, 14))
        ips = private_addresses() or [""]
        self.lan_addr_var = tk.StringVar(value=self.lan_settings.get("address") or ips[0])
        self.lan_port_var = tk.StringVar(value=str(self.lan_settings.get("port", 8765)))
        self.lan_addr_menu = ctk.CTkOptionMenu(
            net_row, values=ips, variable=self.lan_addr_var, fg_color=CARD_ALT, button_color=EMERALD, text_color=TEXT
        )
        self.lan_addr_menu.pack(side="left", fill="x", expand=True, padx=(0, 8))
        ctk.CTkEntry(
            net_row, textvariable=self.lan_port_var, width=76, fg_color=CARD_ALT, border_color=BORDER, text_color=TEXT
        ).pack(side="left", padx=(0, 8))
        ctk.CTkButton(
            net_row, text="Refresh IP", width=94, fg_color=CARD_ALT, hover_color=BORDER, text_color=TEXT,
            command=self.refresh_ip
        ).pack(side="right")

        # Shared Folders Card
        folders_card = ctk.CTkFrame(body, fg_color=CARD, border_color=BORDER, border_width=1, corner_radius=14)
        folders_card.grid(row=1, column=0, sticky="nsew", padx=(0, 10))
        ctk.CTkLabel(folders_card, text="Shared Folders", font=ctk.CTkFont("Segoe UI", 13, "bold"), text_color=GOLD).pack(
            anchor="w", padx=16, pady=(12, 6)
        )
        self.lan_folders_scroll = ctk.CTkScrollableFrame(folders_card, fg_color=TERMINAL, height=200)
        self.lan_folders_scroll.pack(fill="both", expand=True, padx=16, pady=(0, 10))
        btn_row = ctk.CTkFrame(folders_card, fg_color="transparent")
        btn_row.pack(fill="x", padx=16, pady=(0, 14))
        ctk.CTkButton(
            btn_row, text="+ Add Folder", width=116, fg_color=CARD_ALT, hover_color=BORDER, text_color=TEXT,
            command=self.add_lan_folder
        ).pack(side="left")
        self.lan_start_btn = ctk.CTkButton(
            btn_row, text="Start Sharing", width=140, fg_color=GOLD, hover_color=GOLD_HOVER,
            text_color=DARK, font=ctk.CTkFont("Segoe UI", 13, "bold"), command=self.toggle_lan
        )
        self.lan_start_btn.pack(side="right")

        # Framed QR Code Card
        qr_card = ctk.CTkFrame(body, fg_color=CARD, border_color=BORDER, border_width=1, corner_radius=14)
        qr_card.grid(row=0, column=1, rowspan=2, sticky="nsew")
        ctk.CTkLabel(qr_card, text="QR Pairing", font=ctk.CTkFont("Segoe UI", 13, "bold"), text_color=GOLD).pack(
            pady=(14, 6)
        )
        self.qr_frame = ctk.CTkFrame(qr_card, fg_color="#FFFFFF", corner_radius=10, width=216, height=216)
        self.qr_frame.pack(pady=8)
        self.qr_frame.pack_propagate(False)
        self.qr_label = tk.Label(self.qr_frame, bg="#FFFFFF", text="Start sharing\nto show QR", fg="#0B1E1A", font=("Segoe UI", 10))
        self.qr_label.pack(expand=True, fill="both", padx=8, pady=8)

        self.lan_copy_btn = ctk.CTkButton(
            qr_card, text="Copy Pairing Code", width=170, fg_color=CARD_ALT, hover_color=BORDER,
            text_color=TEXT, command=self.copy_pairing_code
        )
        self.lan_copy_btn.pack(pady=(6, 4))
        self.lan_status_lbl = ctk.CTkLabel(
            qr_card, text="Not sharing.", text_color=MUTED, font=ctk.CTkFont("Segoe UI", 11), wraplength=240
        )
        self.lan_status_lbl.pack(pady=(4, 2))
        self.lan_activity_lbl = ctk.CTkLabel(
            qr_card, text="", text_color=GOLD, font=ctk.CTkFont("Segoe UI", 11), wraplength=240
        )
        self.lan_activity_lbl.pack(pady=(0, 12))

        self._render_lan_folders()

    def _render_lan_folders(self) -> None:
        for child in self.lan_folders_scroll.winfo_children():
            child.destroy()
        if not self.lan_folders:
            ctk.CTkLabel(
                self.lan_folders_scroll, text="No shared folders yet. Click '+ Add Folder'.", text_color=MUTED
            ).pack(pady=18)
            return
        for idx, folder in enumerate(self.lan_folders):
            row = ctk.CTkFrame(self.lan_folders_scroll, fg_color=CARD, corner_radius=8)
            row.pack(fill="x", padx=4, pady=3)
            ctk.CTkLabel(row, text=folder, text_color=TEXT, font=ctk.CTkFont("Segoe UI", 11), anchor="w").pack(
                side="left", fill="x", expand=True, padx=10, pady=6
            )
            ctk.CTkButton(
                row, text="✕", width=30, height=26, fg_color="transparent", hover_color="#3B1518",
                text_color=CORAL, command=lambda i=idx: self.remove_lan_folder(i)
            ).pack(side="right", padx=6)

    def _save_lan_settings(self) -> None:
        STATE.mkdir(parents=True, exist_ok=True)
        try:
            port = int(self.lan_port_var.get() or 8765)
        except ValueError:
            port = 8765
        data = {
            "address": self.lan_addr_var.get().strip(),
            "port": port,
            "folders": self.lan_folders,
        }
        SETTINGS.write_text(json.dumps(data, indent=1), encoding="utf-8")

    def add_lan_folder(self) -> None:
        folder = filedialog.askdirectory(title="Choose a folder to share")
        if folder:
            folder = str(Path(folder))
            if folder not in self.lan_folders:
                self.lan_folders.append(folder)
                self._save_lan_settings()
                self._render_lan_folders()
                if self.lan_worker:
                    self._restart_lan()

    def remove_lan_folder(self, index: int) -> None:
        if 0 <= index < len(self.lan_folders):
            self.lan_folders.pop(index)
            self._save_lan_settings()
            self._render_lan_folders()
            if self.lan_worker:
                self._restart_lan()

    def refresh_ip(self) -> None:
        current = private_addresses()
        self.lan_addr_menu.configure(values=current or [""])
        if current and self.lan_addr_var.get().strip() not in current:
            self.lan_addr_var.set(current[0])
        if self.lan_worker:
            self._restart_lan()

    def _lan_command(self, arguments: list[str]) -> list[str]:
        if getattr(sys, "frozen", False):
            return [sys.executable, "serve"] + arguments
        return [sys.executable, str(Path(__file__).resolve()), "serve"] + arguments

    def toggle_lan(self) -> None:
        if self.lan_worker:
            self.stop_lan()
            return
        if not self.lan_folders:
            messagebox.showinfo(APP, "Add a shared folder first.")
            return
        missing = [f for f in self.lan_folders if not Path(f).is_dir()]
        if missing:
            self.lan_status_lbl.configure(text=f"Folder unavailable: {missing[0]}", text_color=CORAL)
            return
        current = private_addresses()
        if not current:
            self.lan_status_lbl.configure(text="Waiting for Wi-Fi…", text_color=AMBER)
            self.after(10_000, self.toggle_lan)
            return
        if self.lan_addr_var.get().strip() not in current:
            self.lan_addr_var.set(current[0])
        self._save_lan_settings()
        for path in (PAIRING, STATUS):
            try:
                path.unlink(missing_ok=True)
            except OSError:
                pass
        try:
            port = int(self.lan_port_var.get() or 8765)
        except ValueError:
            port = 8765
        args = [self.lan_folders[0]]
        for extra in self.lan_folders[1:]:
            args += ["--share", extra]
        args += [
            "--listen", self.lan_addr_var.get().strip(),
            "--port", str(port),
            "--pairing-file", str(PAIRING),
            "--status-file", str(STATUS),
        ]
        flags = getattr(subprocess, "CREATE_NO_WINDOW", 0) if os.name == "nt" else 0
        self.lan_worker = subprocess.Popen(
            self._lan_command(args), creationflags=flags, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL
        )
        self.lan_start_btn.configure(text="Stop Sharing", fg_color=CORAL, hover_color="#DC2626", text_color=TEXT)
        self.lan_pill.configure(text="STARTING", text_color=BLUE, fg_color="#102845")
        self.lan_status_lbl.configure(text="Starting server…", text_color=MUTED)
        self.after(700, self._wait_for_lan_codes, 0)
        self._update_tray()

    def _wait_for_lan_codes(self, attempt: int) -> None:
        if not self.lan_worker:
            return
        if PAIRING.is_file():
            try:
                data = json.loads(PAIRING.read_text(encoding="utf-8"))
                self.lan_codes = data.get("codes", {}) if isinstance(data, dict) else {}
                self.lan_pill.configure(text="SHARING", text_color=GOLD, fg_color="#2D2614")
                self.lan_status_lbl.configure(
                    text=f"Sharing {len(self.lan_folders)} folder(s) on Wi-Fi", text_color=EMERALD_BRIGHT
                )
                self._show_qr_code()
                return
            except (OSError, ValueError):
                pass
        if attempt < 20:
            self.after(600, self._wait_for_lan_codes, attempt + 1)

    def _show_qr_code(self) -> None:
        if not self.lan_codes:
            return
        first_code = next(iter(self.lan_codes.values()))
        try:
            import qrcode
            from PIL import ImageTk

            img = qrcode.make(first_code).resize((196, 196))
            self._qr_image_ref = ImageTk.PhotoImage(img)
            self.qr_label.configure(image=self._qr_image_ref, text="")
        except Exception:
            self.qr_label.configure(text="QR ready\n(Use Copy button)")

    def copy_pairing_code(self) -> None:
        if not self.lan_codes:
            messagebox.showinfo(APP, "Start sharing first to generate a pairing code.")
            return
        first_code = next(iter(self.lan_codes.values()))
        self.clipboard_clear()
        self.clipboard_append(first_code)
        self.lan_activity_lbl.configure(text="Pairing code copied to clipboard.")

    def stop_lan(self) -> None:
        if self.lan_worker:
            try:
                self.lan_worker.terminate()
            except OSError:
                pass
            self.lan_worker = None
        self.lan_codes = {}
        self.lan_start_btn.configure(text="Start Sharing", fg_color=GOLD, hover_color=GOLD_HOVER, text_color=DARK)
        self.lan_pill.configure(text="OFF", text_color=MUTED, fg_color=CARD)
        self.lan_status_lbl.configure(text="Not sharing.", text_color=MUTED)
        self.qr_label.configure(image="", text="Start sharing\nto show QR")
        self._update_tray()

    def _restart_lan(self) -> None:
        self.stop_lan()
        self.after(300, self.toggle_lan)

    # ------------------------------------------------------------------
    # Page 4: Settings & Tools
    # ------------------------------------------------------------------
    def _build_settings_page(self) -> None:
        page = ctk.CTkFrame(self.main_area, fg_color=CANVAS)
        self.pages["settings"] = page

        hdr = ctk.CTkFrame(page, fg_color="transparent")
        hdr.pack(fill="x", padx=24, pady=(20, 10))
        ctk.CTkLabel(
            hdr, text="Settings & Tools", font=ctk.CTkFont("Segoe UI", 24, "bold"), text_color=TEXT
        ).pack(side="left")

        scroll = ctk.CTkScrollableFrame(page, fg_color=CANVAS)
        scroll.pack(fill="both", expand=True, padx=20, pady=(0, 14))

        # rclone Engine Card
        rc_card = ctk.CTkFrame(scroll, fg_color=CARD, border_color=BORDER, border_width=1, corner_radius=14)
        rc_card.pack(fill="x", padx=4, pady=8)
        ctk.CTkLabel(rc_card, text="rclone Engine", font=ctk.CTkFont("Segoe UI", 14, "bold"), text_color=GOLD).pack(
            anchor="w", padx=16, pady=(14, 4)
        )
        self.rc_info_lbl = ctk.CTkLabel(
            rc_card, text="Detecting rclone…", text_color=MUTED, justify="left", anchor="w"
        )
        self.rc_info_lbl.pack(fill="x", padx=16, pady=(0, 10))
        rc_btns = ctk.CTkFrame(rc_card, fg_color="transparent")
        rc_btns.pack(fill="x", padx=16, pady=(0, 14))
        ctk.CTkButton(
            rc_btns, text="Open rclone config", width=150, fg_color=EMERALD, hover_color=EMERALD_BRIGHT,
            text_color=DARK, font=ctk.CTkFont("Segoe UI", 12, "bold"), command=self._open_rclone_config
        ).pack(side="left", padx=(0, 8))
        ctk.CTkButton(
            rc_btns, text="Refresh", width=90, fg_color=CARD_ALT, hover_color=BORDER, text_color=TEXT,
            command=self._refresh_rclone_info
        ).pack(side="left")

        # Cloud Heartbeat Card
        hb_card = ctk.CTkFrame(scroll, fg_color=CARD, border_color=BORDER, border_width=1, corner_radius=14)
        hb_card.pack(fill="x", padx=4, pady=8)
        ctk.CTkLabel(
            hb_card, text="Phone Remote Monitor (Cloud Heartbeat)",
            font=ctk.CTkFont("Segoe UI", 14, "bold"), text_color=GOLD
        ).pack(anchor="w", padx=16, pady=(14, 4))
        self.hb_enabled_var = tk.BooleanVar(value=self.engine.settings.heartbeat_enabled)
        self.hb_remote_var = tk.StringVar(value=self.engine.settings.heartbeat_remote_dir)
        ctk.CTkSwitch(
            hb_card, text="Publish live status to Google Drive for Sahl Sync Android",
            variable=self.hb_enabled_var, progress_color=GOLD, text_color=TEXT, command=self._save_hb_settings
        ).pack(anchor="w", padx=16, pady=(4, 8))
        ctk.CTkLabel(hb_card, text="Remote Status Folder (e.g. gdrive:Work_Hub)", text_color=MUTED, font=ctk.CTkFont("Segoe UI", 11)).pack(
            anchor="w", padx=16
        )
        hb_row = ctk.CTkFrame(hb_card, fg_color="transparent")
        hb_row.pack(fill="x", padx=16, pady=(2, 10))
        ctk.CTkEntry(
            hb_row, textvariable=self.hb_remote_var, placeholder_text="gdrive:Work_Hub",
            fg_color=CARD_ALT, border_color=BORDER, text_color=TEXT
        ).pack(side="left", fill="x", expand=True, padx=(0, 8))
        ctk.CTkButton(
            hb_row, text="Save", width=72, fg_color=CARD_ALT, hover_color=BORDER, text_color=TEXT,
            command=self._save_hb_settings
        ).pack(side="left", padx=(0, 8))
        ctk.CTkButton(
            hb_row, text="Publish Status Now", width=150, fg_color=GOLD, hover_color=GOLD_HOVER,
            text_color=DARK, font=ctk.CTkFont("Segoe UI", 12, "bold"), command=self._publish_hb_now
        ).pack(side="right")
        self.hb_status_lbl = ctk.CTkLabel(hb_card, text="", text_color=MUTED, font=ctk.CTkFont("Segoe UI", 11))
        self.hb_status_lbl.pack(anchor="w", padx=16, pady=(0, 12))

        # System Card
        sys_card = ctk.CTkFrame(scroll, fg_color=CARD, border_color=BORDER, border_width=1, corner_radius=14)
        sys_card.pack(fill="x", padx=4, pady=8)
        ctk.CTkLabel(sys_card, text="System", font=ctk.CTkFont("Segoe UI", 14, "bold"), text_color=GOLD).pack(
            anchor="w", padx=16, pady=(14, 4)
        )
        self.autostart_var = tk.BooleanVar(value=STARTUP.exists())
        ctk.CTkSwitch(
            sys_card, text="Start Sahl Sync with Windows (minimized to tray)",
            variable=self.autostart_var, progress_color=EMERALD, text_color=TEXT, command=self._set_autostart
        ).pack(anchor="w", padx=16, pady=(4, 10))
        ctk.CTkButton(
            sys_card, text="Open App Data & Logs Folder", width=220, fg_color=CARD_ALT, hover_color=BORDER,
            text_color=TEXT, command=self._open_data_folder
        ).pack(anchor="w", padx=16, pady=(0, 14))

        self._refresh_rclone_info()

    def _refresh_rclone_info(self) -> None:
        exe = ce.find_rclone(self.engine.settings.rclone_path)
        if not exe:
            self.rc_info_lbl.configure(
                text="rclone not found on this PC.\nInstall rclone (e.g. winget install Rclone.Rclone) and click Refresh.",
                text_color=CORAL,
            )
            return
        ver = ce.get_rclone_version(exe) or "Unknown version"
        remotes = ce.list_rclone_remotes(exe)
        rem_text = ", ".join(remotes) if remotes else "None configured yet"
        self.rc_info_lbl.configure(
            text=f"Path: {exe}\nVersion: {ver}\nRemotes: {rem_text}", text_color=TEXT
        )

    def _open_rclone_config(self) -> None:
        exe = ce.find_rclone(self.engine.settings.rclone_path)
        if not exe:
            messagebox.showwarning(APP, "rclone is not installed or not found.")
            return
        if os.name == "nt":
            subprocess.Popen(["cmd.exe", "/k", exe, "config"])

    def _save_hb_settings(self) -> None:
        s = self.engine.settings
        s.heartbeat_enabled = bool(self.hb_enabled_var.get())
        s.heartbeat_remote_dir = self.hb_remote_var.get().strip()
        self.engine.update_settings(s)
        self.hb_status_lbl.configure(text="Heartbeat settings saved.", text_color=EMERALD_BRIGHT)

    def _publish_hb_now(self) -> None:
        self._save_hb_settings()
        self.hb_status_lbl.configure(text="Publishing status…", text_color=BLUE)

        def worker():
            ok, msg = self.engine.publish_heartbeat()
            self.after(0, lambda: self.hb_status_lbl.configure(text=msg, text_color=EMERALD_BRIGHT if ok else CORAL))

        threading.Thread(target=worker, daemon=True).start()

    def _set_autostart(self) -> None:
        if self.autostart_var.get():
            STARTUP.parent.mkdir(parents=True, exist_ok=True)
            if getattr(sys, "frozen", False):
                cmd = f'start "" "{sys.executable}" --minimized'
            else:
                cmd = f'start "" "{sys.executable}" "{Path(__file__).resolve()}" --minimized'
            STARTUP.write_text(f"@echo off\n{cmd}\n", encoding="utf-8")
        else:
            STARTUP.unlink(missing_ok=True)

    def _open_data_folder(self) -> None:
        STATE.mkdir(parents=True, exist_ok=True)
        if os.name == "nt":
            os.startfile(str(STATE))  # type: ignore[attr-defined]

    # ------------------------------------------------------------------
    # Refresh & System Tray
    # ------------------------------------------------------------------
    def toggle_cloud_pause(self) -> None:
        self.engine.set_paused(not self.engine.paused)
        self.refresh_all_views()

    def _schedule_ui_refresh(self) -> None:
        if self._refresh_pending:
            return
        self._refresh_pending = True
        self.after(500, self._run_ui_refresh)

    def _run_ui_refresh(self) -> None:
        self._refresh_pending = False
        self.refresh_all_views()

    def refresh_all_views(self) -> None:
        summary = self.engine.overall_summary()
        state = summary["state"]
        fg, _bg, _lbl = STATE_COLORS.get(state, STATE_COLORS["idle"])
        if state == "syncing":
            txt = f"{summary['percent']:.0f}% syncing"
        elif state == "paused":
            txt = "Paused"
        elif state == "error":
            txt = "Attention"
        elif self.lan_worker:
            txt = "Wi-Fi sharing"
        else:
            txt = "All idle"
        sb_key = (fg, txt)
        if sb_key != self._last_sb_key:
            self._last_sb_key = sb_key
            self.sb_dot.configure(text_color=fg)
            self.sb_status.configure(text=txt)

        if self._active_page == "dashboard":
            self._render_dashboard()
        elif self._active_page == "cloud":
            self._render_cloud_page()
        elif self._active_page == "automations":
            self._render_automations_page()
        self._update_tray()

    def _periodic_tick(self) -> None:
        if self.lan_worker and STATUS.is_file():
            try:
                data = json.loads(STATUS.read_text(encoding="utf-8"))
                msg = f"Live ({data.get('time', '')}): {data.get('message', '')}"
                if msg != self._last_lan_activity:
                    self._last_lan_activity = msg
                    self.lan_activity_lbl.configure(text=msg)
            except (OSError, ValueError):
                pass
        if self._active_page == "dashboard":
            self._render_dashboard()
        self.after(2500, self._periodic_tick)

    def _tray_image(self):
        from PIL import Image, ImageDraw

        summary = self.engine.overall_summary()
        if summary["state"] == "error":
            color = CORAL
        elif summary["state"] == "syncing":
            color = BLUE
        elif self.lan_worker:
            color = GOLD
        else:
            color = EMERALD_BRIGHT

        img = Image.new("RGBA", (64, 64), (0, 0, 0, 0))
        draw = ImageDraw.Draw(img)
        draw.ellipse((2, 2, 62, 62), fill=color)
        draw.ellipse((14, 14, 50, 50), fill=CANVAS)
        draw.arc((20, 18, 44, 34), 180, 360, fill=color, width=5)
        draw.arc((20, 30, 44, 46), 0, 180, fill=color, width=5)
        return img

    def _start_tray(self) -> None:
        try:
            import pystray
        except ImportError:
            return

        def later(fn):
            return lambda *_args: self.after(0, fn)

        menu = pystray.Menu(
            pystray.MenuItem("Open Sahl Sync", later(self.show), default=True),
            pystray.MenuItem("Sync All Now", later(self.engine.trigger_sync_all)),
            pystray.MenuItem(
                "Stop Drive Sync (Safe Eject)",
                later(self._stop_drives_safe_eject),
            ),
            pystray.MenuItem(
                lambda _i: "Resume Cloud Sync" if self.engine.paused else "Pause Cloud Sync",
                later(self.toggle_cloud_pause),
            ),
            pystray.MenuItem(
                lambda _i: "Stop Wi-Fi Sharing" if self.lan_worker else "Start Wi-Fi Sharing",
                later(self.toggle_lan),
            ),
            pystray.Menu.SEPARATOR,
            pystray.MenuItem("Quit", later(self.close)),
        )
        self.tray = pystray.Icon("SahlSync", self._tray_image(), f"{APP} v{VERSION}", menu)
        self.tray.run_detached()

    def _update_tray(self) -> None:
        if not self.tray:
            return
        summary = self.engine.overall_summary()
        tray_key = (
            summary["state"],
            int(round(summary["percent"])),
            summary["speed_text"],
            bool(self.lan_worker),
        )
        if tray_key == self._last_tray_key:
            return
        self._last_tray_key = tray_key
        tip = f"{APP}: {summary['percent']:.0f}%"
        if summary["speed_text"]:
            tip += f" • {summary['speed_text']}"
        try:
            self.tray.icon = self._tray_image()
            self.tray.title = tip
            self.tray.update_menu()
        except Exception:
            pass

    def show(self) -> None:
        self.deiconify()
        self.lift()
        self.focus_force()

    def hide(self) -> None:
        if self.tray:
            self.withdraw()
            if not self._told_tray:
                self._told_tray = True
                try:
                    self.tray.notify("Sahl Sync keeps running in the tray. Right-click to quit.", APP)
                except Exception:
                    pass
        else:
            self.close()

    def close(self) -> None:
        self.engine.stop()
        self.automations.stop()
        self.stop_lan()
        if self.tray:
            try:
                self.tray.stop()
            except Exception:
                pass
        self.destroy()


def main() -> None:
    if len(sys.argv) > 1 and sys.argv[1] == "serve":
        serve(sys.argv[2:])
        return
    if os.name == "nt":
        try:
            ctypes.windll.shell32.SetCurrentProcessExplicitAppUserModelID("SahlApps.SahlSync.PC.2")
        except Exception:
            pass
    app = SahlSyncApp(minimized="--minimized" in sys.argv[1:])
    app.mainloop()


if __name__ == "__main__":
    main()
