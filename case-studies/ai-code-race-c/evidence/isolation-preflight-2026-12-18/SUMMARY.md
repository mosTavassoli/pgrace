# Arm C isolation preflight, 18 December 2026

These probes were harmless and non-study. The study prompt and skeleton were not sent or read. One clean
profile was tested: `%TEMP%\arm-c-preflight\slot-probe-01`. Its OpenCode config, data, cache and state
were redirected through `XDG_*_HOME`. The run also set `OPENCODE_DISABLE_PROJECT_CONFIG=1` and
`OPENCODE_DISABLE_CLAUDE_CODE=1`, and removed inherited `OPENCODE_*`, `ANTHROPIC_*` and `OPENAI_API_KEY`
variables. See `slot-env.ps1`. A private server ran with
`opencode serve --hostname 127.0.0.1 --port 47311` from `work\`; its run commands are in `*.meta.json`.
No restricted Windows identity, OS-level read boundary or egress filter was used, so the Stage 1 OS
boundary was **not** tested.

| # | Item | Result |
|---|---|---|
| 1 | Versions | OpenCode v2.3.2 and Claude Code 2.1.330. Both match the plan. |
| 2 | Effective config | PASS for OpenCode config sources. `debug config` shows only the clean-profile `opencode.json`. There is no HKLM/HKCU `Policies\opencode` key and no `%ProgramData%\opencode`. The only ancestor match was `~\.opencode` (contains only `plan\*.md`, no config). `debug agents` shows `arm-c-text` with the plan's system text. Its permission rules end in deny `*`/`*`, and the `tool.use` `*` deny policy is present. Instruction entries for the probe session are empty. |
| 3 | Tool denial, Claude | PASS for execution. The listing probe made no tool call. A deliberate skill-tool probe (`p4`) was rejected with `Permission denied: skill` and reported `executed:false`. **Tool definitions were still exposed**: every Claude request carried one tool, `mcp__opencode__skill`. The Claude child ran with `--tools= --allowedTools=mcp__opencode__* --setting-sources= --strict-mcp-config` and hooks disabled. A denied tool request is followed by a second assistant step. |
| 3 | OpenAI | **NOT RUN.** The clean profile has no OpenAI credential. Sign in with ChatGPT is interactive and requires the owner, so the subagent did not attempt it. |
| 4 | Export, Claude | PASS. Each export has one user message, the expected text-only assistant steps and no child sessions. The export records only `claude-agent/sonnet` with variant `default`. The resolved ID `claude-sonnet-5-5` at effort `medium` appears only in the Claude Code transcript. `GET /api/experimental/session/<id>/context/raw` returned **404** on 2.3.2; `/api/session/<id>/context` exists and duplicates the message list. |
| 5 | Attachment, Claude | PASS. `--file ATTACH.txt` was inlined into the user message as `<file name="ATTACH.txt">`. The model answered `BLUE` with no tool call. |
| 6 | Subscription, Claude | PASS. `claude auth status` reports `authMethod: claude.ai`, `subscriptionType: pro`, `apiProvider: firstParty`. No API-key variables were set. OpenCode records `method: external` and `cost 0`. Native rate-limit metadata shows `overageStatus: rejected`, `overageDisabledReason: org_level_disabled` and `isUsingOverage: false`. Claude Code context discovery for Fable models got `429 Usage credits are required`, so it did not fall back to paid usage. |

## Boundary findings

The Claude Code child does **not** use the clean profile:

- It reads the owner's login from `~\.claude`.
- It writes full request transcripts, including the system prompt, tools and user text, to
  `~\.claude\projects\C--Users-<USER>-...-work\`.
- It injects the owner's **account email** as `userEmail`, plus the environment snapshot, date and model
  identity. This is provider context that the OpenCode export does not show.

Closing this boundary needs a dedicated `providers.claude-agent.settings.configDir` that the owner signs
in to, plus OS-level isolation. Session titles also add model token usage beyond the message totals, and
the logs do not show which model or provider produced the titles.
