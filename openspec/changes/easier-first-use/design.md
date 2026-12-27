# Design

## Goals / Non-Goals

**Goals:** a new user finds the cause of a setup mistake from pgrace's own output, and Java 17 projects can use pgrace.

**Non-Goals:** new options, or changing the verdict of any run.

## Decisions

### Detect the Spring transaction instead of guessing
`run()` asks Spring's `TransactionSynchronizationManager.isActualTransactionActive()` once, on the calling thread, after the configuration is
validated and before the pool check. It uses reflection with the caller's context class loader. If Spring is missing or the call fails in any
way, there is no hint and no error. pgrace gets no Spring dependency.

An open transaction can belong to something else, so the hint says "if". It is not a new failure: with committed data and a large enough
pool, such a test can work today, and a patch release should not break it.

### Hints only when something can be seen

| Situation | Hint |
|---|---|
| Spring transaction open, and the pool check failed, a trial timed out, or an operation had an error | `A Spring transaction is open on the test thread. If it comes from @Transactional on the test, remove it: it can hold connections and locks, and the workers cannot see its uncommitted data.` |
| Pool check got at least one connection but fewer than the workers, because borrowing timed out | `The pool may be too small. Use a larger one (Spring Boot: spring.datasource.hikari.maximum-pool-size) or fewer workers.` |
| First failing trial's first operation error is an exception without an `SQLException` in its causes | `If this is an expected business refusal, declare it with rejectsWith(...). If a framework wrapped it, unwrap only that refusal first.` |
| First failing trial is `VIOLATED`, is not trial 1, and no `reset` is set | `No reset is set. If the trials share data, restore it with reset(...).` |

"Borrowing timed out" means pgrace's own time limit or an `SQLTransientConnectionException`, which Hikari throws. Shared sessions, interruptions
and failed queries have other causes and get no pool hint.

"First operation error" is the one shown in the report. If other workers failed differently, the hint does not speak about them.

Hints come after the original text, one per line, in the order of the table. A partial report has its own hints, like any report. The abort
message adds its hint only if the partial report does not have it yet. The rejection hint does not print a class name, because that would be wrong for some nested or anonymous classes, and a
general wrapper should not be declared at all.

### No warning for a pass without a pool check
The first plan logged a warning. Cut: Gradle usually hides it for passing tests, it repeats for every assertion, and the report already says
that the pool was not checked. The README test to copy uses `checkPoolCapacity()`.

### Java 17
The library is compiled with `--release 17`, set in its own POM, because it does not inherit from the root. Daemon threads, the reverse order
when returning connections, and bounded joins stay as they are. The library's tests also use Java 21 calls and are changed too, so that CI can
build and test the module on a real Java 17. The examples stay on Java 21.

## Risks / Trade-offs

- [A hint points to the wrong cause] -> It never replaces the original message, and it says "if" or "may".
- [Spring renames the class, or a custom class loader hides it] -> The hint disappears. A test in the Spring example notices a rename.

## What reviews found

GPT-6.3 Astra reviewed the plan on December 27, before any code. Verdict: "start after fixes".

- The library's tests needed changes for Java 17 too, and its POM sets its own Java version. Added.
- An open Spring transaction does not prove that the test caused the problem. The wording is now conditional, and pool advice stays.
- Too few connections can have other reasons than a small pool. The condition is now narrower.
- A printed class name could be invalid or recommend a general wrapper. Now generic.
- The warning was cut.

Not taken over: limiting the Spring hint to pool failures and timeouts. In the first-use test, data saved inside the test's transaction led to
`NoSuchElementException: No value present` in the workers, so operation errors need the hint as well. Also not taken over: adding the pool check to
the shortest README test, because the test to copy already has it.

Astra then reviewed the code: "merge after fixes".

- A partial report showed the rejection hint although the plan said it had none. The plan was the odd one: a partial report is now treated like any
  other report.
- The pool hint also appeared when a query on a borrowed connection hung or failed. It now needs a failed or hanging borrow.

Not taken over: a rejection hint based on errors of other workers. The report shows only the first error, so the hint would seem to be about the
wrong one. Also not taken over: guarding against a class loader that throws `AssertionError`.
