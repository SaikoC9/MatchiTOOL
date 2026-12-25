#!/usr/bin/env python3
"""Writes app/src/main/java/com/matchi/tool/BinaryHashes.kt: the SHA-256 of every bundled executable in app/src/main/assets/bin."""
import hashlib, re, sys
from pathlib import Path

NAMES = ('curl', 'jq', 'matchi-doctor', 'matchi-guard', 'matchi-sampler', 'skat', 'sha256', 'zreq', 'iperf3')
OPTIONAL = ('iperf3',)
PINNED = (
    ('saikorootd', 'app/src/main/java/com/matchi/tool/SaikoRoot.kt'),
    ('saikohookd', 'app/src/main/java/com/matchi/tool/HookAsset.kt'),
)
TARGET = 'app/src/main/java/com/matchi/tool/BinaryHashes.kt'


def render(root):
    lines = []
    for name in NAMES:
        f = root / 'app/src/main/assets/bin' / name
        if not f.is_file() and name in OPTIONAL:
            continue
        if not f.is_file():
            raise SystemExit(f'error: {f} is missing')
        lines.append(f'        "{name}" to "{hashlib.sha256(f.read_bytes()).hexdigest()}",')
    return (
        'package com.matchi.tool\n'
        '\n'
        '// Written by scripts/gen_binary_hashes.py. Do not edit by hand.\n'
        'object BinaryHashes {\n'
        '    private val TABLE: Map<String, String> = mapOf(\n'
        + '\n'.join(lines) + '\n'
        '    )\n'
        '\n'
        '    /** The name of every bundled executable that is copied to the app\'s files folder. */\n'
        '    fun names(): List<String> = TABLE.keys.toList()\n'
        '\n'
        '    /** The SHA-256 (lowercase hex) the build was made with, or null for a name that is not bundled. */\n'
        '    fun expected(name: String): String? = TABLE[name]\n'
        '\n'
        '    internal fun table(): Map<String, String> = TABLE\n'
        '}\n'
    )


def pin_problem(root):
    """Installed-on-demand binaries are pinned with a constant in Kotlin. Each must equal the bundled file, or the app refuses to install it."""
    for name, rel in PINNED:
        f = root / 'app/src/main/assets/bin' / name
        k = root / rel
        if not f.is_file() or not k.is_file():
            continue
        const = f'{name.upper()}_SHA256'
        m = re.search(rf'private const val {const} = "([0-9a-f]{{64}})"', k.read_text(encoding='utf-8'))
        got = hashlib.sha256(f.read_bytes()).hexdigest()
        if not m:
            return f'{const} not found in {rel}'
        if m.group(1) != got:
            return f'{const} in {rel} is {m.group(1)} but assets/bin/{name} is {got}: fix the constant'
    return None


def main(argv):
    args = [a for a in argv[1:] if a != '--check']
    check = '--check' in argv[1:]
    root = Path(args[0]) if args else Path(__file__).resolve().parent.parent
    text = render(root)
    target = root / TARGET
    if check:
        if not target.is_file() or target.read_text(encoding='utf-8') != text:
            print(f'{TARGET} is out of date: run python3 scripts/gen_binary_hashes.py and commit it')
            return 1
        problem = pin_problem(root)
        if problem:
            print(problem)
            return 1
        print('BinaryHashes.kt matches the binaries in assets/bin; listener pins match')
        return 0
    target.write_text(text, encoding='utf-8')
    print(f'wrote {TARGET} ({len(NAMES)} hashes)')
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv))
