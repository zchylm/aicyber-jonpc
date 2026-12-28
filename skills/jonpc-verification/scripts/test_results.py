"""Exercise the release gate without a database, browser or credentials."""
import json
import tempfile
import unittest
from pathlib import Path

from check_results import junit, playwright


class ResultChecks(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.path = Path(directory.name)

    def test_java_requires_every_selected_suite(self):
        report = self.path / "TEST-sample.PaymentTest.xml"
        report.write_text('<testsuite name="sample.PaymentTest" tests="1" failures="0" errors="0" skipped="0">'
                          '<testcase name="verify"/></testsuite>')
        self.assertEqual(1, junit(self.path, "PaymentTest"))
        with self.assertRaises(ValueError):
            junit(self.path, "PaymentTest,StockTest")
        for key in ("skipped", "failures", "errors"):
            with self.subTest(key=key), self.assertRaises(ValueError):
                original = report.read_text()
                report.write_text(original.replace(f'{key}="0"', f'{key}="1"'))
                try:
                    junit(self.path, "PaymentTest")
                finally:
                    report.write_text(original)

    def test_browser_requires_completed_checks(self):
        report = self.path / "results.json"
        stats = dict(expected=4, flaky=0, skipped=0, unexpected=0)
        report.write_text(json.dumps({"stats": stats, "errors": []}))
        self.assertEqual(4, playwright(report))
        for patch in (dict(expected=0), dict(flaky=1), dict(skipped=1), dict(unexpected=1)):
            with self.subTest(patch=patch), self.assertRaises(ValueError):
                report.write_text(json.dumps({"stats": {**stats, **patch}}))
                playwright(report)
        report.write_text(json.dumps({"stats": stats, "errors": [{"message": "server unavailable"}]}))
        with self.assertRaises(ValueError):
            playwright(report)


if __name__ == "__main__":
    unittest.main()
