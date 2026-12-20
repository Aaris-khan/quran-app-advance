#!/usr/bin/env python3
"""Focused pinned-download integrity and real-child-process ownership checks."""
import importlib.util
import contextlib
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import unittest
import urllib.error
import zipfile
from unittest.mock import Mock, patch

spec = importlib.util.spec_from_file_location('live_preview', Path(__file__).with_name('live_preview.py'))
preview = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = preview
spec.loader.exec_module(preview)


class PinnedDependencyChecks(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        root = Path(temporary.name)
        self.state, self.repo = root / 'state', root / 'repo'
        self.libs = self.state / 'cache/libs'
        self.libs.mkdir(parents=True)
        self.url = preview.CENTRAL + 'org/example/pinned/1/pinned-1.jar'
        self.mirror = 'https://maven-central.storage-download.googleapis.com/maven2/org/example/pinned/1/pinned-1.jar'
        self.payload = b'pinned standalone dependency\n'
        self.target = self.libs / 'fixture.jar'
        self.partial = self.libs / 'fixture.jar.part'
        self.artifacts = {}
        # Exercise the real extraction path while only the fixture needs a download.
        for name, entries in {
            'monitor.aar': {'classes.jar': b'monitor'},
            'idling.aar': {'classes.jar': b'idling'},
            'aapt2-linux.jar': {'aapt2': b'aapt', 'NOTICE': b'notice'},
        }.items():
            packed = io.BytesIO()
            with zipfile.ZipFile(packed, 'w') as archive:
                for entry, data in entries.items():
                    archive.writestr(entry, data)
            data = packed.getvalue()
            (self.libs / name).write_bytes(data)
            self.artifacts[name] = (preview.GOOGLE + name, preview.hashlib.sha256(data).hexdigest())
        self.artifacts[self.target.name] = (self.url, preview.hashlib.sha256(self.payload).hexdigest())
        artifact_patch = patch.object(preview, 'ARTIFACTS', self.artifacts)
        artifact_patch.start()
        self.addCleanup(artifact_patch.stop)

    def ensure(self):
        return preview.ensure_libraries(self.state, self.repo)

    def http_error(self, code, url=None):
        return urllib.error.HTTPError(url or self.url, code, 'controlled HTTP response', {}, None)

    def assert_not_published(self):
        self.assertFalse(self.target.exists(), 'Unverified bytes must never become a cache entry')
        self.assertFalse(self.partial.exists(), 'A failed download must remove its temporary bytes')

    def test_primary_bytes_are_verified_before_atomic_publication(self):
        verified = []
        actual_digest = preview.digest
        response = io.BytesIO(self.payload)
        def check_publication(path):
            if path == self.partial:
                self.assertFalse(self.target.exists(), 'Hash the temporary bytes before publication')
                verified.append(path.read_bytes())
            elif path == self.target and not verified:
                self.fail('Downloaded bytes reached the cache before their pinned checksum was verified')
            return actual_digest(path)
        with patch.object(preview.urllib.request, 'urlopen', return_value=response) as request, \
                patch.object(preview, 'digest', side_effect=check_publication):
            self.assertEqual(self.libs, self.ensure())
        request.assert_called_once_with(self.url, timeout=60)
        self.assertEqual([self.payload], verified)
        self.assertEqual(self.payload, self.target.read_bytes())
        self.assertFalse(self.partial.exists())
        self.assertTrue(response.closed)

    def test_only_transient_central_statuses_try_the_fixed_mirror_once(self):
        for code in (429, 503):
            with self.subTest(code=code):
                self.target.unlink(missing_ok=True)
                with patch.object(preview.urllib.request, 'urlopen', side_effect=[
                        self.http_error(code), io.BytesIO(self.payload)]) as request:
                    self.ensure()
                self.assertEqual([self.url, self.mirror], [call.args[0] for call in request.call_args_list])
                self.assertEqual(self.payload, self.target.read_bytes())
                self.assertFalse(self.partial.exists())

    def test_primary_checksum_failure_does_not_retry_or_publish(self):
        with patch.object(preview.urllib.request, 'urlopen', return_value=io.BytesIO(b'wrong bytes')) as request:
            with self.assertRaisesRegex(preview.PreviewError, 'Checksum mismatch'):
                self.ensure()
        request.assert_called_once_with(self.url, timeout=60)
        self.assert_not_published()

    def test_mirror_must_satisfy_the_same_pinned_checksum(self):
        with patch.object(preview.urllib.request, 'urlopen', side_effect=[
                self.http_error(429), io.BytesIO(b'wrong mirror bytes')]) as request:
            with self.assertRaisesRegex(preview.PreviewError, 'Checksum mismatch'):
                self.ensure()
        self.assertEqual(2, request.call_count)
        self.assert_not_published()

    @staticmethod
    def broken_response():
        class BrokenResponse(io.BytesIO):
            def read(self, size=-1):
                if self.tell():
                    raise ConnectionResetError('controlled interrupted transfer')
                return super().read(4)
        return BrokenResponse(b'partial bytes')

    def test_interrupted_primary_transfer_cleans_partial_without_fallback(self):
        response = self.broken_response()
        with patch.object(preview.urllib.request, 'urlopen', return_value=response) as request:
            with self.assertRaisesRegex(ConnectionResetError, 'interrupted transfer'):
                self.ensure()
        request.assert_called_once_with(self.url, timeout=60)
        self.assert_not_published()
        self.assertTrue(response.closed)

    def test_interrupted_mirror_transfer_cleans_partial_without_third_attempt(self):
        response = self.broken_response()
        with patch.object(preview.urllib.request, 'urlopen', side_effect=[self.http_error(503), response]) as request:
            with self.assertRaisesRegex(ConnectionResetError, 'interrupted transfer'):
                self.ensure()
        self.assertEqual(2, request.call_count)
        self.assert_not_published()
        self.assertTrue(response.closed)

    def test_not_found_auth_and_other_http_failures_do_not_fallback(self):
        for code in (401, 403, 404, 500, 502, 504):
            with self.subTest(code=code):
                self.partial.write_bytes(b'stale partial from an interrupted process')
                error = self.http_error(code)
                with patch.object(preview.urllib.request, 'urlopen', side_effect=error) as request:
                    with self.assertRaises(urllib.error.HTTPError) as caught:
                        self.ensure()
                self.assertIs(error, caught.exception)
                request.assert_called_once_with(self.url, timeout=60)
                self.assert_not_published()

    def test_non_http_failure_is_not_reclassified_as_mirror_permission(self):
        error = urllib.error.URLError('controlled connection failure')
        with patch.object(preview.urllib.request, 'urlopen', side_effect=error) as request:
            with self.assertRaises(urllib.error.URLError) as caught:
                self.ensure()
        self.assertIs(error, caught.exception)
        request.assert_called_once_with(self.url, timeout=60)
        self.assert_not_published()

    def test_other_hosts_schemes_and_lookalike_hosts_never_use_the_mirror(self):
        for url in (preview.GOOGLE + 'fixture.jar',
                    'https://example.invalid/maven2/fixture.jar',
                    'https://repo.maven.apache.org.example.invalid/maven2/fixture.jar',
                    'http://repo.maven.apache.org/maven2/fixture.jar'):
            with self.subTest(url=url):
                self.artifacts[self.target.name] = (url, preview.hashlib.sha256(self.payload).hexdigest())
                error = self.http_error(429, url)
                with patch.object(preview.urllib.request, 'urlopen', side_effect=error) as request:
                    with self.assertRaises(urllib.error.HTTPError) as caught:
                        self.ensure()
                self.assertIs(error, caught.exception)
                request.assert_called_once_with(url, timeout=60)
                self.assert_not_published()

    def test_mirror_http_failure_is_terminal_even_if_transient(self):
        for code in (429, 503):
            with self.subTest(code=code):
                error = self.http_error(code, self.mirror)
                with patch.object(preview.urllib.request, 'urlopen', side_effect=[self.http_error(429), error]) as request:
                    with self.assertRaises(urllib.error.HTTPError) as caught:
                        self.ensure()
                self.assertIs(error, caught.exception)
                self.assertEqual([self.url, self.mirror], [call.args[0] for call in request.call_args_list])
                self.assert_not_published()

    def test_existing_verified_cache_needs_no_network(self):
        self.target.write_bytes(self.payload)
        with patch.object(preview.urllib.request, 'urlopen') as request:
            self.assertEqual(self.libs, self.ensure())
        request.assert_not_called()
        self.assertEqual(self.payload, self.target.read_bytes())

    def test_existing_corrupt_cache_is_still_rejected_without_fallback(self):
        self.target.write_bytes(b'corrupt existing cache')
        with patch.object(preview.urllib.request, 'urlopen') as request:
            with self.assertRaisesRegex(preview.PreviewError, 'Checksum mismatch'):
                self.ensure()
        request.assert_not_called()
        self.assertEqual(b'corrupt existing cache', self.target.read_bytes())


class WatcherChecks(unittest.TestCase):
    def test_preview_rebuilds_a_stale_database_after_checkout(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp)
            assets = repo / 'app/src/main/assets'
            assets.mkdir(parents=True)
            (assets / 'hadith.sqlite').touch()
            for database, manifest in [('quran.sqlite', 'content-manifest.json'),
                                       ('translations.sqlite', 'translations-manifest.json')]:
                (assets / database).write_bytes(b'current')
                (assets / manifest).write_text(json.dumps({'sqlite_sha256': preview.digest(assets / database)}))
            processes = Mock()
            preview.ensure_content(repo, repo, processes, {})
            processes.run.assert_not_called()
            for database in ('quran.sqlite', 'translations.sqlite'):
                (assets / database).write_bytes(b'old')
                preview.ensure_content(repo, repo, processes, {})
                processes.run.assert_called_once_with([sys.executable, 'tools/build_content.py'],
                                                      cwd=repo, env={}, log=repo / 'content.log')
                (assets / database).write_bytes(b'current')
                processes.reset_mock()

    def test_long_run_streams_current_heartbeat_and_keeps_complete_log(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            log = root / 'soak.log'
            log.write_text('previous invocation\n')
            pool = preview.OwnedProcesses()
            visible = io.StringIO()
            try:
                with contextlib.redirect_stdout(visible):
                    pool.run([sys.executable, '-c',
                              'import time; print("SOAK heartbeat", flush=True); time.sleep(.05); print("SOAK PASS")'],
                             cwd=root, log=log, stream=True)
                self.assertEqual('SOAK heartbeat\nSOAK PASS\n', visible.getvalue())
                self.assertEqual('previous invocation\n' + visible.getvalue(), log.read_text())
                self.assertFalse(pool.children)
            finally:
                pool.close()

    def test_streamed_failure_remains_a_failed_command(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            pool = preview.OwnedProcesses()
            visible = io.StringIO()
            try:
                with contextlib.redirect_stdout(visible), self.assertRaisesRegex(preview.PreviewError, 'exited 7'):
                    pool.run([sys.executable, '-c', 'print("SOAK failed source identity", flush=True); raise SystemExit(7)'],
                             cwd=root, log=root / 'failed.log', stream=True)
                self.assertIn('failed source identity', visible.getvalue())
                self.assertFalse(pool.children)
            finally:
                pool.close()

    def test_owned_xvfb_keeps_settings_before_persistent_clients_start(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            processes = Mock()
            def stop_after_mapping(*_):
                command = processes.spawn.call_args.args[0]
                self.assertEqual('Xvfb', command[0])
                self.assertIn('-noreset', command, 'The final xmodmap disconnect must not reset its changes')
                self.assertEqual('tcp', command[command.index('-nolisten') + 1])
                self.assertEqual(1, processes.spawn.call_count, 'Lifetime policy must exist before GUI/VNC clients')
                raise preview.PreviewError('test reached keyboard setup')
            with patch.object(preview, 'Path', return_value=root / 'x11-sockets'), \
                    patch.object(preview.shutil, 'which', return_value='/usr/bin/Xvfb'), \
                    patch.object(preview, 'wait_ready'), \
                    patch.object(preview, 'reserve_unicode_slots', side_effect=stop_after_mapping):
                with self.assertRaisesRegex(preview.PreviewError, 'test reached keyboard setup'):
                    preview.ensure_desktop(root, processes, ':99', 6080, '520x1000')

    def test_unicode_map_reset_cannot_report_success(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / '.X99-lock').write_text('111\n')
            (root / 'desktop').mkdir()
            child = Mock(pid=111)
            child.poll.return_value = None
            processes = Mock()
            keymap = 'keycode 150 = XF86Sleep\nkeycode 248 = NoSymbol\n'
            outputs = [keymap, 'control Control_L (0x25)\n', keymap]
            reads = [subprocess.CompletedProcess([], 0, stdout=value, stderr='') for value in outputs]
            with patch.object(preview, 'Path', return_value=root), \
                    patch.object(preview.shutil, 'which', return_value='/usr/bin/xmodmap'), \
                    patch.object(preview.subprocess, 'run', side_effect=reads):
                with self.assertRaisesRegex(preview.PreviewError, 'discarded.*mapping'):
                    preview.reserve_unicode_slots(root, processes, {'DISPLAY': ':99'}, '99', child)
            processes.run.assert_called_once()

    def test_unicode_map_refuses_a_display_owned_by_another_pid(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / '.X99-lock').write_text('222\n')
            child = Mock(pid=111)
            child.poll.return_value = None
            processes = Mock()
            with patch.object(preview, 'Path', return_value=root):
                with self.assertRaisesRegex(preview.PreviewError, 'ownership'):
                    preview.reserve_unicode_slots(root, processes, {'DISPLAY': ':99'}, '99', child)
            processes.run.assert_not_called()

    def test_unicode_slots_keep_text_navigation_and_modifiers(self):
        keymap = '''keycode  9 = Escape NoSymbol Escape
keycode 24 = q Q q Q at Greek_OMEGA
keycode 67 = F1 F1 F1 F1 XF86Switch_VT_1
keycode 105 = Control_R NoSymbol Control_R
keycode 119 = Delete NoSymbol Delete
keycode 133 = Super_L NoSymbol Super_L
keycode 150 = XF86Sleep NoSymbol XF86Sleep
keycode 151 = 0x1008ff12 NoSymbol 0x1008ff12
keycode 200 = XF86CustomModifier NoSymbol
keycode 248 = NoSymbol NoSymbol
'''
        modifiers = 'control Control_R (0x69)\nmod4 Super_L (0x85), XF86CustomModifier (0xc8)\n'
        commands, free = preview.unicode_slot_plan(keymap, modifiers)
        self.assertEqual(['keycode 150 = NoSymbol', 'keycode 151 = NoSymbol'], commands)
        self.assertEqual(1, free)

    def test_compile_failure_recovery_and_process_ownership(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            pool = preview.OwnedProcesses()
            session = preview.LiveSession(pool)
            source = root / 'edit.py'
            outsider = subprocess.Popen([sys.executable, '-c', 'import time; time.sleep(60)'])
            count = 0
            def build():
                nonlocal count
                count += 1
                target = root / f'snapshot-{count}.py'
                target.write_text(source.read_text())
                subprocess.run([sys.executable, '-m', 'py_compile', target], check=True,
                               stdout=subprocess.PIPE, stderr=subprocess.PIPE)
                return preview.Launch([sys.executable, str(target)], root, dict(os.environ), root / f'{count}.log')
            try:
                source.write_text('import time\ntime.sleep(60)\n')
                self.assertTrue(session.rebuild(build, lambda: True))
                first = session.child
                source.write_text('broken =\n')
                self.assertFalse(session.rebuild(build, lambda: True))
                self.assertIs(session.child, first)
                self.assertIsNone(first.poll(), 'Failed compilation must leave the real previous child running')
                def malformed_manifest():
                    raise preview.ET.ParseError('Incomplete manifest while editing')
                self.assertFalse(session.rebuild(malformed_manifest, lambda: True))
                self.assertIsNone(first.poll(), 'Invalid manifest XML must also preserve the previous preview')
                source.write_text('import time\nfixed = True\ntime.sleep(60)\n')
                self.assertFalse(session.rebuild(build, lambda: False))
                self.assertIsNone(first.poll(), 'A superseded compilation must not replace the current child')
                self.assertTrue(session.rebuild(build, lambda: True))
                self.assertIsNot(session.child, first)
                self.assertIsNotNone(first.poll())
                self.assertIsNone(session.child.poll())
                pool.close()
                self.assertIsNotNone(session.child.poll())
                self.assertIsNone(outsider.poll(), 'Cleanup must not kill another Python/JVM-like process')
            finally:
                pool.close()
                outsider.terminate()
                outsider.wait(timeout=5)

    def test_debounce_coalesces_edits_and_failed_signature_does_not_spin(self):
        debounce = preview.Debouncer(.6)
        debounce.observe('first', 0)
        debounce.observe('newer', .4)
        self.assertIsNone(debounce.take(.9))
        self.assertEqual('newer', debounce.take(1.01))
        self.assertIsNone(debounce.take(10), 'An unchanged failed save must wait for another edit')
        debounce.observe('fixed', 11)
        self.assertEqual('fixed', debounce.take(11.61))

    def test_file_creation_deletion_and_resources_have_distinct_signatures(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            java, assets = root / 'java', root / 'assets'
            java.mkdir(); assets.mkdir()
            source = java / 'Main.java'
            source.write_text('first')
            (assets / 'corpus.sqlite').write_bytes(b'unchanged fixture')
            original = preview.fingerprint([java, assets])
            resource = preview.fingerprint([assets])
            source.write_text('second source version')
            self.assertNotEqual(original, preview.fingerprint([java, assets]))
            self.assertEqual(resource, preview.fingerprint([assets]), 'Java edits must reuse the resource cache')
            created = java / 'New.java'
            before = preview.fingerprint([java])
            created.write_text('new')
            self.assertNotEqual(before, preview.fingerprint([java]))
            created.unlink()
            self.assertEqual(before, preview.fingerprint([java]))


if __name__ == '__main__':
    unittest.main()
