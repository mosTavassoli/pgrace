# Arm B VM staging snapshot

Archives and script copies are in `F:\tmp-ai-race-vm-b\serve`. Stage 1 is the
trusted standalone fixture from `ae08759`, with neither `samples/` nor
`samples-b/`. Stage 2 carries only the ten Arm B answers from `ae08759`,
owner metadata from `4505a7a`, and the review files. The host server remains
`172.21.0.1:8000`.

Before running, acknowledge the metadata limitation: the labels are the
owner's retrospective report, and the timestamps are save-time upper bounds.
The offline script refuses missing or placeholder label/time entries. If
metadata changes, rebuild stage 2 and refresh its hash in `vm-setup.sh`
and `SHA256SUMS`. Do not repair or remove the two unsupported raw answer
fences; the runner records them as extraction failures before compilation
or DB execution.

In a new disposable VM, run `vm-setup.sh` online; it runs the two required
trusted controls before downloading stage 2 as text. Then disconnect the
Hyper-V NIC and turn off Enhanced Session Mode before running
`bash ~/race-run-b.sh`. Record the result archive hash inside the VM before
reconnecting to retrieve it. The VM scripts were prepared, not executed.
