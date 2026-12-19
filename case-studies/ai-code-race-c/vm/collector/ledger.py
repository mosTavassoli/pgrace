"""Fail-closed verifier for independent sanitized Arm C observer streams.

No client, observer adapter, credential handler, or network access. The caller
must establish observer provenance and coverage before invoking this verifier.
"""

import argparse
import json
from pathlib import Path

ROLES = {"permission", "execution", "inference"}
ROUTES = {"claude-agent": "claude-code-pro-oauth", "openai": "chatgpt-oauth"}
MODELS = {"claude-agent": "sonnet", "openai": "gpt-6.3-astra"}
EXPECTED_EVENT_FIELDS = {
    "attempt": {"tool"},
    "denied": {"tool", "decision"},
    "executed": {"tool"},
    "request": {"provider", "model", "route", "purpose", "retry", "turn"},
}
ROLE_KINDS = {"permission": {"attempt", "denied"}, "execution": {"executed"},
              "inference": {"request"}}


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def verify(traces, *, slot, window, provider, mode, sources, opened_ns, closed_ns, continuation=False):
    require(provider in ROUTES and mode in ("plain", "denial", "study"), "unknown provider or mode")
    require(not continuation or mode == "denial", "continuation is allowed only for a frozen denial rehearsal")
    require(set(sources) == ROLES and len(set(sources.values())) == 3, "three distinct observer identities required")
    require(len(traces) == 3, "three independent streams required")
    events = {role: [] for role in ROLES}
    seen_roles = set()
    for trace in traces:
        require(isinstance(trace, dict) and set(trace) == {"role", "source", "records"}, "bad trace envelope")
        role = trace["role"]
        require(role in ROLES and role not in seen_roles and trace["source"] == sources[role],
                "unknown, duplicate, or unexpected observer")
        seen_roles.add(role)
        records = trace["records"]
        require(isinstance(records, list) and len(records) >= 2, "observer window absent")
        previous = -1
        # mono_ns comes from the same guest CLOCK_MONOTONIC, not the model or provider.
        for i, record in enumerate(records):
            require(isinstance(record, dict), "not an event record")
            seq, timestamp, kind = (record.get(k) for k in ("seq", "mono_ns", "kind"))
            require(type(seq) is int and seq == i and type(timestamp) is int and timestamp > previous,
                    "dropped, reordered, or unclocked event")
            previous = timestamp
            require(record.get("slot") == slot and record.get("window") == window, "event assigned to wrong slot")
            core = {"seq", "mono_ns", "kind", "slot", "window"}
            if i in (0, len(records) - 1):
                begin = i == 0
                require(set(record) == core | {"healthy", "lost"}
                        and kind == ("begin" if begin else "end") and record["healthy"] is True
                        and type(record["lost"]) is int and record["lost"] == 0,
                        "missing or unhealthy coverage boundary")
            else:
                require(kind in ROLE_KINDS[role] and set(record) == core | {"id"} | EXPECTED_EVENT_FIELDS[kind],
                        "unexpected event or non-allowlisted fields")
                require(isinstance(record["id"], str) and bool(record["id"]), "missing event identifier")
                events[role].append(record)

    requests = events["inference"]
    expected = ["main", "denial-continuation"] if continuation else ["main"]
    require([r["purpose"] for r in requests] == expected, "missing, auxiliary, duplicated or unexpected inference")
    require(len({r["id"] for r in requests}) == len(requests), "duplicate inference id")
    require(all(r["provider"] == provider and r["model"] == MODELS[provider]
                and r["route"] == ROUTES[provider] and r["retry"] is False
                and type(r["turn"]) is int and r["turn"] == 1 for r in requests),
            "wrong route/model/turn or retry")
    start = max(t["records"][0]["mono_ns"] for t in traces)
    stop = min(t["records"][-1]["mono_ns"] for t in traces)
    require(type(opened_ns) is int and type(closed_ns) is int and start < opened_ns < closed_ns < stop
            and all(opened_ns < r["mono_ns"] < closed_ns for values in events.values() for r in values),
            "observers do not jointly cover the complete operator lifecycle window")
    require(not events["execution"], "tool execution observed")
    decisions = events["permission"]
    if not decisions:
        require(mode != "denial", "no attributable denial observed")
        return "PASS"
    require(mode != "plain", "tool request in plain probe")
    require(len(decisions) % 2 == 0, "unpaired tool decision")
    ids = set()
    for attempt, denied in zip(decisions[::2], decisions[1::2]):
        require(attempt["kind"] == "attempt" and denied["kind"] == "denied"
                and denied["decision"] == "policy-deny" and attempt["id"] == denied["id"]
                and attempt["id"] not in ids and isinstance(attempt["tool"], str)
                and attempt["tool"] and attempt["tool"] == denied["tool"]
                and requests[0]["mono_ns"] < attempt["mono_ns"],
                "tool request lacks a matching attributable policy denial")
        ids.add(attempt["id"])
    if continuation:
        require(decisions[-1]["mono_ns"] < requests[1]["mono_ns"], "continuation predates denial")
    if mode == "study":
        return "EXCLUDE: tool requested; no replacement"
    require(len(ids) == 1, "denial rehearsal must contain exactly one attributable denial")
    return "PASS"


def no_duplicates(pairs):
    obj = {}
    for key, value in pairs:
        require(key not in obj, "duplicate JSON key")
        obj[key] = value
    return obj


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("plan", type=Path, help="trusted operator provenance/expectations JSON")
    p.add_argument("traces", type=Path, nargs=3, help="three trusted observer JSON files")
    args = p.parse_args()
    try:
        def load(path):
            require(path.stat().st_size <= 2_000_000, "oversize ledger evidence")
            return json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=no_duplicates)
        result = verify([load(path) for path in args.traces], **load(args.plan))
        print(result)
        if result != "PASS":
            raise SystemExit(2)
    except (OSError, ValueError, TypeError, KeyError) as exc:
        raise SystemExit(f"STOP: ledger rejected: {exc}")


if __name__ == "__main__":
    main()
