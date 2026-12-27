#!/usr/bin/env python3
"""Host-only architecture checks and extracted watchdog fault injection, not Android rendering."""
from pathlib import Path
import subprocess, tempfile
ROOT = Path(__file__).resolve().parents[1]
source = (ROOT/'src/org/localledger/module/CapsuleMain.java').read_text()
notifier = (ROOT/'src/org/localledger/module/Notifier.java').read_text()
checks = 0

def check(value, label):
    global checks
    checks += 1
    assert value, label

check('args.length != 6' in source and 'CapsuleNotice.valid(args[0])' in source
      and 'args[1].matches("[AWN]")' in source
      and 'args[4].matches("[A-Za-z0-9_-]{0,120}")' in source
      and 'args[5].matches("[PT]")' in source, 'renderer input whitelist')
check('final String label = CapsuleNotice.text(args[0], args[1], cents);' in source,
      'only whitelisted mode/channel/amount reach the capsule label')
check('CapsulePainter.draw(canvas, box[2], box[3], statusBar, metrics.density, label, icon)' in source,
      'Canvas draws the static whitelisted capsule')
check('verdictWritten.compareAndSet(false, true)' in source, 'terminal result written at most once')
check('private static synchronized void write' not in source, 'result path does not hold class monitor')
check('"org.localledger.module.CapsuleMain", mode, icon, Long.toString(cents),' in notifier,
      'child receives only whitelisted fields')
# A child killed between write and delete leaves one one-shot verdict behind; without a sweep
# the root-only data directory would accumulate them forever.
check('sweepStaleResults(data)' in notifier and 'name.startsWith("capsule-")' in notifier,
      'dead verdict files are swept before a new attempt')
start = source.index('Thread watchdog = new Thread(() -> {') + len('Thread watchdog = new Thread(() -> {')
end = source.index('}, "localledger-layer-watchdog");', start)
body = source[start:end]
check('write(' not in body and 'cleanup(' not in body and 'synchronized' not in body, 'hard stop never waits on diagnostics/cleanup')
check('killProcess' in body and 'Runtime.getRuntime().halt' in body, 'hard stop avoids shutdown hooks')
# Compile the actual watchdog body against a host Process stub. Hold the monitor and emulate
# a stuck filesystem writer; killProcess is replaced by an immediate, identifiable halt.
with tempfile.TemporaryDirectory(prefix='capsule-watchdog-') as tmp:
    path = Path(tmp)
    stub = path/'android/os/Process.java'
    stub.parent.mkdir(parents=True)
    stub.write_text('package android.os; public final class Process { public static int myPid(){return 1;} public static void killProcess(int pid){Runtime.getRuntime().halt(73);} }')
    harness = path/'WatchdogHarness.java'
    harness.write_text('public class WatchdogHarness { static synchronized void write(String text) { try { Thread.sleep(60000L); } catch(Exception ignored){} } public static void main(String[] args) throws Exception { java.util.concurrent.CountDownLatch held = new java.util.concurrent.CountDownLatch(1); Thread blocker = new Thread(() -> { synchronized(WatchdogHarness.class) { held.countDown(); write("stuck fsync"); } }); blocker.setDaemon(true); blocker.start(); held.await(); Thread watchdog = new Thread(() -> {' + body.replace('14000L', '30L') + '}); watchdog.start(); Thread.sleep(5000L); } }')
    subprocess.run(['javac', '--release', '8', '-d', tmp, str(stub), str(harness)], check=True)
    result = subprocess.run(['java', '-cp', tmp, 'WatchdogHarness'], timeout=3)
    check(result.returncode == 73, 'watchdog exits despite held monitor/stuck writer')
print('Capsule isolation checks:', checks, 'passed (host stub; no Android visibility test)')
