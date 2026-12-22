#!/usr/bin/env python3
"""Exercise the actual device-route RPC and pruning helpers without touching a router."""
import argparse,pathlib,re,subprocess,tempfile
p=argparse.ArgumentParser();p.add_argument('--ucode',default='ucode');p.add_argument('--emit');args=p.parse_args()
s=(pathlib.Path(__file__).resolve().parents[1]/'root/usr/share/rpcd/ucode/luci.limcore').read_text()
functions=[]
for name in ['np_normalise_mac','np_valid_mac','np_device_mode','np_prune','np_find_section','np_core_supports_mac']:
 m=re.search(r'^function '+name+r'\b[\s\S]*?^}',s,re.M);assert m,name;functions.append(m.group())
a=s.index('\n\tset_device_node: {');b=s.index('\n\tset_paused:',a)
body=s[a:b];start=body.index('call: function(req) {')+len('call: ');end=body.rfind('\n\t\t}')+len('\n\t\t}')
function='const setDeviceNode = '+body[start:end]+';'
paused=s[b:s.index('\n\tset_info:',b)]
function+='\nconst setPaused = '+paused[paused.index('call: function(req) {')+len('call: '):paused.rfind('\n\t\t}')+len('\n\t\t}')]+';'
resume=s[s.index('\n\tresume_all: {'):s.index('\n};',s.index('\n\tresume_all: {'))]
function+='\nconst resumeAll = '+resume[resume.index('call: function() {')+len('call: '):resume.rfind('\n\t\t}')+len('\n\t\t}')]+';'
prefix="""'use strict';
const NP_CONFIG = 'limcore';
let core_version = '1.14.3';
function get_active_core() { return { path: '/test/sing-box' }; }
function core_version_output(path) { return 'sing-box version ' + core_version; }
function shellquote(text) { return text; }
function popen() { return { read: function() { return 'sing-box version ' + core_version; }, close: function() {} }; }
let data = { server1: { '.type': 'node', type: 'vless' }, server2: { '.type': 'node', type: 'vless' } };
let number = 0, reloads = 0, applies = 0, running = true, fail_next_reload = false;
let fail_apply = false;
function np_apply_ruleset() { applies++; return fail_apply ? 1 : 0; }
const fake = {
 load: function() {}, commit: function() {},
 get: function(c,s,k) { return k == null ? data[s]?.['.type'] : data[s]?.[k]; },
 set: function(c,s,k,v) { data[s][k] = v; },
 add: function(c,t) { const s = 'device' + (++number); data[s] = { '.name': s, '.type': t }; return s; },
 delete: function(c,s,k) { if (k == null) delete data[s]; else delete data[s][k]; },
 foreach: function(c,t,fn) { for (let s in keys(data)) if (data[s]['.type'] == t) fn(data[s]); }
};
function cursor() { return fake; }
function system(command) {
 if (index(command, ' running ') >= 0) return running ? 0 : 1;
 reloads++;
 if (fail_next_reload) { fail_next_reload = false; return 1; }
 return 0;
}
function check(ok, why) { if (!ok) die(why + '\\n'); }
"""
prefix += re.search(r'^const NP_MAC_RE\s*=.*;', s, re.M).group() + '\n'
checks="""
check(!setDeviceNode({ args: { mac: 'bad', node: 'server1' } }).success, 'invalid MAC accepted');
check(!setDeviceNode({ args: { mac: 'aa:bb:cc:dd:ee:01', node: 'server1;command' } }).success, 'invalid target accepted');
check(!setDeviceNode({ args: { mac: 'aa:bb:cc:dd:ee:01', node: 'missing' } }).success, 'missing target accepted');
core_version = '1.13.0';
check(!setDeviceNode({ args: { mac: 'aa:bb:cc:dd:ee:01', node: 'server1' } }).success, 'unsupported core accepted');
core_version = '1.14.3';
check(number == 0 && reloads == 0, 'validation had side effects');
const first = setDeviceNode({ args: { mac: 'AA:BB:CC:DD:EE:01', node: 'server1' } });
check(first.success && first.applied && reloads == 1, 'route not applied');
check(data.device1.vpn_node == 'server1' && data.device1.mac == 'aa:bb:cc:dd:ee:01', 'device route not saved');
np_prune(fake, 'device1'); check(data.device1 != null, 'route-only device was pruned');
fail_next_reload = true;
check(!setDeviceNode({ args: { mac: 'aa:bb:cc:dd:ee:01', node: 'server2' } }).success, 'failed reload reported success');
check(data.device1.vpn_node == 'server1', 'failed apply did not restore previous choice');
check(reloads == 3, 'rollback did not reload previous configuration');
running = false;
const saved = setDeviceNode({ args: { mac: 'aa:bb:cc:dd:ee:01', node: 'server2' } });
check(saved.success && !saved.applied && reloads == 3, 'saving started a stopped VPN');
check(setDeviceNode({ args: { mac: 'aa:bb:cc:dd:ee:01', node: '' } }).success, 'inherit selection failed');
check(data.device1 == null, 'cleared route-only device not pruned');
running = true;
const direct = setDeviceNode({ args: { mac: 'aa:bb:cc:dd:ee:02', node: 'server1', mode: 'direct' } });
check(direct.success && direct.applied && data.device2.vpn_mode == 'direct' && data.device2.vpn_node == null, 'direct mode not saved or kept a node');
check(!setDeviceNode({ args: { mac: 'aa:bb:cc:dd:ee:02', mode: 'bogus' } }).success, 'unknown mode accepted');
const r0 = reloads;
const block = setDeviceNode({ args: { mac: 'aa:bb:cc:dd:ee:02', node: '', mode: 'block' } });
check(block.success && data.device2.vpn_mode == 'block' && applies == 1 && reloads == r0 + 1, 'block mode not applied through netpause and core');
const r1 = reloads;
check(setDeviceNode({ args: { mac: 'aa:bb:cc:dd:ee:02', node: '', mode: '' } }).success && applies == 2 && reloads == r1, 'leaving block mode did not reapply netpause only');
check(data.device2 == null, 'device back on router defaults not pruned');
fail_apply = true;
check(!setDeviceNode({ args: { mac: 'aa:bb:cc:dd:ee:03', mode: 'block' } }).success && !data.device3, 'failed block persisted');
check(!setPaused({ args: { mac: 'aa:bb:cc:dd:ee:04', paused: true } }).success && !data.device4, 'failed pause persisted');
fail_apply = false;
check(setPaused({ args: { mac: 'aa:bb:cc:dd:ee:04', paused: true } }).success, 'pause failed');
fail_apply = true;
check(!setPaused({ args: { mac: 'aa:bb:cc:dd:ee:04', paused: false } }).success && data.device5.paused == '1', 'failed resume cleared pause');
const failedResume = resumeAll();
check(!failedResume.success && failedResume.resumed === 0 && data.device5.paused === '1', 'failed resume all lost pause');
fail_apply = false;
check(resumeAll().resumed === 1 && !data.device5, 'resume all did not prune pause-only entry');
check(resumeAll().resumed === 0, 'resume all counted twice');
print('PASS: device RPC validation, VPN modes, persistence, rollback, stopped-service behavior and pruning');
"""
with tempfile.TemporaryDirectory(prefix='limcore-device-rpc-') as root:
 f=pathlib.Path(root)/'test.uc';f.write_text(prefix+'\n'.join(functions)+function+checks)
 if args.emit:
  pathlib.Path(args.emit).write_text(f.read_text(),encoding='utf-8')
 else:
  subprocess.run([args.ucode,str(f)],check=True)
