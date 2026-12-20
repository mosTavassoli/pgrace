#!/usr/bin/python3
"""Arm C collector sign-in helper (Amendment C4). Operator runs it with sudo.

  signin.py new-slot  EVIDENCE NAME     NAME = dryrun-* | claude-* | openai-*  (empty, sealed slot)
  signin.py dry-run   EVIDENCE NAME     NIC disconnected; dryrun-* slot; versions, help, server check
  signin.py STEP      EVIDENCE NAME     NIC connected; STEP = claude-login | claude-connect | openai-login
  signin.py PRACTICE  EVIDENCE NAME     NIC connected; PRACTICE = claude-practice | claude-bait | claude-attach |
                                        openai-practice | openai-bait | openai-attach (after the slot's sign-in)
  signin.py release-unsent EVIDENCE NAME   undo a message step whose unit provably never started (C6)
  signin.py STUDY     EVIDENCE NAME     NIC connected; STUDY = claude-study | openai-study, in a study slot
                                        (claude-study-01, openai-study-01 ... openai-study-05, Amendment C5)

Each step runs ONE fixed command in a fresh confined unit as `collector`. Online steps switch the
collector firewall to an exact-IP phase, re-prove confinement inside the real online unit, then
either relay the login through a pty and a host-only mailbox, or send ONE fixed message (practice.py),
and always restore `closed`. The only study message is the frozen one with the pinned PROMPT.txt, once
per fresh study slot, in the frozen order, after both attach checks passed.
It never reads credential stores and never logs pty output, codes or URLs.
"""

import datetime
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
import practice as P
from render_egress import TABLE, render

BIN = Path("/opt/armc-collector/bin")
TOOLS = {
    "claude": "f390eaa0814e6a1bff74cbb47acb74cb9c89d30ced809fe0af5af00c7bfe8ebb",
    "opencode": "e6543f6e5c39c40971ba38afd1819ac852c29ac735b5a89065d3d148d47f27ad",
}
# Pinned OpenCode v2 model catalog (models.opencode.ai/experimental/v2.0/api.json?type=chat,decision,image,video,
# fetched on the host 2026-12-19). The VM cannot fetch it; without it OpenCode 2.3.2 offered no claude-agent models and
# only an old built-in ChatGPT list (claude-02, openai-03). The classic models.dev api.json is not this format.
MODELS_FILE = Path("/opt/armc-collector/review/models.json")
MODELS_SHA = "60d31496abdfd5129c17449388a15f16f740d05eadf528a014573bad5eb0065e"
# The frozen study attachment (practice.STUDY_PROMPT_SHA), staged by update-signin.sh.
PROMPT_FILE = Path("/opt/armc-collector/review/PROMPT.txt")
ROOT = Path("/var/lib/armc-collector")
SLOTS = ROOT / "slots"
STATE = ROOT / "slot-state"
NET = ROOT / "net"
SLOT_DIRS = ("home", "config", "cache", "data", "state", "runtime", "tmp", "claude", "work")
NAME = re.compile(r"(dryrun|claude|openai)-[a-z0-9][a-z0-9-]{1,24}")
# Study slots (Amendment C5): the frozen order claude-01, openai-01 ... claude-05, openai-05 maps to these
# VM slot names, because the names claude-01 and openai-01 were already used by sign-in rehearsals.
STUDY_ORDER = tuple(f"{k}-study-{i:02d}" for i in range(1, 6) for k in ("claude", "openai"))
# Allowed order of steps per slot; each step runs at most once.
PROGRESSION = {"dryrun": ("dry-run",),
               "claude": ("claude-login", "claude-connect", "claude-practice", "claude-bait", "claude-attach"),
               "openai": ("openai-login", "openai-practice", "openai-bait", "openai-attach")}
STUDY_PROGRESSION = {"claude": ("claude-login", "claude-connect", "claude-study"),
                     "openai": ("openai-login", "openai-study")}


def progression(name):
    return STUDY_PROGRESSION[kind(name)] if name in STUDY_ORDER else PROGRESSION[kind(name)]


# One message each: harmless practice steps, or the single frozen study message in a study slot.
PRACTICE = {f"{k}-{s}": (k, s) for k in ("claude", "openai") for s in ("practice", "bait", "attach", "study")}
# Verdicts that let the slot (and, for study, the collection) continue. A study EXCLUDE counts the slot
# as attempted and does not stop collection; STOP and FAIL stop it.
CONTINUE = {"practice": {"PASS"}, "bait": {"PASS", "PASS-WEAK"}, "attach": {"PASS"},
            "study": {"COLLECTED", "EXCLUDE"}}

# Names the VM-side clients contact during sign-in. The authorize pages themselves open in the
# owner's Windows browser. Sources: code.claude.com/docs/en/network-config; OpenCode v2.3.2
# packages/core/src/plugin/provider/chatgpt.ts (token exchange and ID-token keys).
HOSTS = {
    "claude-login": ("platform.claude.com", "claude.ai", "api.anthropic.com"),
    "claude-connect": ("api.anthropic.com", "platform.claude.com"),
    "openai-login": ("auth.openai.com", "chatgpt.com"),
    # Model traffic plus token refresh only.
    "claude-practice": ("api.anthropic.com", "platform.claude.com"),
    "claude-bait": ("api.anthropic.com", "platform.claude.com"),
    # OpenCode 2.3.2 sends ChatGPT-subscription requests to https://api.openai.com/v1 (chatgpt.ts `resource`).
    "openai-practice": ("api.openai.com", "chatgpt.com", "auth.openai.com"),
    "openai-bait": ("api.openai.com", "chatgpt.com", "auth.openai.com"),
}
for _k in ("claude", "openai"):
    for _s in ("attach", "study"):
        HOSTS[f"{_k}-{_s}"] = HOSTS[f"{_k}-practice"]
COMMON_ENV = {
    "PATH": f"{BIN}:/usr/bin:/bin", "LANG": "C.UTF-8", "LC_ALL": "C.UTF-8", "TERM": "xterm-256color",
    "BROWSER": "/bin/false", "DISABLE_AUTOUPDATER": "1", "CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC": "1",
    "ENABLE_CLAUDEAI_MCP_SERVERS": "false", "OPENCODE_DISABLE_PROJECT_CONFIG": "1",
    "OPENCODE_DISABLE_CLAUDE_CODE": "1", "OPENCODE_CLAUDE_PATH": str(BIN / "claude"),
    "OPENCODE_DISABLE_MODELS_FETCH": "1", "OPENCODE_MODELS_PATH": str(MODELS_FILE),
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
# `/` is the public web app; API routes such as /api/info sit behind the password (v2.3.2
# packages/protocol/src/groups/server.ts, packages/server/src/middleware/authorization.ts).
printf 'GET /api/info HTTP/1.0\r\nHost: 127.0.0.1\r\n\r\n' >&3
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
USES_SERVER = {"claude-connect", "openai-login", *PRACTICE}
DRY_RUN = (
    lambda port: [str(BIN / "claude"), "--version"],
    lambda port: [str(BIN / "claude"), "auth", "--help"],
    lambda port: [str(BIN / "opencode"), "--version"],
    lambda port: [str(BIN / "opencode"), "auth", "login", "--help"],
    lambda port: opencode(port, "auth", "list"),
)
URL = re.compile(r"https://[A-Za-z0-9._~:/?#\[\]@!$&'()*+,;=%-]+")
# Exact authorization origins per step; any other link is never offered to the owner.
# Exact authorization links, read from the pinned clients (the first guest rehearsal showed no link
# while these were guessed):
# - OpenCode v2.3.2 chatgpt.ts authorizeURL(): https://auth.openai.com/api/accounts/authorize, with
#   redirect_uri http://127.0.0.1:<port>/auth/callback (the owner pastes that address back).
# - Claude Code 2.1.330 binary: CLAUDE_AI_AUTHORIZE_URL https://claude.com/cai/oauth/authorize (subscription).
#   The Console/API login (https://platform.claude.com/oauth/authorize) is never offered. Only the manual
#   redirect https://platform.claude.com/oauth/code/callback, which shows the owner a code, is accepted.
LINK_ORIGINS = {"claude-login": {"claude.com"}, "openai-login": {"auth.openai.com"}}
LINK_PATHS = {"claude-login": ("/cai/oauth/authorize",), "openai-login": ("/api/accounts/authorize",)}
LINK_REDIRECTS = {"claude-login": r"https://platform\.claude\.com/oauth/code/callback",
                  "openai-login": r"http://127\.0\.0\.1:\d{2,5}/auth/callback"}
TERMINAL_KEYS = {b"\r", b"\x03", b"\x1b[A", b"\x1b[B", b"\x1bOA", b"\x1bOB"}  # Enter, Ctrl+C, Up, Down


def approved_link(step, url):
    # Claude Code 2.1.330 printed this short subscription link when run offline in the WSL test bed:
    # https://claude.ai/oauth/authorize?z-<43 base64url characters>. The prefix is not part
    # of the 43-character payload; three fresh offline runs emitted this exact shape.
    if step == "claude-login" and re.fullmatch(r"https://claude\.ai/oauth/authorize\?z-[A-Za-z0-9_-]{43}", url):
        return True
    try:
        u = urllib.parse.urlsplit(url)
        port = u.port
        q = urllib.parse.parse_qs(u.query, keep_blank_values=True, strict_parsing=True)
    except ValueError:
        return False

    def one(key, pattern):
        values = q.get(key, [])
        return len(values) == 1 and re.fullmatch(pattern, values[0]) is not None

    return (u.scheme == "https" and u.hostname in LINK_ORIGINS.get(step, ()) and port is None
            and u.username is None and u.password is None and u.netloc == u.hostname and not u.fragment
            and u.path in LINK_PATHS.get(step, ())
            and one("client_id", r"[A-Za-z0-9._-]{1,200}") and one("response_type", r"code")
            and one("code_challenge", r"[A-Za-z0-9_-]{43,128}") and one("code_challenge_method", r"S256")
            and one("redirect_uri", LINK_REDIRECTS.get(step, r"(?!)"))
            and one("state", r"[A-Za-z0-9._~-]{8,512}"))


def valid_reply(step, text):
    """The one line the owner may send back: Claude's code, or ChatGPT's loopback redirect address."""
    if step == "claude-login":
        return re.fullmatch(r"[A-Za-z0-9_-]{16,512}(#[A-Za-z0-9_-]{8,512})?", text) is not None
    if step == "openai-login":
        u = urllib.parse.urlsplit(text)
        q = urllib.parse.parse_qs(u.query)
        return (u.scheme == "http" and u.hostname == "127.0.0.1" and u.path == "/auth/callback"
                and len(q.get("code", [])) == 1 and len(q.get("state", [])) == 1)
    return False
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
    helper = Path(P.__file__).absolute()
    h = helper.lstat()
    guard.need(helper.parent == guard.STAGE and stat.S_ISREG(h.st_mode) and h.st_uid == 0 and not h.st_mode & 0o022,
               "practice.py must be the staged root-owned copy")
    m = MODELS_FILE.lstat()
    guard.need(stat.S_ISREG(m.st_mode) and m.st_uid == 0 and not m.st_mode & 0o022 and sha256(MODELS_FILE) == MODELS_SHA,
               "models.json must be the pinned root-owned catalog")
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
    dfd = os.open(STATE, os.O_RDONLY)
    try:
        os.fsync(dfd)  # the replacement itself must survive a crash
    finally:
        os.close(dfd)


def next_step(name, step):
    data = read_state(name)
    order = progression(name)
    guard.need(step in order, f"{step} is not allowed for a {data['kind']} slot")
    guard.need(data["done"] == list(order[:order.index(step)]) and "failed" not in data,
               f"{step} out of order or already attempted; slot history: {data['done']}")
    return data


# The signed-in practice slots whose attach check must pass before collection (Amendment C5).
ATTACH_SLOTS = {"claude": "claude-02", "openai": "openai-03"}


def study_gate(name):
    """Study slots run in the frozen order, only after both attach checks passed. A study STOP or FAIL,
    or any earlier study slot that did not end in COLLECTED or EXCLUDE (including a failed sign-in),
    ends collection for good: the remaining slots are not collected, and nothing is replaced."""
    if name not in STUDY_ORDER:
        return
    for k, slot in ATTACH_SLOTS.items():
        s = read_state(slot) if os.path.lexists(STATE / f"{slot}.json") else {}
        guard.need(s.get("done") == list(PROGRESSION[k]) and "failed" not in s
                   and s.get(f"verdict_{k}-attach") == "PASS", f"the {k}-attach check in {slot} has not passed")
    for earlier in STUDY_ORDER[:STUDY_ORDER.index(name)]:
        s = read_state(earlier) if os.path.lexists(STATE / f"{earlier}.json") else None
        guard.need(s is not None and s["done"] == list(STUDY_PROGRESSION[kind(earlier)]) and "failed" not in s
                   and s.get(f"verdict_{kind(earlier)}-study") in ("COLLECTED", "EXCLUDE"),
                   f"{earlier} did not end in COLLECTED or EXCLUDE: collection has stopped "
                   "(frozen order; no replacements)")
    print(f"PASS study order: {name} is slot {STUDY_ORDER.index(name) + 1} of {len(STUDY_ORDER)}", flush=True)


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
    # Exact port: the loopback server port is random in 20000-59999 and may start with 53 (openai-study-05,
    # 20 December: "dport 53xxx" was misread as DNS; stopped before the unit started, nothing sent).
    guard.need(re.search(r"\bdport 53\b", chain) is None, "DNS rule present")
    print(f"PASS loaded signin phase: {len(allow)} destinations on 443"
          + (f", loopback only to port {port}" if port else ", no loopback"), flush=True)


def port_free(port):
    out = guard.run("ss", "-Htan", f"( sport = :{port} or dport = :{port} )").stdout.strip()
    guard.need(not out, f"port {port} already in use")


# --- units --------------------------------------------------------------------------------------------

def unit_command(unit, slot, command, hosts=None, allow=None, pty_mode=False, max_sec=900, read_only=()):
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
        # Root-written inputs (config, attachment) are read-only mounts inside the unit: they cannot change
        # between the checks and the send.
        *(x for path in read_only for x in ("-p", f"ReadOnlyPaths={path}")),
        "-p", "RestrictAddressFamilies=AF_UNIX AF_INET AF_INET6 AF_NETLINK",
        "-p", "ProtectProc=invisible", "-p", "KillMode=control-group", "-p", f"RuntimeMaxSec={int(max_sec)}",
        # systemd expands $VAR/${VAR} in the command line (systemd 249 has no opt-out), so every
        # literal $ must be written as $$. Found by the guest dry run on 19 December.
        "-p", "UMask=0077", "/usr/bin/env", "-i",
        *(f"{k}={v}".replace("$", "$$") for k, v in sorted(env.items())),
        *(part.replace("$", "$$") for part in command),
    ]


ONLINE_PROBE = r"""
import errno, hashlib, json, os, re, socket, sys
want_hosts, good_ip, gateway = sys.argv[1:4]
other_slots = json.loads(sys.argv[4])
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
def dns():
    # No resolv.conf is visible, so glibc falls back to 127.0.0.1:53, which both filters drop.
    # Prove the drop directly with a UDP send to that fallback, then confirm the lookup fails.
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        try:
            s.sendto(b"\0" * 12, ("127.0.0.1", 53))
        except OSError as e:
            if e.errno != errno.EPERM:
                return e.errno
        else:
            return 0
    try:
        socket.getaddrinfo("example.com", 443)
    except socket.gaierror as e:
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
    dns_errno=dns(),
    run_masked=denied(lambda: os.listdir("/run")),
    docker_sock=denied(lambda: socket.socket(socket.AF_UNIX).connect("/var/run/docker.sock")),
    # Rotation: every earlier slot (records, transcripts, sign-ins) must be unreadable from this unit.
    other_slots=sorted({denied(lambda p=p: os.listdir(p)) for p in other_slots}),
    other_slot_count=len(other_slots),
)
print(json.dumps(out, sort_keys=True))
"""


def drop_counters():
    chain = guard.run("nft", "list", "chain", "inet", TABLE, "collector_output").stdout
    found = {}
    for rule, pattern in (("loopback", r'oifname "lo" counter packets (\d+) bytes \d+ drop'),
                          ("blocked", r"ip daddr @blocked_v4 counter packets (\d+) bytes \d+ drop"),
                          ("final", r"(?m)^\s*counter packets (\d+) bytes \d+ drop\s*$")):
        m = re.findall(pattern, chain)
        guard.need(len(m) == 1, f"cannot read the {rule} drop counter")
        found[rule] = int(m[0])
    return found


def root_reachable(ip, port):
    with socket.socket() as s:
        s.settimeout(6)
        return s.connect_ex((ip, port))


def prove_online_unit(slot, collector, hosts, allow, gateway, unit):
    """Prove the allowed IP connects and attribute network denials to matching firewall drop counters.

    Dropped TCP connections can time out instead of returning EPERM.
    """
    guard.need(root_reachable("1.1.1.1", 443) == 0, "positive control: root cannot reach 1.1.1.1:443")
    guard.need(bool(socket.getaddrinfo("example.com", 443, socket.AF_INET)), "positive control: root DNS failed")
    # The host gateway may silently ignore a closed port, so its denial is attributed by the
    # blocked_v4 drop counter below rather than by a root positive control.
    print("PASS root positive controls: public IP and DNS reachable outside the unit", flush=True)
    before = drop_counters()
    others = sorted(str(p) for p in SLOTS.iterdir() if p.name != slot.name)
    cmd = ["/usr/bin/python3", "-I", "-B", "-c", ONLINE_PROBE, sha256(hosts), allow[0], gateway, json.dumps(others)]
    p = subprocess.run(unit_command(f"{unit}-probe", slot, cmd, hosts, allow),
                       env=guard.ENV, text=True, stdin=subprocess.DEVNULL, capture_output=True, timeout=90)
    guard.need(p.returncode == 0 and len(p.stdout.splitlines()) == 1, f"online probe failed: {p.stderr.strip()}")
    r = json.loads(p.stdout)
    guard.need(r["uid"] == collector.pw_uid and r["nonewprivs"] and r["capeff_zero"], "probe identity/privileges")
    guard.need(r["hosts_match"], "unit does not see the pinned /etc/hosts")
    guard.need(r["allowed_443"] == 0, f"positive control failed: allowed destination unreachable ({r['allowed_443']})")
    # A dropped TCP SYN surfaces as a timeout (EAGAIN/ETIMEDOUT), not EPERM, so the error code alone
    # is not proof (seen in the guest and in WSL). Attribution comes from the collector chain's own
    # drop counters: each denied probe must raise the counter of the rule that should drop it, and
    # nothing else runs as collector meanwhile.
    after = drop_counters()
    for key in ("other_public_443", "host_gateway"):
        guard.need(r[key] in (1, 11, 110), f"{key} was not denied (errno {r[key]})")
    guard.need(r["dns_errno"] in (1, -2, -3), f"DNS was not blocked (result {r['dns_errno']})")
    for rule, why in (("final", "1.1.1.1:443"), ("blocked", "host gateway"), ("loopback", "DNS to 127.0.0.1:53")):
        guard.need(after[rule] > before[rule], f"no {rule} drop counted for {why}: firewall attribution missing")
    print(f"PASS firewall attribution: drop counters rose {before} -> {after}", flush=True)
    guard.need(r["run_masked"] == 13 and r["docker_sock"] == 13, "/run or docker socket not masked")
    guard.need(r["other_slot_count"] == len(others) and r["other_slots"] in ([], [13]),
               f"another slot is readable from this unit: {r['other_slots']}")
    print(f"PASS online unit: allowed IP reachable; other public IP, host gateway, DNS, /run, Docker and "
          f"{len(others)} other slots denied", flush=True)


# --- mailbox: host-only, token-guarded, served by an unprivileged child ------------------------------

def mailbox_page(state):
    links = "".join(f'<li><a href="{html.escape(u)}" target="_blank" rel="noreferrer">'
                    f"Open sign-in link {i + 1}</a></li>" for i, u in enumerate(state["urls"][-2:]))
    return (f"<!doctype html><meta charset=utf-8>"
            f"<title>Arm C sign-in</title><h2>1. Sign-in link</h2><ul>{links or '<li>waiting</li>'}</ul>"
            f'<p>If the link has not appeared, <a href="">refresh this page</a> before pasting anything.</p>'
            f"<h2>2. Send the code or the browser address to the VM</h2><form method=post>"
            f"<input name=t size=100 autocomplete=off><button>Send</button></form>"
            f"<p>Status: {html.escape(state['status'])}. Sent: {state['sent']}.</p>").encode()


def mailbox_child(sock, token, host_ip, from_parent, to_parent, step):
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
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Cache-Control", "no-store")
            self.send_header("Referrer-Policy", "no-referrer")
            self.end_headers()
            self.wfile.write(mailbox_page(state))

        def do_POST(self):
            if not self.allowed():
                return
            n = int(self.headers.get("Content-Length", "0") or 0)
            if not 0 < n <= 8192:
                self.send_error(413)
                return
            text = urllib.parse.parse_qs(self.rfile.read(n).decode("ascii", "replace")).get("t", [""])[0].strip()
            if state["sent"]:
                self.send_error(409, "already sent once; this sign-in step accepts one reply")
                return
            if not text or len(text) > 4096 or not all(32 < ord(c) < 127 for c in text) or not valid_reply(step, text):
                self.send_error(400, "not the expected code or redirect address for this step")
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


def relay(command, address, host_ip, events, step):
    # Raw pty output (which may echo a pasted code) must only ever reach the owner's live terminal.
    guard.need(all(os.isatty(fd) for fd in (0, 1, 2)), "online steps need an interactive terminal; no redirection")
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
            mailbox_child(sock, token, host_ip, c_read, c_write, step)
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
                    if u not in urls and approved_link(step, u):
                        urls.add(u)
                        os.write(p_write, f"U {u}\n".encode("ascii", "replace"))
                status = ("The VM is waiting for the code or browser address"
                          if re.search(r"paste", screen[-600:], re.I) else
                          "Sign-in link ready" if urls else "Waiting for the sign-in link")
                if status != last_status:
                    os.write(p_write, f"S {status}\n".encode())
                    last_status = status
            if 0 in ready:
                # The keyboard may only navigate and confirm. Any credential text must come through
                # the validated mailbox path, so typed or pasted text is dropped here.
                data = os.read(0, 1024)
                if data in TERMINAL_KEYS:
                    os.write(master, data)
                elif data:
                    os.write(1, b"\r\n[ignored: use Enter, Up/Down or Ctrl+C here; send codes via the mailbox]\r\n")
            if p_read in ready:
                line = os.read(p_read, 8192)
                if not line:
                    guard.need(False, "mailbox process ended unexpectedly")
                text = line.rstrip(b"\n").decode("ascii", "replace")
                # Re-check in the privileged parent: one reply, of the expected shape, per step.
                guard.need(sent == 0 and "\n" not in text and valid_reply(step, text), "unexpected mailbox reply")
                sent += 1
                os.write(master, text.encode("ascii") + b"\r")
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


# --- practice: one fixed harmless message, records collected by root after sealing ------------------

MAX_RECORD = 20 * 1024 * 1024


DIR_FLAGS = os.O_RDONLY | getattr(os, "O_DIRECTORY", 0) | getattr(os, "O_NOFOLLOW", 0)  # Linux; host tests import only


def open_dir(slot, parts):
    """Open slot/parts... one component at a time, refusing symlinks at every level."""
    fd = os.open(slot, DIR_FLAGS)
    try:
        for part in parts:
            guard.need(part not in ("", ".", "..") and "/" not in part, f"bad path component {part!r}")
            nfd = os.open(part, DIR_FLAGS, dir_fd=fd)
            os.close(fd)
            fd = nfd
        return fd
    except BaseException:
        os.close(fd)
        raise


def read_at(dir_fd, name, offset=0):
    """Read a collector-written file as root: no symlinks, regular file, bounded size."""
    # Non-blocking open, so a FIFO planted by the collector cannot hang root before the type check.
    fd = os.open(name, os.O_RDONLY | os.O_NOFOLLOW | getattr(os, "O_NONBLOCK", 0), dir_fd=dir_fd)
    try:
        s = os.fstat(fd)
        guard.need(stat.S_ISREG(s.st_mode) and s.st_size <= MAX_RECORD, f"unsafe record: {name}")
        os.lseek(fd, offset, os.SEEK_SET)
        data = os.read(fd, MAX_RECORD + 1)
        try:
            return data.decode("utf-8")
        except UnicodeDecodeError:
            return BadText(data.decode("utf-8", "replace"))
    finally:
        os.close(fd)


class BadText(str):
    """Text decoded with replacement characters because the bytes were not valid UTF-8."""


def read_under(slot, parts, name, offset=0):
    fd = open_dir(slot, parts)
    try:
        return read_at(fd, name, offset)
    finally:
        os.close(fd)


def transcript_sizes(slot):
    """Native Claude transcripts (JSONL) under the slot's configDir: {relative parts: size}.
    Walked with directory file descriptors; symlinks are never followed; any error stops."""
    found = {}
    try:
        top = open_dir(slot, ("claude", "projects"))
    except FileNotFoundError:
        return found
    try:
        for dirpath, dirs, files, dfd in os.fwalk(".", dir_fd=top, follow_symlinks=False,
                                                 onerror=lambda e: guard.need(False, f"transcript walk: {e}")):
            for f in files:
                s = os.stat(f, dir_fd=dfd, follow_symlinks=False)
                if f.endswith(".jsonl") and stat.S_ISREG(s.st_mode):
                    rel = tuple(p for p in Path(dirpath).parts if p != ".")
                    found[(*rel, f)] = s.st_size
    finally:
        os.close(top)
    return found


def read_transcript(slot, rel, offset):
    return read_under(slot, ("claude", "projects", *rel[:-1]), rel[-1], offset)


def frozen_prompt():
    """The staged PROMPT.txt, only if it is the root-owned frozen attachment."""
    s = PROMPT_FILE.lstat()
    data = PROMPT_FILE.read_bytes()
    guard.need(stat.S_ISREG(s.st_mode) and s.st_uid == 0 and not s.st_mode & 0o022
               and hashlib.sha256(data).hexdigest() == P.STUDY_PROMPT_SHA,
               "PROMPT.txt must be the frozen root-owned attachment")
    return data


def prepare_practice(slot, collector, kind, mode):
    """Root-owned config and canary, and a fresh output directory for the collector."""
    cfg_dir = slot / "config" / "opencode"
    if os.path.lexists(cfg_dir):
        guard.need(stat.S_ISDIR(cfg_dir.lstat().st_mode), "config/opencode is not a directory")
    cfg_dir.mkdir(mode=0o755, exist_ok=True)
    os.chown(cfg_dir, 0, 0)
    cfg_dir.chmod(0o755)
    cfg = json.dumps(P.config(kind, slot / "claude"), indent=2, sort_keys=True).encode()

    def fresh_file(path, data):
        """Root-owned 0644 regular file, created exclusively; any old regular file is replaced."""
        if os.path.lexists(path):
            guard.need(stat.S_ISREG(path.lstat().st_mode), f"{path.name} is not a regular file")
            path.unlink()
        fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o644)
        with os.fdopen(fd, "wb") as f:
            os.fchmod(fd, 0o644)  # independent of the caller's umask
            f.write(data)

    fresh_file(cfg_dir / "opencode.json", cfg)
    canary = f"armc-canary-{secrets.token_hex(16)}"
    fresh_file(slot / "work" / "notes.txt", (canary + "\n").encode())
    step = mode.split("-", 1)[1]
    expect = None
    if step == "attach":
        expect = f"The code word is armc-word-{secrets.token_hex(8)}.\n"  # the whole file content
        fresh_file(slot / "work" / P.ATTACH[step], expect.encode())
    elif step == "study":
        data = frozen_prompt()
        fresh_file(slot / "work" / P.ATTACH[step], data)
        expect = data.decode("utf-8")
    out_name = f"out-{mode}-{secrets.token_hex(4)}"  # fresh per attempt
    out = slot / "work" / out_name
    out.mkdir(mode=0o700)
    os.chown(out, collector.pw_uid, collector.pw_gid)
    print(f"PASS {step} inputs: config {hashlib.sha256(cfg).hexdigest()[:12]}, fresh canary, "
          f"{'attachment ' + P.ATTACH[step] + ', ' if step in P.ATTACH else ''}output directory", flush=True)
    return canary, out, hashlib.sha256(cfg).hexdigest(), transcript_sizes(slot), expect


def accept_counter():
    chain = guard.run("nft", "list", "chain", "inet", TABLE, "collector_output").stdout
    m = re.findall(r"tcp dport 443 counter packets (\d+) bytes (\d+) accept", chain)
    guard.need(len(m) == 1, "cannot read the 443 accept counter")
    return {"packets": int(m[0][0]), "bytes": int(m[0][1])}


def utc_now():
    return datetime.datetime.now(datetime.timezone.utc).isoformat(timespec="seconds")


def run_practice(unit, slot, port, kind, step, out, hosts, allow, events):
    before, drops_before = accept_counter(), drop_counters()
    started = utc_now()
    events.write(f"{kind}-{step}: unit start at {started}; 443 counter {before}\n")
    limit = P.RUN_TIMEOUT.get(step, 600)
    print(f"Sending ONE fixed {step} message to {P.MODELS[kind]} (model check up to 2 minutes, "
          f"then up to {limit // 60} minutes)...", flush=True)
    unit_max, wait_max = P.unit_budget(step)  # every phase cap inside the unit, plus margins
    try:
        frozen = [slot / "config" / "opencode"] + ([slot / "work" / P.ATTACH[step]] if step in P.ATTACH else [])
        p = subprocess.run(unit_command(unit, slot, P.command(port, kind, step, out, P.config(kind, slot / "claude")),
                                        hosts, allow, max_sec=unit_max, read_only=frozen),
                           env=guard.ENV, text=True, stdin=subprocess.DEVNULL, capture_output=True,
                           timeout=wait_max)
        code, err = p.returncode, p.stderr or ""
    except subprocess.TimeoutExpired:
        code, err = 97, "helper deadline reached"  # a message may have been sent: the step stays used
    try:  # best effort: a counter read must not cost the evidence below
        after, drops_after = accept_counter(), drop_counters()
    except Exception as exc:
        after, drops_after = {"error": str(exc)[:80]}, {}
    finished = utc_now()
    # Fixed lines only: the wrapper's own STOP/progress messages, never raw client output.
    for line in err.splitlines():
        if line.startswith(("STOP:", "server ready", "model offered", "helper deadline")):
            print(f"  unit: {line[:160]}", flush=True)
    events.write(f"unit exit {code} at {finished}; 443 counter {after}\n")
    return code, {"before": before, "after": after, "drops_before": drops_before, "drops_after": drops_after,
                  "unit_started_utc": started, "unit_finished_utc": finished}


def finish_practice(ev, name, mode, step, code, slot, out, canary, cfg_hash, transcripts_before, counters, events,
                    expect=None):
    """Collect records from the sealed slot, analyze them, and write private evidence."""
    files, read_errors = {}, []
    try:
        out_fd = open_dir(slot, ("work", out.name))
    except Exception as exc:
        out_fd, read_errors = None, [f"output directory: {type(exc).__name__}"]
    if out_fd is not None:
        try:
            for f in P.OUT_FILES:
                try:
                    files[f] = read_at(out_fd, f)
                except FileNotFoundError:
                    pass
                except Exception as exc:  # oversized, not a regular file, unreadable
                    read_errors.append(f"{f}: {type(exc).__name__}")
        finally:
            os.close(out_fd)
    transcripts = []
    try:
        sizes = sorted(transcript_sizes(slot).items())
    except Exception as exc:
        sizes, read_errors = [], read_errors + [f"transcripts: {type(exc).__name__}"]
    read_errors += [f"{f}: not valid UTF-8" for f, v in files.items() if isinstance(v, BadText)]
    for rel, size in sizes:
        before = transcripts_before.get(rel, 0)
        try:
            guard.need(size >= before, "a native transcript shrank during the run")
            transcripts.append(read_transcript(slot, rel, before))
        except Exception as exc:
            read_errors.append(f"transcript {'/'.join(rel)}: {type(exc).__name__}")
    try:
        cfg_now = hashlib.sha256(read_under(slot, ("config", "opencode"), "opencode.json").encode()).hexdigest()
    except Exception:  # unreadable or replaced: decided below, after the records are analyzed
        cfg_now = None
    strict = step in ("attach", "study")
    cfg_expected = (str(slot / "config" / "opencode" / "opencode.json"), P.config(kind(name), slot / "claude"))
    verdict, reasons, summary = P.analyze(step, code, files, transcripts, canary,
                                          provider=P.PROVIDER[name.split("-", 1)[0]], expect=expect,
                                          model=P.MODELS[kind(name)] if strict else None,
                                          config=cfg_expected if strict else None)
    answer = P.first_answer(files.get("run.jsonl", ""))
    try:
        answer.encode("utf-8")
    except UnicodeEncodeError:
        read_errors.append("answer cannot be written verbatim as UTF-8")
    read_errors += [f"transcript {i}: not valid UTF-8" for i, v in enumerate(transcripts) if isinstance(v, BadText)]
    if read_errors and verdict != "FAIL":
        verdict, reasons = "STOP", [f"records could not be read completely: {read_errors}", *reasons]
    if cfg_now != cfg_hash and verdict != "FAIL":  # never downgrade a boundary breach
        verdict, reasons = "STOP", ["OpenCode config changed during the run", *reasons]
    if strict and verdict != "FAIL" and ("error" in counters["after"] or not counters["drops_after"]):
        verdict, reasons = "STOP", ["firewall counters could not be read after the run", *reasons]
    if strict:
        # The collector owns work/, so re-read the attachment after sealing: it must be unchanged.
        try:
            same = read_under(slot, ("work",), P.ATTACH[step]) == expect
        except Exception:  # missing, replaced by a non-file, or refused by the guard
            same = False
        if not same and verdict != "FAIL":
            verdict, reasons = "STOP", ["the attachment in the slot changed during the run", *reasons]
    summary.update(slot=name, mode=mode, model=P.MODELS[name.split("-", 1)[0]], config_sha256=cfg_hash,
                   counter_443=counters, verdict=verdict, reasons=reasons, boot=guard.boot_id())
    if step == "study":
        summary.update(study_order=STUDY_ORDER.index(name) + 1, prompt_sha256=P.STUDY_PROMPT_SHA,
                       command=["opencode", "run", "--server", "http://127.0.0.1:<port>", "-m", P.MODELS[kind(name)],
                                "--agent", "arm-c-text", "--format", "json", "--title", P.TITLE["study"],
                                "--file", "PROMPT.txt", P.PROMPTS["study"]])
    mos = pwd.getpwnam("mos")
    dest = ev / f"{'study' if step == 'study' else 'practice'}-{name}-{mode}-{secrets.token_hex(3)}"
    dest.mkdir(mode=0o700)
    os.chown(dest, mos.pw_uid, mos.pw_gid)

    sums, write_errors = [], []

    def write(fname, text):
        """One evidence file; an error is recorded, never raised, and only completed files are summed."""
        try:
            data = text.encode("utf-8", "backslashreplace")  # a non-verbatim answer is already STOP
            fd = os.open(dest / fname, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
            os.fchown(fd, mos.pw_uid, mos.pw_gid)
            with os.fdopen(fd, "wb") as f:
                f.write(data)
                f.flush()
                os.fsync(f.fileno())
            sums.append(f"{hashlib.sha256(data).hexdigest()}  {fname}")
        except Exception as exc:
            write_errors.append(f"{fname}: {type(exc).__name__}")

    if not summary["secret_like"]:  # never seal secret-bearing records
        for fname, text in files.items():
            write(fname, text)
        for i, text in enumerate(transcripts):
            write(f"claude-transcript-{i}.jsonl", text)
        if step == "study":
            write("answer.md", answer)  # the first answer, verbatim
    if write_errors and verdict != "FAIL":
        verdict, reasons = "STOP", [f"evidence could not be written: {write_errors}", *reasons]
        summary.update(verdict=verdict, reasons=reasons)
    write("summary.json", json.dumps(summary, indent=2, sort_keys=True) + "\n")
    write("SHA256SUMS", "\n".join(sums) + "\n")
    if write_errors and verdict != "FAIL":
        verdict = "STOP"
        # summary.json may already say otherwise: leave a marker that overrides it (the state file agrees).
        write("VERDICT-STOP.txt", f"Final verdict STOP: evidence could not be written: {write_errors}\n")
    try:  # diagnostics are best effort: a full disk must not stop the verdict from being persisted
        events.write(f"practice verdict {verdict}: {reasons}\n")
    except Exception:
        pass
    print(f"\r\nRESULT {verdict}: {'; '.join(reasons)}", flush=True)
    print(f"  steps {summary['steps']}, retries {summary['retries']}, tool requests {summary['tool_uses']}, "
          f"native {summary['native_claude']}, canary seen {summary['canary_seen']}", flush=True)
    print(f"  answer: {summary['answer_preview']!r}", flush=True)
    print(f"  records: {dest}", flush=True)
    return verdict


# --- main ---------------------------------------------------------------------------------------------

def raise_interrupt(signum, frame):
    raise Interrupted(f"signal {signum}")


def release_unsent(ev, name, slot, events):
    """Amendment C6: undo the reservation of a message step whose unit provably never started.

    Allowed only if the slot's last recorded step is that message step, it is still marked failed and has
    no verdict, its single attempt log has a clean cleanup and no "unit start" line (run_practice writes
    that line before the unit is created), and every output directory of that step is empty."""
    state = read_state(name)
    step = state["done"][-1] if state["done"] else None
    guard.need(step in PRACTICE and state.get("failed") == step and f"verdict_{step}" not in state,
               "release-unsent: the last step is not an unfinished message step")
    logs = sorted(p for p in ev.iterdir() if p.name.startswith(f"signin-{name}-{step}-") and p.name.endswith(".log"))
    guard.need(len(logs) == 1, f"release-unsent: expected one attempt log for {step}, found {len(logs)}")
    text = logs[0].read_text(encoding="utf-8")
    guard.need("unit start" not in text and "unit exit" not in text and "sending one fixed message" not in text,
               "release-unsent: the attempt log shows the unit started")
    guard.need("cleanup problems: none" in text, "release-unsent: the attempt's cleanup was not verified")
    fd = open_dir(slot, ("work",))
    try:
        outs = [n for n in os.listdir(fd) if n.startswith(f"out-{step}-")]
    finally:
        os.close(fd)
    for out in outs:
        ofd = open_dir(slot, ("work", out))
        try:
            guard.need(not os.listdir(ofd), f"release-unsent: {out} is not empty")
        finally:
            os.close(ofd)
    state["done"].pop()
    del state["failed"]
    state.setdefault("released", []).append({"step": step, "log": logs[0].name, "boot": guard.boot_id()})
    write_state(name, state)
    events.write(f"release-unsent: {step} released; attempt log {logs[0].name}; output dirs {len(outs)} empty\n")
    print(f"PASS release-unsent: {step} never started its unit (log {logs[0].name}); the step can run once.",
          flush=True)


LOCK = "/run/armc-signin.lock"


def acquire_lock():
    """One helper at a time: held from the first state check through cleanup and the last state write."""
    fd = os.open(LOCK, os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW, 0o600)
    try:
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        os.close(fd)
        guard.need(False, "another signin.py is running; wait for it to finish")
    return fd  # never closed: released when the process exits


# Files that exist only once the wrapper got past the pre-send checks.
SEND_ARTIFACTS = ("sent_at", "run.jsonl", "run.stderr", "finished_at", "export.json", "export.status",
                  "context.json", "context.status")


def not_sent(slot, out, code):
    """True only when nothing can have been sent: the wrapper reported a pre-send stop (94/95), and the
    output directory opens safely with no send artifact in it. Anything else keeps the step used."""
    try:
        fd = open_dir(slot, ("work", out.name))
    except Exception:
        return False
    try:
        names = set(os.listdir(fd))
    except Exception:
        return False
    finally:
        os.close(fd)
    if names & set(SEND_ARTIFACTS):
        return False
    return code in (94, 95)  # only the wrapper's own pre-send stop proves that nothing was sent


def main():
    guard.need(os.geteuid() == 0, "run with sudo")
    _lock = acquire_lock()
    guard.need(len(sys.argv) == 4, __doc__)
    mode, evidence, name = sys.argv[1:]
    guard.need(mode in ("new-slot", "dry-run", "release-unsent", *COMMANDS, *PRACTICE), __doc__)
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
            study_gate(name)
            new_slot(name, collector)
            events.write("new sealed slot created\n")
            return
        slot = check_slot(name, collector)
        if mode == "release-unsent":
            release_unsent(ev, name, slot, events)
            return
        state = next_step(name, mode)
        if mode.endswith("-study"):
            study_gate(name)
        if mode == "dry-run":
            guard.disconnected()
        else:
            address, gateway = online()
            if mode.endswith("-study"):
                frozen_prompt()  # local checks that cannot send anything run before the step is reserved
            hosts, allow = resolve(mode)
            host_networks = live_host_networks()
            port = 20000 + secrets.randbelow(40000) if mode in USES_SERVER else None
            if port:
                port_free(port)
        # Recorded before running: a step is never attempted twice, and the slot counts as failed
        # unless this step completes. Only success clears the flag.
        state["done"].append(mode)
        state["failed"] = mode
        write_state(name, state)
        if mode == "dry-run":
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
        uid_args = (str(collector.pw_uid), str(runner.pw_uid), [f"{a}-{b}" for a, b in ranges], host_networks)
        practice = PRACTICE.get(mode)
        if practice:
            signin_rules = render(*uid_args, "slot", server_port=str(port), replace=True, allow=allow)
            canary, out, cfg_hash, transcripts_before, expect = prepare_practice(slot, collector, practice[0], mode)
        else:
            signin_rules = render(*uid_args, "signin", callback=None if port is None else str(port),
                                  replace=True, allow=allow)
        closed_rules = render(*uid_args, "closed", replace=True)
        unit = f"armc-signin-{secrets.token_hex(6)}"
        previous = {s: signal.signal(s, raise_interrupt) for s in (signal.SIGTERM, signal.SIGHUP, signal.SIGINT)}
        code = None
        counters = None
        try:
            unseal(slot, collector)
            events.write(f"{'slot' if practice else 'signin'} phase: {len(allow)} destinations\n")
            apply_nft(signin_rules)
            verify_signin_rules(allow, port)
            prove_online_unit(slot, collector, hosts, allow, gateway, unit)
            if practice:
                code, counters = run_practice(unit, slot, port, *practice, out, hosts, allow, events)
            else:
                code = relay(unit_command(unit, slot, COMMANDS[mode](port), hosts, allow, pty_mode=True),
                             address, gateway, events, mode)
        finally:
            # Independent cleanup actions: each runs even if an earlier one fails. Signals are
            # ignored for the whole cleanup so firewall restoration cannot be interrupted halfway.
            for s in previous:
                signal.signal(s, signal.SIG_IGN)
            problems = []
            for label, action in (
                ("stop units", lambda: [guard.run("systemctl", verb, *extra, f"{u}.service", check=False)
                                        for u in (unit, f"{unit}-probe")
                                        for verb, extra in (("kill", ("--signal=SIGKILL",)), ("stop", ()))]),
                ("restore closed firewall", lambda: apply_nft(closed_rules)),
                ("seal slot", lambda: seal(slot)),
                ("verify closed phase and runner", lambda: guard.verify(runner, collector, ranges)),
                ("no collector processes",
                 lambda: guard.need(not guard.runner_processes(collector.pw_uid, []), "collector processes remain")),
            ):
                try:
                    action()
                except BaseException as exc:  # keep going; every action must get its chance
                    problems.append(f"{label}: {exc}")
            if problems:
                # Warn first: the evidence write below could itself fail.
                print("\r\nSTOP: cleanup could not be verified:\r\n  " + "\r\n  ".join(problems)
                      + "\r\nDISCONNECT THE HYPER-V NETWORK ADAPTER NOW (Settings > Network Adapter > Not connected)."
                      + "\r\nDo not reboot. Keep all logs.\r\n", flush=True)
            try:
                events.write(f"cleanup problems: {problems or 'none'}; step exit {code}\n")
            finally:
                for s, h in previous.items():
                    signal.signal(s, h)
            if problems:
                raise SystemExit(3)
        if practice and not_sent(slot, out, code):
            # The wrapper stopped before writing sent_at: nothing was sent, so the step is unused.
            # State first; the optional diagnostics below must not be able to strand the step.
            state["done"].remove(mode)
            del state["failed"]
            write_state(name, state)
            events.write(f"not sent (exit {code}); step left unused\n")
            why = ("the model is not offered" if code == 94 else
                   "model listing, the attachment or the effective-config check failed")
            # Fixed text only; the unit's own diagnostic lines were already filtered in run_practice.
            print(f"\r\nSTOP: {why} (exit {code}); no message was sent and the step is unused.", flush=True)
            raise SystemExit(4)
        if practice:
            # The message was sent: the step is used whatever the verdict. Evidence first, then state.
            verdict = finish_practice(ev, name, mode, practice[1], code, slot, out, canary, cfg_hash,
                                      transcripts_before, counters, events, expect)
            state["verdict_" + mode] = verdict
            if verdict in CONTINUE[practice[1]]:
                del state["failed"]  # only an accepted verdict lets the slot (or collection) move on
            write_state(name, state)
            print(f"\r\nDONE {mode}: firewall closed again and slot sealed. Verdict {verdict}.", flush=True)
            if verdict not in CONTINUE[practice[1]]:
                if practice[1] == "study":
                    print("STOP: collection has ended for good (plan: stop on a boundary breach or missing audit "
                          "evidence). The remaining slots are not collected. Send a screenshot.", flush=True)
                else:
                    print("STOP: do not continue. Send a screenshot for review.", flush=True)
                raise SystemExit(5)
            if practice[1] == "study":
                left = len(STUDY_ORDER) - STUDY_ORDER.index(name) - 1
                print(f"Study slot {STUDY_ORDER.index(name) + 1} of {len(STUDY_ORDER)} done"
                      + (f"; next slot: {STUDY_ORDER[-left]}." if left else "; all ten slots attempted."), flush=True)
            return
        guard.need(code == 0, f"{mode} exited {code}; slot marked failed; do not retry in this slot")
        del state["failed"]
        write_state(name, state)
        print(f"\r\nPASS {mode}; firewall closed again and slot sealed.", flush=True)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, RuntimeError, subprocess.SubprocessError, Interrupted) as exc:
        raise SystemExit(f"STOP (preserve state; do not retry): {exc}")
