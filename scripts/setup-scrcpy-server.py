#!/usr/bin/env python3
"""Rebuild Unity's pinned scrcpy server with the Android 17 desktop backport."""
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
SOURCE_SHA256 = 'a24b996ac23d0f674d3237c00b39a97829d8acbe9e1657a6c216fd51ea488ee5'
PATCH_SHA256 = 'f4764ddfaf0a1f4496c6587c99cd9121444c3f5a9dbb6bfd848d502c14e21665'
SERVER_SHA256 = 'bd5bddb41d7519374d63530e23a7bf428edd76fd7a0ac9bc4670524babcc181e'


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    cache = ROOT / '.tools/scrcpy-source'
    cache.mkdir(parents=True, exist_ok=True)
    archive = cache / 'scrcpy-v5.0.1.tar.gz'
    if not archive.is_file():
        url = 'https://codeload.github.com/Genymobile/scrcpy/tar.gz/refs/tags/v5.0.1'
        with urllib.request.urlopen(url, timeout=60) as response:
            archive.write_bytes(response.read(32 * 1024 * 1024))
    if digest(archive) != SOURCE_SHA256:
        raise SystemExit('scrcpy source checksum mismatch')
    patch = ROOT / 'third_party/scrcpy/android17-desktop.patch'
    if digest(patch) != PATCH_SHA256:
        raise SystemExit('scrcpy desktop patch checksum mismatch')
    env = os.environ.copy()
    env.setdefault('ANDROID_HOME', str(ROOT / '.tools/android-sdk'))
    env.setdefault('JAVA_HOME', str(ROOT / '.tools/jdk21'))
    env['PATH'] = str(Path(env['JAVA_HOME']) / 'bin') + os.pathsep + env['PATH']
    env['ANDROID_PLATFORM'] = '37.0'
    env['ANDROID_BUILD_TOOLS'] = '37.0.0'
    with tempfile.TemporaryDirectory(dir=cache) as temporary:
        work = Path(temporary)
        with tarfile.open(archive) as source:
            source.extractall(work, filter='data')
        source = work / 'scrcpy-5.0.1'
        subprocess.run(['patch', '--batch', '--fuzz=0', '-p1', '-i', str(patch)], cwd=source, check=True)
        env['BUILD_DIR'] = str(work / 'build')
        subprocess.run(['bash', str(source / 'server/build_without_gradle.sh')], cwd=source, env=env, check=True)
        server = work / 'build/scrcpy-server'
        if digest(server) != SERVER_SHA256:
            raise SystemExit('Built scrcpy server checksum mismatch; verify the documented toolchain')
        destination = ROOT / 'app/src/main/assets/scrcpy/server.jar'
        shutil.copyfile(server, destination)
        print('Built server SHA256:', digest(destination))


if __name__ == '__main__':
    main()
