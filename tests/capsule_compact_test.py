#!/usr/bin/env python3
"""rc60 static capsule source constraints and dwell-body fault injection; no device rendering."""
from pathlib import Path
import subprocess, tempfile
ROOT = Path(__file__).resolve().parents[1]
source = (ROOT/'src/org/localledger/module/CapsuleMain.java').read_text()
painter = (ROOT/'src/org/localledger/module/CapsulePainter.java').read_text()
layout = (ROOT/'src/org/localledger/module/CapsuleLayout.java').read_text()
css = (ROOT/'module/webroot/style.css').read_text()
html = (ROOT/'module/webroot/index.html').read_text()
checks = 0
def check(value, label):
 global checks
 checks += 1
 assert value, label
check('DISPLAY_MILLIS = 3500L' in layout, 'static capsule rests 3.5 seconds')
check('return new int[]{0, 0, screenWidth, screenHeight}' in layout, 'layer covers the full display')
check('CapsulePainter.draw(canvas, box[2], box[3], statusBar, metrics.density, label, icon)' in source,
      'the only frame is a static capsule through CapsulePainter')
check(source.count('CapsulePainter.draw(') == 1, 'exactly one draw call — no per-frame loop')
check('postDelayed' in source, 'a lightweight dwell check keeps the process alive')
check('ReceiptView' not in source and 'elapsed / 1000f' not in source,
      'no receipt frame animation remains in the renderer')
# rc60: the capsule artwork itself is static — one clear, one round rect, the two channel badges.
check('drawRoundRect' in painter and '0xF0222428' in painter, 'dark pill background is drawn')
check('0xFF1677FF' in painter and '0xFF07C160' in painter, 'alipay blue and wechat green badges')
check('"支"' in painter and 'drawCircle' in painter, 'alipay glyph and wechat bubbles are drawn')
check('Math.round(26f * density)' in painter, 'pill height stays the classic 26dp')
check('Math.max(statusBarHeight' in painter, 'pill sits below the status bar')
check('PorterDuff.Mode.CLEAR' in painter, 'buffer is cleared before the single draw')
check('已消费' not in painter and 'CapsuleNotice.text' not in painter,
      'the painter never assembles text itself — only the whitelisted label reaches it')
# The dwell deadline must not touch Binder/files/locks; the renderer still arms it before result I/O.
start = source.index('Thread dwellTimer = new Thread(() -> {') + len('Thread dwellTimer = new Thread(() -> {')
end = source.index('}, "localledger-capsule-dwell");', start)
body = source[start:end]
check(all(x not in body for x in ('write(', 'cleanup(', 'gate.', 'synchronized')), 'deadline has no Binder, file or layer locks')
armed = source.index('dwellTimer.start();')
check(armed < source.index('if (!gate.allowed()', armed) < source.index('write("SHOWN', armed), 'deadline armed before post-commit Binder and result I/O')
check('--bg:#fff;' in css and 'color-scheme:only light' in css, 'pure white page')
check('@media(prefers-color-scheme:dark)' not in css, 'dark theme cannot override white')
check('<meta name="theme-color" content="#ffffff">' in html, 'white theme hint')
with tempfile.TemporaryDirectory(prefix='capsule-dwell-') as td:
 p = Path(td); stub = p/'android/os/Process.java'; stub.parent.mkdir(parents=True)
 stub.write_text('package android.os; public final class Process { public static int myPid(){return 1;} public static void killProcess(int pid){Runtime.getRuntime().halt(73);} }')
 clock = p/'SystemClock.java'
 clock.write_text('public final class SystemClock { public static long elapsedRealtime(){return System.nanoTime()/1000000L;} }')
 harness = p/'DwellHarness.java'
 harness.write_text('public class DwellHarness { public static void main(String[] a) throws Exception { final long expiry = SystemClock.elapsedRealtime()+80L; Thread dwellTimer=new Thread(() -> {' + body + '}); dwellTimer.setDaemon(true); dwellTimer.start(); synchronized(DwellHarness.class){Thread.sleep(10000L);} } }')
 subprocess.run(['javac','--release','8','-d',td,str(stub),str(clock),str(harness)],check=True)
 result = subprocess.run(['java','-cp',td,'DwellHarness'],timeout=3)
 check(result.returncode == 73, 'actual dwell body terminates despite blocked main thread (scaled host timing)')
print('Capsule compact checks:',checks,'passed (host stub, no device visibility/timing claim)')
