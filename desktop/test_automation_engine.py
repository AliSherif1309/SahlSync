"""Unit tests for desktop/automation_engine.py."""
from pathlib import Path
import sys
import tempfile
import time
import unittest

import automation_engine as ae


class TestAutomationPersistenceAndModels(unittest.TestCase):
    def test_json_roundtrip_and_schedule_normalization(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "automations.json"
            j1 = ae.AutomationJob(
                id="job-1",
                name="Organize Desktop",
                enabled=True,
                script_path=r"C:\Scripts\Organize.ps1",
                arguments='-GraceMinutes 10 "C:\\My Folder"',
                working_dir=r"C:\Scripts",
                schedule="startup_and_interval",
                interval_minutes=360,
                hidden=True,
            )
            j2 = ae.AutomationJob(
                id="job-2",
                name="Invalid Schedule",
                enabled=False,
                script_path=r"C:\Scripts\Run.bat",
                schedule="bogus_schedule",
                interval_minutes=0,
            )
            ae.save_automations([j1, j2], path)
            loaded = ae.load_automations(path)
            self.assertEqual(len(loaded), 2)
            self.assertEqual(loaded[0].id, "job-1")
            self.assertEqual(loaded[0].name, "Organize Desktop")
            self.assertEqual(loaded[0].schedule, "startup_and_interval")
            self.assertEqual(loaded[0].interval_minutes, 360)
            self.assertTrue(loaded[0].hidden)
            self.assertEqual(loaded[1].schedule, "manual")
            self.assertEqual(loaded[1].interval_minutes, 60)
            self.assertFalse(loaded[1].enabled)

    def test_set_enabled_toggle(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "automations.json"
            runner = ae.AutomationRunner(automations_file=path, logs_dir=Path(tmp) / "logs")
            job = ae.AutomationJob(id="toggle-1", name="Toggle", enabled=True, script_path="a.bat")
            runner.upsert_job(job)
            self.assertEqual(runner.summary()["enabled_count"], 1)
            self.assertTrue(runner.set_enabled("toggle-1", False))
            self.assertFalse(runner.get_job("toggle-1").enabled)
            self.assertEqual(runner.summary()["enabled_count"], 0)
            self.assertTrue(runner.set_enabled("toggle-1", True))
            self.assertEqual(runner.summary()["enabled_count"], 1)


class TestCommandBuilder(unittest.TestCase):
    def test_ps1_bat_cmd_vbs_exe_commands(self):
        ps_cmd = ae.build_automation_command(
            ae.AutomationJob(script_path=r"C:\s\test.ps1", arguments='-GraceMinutes 10 "My Dir"')
        )
        self.assertEqual(
            ps_cmd,
            ["powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", r"C:\s\test.ps1", "-GraceMinutes", "10", "My Dir"],
        )

        bat_cmd = ae.build_automation_command(ae.AutomationJob(script_path=r"C:\s\run.bat", arguments="/Q 'arg two'"))
        self.assertEqual(bat_cmd, ["cmd.exe", "/c", r"C:\s\run.bat", "/Q", "arg two"])

        cmd_cmd = ae.build_automation_command(ae.AutomationJob(script_path=r"C:\s\run.cmd", arguments="foo"))
        self.assertEqual(cmd_cmd, ["cmd.exe", "/c", r"C:\s\run.cmd", "foo"])

        vbs_cmd = ae.build_automation_command(ae.AutomationJob(script_path=r"C:\s\run.vbs", arguments="x"))
        self.assertEqual(vbs_cmd, ["cscript.exe", "//Nologo", r"C:\s\run.vbs", "x"])

        exe_cmd = ae.build_automation_command(ae.AutomationJob(script_path=r"C:\s\tool.exe", arguments="--flag val"))
        self.assertEqual(exe_cmd, [r"C:\s\tool.exe", "--flag", "val"])

        py_cmd = ae.build_automation_command(ae.AutomationJob(script_path=r"C:\s\script.py", arguments="--ok"))
        self.assertEqual(py_cmd[0], sys.executable)
        self.assertEqual(py_cmd[1:], [r"C:\s\script.py", "--ok"])


class TestExecutionAndCancellation(unittest.TestCase):
    def _wait_until_done(self, runner: ae.AutomationRunner, job_id: str, timeout: float = 10.0):
        deadline = time.time() + timeout
        while time.time() < deadline:
            job = runner.get_job(job_id)
            if job and job.last_status in ("ok", "error", "stopped"):
                return job
            time.sleep(0.05)
        self.fail(f"Job {job_id} did not finish within {timeout}s")

    def test_execute_ok_and_capture_logs(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            script = tmp_path / "ok.py"
            script.write_text('print("hello from automation")\n', encoding="utf-8")
            runner = ae.AutomationRunner(automations_file=tmp_path / "auto.json", logs_dir=tmp_path / "logs")
            runner.upsert_job(ae.AutomationJob(id="ok-job", name="OK Job", script_path=str(script)))
            self.assertTrue(runner.trigger_run("ok-job"))
            job = self._wait_until_done(runner, "ok-job")
            self.assertEqual(job.last_status, "ok")
            self.assertEqual(job.last_exit_code, 0)
            self.assertEqual(job.last_error, "")
            logs = "\n".join(runner.get_logs("ok-job"))
            self.assertIn("hello from automation", logs)
            self.assertTrue(runner.log_file_for("ok-job").is_file())

    def test_execute_error_exit_code(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            script = tmp_path / "fail.py"
            script.write_text('import sys; print("boom", file=sys.stderr); sys.exit(3)\n', encoding="utf-8")
            runner = ae.AutomationRunner(automations_file=tmp_path / "auto.json", logs_dir=tmp_path / "logs")
            runner.upsert_job(ae.AutomationJob(id="err-job", name="Err Job", script_path=str(script)))
            self.assertTrue(runner.trigger_run("err-job"))
            job = self._wait_until_done(runner, "err-job")
            self.assertEqual(job.last_status, "error")
            self.assertEqual(job.last_exit_code, 3)
            self.assertIn("boom", "\n".join(runner.get_logs("err-job")))

    def test_stop_job_cancels_long_running_script(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            script = tmp_path / "sleep.py"
            script.write_text('import time; print("started", flush=True); time.sleep(30)\n', encoding="utf-8")
            runner = ae.AutomationRunner(automations_file=tmp_path / "auto.json", logs_dir=tmp_path / "logs")
            runner.upsert_job(ae.AutomationJob(id="long-job", name="Long Job", script_path=str(script)))
            self.assertTrue(runner.trigger_run("long-job"))

            # Wait until running
            deadline = time.time() + 5.0
            while time.time() < deadline:
                if "started" in "\n".join(runner.get_logs("long-job")):
                    break
                time.sleep(0.05)

            runner.stop_job("long-job")
            job = self._wait_until_done(runner, "long-job", timeout=8.0)
            self.assertEqual(job.last_status, "stopped")


if __name__ == "__main__":
    unittest.main()
