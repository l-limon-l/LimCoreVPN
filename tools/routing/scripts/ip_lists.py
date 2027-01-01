#!/usr/bin/env python3
"""Writes a text address list beside every rule-set in dist/ that has ip_cidr: <name>.txt next to <name>.srs.

The OpenWrt app's interception by rules (docs/openwrt-spec/firewall.md, section 3a) puts these addresses into nftables
before anything reaches the core, so the router needs them as text. A line is `address/prefix`, or
`address/prefix tcp|udp ports` when the rule limits them (Discord's voice networks are Google Cloud and Cloudflare: only
their voice ports are meant). A rule with anything else that limits it (source addresses, processes...) is left out.
Run by build.sh with the sing-box binary: tools/routing/scripts/ip_lists.py <sing-box> <dist>"""
import ipaddress
import json
import os
import subprocess
import sys
import tempfile

KEEP = {'ip_cidr', 'domain', 'domain_suffix', 'domain_keyword', 'domain_regex', 'network', 'port', 'port_range'}


def items(value):
    return [] if value is None else value if isinstance(value, list) else [value]


def limits(rule):
    """'' or ' tcp 1-2,5', None when the rule cannot be said in a line"""
    if set(rule) - KEEP:
        return None
    ports = [str(p) for p in items(rule.get('port'))] + [r.replace(':', '-') for r in items(rule.get('port_range'))]
    networks = items(rule.get('network'))
    if not ports and (not networks or set(networks) >= {'tcp', 'udp'}):
        return ''
    if len(networks) != 1 or networks[0] not in ('tcp', 'udp'):
        return None
    ports = ports or ['1-65535']
    if len(networks) != 1 or networks[0] not in ('tcp', 'udp'):
        return None
    for p in ports:
        a, _, b = p.partition('-')
        if not a.isdigit() or (b and not b.isdigit()):
            return None
    return f' {networks[0]} {",".join(ports)}'


def lines_of(path, sing_box):
    with tempfile.TemporaryDirectory() as tmp:
        out = os.path.join(tmp, 'set.json')
        subprocess.run([sing_box, 'rule-set', 'decompile', '--output', out, path], check=True)
        with open(out, encoding='utf-8') as f:
            data = json.load(f)
    lines, skipped = {}, 0
    for rule in data.get('rules', []):
        if 'ip_cidr' not in rule:
            continue
        if rule.get('type') == 'logical' or rule.get('invert'):
            skipped += 1
            continue
        tail = limits(rule)
        if tail is None:
            skipped += 1
            continue
        for cidr in items(rule['ip_cidr']):
            net = ipaddress.ip_network(cidr, strict=False)
            line = f'{net}{tail}'
            lines[line] = None
    return list(lines), skipped


def main(sing_box, dist, dev=False):
    folder = 'routing-dev' if dev else 'routing'
    written = 0
    for root, _, files in os.walk(dist):
        for name in sorted(files):
            if not name.endswith('.srs'):
                continue
            path = os.path.join(root, name)
            lines, skipped = lines_of(path, sing_box)
            rel = os.path.relpath(path, dist)
            if skipped:
                if dev:
                    sys.exit(f'{rel}: {skipped} unsupported address rules')
                print(f'  {rel}: {skipped} rules with addresses cannot be said as lines, left out')
            if not lines:
                continue
            with open(path[:-4] + '.txt', 'w', encoding='utf-8', newline='\n') as f:
                f.write(f'# {rel}: addresses for interception by rules, from limcore.cc/updates/{folder}/\n')
                f.write('\n'.join(lines) + '\n')
            written += 1
            print(f'  {rel[:-4]}.txt: {len(lines)} lines')
    print(f'{written} address lists')


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2], len(sys.argv) > 3 and sys.argv[3] == 'dev')
