#!/usr/bin/env python3
"""Fill the missing translation keys in the locale folders with their English source text.

Why this exists
---------------
The UI/UX audit of 2026-12-07 found 109 strings marked ``translatable="false"`` and 124 keys that
carry the English value in pt-BR/pt-PT. Making the strings translatable turns them into required keys
in all 54 locale folders at once -- 5,600+ entries. Hand-editing that is how placeholders and HTML
tags get broken, so the mechanical half is generated and the gate (``scripts/check-translations.py``,
extended in the same batch) decides whether the result is honest.

What "filled" means
-------------------
The key is present in the locale with the English text and one ``<lang> <key>`` line in
``scripts/translation-allowlist.txt``, so the gate stops calling it a missing key and still knows the
value is not translated yet. That is the contract of decision 8 of the plan: pt-BR and pt-PT are
translated now, the other 52 locales are filled and deferred.

The raw XML of each source element is copied verbatim, never re-escaped, so ``\\'``, ``&amp;`` and
``%1$s`` survive exactly as the source wrote them. A plural gets the categories its language actually
needs (a language that needs ``few``/``many`` gets them, with the ``other`` text), because the gate
fails a plural that is missing a category for its locale.

Usage
-----
    python tools/translation-fill.py --check                 # what is missing, all 54 folders
    python tools/translation-fill.py --check --only values-es
    python tools/translation-fill.py --fill --except values-pt-rBR,values-pt-rPT
    python tools/translation-fill.py --fill                   # all folders except none

``--check`` changes nothing and exits 1 when a key is missing.
"""

import argparse
import importlib.util
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
RES = os.path.join(ROOT, "app", "src", "main", "res")
SRC = os.path.join(RES, "values")
ALLOW = os.path.join(ROOT, "scripts", "translation-allowlist.txt")
CHECKER = os.path.join(ROOT, "scripts", "check-translations.py")

# The checker owns the language rules; borrowing them keeps one definition of "pt" and of the plural
# categories a language needs instead of a second table drifting away from the first.
_spec = importlib.util.spec_from_file_location("check_translations", CHECKER)
ct = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(ct)

STRING = re.compile(r'<string\s+name="([^"]+)"([^>]*)>(.*?)</string>', re.S)
PLURALS = re.compile(r'<plurals\s+name="([^"]+)"([^>]*)>(.*?)</plurals>', re.S)
PLURAL_ITEM = re.compile(r'<item\s+quantity="([^"]+)"[^>]*>(.*?)</item>', re.S)
ARRAY = re.compile(r'<string-array\s+name="([^"]+)"([^>]*)>(.*?)</string-array>', re.S)
ARRAY_ITEM = re.compile(r'<item[^>]*>(.*?)</item>', re.S)
RESOURCES_END = "</resources>"

HEADER = '<?xml version="1.0" encoding="utf-8"?>\n<resources>\n</resources>\n'


def source_blocks():
    """-> {filename: [(kind, name, raw_block, payload)]} in file order, translatable only."""
    out = {}
    for name in sorted(os.listdir(SRC)):
        if not name.endswith(".xml"):
            continue
        path = os.path.join(SRC, name)
        text = open(path, encoding="utf-8").read()
        blocks = []
        for m in STRING.finditer(text):
            if 'translatable="false"' in m.group(2):
                continue
            blocks.append(("string", m.group(1), m.group(0), m.group(3)))
        for m in PLURALS.finditer(text):
            if 'translatable="false"' in m.group(2):
                continue
            items = {q: raw for q, raw in PLURAL_ITEM.findall(m.group(3))}
            blocks.append(("plurals", m.group(1), m.group(0), items))
        for m in ARRAY.finditer(text):
            if 'translatable="false"' in m.group(2):
                continue
            blocks.append(("array", m.group(1), m.group(0), ARRAY_ITEM.findall(m.group(3))))
        if blocks:
            out[name] = blocks
    return out


def existing(folder):
    """-> set of (kind, name) already present in a locale folder."""
    d = os.path.join(RES, folder)
    keys = set()
    if not os.path.isdir(d):
        return keys
    for name in os.listdir(d):
        if not name.endswith(".xml"):
            continue
        text = open(os.path.join(d, name), encoding="utf-8").read()
        for m in STRING.finditer(text):
            keys.add(("string", m.group(1)))
        for m in PLURALS.finditer(text):
            keys.add(("plurals", m.group(1)))
        for m in ARRAY.finditer(text):
            keys.add(("array", m.group(1)))
    return keys


def plural_block(name, items, other_raw, lang):
    """The <plurals> block for this language: the categories it needs, carrying the English text."""
    need, _allowed = ct.PLURALS.get(lang, (None, None))
    wanted = sorted(need) if need else sorted(items)
    body = "".join(
        '\n        <item quantity="%s">%s</item>' % (q, items.get(q, other_raw)) for q in wanted
    )
    return '<plurals name="%s">%s\n    </plurals>' % (name, body), ["%s.%s" % (name, q) for q in wanted]


def allowlist_lines():
    if not os.path.exists(ALLOW):
        return set()
    out = set()
    for line in open(ALLOW, encoding="utf-8"):
        line = line.split("#")[0].strip()
        if " " in line:
            out.add(tuple(line.split(None, 1)))
    return out


def fill(folders, blocks, apply):
    allowed = allowlist_lines()
    added_lines = []
    for folder in folders:
        lang = ct.lang_of(folder)
        have = existing(folder)
        d = os.path.join(RES, folder)
        os.makedirs(d, exist_ok=True)
        by_file = {}
        for filename, entries in blocks.items():
            for kind, name, raw, payload in entries:
                if (kind, name) in have:
                    continue
                key = name if kind != "plurals" else None
                if kind == "string":
                    block, allow = raw, ["%s" % name]
                elif kind == "plurals":
                    other = payload.get("other", next(iter(payload.values()), ""))
                    block, allow = plural_block(name, payload, other, lang)
                else:
                    body = "".join("\n        <item>%s</item>" % i for i in payload)
                    block = '<string-array name="%s">%s\n    </string-array>' % (name, body)
                    allow = ["%s[%d]" % (name, i) for i in range(len(payload))]
                by_file.setdefault(filename, []).append(block)
                for k in allow:
                    if (lang, k) not in allowed:
                        allowed.add((lang, k))
                        added_lines.append("%s %s" % (lang, k))
        count = sum(len(b) for b in by_file.values())
        for filename, body in by_file.items():
            path = os.path.join(d, filename)
            text = HEADER if not os.path.exists(path) else open(path, encoding="utf-8").read()
            if RESOURCES_END not in text:
                raise SystemExit("%s: no </resources>, refusing to guess" % path)
            block = "".join("\n    %s" % b for b in body)
            text = text.replace(RESOURCES_END, block + "\n" + RESOURCES_END)
            if apply:
                open(path, "w", encoding="utf-8", newline="\n").write(text)
        print("%-18s +%d key(s) %s" % (folder, count, "written" if apply else "(dry run)"))
    if apply and added_lines:
        text = open(ALLOW, encoding="utf-8").read() if os.path.exists(ALLOW) else ""
        if text and not text.endswith("\n"):
            text += "\n"
        open(ALLOW, "w", encoding="utf-8", newline="\n").write(text + "\n".join(added_lines) + "\n")
        print("allowlist +%d line(s)" % len(added_lines))


def check(folders, blocks):
    missing = 0
    for folder in folders:
        have = existing(folder)
        gone = [(k, n) for entries in blocks.values() for k, n, _r, _p in entries if (k, n) not in have]
        if gone:
            missing += len(gone)
            print("%-18s missing %d key(s)" % (folder, len(gone)))
            for k, n in gone:
                print("    %s '%s'" % (k, n))
        else:
            print("%-18s complete" % folder)
    print("%d key(s) missing" % missing)
    return missing


def main(argv):
    ap = argparse.ArgumentParser(description="Fill missing translation keys with the English source.")
    ap.add_argument("--check", action="store_true", help="report missing keys, change nothing")
    ap.add_argument("--fill", action="store_true", help="write the missing keys")
    ap.add_argument("--only", default="", help="comma separated locale folders")
    ap.add_argument("--except", dest="except_folders", default="", help="comma separated locale folders to skip")
    args = ap.parse_args(argv)

    all_folders = sorted(
        n for n in os.listdir(RES)
        # The same rule the checker uses: a language folder, never values-night or a qualifier folder.
        if re.match(r"values-[a-z]{2,3}(-r[A-Z]{2})?$|values-b\+", n) and os.path.isdir(os.path.join(RES, n))
    )
    if args.only:
        wanted = [f.strip() for f in args.only.split(",") if f.strip()]
        folders = [f for f in all_folders if f in wanted]
    else:
        folders = list(all_folders)
    skip = {f.strip() for f in args.except_folders.split(",") if f.strip()}
    folders = [f for f in folders if f not in skip]

    blocks = source_blocks()
    total = sum(len(v) for v in blocks.values())
    print("%d source key(s) across %d file(s), %d locale folder(s)" % (total, len(blocks), len(folders)))

    if args.check:
        return 1 if check(folders, blocks) else 0
    if args.fill:
        fill(folders, blocks, apply=True)
        return 0
    print("nothing to do: pass --check or --fill")
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
