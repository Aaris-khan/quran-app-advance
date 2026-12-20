#!/usr/bin/env python3
"""Watch the real Android app in Robolectric's native interactive preview.

No SDK or system package installation. Generated files stay under build/live-preview.
Java changes compile in isolation; a failed compilation leaves the running preview alone.
"""
from __future__ import annotations

import argparse
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import signal
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid
import xml.etree.ElementTree as ET
import zipfile
from dataclasses import dataclass

ROOT = Path(__file__).resolve().parents[1]
TEMPLATES = ROOT / 'tools/live-preview'
GOOGLE = 'https://dl.google.com/dl/android/maven2/'
CENTRAL = 'https://repo.maven.apache.org/maven2/'
CENTRAL_MIRROR = 'https://maven-central.storage-download.googleapis.com/maven2/'
ARTIFACTS = {
    'aapt2-linux.jar': (GOOGLE + 'com/android/tools/build/aapt2/8.8.2-12006047/aapt2-8.8.2-12006047-linux.jar',
                        'be548b5ec223fc866ac8025bc782635531ded6f26f3681e2fec91c68e95608ba'),
    'monitor.aar': (GOOGLE + 'androidx/test/monitor/1.8.0/monitor-1.8.0.aar',
                    '56cb7496a06d9f2dca7d3ff76c50a8a30bd18e00a24a3b267d5a31437b278e67'),
    'idling.aar': (GOOGLE + 'androidx/test/espresso/espresso-idling-resource/3.7.0/espresso-idling-resource-3.7.0.aar',
                   '5ff62326b49c308c1d060466ae3cf4aa0e3deaf9295f077a6886048dda3e9b14'),
    'android-all.jar': (CENTRAL + 'org/robolectric/android-all/15-robolectric-14663667-2/android-all-15-robolectric-14663667-2.jar',
                        '34ffc4b2ab328bb255d5e4752a20d50f815a739dbe4340b6819057b2f56cc132'),
    'android-all-instrumented-15-robolectric-14663667-2-i7.jar': (
        CENTRAL + 'org/robolectric/android-all-instrumented/15-robolectric-14663667-2-i7/android-all-instrumented-15-robolectric-14663667-2-i7.jar',
        '725bfeef52877008fda3ee2ab764577f50d4195ac8954ee54b937f1266bf48bb'),
}
# Only the Android 13 voice compatibility check needs these. Its host classpath
# must also use API33, otherwise Robolectric can fall back to newer framework types.
LEGACY_VOICE_HOST_JAR = 'android-all-13-robolectric-9030017.jar'
LEGACY_VOICE_ARTIFACTS = {
    LEGACY_VOICE_HOST_JAR: (
        CENTRAL + 'org/robolectric/android-all/13-robolectric-9030017/' + LEGACY_VOICE_HOST_JAR,
        '6e67dca81d30295e31ee6a28cfb601b6b66aaeaee51a92386ed099a64cea5996'),
    'android-all-instrumented-13-robolectric-9030017-i7.jar': (
        CENTRAL + 'org/robolectric/android-all-instrumented/13-robolectric-9030017-i7/android-all-instrumented-13-robolectric-9030017-i7.jar',
        '1c3fd182c03d47626686ca3b39c4ec5bdb0898b1056f4eb8f96f32c6209a5c04'),
}
JAVA_ARGS = [
    '-Xmx2g', '-Dfile.encoding=UTF-8',
    '--add-exports=java.desktop/sun.awt=ALL-UNNAMED',
    '--add-exports=java.base/sun.reflect.misc=ALL-UNNAMED',
    '--add-exports=java.base/sun.security.action=ALL-UNNAMED',
    '--add-exports=java.desktop/sun.swing=ALL-UNNAMED',
] + ['--add-opens=' + module + '=ALL-UNNAMED' for module in (
    'java.base/java.lang', 'java.base/java.util', 'java.base/java.io',
    'java.base/java.net', 'java.base/java.security', 'java.base/java.text',
    'java.base/jdk.internal.access', 'java.desktop/java.awt.font',
    'jdk.compiler/com.sun.tools.javac.api',
)]


class PreviewError(RuntimeError):
    pass


def say(message):
    print('[native preview] ' + str(message), flush=True)


def digest(path):
    value = hashlib.sha256()
    with Path(path).open('rb') as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b''):
            value.update(block)
    return value.hexdigest()


def tail(path, limit=40):
    try:
        with Path(path).open('rb') as stream:
            stream.seek(0, os.SEEK_END)
            stream.seek(max(0, stream.tell() - 24000))
            return '\n'.join(stream.read().decode(errors='replace').splitlines()[-limit:])
    except OSError:
        return ''


class OwnedProcesses:
    """Only signal live children created here, never processes found by name or port."""
    def __init__(self):
        self.children = []

    def spawn(self, command, *, cwd, env=None, log):
        Path(log).parent.mkdir(parents=True, exist_ok=True)
        with Path(log).open('ab', buffering=0) as output:
            child = subprocess.Popen(list(map(str, command)), cwd=cwd, env=env,
                                     stdin=subprocess.DEVNULL, stdout=output,
                                     stderr=subprocess.STDOUT, start_new_session=True)
        self.children.append(child)
        return child

    def stop(self, child):
        if child is None or child.poll() is not None:
            return
        # A live, unreaped Popen child cannot have its PID reused by another process.
        try:
            os.killpg(child.pid, signal.SIGTERM)
        except ProcessLookupError:
            child.wait()
            return
        try:
            child.wait(timeout=4)
        except subprocess.TimeoutExpired:
            try:
                os.killpg(child.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
            child.wait(timeout=4)

    def run(self, command, *, cwd, env=None, log, stream=False):
        offset = Path(log).stat().st_size if Path(log).exists() else 0
        child = self.spawn(command, cwd=cwd, env=env, log=log)
        if stream:
            # Long requested endurance runs must expose their real-time heartbeat in CI.
            # Keep the complete file as evidence and forward only this invocation's bytes.
            with Path(log).open(encoding='utf-8', errors='replace') as output:
                output.seek(offset)
                while True:
                    value = output.read()
                    if value:
                        print(value, end='', flush=True)
                    result = child.poll()
                    if result is not None:
                        value = output.read()
                        if value:
                            print(value, end='', flush=True)
                        break
                    time.sleep(.25)
        else:
            result = child.wait()
        self.children.remove(child)
        if result:
            raise PreviewError(f'Command exited {result}; {log}\n{tail(log)}')

    def close(self):
        for child in reversed(self.children):
            self.stop(child)


@dataclass
class Launch:
    command: list[str]
    cwd: Path
    env: dict[str, str]
    log: Path


class LiveSession:
    def __init__(self, processes):
        self.processes = processes
        self.child = None
        self.current = None

    def rebuild(self, build, still_current):
        """Do all preparation before touching the last successfully built preview."""
        try:
            launch = build()
        except (PreviewError, OSError, subprocess.SubprocessError, ET.ParseError, ValueError) as error:
            say(f'Build failed; existing preview stays open.\n{error}')
            return False
        if not still_current():
            say('Sources changed during compilation; keeping the current preview until the next build.')
            return False
        self.processes.stop(self.child)
        self.child = self.processes.spawn(launch.command, cwd=launch.cwd,
                                         env=launch.env, log=launch.log)
        self.current = launch
        say(f'Launching compiled native app (PID {self.child.pid}); log: {launch.log}')
        return True


class Debouncer:
    def __init__(self, delay=.6):
        self.delay = delay
        self.seen = None
        self.attempted = None
        self.deadline = 0.0

    def observe(self, value, now):
        if value != self.seen:
            self.seen = value
            self.deadline = now + self.delay

    def take(self, now):
        if self.seen != self.attempted and now >= self.deadline:
            self.attempted = self.seen
            return self.seen
        return None


def files_under(path):
    if path.is_file():
        yield path
    elif path.is_dir():
        for item in sorted(path.rglob('*')):
            if item.is_file() and '.tmp' not in item.name and not item.name.endswith(('~', '.swp', '.part')):
                yield item


def fingerprint(paths):
    # Poll metadata, not hundreds of MiB of immutable scripture assets on every tick.
    value = hashlib.sha256()
    for root in paths:
        for path in files_under(root):
            try:
                info = path.stat()
            except FileNotFoundError:
                # Editors often save via rename; the next poll observes the replacement.
                continue
            value.update(f'{path}\0{info.st_size}\0{info.st_mtime_ns}\n'.encode())
    return value.hexdigest()


def watched_paths(repo):
    return [repo / p for p in ('app/src/main/java', 'core/src/main/java',
                              'app/src/main/res', 'app/src/main/assets',
                              'app/src/main/AndroidManifest.xml', 'app/build.gradle')] + [TEMPLATES]


def choose_java(requested):
    candidates = [requested, os.environ.get('AARIS_PREVIEW_JAVA_HOME'), os.environ.get('JAVA_HOME')]
    candidates += ['/usr/lib/jvm/java-21-openjdk-amd64', '/usr/lib/jvm/java-21-openjdk-arm64']
    executable = shutil.which('java')
    if executable:
        candidates.append(str(Path(executable).resolve().parents[1]))
    for item in candidates:
        if not item:
            continue
        home = Path(item).resolve()
        java = home / 'bin/java'
        if not java.is_file() or not (home / 'lib/ct.sym').is_file():
            continue
        result = subprocess.run([str(java), '-version'], capture_output=True, text=True)
        found = re.search(r'version "(\d+)', result.stderr + result.stdout)
        if found and int(found[1]) >= 21 and (home / 'lib/libawt_xawt.so').is_file():
            return home, int(found[1])
    raise PreviewError('A full JDK 21 with Linux GUI libraries is required for the interactive '
                       'Robolectric 4.18 path (compilation remains --release 17).\n'
                       'Ubuntu prerequisite: sudo apt-get install openjdk-21-jdk')


def download_pinned(url, target, expected):
    """Publish only verified bytes; one fixed mirror may recover Central throttling."""
    partial = target.with_suffix(target.suffix + '.part')
    try:
        try:
            response = urllib.request.urlopen(url, timeout=60)
        except urllib.error.HTTPError as error:
            if error.code not in (429, 503) or not url.startswith(CENTRAL):
                raise
            error.close()
            say(f'Maven Central returned HTTP {error.code}; trying the fixed mirror once.')
            response = urllib.request.urlopen(CENTRAL_MIRROR + url[len(CENTRAL):], timeout=60)
        with response, partial.open('wb') as output:
            shutil.copyfileobj(response, output, 1024 * 1024)
        if digest(partial) != expected:
            raise PreviewError(f'Checksum mismatch: {target}. Download was not published.')
        partial.replace(target)
    finally:
        partial.unlink(missing_ok=True)


def ensure_libraries(state, repo, legacy_voice=False):
    libs = state / 'cache/libs'
    libs.mkdir(parents=True, exist_ok=True)
    old = repo / 'build/live-ui-simulator/libs'
    artifacts = dict(ARTIFACTS)
    if legacy_voice:
        artifacts.update(LEGACY_VOICE_ARTIFACTS)
    for name, (url, expected) in artifacts.items():
        target = libs / name
        if not target.exists() and (old / name).is_file():
            shutil.copy2(old / name, target)
        if not target.exists():
            say('Downloading pinned standalone dependency: ' + name)
            download_pinned(url, target, expected)
        if digest(target) != expected:
            raise PreviewError(f'Checksum mismatch: {target}. Remove that cache file and retry.')
    for name in ('monitor', 'idling'):
        with zipfile.ZipFile(libs / (name + '.aar')) as archive:
            (libs / (name + '.jar')).write_bytes(archive.read('classes.jar'))
    with zipfile.ZipFile(libs / 'aapt2-linux.jar') as archive:
        (libs / 'aapt2').write_bytes(archive.read('aapt2'))
        (libs / 'aapt2-NOTICE').write_bytes(archive.read('NOTICE'))
    (libs / 'aapt2').chmod(0o755)
    return libs


def port_open(port):
    try:
        with socket.create_connection(('127.0.0.1', port), timeout=.3):
            return True
    except OSError:
        return False


def wait_ready(test, child, log):
    deadline = time.monotonic() + 8
    while time.monotonic() < deadline:
        if child.poll() is not None:
            raise PreviewError(f'Display process exited: {log}\n{tail(log)}')
        if test():
            return
        time.sleep(.1)
    raise PreviewError(f'Display startup timed out: {log}\n{tail(log)}')


def unicode_slot_plan(keymap, modifiers):
    """Free only media-only rows; preserve every text/navigation/modifier mapping."""
    modifier_codes = {int(value, 16) for value in re.findall(r'\(0x([0-9a-fA-F]+)\)', modifiers)}
    commands, empty = [], 0
    for line in keymap.splitlines():
        found = re.fullmatch(r'keycode\s+(\d+)\s*=\s*(.*)', line.strip())
        if not found:
            continue
        code = int(found[1])
        symbols = [value for value in found[2].split() if value != 'NoSymbol']
        if not symbols:
            empty += 1
        elif code not in modifier_codes and all(
                value.startswith('XF86') or re.fullmatch(r'0x1008[0-9a-fA-F]{4}', value)
                for value in symbols):
            commands.append(f'keycode {code} = NoSymbol')
    return commands, empty


def reserve_unicode_slots(state, processes, env, display_number, xvfb):
    # An existing desktop may belong to someone else. Only alter the server just
    # created here, and verify its X lock PID before writing any keyboard map.
    lock = Path('/tmp') / ('.X' + display_number + '-lock')
    if xvfb.poll() is not None or not lock.is_file() or lock.read_text().strip() != str(xvfb.pid):
        raise PreviewError('Cannot confirm ownership of the new Xvfb; its keyboard map was left untouched.')
    command = shutil.which('xmodmap')
    if not command:
        say('For longer multilingual keyboard input, install x11-xserver-utils once (xmodmap).')
        return
    def read_map(flag):
        result = subprocess.run([command, flag], env=env, capture_output=True, text=True, timeout=5)
        if result.returncode:
            raise PreviewError('Cannot inspect the owned Xvfb keyboard map: ' + result.stderr.strip())
        return result.stdout
    before = read_map('-pke')
    modifiers = read_map('-pm')
    plan, free_before = unicode_slot_plan(before, modifiers)
    logs = state / 'desktop'
    (logs / 'keyboard-original.xmodmap').write_text(before)
    if plan:
        mapping = logs / 'unicode-keycodes.xmodmap'
        mapping.write_text('\n'.join(plan) + '\n')
        processes.run([command, mapping], cwd=state, env=env, log=logs / 'keyboard.log')
    after = read_map('-pke')
    (logs / 'keyboard-preview.xmodmap').write_text(after)
    _, free_after = unicode_slot_plan(after, modifiers)
    if plan and free_after <= free_before:
        raise PreviewError('The owned Xvfb discarded its Unicode keyboard mapping. '
                           'Restart it with -noreset so settings survive short-lived X clients.')
    say(f'Owned desktop Unicode key slots: {free_before} → {free_after}; '
        'text, navigation and modifier keys preserved.')


def ensure_desktop(state, processes, display, port, geometry):
    match = re.fullmatch(r':(\d+)(?:\.0)?', display)
    if not match:
        raise PreviewError('Use a local X display such as :99.')
    logs = state / 'desktop'
    logs.mkdir(exist_ok=True)
    x_socket = Path('/tmp/.X11-unix') / ('X' + match[1])
    env = dict(os.environ, DISPLAY=display)
    if not x_socket.exists():
        if not shutil.which('Xvfb'):
            raise PreviewError('Missing Xvfb. Ubuntu prerequisites:\n'
                               'sudo apt-get install xvfb x11vnc novnc websockify openbox')
        # Keep the keyboard map when each short-lived xmodmap client disconnects,
        # including the interval before Openbox and x11vnc become persistent clients.
        child = processes.spawn(['Xvfb', display, '-noreset', '-screen', '0', geometry + 'x24', '-nolisten', 'tcp'],
                                cwd=state, log=logs / 'xvfb.log')
        wait_ready(x_socket.exists, child, logs / 'xvfb.log')
        reserve_unicode_slots(state, processes, env, match[1], child)
        if shutil.which('openbox'):
            processes.spawn(['openbox'], cwd=state, env=env, log=logs / 'openbox.log')
    if port_open(port):
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        try:
            with opener.open(f'http://127.0.0.1:{port}/vnc.html', timeout=3) as response:
                if b'noVNC' not in response.read(100000):
                    raise ValueError('not a noVNC page')
        except Exception as error:
            raise PreviewError(f'Port {port} is occupied by an unrecognized service; left untouched: {error}')
        say(f'Using existing noVNC on {port}; its desktop processes will not be stopped by this command.')
    else:
        assets = Path('/usr/share/novnc')
        if not all(shutil.which(name) for name in ('x11vnc', 'websockify')) or not (assets / 'vnc.html').is_file():
            raise PreviewError('Missing desktop prerequisites. Ubuntu:\n'
                               'sudo apt-get install xvfb x11vnc novnc websockify openbox')
        with socket.socket() as available:
            available.bind(('127.0.0.1', 0))
            vnc_port = available.getsockname()[1]
        child = processes.spawn(['x11vnc', '-display', display, '-localhost', '-rfbport', str(vnc_port),
                                 '-forever', '-shared', '-nopw'], cwd=state, env=env, log=logs / 'x11vnc.log')
        wait_ready(lambda: port_open(vnc_port), child, logs / 'x11vnc.log')
        child = processes.spawn(['websockify', '--web=' + str(assets), f'127.0.0.1:{port}',
                                 f'127.0.0.1:{vnc_port}'], cwd=state, log=logs / 'websockify.log')
        wait_ready(lambda: port_open(port), child, logs / 'websockify.log')
    say(f'Viewer: http://127.0.0.1:{port}/vnc.html?resize=scale&autoconnect=1&reconnect=1&reconnect_delay=1500')
    say('Keep this forwarded port PRIVATE in Codespaces. Raw VNC stays bound to localhost.')
    codespace = os.environ.get('CODESPACE_NAME')
    if codespace and shutil.which('gh'):
        try:
            result = subprocess.run(['gh', 'codespace', 'ports', 'visibility', f'{port}:private',
                                     '--codespace', codespace], capture_output=True, text=True, timeout=15)
            confirmed = result.returncode == 0
        except (OSError, subprocess.TimeoutExpired):
            confirmed = False
        if not confirmed:
            say('Private visibility could not be confirmed automatically; use Ports → Port Visibility → Private.')
        else:
            say(f'Codespace port {port} is private.')


def pack_matches(assets, database, manifest):
    # SQLite files are ignored by git. A checkout can replace a manifest while leaving an older DB.
    try:
        metadata = json.loads((assets / manifest).read_text(encoding='utf-8'))
        return isinstance(metadata, dict) and metadata.get('sqlite_sha256') == digest(assets / database)
    except (OSError, ValueError):
        return False


def ensure_content(repo, state, processes, env):
    assets = repo / 'app/src/main/assets'
    if not (pack_matches(assets, 'quran.sqlite', 'content-manifest.json')
            and pack_matches(assets, 'translations.sqlite', 'translations-manifest.json')):
        say('Building missing or mismatched local Quran/translation assets once.')
        processes.run([sys.executable, 'tools/build_content.py'], cwd=repo, env=env, log=state / 'content.log')
    if not (assets / 'hadith.sqlite').is_file():
        say('Building missing local Hadith assets once.')
        processes.run([sys.executable, 'tools/prepare_open_hadith_data.py'], cwd=repo,
                      env=env, log=state / 'hadith.log')
        processes.run([sys.executable, 'tools/build_hadith.py', '--source', 'build/generated/hadith-source'],
                      cwd=repo, env=env, log=state / 'hadith.log')


def resources(repo, state, libs, processes, env):
    paths = [repo / p for p in ('app/src/main/res', 'app/src/main/assets',
                                'app/src/main/AndroidManifest.xml', 'app/build.gradle')]
    key = fingerprint(paths)
    destination = state / 'cache/resources' / key
    if (destination / 'ready.json').is_file():
        return destination
    destination.parent.mkdir(parents=True, exist_ok=True)
    staging = destination.with_name('.pending-' + uuid.uuid4().hex)
    staging.mkdir()
    try:
        say('Resources/assets changed; compiling one immutable resource package.')
        settings = (repo / 'app/build.gradle').read_text()
        def setting(name, quoted=False):
            pattern = rf"\b{name}\s+'([^']+)'" if quoted else rf'\b{name}\s+(\d+)'
            found = re.search(pattern, settings)
            if not found:
                raise PreviewError('Unsupported dynamic Android setting: ' + name)
            return found[1]
        package = setting('applicationId', True)
        minimum, target = setting('minSdk'), setting('targetSdk')
        android = '{http://schemas.android.com/apk/res/android}'
        ET.register_namespace('android', android[1:-1])
        manifest = ET.parse(repo / 'app/src/main/AndroidManifest.xml')
        manifest.getroot().set('package', package)
        for node in manifest.iter():
            for name, value in list(node.attrib.items()):
                node.set(name, value.replace('${applicationId}', package))
        uses = manifest.getroot().find('uses-sdk')
        if uses is None:
            uses = ET.Element('uses-sdk')
            manifest.getroot().insert(0, uses)
        uses.set(android + 'minSdkVersion', minimum)
        uses.set(android + 'targetSdkVersion', target)
        merged = staging / 'AndroidManifest.xml'
        manifest.write(merged, encoding='utf-8', xml_declaration=True)
        generated = staging / 'java'
        generated.mkdir()
        processes.run([libs / 'aapt2', 'compile', '--dir', repo / 'app/src/main/res',
                       '-o', staging / 'compiled-res.zip'], cwd=repo, env=env, log=staging / 'build.log')
        processes.run([libs / 'aapt2', 'link', '-I', libs / 'android-all.jar', '--manifest', merged,
                       '-A', repo / 'app/src/main/assets', '--java', generated, '-o', staging / 'resources.ap_',
                       '--min-sdk-version', minimum, '--target-sdk-version', target,
                       '-0', 'sqlite', '-0', 'ttf', staging / 'compiled-res.zip'],
                      cwd=repo, env=env, log=staging / 'build.log')
        if fingerprint(paths) != key:
            raise PreviewError('Resources changed while packaging; waiting for the next stable save.')
        (staging / 'ready.json').write_text(json.dumps({'fingerprint': key, 'package': package}) + '\n')
        staging.replace(destination)
        return destination
    finally:
        if staging.exists():
            shutil.rmtree(staging)


def prepare_generation(repo, state, libs, processes, env, maven, maven_extra, java):
    resource = resources(repo, state, libs, processes, env)
    generation = state / 'generations' / (str(time.time_ns()) + '-' + uuid.uuid4().hex[:8])
    sources = generation / 'src/test/java'
    sources.mkdir(parents=True)
    (generation / 'libs').symlink_to(libs, target_is_directory=True)
    shutil.copy2(TEMPLATES / 'pom.xml', generation / 'pom.xml')
    hashes = {}
    for root in (repo / 'app/src/main/java', repo / 'core/src/main/java'):
        for source in sorted(root.rglob('*.java')):
            target = sources / source.relative_to(root)
            target.parent.mkdir(parents=True, exist_ok=True)
            data = source.read_bytes()
            target.write_bytes(data)
            hashes[str(source.relative_to(repo))] = hashlib.sha256(data).hexdigest()
    for source in (resource / 'java').rglob('*.java'):
        target = sources / source.relative_to(resource / 'java')
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(source, target)
    for template in TEMPLATES.glob('*.java'):
        shutil.copy2(template, sources / 'com/aaris/quran' / template.name)
    config = generation / 'src/test/resources/com/android/tools/test_config.properties'
    config.parent.mkdir(parents=True)
    package = json.loads((resource / 'ready.json').read_text())['package']
    config.write_text(f'android_merged_manifest={resource / "AndroidManifest.xml"}\n'
                      f'android_custom_package={package}\nandroid_resource_apk={resource / "resources.ap_"}\n')
    (generation / 'inputs.json').write_text(json.dumps({'java': hashes, 'resource': str(resource)}, indent=2) + '\n')
    say('Compiling changed Java snapshot; current preview remains open.')
    processes.run([maven, '-B', '-ntp', *maven_extra, '-f', generation / 'pom.xml', '-DskipTests',
                   'test-compile', 'org.apache.maven.plugins:maven-dependency-plugin:3.8.1:build-classpath',
                   '-Dmdep.includeScope=test', '-Dmdep.outputFile=' + str(generation / 'classpath.txt')],
                  cwd=repo, env=env, log=generation / 'compile.log')
    classpath = str(generation / 'target/test-classes') + os.pathsep + (generation / 'classpath.txt').read_text().strip()
    command = [str(java), *JAVA_ARGS, '-Drobolectric.dependency.repo.url=' + CENTRAL.rstrip('/'),
               '-Drobolectric.dependency.dir=' + str(libs),
               '-Daaris.simulator.output=' + str(generation / 'output'), '-cp', classpath,
               'com.aaris.quran.PreviewMain']
    return Launch(command, generation, env, generation / 'preview.log')


def prune(state, current):
    generations = sorted((state / 'generations').glob('*'), reverse=True)
    keep = set(generations[:2])
    if current:
        keep.add(current.cwd)
    referenced = set()
    for generation in generations:
        if generation not in keep:
            shutil.rmtree(generation)
        elif (generation / 'inputs.json').is_file():
            referenced.add(Path(json.loads((generation / 'inputs.json').read_text())['resource']))
    for resource in (state / 'cache/resources').glob('*'):
        if resource.is_dir() and resource not in referenced:
            shutil.rmtree(resource)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=ROOT)
    parser.add_argument('--state-dir', type=Path)
    parser.add_argument('--display', default=os.environ.get('DISPLAY', ':99'))
    parser.add_argument('--geometry', default='520x1000', help='New desktop WIDTHxHEIGHT; existing displays are reused.')
    parser.add_argument('--port', type=int, default=6080)
    parser.add_argument('--java-home')
    parser.add_argument('--maven', default=shutil.which('mvn'))
    parser.add_argument('--maven-settings', type=Path)
    parser.add_argument('--maven-repo', type=Path)
    parser.add_argument('--watch', action='store_true', default=True, help='Watch edits (default).')
    parser.add_argument('--no-watch', dest='watch', action='store_false')
    parser.add_argument('--check-layout', action='store_true', help='Compile and run native layout regressions, without opening a desktop.')
    parser.add_argument('--check-input', action='store_true', help='Compile and run host keyboard/input regressions, without opening a desktop.')
    parser.add_argument('--check-lifecycle', action='store_true', help='Compile and run microphone lifecycle and native reader-follow regressions, without opening a desktop.')
    parser.add_argument('--check-voice-recovery', action='store_true', help='Run microphone recovery and voice dispatch regressions, without opening a desktop.')
    parser.add_argument('--check-snippets', action='store_true', help='Compile and run Hadith snippet/source regressions, without opening a desktop.')
    parser.add_argument('--check-search', action='store_true', help='Run exact-reference, progressive-source and stale-search UI regressions, without opening a desktop.')
    parser.add_argument('--check-downloads', action='store_true', help='Run download progress, HTTP resume, cancellation and actual download UI regressions.')
    parser.add_argument('--check-audio', action='store_true', help='Run audio resource, focus, stale callback and microphone handoff regressions.')
    parser.add_argument('--check-storage', action='store_true', help='Run backup round-trip, validation and restore cancellation regressions.')
    parser.add_argument('--check-startup-state', action='store_true', help='Run cold startup, repeated Activity recreation and pending picker/navigation state regressions.')
    parser.add_argument('--search-soak-seconds', type=int, help='Run the actual search UI continuously for 0–14400 real seconds; 0 runs one complete scenario matrix. No desktop is opened.')
    parser.add_argument('--voice-soak-seconds', type=int, help='Exercise the actual voice controller, reader and search for 0–14400 real seconds; 0 runs one matrix. Speech-provider callbacks are simulated, not microphone audio.')
    args = parser.parse_args()
    if args.search_soak_seconds is not None and not 0 <= args.search_soak_seconds <= 14400:
        parser.error('--search-soak-seconds must be between 0 and 14400')
    if args.voice_soak_seconds is not None and not 0 <= args.voice_soak_seconds <= 14400:
        parser.error('--voice-soak-seconds must be between 0 and 14400')
    if not re.fullmatch(r'\d{2,4}x\d{2,4}', args.geometry):
        parser.error('--geometry must be WIDTHxHEIGHT, such as 520x1000')
    check_mode = any((args.check_layout, args.check_input, args.check_lifecycle,
                      args.check_voice_recovery, args.check_snippets, args.check_search,
                      args.check_downloads, args.check_audio, args.check_storage, args.check_startup_state,
                      args.search_soak_seconds is not None, args.voice_soak_seconds is not None))
    repo = args.repo.resolve()
    state = (args.state_dir or repo / 'build/live-preview').resolve()
    state.mkdir(parents=True, exist_ok=True)
    processes = OwnedProcesses()
    with (state / 'watch.lock').open('a+') as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise PreviewError('A preview command already owns this workspace. Use its terminal; stop it with Ctrl+C.')
        try:
            if not args.maven:
                raise PreviewError('Maven is required. Ubuntu prerequisite: sudo apt-get install maven')
            home, version = choose_java(args.java_home)
            env = dict(os.environ, JAVA_HOME=str(home), DISPLAY=args.display,
                       PATH=str(home / 'bin') + os.pathsep + os.environ.get('PATH', ''))
            if version >= 24:
                JAVA_ARGS.append('--enable-native-access=ALL-UNNAMED')
            say(f'Interactive runtime: JDK {version}; Java source compilation: release 17.')
            if not check_mode:
                ensure_desktop(state, processes, args.display, args.port, args.geometry)
            libs = ensure_libraries(state, repo, legacy_voice=args.check_voice_recovery)
            ensure_content(repo, state, processes, env)
            extra = []
            if args.maven_settings:
                extra += ['-s', str(args.maven_settings.resolve())]
            if args.maven_repo:
                extra += ['-Dmaven.repo.local=' + str(args.maven_repo.resolve())]
            if check_mode:
                launch = prepare_generation(repo, state, libs, processes, env,
                                            args.maven, extra, home / 'bin/java')
                checks = []
                if args.check_layout:
                    checks.append('com.aaris.quran.VoiceDockLayoutTest')
                if args.check_input:
                    checks.append('com.aaris.quran.PreviewKeyboardTest')
                if args.check_lifecycle:
                    checks.append('com.aaris.quran.VoiceLifecycleTest')
                    checks.append('com.aaris.quran.ReaderFollowTest')
                if args.check_voice_recovery:
                    checks.append('com.aaris.quran.VoiceLegacyCompatibilityTest')
                    checks.append('com.aaris.quran.ColdRecitationIndexTest')
                    checks.append('com.aaris.quran.VoiceResultCandidatesTest')
                    checks.append('com.aaris.quran.VoiceRecoveryTest')
                    checks.append('com.aaris.quran.VoiceDispatchTest')
                if args.check_snippets:
                    checks.append('com.aaris.quran.HadithSnippetTest')
                if args.check_search:
                    checks.append('com.aaris.quran.SmartSearchUiTest')
                    checks.append('com.aaris.quran.SearchPaginationTest')
                if args.check_downloads:
                    checks.append('com.aaris.quran.DownloadLifecycleTest')
                    checks.append('com.aaris.quran.DownloadUiTest')
                if args.check_audio:
                    checks.append('com.aaris.quran.AudioLifecycleTest')
                    checks.append('com.aaris.quran.TranslationSpeechTest')
                if args.check_storage:
                    checks.append('com.aaris.quran.StorageLifecycleTest')
                if args.check_startup_state:
                    checks.append('com.aaris.quran.StartupStateTest')
                if args.check_search or args.search_soak_seconds is not None:
                    checks.append('com.aaris.quran.SearchSoakTest')
                if args.voice_soak_seconds is not None:
                    checks.append('com.aaris.quran.VoiceSoakTest')
                # Each class gets a fresh JVM: Android native resources and temporary copied
                # source packs from one test family must not accumulate across the whole suite.
                summary = []
                for check in checks:
                    name = check.rsplit('.', 1)[-1]
                    soak = ['-Daaris.search.soak.seconds=' + str(args.search_soak_seconds or 0)] if name == 'SearchSoakTest' else []
                    if name == 'VoiceSoakTest':
                        soak = ['-Daaris.voice.soak.seconds=' + str(args.voice_soak_seconds or 0)]
                    command = launch.command[:-1] + soak + ['org.junit.runner.JUnitCore', check]
                    if name == 'VoiceLegacyCompatibilityTest':
                        # Keep the actual API33 framework on both sides of the sandbox.
                        # The test asserts newer optional speech classes are truly absent.
                        at = command.index('-cp') + 1
                        command[at] = os.pathsep.join(str(libs / LEGACY_VOICE_HOST_JAR)
                            if Path(part).name == 'android-all.jar' else part
                            for part in command[at].split(os.pathsep))
                        command = ['-Xmx384m' if part.startswith('-Xmx') else part for part in command]
                    log = launch.cwd / ('native-' + name + '.log')
                    processes.run(command, cwd=launch.cwd, env=launch.env, log=log,
                                  stream=(name == 'SearchSoakTest' and bool(args.search_soak_seconds))
                                      or (name == 'VoiceSoakTest' and bool(args.voice_soak_seconds)))
                    summary.append(name + '\n' + tail(log))
                    say(name + ' passed.\n' + tail(log))
                (launch.cwd / 'native-check.log').write_text('\n\n'.join(summary) + '\n')
                say('All selected native preview regressions passed.')
                say('Snapshots: ' + str(launch.cwd / 'output'))
                return 0
            session = LiveSession(processes)
            debounce = Debouncer()
            paths = watched_paths(repo)
            reported_exit = None
            say('Watching actual app/core Java, resources, manifest and packaged assets. Ctrl+C stops owned processes.')
            while True:
                now = time.monotonic()
                snapshot = fingerprint(paths)
                debounce.observe(snapshot, now)
                expected = debounce.take(now)
                if expected is not None:
                    session.rebuild(lambda: prepare_generation(repo, state, libs, processes, env,
                                                               args.maven, extra, home / 'bin/java'),
                                    lambda: fingerprint(paths) == expected)
                    prune(state, session.current)
                    if not args.watch and session.child is None:
                        return 1
                if session.child and session.child.poll() is not None and reported_exit != session.child.pid:
                    reported_exit = session.child.pid
                    say(f'Preview exited ({session.child.returncode}).\n{tail(session.current.log)}')
                    if not args.watch:
                        return session.child.returncode
                if not args.watch and session.child:
                    return session.child.wait()
                time.sleep(.2)
        finally:
            processes.close()


if __name__ == '__main__':
    def interrupted(*_):
        raise KeyboardInterrupt
    signal.signal(signal.SIGTERM, interrupted)
    try:
        sys.exit(main() or 0)
    except KeyboardInterrupt:
        say('Stopped owned preview processes; reused desktop services were left running.')
        sys.exit(130)
    except (PreviewError, OSError, subprocess.SubprocessError) as error:
        say(error)
        sys.exit(1)
