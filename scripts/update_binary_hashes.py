#!/usr/bin/env python3
"""Put freshly built binaries into app/src/main/assets/bin and write their new SHA-256 into NOTICE.md and docs/BINARIES.md.

Usage: update_binary_hashes.py <folder holding curl, jq, iperf3, sendat, zreq, matchi-guard, matchi-doctor, matchi-sampler and socat> [repo root]

For each binary: if its hash differs from the one in assets/bin, the old hash is replaced by the new one in NOTICE.md
(it must be there) and in docs/BINARIES.md (if it is there), and the file is copied over.
Nothing is written unless all nine binaries can be handled. A binary that is not in assets/bin yet (iperf3, the first time) takes
the place of the text `<name>-hash-pending` in NOTICE.md (it must be there) and in docs/BINARIES.md (if it is there). Only hashes change: the version words in those two files
(Go, curl, OpenSSL, jq) are for a person to update. When the repo has BinaryHashes.kt (the list the app checks its copies against),
it is written again from the new files, with scripts/gen_binary_hashes.py
(socat is not in that list: it is installed on demand. Its hash is pinned by SOCAT_SHA256 in SaikoRoot.kt, which this script also rewrites).
"""
import hashlib, re, shutil, sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import gen_binary_hashes

SAIKO = 'app/src/main/java/com/matchi/tool/SaikoRoot.kt'
SOCAT_PIN = re.compile(r'(private const val SOCAT_SHA256 = ")([0-9a-f]{64})(")')
NAMES = ('curl', 'jq', 'iperf3', 'sendat', 'zreq', 'matchi-guard', 'matchi-doctor', 'matchi-sampler', 'socat')


def sha(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def main(argv):
    if not 2 <= len(argv) <= 3:
        print(__doc__)
        return 2
    src = Path(argv[1])
    root = Path(argv[2]) if len(argv) == 3 else Path(__file__).resolve().parent.parent
    bin_dir = root / 'app/src/main/assets/bin'
    notice, binaries_md = root / 'NOTICE.md', root / 'docs/BINARIES.md'
    texts = {notice: notice.read_text(encoding='utf-8'), binaries_md: binaries_md.read_text(encoding='utf-8')}
    copies, report = [], []
    for name in NAMES:
        new_file, old_file = src / name, bin_dir / name
        if not new_file.is_file():
            print(f'error: {new_file} is missing; nothing was changed')
            return 1
        new_h = sha(new_file)
        old_h = sha(old_file) if old_file.is_file() else None
        if old_h == new_h:
            report.append(f'{name}: unchanged')
            continue
        mark = old_h if old_h is not None else f'{name}-hash-pending'
        if mark not in texts[notice]:
            what = 'the current hash' if old_h is not None else f'the text {mark}'
            print(f'error: {what} of {name} is not written in NOTICE.md, so the new hash cannot be put in its place; '
                  'add it by hand. Nothing was changed')
            return 1
        for path in texts:
            texts[path] = texts[path].replace(mark, new_h)
        copies.append((new_file, old_file))
        report.append(f'{name}: {mark[:12]} -> {new_h[:12]}')
    saiko = root / SAIKO
    saiko_text = None
    if any(n.name == 'socat' for n, _ in copies):
        # SaikoRoot.kt pins socat by its own constant (not in BinaryHashes.kt). If it is not moved too, the app refuses the new socat.
        if not saiko.is_file() or not SOCAT_PIN.search(saiko.read_text(encoding='utf-8')):
            print(f'error: SOCAT_SHA256 was not found in {SAIKO}, so the new socat cannot be pinned. Nothing was changed')
            return 1
        new_socat = sha(next(n for n, _ in copies if n.name == 'socat'))
        saiko_text = SOCAT_PIN.sub(lambda m: m.group(1) + new_socat + m.group(3), saiko.read_text(encoding='utf-8'), count=1)
        report.append('SaikoRoot.kt: SOCAT_SHA256 updated')
    for path, text in texts.items():
        path.write_text(text, encoding='utf-8')
    if saiko_text is not None:
        saiko.write_text(saiko_text, encoding='utf-8')
    for new_file, old_file in copies:
        shutil.copyfile(new_file, old_file)    # keeps the mode of the existing file
    kt = root / gen_binary_hashes.TARGET
    if copies and kt.is_file():
        kt.write_text(gen_binary_hashes.render(root), encoding='utf-8')
        report.append('BinaryHashes.kt: written again')
    print('\n'.join(report))
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv))
