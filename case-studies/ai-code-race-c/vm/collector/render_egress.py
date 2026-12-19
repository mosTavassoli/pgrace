"""Render (do not apply) a C3 collector nftables transaction."""

import argparse
from ipaddress import IPv4Address, IPv4Network, collapse_addresses


TABLE = "armc_collector_review"
RESOLVER = IPv4Address("9.9.9.9")
MAX_UID = 4294967294
NONPUBLIC = (
    "0.0.0.0/8", "10.0.0.0/8", "100.64.0.0/10", "127.0.0.0/8",
    "169.254.0.0/16", "172.16.0.0/12", "192.0.0.0/24", "192.0.2.0/24",
    "192.168.0.0/16", "198.18.0.0/15", "198.51.100.0/24",
    "203.0.113.0/24", "224.0.0.0/3",
)


def uid(value):
    if not value.isascii() or not value.isdecimal() or not 1 <= int(value) <= MAX_UID:
        raise ValueError(f"invalid non-root UID: {value!r}")
    return int(value)


def subuid_range(value):
    start, sep, end = value.partition("-")
    if not sep or uid(start) >= uid(end):
        raise ValueError("expected inclusive runner subuid range START-END")
    return uid(start), uid(end)


def port(value):
    if not value.isascii() or not value.isdecimal() or not 1024 <= int(value) <= 65535:
        raise ValueError("expected unprivileged loopback port")
    return int(value)


def nft_set(values):
    return "{ " + ", ".join(map(str, values)) + " }"


def allowed_addresses(values, denied):
    """Exact public IPv4 destinations resolved by the operator for one phase."""
    addresses = sorted({IPv4Address(value) for value in values})
    if not addresses or len(addresses) > 64:
        raise ValueError("expected 1-64 exact IPv4 destinations")
    for address in addresses:
        if address == RESOLVER or any(address in net for net in denied) or not address.is_global:
            raise ValueError(f"destination is not an allowed public address: {address}")
    return addresses


def render(collector, runner, runner_ranges, host_networks, phase,
           callback=None, server_port=None, replace=False, allow=None):
    collector, runner = uid(collector), uid(runner)
    if collector == runner:
        raise ValueError("collector and runner must have distinct UIDs")
    spans = sorted(subuid_range(value) for value in runner_ranges)
    if not spans:
        raise ValueError("runner subuid inventory is required")
    if any(start <= collector <= end or start <= runner <= end for start, end in spans):
        raise ValueError("runner subuid range overlaps a role UID")
    if any(a[1] >= b[0] for a, b in zip(spans, spans[1:])):
        raise ValueError("overlapping runner subuid ranges")

    host = [IPv4Network(value, strict=True) for value in host_networks]
    if not host or any(net.prefixlen <= 1 for net in host):
        raise ValueError("explicit host addresses or prefixes required")
    denied = list(collapse_addresses([*map(IPv4Network, NONPUBLIC), *host]))
    if any(RESOLVER in net for net in denied):
        raise ValueError("approved resolver overlaps a blocked range")
    if phase == "closed" and callback is None and server_port is None and allow is None:
        egress = ""
    elif (phase == "signin" and server_port is None and allow is not None
          or phase == "slot" and server_port is not None and callback is None and allow is not None):
        # No DNS for the collector: the operator resolves the reviewed names and
        # the unit gets a pinned /etc/hosts. Only these exact IPs on TCP 443.
        destinations = nft_set(allowed_addresses(allow, denied))
        listener = None if phase == "signin" and callback is None else port(
            callback if phase == "signin" else server_port)
        loopback = "" if listener is None else f"""\
        oifname "lo" ip saddr 127.0.0.1 ip daddr 127.0.0.1 tcp dport {listener} ct direction original counter accept
        oifname "lo" ip saddr 127.0.0.1 ip daddr 127.0.0.1 tcp sport {listener} ct direction reply counter accept
"""
        egress = loopback + f"""\
        oifname "lo" counter drop
        ip daddr @blocked_v4 counter drop
        fib daddr type local counter drop
        ip daddr {destinations} tcp dport 443 counter accept
"""
    else:
        raise ValueError("closed takes no port or destinations; signin takes destinations and an optional "
                         "callback; slot takes destinations and a server port")
    blocked_users = [runner, *(f"{lo}-{hi}" for lo, hi in spans)]
    # flush table alone does not reliably clear named sets on all versions.
    # Delete and recreate our own table in the SAME transaction.
    prefix = f"flush table inet {TABLE}\ndelete table inet {TABLE}\n" if replace else ""

    return prefix + f"""table inet {TABLE} {{
    set blocked_v4 {{
        type ipv4_addr
        flags interval
        elements = {nft_set(denied)}
    }}
    set runner_ids {{
        type uid
        flags interval
        elements = {nft_set(blocked_users)}
    }}
    chain armc_output {{
        type filter hook output priority filter; policy accept;
        meta skuid @runner_ids counter drop
        meta skuid {collector} jump collector_output
    }}
    chain collector_output {{
        meta nfproto ipv6 counter drop
{egress}        counter drop
    }}
}}
"""


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("collector-uid", "runner-uid"):
        parser.add_argument(f"--{key}", required=True)
    for key in ("runner-subuid", "host-network"):
        parser.add_argument(f"--{key}", required=True, action="append")
    parser.add_argument("--phase", choices=("closed", "signin", "slot"), required=True)
    parser.add_argument("--callback")
    parser.add_argument("--server-port")
    parser.add_argument("--replace", action="store_true")
    parser.add_argument("--allow", action="append")
    args = parser.parse_args()
    try:
        text = render(args.collector_uid, args.runner_uid, args.runner_subuid,
                      args.host_network, args.phase, args.callback, args.server_port,
                      args.replace, args.allow)
    except ValueError as exc:
        parser.error(str(exc))
    print(text, end="")


if __name__ == "__main__":
    main()
