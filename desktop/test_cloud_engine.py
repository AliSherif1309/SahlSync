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


class TestHeartbeatAndRemoteCommands(unittest.TestCase):
    def test_heartbeat_payload_schema(self):
        p = ce.CloudProfile(name="Vault", mode="two_way", stage="BISYNC_ACTIVE", percent=72.4, last_status="syncing")
        payload = ce.build_heartbeat_payload([p], paused=False, disk_free_gb=64.2, pc_name="TEST-PC")
        self.assertEqual(payload["schema_version"], 1)
        self.assertEqual(payload["pc_name"], "TEST-PC")
        self.assertEqual(payload["app_version"], "2.0.2")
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


if __name__ == "__main__":
    unittest.main()
