#!/usr/bin/env python3
"""rc59 warm standby renderer: source-contract checks only, no Android rendering or timing claim."""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
warm = (ROOT / 'src/org/localledger/module/CapsuleWarm.java').read_text()
notifier = (ROOT / 'src/org/localledger/module/Notifier.java').read_text()
painter = (ROOT / 'src/org/localledger/module/CapsulePainter.java').read_text()
build = (ROOT / 'build.py').read_text()
checks = 0


def check(value, label):
    global checks
    checks += 1
    assert value, label


# ---- the standby renderer only ever accepts the same whitelisted fields as the cold one ----
check('parts.length != 7' in warm and '"SHOW".equals(parts[0])' in warm
      and 'CapsuleNotice.valid(mode)' in warm and 'icon.matches("[AWN]")' in warm
      and 'centsText.matches("\\\\d{1,10}")' in warm
      and 'merchant.matches("[A-Za-z0-9_-]{0,120}")' in warm and 'kind.matches("[PT]")' in warm
      and 'capsule-[a-f0-9-]{36}\\\\.result' in warm,
      'standby renderer input whitelist')
check('final String label = CapsuleNotice.text(mode, icon, cents);' in warm,
      'only whitelisted fields reach the capsule label')
# ---- it keeps the layer hidden between payments and re-arms the buffer commit per show ----
check('setHidden(true)' in warm and 'tx.setVisibility(layer, false).apply()' in warm,
      'layer stays hidden until a payment and is hidden again after the dwell')
check(warm.count('syncNextTransaction') == 1 and 'invoke(queue, true, buffer)' in warm,
      'buffer commit is armed for every show, not only the first')
check('if (!gate.allowed()) {' in warm and 'display.getRotation() != rotation' in warm,
      'every show re-checks the screen gate and rotation')
check('"SHOWN ROOT_SURFACE_BUFFER_COMMITTED"' in warm and '"SKIPPED SCREEN_SESSION_BLOCKED"' in warm
      and '"FAILED NO_BUFFER_COMMIT"' in warm,
      'standby renderer writes the same terminal verdicts as the cold one')
# ---- it must not outlive the daemon or linger forever ----
check('handler.post(CapsuleWarm::shutdown)' in warm and 'IDLE_TIMEOUT_MILLIS' in warm
      and 'MAX_LIFETIME_MILLIS' in warm,
      'stdin close, idle timeout and lifetime watchdog all end the process')
check('if (!COMMANDS.isEmpty()) break;' in warm,
      'a newer payment supersedes a running capsule')
check('CapsulePainter.draw(canvas, box[2], box[3], statusBar, metrics.density, label, icon)' in warm
      and 'elapsed / 1000f' not in warm and 'FRAME_MILLIS' not in warm,
      'the standby renderer paints one static capsule, no frame loop')
check('fullScreen' not in warm, 'the standby renderer never hides system bars')

# ---- daemon side: prewarm at start, one-line command, cold fallback ----
check('postHandler.post(Notifier::ensureWarm)' in notifier, 'renderer is warmed at daemon start')
check('"org.localledger.module.CapsuleWarm"' in notifier and '"SHOW " + mode + " " + icon + " " + cents + " "' in notifier,
      'daemon sends one whitelisted command line')
check('return coldCapsule(mode, icon, cents, merchant, kind);' in notifier
      and 'verdict.startsWith("SHOWN") || verdict.startsWith("SKIPPED")' in notifier,
      'cold renderer stays the fallback when the standby one is unavailable or fails')
check('"org.localledger.module.CapsuleMain", mode, icon, Long.toString(cents),' in notifier,
      'cold path still passes only whitelisted fields')
check('private static volatile boolean warmOff' in notifier and 'if (warmOff) return;' in notifier
      and 'warmOff = true;' in notifier,
      'an unhealthy standby renderer is not restarted on every payment')

# ---- the capsule is fully drawn in the first buffer, so feedback lands with the vibration ----
check('The capsule is fully drawn at t = 0' in warm,
      'first committed frame is the whole capsule, visible with the vibration')
check('drawRoundRect' in painter and 'drawCircle' in painter,
      'the shared painter draws the pill and the channel badges')
check('static String text(String mode, String channel, long cents)' in
      (ROOT / 'src/org/localledger/module/CapsuleNotice.java').read_text(),
      'whitelisted capsule wording lives in CapsuleNotice')

check("'src/org/localledger/module/CapsuleWarm.java'" in build
      and "'src/org/localledger/module/CapsulePainter.java'" in build
      and 'ReceiptView.java' not in build, 'standby renderer and painter are packaged, receipt dropped')
print('Capsule warm checks:', checks, 'passed (source contract; no device latency claim)')
