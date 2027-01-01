"""Generic Automations Engine for Sahl Sync for PC (v2.1.0).

Supports running and scheduling arbitrary scripts (.ps1, .bat, .cmd, .vbs, .py, .exe)
with live stdout/stderr streaming, persistent per-job logs, cancellation with process-tree
cleanup, and atomic JSON configuration in %LOCALAPPDATA%\\SahlSync\\automations.json.
"""
from __future__ import annotations

from collections import deque
from dataclasses import asdict, dataclass, field
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import sys
import threading
import time
from typing import Callable, Optional
import uuid

STATE_DIR = Path(os.environ.get("LOCALAPPDATA", Path.home())) / "SahlSync"
AUTOMATIONS_FILE = STATE_DIR / "automations.json"
LOGS_DIR = STATE_DIR / "logs"

VALID_SCHEDULES = ("manual", "startup", "interval", "startup_and_interval")


def utc_now_iso() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z")


def _no_window_flags() -> int:
    return getattr(subprocess, "CREATE_NO_WINDOW", 0) if os.name == "nt" else 0


def _safe_id(job_id: str) -> str:
    return re.sub(r"[^A-Za-z0-9_-]+", "_", job_id or "default")


@dataclass
class AutomationJob:
    id: str = field(default_factory=lambda: uuid.uuid4().hex[:12])
    name: str = "New Automation"
    enabled: bool = True
    script_path: str = ""
    arguments: str = ""
    working_dir: str = ""
    schedule: str = "manual"  # "manual" | "startup" | "interval" | "startup_and_interval"
    interval_minutes: int = 60
    hidden: bool = True

    # Runtime fields
    last_run_at: str = ""
    last_status: str = "idle"  # "idle" | "running" | "ok" | "stopped" | "error"
    last_exit_code: Optional[int] = None
    last_error: str = ""
    last_duration_sec: float = 0.0

    def normalized(self) -> "AutomationJob":
        self.id = str(self.id or uuid.uuid4().hex[:12]).strip() or uuid.uuid4().hex[:12]
        self.name = str(self.name or "New Automation").strip() or "New Automation"
        self.enabled = bool(self.enabled)
        self.script_path = str(self.script_path or "").strip()
        self.arguments = str(self.arguments or "").strip()
        self.working_dir = str(self.working_dir or "").strip()
        if self.schedule not in VALID_SCHEDULES:
            self.schedule = "manual"
        try:
            self.interval_minutes = max(1, int(self.interval_minutes or 60))
        except (TypeError, ValueError):
            self.interval_minutes = 60
        self.hidden = bool(self.hidden)
        if self.last_status not in ("idle", "running", "ok", "stopped", "error"):
            self.last_status = "idle"
        try:
            self.last_duration_sec = max(0.0, float(self.last_duration_sec or 0.0))
        except (TypeError, ValueError):
            self.last_duration_sec = 0.0
        return self

    def to_dict(self) -> dict:
        return asdict(self)

    @classmethod
    def from_dict(cls, data: dict) -> "AutomationJob":
        known = {f.name for f in cls.__dataclass_fields__.values()}  # type: ignore[attr-defined]
        filtered = {k: v for k, v in data.items() if k in known}
        return cls(**filtered).normalized()


def load_automations(path: Path = AUTOMATIONS_FILE) -> list[AutomationJob]:
    try:
        raw = json.loads(path.read_text(encoding="utf-8"))
        items = raw.get("automations", []) if isinstance(raw, dict) else raw
        if not isinstance(items, list):
            return []
        return [AutomationJob.from_dict(item) for item in items if isinstance(item, dict)]
    except (OSError, ValueError):
        return []


def save_automations(jobs: list[AutomationJob], path: Path = AUTOMATIONS_FILE) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    payload = {"schema_version": 1, "automations": [j.normalized().to_dict() for j in jobs]}
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(payload, indent=2), encoding="utf-8")
    tmp.replace(path)


def _parse_arguments(raw_args: str) -> list[str]:
    if not raw_args or not raw_args.strip():
        return []
    tokens = shlex.split(raw_args, posix=False)
    cleaned: list[str] = []
    for tok in tokens:
        if len(tok) >= 2 and ((tok[0] == '"' and tok[-1] == '"') or (tok[0] == "'" and tok[-1] == "'")):
            cleaned.append(tok[1:-1])
        else:
            cleaned.append(tok)
    return cleaned


def build_automation_command(job: AutomationJob) -> list[str]:
    args = _parse_arguments(job.arguments)
    script = job.script_path
    ext = Path(script).suffix.lower()
    if ext == ".ps1":
        return ["powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", script] + args
    if ext in (".bat", ".cmd"):
        return ["cmd.exe", "/c", script] + args
    if ext == ".vbs":
        return ["cscript.exe", "//Nologo", script] + args
    if ext == ".py":
        py_exe = sys.executable if not getattr(sys, "frozen", False) else "python"
        return [py_exe, script] + args
    return [script] + args


class AutomationRunner:
    """Manages generic script automation jobs, live logs, scheduling, and cancellation."""

    def __init__(
        self,
        on_update: Optional[Callable[[], None]] = None,
        automations_file: Path = AUTOMATIONS_FILE,
        startup_delay_seconds: float = 15.0,
        logs_dir: Path = LOGS_DIR,
    ):
        self.on_update = on_update
        self.automations_file = automations_file
        self.startup_delay_seconds = max(0.0, float(startup_delay_seconds))
        self.logs_dir = logs_dir

        self._lock = threading.RLock()
        self._job_locks: dict[str, threading.Lock] = {}
        self._active_procs: dict[str, subprocess.Popen] = {}
        self._cancel_events: dict[str, threading.Event] = {}
        self._logs: dict[str, deque[str]] = {}
        self._last_started: dict[str, float] = {}
        self._startup_done: set[str] = set()
        self._stop_event = threading.Event()
        self._scheduler_thread: Optional[threading.Thread] = None
        self._scheduler_started_at = 0.0

        self.jobs: list[AutomationJob] = load_automations(self.automations_file)

    def _notify(self) -> None:
        if self.on_update:
            try:
                self.on_update()
            except Exception:
                pass

    def _get_lock(self, job_id: str) -> threading.Lock:
        with self._lock:
            if job_id not in self._job_locks:
                self._job_locks[job_id] = threading.Lock()
            return self._job_locks[job_id]

    # ------------------------------------------------------------------
    # CRUD
    # ------------------------------------------------------------------
    def list_jobs(self) -> list[AutomationJob]:
        with self._lock:
            return [AutomationJob.from_dict(j.to_dict()) for j in self.jobs]

    def get_job(self, job_id: str) -> Optional[AutomationJob]:
        with self._lock:
            for j in self.jobs:
                if j.id == job_id:
                    return j
        return None

    def upsert_job(self, job: AutomationJob) -> None:
        job.normalized()
        with self._lock:
            for idx, existing in enumerate(self.jobs):
                if existing.id == job.id:
                    self.jobs[idx] = job
                    break
            else:
                self.jobs.append(job)
            save_automations(self.jobs, self.automations_file)
        self._notify()

    def delete_job(self, job_id: str) -> None:
        self.stop_job(job_id)
        with self._lock:
            self.jobs = [j for j in self.jobs if j.id != job_id]
            self._logs.pop(job_id, None)
            self._startup_done.discard(job_id)
            self._last_started.pop(job_id, None)
            save_automations(self.jobs, self.automations_file)
        self._notify()

    def set_enabled(self, job_id: str, enabled: bool) -> bool:
        with self._lock:
            for j in self.jobs:
                if j.id == job_id:
                    j.enabled = bool(enabled)
                    save_automations(self.jobs, self.automations_file)
                    self._notify()
                    return True
        return False

    def summary(self) -> dict:
        with self._lock:
            running_count = sum(1 for j in self.jobs if j.last_status == "running")
            error_count = sum(1 for j in self.jobs if j.last_status == "error")
            enabled_count = sum(1 for j in self.jobs if j.enabled)
            return {
                "running_count": running_count,
                "error_count": error_count,
                "enabled_count": enabled_count,
                "total_count": len(self.jobs),
            }

    # ------------------------------------------------------------------
    # Logs
    # ------------------------------------------------------------------
    def log_file_for(self, job_id: str) -> Path:
        self.logs_dir.mkdir(parents=True, exist_ok=True)
        return self.logs_dir / f"automation_{_safe_id(job_id)}.log"

    def append_log(self, job_id: str, line: str) -> None:
        stamp = datetime.now().strftime("%H:%M:%S")
        entry = f"[{stamp}] {line.rstrip()}"
        with self._lock:
            buf = self._logs.setdefault(job_id, deque(maxlen=250))
            buf.append(entry)
        try:
            with self.log_file_for(job_id).open("a", encoding="utf-8") as fh:
                fh.write(entry + "\n")
        except OSError:
            pass

    def get_logs(self, job_id: str) -> list[str]:
        with self._lock:
            return list(self._logs.get(job_id, ()))

    def clear_logs(self, job_id: str) -> None:
        with self._lock:
            if job_id in self._logs:
                self._logs[job_id].clear()

    # ------------------------------------------------------------------
    # Execution & cancellation
    # ------------------------------------------------------------------
    def trigger_run(self, job_id: str) -> bool:
        job = self.get_job(job_id)
        if not job:
            return False
        lock = self._get_lock(job_id)
        if lock.locked():
            return False
        t = threading.Thread(target=self._run_job, args=(job_id,), daemon=True)
        t.start()
        return True

    def trigger_all_enabled(self) -> None:
        for j in self.list_jobs():
            if j.enabled:
                self.trigger_run(j.id)

    def _terminate_proc(self, proc: subprocess.Popen) -> None:
        try:
            proc.terminate()
        except OSError:
            return
        try:
            proc.wait(timeout=2.0)
            return
        except subprocess.TimeoutExpired:
            pass
        if os.name == "nt":
            try:
                subprocess.run(
                    ["taskkill", "/F", "/T", "/PID", str(proc.pid)],
                    capture_output=True,
                    timeout=5,
                    creationflags=_no_window_flags(),
                )
            except (OSError, subprocess.SubprocessError):
                pass
        try:
            if proc.poll() is None:
                proc.kill()
        except OSError:
            pass

    def stop_job(self, job_id: str) -> None:
        with self._lock:
            ev = self._cancel_events.get(job_id)
            if ev:
                ev.set()
            proc = self._active_procs.get(job_id)
        if proc is not None:
            self._terminate_proc(proc)

    def _run_job(self, job_id: str) -> None:
        lock = self._get_lock(job_id)
        if not lock.acquire(blocking=False):
            return
        cancel_ev = threading.Event()
        start_mono = time.monotonic()
        with self._lock:
            self._cancel_events[job_id] = cancel_ev
            self._last_started[job_id] = time.time()

        job = self.get_job(job_id)
        if not job:
            lock.release()
            return

        proc: Optional[subprocess.Popen] = None
        try:
            if not job.script_path or not Path(job.script_path).is_file():
                raise RuntimeError(f"Script not found: {job.script_path or '(not set)'}")

            cmd = build_automation_command(job)
            cwd: Optional[str] = None
            if job.working_dir and Path(job.working_dir).is_dir():
                cwd = job.working_dir
            else:
                parent = Path(job.script_path).parent
                if parent.is_dir():
                    cwd = str(parent)

            with self._lock:
                job.last_status = "running"
                job.last_error = ""
                job.last_exit_code = None
                job.last_run_at = utc_now_iso()
                save_automations(self.jobs, self.automations_file)
            self.append_log(job.id, f"Starting: {' '.join(cmd)}")
            self._notify()

            flags = _no_window_flags() if job.hidden else 0
            proc = subprocess.Popen(
                cmd,
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
                text=True,
                encoding="utf-8",
                errors="replace",
                cwd=cwd,
                creationflags=flags,
            )
            with self._lock:
                self._active_procs[job.id] = proc

            assert proc.stdout is not None
            for raw_line in proc.stdout:
                line = raw_line.rstrip("\r\n")
                if line:
                    self.append_log(job.id, line)
                    self._notify()
                if cancel_ev.is_set():
                    break

            if cancel_ev.is_set():
                self._terminate_proc(proc)
                exit_code = proc.poll()
                duration = round(time.monotonic() - start_mono, 2)
                with self._lock:
                    job.last_status = "stopped"
                    job.last_exit_code = exit_code
                    job.last_duration_sec = duration
                    job.last_error = ""
                    save_automations(self.jobs, self.automations_file)
                self.append_log(job.id, f"Stopped by user after {duration:.2f}s")
                self._notify()
                return

            exit_code = proc.wait()
            duration = round(time.monotonic() - start_mono, 2)
            with self._lock:
                job.last_exit_code = exit_code
                job.last_duration_sec = duration
                if exit_code == 0:
                    job.last_status = "ok"
                    job.last_error = ""
                else:
                    job.last_status = "error"
                    job.last_error = f"Exited with code {exit_code}"
                save_automations(self.jobs, self.automations_file)
            self.append_log(job.id, f"Finished with exit code {exit_code} in {duration:.2f}s")
            self._notify()

        except Exception as exc:
            duration = round(time.monotonic() - start_mono, 2)
            with self._lock:
                job.last_status = "error"
                job.last_error = str(exc)
                job.last_duration_sec = duration
                save_automations(self.jobs, self.automations_file)
            self.append_log(job.id, f"ERROR: {exc}")
            self._notify()
        finally:
            with self._lock:
                self._active_procs.pop(job_id, None)
                self._cancel_events.pop(job_id, None)
            lock.release()

    # ------------------------------------------------------------------
    # Scheduler
    # ------------------------------------------------------------------
    def start_scheduler(self) -> None:
        if self._scheduler_thread and self._scheduler_thread.is_alive():
            return
        self._stop_event.clear()
        self._scheduler_started_at = time.time()
        self._scheduler_thread = threading.Thread(target=self._scheduler_loop, daemon=True)
        self._scheduler_thread.start()

    def stop(self) -> None:
        self._stop_event.set()
        with self._lock:
            job_ids = list(self._active_procs.keys())
            for ev in self._cancel_events.values():
                ev.set()
        for jid in job_ids:
            self.stop_job(jid)

    def _scheduler_loop(self) -> None:
        while not self._stop_event.is_set():
            now = time.time()
            elapsed = now - self._scheduler_started_at
            for j in self.list_jobs():
                if not j.enabled:
                    continue
                is_startup = j.schedule in ("startup", "startup_and_interval")
                is_interval = j.schedule in ("interval", "startup_and_interval")
                if is_startup and j.id not in self._startup_done and elapsed >= self.startup_delay_seconds:
                    with self._lock:
                        self._startup_done.add(j.id)
                    self.trigger_run(j.id)
                    continue
                if is_interval:
                    last = self._last_started.get(j.id, 0.0)
                    due_s = max(1, j.interval_minutes) * 60
                    if last > 0.0 and (now - last) >= due_s:
                        self.trigger_run(j.id)
                    elif last == 0.0 and not is_startup and elapsed >= self.startup_delay_seconds:
                        self.trigger_run(j.id)
            self._stop_event.wait(5.0)
