# Arm C sixth amendment: slot 10 stopped by a helper bug before sending

**20 December 2026 · Owner-approved · Astra GO · Written after nine study answers were collected, before
the tenth was sent.** This amendment changes no rule about the prompt, models, order, rubric,
scoring or verdicts. It fixes one helper check and allows one audited retry of a step that
provably sent nothing.

## What happened

Slots 1 to 9 (`claude-study-01` … `claude-study-05`) were collected in the frozen order, all
COLLECTED. In slot 10, `openai-study-05`, the sign-in passed. The study step then stopped with
`STOP (preserve state; do not retry): DNS rule present`.

The step's own log shows `slot phase: 6 destinations` followed directly by
`cleanup problems: none; step exit None`. It has no `unit start` line, which the helper writes
before it creates the unit that sends the message. So no OpenCode process ran and no message
was sent. The cleanup restored the closed firewall and sealed the slot.

## Cause

`verify_signin_rules` stopped if the text `dport 53` appeared anywhere in the loaded firewall
chain. The chain also allows the in-unit OpenCode server on a random loopback port between
20000 and 59999. A port starting with 53 (for example 53412) produces `dport 53412`, which the
substring check misread as a DNS rule. That is about a 1-in-40 chance per step. The same check
had passed for the nine earlier study steps and every earlier online step.

## Change

1. The check now matches the port exactly (`\bdport 53\b`).
2. A new helper mode, `release-unsent`, clears the reservation of a message step only if all of
   these hold: it is the slot's last recorded step, it is still marked failed with no verdict,
   its single attempt log shows a verified cleanup and no sign that the unit started, and every
   output directory of that step is empty. It records the release in the slot state and the
   evidence log. It can be used once per step.
3. The study step in `openai-study-05` is released and run once, in the same signed-in slot.
   Every other rule in C5 applies unchanged, including STOP and FAIL ending collection.

## Why this is not a replacement

The plan forbids replacing attempted slots. Slot 10 was never attempted in the plan's sense:
no message reached a model. C5 already treats a pre-send stop as "not sent; the step is
unused" (wrapper exits 94 and 95). This failure happened one step earlier, in the helper
itself, so the existing path did not apply. We fix the bug and use the same principle:
nothing was sent, so the step is unused. We disclose it with the results.
