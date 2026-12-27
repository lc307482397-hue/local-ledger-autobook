#!/usr/bin/env python3
"""Run the real notifytest shell branch with an inert app_process fixture."""
import json
import pathlib
import subprocess
import tempfile

source = pathlib.Path(__file__).resolve().parents[1] / 'module' / 'control.sh'
text = source.read_text(encoding='utf-8')
with tempfile.TemporaryDirectory(prefix='ll-notify-test-') as temp:
    root = pathlib.Path(temp)
    module = root / 'modules' / 'localledger_autobook'
    module.mkdir(parents=True)
    data = root / 'data'
    (module / 'ledger.jar').write_bytes(b'fixture')
    stub = module / 'fake-app-process'
    script = module / 'control.sh'
    transformed = (text.replace('/data/adb/modules/localledger_autobook', str(module))
        .replace('/data/adb/localledger', str(data))
        .replace('CLASSPATH="$MODDIR/ledger.jar" /system/bin/app_process',
                 'sh "$MODDIR/fake-app-process"'))
    cases = [
        ('frame', 'printf \'%s\\n\' \'{"ok":true,"notify":{"state":"CAPSULE_ONLY","live":"SHOWN","liveDetail":"FRAME","buzz":"VIBRATED"}}\'\n', False),
        ('empty', 'exit 0\n', False),
        ('timeout', 'exec /bin/sleep 1\n', True),
    ]
    for name, body, force_timeout in cases:
        stub.write_text(body, encoding='utf-8')
        script.write_text(transformed.replace('PROBE_LIMIT=40', 'PROBE_LIMIT=0')
                          if force_timeout else transformed, encoding='utf-8')
        result = subprocess.run(['sh', str(script), 'notifytest'], check=True,
                                text=True, capture_output=True, timeout=5)
        payload = json.loads(result.stdout)
        assert payload['ok'], (name, payload)
        if name == 'frame':
            assert payload['notify']['live'] == 'SHOWN'
            assert 'slow' not in payload
        elif name == 'empty':
            assert payload['notify']['live'] == 'NO_OUTPUT'
            assert payload['notify']['buzz'] == 'UNKNOWN'
        else:
            assert payload['slow'] is True
            assert payload['notify']['live'] == 'TIMEOUT'
            assert payload['notify']['buzz'] == 'UNKNOWN', 'must not invent a vibration'
        assert not list(data.glob('notifytest.*.out')), 'scratch output must be removed'
    # Concurrent tests must not consume/remove one another's output.
    stub.write_text('exec /bin/sleep 1\n', encoding='utf-8')
    script.write_text(transformed.replace('PROBE_LIMIT=40', 'PROBE_LIMIT=0'), encoding='utf-8')
    first = subprocess.Popen(['sh', str(script), 'notifytest'], text=True, stdout=subprocess.PIPE,
                             stderr=subprocess.PIPE)
    second = subprocess.Popen(['sh', str(script), 'notifytest'], text=True, stdout=subprocess.PIPE,
                              stderr=subprocess.PIPE)
    for child in (first, second):
        stdout, stderr = child.communicate(timeout=5)
        assert child.returncode == 0, stderr
        assert json.loads(stdout)['notify']['live'] == 'TIMEOUT'
    assert not list(data.glob('notifytest.*.out')), 'concurrent scratch outputs removed'
print('Control notifytest regression: 4 scenarios passed')
