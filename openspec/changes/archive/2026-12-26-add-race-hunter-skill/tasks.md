# Tasks

## 1. Skill

- [x] 1.1 Add `skills/race-hunter/SKILL.md`; its SHA-256 matches the tested version (`4d429bd9f54d6fb33525032e2d4669b48a233d8012aed43e08587a26c5735e09`, before line ending changes)
- [x] 1.2 Add `skills/race-hunter/README.md` with installation, use, safety and known limits
- [x] 1.3 Confirm in a new Claude Code session that the installed skill is found; checked by Mostafa on Windows with a project folder

## 2. Main README

- [x] 2.1 Add "Tried on real projects"; every number matches the local record of the experiment
- [x] 2.2 Confirm that no file names one of the five projects

## 3. Check

- [x] 3.1 `mvn verify` passes on Windows: 52 tests passed, 1 opt-in demo skipped
- [x] 3.2 Independent review of the wording and the limits by a new Claude session; its six corrections were made. GPT-6.3 Astra then reviewed the public text only; four of its five edits were made as written, and the slogan stays once in the main README
- [x] 3.3 Pull request 6 merged by Mostafa; this change was archived afterwards, not in the same pull request
