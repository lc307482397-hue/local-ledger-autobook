#!/usr/bin/env python3
import json, pathlib, subprocess, tempfile

source = pathlib.Path(__file__).resolve().parents[1] / 'module' / 'control.sh'
text = source.read_text(encoding='utf-8')
with tempfile.TemporaryDirectory(prefix='ll-status-test-') as temp:
    root = pathlib.Path(temp)
    module = root / 'modules' / 'localledger_autobook'
    module.mkdir(parents=True)
    data = root / 'data'
    script = module / 'control.sh'
    script.write_text(text.replace('/data/adb/modules/localledger_autobook', str(module))
        .replace('/data/adb/localledger', str(data)), encoding='utf-8')
    result = subprocess.run(['sh', str(script), 'status'], check=True, text=True, capture_output=True)
    payload = json.loads(result.stdout)
    assert payload == {'ok': True, 'state': None, 'bootstrap': None, 'commandDiagnostic': None,
                       'enabled': False, 'running': False}
    assert not data.exists(), 'status must not create the data directory'
    data.mkdir()
    (data / 'enabled').write_text('', encoding='ascii')
    (data / 'status.json').write_text('{"version":"1.0.0-rc5","state":"READY","sdk":36}', encoding='ascii')
    (data / 'bootstrap.json').write_text('{"version":"1.0.0-rc5","state":"FAILED"}', encoding='ascii')
    (data / 'command.json').write_text('{"version":"1.0.0-rc5","command":"ledger"}', encoding='ascii')
    result = subprocess.run(['sh', str(script), 'diagnostics'], check=True, text=True, capture_output=True)
    payload = json.loads(result.stdout)
    assert payload['ok'] and payload['enabled'] and not payload['running']
    assert payload['state']['version'] == '1.0.0-rc5'
    assert payload['bootstrap']['state'] == 'FAILED'
    assert payload['commandDiagnostic']['command'] == 'ledger'
    assert (data / 'enabled').exists(), 'status must not mutate enable state'
print('Control status read-only tests: 2 passed')
