"""Host-testable fail-closed decisions for privileged guest entry points."""

import errno
import json
import re
import subprocess
import uuid


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def require_absent_table(status, stdout, stderr, family, name):
    require(status == 0 and not stderr.strip(), "nft table inventory did not succeed")
    obj = json.loads(stdout)
    require(isinstance(obj, dict) and set(obj) == {"nftables"}, "malformed nft inventory")
    rows = obj["nftables"]
    require(isinstance(rows, list) and bool(rows)
            and isinstance(rows[0], dict) and set(rows[0]) == {"metainfo"}
            and isinstance(rows[0]["metainfo"], dict)
            and rows[0]["metainfo"].get("json_schema_version") == 1, "missing nft schema metadata")
    for row in rows[1:]:
        require(isinstance(row, dict) and set(row) == {"table"}, "unexpected nft inventory record")
        table = row["table"]
        require(isinstance(table, dict) and isinstance(table.get("family"), str)
                and isinstance(table.get("name"), str), "malformed nft table")
        require((table["family"], table["name"]) != (family, name),
                "collector nft table already exists; preserve state")


def dvd_mount_targets(stdout, device, device_id):
    """Use a successful, unfiltered findmnt inventory, including aliases/binds."""
    require(re.fullmatch(r"/dev/[A-Za-z0-9._/-]+", device)
            and re.fullmatch(r"[0-9]+:[0-9]+", device_id), "invalid DVD identity")
    obj = json.loads(stdout)
    require(isinstance(obj, dict) and set(obj) == {"filesystems"}
            and isinstance(obj["filesystems"], list) and obj["filesystems"],
            "missing kernel mount inventory")
    targets = []
    for row in obj["filesystems"]:
        require(isinstance(row, dict) and set(row) == {"source", "target", "maj:min"}
                and isinstance(row["source"], str) and isinstance(row["target"], str)
                and row["target"].startswith("/") and isinstance(row["maj:min"], str)
                and re.fullmatch(r"[0-9]+:[0-9]+", row["maj:min"]), "malformed kernel mount record")
        if row["source"].split("[", 1)[0] == device or row["maj:min"] == device_id:
            targets.append(row["target"])
    return targets


def run_with_private_stdio(command, *, env, timeout):
    return subprocess.run(command, env=env, timeout=timeout, check=False, close_fds=True,
                          stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE)


def validate_connect_probe(status, stdout, stderr, *, cgroup, netns_inode, family, host, port,
                           expect_denial):
    require(status == 0 and not stderr.strip(), f"loopback probe failed (exit {status})")
    require(len(stdout) <= 4096 and len(stdout.splitlines()) == 1, "expected exactly one probe JSON line")

    def unique_fields(items):
        fields = {}
        for key, value in items:
            require(key not in fields, "duplicate probe field")
            fields[key] = value
        return fields

    details = json.loads(stdout, object_pairs_hook=unique_fields)
    expected = {"uid": 0, "euid": 0, "cgroup": cgroup, "netns_inode": netns_inode,
                "family": family, "host": host, "port": port}
    require(isinstance(details, dict) and set(details) == {*expected, "connect_errno"},
            "unexpected loopback probe fields")
    for key, value in expected.items():
        require(type(details[key]) is type(value) and details[key] == value, f"probe {key} mismatch")
    accepted = {errno.EPERM, errno.EACCES, errno.EAGAIN, errno.ETIMEDOUT} if expect_denial else {0}
    error = details["connect_errno"]
    require(type(error) is int and error in accepted, "unexpected connect_ex result")
    return details


def classify_denial(error, *, masked=False, originally_present=False, intentionally_absent=False):
    if error in (errno.EACCES, errno.EPERM):
        require(not intentionally_absent, "cannot prove intentional absence from a permission error")
        return "permission denied"
    if error == errno.ENOENT:
        if intentionally_absent and not originally_present:
            return "intentional service absence"
        if masked and originally_present:
            return "verified masking"
    raise ValueError(f"boundary denial not established (errno={error})")


def boot_token(value):
    result = str(uuid.UUID(value))
    require(result == value, "bad kernel boot ID")
    return result


def new_marker(boot_id, runner_uid, collector_uid, evidence_id, nonce):
    boot_token(boot_id)
    require(type(runner_uid) is int and type(collector_uid) is int
            and min(runner_uid, collector_uid) > 0 and runner_uid != collector_uid, "bad marker UIDs")
    require(re.fullmatch(r"[a-f0-9]{32}", nonce), "bad marker nonce")
    return {"state": "preparing", "boot_id": boot_id, "runner_uid": runner_uid,
            "collector_uid": collector_uid, "evidence_id": evidence_id, "nonce": nonce}


def transition(marker, state, *, reason=None):
    require(marker.get("state") == "preparing" and state in ("success", "failure"), "invalid marker transition")
    if state == "success":
        require(isinstance(marker.get("original"), dict) and reason is None, "missing original state")
    else:
        require(isinstance(reason, str) and bool(reason), "missing failure reason")
    return marker | {"state": state, **({"reason": reason} if reason else {})}


def receipt(marker):
    return f"PASS preparation {marker['nonce']} boot {marker['boot_id']}"


def verify_marker(marker, boot_id, runner_uid, collector_uid, evidence_id, final_log_line):
    boot_token(boot_id)
    require(isinstance(marker, dict) and marker.get("state") == "success", "no successful preparation")
    require(marker.get("boot_id") == boot_id, "guest rebooted; runtime guards cannot be reused")
    require((marker.get("runner_uid"), marker.get("collector_uid"), marker.get("evidence_id"))
            == (runner_uid, collector_uid, evidence_id), "preparation identity/evidence mismatch")
    require(isinstance(marker.get("original"), dict)
            and isinstance(marker.get("nonce"), str) and re.fullmatch(r"[a-f0-9]{32}", marker["nonce"]),
            "malformed successful preparation marker")
    require(final_log_line == receipt(marker), "missing durable preparation log receipt")
