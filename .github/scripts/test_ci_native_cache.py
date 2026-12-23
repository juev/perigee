import re
import unittest
from pathlib import Path


GITHUB = Path(__file__).resolve().parents[1]


class NativeCacheTests(unittest.TestCase):
    def test_consumer_restores_the_same_archive_as_the_writer(self):
        action = (GITHUB / 'actions/native-cache/action.yml').read_text()
        for field in ('path', 'key', 'restore-keys'):
            writer, reader = re.findall(rf'^        {field}: (.+)$', action, re.MULTILINE)
            self.assertEqual(writer, reader)
        self.assertIn("if: inputs.mode == 'restore-only'\n      uses: actions/cache/restore@", action)

    def test_release_never_writes_native_cache_or_publishes_a_manual_run(self):
        release = (GITHUB / 'workflows/release.yml').read_text()
        self.assertIn('mode: restore-only', release)
        self.assertNotIn('mode: write', release)
        self.assertIn("- name: Publish the GitHub release\n        if: github.event_name == 'push'", release)
