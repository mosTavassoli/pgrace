# Change history

Each pull request has an [OpenSpec](https://github.com/Fission-AI/OpenSpec) change that records what happened and why.

- `changes/archive/`: finished changes. Read `proposal.md` for the reason, `design.md` for decisions, rejected ideas
  and review findings, and `tasks.md` for the work and how it was checked.
- `specs/`: behavior recorded so far. It starts with pull request 3 and does not yet describe everything pgrace does.
  Older behavior is documented in the [guide](../docs/guide.md).

## For a new pull request

You need Node.js 22.20 or newer. The CLI sends anonymous usage data unless `OPENSPEC_TELEMETRY=0` is set.

1. `npx @fission-ai/openspec@2.4.2 new change <name>`, then write the proposal, specs, design and tasks.
   For a change with no behavior change, set `skip_specs: true` in its `.openspec.yaml` and leave out the specs.
2. Add `x-pr: <number>` to `.openspec.yaml` once the pull request exists.
3. `npx @fission-ai/openspec@2.4.2 validate <name> --strict`
4. Before merging: `npx @fission-ai/openspec@2.4.2 archive <name> --yes`, and commit the result.
