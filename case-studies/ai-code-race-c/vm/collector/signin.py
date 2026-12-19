#!/usr/bin/python3
"""Arm C collector sign-in helper (Amendment C4). Operator runs it with sudo.

  signin.py new-slot  EVIDENCE NAME     NAME = dryrun-* | claude-* | openai-*  (empty, sealed slot)
  signin.py dry-run   EVIDENCE NAME     NIC disconnected; dryrun-* slot; versions, help, server check
  signin.py STEP      EVIDENCE NAME     NIC connected; STEP = claude-login | claude-connect | openai-login

Each step runs ONE fixed command in a fresh confined unit as `collector`. Online steps switch the
collector firewall to an exact-IP `signin` phase, re-prove confinement inside the real online unit,
then relay the login through a pty and a host-only mailbox, and always restore `closed`.
No prompt, model or `run` command exists here, so no model request is possible.
It never reads credential stores and never logs pty output, codes or URLs.
"""

import hashlib
import html
import ipaddress
import json
import os
from pathlib import Path
import pty
import pwd
import grp
import re
import secrets
import select
import signal
import socket
import stat
import struct
import subprocess
import sys
import tempfile
import termios
import tty
import fcntl
import urllib.parse
from http.server import BaseHTTPRequestHandler, HTTPServer

import guest_guard as guard
from render_egress import TABLE, render

BIN = Path("/opt/armc-collector/bin")
TOOLS = {
    "claude": "f390eaa0814e6a1bff74cbb47acb74cb9c89d30ced809fe0af5af00c7bfe8ebb",
    "opencode": "e6543f6e5c39c40971ba38afd1819ac852c29ac735b5a89065d3d148d47f27ad",
}
ROOT = Path("/var/lib/armc-collector")
SLOTS = ROOT / "slots"
STATE = ROOT / "slot-state"
NET = ROOT / "net"
SLOT_DIRS = ("home", "config", "cache", "data", "state", "runtime", "tmp", "claude", "work")
NAME = re.compile(r"(dryrun|claude|openai)-[a-z0-9][a-z0-9-]{1,24}")
# Allowed order of steps per slot kind; each step runs at most once.
PROGRESSION = {"dryrun": ("dry-run",), "claude": ("claude-login", "claude-connect"), "openai": ("openai-login",)}

# Names the VM-side clients contact during sign-in. The authorize pages themselves open in the
# owner's Windows browser. Sources: code.claude.com/docs/en/network-config; OpenCode v2.3.2
# packages/core/src/plugin/provider/chatgpt.ts (token exchange and ID-token keys).
HOSTS = {
    "claude-login": ("platform.claude.com", "claude.ai", "api.anthropic.com"),
    "claude-connect": ("api.anthropic.com", "platform.claude.com"),
    "openai-login": ("auth.openai.com", "chatgpt.com"),
}
COMMON_ENV = {
    "PATH": f"{BIN}:/usr/bin:/bin", "LANG": "C.UTF-8", "LC_ALL": "C.UTF-8", "TERM": "xterm-256color",
    "BROWSER": "/bin/false", "DISABLE_AUTOUPDATER": "1", "CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC": "1",
    "ENABLE_CLAUDEAI_MCP_SERVERS": "false", "OPENCODE_DISABLE_PROJECT_CONFIG": "1",
    "OPENCODE_DISABLE_CLAUDE_CODE": "1", "OPENCODE_CLAUDE_PATH": str(BIN / "claude"),
}
FORBIDDEN_ENV = re.compile(r"(API_KEY|AUTH_TOKEN|BASE_URL|PROXY)", re.I)

# OpenCode CLI commands need a server over loopback TCP. `--standalone` binds port 0, which the
# firewall cannot scope, so the unit starts `opencode serve` on the operator-chosen port with a fresh
# in-unit password, proves it is ready and rejects an unauthenticated request, then runs the command.
OPENCODE_WRAP = r"""set -eu
P="$1"; shift
OPENCODE_PASSWORD="$(od -An -N24 -tx1 /dev/urandom | tr -d ' \n')"
[ "${#OPENCODE_PASSWORD}" -eq 48 ] || { echo "STOP: server password not generated" >&2; exit 90; }
export OPENCODE_PASSWORD
opencode serve --hostname 127.0.0.1 --port "$P" </dev/null >/dev/null 2>&1 &
S=$!
trap 'kill "$S" 2>/dev/null || true' EXIT
ready=
for i in $(seq 1 120); do
  if (exec 3<>"/dev/tcp/127.0.0.1/$P") 2>/dev/null; then ready=1; break; fi
  kill -0 "$S" 2>/dev/null || { echo "STOP: server exited before it was ready" >&2; exit 91; }
  sleep 0.25
done
[ -n "$ready" ] || { echo "STOP: server not ready after 30 s" >&2; exit 92; }
exec 3<>"/dev/tcp/127.0.0.1/$P"
printf 'GET / HTTP/1.0\r\nHost: 127.0.0.1\r\n\r\n' >&3
IFS= read -r status <&3 || status=
exec 3<&- 3>&-
case "$status" in
  *" 401"*) echo "server ready; unauthenticated request rejected" >&2 ;;
  *) echo "STOP: server did not reject an unauthenticated request" >&2; exit 93 ;;
esac
opencode "$@" --server "http://127.0.0.1:$P"
"""


def opencode(port, *args):
    return ["/bin/bash", "-c", OPENCODE_WRAP, "armc-opencode", str(port), *args]


COMMANDS = {
    "claude-login": lambda port: [str(BIN / "claude"), "auth", "login"],
    "claude-connect": lambda port: opencode(port, "auth", "login", "claude-agent", "--method", "claude-login"),
    "openai-login": lambda port: opencode(port, "auth", "login", "openai", "--method", "chatgpt-token-sharing"),
}
USES_SERVER = {"claude-connect", "openai-login"}
DRY_RUN = (
    lambda port: [str(BIN / "claude"), "--version"],
    lambda port: [str(BIN / "claude"), "auth", "--help"],
    lambda port: [str(BIN / "opencode"), "--version"],
    lambda port: [str(BIN / "opencode"), "auth", "login", "--help"],
    lambda port: opencode(port, "auth", "list"),
)
URL = re.compile(r"https://[A-Za-z0-9._~:/?#\[\]@!$&'()*+,;=%-]+")
ANSI = re.compile(r"\x1b\[[0-9;?]*[ -/]*[@-~]|\x1b\][^\x07\x1b]*(?:\x07|\x1b\\)|\x1b[@-Z\\-_]")


class Interrupted(Exception):
    pass


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def check_tools():
    for path in (Path("/opt/armc-collector"), BIN):
        s = path.lstat()
        guard.need(stat.S_ISDIR(s.st_mode) and s.st_uid == 0 and stat.S_IMODE(s.st_mode) == 0o755,
                   f"tools directory not root-owned 0755: {path}")
    for name, pin in TOOLS.items():
        s = (BIN / name).lstat()
        guard.need(stat.S_ISREG(s.st_mode) and s.st_uid == 0 and stat.S_IMODE(s.st_mode) == 0o755,
                   f"tool not a root-owned 0755 file: {name}")
        guard.need(sha256(BIN / name) == pin, f"tool hash differs from the verified pin: {name}")
    me = Path(__file__).absolute()
    s = me.lstat()
    guard.need(me.parent == guard.STAGE and s.st_uid == 0 and not s.st_mode & 0o022, "run the staged signin.py")
    print("PASS pinned claude and opencode binaries and staged helper", flush=True)


def root_dir(path, mode):
    if not os.path.lexists(path):
        path.mkdir(mode=mode)
    path.chmod(mode)
    s = path.lstat()
    guard.need(stat.S_ISDIR(s.st_mode) and s.st_uid == 0 and stat.S_IMODE(s.st_mode) == mode,
               f"expected root-owned {oct(mode)} directory: {path}")


# --- slots: single use, provider-specific progression, sealed when idle -----------------------------

def kind(name):
    return name.split("-", 1)[0]


def read_state(name):
    path = STATE / f"{name}.json"
    s = path.lstat()
    guard.need(stat.S_ISREG(s.st_mode) and s.st_uid == 0 and stat.S_IMODE(s.st_mode) == 0o600, "slot state unsafe")
    data = json.loads(path.read_text(encoding="ascii"))
    guard.need(data.get("kind") == kind(name) and isinstance(data.get("done"), list), "slot state malformed")
    return data


def write_state(name, data):
    fd, tmp = tempfile.mkstemp(dir=STATE)
    with os.fdopen(fd, "w", encoding="ascii") as f:
        json.dump(data, f, sort_keys=True)
        f.flush()
        os.fsync(f.fileno())
    os.chmod(tmp, 0o600)
    os.replace(tmp, STATE / f"{name}.json")


def next_step(name, step):
    data = read_state(name)
    order = PROGRESSION[data["kind"]]
    guard.need(step in order, f"{step} is not allowed for a {data['kind']} slot")
    guard.need(data["done"] == list(order[:order.index(step)]) and "failed" not in data,
               f"{step} out of order or already attempted; slot history: {data['done']}")
    return data


def seal(slot):
    os.chown(slot, 0, 0)
    slot.chmod(0o700)


def unseal(slot, collector):
    os.chown(slot, collector.pw_uid, collector.pw_gid)


def new_slot(name, collector):
    root_dir(ROOT, 0o711)
    root_dir(SLOTS, 0o711)
    root_dir(STATE, 0o700)
    guard.need(not os.path.lexists(STATE / f"{name}.json"), "slot name already used")
    slot = SLOTS / name
    slot.mkdir(mode=0o700)  # FileExistsError stops: slots are never reused
    for sub in SLOT_DIRS:
        (slot / sub).mkdir(mode=0o700)
        (slot / sub).chmod(0o700)
        os.chown(slot / sub, collector.pw_uid, collector.pw_gid)
    seal(slot)
    write_state(name, {"kind": kind(name), "done": []})
    print(f"PASS new empty sealed slot {slot}", flush=True)


def check_slot(name, collector):
    slot = SLOTS / name
    s = slot.lstat()
    guard.need(stat.S_ISDIR(s.st_mode) and s.st_uid == 0 and stat.S_IMODE(s.st_mode) == 0o700,
               "slot missing or not sealed (root 0700)")
    for sub in SLOT_DIRS:
        t = (slot / sub).lstat()
        guard.need(stat.S_ISDIR(t.st_mode) and t.st_uid == collector.pw_uid, f"slot subdirectory changed: {sub}")
    for other in SLOTS.iterdir():
        o = other.lstat()
        guard.need(stat.S_ISDIR(o.st_mode) and o.st_uid == 0 and stat.S_IMODE(o.st_mode) == 0o700,
                   f"another slot is not sealed: {other.name}")
    return slot


# --- network ------------------------------------------------------------------------------------------

def online():
    links = json.loads(guard.run("ip", "-j", "link", "show").stdout)
    hardware = [x for x in links if (Path("/sys/class/net") / x["ifname"] / "device").exists()]
    guard.need(any("LOWER_UP" in x["flags"] for x in hardware), "connect the Hyper-V NIC for online steps")
    route = json.loads(guard.run("ip", "-4", "-j", "route", "show", "default").stdout)
    guard.need(len(route) == 1 and route[0].get("dev") and route[0].get("gateway"), "expected one IPv4 default route")
    dev, gateway = route[0]["dev"], route[0]["gateway"]
    addrs = json.loads(guard.run("ip", "-4", "-j", "addr", "show", "dev", dev).stdout)
    local = [a["local"] for x in addrs for a in x.get("addr_info", []) if a.get("family") == "inet"]
    guard.need(len(local) == 1, "expected one IPv4 address on the default interface")
    guard.need(not ipaddress.IPv4Address(gateway).is_global, "default gateway is not the Hyper-V host network")
    return local[0], gateway


def live_host_networks():
    """Reuse the blocked set loaded at preparation, so the full host/LAN inventory is preserved."""
    out = json.loads(guard.run("nft", "-j", "list", "set", "inet", TABLE, "blocked_v4").stdout)
    sets = [x["set"] for x in out["nftables"] if "set" in x]
    guard.need(len(sets) == 1 and sets[0].get("elem"), "cannot read the loaded blocked set")
    nets = []
    for e in sets[0]["elem"]:
        if isinstance(e, str):
            nets.append(ipaddress.IPv4Network(e))
        elif "prefix" in e:
            nets.append(ipaddress.IPv4Network(f"{e['prefix']['addr']}/{e['prefix']['len']}"))
        elif "range" in e:
            lo, hi = map(ipaddress.IPv4Address, e["range"])
            nets.extend(ipaddress.summarize_address_range(lo, hi))
        else:
            guard.need(False, "unexpected blocked set element")
    return [str(n) for n in nets if n.prefixlen > 1]


def resolve(step):
    hosts, allow = ["127.0.0.1 localhost"], set()
    for name in HOSTS[step]:
        found = sorted({ai[4][0] for ai in socket.getaddrinfo(name, 443, socket.AF_INET, socket.SOCK_STREAM)})
        guard.need(found, f"operator could not resolve {name}")
        for ip in found:
            guard.need(ipaddress.IPv4Address(ip).is_global, f"{name} resolved to a non-public address {ip}")
            hosts.append(f"{ip} {name}")
            allow.add(ip)
    root_dir(NET, 0o755)
    fd, path = tempfile.mkstemp(prefix="hosts-", dir=NET)
    with os.fdopen(fd, "w", encoding="ascii") as f:
        f.write("\n".join(hosts) + "\n")
    os.chmod(path, 0o644)
    print(f"PASS operator resolved {len(HOSTS[step])} names to {len(allow)} IPv4 addresses", flush=True)
    return Path(path), sorted(allow, key=ipaddress.IPv4Address)


def apply_nft(text):
    with tempfile.TemporaryDirectory(prefix="armc-signin-", dir="/run") as tmp:
        path = Path(tmp) / "phase.nft"
        path.write_text(text, encoding="ascii")
        guard.run("nft", "-c", "-f", str(path))
        guard.run("nft", "-f", str(path))


def verify_signin_rules(allow, port):
    chain = guard.run("nft", "list", "chain", "inet", TABLE, "collector_output").stdout
    accepts = re.findall(r"^\s*(.*\baccept)\s*$", chain, re.M)
    guard.need(len(accepts) == 1 + (2 if port else 0), f"unexpected accept rules in signin chain: {accepts}")
    m = re.search(r"ip daddr (?:\{ ([^}]*) \}|(\S+)) tcp dport 443 counter packets \d+ bytes \d+ accept", chain)
    guard.need(m is not None, "signin 443 rule missing")
    loaded = sorted((x.strip() for x in (m[1] or m[2]).split(",")), key=ipaddress.IPv4Address)
    guard.need(loaded == allow, "loaded destinations differ from the resolved allowlist")
    if port:
        guard.need(f"tcp dport {port} ct direction original" in chain and f"tcp sport {port} ct direction reply"
                   in chain, "loopback server rules missing")
    guard.need("dport 53" not in chain, "DNS rule present")
    print(f"PASS loaded signin phase: {len(allow)} destinations on 443"
          + (f", loopback only to port {port}" if port else ", no loopback"), flush=True)


def port_free(port):
    out = guard.run("ss", "-Htan", f"( sport = :{port} or dport = :{port} )").stdout.strip()
    guard.need(not out, f"port {port} already in use")


# --- units --------------------------------------------------------------------------------------------

def unit_command(unit, slot, command, hosts=None, allow=None, pty_mode=False):
    env = dict(COMMON_ENV)
    for key, sub in (("HOME", "home"), ("XDG_CONFIG_HOME", "config"), ("XDG_CACHE_HOME", "cache"),
                     ("XDG_DATA_HOME", "data"), ("XDG_STATE_HOME", "state"), ("XDG_RUNTIME_DIR", "runtime"),
                     ("TMPDIR", "tmp"), ("CLAUDE_CONFIG_DIR", "claude")):
        env[key] = str(slot / sub)
    guard.need(not any(FORBIDDEN_ENV.search(k) for k in env), "forbidden credential/proxy variable in env")
    # Online: per-unit BPF allowlist (exact IPs plus loopback for the in-unit server) on top of the
    # collector nftables phase, which limits loopback to the single server port.
    network = (["-p", "PrivateNetwork=yes"] if allow is None else
               ["-p", f"BindReadOnlyPaths={hosts}:/etc/hosts", "-p", "IPAddressDeny=any",
                "-p", "IPAddressAllow=" + " ".join(["127.0.0.1", *allow])])
    return [
        "systemd-run", "--quiet", "--collect", *(["--pty"] if pty_mode else ["--wait", "--pipe"]),
        f"--unit={unit}", "--uid=collector", f"--gid={pwd.getpwnam('collector').pw_gid}",
        f"--working-directory={slot / 'work'}",
        "-p", "NoNewPrivileges=yes", "-p", "CapabilityBoundingSet=", "-p", "ProtectSystem=strict",
        "-p", "ProtectHome=yes", "-p", "PrivateTmp=yes", "-p", "PrivateDevices=yes",
        "-p", "InaccessiblePaths=/run", "-p", "InaccessiblePaths=/var/lib/armc",
        "-p", f"ReadWritePaths={slot}", *network,
        "-p", "RestrictAddressFamilies=AF_UNIX AF_INET AF_INET6 AF_NETLINK",
        "-p", "ProtectProc=invisible", "-p", "KillMode=control-group", "-p", "RuntimeMaxSec=900",
        "-p", "UMask=0077", "/usr/bin/env", "-i", *(f"{k}={v}" for k, v in sorted(env.items())), *command,
    ]


ONLINE_PROBE = r"""
import errno, hashlib, json, os, re, socket, sys
want_hosts, good_ip, gateway = sys.argv[1:4]
def connect(ip, port):
    with socket.socket() as s:
        s.settimeout(6)
        return s.connect_ex((ip, port))
def denied(fn):
    try:
        fn()
    except OSError as e:
        return e.errno
    return 0
status = open("/proc/self/status").read()
out = dict(
    uid=os.getuid(),
    nonewprivs=bool(re.search(r"^NoNewPrivs:\s+1$", status, re.M)),
    capeff_zero=bool(re.search(r"^CapEff:\s+0+$", status, re.M)),
    hosts_match=hashlib.sha256(open("/etc/hosts", "rb").read()).hexdigest() == want_hosts,
    allowed_443=connect(good_ip, 443),
    other_public_443=connect("1.1.1.1", 443),
    host_gateway=connect(gateway, 8020),
    dns_blocked=denied(lambda: socket.getaddrinfo("example.com", 443)) != 0,
    run_masked=denied(lambda: os.listdir("/run")),
    docker_sock=denied(lambda: socket.socket(socket.AF_UNIX).connect("/var/run/docker.sock")),
)
print(json.dumps(out, sort_keys=True))
"""


def prove_online_unit(slot, collector, hosts, allow, gateway):
    """Positive control first, then denials, in a unit with the exact online properties."""
    cmd = ["/usr/bin/python3", "-I", "-B", "-c", ONLINE_PROBE, sha256(hosts), allow[0], gateway]
    p = subprocess.run(unit_command(f"armc-probe-{secrets.token_hex(6)}", slot, cmd, hosts, allow),
                       env=guard.ENV, text=True, stdin=subprocess.DEVNULL, capture_output=True, timeout=90)
    guard.need(p.returncode == 0 and len(p.stdout.splitlines()) == 1, f"online probe failed: {p.stderr.strip()}")
    r = json.loads(p.stdout)
    guard.need(r["uid"] == collector.pw_uid and r["nonewprivs"] and r["capeff_zero"], "probe identity/privileges")
    guard.need(r["hosts_match"], "unit does not see the pinned /etc/hosts")
    guard.need(r["allowed_443"] == 0, f"positive control failed: allowed destination unreachable ({r['allowed_443']})")
    for key in ("other_public_443", "host_gateway"):
        guard.need(r[key] in (1, 13, 110, 11), f"{key} not denied ({r[key]})")  # EPERM/EACCES/ETIMEDOUT/EAGAIN
    guard.need(r["dns_blocked"], "DNS lookup was not blocked")
    guard.need(r["run_masked"] == 13 and r["docker_sock"] == 13, "/run or docker socket not masked")
    print("PASS online unit: allowed IP reachable; other public IP, host gateway, DNS, /run, Docker denied",
          flush=True)


# --- mailbox: host-only, token-guarded, served by an unprivileged child ------------------------------

def mailbox_child(sock, token, host_ip, from_parent, to_parent):
    nobody = pwd.getpwnam("nobody")
    os.setgroups([])
    os.setgid(grp.getgrnam("nogroup").gr_gid)
    os.setuid(nobody.pw_uid)
    guard.need(os.getuid() == nobody.pw_uid and os.geteuid() == nobody.pw_uid, "mailbox did not drop privileges")
    state = {"urls": [], "status": "Starting", "sent": 0}

    class Handler(BaseHTTPRequestHandler):
        timeout = 5

        def log_message(self, *args):
            pass

        def allowed(self):
            if self.client_address[0] != host_ip or self.path.split("?")[0].rstrip("/") != f"/{token}":
                self.send_error(404)
                return False
            return True

        def do_GET(self):
            if not self.allowed():
                return
            links = "".join(f'<li><a href="{html.escape(u)}" target="_blank" rel="noreferrer">'
                            f"Open sign-in link {i + 1}</a></li>" for i, u in enumerate(state["urls"][-2:]))
            body = (f"<!doctype html><meta charset=utf-8><meta http-equiv=refresh content=4>"
                    f"<title>Arm C sign-in</title><h2>1. Sign-in link</h2><ul>{links or '<li>waiting</li>'}</ul>"
                    f"<h2>2. Send the code or the browser address to the VM</h2><form method=post>"
                    f"<input name=t size=100 autocomplete=off><button>Send</button></form>"
                    f"<p>Status: {html.escape(state['status'])}. Sent: {state['sent']}.</p>").encode()
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Cache-Control", "no-store")
            self.send_header("Referrer-Policy", "no-referrer")
            self.end_headers()
            self.wfile.write(body)

        def do_POST(self):
            if not self.allowed():
                return
            n = int(self.headers.get("Content-Length", "0") or 0)
            if not 0 < n <= 8192:
                self.send_error(413)
                return
            text = urllib.parse.parse_qs(self.rfile.read(n).decode("ascii", "replace")).get("t", [""])[0].strip()
            if not text or len(text) > 4096 or not all(32 < ord(c) < 127 for c in text):
                self.send_error(400, "one line of printable ASCII without spaces")
                return
            os.write(to_parent, text.encode("ascii") + b"\n")
            state["sent"] += 1
            self.send_response(303)
            self.send_header("Location", f"/{token}")
            self.end_headers()

    class Server(HTTPServer):
        def server_bind(self):
            pass  # socket already bound by the parent

    server = Server(sock.getsockname(), Handler, bind_and_activate=False)
    server.socket.close()
    server.socket = sock
    server.server_activate()
    buf = b""
    while True:
        ready, _, _ = select.select([server.socket, from_parent], [], [], 1.0)
        if from_parent in ready:
            data = os.read(from_parent, 65536)
            if not data:
                os._exit(0)
            buf += data
            while b"\n" in buf:
                line, buf = buf.split(b"\n", 1)
                kind_, _, value = line.decode("ascii", "replace").partition(" ")
                if kind_ == "U" and value not in state["urls"]:
                    state["urls"].append(value)
                elif kind_ == "S":
                    state["status"] = value[:120]
        if server.socket in ready:
            server.handle_request()


def relay(command, address, host_ip, events):
    sock = socket.socket()
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    sock.bind((address, 8020))
    token = secrets.token_urlsafe(9)
    p_read, c_write = os.pipe()
    c_read, p_write = os.pipe()
    child = os.fork()
    if child == 0:
        try:
            # The unprivileged child keeps only its socket and pipes: no terminal, no evidence log.
            os.close(p_read)
            os.close(p_write)
            os.close(events.fileno())
            null = os.open("/dev/null", os.O_RDWR)
            for fd in (0, 1, 2):
                os.dup2(null, fd)
            mailbox_child(sock, token, host_ip, c_read, c_write)
        finally:
            os._exit(1)
    sock.close()
    os.close(c_read)
    os.close(c_write)
    print(f"\r\nMAILBOX: on Windows open   http://{address}:8020/{token}\r\n", flush=True)
    events.write("mailbox opened (host-only, unprivileged)\n")
    pid, master = pty.fork()
    if pid == 0:
        os.execve("/usr/bin/systemd-run", command, guard.ENV)
    fcntl.ioctl(master, termios.TIOCSWINSZ, struct.pack("HHHH", 50, 1000, 0, 0))  # URL on one line
    screen, urls, sent, last_status = "", set(), 0, ""
    old = termios.tcgetattr(0) if os.isatty(0) else None
    try:
        if old:
            tty.setraw(0)
        while True:
            ready, _, _ = select.select([master, 0, p_read], [], [], 1.0)
            if master in ready:
                try:
                    data = os.read(master, 65536)
                except OSError:
                    break
                if not data:
                    break
                os.write(1, data)
                screen = (screen + ANSI.sub("", data.decode("utf-8", "replace")))[-8000:]
                for u in URL.findall(screen):
                    if u not in urls and ("oauth" in u or "authorize" in u):
                        urls.add(u)
                        os.write(p_write, f"U {u}\n".encode("ascii", "replace"))
                status = ("The VM is waiting for the code or browser address"
                          if re.search(r"paste", screen[-600:], re.I) else
                          "Sign-in link ready" if urls else "Waiting for the sign-in link")
                if status != last_status:
                    os.write(p_write, f"S {status}\n".encode())
                    last_status = status
            if 0 in ready:
                data = os.read(0, 1024)
                if data:
                    os.write(master, data)
            if p_read in ready:
                line = os.read(p_read, 8192)
                if line:
                    sent += 1
                    os.write(master, line.rstrip(b"\n") + b"\r")
    finally:
        if old:
            termios.tcsetattr(0, termios.TCSADRAIN, old)
        os.close(p_write)
        os.close(p_read)
        try:
            os.kill(child, signal.SIGTERM)
        except ProcessLookupError:
            pass
        os.waitpid(child, 0)
        events.write(f"mailbox closed; sign-in links seen {len(urls)}; texts sent {sent}\n")
    _, status = os.waitpid(pid, 0)
    return os.waitstatus_to_exitcode(status)


# --- main ---------------------------------------------------------------------------------------------

def raise_interrupt(signum, frame):
    raise Interrupted(f"signal {signum}")


def main():
    guard.need(os.geteuid() == 0, "run with sudo")
    guard.need(len(sys.argv) == 4, __doc__)
    mode, evidence, name = sys.argv[1:]
    guard.need(mode in ("new-slot", "dry-run", *COMMANDS), __doc__)
    guard.need(NAME.fullmatch(name) is not None, "slot name must be dryrun-*, claude-* or openai-* (a-z 0-9 -)")
    guard.trusted_stage()
    check_tools()
    runner, collector = pwd.getpwnam("runner"), pwd.getpwnam("collector")
    ranges = guard.runner_ranges(runner)
    guard.require_prepared(evidence, runner, collector)
    guard.verify(runner, collector, ranges)  # closed phase and runner quiesced before anything else
    ev, _ = guard.evidence_location(evidence)
    fd = os.open(ev / f"signin-{name}-{mode}-{secrets.token_hex(3)}.log",
                 os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
    mos = pwd.getpwnam("mos")
    os.fchown(fd, mos.pw_uid, mos.pw_gid)
    with os.fdopen(fd, "w", encoding="utf-8", buffering=1) as events:
        events.write(f"mode={mode} slot={name} boot={guard.boot_id()}\n")
        if mode == "new-slot":
            new_slot(name, collector)
            events.write("new sealed slot created\n")
            return
        slot = check_slot(name, collector)
        state = next_step(name, mode)
        # Recorded before running: a step is never attempted twice, and the slot counts as failed
        # unless this step completes. Only success clears the flag.
        state["done"].append(mode)
        state["failed"] = mode
        write_state(name, state)
        if mode == "dry-run":
            guard.disconnected()
            unseal(slot, collector)
            try:
                for i, make in enumerate(DRY_RUN, 1):
                    cmd = make(41234)
                    p = subprocess.run(unit_command(f"armc-dry-{secrets.token_hex(6)}", slot, cmd),
                                       env=guard.ENV, text=True, stdin=subprocess.DEVNULL,
                                       capture_output=True, timeout=180)
                    shown = cmd[4:] if cmd[0] == "/bin/bash" else [Path(cmd[0]).name, *cmd[1:]]
                    print(f"$ {' '.join(shown)}  (exit {p.returncode})\n{p.stdout[-1200:]}{p.stderr[-1200:]}",
                          flush=True)
                    events.write(f"dry-run step {i} exit {p.returncode}\n")
                    guard.need(p.returncode == 0, f"dry-run step {i} failed")
            finally:
                seal(slot)
            del state["failed"]
            write_state(name, state)
            print("PASS dry run finished. Stop for review.", flush=True)
            return
        address, gateway = online()
        hosts, allow = resolve(mode)
        host_networks = live_host_networks()
        port = 20000 + secrets.randbelow(40000) if mode in USES_SERVER else None
        if port:
            port_free(port)
        uid_args = (str(collector.pw_uid), str(runner.pw_uid), [f"{a}-{b}" for a, b in ranges], host_networks)
        signin_rules = render(*uid_args, "signin", callback=None if port is None else str(port),
                              replace=True, allow=allow)
        closed_rules = render(*uid_args, "closed", replace=True)
        unit = f"armc-signin-{secrets.token_hex(6)}"
        previous = {s: signal.signal(s, raise_interrupt) for s in (signal.SIGTERM, signal.SIGHUP, signal.SIGINT)}
        code = None
        try:
            unseal(slot, collector)
            events.write(f"signin phase: {len(allow)} destinations\n")
            apply_nft(signin_rules)
            verify_signin_rules(allow, port)
            prove_online_unit(slot, collector, hosts, allow, gateway)
            code = relay(unit_command(unit, slot, COMMANDS[mode](port), hosts, allow, pty_mode=True),
                         address, gateway, events)
        finally:
            subprocess.run(["systemctl", "stop", f"{unit}.service"], env=guard.ENV, capture_output=True, timeout=30)
            apply_nft(closed_rules)
            seal(slot)
            for s, h in previous.items():
                signal.signal(s, h)
            guard.verify(runner, collector, ranges)
            guard.need(not guard.runner_processes(collector.pw_uid, []), "collector processes remain")
            events.write(f"closed phase restored and verified; slot sealed; step exit {code}\n")
        guard.need(code == 0, f"{mode} exited {code}; slot marked failed; do not retry in this slot")
        del state["failed"]
        write_state(name, state)
        print(f"\r\nPASS {mode}; firewall closed again and slot sealed.", flush=True)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, RuntimeError, subprocess.SubprocessError, Interrupted) as exc:
        raise SystemExit(f"STOP (preserve state; do not retry): {exc}")
