#!/usr/bin/env python3
"""Build the LocalLedger KernelSU/SukiSU module ZIP.

The previous script hard-coded <workspace> so nobody but its
author could rebuild the module (and the shipped archive ended up without the DEX payload).
This version auto-detects a normal Android SDK and refuses to emit a ZIP that does not
contain a non-empty ledger.jar.
"""
import argparse
import hashlib
import os
import pathlib
import shutil
import subprocess
import sys
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent
BUILD = ROOT / '.build'
OUT = ROOT / 'dist'
MOD = ROOT / 'module'
VERSION = '1.0.0-rc61'
MIN_API = 34

SOURCES = [
    'src/org/localledger/autobook/PaymentParser.java',
    'src/org/localledger/autobook/ScreenCollector.java',
    'src/org/localledger/autobook/ListRecency.java',
    'src/org/localledger/autobook/NotificationReceipt.java',
    'src/org/localledger/module/DiagnosticCodes.java',
    'src/org/localledger/module/SafeCollector.java',
    'src/org/localledger/module/SessionGate.java',
    'src/org/localledger/module/SafeFiles.java',
    'src/org/localledger/module/Csv.java',
    'src/org/localledger/module/Ledger.java',
    'src/org/localledger/module/LedgerInitException.java',
    'src/org/localledger/module/LedgerStore.java',
    'src/org/localledger/module/FileLedgerStore.java',
    'src/org/localledger/module/Stores.java',
    'src/org/localledger/module/Notifier.java',
    'src/org/localledger/module/CapsuleMain.java',
    'src/org/localledger/module/CapsuleWarm.java',
    'src/org/localledger/module/CapsulePainter.java',
    'src/org/localledger/module/HeadlessFonts.java',
    'src/org/localledger/module/CapsuleProtocol.java',
    'src/org/localledger/module/CapsuleLayout.java',
    'src/org/localledger/module/CapsuleNotice.java',
    'src/org/localledger/autobook/NotifyText.java',
    'src/org/localledger/module/RootMain.java',
]

REQUIRED_IN_ZIP = (
    'module.prop', 'customize.sh', 'control.sh', 'service.sh', 'uninstall.sh',
    'ledger.jar', 'webroot/index.html', 'webroot/app.js', 'webroot/style.css',
)


def fail(message):
    print('ERROR: ' + message, file=sys.stderr)
    raise SystemExit(1)


def sdk_roots():
    for key in ('ANDROID_HOME', 'ANDROID_SDK_ROOT'):
        value = os.environ.get(key)
        if value:
            yield pathlib.Path(value)
    yield pathlib.Path('/opt/android-sdk')
    yield pathlib.Path.home() / 'Android' / 'Sdk'


def find_android_jar(explicit):
    if explicit:
        jar = pathlib.Path(explicit)
        if jar.is_file():
            return jar
        fail('android.jar not found: ' + str(jar))
    env = os.environ.get('ANDROID_JAR')
    if env and pathlib.Path(env).is_file():
        return pathlib.Path(env)
    seen = set()
    for root in sdk_roots():
        platforms = root / 'platforms'
        if not platforms.is_dir():
            continue
        for platform in sorted(platforms.iterdir(), reverse=True):
            jar = platform / 'android.jar'
            if jar.is_file() and str(jar) not in seen:
                seen.add(str(jar))
                return jar
    fail('android.jar not found; set ANDROID_JAR or ANDROID_HOME')


def find_d8(explicit):
    if explicit:
        tool = pathlib.Path(explicit)
        if tool.is_file():
            return tool
        fail('d8 not found: ' + str(tool))
    env = os.environ.get('D8')
    if env and pathlib.Path(env).is_file():
        return pathlib.Path(env)
    for root in sdk_roots():
        build_tools = root / 'build-tools'
        if not build_tools.is_dir():
            continue
        for version in sorted(build_tools.iterdir(), reverse=True):
            for name in ('d8', 'd8.bat'):
                tool = version / name
                if tool.is_file() and (name.endswith('.bat') or os.access(str(tool), os.X_OK)):
                    return tool
    fail('d8 not found; set D8 or install Android build-tools')


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--android-jar', help='path to android.jar')
    parser.add_argument('--d8', help='path to d8')
    args = parser.parse_args()

    android_jar = find_android_jar(args.android_jar)
    d8 = find_d8(args.d8)
    print('android.jar:', android_jar)
    print('d8:', d8)

    for directory in (BUILD, OUT):
        if directory.exists():
            shutil.rmtree(directory)
    BUILD.mkdir()
    OUT.mkdir()
    classes = BUILD / 'classes'
    classes.mkdir()

    java_sources = [str(ROOT / item) for item in SOURCES]
    for source in java_sources:
        if not pathlib.Path(source).is_file():
            fail('missing source: ' + source)
    subprocess.run(
        ['javac', '--release', '8', '-encoding', 'UTF-8', '-Xlint:-options',
         '-cp', str(android_jar), '-d', str(classes)] + java_sources,
        check=True)

    jar = BUILD / 'classes.jar'
    with zipfile.ZipFile(jar, 'w', zipfile.ZIP_DEFLATED) as archive:
        for item in sorted(classes.rglob('*.class')):
            archive.write(item, item.relative_to(classes).as_posix())

    dex_dir = BUILD / 'dex'
    dex_dir.mkdir()
    subprocess.run(
        [str(d8), '--release', '--min-api', str(MIN_API), '--lib', str(android_jar),
         '--output', str(dex_dir), str(jar)],
        check=True)
    dex_files = sorted(dex_dir.glob('*.dex'))
    if not dex_files:
        fail('d8 produced no dex payload')

    payload = MOD / 'ledger.jar'
    with zipfile.ZipFile(payload, 'w', zipfile.ZIP_DEFLATED) as archive:
        for item in dex_files:
            info = zipfile.ZipInfo(item.name, (2026, 12, 2, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o100644 << 16
            archive.writestr(info, item.read_bytes())
    if payload.stat().st_size <= 0:
        fail('ledger.jar is empty')

    for script in MOD.glob('*.sh'):
        script.chmod(0o755)

    module = OUT / ('LocalLedger-PureModule-v' + VERSION + '.zip')
    with zipfile.ZipFile(module, 'w', zipfile.ZIP_DEFLATED, compresslevel=9) as archive:
        for item in sorted(MOD.rglob('*')):
            if not item.is_file():
                continue
            rel = item.relative_to(MOD).as_posix()
            info = zipfile.ZipInfo(rel, (2026, 12, 2, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = (0o100755 if item.suffix == '.sh' else 0o100644) << 16
            archive.writestr(info, item.read_bytes())

    with zipfile.ZipFile(module) as archive:
        names = set(archive.namelist())
        missing = [item for item in REQUIRED_IN_ZIP if item not in names]
        if missing:
            fail('module zip is missing: ' + ', '.join(missing))
        if archive.getinfo('ledger.jar').file_size <= 0:
            fail('module zip contains an empty ledger.jar')

    print('BUILT', module)
    print('SHA256', hashlib.sha256(module.read_bytes()).hexdigest())


if __name__ == '__main__':
    main()
