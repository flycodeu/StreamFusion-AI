"""Keep legacy installation paths aligned with the recognition-result schema and menu."""
import re
import runpy
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
TASK_UPGRADE = runpy.run_path(str(ROOT / "scripts/export-task-upgrade.py"))
FORWARD = runpy.run_path(str(ROOT / "scripts/prepare-platform-upgrade.py"))
DDL = re.compile(r"^CREATE TABLE (?:IF NOT EXISTS )?(\w+)", re.MULTILINE)


class RecognitionUpgradeTest(unittest.TestCase):
    def test_task_upgrades_build_receipts_after_events_and_grant_the_new_page(self):
        for name in ("generate", "upgrade_task_preview"):
            with self.subTest(generator=name):
                sql = TASK_UPGRADE[name]()
                tables = DDL.findall(sql)
                self.assertLess(tables.index("algo_task_result"), tables.index("algo_task_result_receipt"))
                self.assertIn("node_name_snapshot VARCHAR(96)", sql)
                self.assertIn("algorithm_result", sql.split("START TRANSACTION;", 1)[0])
                self.assertRegex(sql, r"SELECT 1203,'识别结果','AlgorithmResults'")
                self.assertRegex(sql, r"(?s)INSERT INTO sys_role_menu.*?1203.*?r.code='SUPER_ADMIN'")

    def test_copy_forward_accepts_a_legacy_source_without_the_new_receipt_table(self):
        baseline = FORWARD["BASELINE"].read_text(encoding="utf-8")
        targets = set(DDL.findall(baseline))
        legacy = {table: ["id"] for table in targets - FORWARD["NEW_TABLES"]}
        self.assertNotIn("algo_task_result_receipt", legacy)
        legacy["camera_user_channel_grant"] = ["user_id", "channel_id"]
        legacy["camera_device"].append("source_id")
        legacy["camera_profile_locator"].append("rtsp_secret_ciphertext")
        sql = FORWARD["assemble"]("old_platform", "new_platform", legacy, "fingerprint", [])
        self.assertIn("algo_task_result_receipt", DDL.findall(sql))
        self.assertNotIn("`old_platform`.`algo_task_result_receipt`", sql)
        self.assertIn("1203", FORWARD["catalog_menu_ready"](FORWARD["identifier"]))
        self.assertIn("'algorithm_result'", FORWARD["catalog_menu_ready"](FORWARD["identifier"]))
        self.assertRegex(sql, r"(?s)JOIN sys_menu m ON m.id IN \([^)]*1203[^)]*\).*?r.code='SUPER_ADMIN'")


if __name__ == "__main__":
    unittest.main()
