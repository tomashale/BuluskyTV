#!/usr/bin/env python3
"""Fake-landing scan: placeholder/internal-value leaks. Exit 1 on hit.
Whitelist: add '# fake-scan-ok: reason' on the line."""
import pathlib, re, sys
ROOT = pathlib.Path(__file__).resolve().parent.parent
RULES = [
 ("Undefined leak", re.compile(r'"Undefined"|Undefined\s*->\s*"Undefined"')),
 ("channel fallback name", re.compile(r'"频道\s*\$|频道\s*"\s*\+')),
 ("non-webdav /dav default", re.compile(r'placeholder\s*=\s*"/dav"|path\s*(?::\s*\w+)?\s*=\s*"/dav"')),
 ("TODO/FIXME", re.compile(r'\b(TODO|FIXME)\b')),
 ("placeholder return", re.compile(r'return\s+(emptyList\(\)|null)\s*//\s*(todo|placeholder)', re.I)),
 ("unlabelled mock data", re.compile(r'\b(mock|fake|dummy)(Data|Channels|Movies|Traffic)\b')),
]
hits = []
for p in ROOT.rglob("*"):
    if p.suffix not in {".kt", ".swift", ".js", ".html"} or "build" in p.parts:
        continue
    for i, line in enumerate(p.read_text(errors="ignore").splitlines(), 1):
        if "fake-scan-ok:" in line:
            continue
        for name, rx in RULES:
            if rx.search(line):
                hits.append(f"{p.relative_to(ROOT)}:{i} [{name}] {line.strip()[:120]}")
print("\n".join(hits) if hits else "fake-landing scan: clean")
sys.exit(1 if hits else 0)
