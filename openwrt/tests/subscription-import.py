#!/usr/bin/env python3
"""Run the production subscription helpers in the real ucode VM, without router/network access."""
import argparse, pathlib, re, subprocess, tempfile
parser=argparse.ArgumentParser()
parser.add_argument('--ucode',default='ucode')
parser.add_argument('--module-dir')
parser.add_argument('--emit')
args=parser.parse_args()
source=(pathlib.Path(__file__).resolve().parents[1]/'root/etc/limcore/scripts/update_subscriptions.uc').read_text()
names=['server_outbounds','finish_node','node_section_id','cache_node','queue_subscription_node','subscription_section_name','is_placeholder','add_json_servers']
functions=[]
for name in names:
 match=re.search(r'^function '+name+r'\b[\s\S]*?^}',source,re.M)
 assert match,name
 functions.append(match.group())
prefix="""'use strict';
import { md5 } from 'digest';
let node_cache = { group: {} }, node_result = [], placeholders = {};
const allow_insecure = '0', packet_encoding = 'xudp', uciconfig = 'limcore';
let stored = {};
const uci = { get: function(config, name) { return stored[name]; } };
function log() {}
function isEmpty(v) { return v == null || length(v) == 0; }
function check(ok, why) { if (!ok) die(why + '\\n'); }
function parse_xray_outbound(ob, name) { return { label: name, type: ob.protocol, address: ob.address, port: 443, uuid: ob.uuid }; }
"""
checks="""
function fixture(i) { return { label: 'Server ' + (i % 10), type: 'vless', address: 'node' + i + '.example', port: '443', uuid: 'test-' + i }; }
for (let i = 0; i < 20; i++) check(queue_subscription_node(fixture(i), 'group'), 'distinct server dropped');
check(length(node_result) == 20, '20 links did not yield 20 nodes');
check(!queue_subscription_node(fixture(0), 'group'), 'identical connection not deduplicated');
for (let group in node_result) {
 const n = group[0], sid = subscription_section_name(n);
 check(!stored[sid], 'section collision'); stored[sid] = n;
}
check(length(stored) == 20, 'same-label nodes overwrote one another');
for (let sid in keys(stored)) check(node_cache.group[sid] === stored[sid], 'new section not registered for next update');
print('PASS: subscription 20/20 with repeated names; exact duplicates excluded; section IDs cached');
node_cache = { group: {} }; node_result = []; stored = {}; placeholders = {};
let confs = [];
for (let i = 0; i < 20; i++) push(confs, { remarks: 'Server ' + (i % 10), outbounds: [{ tag: 'proxy', protocol: 'vless', address: 'json' + i + '.example', uuid: 'test-' + i }] });
check(add_json_servers(confs, 'group') == 20, 'JSON servers sharing names were dropped');
check(length(node_result) == 20, 'JSON import count');
check(add_json_servers(confs, 'group') == 0, 'identical JSON configs not excluded');
print('PASS: JSON import keeps 20 distinct same-label servers and detects exact duplicates');
function balanced(costs) {
 return { remarks: 'Balanced', routing: { rules: [{ balancerTag: 'b' }], balancers: [{ tag: 'b', selector: ['rx', 'xt'], strategy: { settings: { costs } } }] },
  outbounds: [{ tag: 'rx', protocol: 'vless' }, { tag: 'rx-2', protocol: 'vless' }, { tag: 'xt', protocol: 'vless' }, { tag: 'other', protocol: 'vless' }, { tag: 'direct', protocol: 'freedom' }] };
}
const tags = (conf) => join(' ', map(server_outbounds(conf), (ob) => ob.tag));
check(tags(balanced([])) == 'rx rx-2 xt', 'balancer without costs');
check(tags(balanced([{ match: 'xt', value: 9999 }])) == 'rx rx-2', 'a penalised outbound stayed beside unpenalised ones');
check(tags(balanced([{ match: '^rx', value: 4, regexp: true }, { match: '^xt', value: 16, regexp: true }])) == 'rx rx-2 xt', 'a balancer costing every outbound lost its failover');
print('PASS: balancer costs drop penalised outbounds, and only when others remain');
"""
with tempfile.TemporaryDirectory(prefix='limcore-import-test-') as root:
 path=pathlib.Path(root)/'test.uc';path.write_text(prefix+'\n'.join(functions)+checks)
 command=[args.ucode]
 if args.module_dir: command+=['-L',args.module_dir]
 command.append(str(path))
 if args.emit:
  pathlib.Path(args.emit).write_text(path.read_text(),encoding='utf-8')
 else:
  subprocess.run(command,check=True)
