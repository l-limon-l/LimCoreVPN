# SPDX-License-Identifier: GPL-2.0-or-later
# Copyright (C) 2026 l_limon_l
"""Run by test_packets.sh: real packets through the generated firewall, in network namespaces.

A router (with stand-ins for the core, dnsmasq and a service), LAN devices on its br-lan, a guest network
that is not listened to, and an internet that answers on every address and port. Whoever answers a probe
says who it is: DIRECT the internet, TAKEN the core (with the original destination checked), TUN the tun,
ROUTER the router's service, DNS dnsmasq, CLIENT the device behind a port forward, NONE nobody.
"""
import fcntl, json, os, select, signal, socket, struct, subprocess, sys, tempfile, threading, time

HERE = os.path.dirname(os.path.abspath(__file__))
SELF_MARK = 100
DNS_PORT = 5353
SO_ORIGINAL_DST = 80


def spawn(target, *args):
    threading.Thread(target=target, args=args, daemon=True).start()


def ready():
    print('ready', flush=True)


def wait_for_end():
    signal.pause()


# ---- Servers ----

def tcp_server(family, host, port, answer, mark=None):
    s = socket.socket(family, socket.SOCK_STREAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    if family == socket.AF_INET6:
        s.setsockopt(socket.IPPROTO_IPV6, socket.IPV6_V6ONLY, 1)
    if mark:
        s.setsockopt(socket.SOL_SOCKET, socket.SO_MARK, mark)
    s.bind((host, port))
    s.listen(512)

    def loop():
        while True:
            c, _ = s.accept()
            try:
                c.sendall(answer(c) if callable(answer) else answer)
                c.close()
            except OSError:
                pass
    spawn(loop)


def udp_server(family, host, port, answer):
    s = socket.socket(family, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    if family == socket.AF_INET6:
        s.setsockopt(socket.IPPROTO_IPV6, socket.IPV6_V6ONLY, 1)
    s.bind((host, port))

    def loop():
        while True:
            _, peer = s.recvfrom(2048)
            s.sendto(answer, peer)
    spawn(loop)


def role_echo(tag, port, *hosts):
    for host in hosts:
        family = socket.AF_INET6 if ':' in host else socket.AF_INET
        tcp_server(family, host, int(port), tag.encode())
        udp_server(family, host, int(port), tag.encode())
    ready()
    wait_for_end()


def original(c):
    if c.family == socket.AF_INET:
        raw = c.getsockopt(socket.SOL_IP, SO_ORIGINAL_DST, 16)
        host, port = socket.inet_ntop(socket.AF_INET, raw[4:8]), raw[2:4]
    else:
        raw = c.getsockopt(socket.IPPROTO_IPV6, SO_ORIGINAL_DST, 28)
        host, port = socket.inet_ntop(socket.AF_INET6, raw[8:24]), raw[2:4]
    return f'TAKEN {host} {struct.unpack("!H", port)[0]}'.encode()


def tproxy_server(family, host, port):
    """Answers from the original destination, as a transparent proxy does"""
    level, transparent, recv = (socket.SOL_IP, 19, 20) if family == socket.AF_INET else (socket.IPPROTO_IPV6, 75, 74)
    s = socket.socket(family, socket.SOCK_DGRAM)
    s.setsockopt(level, transparent, 1)
    s.setsockopt(level, recv, 1)
    s.bind((host, port))

    def loop():
        while True:
            _, control, _, peer = s.recvmsg(2048, 256)
            for _, kind, raw in control:
                if kind != recv:
                    continue
                to_port = struct.unpack('!H', raw[2:4])[0]
                to = socket.inet_ntop(family, raw[4:8] if family == socket.AF_INET else raw[8:24])
                r = socket.socket(family, socket.SOCK_DGRAM)
                r.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
                r.setsockopt(level, transparent, 1)
                r.setsockopt(socket.SOL_SOCKET, socket.SO_MARK, SELF_MARK)
                r.bind((to, to_port))
                r.sendto(f'TAKEN {to} {to_port}'.encode(), peer)
                r.close()
    spawn(loop)


# ---- The tun: answers UDP with "TUN", TCP with a reset; "inject" lines on stdin send packets out of it ----

def checksum(data):
    data += b'\0' * (len(data) % 2)
    total = sum(struct.unpack(f'!{len(data) // 2}H', data))
    while total >> 16:
        total = (total & 0xffff) + (total >> 16)
    return ~total & 0xffff


def packet(src, dst, proto, segment, sum_at):
    """src, dst: packed addresses"""
    pseudo = src + dst + (struct.pack('!BBH', 0, proto, len(segment)) if len(src) == 4
                          else struct.pack('!II', len(segment), proto))
    value = checksum(pseudo + segment) or 0xffff
    segment = segment[:sum_at] + struct.pack('!H', value) + segment[sum_at + 2:]
    if len(src) == 16:
        return struct.pack('!IHBB', 6 << 28, len(segment), proto, 64) + src + dst + segment
    head = struct.pack('!BBHHHBBH', 0x45, 0, 20 + len(segment), 1, 0, 64, proto, 0) + src + dst
    return head[:10] + struct.pack('!H', checksum(head)) + head[12:] + segment


def udp_packet(src, sport, dst, dport, data):
    return packet(src, dst, 17, struct.pack('!HHHH', sport, dport, 8 + len(data), 0) + data, 6)


def tcp_packet(src, sport, dst, dport, seq, ack, flags):
    return packet(src, dst, 6, struct.pack('!HHIIBBHHH', sport, dport, seq, ack, 5 << 4, flags, 1000, 0, 0), 16)


TUN_PEER = (socket.inet_aton('172.19.0.2'), socket.inet_pton(socket.AF_INET6, 'fd99::2'))


def tun_device(name):
    fd = os.open('/dev/net/tun', os.O_RDWR)
    fcntl.ioctl(fd, 0x400454ca, struct.pack('16sH', name.encode(), 0x1001))     # TUNSETIFF, TUN without header
    seen = {}

    def loop():
        while True:
            p = os.read(fd, 4096)
            if p[0] >> 4 == 4:
                proto, src, dst, body = p[9], p[12:16], p[16:20], p[(p[0] & 15) * 4:]
            else:
                proto, src, dst, body = p[6], p[8:24], p[24:40], p[40:]
            if proto not in (6, 17):
                continue
            sport, dport = struct.unpack('!HH', body[:4])
            if dst in TUN_PEER:       # an answer to an injected packet
                seen[dport] = body[8:].decode('latin1') if proto == 17 else ('RESET' if body[13] & 4 else 'SYNACK')
            elif proto == 17:
                os.write(fd, udp_packet(dst, dport, src, sport, b'TUN'))
            elif not body[13] & 4:
                seq = struct.unpack('!I', body[4:8])[0]
                os.write(fd, tcp_packet(dst, dport, src, sport, 0, seq + 1 & 0xffffffff, 0x14))
    spawn(loop)
    return fd, seen


def role_core(tun, hosts):
    for family, any_host, local in ((socket.AF_INET, '0.0.0.0', '127.0.0.1'), (socket.AF_INET6, '::', '::1')):
        tcp_server(family, any_host, 5331, original, SELF_MARK)
        tproxy_server(family, local, 5332)
        tcp_server(family, any_host, DNS_PORT, b'DNS')
        udp_server(family, any_host, DNS_PORT, b'DNS')
    for host in hosts.split(','):
        family = socket.AF_INET6 if ':' in host else socket.AF_INET
        for port in (443, 444):
            tcp_server(family, host, port, b'ROUTER')
            udp_server(family, host, port, b'ROUTER')
    fd, seen = tun_device(tun)
    for key in ('addr add 172.19.0.1/30', '-6 addr add fd99::1/64 nodad'):
        subprocess.run(['ip', *key.split(), 'dev', tun], check=True)
    subprocess.run(['ip', 'link', 'set', tun, 'up'], check=True)
    for v6, host in (('-4', '0.0.0.0/0'), ('-6', '::/0')):
        subprocess.run(['ip', v6, 'route', 'add', 'default', 'dev', tun, 'table', '102'], check=True)
    ready()
    first = 0
    for line in sys.stdin:                                      # inject: [[proto, dst, port], ...]
        asked = json.loads(line)
        first += 100                                            # no connection of an earlier configuration
        for i, (proto, dst, port) in enumerate(asked, first):
            v6 = ':' in dst
            src = TUN_PEER[v6]
            to = socket.inet_pton(socket.AF_INET6 if v6 else socket.AF_INET, dst)
            os.write(fd, udp_packet(src, 40000 + i, to, port, b'hi') if proto == 'udp'
                     else tcp_packet(src, 40000 + i, to, port, 1, 0, 2))
        time.sleep(1)
        print(json.dumps([seen.get(40000 + i, 'NONE') for i in range(first, first + len(asked))]), flush=True)


# ---- Probes ----

def probe(proto, dst, port, opt):
    family = socket.AF_INET6 if ':' in dst else socket.AF_INET
    s = socket.socket(family, socket.SOCK_DGRAM if proto == 'udp' else socket.SOCK_STREAM)
    try:
        s.settimeout(opt.get('timeout', 2.5))
        if 'mark' in opt:
            s.setsockopt(socket.SOL_SOCKET, socket.SO_MARK, opt['mark'])
        if 'dev' in opt:
            s.setsockopt(socket.SOL_SOCKET, socket.SO_BINDTODEVICE, opt['dev'].encode())
        if 'src' in opt:
            s.setsockopt(*((socket.SOL_IP, 15, 1) if family == socket.AF_INET else (socket.IPPROTO_IPV6, 78, 1)))
            s.bind((opt['src'], opt.get('sport', 0)))
        elif 'sport' in opt:
            s.bind(('::' if family == socket.AF_INET6 else '0.0.0.0', opt['sport']))
        s.connect((dst, port))
        if proto == 'udp':
            s.send(opt.get('payload', 'hi').encode())
        answer = s.recv(200).decode()
        if answer.startswith('TAKEN'):
            return 'TAKEN' if answer == f'TAKEN {dst} {port}' else f'WRONG {answer}'
        return answer or 'EMPTY'
    except PermissionError:
        # A local nft output drop is reported by send() immediately.
        return 'DENIED'
    except ConnectionRefusedError:
        return 'TUN' if proto == 'tcp' else 'REFUSED'
    except (socket.timeout, OSError) as e:
        return 'NONE' if isinstance(e, socket.timeout) else f'ERROR {e}'
    finally:
        s.close()


def role_probe():
    asked = json.load(sys.stdin)
    out = [None] * len(asked)

    def one(i):
        out[i] = probe(*asked[i])
        if out[i] == 'NONE' and not asked[i][3].get('once'):    # a lost packet is no verdict
            out[i] = probe(*asked[i])
    threads = [threading.Thread(target=one, args=(i,)) for i in range(len(asked))]
    for t in threads:
        t.start()
        time.sleep(0.002)
    for t in threads:
        t.join()
    json.dump(out, sys.stdout)


# ---- The network ----

def sh(command, **kw):
    r = subprocess.run(command, shell=True, capture_output=True, text=True, **kw)
    if r.returncode:
        raise SystemExit(f'{command}: {r.stderr.strip()}')
    return r.stdout


DEVICES = {     # name: number
    'plain': 11, 'direct': 12, 'node': 13, 'gaming': 14, 'global': 15, 'listed': 16, 'unproxied': 17
}
def mac(n): return f'02:00:00:00:00:{n}'

DST = {
    'plain': ('8.8.8.8', '2606::8'), 'proxied': ('9.9.9.9', '2606::9'), 'proxied reserved': ('10.9.9.9', 'fd09::9'),
    'bypassed': ('1.1.1.1', '2606::1'), 'reserved': ('10.1.1.1', '2001:db8::1'), 'telegram': ('149.154.167.50', None),
    'rockstar': ('192.81.241.10', None), 'epic': ('104.18.124.108', None),
    'fakeip': ('198.18.0.5', 'fc00::5'), 'listed': ('7.7.7.7', '2a07::7'), 'voice': ('6.6.6.6', None),
    'router': ('5.5.5.1', '2a00:5::1'), 'router lan': ('192.168.77.1', 'fd77::1')
}

FW4 = '''flush ruleset
table inet fw4 {
	chain forward {
		type filter hook forward priority filter; policy drop;
%(forward)s
		ct state vmap { established : accept, related : accept }
		iifname { "br-lan", "br-guest", "singtun0" } oifname "wan" accept
		ct status dnat accept
	}
	chain input {
		type filter hook input priority filter; policy drop;
%(input)s
		iifname "lo" accept
		ct state vmap { established : accept, related : accept }
		iifname { "br-lan", "br-guest" } accept
		meta l4proto { icmp, ipv6-icmp } accept
	}
	chain dstnat {
		type nat hook prerouting priority dstnat; policy accept;
		iifname "wan" udp dport 7777 dnat ip to 192.168.77.11:7777
		iifname "wan" tcp dport 7777 dnat ip to 192.168.77.11:7777
	}
	chain mangle_prerouting { type filter hook prerouting priority mangle; policy accept; }
	chain mangle_output { type route hook output priority mangle; policy accept; }
%(post)s
}
'''


class Network:
    def __init__(self, prefix):
        self.prefix, self.children = prefix, []
        self.tmp = tempfile.mkdtemp(prefix=prefix)

    def ns(self, name):
        return f'{self.prefix}-{name}'

    def run(self, name, command, **kw):
        return sh(f'ip netns exec {self.ns(name)} {command}', **kw)

    def add(self, name):
        sh(f'ip netns add {self.ns(name)}')
        self.run(name, 'ip link set lo up')
        for key in ('ipv4.conf.all.rp_filter=0', 'ipv4.conf.default.rp_filter=0', 'ipv6.conf.default.accept_dad=0',
                    'ipv6.conf.all.disable_ipv6=0', 'ipv6.conf.default.disable_ipv6=0'):
            self.run(name, f'sysctl -qw net.{key}')

    def link(self, name, dev, peer_dev):
        sh(f'ip link add {dev} netns {self.ns(name)} type veth peer name {peer_dev} netns {self.ns("router")}')
        self.run('router', f'ip link set {peer_dev} up')

    def start(self, name, *args):
        p = subprocess.Popen(['ip', 'netns', 'exec', self.ns(name), sys.executable, __file__, *args],
                             stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
        self.children.append(p)
        if p.stdout.readline().strip() != 'ready':
            raise SystemExit(f'{args[0]} in {name} did not start')
        return p

    def build(self):
        self.add('router')
        self.run('router', 'sysctl -qw net.ipv4.ip_forward=1 net.ipv6.conf.all.forwarding=1')
        # With br_netfilter loaded the bridge would run the IP hooks itself, and ip_rcv would then drop tproxy's socket
        for key in ('iptables', 'ip6tables'):
            if os.path.exists(f'/proc/sys/net/bridge/bridge-nf-call-{key}'):
                self.run('router', f'sysctl -qw net.bridge.bridge-nf-call-{key}=0')
        for bridge, n in (('br-lan', 77), ('br-guest', 78)):
            self.run('router', f'ip link add {bridge} type bridge')
            self.run('router', f'ip addr add 192.168.{n}.1/24 dev {bridge}')
            self.run('router', f'ip -6 addr add fd{n}::1/64 dev {bridge} nodad')
            self.run('router', f'ip link set {bridge} up')
        for name, n in [*DEVICES.items(), ('guest', 18)]:
            net, bridge = (78, 'br-guest') if name == 'guest' else (77, 'br-lan')
            self.add(name)
            self.link(name, 'eth0', f'p{n}')
            self.run('router', f'ip link set p{n} master {bridge}')
            self.run(name, f'ip link set eth0 address {mac(n)} up')
            self.run(name, f'ip addr add 192.168.{net}.{n}/24 dev eth0')
            self.run(name, f'ip -6 addr add fd{net}::{n}/64 dev eth0 nodad')
            self.run(name, f'ip route add default via 192.168.{net}.1')
            self.run(name, f'ip -6 route add default via fd{net}::1')

        self.add('internet')
        self.link('internet', 'eth0', 'wan')
        self.run('internet', 'ip link set eth0 up')
        for name, dev, n in (('router', 'wan', 1), ('internet', 'eth0', 2)):
            self.run(name, f'ip addr add 5.5.5.{n}/24 dev {dev}')
            self.run(name, f'ip -6 addr add 2a00:5::{n}/64 dev {dev} nodad')
        self.run('router', 'ip route add default via 5.5.5.2')
        self.run('router', 'ip -6 route add default via 2a00:5::2')
        for net in ('192.168.76.0/22', '172.19.0.0/30'):
            self.run('internet', f'ip route add {net} via 5.5.5.1')
        for net in ('fd77::/64', 'fd78::/64', 'fd99::/64'):
            self.run('internet', f'ip -6 route add {net} via 2a00:5::1')
        self.run('internet', 'ip route add local default dev lo table main')
        self.run('internet', 'ip -6 route add local default dev lo table main')
        self.run('internet', 'nft -f -', input='table inet any {\nchain p {\ntype nat hook prerouting priority dstnat\n'
                 'iifname "eth0" meta l4proto { tcp, udp } redirect to :9\n}\n}\n')

        for family, host in (('-4', '0.0.0.0/0'), ('-6', '::/0')):
            self.run('router', f'ip {family} rule add fwmark 101/0xff lookup 100')
            self.run('router', f'ip {family} route add local {host} dev lo table 100')
            self.run('router', f'ip {family} rule add fwmark 102/0xff lookup 102')

        self.start('internet', 'echo', 'DIRECT', '9', '0.0.0.0', '::')
        self.start('plain', 'echo', 'CLIENT', '7777', '0.0.0.0', '::')
        self.core = self.start('router', 'core', 'singtun0', '5.5.5.1,192.168.77.1,2a00:5::1,fd77::1')
        time.sleep(1)

    def generate(self, config):
        uci = f'{self.tmp}/uci.json'
        with open(uci, 'w') as f:
            json.dump(config, f)
        os.makedirs(f'{self.tmp}/lists', exist_ok=True)
        with open(f'{self.tmp}/lists/itdoginfo__telegram.txt', 'w') as f:
            f.write(RULE_LIST)
        r = subprocess.run(['ucode', '-L', 'stub', 'firewall.uc'], cwd=HERE, capture_output=True, text=True,
                           env={**os.environ, 'LIMCORE_TEST_UCI': uci, 'LIMCORE_FW_DIR': f'{self.tmp}/fw',
                                'LIMCORE_IPLIST_DIR': f'{self.tmp}/lists'})
        if r.returncode or r.stderr:
            raise SystemExit(f'firewall.uc: {r.stderr}')
        part = lambda name: open(f'{self.tmp}/fw/fw4_{name}.nft').read()
        return FW4 % {name: part(name) for name in ('forward', 'input', 'post')}

    def load(self, text):
        for flag in ('-c ', ''):
            r = subprocess.run(f'ip netns exec {self.ns("router")} nft {flag}-f -', shell=True, input=text,
                               capture_output=True, text=True)
            if r.returncode:
                return r.stderr
        return None

    def probes(self, by_source):
        jobs = {}
        for name, asked in by_source.items():
            jobs[name] = subprocess.Popen(['ip', 'netns', 'exec', self.ns(name), sys.executable, __file__, 'probe'],
                                          stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
            jobs[name].stdin.write(json.dumps(asked))
            jobs[name].stdin.close()
        out = {}
        for name, p in jobs.items():
            out[name] = json.loads(p.stdout.read() or '[]')
            p.wait()
        return out

    def inject(self, asked):
        self.core.stdin.write(json.dumps(asked) + '\n')
        self.core.stdin.flush()
        return json.loads(self.core.stdout.readline())

    def close(self):
        for p in self.children:
            p.kill()
        subprocess.run(['rm', '-rf', self.tmp])


# ---- The configurations and what each has to do ----

MECHANISM = {   # what answers when taken: tcp, udp
    'redirect': ('TAKEN', None), 'redirect_tproxy': ('TAKEN', 'TAKEN'), 'redirect_tun': ('TAKEN', 'TUN'), 'tun': ('TUN', 'TUN')
}
COMMON = (22, 53, 80, 143, 443, 465, 587, 853, 873, 993, 995, 8080, 8443, 9418)
# The cached list of the telegram rule in mode rules: a plain group and one limited to voice ports
RULE_LIST = '# test\n7.7.7.0/24\n2a07::/16\n6.6.6.0/24 udp 50000-65535\n'
DOH = ('8.8.8.8', '1.1.1.1', '9.9.9.9')     # the test's addresses that are public resolvers too


def configuration(mode, v6, ports, lan_mode='disabled', routing='global', listen=True, **more):
    control = {
        '.type': 'limcore', 'lan_proxy_mode': lan_mode,
        'lan_gaming_mode_ipv4_ips': ['192.168.77.14'], 'lan_gaming_mode_ipv6_ips': ['fd77::14'],
        'lan_global_proxy_ipv4_ips': '192.168.77.15/32', 'lan_global_proxy_ipv6_ips': 'fd77::15/128',
        'lan_proxy_ipv4_ips': ['192.168.77.16'], 'lan_proxy_ipv6_ips': ['::16/::ffff'],
        'lan_direct_mac_addrs': [mac(17).upper()],
        'wan_proxy_ipv4_ips': ['9.9.9.9', '10.9.9.0/24'], 'wan_proxy_ipv6_ips': ['2606::9', 'fd09::/16'],
        'wan_direct_ipv4_ips': ['1.1.1.1'], 'wan_direct_ipv6_ips': ['2606::1'],
    }
    if listen:
        control['listen_interfaces'] = ['br-lan']
    config = {'.type': 'limcore', 'proxy_mode': mode, 'ipv6_support': '1' if v6 else '0', 'routing_mode': routing,
              'routing_port': ports, 'main_node': 'n', 'main_udp_node': 'n'}
    infra = {'.type': 'limcore'}
    for key, value in more.items():
        (infra if key == 'dns_redirect' else config)[key] = value
    return {
        'limcore': {
            'config': config, 'control': control, 'infra': infra, 'server': {'.type': 'limcore', 'enabled': '1'},
            'd1': {'.type': 'device', 'mac': mac(12), 'vpn_mode': 'direct'},
            'd2': {'.type': 'device', 'mac': mac(13), 'vpn_mode': 'node', 'vpn_node': 'x'},
            's1': {'.type': 'server', 'enabled': '1', 'firewall': '1', 'port': '443'},
            'r1': {'.type': 'proxy_ru_rule', 'enabled': '1', 'source': 'steam'},
            'r2': {'.type': 'proxy_ru_rule', 'enabled': '1', 'source': 'telegram'}
        },
        'dhcp': {'d': {'.type': 'dnsmasq', 'port': str(DNS_PORT)}}
    }


def device_verdict(who, dst, lan_mode, routing, listen):
    """Section 3, by hand: P pass, T take, L by port"""
    if who == 'guest' and listen:
        return 'P'
    if who == 'direct':
        return 'P'
    if who != 'node':
        if lan_mode == 'listed_only' and who != 'listed' or lan_mode == 'except_listed' and who == 'unproxied':
            return 'P'
    if who == 'router' and dst == 'bypassed':
        return 'P'
    if dst.startswith('proxied'):
        return 'T' if who == 'node' else 'L'
    if dst == 'reserved':
        return 'P'
    if who == 'node':
        return 'T'
    if who == 'global' and routing != 'custom':
        return 'L'
    if dst == 'bypassed':
        return 'P'
    return 'T' if who == 'gaming' else 'L'


def expectations(mode, v6, ports, lan_mode='disabled', routing='global', listen=True, **more):
    """source: [(row of section 3, expected, probe)]"""
    out = {}
    taken = dict(zip(('tcp', 'udp'), MECHANISM[mode]))
    if more.get('main_node') == 'nil' and 'tun' in mode:
        taken = {p: 'NONE' if t == 'TUN' else t for p, t in taken.items()}
    if more.get('main_udp_node') == 'nil' and mode == 'redirect_tproxy' and routing == 'global':
        taken['udp'] = None

    def want(source, row, verdict, proto, dst, port, **opt):
        if opt.pop('off', False) or not taken[proto] or (':' in dst and not v6):
            verdict = 'P' if verdict in 'TLP' else verdict
        if verdict == 'L':
            verdict = 'T' if ports == 'all' or port in COMMON else 'P'
        answer = {'T': 'TUN' if taken[proto] == 'NONE' and source == 'router' else taken[proto], 'P': 'DIRECT'}.get(verdict, verdict)
        if answer == 'NONE':
            opt.update(once=True, timeout=1)
        out.setdefault(source, []).append((row, answer, (proto, dst, port, opt)))

    for proto in ('tcp', 'udp'):
        for family in (0, 1):
            for who in [*DEVICES, 'guest', 'router']:
                for dst in ('plain', 'proxied', 'proxied reserved', 'bypassed', 'reserved'):
                    for port in (443, 5555):
                        verdict = device_verdict(who, dst, 'disabled' if who == 'router' else lan_mode, routing, listen)
                        want(who, f'{who} -> {dst}', verdict, proto, DST[dst][family], port)
            for dst in ('router', 'router lan'):
                for who in ('plain', 'node', 'gaming'):
                    want(who, f'{who} -> the {dst} address', 'ROUTER', proto, DST[dst][family], 443)
            want('router', 'the core itself', 'P', proto, DST['plain'][family], 443, mark=SELF_MARK)
            # From the internet: the router's own service answers, and only where a server rule lets it
            src = DST['plain'][family]
            want('internet', 'server rule, replies of the router', 'ROUTER', proto, DST['router'][family], 443, src=src)
            want('internet', 'no server rule', 'NONE', proto, DST['router'][family], 444, src=src)
            # DNS
            hijack = more.get('dns_redirect') != '0'
            rest = 'P' if proto == 'udp' else 'T' if ports == 'all' or 53 in COMMON else 'P'
            for who in ('plain', 'direct'):
                want(who, 'DNS of a device', 'DNS' if hijack else 'P' if who == 'direct' or lan_mode == 'listed_only' else rest,
                     proto, DST['plain'][family], 53)
            want('guest', 'DNS of a guest', 'P' if listen else 'DNS' if hijack else rest, proto, DST['plain'][family], 53)
            want('router', 'DNS of the router', 'L', proto, DST['plain'][family], 53)
        want('internet', 'port forward, replies of the device', 'CLIENT', proto, '5.5.5.1', 7777, src='8.8.8.8')
        # Ports
        for port, on in ((3478, False), (51412, False), (51413, False), (27020, False and proto == 'tcp'
                         and routing not in ('custom', 'global'))):
            verdict = 'L' if ports == 'all' else 'T' if on else 'P'
            if lan_mode != 'listed_only':
                want('plain', f'port {port}', verdict, proto, '8.8.8.8', port)
            want('router', f'port {port}', verdict, proto, '8.8.8.8', port)
        for who in ('router',) if lan_mode == 'listed_only' else ('plain', 'router'):
            want(who, 'Telegram on any port', 'L', proto,
                 DST['telegram'][0], 5555)
        # Rockstar's games go direct in proxy_banned_ru, calls proxied or not; elsewhere as any traffic
        if lan_mode != 'listed_only':
            game = False    # the game rows went with ports in the Russia mode (2.5.5)
            calls = 'L' if ports == 'all' else 'P'
            if proto == 'udp':
                want('plain', 'GTA P2P', 'P' if game else calls, proto, DST['plain'][0], 51000, sport=6672)
                want('plain', 'Rockstar UDP', 'P' if game else calls, proto, DST['plain'][0], 61456)
            want('plain', 'Rockstar 443', 'P' if game else 'L', proto, DST['rockstar'][0], 443)
            want('plain', 'Epic Online Services 443', 'P' if game else 'L', proto, DST['epic'][0], 443)
    if mode == 'redirect_tun':
        want('router', 'already going to the tun', 'TUN', 'tcp', '8.8.8.8', 443, dev='singtun0')
    return out


def rule_verdict(who, dst, lan_mode, listen, proto, port):
    """Section 3a, by hand: P pass, T take"""
    if who == 'guest' and listen or who == 'direct':
        return 'P'
    if who not in ('node', 'router'):
        if lan_mode == 'listed_only' and who != 'listed' or lan_mode == 'except_listed' and who == 'unproxied':
            return 'P'
    if who == 'router' and dst in ('bypassed', 'reserved', 'plain', 'epic'):
        return 'P'
    if dst in ('fakeip', 'proxied', 'proxied reserved'):
        return 'T'
    if dst == 'reserved':
        return 'P'
    if who in ('node', 'global'):
        return 'T'
    if dst == 'bypassed':
        return 'P'
    if who == 'gaming':
        return 'T'
    if dst in ('listed', 'telegram'):
        return 'T'
    if dst == 'voice':
        return 'T' if proto == 'udp' and 50000 <= port <= 65535 else 'P'
    return 'P'


def rule_expectations(mode, v6, ports, lan_mode='disabled', routing='proxy_banned_ru', listen=True, **more):
    """Interception by rules: only FakeIP, the user's proxy list and the rules' lists are taken, on any port"""
    out = {}
    taken = dict(zip(('tcp', 'udp'), MECHANISM[mode]))
    doh = more.get('block_doh', '1') == '1'

    def want(source, row, verdict, proto, dst, port, **opt):
        if dst is None or (':' in dst and not v6):
            return
        if not taken[proto] and verdict == 'T':
            verdict = 'P'
        answer = {'T': taken[proto], 'P': 'DIRECT'}.get(verdict, verdict)
        out.setdefault(source, []).append((row, answer, (proto, dst, port, opt)))

    for proto in ('tcp', 'udp'):
        for family in (0, 1):
            for who in [*DEVICES, 'guest', 'router']:
                for dst in ('plain', 'proxied', 'proxied reserved', 'bypassed', 'reserved', 'fakeip', 'listed', 'voice'):
                    for port in (443, 5555, 51000):
                        verdict = rule_verdict(who, dst, 'disabled' if who == 'router' else lan_mode, listen, proto, port)
                        if doh and who != 'router' and verdict == 'P' and port == 443 and DST[dst][family] in DOH and \
                                (who != 'guest' or not listen):
                            # rejected: a refused connection (ICMP is rate-limited, so a UDP probe may see nothing)
                            verdict = 'TUN' if proto == 'tcp' else 'REFUSED|NONE'
                        want(who, f'rules: {who} -> {dst} {port}', verdict, proto, DST[dst][family], port)
            src = DST['plain'][family]
            want('internet', 'rules: server rule, replies of the router', 'ROUTER', proto, DST['router'][family], 443, src=src)
            for who in ('plain', 'direct'):
                want(who, 'rules: DNS of a device is always redirected', 'DNS', proto, DST['plain'][family], 53)
            want('router', 'rules: DNS of the router', 'P', proto, DST['plain'][family], 53)
        want('internet', 'rules: port forward, replies of the device', 'CLIENT', proto, '5.5.5.1', 7777, src='8.8.8.8')
        want('plain', 'rules: Telegram, built in', 'T' if lan_mode != 'listed_only' else 'P', proto, DST['telegram'][0], 5555)
        want('plain', 'rules: Rockstar 443', 'P', proto, DST['rockstar'][0], 443)
        want('plain', 'rules: Epic 443', 'P', proto, DST['epic'][0], 443)
        for port in (3478, 51412, 27020):
            want('plain', f'rules: port {port} is not looked at', 'P', proto, '8.8.4.8', port)
    want('plain', 'rules: GTA P2P', 'P', 'udp', '8.8.4.8', 51000, sport=6672)
    want('plain', 'rules: GTA P2P to 443', 'P', 'udp', '8.8.4.8', 443, sport=6672)
    want('plain', 'rules: UDP 6672', 'P', 'udp', '8.8.4.8', 6672)
    return out


CONFIGURATIONS = [
    ('torrent: global tun', dict(mode='tun', v6=True, ports='all', no_proxy_torrents='1')),
    ('torrent: selective tproxy', dict(mode='redirect_tproxy', v6=True, ports='all', routing='proxy_banned_ru',
                                      no_proxy_torrents='1')),
    ('redirect, every port', dict(mode='redirect', v6=True, ports='all')),
    ('redirect+tproxy, every port, IPv4 only', dict(mode='redirect_tproxy', v6=False, ports='all')),
    ('redirect+tproxy, every port', dict(mode='redirect_tproxy', v6=True, ports='all')),
    ('redirect+tproxy, common ports', dict(mode='redirect_tproxy', v6=True, ports='common')),
    ('redirect+tproxy, common ports and calls', dict(mode='redirect_tproxy', v6=True, ports='common', proxy_calls='1')),
    ('redirect+tproxy, listed only', dict(mode='redirect_tproxy', v6=True, ports='all', lan_mode='listed_only')),
    ('redirect+tproxy, except listed, common ports', dict(mode='redirect_tproxy', v6=True, ports='common', lan_mode='except_listed')),
    ('redirect+tproxy, custom', dict(mode='redirect_tproxy', v6=True, ports='common', routing='custom')),
    ('redirect+tproxy, global, no UDP node', dict(mode='redirect_tproxy', v6=True, ports='all', routing='global', main_udp_node='nil')),
    ('redirect+tproxy, no listen_interfaces, no DNS hijack', dict(mode='redirect_tproxy', v6=False, ports='all', listen=False,
                                                               dns_redirect='0')),
    ('redirect+tun, every port', dict(mode='redirect_tun', v6=True, ports='all')),
    ('redirect+tun, common ports and calls', dict(mode='redirect_tun', v6=True, ports='common', proxy_calls='1')),
    ('tun, every port', dict(mode='tun', v6=True, ports='all')),
    ('tun, IPv4 only, no DNS hijack', dict(mode='tun', v6=False, ports='all', dns_redirect='0')),
    ('tun, common ports and calls, listed only', dict(mode='tun', v6=True, ports='common', proxy_calls='1', lan_mode='listed_only')),
    ('tun, except listed, no listen_interfaces', dict(mode='tun', v6=True, ports='all', lan_mode='except_listed', listen=False)),
    ('tun without a main node', dict(mode='tun', v6=True, ports='common', main_node='nil')),
    ('rules: redirect+tproxy', dict(mode='redirect_tproxy', v6=True, ports='common', proxy_calls='1', routing='proxy_banned_ru',
                                    dns_redirect='0')),
    ('rules: redirect+tproxy, IPv4 only, DoH blocked', dict(mode='redirect_tproxy', v6=False, ports='all', routing='proxy_banned_ru',
                                                          block_doh='1')),
    ('rules: redirect+tproxy, listed only', dict(mode='redirect_tproxy', v6=True, ports='all', lan_mode='listed_only',
                                                 routing='proxy_banned_ru')),
    ('rules: redirect', dict(mode='redirect', v6=True, ports='all', routing='proxy_banned_ru', block_doh='0')),
    ('rules: redirect+tun', dict(mode='redirect_tun', v6=True, ports='all', routing='proxy_banned_ru', block_doh='0')),
    ('rules: tun, except listed, no listen_interfaces', dict(mode='tun', v6=True, ports='all', lan_mode='except_listed', listen=False,
                                                             routing='proxy_banned_ru', block_doh='1')),
]

# Marks under a mask: fw4's syntax, and the other bits have to survive
MASKED = {'tproxy_mark': '0x65/0xff', 'self_mark': '0x64/0xff', 'tun_mark': '0x66/0xff'}

KERNEL = {
    'redirect': 'chain c {\ntype nat hook prerouting priority dstnat\nmeta l4proto tcp redirect to :5\n}\n',
    'nat in output': 'chain c {\ntype nat hook output priority filter - 105\nmeta l4proto tcp redirect to :5\n}\n',
    'tproxy': 'chain c {\ntype filter hook prerouting priority mangle\nmeta nfproto ipv4 meta l4proto udp tproxy ip to 127.0.0.1:5\n'
              'meta nfproto ipv6 meta l4proto udp tproxy ip6 to [::1]:5\n}\n',
    'fib': 'chain c {\ntype filter hook prerouting priority mangle\nfib daddr type local counter\n}\n',
    'route chain': 'chain c {\ntype route hook output priority mangle\nmeta mark set 1\n}\n',
}


def main(prefix):
    net = Network(prefix)
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(143))
    failed = total = 0
    try:
        net.build()
        missing = []
        for what, text in KERNEL.items():
            r = subprocess.run(f'ip netns exec {net.ns("router")} nft -f -', shell=True, text=True, capture_output=True,
                               input=f'flush ruleset\ntable inet t {{\n{text}}}\n')
            if r.returncode:
                missing.append(what)
                print(f'NOT TESTED: this kernel has no {what}: {r.stderr.strip().splitlines()[0]}')

        only = os.environ.get('ONLY', '')
        for title, options in CONFIGURATIONS:
            if only not in title:
                continue
            for masked in (False, True):
                config = configuration(**options)
                if masked:
                    config['limcore']['infra'].update(MASKED)
                error = net.load(net.generate(config))
                if error:
                    failed += 1
                    total += 1
                    print(f'FAIL {title}: nft: {error}')
                    break
                if masked:
                    total += 1      # loaded; packets are sent once
                    if title not in ('redirect+tproxy, every port', 'redirect+tun, every port', 'tun, every port',
                                     'rules: redirect+tproxy'):
                        continue
                expected = (rule_expectations if options.get('routing') == 'proxy_banned_ru' else expectations)(**options)
                if title.startswith('torrent:'):
                    for source in ('router', 'node', 'plain'):
                        for dst in DST['proxied']:
                            for prefix in ('d1:ad', 'd1:rd', 'd2:ip6:1234561:rd', 'd2:ip18:1234567890123456781:rd', 'd1:xd'):
                                body = prefix + '2:id20:abcdefghijabcdefghije1:q4:ping1:t2:aa1:y1:qe'
                                answer = 'DENIED' if source == 'router' else 'NONE'
                                if prefix == 'd1:xd':
                                    answer = MECHANISM[options['mode']][1]
                                expected[source].append(('DHT ' + prefix, answer,
                                                         ('udp', dst, 42359, dict(payload=body, timeout=0.7, once=True))))
                if masked:          # a foreign bit on the router's own packets: still the core's, still taken
                    expected = {'router': [(f'masked marks: {row}', answer, (p, d, port, {**opt, 'mark': opt.get('mark', 0) | 0x100}))
                                           for row, answer, (p, d, port, opt) in expected['router']]}
                got = net.probes({name: [e[2] for e in es] for name, es in expected.items()})
                bad = 0
                for name, es in expected.items():
                    for (row, answer, asked), seen in zip(es, got[name]):
                        total += 1
                        if seen not in answer.split('|'):
                            bad += 1
                            if bad <= 12:
                                print(f'FAIL {title}: {row}: {name} {" ".join(map(str, asked[:3]))}: {seen}, expected {answer}')
                if 'tun' in options['mode'] and not masked:
                    main_node = options.get('main_node') != 'nil'
                    asked = [(p, DST[d][f], port) for p in ('udp', 'tcp') for f in (0, 1)
                             for d, port in (('plain', 443), ('router', 444))]
                    for (p, d, port), seen in zip(asked, net.inject(asked)):
                        total += 1
                        answer = ('DIRECT' if p == 'udp' else 'SYNACK') if port == 443 else \
                            'NONE' if not main_node else 'ROUTER' if p == 'udp' else 'SYNACK'
                        if seen != answer:
                            bad += 1
                            print(f'FAIL {title}: from the tun: {p} {d} {port}: {seen}, expected {answer}')
                failed += bad
                print(f'{"FAIL" if bad else "ok  "} {title}{" (masked marks)" if masked else ""}: '
                      f'{sum(map(len, expected.values()))} probes, {bad} wrong', flush=True)
        print(f'{total} checks, {failed} failed')
        return 1 if failed or missing else 0
    finally:
        net.close()


if __name__ == '__main__':
    role, args = sys.argv[1], sys.argv[2:]
    if role == 'main':
        sys.exit(main(*args))
    {'echo': role_echo, 'core': role_core, 'probe': role_probe}[role](*args)
