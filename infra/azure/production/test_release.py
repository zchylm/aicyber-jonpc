"""Release gates must reject misleading successes without a network call."""
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import patch
import json

import release
import verify


class ReleaseTests(TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.work = Path(tmp.name)

    def test_archive_round_trip(self):
        archive = self.work / 'storefront.zip'
        digest = release.pack(Path('frontend/dist'), archive)
        dest = self.work / 'site'
        release.unpack(archive, digest, dest)
        self.assertEqual((dest / 'index.html').read_bytes(), Path('frontend/dist/index.html').read_bytes())
        self.assertTrue((dest / release.CONFIG).is_file())
        with self.assertRaisesRegex(ValueError, 'checksum'):
            release.unpack(archive, '0' * 64, self.work / 'rejected')

    def test_unsafe_files(self):
        for name in ['.env', '../asset.js', '/index.html', 'assets/site.js.map', 'assets/.git/config.js']:
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, 'path'):
                release.validate({name: b''})

    def test_incomplete_browser_results(self):
        report = self.work / 'ui.json'
        stats = dict(expected=48, skipped=0, unexpected=0, flaky=0)
        for change in [dict(expected=47), dict(skipped=1), dict(flaky=1), dict(unexpected=1)]:
            report.write_text(json.dumps(dict(stats={**stats, **change})))
            with self.subTest(change=change), self.assertRaises(ValueError):
                release.check_results(report)

    def test_http_200_placeholder(self):
        with patch.object(verify, 'get', return_value=(b'Azure welcome', {})):
            with self.assertRaisesRegex(ValueError, 'content differs'):
                verify.verify(verify.PUBLIC, {'index.html': b'tested storefront'})

    def test_wrong_provider_or_missing_headers(self):
        for headers in [{}, {'x-github-request-id': 'old', 'x-content-type-options': 'nosniff'}]:
            with self.assertRaises(ValueError):
                verify.check_provider(headers, 'public')
