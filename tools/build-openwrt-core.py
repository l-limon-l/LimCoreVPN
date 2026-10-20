#!/usr/bin/env python3
"""Build the former Actions matrix locally, sequentially; never publish anything."""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess

ROOT = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--target', help='one matrix target id; default builds every architecture')
    parser.add_argument('--list', action='store_true')
    args = parser.parse_args()
    targets = json.loads((ROOT/'tools/openwrt-core-targets.json').read_text())
    if args.list:
        for target in targets:
            print(target['id'], target['openwrt'])
        return
    if args.target:
        targets = [t for t in targets if t['id'] == args.target]
        if not targets:
            parser.error('unknown target')
    src = ROOT/'openwrt/core/sing-box-extended'
    version = (ROOT/'openwrt/core/VERSION').read_text().strip()
    base, marker, lc = version.rpartition('-lc')
    if not marker:
        base, lc = version, '0'
    pkg_version = base.replace('-', '~') + '+lc' + lc
    apk_version = base + '-p.' + lc
    output = ROOT/'openwrt/core/out'
    output.mkdir(exist_ok=True)
    tags = (src/'release/DEFAULT_BUILD_TAGS_OTHERS').read_text().strip().replace(',with_manager','').replace(',with_admin_panel','')
    flags = (src/'release/LDFLAGS').read_text().strip()
    shutil.copyfile(src/'.fpm_openwrt', src/'.fpm')
    for target in targets:
        env = dict(os.environ, CGO_ENABLED='0', GOOS='linux', GOTOOLCHAIN='go1.26.4',
                   GOARCH=target['arch'], GOARM=target.get('goarm',''),
                   GO386=target.get('go386',''), GOMIPS=target.get('gomips',''),
                   GOMIPS64=target.get('gomips',''))
        dist = ROOT/'.build-env/core'/target['id']
        dist.mkdir(parents=True, exist_ok=True)
        def run(*command):
            subprocess.run(command, cwd=src, env=env, check=True)
        binary, deb = dist/'sing-box', dist/'openwrt.deb'
        run('go', 'build', '-trimpath', '-o', str(binary), '-tags', tags, '-ldflags',
            f"-X 'github.com/sagernet/sing-box/constant.Version={version}' {flags} -s -w -buildid=", './cmd/sing-box')
        deb.unlink(missing_ok=True)
        run('fpm', '-t', 'deb', '-v', pkg_version, '-p', str(deb), '--architecture', 'all', f'{binary}=/usr/bin/sing-box')
        for arch in target['openwrt'].split():
            prefix = output/f'sing-box-extended_{version}_openwrt_{arch}'
            run('bash', '.github/deb2ipk.sh', arch, str(deb), str(prefix)+'.ipk')
            run('bash', '.github/build_openwrt_apk.sh', arch, apk_version, str(binary), str(prefix)+'.apk')
        print('Built', target['id'], flush=True)
    print(output)


if __name__ == '__main__':
    main()
