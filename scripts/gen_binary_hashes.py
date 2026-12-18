#!/usr/bin/env python3
"""Writes app/src/main/java/com/matchi/tool/BinaryHashes.kt: the SHA-256 of every bundled executable in app/src/main/assets/bin."""
import hashlib, re, sys
from pathlib import Path

NAMES = ('curl', 'jq', 'matchi-doctor', 'matchi-guard', 'matchi-sampler', 'sendat', 'sha256', 'zreq', 'iperf3')
OPTIONAL = ('iperf3',)
SAIKO = 'app/src/main/java/com/matchi/tool/SaikoRoot.kt'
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


def socat_pin_problem(root):
    """SaikoRoot.kt pins socat with its own constant. It must equal the bundled file, or the app refuses to install socat."""
    f, k = root / 'app/src/main/assets/bin/socat', root / SAIKO
    if not f.is_file() or not k.is_file():
        return None
    m = re.search(r'private const val SOCAT_SHA256 = "([0-9a-f]{64})"', k.read_text(encoding='utf-8'))
    got = hashlib.sha256(f.read_bytes()).hexdigest()
    if not m:
        return f'SOCAT_SHA256 not found in {SAIKO}'
    if m.group(1) != got:
        return f'SOCAT_SHA256 in {SAIKO} is {m.group(1)} but assets/bin/socat is {got}: the app would refuse its own socat. Run python3 scripts/update_binary_hashes.py or fix the constant'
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
        problem = socat_pin_problem(root)
        if problem:
            print(problem)
            return 1
        print('BinaryHashes.kt matches the binaries in assets/bin; socat pin matches')
        return 0
    target.write_text(text, encoding='utf-8')
    print(f'wrote {TARGET} ({len(NAMES)} hashes)')
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv))
