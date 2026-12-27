#!/usr/bin/env python3
"""The translation files of openwrt/: po/templates/limcore.pot from the sources, po/<lang>/limcore.po kept in step.

Run from the repository root: python tools/openwrt-i18n.py [--merge <lang> <file.json>] [--check]
- strings: _('…') and N_(n, '…', '…') in .js and .uc, menu titles; a string a .po already translates stays while
  the sources still hold it as any literal (labels translated through a variable, e.g. _(label)).
- each .po: entries in the order of the template, unused ones dropped, new ones added untranslated.
- --merge: translations from a JSON object {msgid: msgstr} are put into po/<lang>/limcore.po.
- --check: exits 1 when the files are not what this script would write, or a translation loses a placeholder or tag.
"""
import json
import os
import re
import sys

ROOT = 'openwrt'
POT = f'{ROOT}/po/templates/limcore.pot'
# LuCI emits these controls from its own form library. Keep translations for
# routers that have the LimCore language package but no localized luci-base.
LUCI_CONTROLS = (
    'Save & Apply', 'Apply unchecked', '-- add IP --', '-- add MAC --',
    'Dismiss', 'Reveal/hide password', 'unspecified', '-- Please choose --',
)
LIT = r"""'(?:[^'\\\n]|\\.)*'|"(?:[^"\\\n]|\\.)*"|`(?:[^`\\$]|\\.)*`"""
HEADER = 'msgid ""\nmsgstr "Content-Type: text/plain; charset=UTF-8\\n"\n'


def unquote(s):
    body, out, i = s[1:-1], [], 0
    while i < len(body):
        if body[i] == '\\' and i + 1 < len(body):
            out.append({'n': '\n', 't': '\t', 'r': '\r'}.get(body[i + 1], body[i + 1]))
            i += 2
        else:
            out.append(body[i])
            i += 1
    return ''.join(out)


def scan():
    """{msgid: [file:line, …]} in source order, and the set of every string literal"""
    called, literals = {}, set()
    for base, dirs, files in os.walk(ROOT):
        # Build dependencies may contain host-specific symlinks and parser
        # keywords that look like LuCI translations. Only scan our sources.
        dirs[:] = sorted(d for d in dirs if d not in {'tests', 'build', 'po', 'node_modules'})
        for name in sorted(files):
            path = os.path.join(base, name).replace('\\', '/')
            rel = path[len(ROOT) + 1:]
            text = open(path, encoding='utf-8', errors='replace').read()
            line_of = lambda pos: text.count('\n', 0, pos) + 1
            if name.endswith(('.js', '.uc')) and name != 'qrcode.js' or '/rpcd/ucode/' in path:
                for m in re.finditer(r'(?<![\w.$])_\(\s*(' + LIT + r')', text):
                    called.setdefault(unquote(m.group(1)), []).append(f'{rel}:{line_of(m.start())}')
                for m in re.finditer(r'(?<![\w.$])N_\(\s*[^,]+,\s*(' + LIT + r')\s*,\s*(' + LIT + r')', text):
                    for g in (1, 2):
                        called.setdefault(unquote(m.group(g)), []).append(f'{rel}:{line_of(m.start())}')
                literals.update(unquote(m.group(0)) for m in re.finditer(LIT, text))
            elif name.endswith('.json') and '/menu.d/' in path:
                for m in re.finditer(r'"title":\s*("(?:[^"\\]|\\.)*")', text):
                    called.setdefault(json.loads(m.group(1)), []).append(f'{rel}:{line_of(m.start())}')
    for msgid in LUCI_CONTROLS:
        called.setdefault(msgid, [])
    return called, literals


def quote(s):
    s = s.replace('\\', '\\\\').replace('"', '\\"').replace('\n', '\\n').replace('\t', '\\t')
    return f'"{s}"'


def parse_po(path):
    entries, cur, key = {}, None, None
    if not os.path.exists(path):
        return entries
    for line in open(path, encoding='utf-8').read().split('\n'):
        m = re.match(r'(msgid|msgstr) (".*")$', line)
        if m:
            key = m.group(1)
            if key == 'msgid':
                cur = {'msgid': json.loads(m.group(2)), 'msgstr': ''}
            else:
                cur['msgstr'] = json.loads(m.group(2))
                entries[cur['msgid']] = cur
        elif line.startswith('"') and cur is not None:
            cur[key] += json.loads(line)
    entries.pop('', None)
    return entries


def marks(s):
    """placeholders and tags that a translation must keep"""
    return sorted(re.findall(r'%(?:\d+\$)?[-+ 0#]*\d*(?:\.\d+)?[sdifxXc%]|<[^>]+>', s))


def render(ids, refs, po=None):
    out = [HEADER]
    for msgid in ids:
        block = ''
        if refs.get(msgid):
            block += ''.join(f'#: {r}\n' for r in refs[msgid][:5])
        block += f'msgid {quote(msgid)}\nmsgstr {quote(po[msgid]["msgstr"] if po and msgid in po else "")}\n'
        out.append(block)
    return '\n'.join(out)


def main(argv):
    called, literals = scan()
    langs = sorted(d for d in os.listdir(f'{ROOT}/po') if d != 'templates')
    if '--merge' in argv:
        i = argv.index('--merge')
        lang, source = argv[i + 1], argv[i + 2]
        po = parse_po(f'{ROOT}/po/{lang}/limcore.po')
        for msgid, msgstr in json.load(open(source, encoding='utf-8')).items():
            po.setdefault(msgid, {'msgid': msgid})['msgstr'] = msgstr
        open(f'{ROOT}/po/{lang}/limcore.po', 'w', encoding='utf-8', newline='\n').write(render(list(po), {}, po))
    wanted = {POT: render(list(called), called)}
    problems = []
    for lang in langs:
        po = parse_po(f'{ROOT}/po/{lang}/limcore.po')
        ids = list(called) + [m for m in po if m not in called and m in literals]
        wanted[f'{ROOT}/po/{lang}/limcore.po'] = render(ids, called, po)
        for msgid in ids:
            got = po.get(msgid, {}).get('msgstr', '')
            if got and marks(got) != marks(msgid):
                problems.append(f'{lang}: placeholders or tags differ: {msgid[:70]!r}')
    stale = [p for p, text in wanted.items() if not os.path.exists(p) or open(p, encoding='utf-8').read() != text]
    if '--check' in argv:
        for p in stale:
            print(f'not up to date: {p}')
        for p in problems:
            print(p)
        sys.exit(1 if stale or problems else 0)
    for p in stale:
        open(p, 'w', encoding='utf-8', newline='\n').write(wanted[p])
    for lang in langs:
        po = parse_po(f'{ROOT}/po/{lang}/limcore.po')
        empty = sum(1 for m in called if not po.get(m, {}).get('msgstr'))
        print(f'{lang}: {len(po)} entries, {empty} of {len(called)} strings untranslated')
    for p in problems:
        print(p)


if __name__ == '__main__':
    main(sys.argv[1:])
