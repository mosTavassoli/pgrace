# Proposal

## Why

pgrace proves a race, but somebody must first suspect the right code. An AI can do that part, and it can be wrong. We tested whether an AI
following one written skill could identify suspicious code and reproduce a race locally with pgrace.

The rules, the skill and a list of 19 eligible open-source applications were committed locally before five were drawn with a public
random number. The bar was a confirmed race in at least 2 of 5 projects and no false report.

| | Result |
|---|---|
| Projects with a race that a second AI session reproduced | 5 of 5 |
| Findings worth keeping | 13 |
| Findings that are limits the project already accepts | 2 |
| False reports by the rules written before the draw | 0 |

## What Changes

- Add `skills/race-hunter/SKILL.md`, word for word the version used in all five runs.
- Add `skills/race-hunter/README.md`: how to install and use it, what it costs in time, the safety rules, and its known limits.
- Add "Tried on real projects" to the main README, with the numbers above and links to four earlier public reports.

## What we say openly

- No maintainer has confirmed any of the 13 findings yet. They are local results and say nothing about how often this happens in use.
- One of the two accepted limits was missed by the run and caught only by the second session. The skill does not tell the AI to
  search the docs and changelog for accepted limits. This is listed as a known limit instead of being changed, because a changed
  skill must be tested on new projects first.
- The rule for checking one project was changed after its first result was known. Without that project it is 4 of 4.
- Claude sessions wrote and ran the tests, and other Claude sessions repeated them.
- The skill runs code from other projects in containers. This lowers the risk but does not remove it.

## Not published yet

The names of the five projects, the reports, the tests and the full record of the experiment. Several findings concern money or
access. They follow in a later pull request, after the maintainers agree or a fix is released.

## Rejected

- **Improve the skill first.** It would delay the release until it is tested on new projects.
- **Wait for a maintainer to confirm a finding.** The skill is useful before that, and the README says that nothing is confirmed.
- **Publish the project names now.** With 5 of 5, a name alone says that the project has an undisclosed problem.

## Capabilities

### New Capabilities

None. The library does not change.

### Modified Capabilities

None. Documentation and a skill file only.

## Impact

No library code, API or dependency changes, and no new release on Maven Central.
