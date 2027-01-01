"""Unit tests for desktop/cloud_engine.py (no real rclone or cloud creds required)."""
import json
from pathlib import Path
import tempfile
import unittest

import cloud_engine as ce


class TestStatsParsing(unittest.TestCase):
    def test_parse_gib_line_with_speed_eta_and_xfr(self):
        line = "2026/05/01 12:00:00 NOTICE: 4.50 GiB / 10.00 GiB, 45%, 13.6 MiB/s, ETA 6m54s (xfr#453/5750)"
        parsed = ce.parse_rclone_stats_line(line)
        self.assertIsNotNone(parsed)
        self.assertEqual(parsed["percent"], 45)
        self.assertAlmostEqual(parsed["done_gb"], 4.5, places=2)
        self.assertAlmostEqual(parsed["total_gb"], 10.0, places=2)
        self.assertEqual(parsed["speed_text"], "13.6 MiB/s")
        self.assertEqual(parsed["eta_text"], "6m54s")
        self.assertEqual(parsed["files_done"], 453)
        self.assertEqual(parsed["files_total"], 5750)

    def test_parse_all_units(self):
        cases = [
            ("512 B / 1024 B, 50%, 0 B/s, ETA -", 50, "0 B/s"),
            ("250 KiB / 500 KiB, 50%, 100 KiB/s, ETA 2s", 50, "100 KiB/s"),
            ("120 MiB / 240 MiB, 50%, 20 MiB/s, ETA 6s", 50, "20 MiB/s"),
            ("1.0 TiB / 2.0 TiB, 50%, 500 MiB/s, ETA 35m", 50, "500 MiB/s"),
        ]
        for line, expected_pct, expected_speed in cases:
            parsed = ce.parse_rclone_stats_line(line)
            self.assertIsNotNone(parsed, msg=line)
            self.assertEqual(parsed["percent"], expected_pct)
            self.assertEqual(parsed["speed_text"], expected_speed)

    def test_parse_invalid_line_returns_none(self):
        self.assertIsNone(ce.parse_rclone_stats_line("Copied (new): notes/todo.md"))
        self.assertIsNone(ce.parse_rclone_stats_line(""))


class TestOverallProgress(unittest.TestCase):
    def test_seeding_ratio_and_clamping(self):
        self.assertEqual(ce.compute_overall_progress("SEEDING", uploaded_gb=5, total_gb=10), 50.0)
        self.assertEqual(ce.compute_overall_progress("SEEDING", uploaded_gb=20, total_gb=10), 99.0)
        self.assertEqual(ce.compute_overall_progress("SEEDING", batch_percent=42, uploaded_gb=0, total_gb=0), 42.0)

    def test_init_and_active_bisync(self):
        self.assertEqual(ce.compute_overall_progress("INIT_BISYNC", batch_percent=0), 50.0)
        self.assertEqual(ce.compute_overall_progress("INIT_BISYNC", batch_percent=100), 99.0)
        self.assertEqual(ce.compute_overall_progress("BISYNC_ACTIVE", batch_percent=88), 88.0)
        self.assertEqual(ce.compute_overall_progress("BISYNC_ACTIVE", batch_percent=140), 100.0)
        self.assertEqual(ce.compute_overall_progress("ONE_WAY", batch_percent=-10), 0.0)
        self.assertEqual(ce.compute_overall_progress("PULL", batch_percent=63.5), 63.5)


class TestFiltersAndProfiles(unittest.TestCase):
    def test_filter_presets(self):
        std = ce.build_filter_rules(ce.CloudProfile(filter_preset="standard"))
        self.assertIn("- ~$*", std)
        self.assertIn("- Thumbs.db", std)

        obs = ce.build_filter_rules(ce.CloudProfile(filter_preset="obsidian"))
        self.assertIn("- .obsidian/workspace*.json", obs)

        custom = ce.build_filter_rules(
            ce.CloudProfile(filter_preset="custom", custom_filters=["- *.bak", "# comment", "+ keep.bak"])
        )
        self.assertIn("- *.bak", custom)
        self.assertIn("+ keep.bak", custom)
        self.assertNotIn("# comment", custom)

    def test_profile_roundtrip_json(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "profiles.json"
            p1 = ce.CloudProfile(
                name="Work Docs",
                local_path=r"C:\Example\Work",
                remote_path="gdrive:Hub/Work",
                mode="two_way",
                online_only_dehydrate=True,
                batch_size_gb=15,
                min_free_gb=30,
                interval_minutes=20,
                filter_preset="standard",
            )
            p2 = ce.CloudProfile(
                name="Notes",
                local_path=r"C:\Example\Notes",
                remote_path="gdrive:Hub/Notes",
                mode="one_way",
                filter_preset="obsidian",
            )
            ce.save_profiles([p1, p2], path)
            loaded = ce.load_profiles(path)
            self.assertEqual(len(loaded), 2)
            self.assertEqual(loaded[0].name, "Work Docs")
            self.assertTrue(loaded[0].online_only_dehydrate)
            self.assertEqual(loaded[0].batch_size_gb, 15)
            self.assertEqual(loaded[1].stage, "ONE_WAY")
            self.assertEqual(loaded[1].filter_preset, "obsidian")


class TestCommandBuilders(unittest.TestCase):
    def setUp(self):
        self.profile = ce.CloudProfile(
            name="Test",
            local_path=r"C:\Data\Folder",
            remote_path="gdrive:Work_Hub/Folder",
            archive_remote_path="gdrive:Work_Hub/_Archive",
            batch_size_gb=12,
            max_delete_percent=8,
        )
        self.filter_file = Path("filters.txt")

    def test_seeding_command_flags(self):
        cmd = ce.build_seeding_command("rclone.exe", self.profile, self.filter_file)
        self.assertIn("--no-update-dir-modtime", cmd)
        self.assertIn("--retries", cmd)
        self.assertIn("1", cmd)
        self.assertIn("--max-transfer=12G", cmd)
        self.assertIn("--drive-skip-gdocs", cmd)
        self.assertIn("--cutoff-mode=soft", cmd)
        self.assertIn("--filter-from", cmd)

    def test_init_bisync_command_flags(self):
        cmd = ce.build_bisync_command(
            "rclone.exe", self.profile, self.filter_file, resync=True, stamp="20260501-120000"
        )
        self.assertIn("--resync", cmd)
        self.assertIn("--resync-mode", cmd)
        self.assertIn("newer", cmd)
        self.assertIn("--check-access", cmd)
        self.assertIn("--filters-file", cmd)
        self.assertIn("--max-delete", cmd)
        self.assertIn("8", cmd)
        self.assertIn("--backup-dir1", cmd)
        self.assertIn("--backup-dir2", cmd)
        b1 = cmd[cmd.index("--backup-dir1") + 1]
        b2 = cmd[cmd.index("--backup-dir2") + 1]
        self.assertFalse(b1.startswith("gdrive:"), f"--backup-dir1 must be local, got {b1}")
        self.assertIn("20260501-120000", b1)
        self.assertEqual(b2, "gdrive:Work_Hub/_Archive/20260501-120000")

    def test_bisync_skips_backup_dir2_on_mismatched_remote(self):
        mismatched = ce.CloudProfile(
            name="Mismatch",
            local_path=r"D:\Data\Folder",
            remote_path="gdrive:Work_Hub/Folder",
            archive_remote_path="onedrive:Work_Hub/_Archive",
        )
        cmd = ce.build_bisync_command(
            "rclone.exe", mismatched, self.filter_file, resync=False, stamp="20260501-120000"
        )
        self.assertIn("--backup-dir1", cmd)
        b1 = cmd[cmd.index("--backup-dir1") + 1]
        self.assertFalse(b1.startswith("gdrive:"))
        self.assertFalse(b1.startswith("onedrive:"))
        self.assertNotIn("--backup-dir2", cmd)

    def test_active_bisync_command_has_resilient_and_no_resync(self):
        cmd = ce.build_bisync_command("rclone.exe", self.profile, self.filter_file, resync=False)
        self.assertIn("--resilient", cmd)
        self.assertIn("--recover", cmd)
        self.assertNotIn("--resync", cmd)
        self.assertIn("--check-access", cmd)

    def test_pull_command_flags(self):
        cmd = ce.build_pull_command("rclone.exe", self.profile, self.filter_file, local_path=r"F:\Mirror")
        self.assertEqual(cmd[1], "copy")
        self.assertEqual(cmd[2], "gdrive:Work_Hub/Folder")
        self.assertEqual(cmd[3], r"F:\Mirror")
        self.assertIn("--update", cmd)
        self.assertIn("--fast-list", cmd)
        self.assertIn("--multi-thread-streams", cmd)
        self.assertIn("--buffer-size", cmd)
        self.assertIn("--order-by", cmd)
        self.assertIn("--drive-skip-gdocs", cmd)

    def test_one_way_command_has_fast_list(self):
        cmd = ce.build_one_way_command("rclone.exe", self.profile, self.filter_file, local_path=r"G:\Backup")
        self.assertEqual(cmd[2], r"G:\Backup")
        self.assertIn("--fast-list", cmd)


class TestHeartbeatAndRemoteCommands(unittest.TestCase):
    def test_heartbeat_payload_schema(self):
        p = ce.CloudProfile(name="Vault", mode="two_way", stage="BISYNC_ACTIVE", percent=72.4, last_status="syncing")
        payload = ce.build_heartbeat_payload([p], paused=False, disk_free_gb=64.2, pc_name="TEST-PC")
        self.assertEqual(payload["schema_version"], 1)
        self.assertEqual(payload["pc_name"], "TEST-PC")
        self.assertEqual(payload["app_version"], "2.1.1")
        self.assertEqual(payload["disk_free_gb"], 64.2)
        self.assertEqual(payload["overall_state"], "syncing")
        self.assertFalse(payload["paused"])
        self.assertEqual(len(payload["profiles"]), 1)
        self.assertEqual(payload["profiles"][0]["name"], "Vault")
        self.assertEqual(payload["profiles"][0]["percent"], 72.4)

    def test_parse_remote_command_idempotency(self):
        raw = json.dumps({"command": "sync_now", "issued_at": "2026-05-01T10:00:00Z", "source": "android"})
        self.assertIsNotNone(ce.parse_remote_command(raw, ""))
        self.assertIsNotNone(ce.parse_remote_command(raw, "2026-05-01T09:59:59Z"))
        self.assertIsNone(ce.parse_remote_command(raw, "2026-05-01T10:00:00Z"))
        self.assertIsNone(ce.parse_remote_command(raw, "2026-05-01T10:05:00Z"))

        bad = json.dumps({"command": "delete_all", "issued_at": "2026-05-01T10:00:00Z"})
        self.assertIsNone(ce.parse_remote_command(bad, ""))


class TestPlaceholderScannerFallback(unittest.TestCase):
    def test_scan_folder_counts_files_and_skips_sentinel(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "sub").mkdir()
            (root / "a.txt").write_bytes(b"hello")
            (root / "sub" / "b.bin").write_bytes(b"0123456789")
            (root / ce.SENTINEL_NAME).write_bytes(b"sentinel")
            stats = ce.scan_folder_placeholders(root)
            self.assertEqual(stats["total_files"], 2)
            self.assertEqual(stats["total_bytes"], 15)
            self.assertGreaterEqual(stats["total_dirs"], 1)


class TestExternalDrivesAndQueueing(unittest.TestCase):
    def test_resolve_profile_local_path(self):
        p_internal = ce.CloudProfile(local_path=r"C:\Data\Docs")
        path, root = ce.resolve_profile_local_path(p_internal)
        self.assertEqual(path, Path(r"C:\Data\Docs"))
        self.assertIsNone(root)

        p_ext = ce.CloudProfile(
            mode="pull",
            volume_label="HardDisk Ali",
            relative_path=r"\01_Work_Live_Mirror\Obsidian_Work/",
            local_path=r"F:\01_Work_Live_Mirror\Obsidian_Work",
        ).normalized()
        self.assertEqual(p_ext.stage, "PULL")
        self.assertEqual(p_ext.relative_path, r"01_Work_Live_Mirror\Obsidian_Work")

        path, root = ce.resolve_profile_local_path(p_ext, volume_resolver=lambda lbl: "G:\\" if lbl == "HardDisk Ali" else None)
        self.assertEqual(root, "G:\\")
        self.assertEqual(path, Path("G:\\") / r"01_Work_Live_Mirror\Obsidian_Work")

        missing_path, missing_root = ce.resolve_profile_local_path(p_ext, volume_resolver=lambda _lbl: None)
        self.assertIsNone(missing_path)
        self.assertIsNone(missing_root)

    def test_unplugged_drive_status_and_summary(self):
        with tempfile.TemporaryDirectory() as tmp:
            pfile = Path(tmp) / "profiles.json"
            sfile = Path(tmp) / "settings.json"
            runner = ce.CloudSyncRunner(profiles_file=pfile, settings_file=sfile, volume_resolver=lambda _lbl: None)
            ext = ce.CloudProfile(
                id="ext-1",
                name="Ext Job",
                mode="pull",
                volume_label="MyUSB",
                relative_path="Work",
                remote_path="gdrive:Work",
            )
            runner.upsert_profile(ext)
            self.assertFalse(runner.trigger_sync("ext-1", manual=True))
            self.assertEqual(runner.get_profile("ext-1").last_status, "unplugged")
            summary = runner.overall_summary()
            self.assertEqual(summary["error_count"], 0)
            self.assertEqual(summary["state"], "idle")

    def test_sequential_per_drive_queue_fifo(self):
        import threading
        import time

        with tempfile.TemporaryDirectory() as tmp:
            pfile = Path(tmp) / "profiles.json"
            sfile = Path(tmp) / "settings.json"
            runner = ce.CloudSyncRunner(profiles_file=pfile, settings_file=sfile, volume_resolver=lambda _lbl: tmp)
            for idx in (1, 2, 3):
                runner.upsert_profile(
                    ce.CloudProfile(
                        id=f"q-{idx}",
                        name=f"Job {idx}",
                        mode="pull",
                        volume_label="MyUSB",
                        relative_path=f"dir{idx}",
                        remote_path=f"gdrive:dir{idx}",
                    )
                )

            order: list[str] = []
            active = 0
            max_active = 0
            guard = threading.Lock()
            done_event = threading.Event()

            def fake_run(pid: str):
                nonlocal active, max_active
                with guard:
                    active += 1
                    max_active = max(max_active, active)
                    order.append(pid)
                time.sleep(0.08)
                with guard:
                    active -= 1
                    if len(order) == 3 and active == 0:
                        done_event.set()

            runner._run_profile = fake_run  # type: ignore[method-assign]
            self.assertTrue(runner.trigger_sync("q-1", manual=True))
            self.assertTrue(runner.trigger_sync("q-2", manual=True))
            self.assertTrue(runner.trigger_sync("q-3", manual=True))
            self.assertTrue(done_event.wait(timeout=5.0))
            self.assertEqual(order, ["q-1", "q-2", "q-3"])
            self.assertEqual(max_active, 1)

    def test_stop_drive_sync_clears_queue_and_holds_drive(self):
        with tempfile.TemporaryDirectory() as tmp:
            pfile = Path(tmp) / "profiles.json"
            sfile = Path(tmp) / "settings.json"
            runner = ce.CloudSyncRunner(profiles_file=pfile, settings_file=sfile, volume_resolver=lambda _lbl: tmp)
            runner.upsert_profile(
                ce.CloudProfile(id="e-1", name="Ext 1", mode="one_way", volume_label="HardDisk Ali", relative_path="a", remote_path="gdrive:a")
            )
            runner.upsert_profile(
                ce.CloudProfile(id="e-2", name="Ext 2", mode="one_way", volume_label="HardDisk Ali", relative_path="b", remote_path="gdrive:b")
            )
            with runner._lock:
                runner._drive_queues["harddisk ali"] = ce.deque(["e-2"])
                runner.get_profile("e-1").last_status = "syncing"
                runner.get_profile("e-2").last_status = "queued"
            res = runner.stop_drive_sync("HardDisk Ali")
            self.assertEqual(res["cleared_queue"], 1)
            self.assertTrue(runner.has_ejected_drives())
            self.assertEqual(runner.get_profile("e-1").last_status, "paused")
            self.assertEqual(runner.get_profile("e-2").last_status, "paused")
            self.assertEqual(runner.get_profile("e-1").current_action, "Stopped for safe eject")
            runner.resume_drive_sync("HardDisk Ali")
            self.assertFalse(runner.has_ejected_drives())


class TestProfileControlsAndSoloMode(unittest.TestCase):
    def _make_runner(self, tmp: str) -> ce.CloudSyncRunner:
        runner = ce.CloudSyncRunner(
            profiles_file=Path(tmp) / "profiles.json",
            settings_file=Path(tmp) / "settings.json",
            volume_resolver=lambda _lbl: tmp,
        )
        runner.upsert_profile(ce.CloudProfile(id="p-1", name="Alpha", enabled=True, remote_path="gdrive:a", local_path=tmp))
        runner.upsert_profile(ce.CloudProfile(id="p-2", name="Beta", enabled=True, remote_path="gdrive:b", local_path=tmp))
        runner.upsert_profile(ce.CloudProfile(id="p-3", name="Gamma", enabled=False, remote_path="gdrive:c", local_path=tmp))
        return runner

    def test_set_profile_enabled_persists_and_clears_queue(self):
        with tempfile.TemporaryDirectory() as tmp:
            runner = self._make_runner(tmp)
            p1 = runner.get_profile("p-1")
            p1.percent = 42.0
            p1.last_status = "syncing"
            p1.volume_label = "MyUSB"
            with runner._lock:
                runner._drive_queues["myusb"] = ce.deque(["p-1", "p-2"])

            self.assertTrue(runner.set_profile_enabled("p-1", False))
            reloaded = ce.load_profiles(Path(tmp) / "profiles.json")
            r1 = next(p for p in reloaded if p.id == "p-1")
            self.assertFalse(r1.enabled)
            self.assertEqual(r1.last_status, "paused")
            self.assertEqual(r1.current_action, "Disabled")
            self.assertEqual(r1.percent, 42.0)
            self.assertEqual(list(runner._drive_queues["myusb"]), ["p-2"])

            self.assertTrue(runner.set_profile_enabled("p-1", True))
            reloaded2 = ce.load_profiles(Path(tmp) / "profiles.json")
            r1b = next(p for p in reloaded2 if p.id == "p-1")
            self.assertTrue(r1b.enabled)
            self.assertEqual(r1b.last_status, "idle")
            self.assertEqual(r1b.current_action, "Enabled — ready")

    def test_set_all_enabled_atomic(self):
        with tempfile.TemporaryDirectory() as tmp:
            runner = self._make_runner(tmp)
            runner.solo_profile_id = "p-1"
            with runner._lock:
                runner._drive_queues["usb"] = ce.deque(["p-1", "p-2"])
            runner.set_all_enabled(False)
            self.assertIsNone(runner.solo_profile_id)
            self.assertEqual(len(runner._drive_queues["usb"]), 0)
            for p in ce.load_profiles(Path(tmp) / "profiles.json"):
                self.assertFalse(p.enabled)
                self.assertEqual(p.last_status, "paused")
                self.assertEqual(p.current_action, "Disabled")

            runner.set_all_enabled(True)
            for p in ce.load_profiles(Path(tmp) / "profiles.json"):
                self.assertTrue(p.enabled)
                self.assertEqual(p.last_status, "idle")
                self.assertEqual(p.current_action, "Enabled — ready")

    def test_start_and_clear_solo_preserves_other_enabled_flags(self):
        with tempfile.TemporaryDirectory() as tmp:
            runner = self._make_runner(tmp)
            triggered: list[str] = []
            runner.trigger_sync = lambda pid, manual=True: (triggered.append(pid) or True)  # type: ignore[method-assign]

            with runner._lock:
                runner.get_profile("p-2").last_status = "syncing"
                runner._drive_queues["usb"] = ce.deque(["p-1", "p-2"])

            self.assertTrue(runner.start_solo("p-3"))
            self.assertEqual(runner.solo_profile_id, "p-3")
            self.assertEqual(triggered, ["p-3"])
            self.assertTrue(runner.get_profile("p-3").enabled)
            # p-1 and p-2 enabled flags MUST remain untouched
            self.assertTrue(runner.get_profile("p-1").enabled)
            self.assertTrue(runner.get_profile("p-2").enabled)
            self.assertEqual(runner.get_profile("p-2").current_action, "Held (Solo mode active)")
            self.assertEqual(list(runner._drive_queues["usb"]), [])

            summary = runner.overall_summary()
            self.assertEqual(summary["solo_profile_id"], "p-3")
            self.assertEqual(summary["solo_profile_name"], "Gamma")

            # trigger_sync_all must ONLY run solo profile
            triggered.clear()
            runner.trigger_sync_all()
            self.assertEqual(triggered, ["p-3"])

            # Clear solo restores held profile without touching enabled flags
            runner.clear_solo()
            self.assertIsNone(runner.solo_profile_id)
            self.assertEqual(runner.get_profile("p-2").last_status, "idle")
            self.assertEqual(runner.get_profile("p-2").current_action, "Ready")
            self.assertTrue(runner.get_profile("p-1").enabled)
            self.assertTrue(runner.get_profile("p-2").enabled)
            self.assertIsNone(runner.overall_summary()["solo_profile_id"])


if __name__ == "__main__":
    unittest.main()
