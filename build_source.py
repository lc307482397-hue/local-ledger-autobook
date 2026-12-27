#!/usr/bin/env python3
import pathlib, zipfile
root = pathlib.Path(__file__).resolve().parent
out = root / 'dist' / 'LocalLedger-PureModule-v1.0.0-rc61-source.zip'
out.parent.mkdir(parents=True, exist_ok=True)
allowed = ('README.md', 'LICENSE', '.gitignore', 'build.py', 'build_source.py', 'build_companion.py', 'companion-app/', 'src/', 'module/', 'tests/', 'docs/')
exclude = {'module/ledger.jar'}
with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED, compresslevel=9) as z:
    for path in sorted(root.rglob('*')):
        if not path.is_file():
            continue
        rel = path.relative_to(root).as_posix()
        if rel.startswith(('.build/', 'dist/', '__pycache__/')) or '/__pycache__/' in rel or rel in exclude:
            continue
        if any(rel == name or rel.startswith(name) for name in allowed):
            z.write(path, rel)
print(out, out.stat().st_size)
