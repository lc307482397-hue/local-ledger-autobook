#!/usr/bin/env python3
"""Build/sign the small, offline companion APK without Gradle or network access."""
import os, pathlib, secrets, shutil, subprocess, zipfile, sys
ROOT = pathlib.Path(__file__).resolve().parent
APP = ROOT / 'companion-app'
BUILD = ROOT / '.build' / 'companion'
OUT = ROOT / 'dist'
AAPT2 = os.environ.get('AAPT2', 'aapt2')
def _find_android_jar():
    env = os.environ.get('ANDROID_JAR')
    if env:
        return pathlib.Path(env)
    for key in ('ANDROID_HOME', 'ANDROID_SDK_ROOT'):
        root = os.environ.get(key)
        if root:
            jars = sorted(pathlib.Path(root).glob('platforms/*/android.jar'), reverse=True)
            if jars:
                return jars[0]
    for root in ('/opt/android-sdk', str(pathlib.Path.home() / 'Android' / 'Sdk')):
        jars = sorted(pathlib.Path(root).glob('platforms/*/android.jar'), reverse=True)
        if jars:
            return jars[0]
    return pathlib.Path('android.jar')
SDK = _find_android_jar()
def _find_d8():
    env = os.environ.get('D8')
    if env:
        return pathlib.Path(env)
    for key in ('ANDROID_HOME', 'ANDROID_SDK_ROOT'):
        root = os.environ.get(key)
        if root:
            tools = sorted(pathlib.Path(root).glob('build-tools/*/d8'), reverse=True)
            if tools:
                return tools[0]
    for root in ('/opt/android-sdk', str(pathlib.Path.home() / 'Android' / 'Sdk')):
        tools = sorted(pathlib.Path(root).glob('build-tools/*/d8'), reverse=True)
        if tools:
            return tools[0]
    return pathlib.Path('d8')
D8 = _find_d8()

def require(cmd):
    from shutil import which
    if not which(cmd): raise SystemExit('Missing build tool: ' + cmd)
for tool in ('javac','keytool','apksigner','python3'):
    require(tool)
if not SDK.is_file(): raise SystemExit('android.jar missing; set ANDROID_JAR or ANDROID_HOME (tried: ' + str(SDK) + ')')
if not D8.is_file(): raise SystemExit('d8 missing; set D8 or ANDROID_HOME (tried: ' + str(D8) + ')')
if BUILD.exists(): shutil.rmtree(BUILD)
BUILD.mkdir(parents=True)
OUT.mkdir(exist_ok=True)
gen = BUILD / 'gen'; classes = BUILD / 'classes'; dex = BUILD / 'dex'
for d in (gen, classes, dex): d.mkdir()
manifest = APP / 'AndroidManifest.xml'
subprocess.run([AAPT2,'compile','-o',str(BUILD/'compiled-res.zip'),'--dir',str(APP/'res')],check=True)
subprocess.run([AAPT2,'link','-I',str(SDK),'--manifest',str(manifest),'-o',str(BUILD/'resources.apk'),'--java',str(gen),str(BUILD/'compiled-res.zip')],check=True)
sources = sorted((APP/'src').rglob('*.java')) + sorted(gen.rglob('*.java'))
subprocess.run(['javac','--release','8','-encoding','UTF-8','-Xlint:-options','-cp',str(SDK),'-d',str(classes)] + [str(x) for x in sources],check=True)
jar = BUILD/'classes.jar'
with zipfile.ZipFile(jar,'w',zipfile.ZIP_DEFLATED) as z:
    for f in classes.rglob('*.class'): z.write(f,f.relative_to(classes).as_posix())
subprocess.run([str(D8),'--release','--min-api','23','--lib',str(SDK),'--output',str(dex),str(jar)],check=True)
base = BUILD/'unsigned.apk'
shutil.copy2(BUILD/'resources.apk',base)
with zipfile.ZipFile(base,'a',zipfile.ZIP_DEFLATED) as z:
    z.write(dex/'classes.dex','classes.dex')
keystore = ROOT/'.build'/'companion-signing.jks'
passfile = ROOT/'.build'/'companion-signing.pass'
keystore.parent.mkdir(exist_ok=True)
if not keystore.exists():
    password = secrets.token_urlsafe(32)
    passfile.write_text(password,encoding='utf-8')
    passfile.chmod(0o600)
    subprocess.run(['keytool','-genkeypair','-v','-keystore',str(keystore),'-storepass',password,'-keypass',password,'-alias','autobook','-keyalg','RSA','-keysize','2048','-validity','10000','-dname','CN=Automatic Bookkeeping Local App'],check=True,stdout=subprocess.DEVNULL)
else:
    if not passfile.exists(): raise SystemExit('Signing key exists but passphrase file is missing')
    password = passfile.read_text(encoding='utf-8').strip()
apk = OUT/'AutoBookkeeping-Companion-v1.0.0.apk'
if apk.exists(): apk.unlink()
subprocess.run(['apksigner','sign','--ks',str(keystore),'--ks-key-alias','autobook','--ks-pass','pass:'+password,'--key-pass','pass:'+password,'--out',str(apk),str(base)],check=True)
subprocess.run(['apksigner','verify','--verbose',str(apk)],check=True)
print('BUILT',apk,'size',apk.stat().st_size)
