#!/usr/bin/env python3
"""Guard the service lifecycle contract against finite retry exhaustion."""
import pathlib

root = pathlib.Path(__file__).resolve().parents[1]
text = (root / 'module' / 'service.sh').read_text(encoding='utf-8')
assert 'while :; do' in text, 'supervisor must continue for the enabled module lifetime'
assert 'while [ "$tries" -lt 8 ]' not in text, 'fixed retry count strands enabled modules'
assert 'sleep "$delay"' in text
assert '[ "$delay" -le 30 ] || delay=30' in text
assert '[ -f "$DATA/enabled" ] || break' in text
assert '[ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || break' in text
assert 'while alive; do' in text, 'supervisor must monitor verified daemon lifetime'
assert '[ "$uptime" -ge 600 ] && delay=2' in text, 'stable sessions should reset backoff'
print('Service supervisor lifecycle contract: passed')
