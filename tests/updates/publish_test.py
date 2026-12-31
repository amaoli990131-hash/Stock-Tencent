"""Offline release-order and retry checks. No real credentials or network."""
import hashlib
import importlib.util
import json
from pathlib import Path
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("publish", Path(__file__).resolve().parents[2] / "tools/publish.py")
app = importlib.util.module_from_spec(spec)
spec.loader.exec_module(app)
APK = "InvestDesk-2.0.0.apk"
DATA = b"example"
NEW = dict(packageName=app.PACKAGE, version="2.0.0", versionCode=20, size=len(DATA),
           sha256=hashlib.sha256(DATA).hexdigest())
OLD = dict(NEW, version="1.9.9", versionCode=19)


class PublishTest(unittest.TestCase):
    def setUp(self):
        self.bucket = {app.META: json.dumps(OLD).encode()}
        self.writes = []
        self.verified = False
        self.corrupt = False

    def storage(self, base, name, data=None, key=None):
        if data is None:
            self.assertIsNone(key)
            value = self.bucket.get(name)
            if name == APK and value == DATA:
                if self.corrupt:
                    return b"incomplete"
                self.verified = True
            return value
        self.assertTrue(key)
        if name == app.META:
            self.assertTrue(self.verified)
        self.writes.append(name)
        self.bucket[name] = data

    def run_release(self, write=True):
        with patch.object(app, "request", self.storage), patch.object(app, "prompt", return_value="mock") as prompt, \
                patch.object(app.time, "sleep"), patch("builtins.print"):
            app.release("https://example.invalid", APK, DATA, NEW, publish=write)
            return prompt.call_count

    def test_order_and_repeat(self):
        self.assertEqual(self.run_release(False), 0)
        self.assertEqual(self.writes, [])
        self.assertEqual(self.run_release(), 1)
        self.assertEqual(self.run_release(), 0)
        self.assertEqual(self.writes, [APK, app.META])
        self.assertEqual(json.loads(self.bucket[app.META]), NEW)

    def test_failed_readback_and_resume(self):
        self.corrupt = True
        with self.assertRaises(ValueError):
            self.run_release()
        self.assertEqual(json.loads(self.bucket[app.META]), OLD)
        self.corrupt = False
        self.run_release()
        self.assertEqual(self.writes, [APK, app.META])

    def test_refuse_collision_and_rollback(self):
        self.bucket[APK] = b"different"
        with self.assertRaises(ValueError):
            self.run_release()
        del self.bucket[APK]
        for conflict in [dict(OLD, versionCode=21), dict(OLD, version="2.0.1"), dict(NEW, size=9)]:
            self.bucket[app.META] = json.dumps(conflict).encode()
            with self.assertRaises(ValueError):
                self.run_release()
        self.assertEqual(self.writes, [])


if __name__ == "__main__":
    unittest.main()
