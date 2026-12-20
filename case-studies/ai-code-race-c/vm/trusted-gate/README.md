# Arm C VM: trusted gate only

This bundle covers [C3, step 2](../../AMENDMENT-C3-2026-12-18.md#order). It
installs pinned Java, Maven and Docker builds and runs the existing three-control
gate in a fresh Ubuntu 22.04 Hyper-V guest. It then stops. It does not create
`runner` or `collector`, install provider tools, sign in, or send a request.
The other VM scripts are not part of the bundle.

## On the Windows Hyper-V host

From `F:\pgrace`, use a reviewed recipe and a new output directory:

```powershell
& .\case-studies\ai-code-race-c\vm\trusted-gate\stage.ps1 `
    -FixtureCommit f902924 `
    -OutputDir "$env:TEMP\opencode\armc-trusted-gate"
```

The `serve` folder contains one archive. Its SHA-256 is printed separately.
Serve only that folder, only on the host's current Hyper-V guest-facing address.
Do not use the old Arm B address without checking it and do not bind to all
interfaces. The archive is public fixture material, not private evidence.

## Inside the fresh guest

Before provisioning, confirm checkpoints and Enhanced Session are off, no host
shares are mounted, and nobody has signed in to a provider. Stay online for
dependency downloads. Download the archive; compare its SHA-256 with the value
printed on the host **before extracting it**. In a new directory, unpack it,
then run `bash run.sh --check-input` to check the inner hashes without
installing anything.

Only inside the verified guest, run `bash run.sh --trusted-vm` as your Ubuntu
administrator (not root). The script asks for `sudo`; it does not ask for a
provider login. It will refuse an existing Arm C or Docker setup. It adds only
the guest administrator to the root Docker group for the trusted gate. That
group must never be granted to a generated-code runner.

**Stop at either outcome.** On pass, record the three `gate … PASS` lines.
On failure, retain the evidence under `~/armc/trusted-gate/`; do not rerun or
tune the gate silently. Do not sign in after this step. The runner rehearsal,
collection boundary and both-provider preflight are separate and still require
review and verification.

## Cleanup

Stop the host file server with `Ctrl+C` as soon as the download finishes.
After recording the archive hash, remove the archive staging folder you
created if you no longer need it. Keep the guest gate evidence. If installation
stops partway through, do not delete pieces of an existing guest setup just to
bypass the checks; save the logs and decide how to proceed first.
