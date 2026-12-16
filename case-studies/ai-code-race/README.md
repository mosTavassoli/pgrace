# Stock reservation code race

This standalone Maven project is not part of the root reactor. It uses pgrace
0.1.0 from Maven Central. See the [frozen plan](../../results/ai-code-race/PLAN.md).
The two human-written controls are fixtures, not assistant samples.

## Collect and inspect

Only the owner collects answers, after recording the approved model labels and
settings. Copy the contents of the single block in [`prompt/PROMPT.md`](prompt/PROMPT.md)
into each fresh chat. The individual prompt files are also the fixture's source of
truth. Do not send the controls or harness. Save each full first response and
its metadata in its numbered slot; no regenerate button or repair round.

For the [Arm B follow-up](../../results/ai-code-race-b/PLAN.md), use only
[`prompt-b/PASTE-THIS.txt`](prompt-b/PASTE-THIS.txt) and save responses in
`samples-b/`. These slots use the same offline and review requirements.

Before running a sample:

1. Read the *whole* raw answer, including any code outside fences. Reject
   ambiguous submissions and changes outside the service and two repositories.
   The loader recognizes one Java type per plain or `java` backtick block,
   or a single unfenced Java source file. Duplicate/unknown files, other fences,
   and missing service code are reported as non-runnable; do not rewrite them.
2. Reject external I/O, subprocesses, new dependencies, reflection or dynamic
   loading, background work, secret/environment access, and any SQL or side
   effects outside the reservation operation. Review annotations, query strings,
   static initializers and nested code as well as the method body. Do not run
   anything you cannot explain. Record non-execution and its reason for the slot.
3. Before looking at results, record the locking/update mechanism, source
   line references, and effective transaction boundary in the slot's
   `review.md`, with the reviewer and isolation check. Use `unclear` if needed.
4. Run untrusted samples **only inside a disposable VM with its external NIC
   disconnected**; use Docker and Maven inside that VM. Preload dependencies
   and Testcontainers images before transferring any sample. Use an ordinary
   local Docker daemon, no host shares, no credentials or agent tools, no
   external adapters, and Maven offline. Verify outbound access is blocked.
   Set `TESTCONTAINERS_RYUK_DISABLED=true` in the guest so the reaper does not
   publish an extra port. The harness closes PostgreSQL; destroy the VM after use.
   PostgreSQL is the only service the harness exposes to the Java fixture,
   bound to guest loopback. `-DreviewedOffline=true` attests to the human checks;
   it is not a JVM sandbox. Do not use the flag if you cannot isolate the VM.

## Run from the pgrace root

```text
mvn -f case-studies/ai-code-race/pom.xml test "-Dsample=controls/unsafe"
mvn -f case-studies/ai-code-race/pom.xml test "-Dsample=controls/atomic"
mvn -o -f case-studies/ai-code-race/pom.xml test "-Dsample=samples/claude-01" "-DreviewedOffline=true"
```

Each invocation uses a fresh PostgreSQL container with no fixed host port.
Evidence goes to `results/ai-code-race/<slot>/raw.log`, with the input/extraction
manifest and the exact compiled source inputs beside it. Maven output can
also be captured as `maven.log`; build failures before JUnit require it.
Existing `raw.log` files are not overwritten. Keep failures and partial
logs instead of retrying a slot.

`-Dsample=samples-b/claude-01` writes to
`results/ai-code-race-b/claude-01/`; Arm A and control paths are unchanged.

The sequential smoke check separates normal return, sold-out and missing-item
behavior. The prompt specifies no particular missing-item exception, so a
non-database exception with unchanged data is accepted there. A smoke
mismatch with no unexpected exception is still raced for samples. Only the
harness's own reflection wrapper is removed; pgrace still sees the sample's
top-level exception. `apiMismatch` counts trials that did not have one normal
return and 19 declared sold-out rejections, even when database integrity held.
