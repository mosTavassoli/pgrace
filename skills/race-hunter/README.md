# race-hunter

A skill for AI coding agents. The AI looks for Java or Kotlin code that checks data in PostgreSQL before updating it. It uses pgrace to try to
reproduce a race on a disposable database. You get a local report with the evidence and commands to repeat the test. A test that finds no
race does not rule one out.

## Use it

You need Docker, Git and an AI agent that can run commands. The project must be Java or Kotlin and use PostgreSQL.

With [Claude Code](https://code.claude.com/docs/en/skills), copy the folder into your personal skills:

```sh
git clone https://github.com/mosTavassoli/pgrace.git
mkdir -p ~/.claude/skills
cp -r pgrace/skills/race-hunter ~/.claude/skills/
```

On Windows, in PowerShell:

```powershell
git clone https://github.com/mosTavassoli/pgrace.git
New-Item -ItemType Directory -Force "$HOME\.claude\skills" | Out-Null
Copy-Item -Recurse pgrace\skills\race-hunter "$HOME\.claude\skills\"
```

Read [Safety](#safety) first. Use a disposable copy of your project with no credentials or production data. Then open that copy in Claude Code
and type:

```text
/race-hunter Check this project. Write the report and all test files to ../race-hunter-report.
```

With another agent, ask it to read `SKILL.md` and follow it.

## What to expect

- At most three suspicions per run, each with a clear verdict: `PROVEN`, `LIKELY`, `NOT REACHABLE`, `NOT A RACE`, `NOT SEEN`, `PROTECTED` or
  `COULD NOT RUN`.
- Five runs on open-source projects took between 36 minutes and almost 3 hours each. The skill tells the AI to stop after 4 hours.
- It tells the AI never to post anything. You decide what to do with the report.

## Before you report a finding

- **Let a second, new session repeat the test** and write its own verdict before it reads the report. In our trial this caught a
  problem that the first session had missed.
- **Search the project's docs, changelog and pull requests for limits it already accepts.** The skill does not ask for this clearly
  enough. In our trial, one of 15 findings was an accepted limit that the first session had not noticed.
- If it touches money, access or personal data, follow the project's security policy and report it in private.
- The trials start the operations together on purpose. They do not show how often a bug happens in real use.

## Safety

The skill builds and runs the project's code. It tells the AI to do that only in containers, without your credentials, and to run the tests
without internet access. These are instructions to an AI, not a sandbox. The download and build step has internet access, and a
container is not a full virtual machine. Do not use it on code that you do not trust at all.

Only test local copies, never a running system that belongs to somebody else.

## How it was tested

The results are in the [results page](../../docs/results.md#tried-on-real-projects). `SKILL.md` is unchanged since those runs. All of them used Claude
Opus 5.6, which was asked to follow the file. The prompt also set the folders and repeated the time limit and the ban on posting. Other models have not been tried.
