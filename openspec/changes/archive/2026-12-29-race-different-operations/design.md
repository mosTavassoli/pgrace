# Design

## Goals / Non-Goals

**Goals:** race two or more different operations without extra user code.

**Non-Goals:** finding more races than before. The workers still only start together.

## Decisions

### An overload of `race`, not a new method name
`race(() -> pay(1), () -> cancel(1))` reads like the existing call. Existing `race(n, op)` calls still select the original method. Two required
parameters make a race with one operation impossible to write.

### One worker for each operation
There is no count per operation. To run one twice, pass it twice. The worker count, the pool check and the limits for expected outcomes use the
number of operations.

### The last `race` call wins
Like the other settings, a second call replaces the first one, in both forms.

## Risks / Trade-offs

- [Users expect pgrace to find every race between different operations] -> The guide already explains what pgrace can miss. The 0.3.0 guide
  must repeat it next to this method.
- [The report does not say which operation succeeded] -> An invariant can check it, for example the final status of an order.
- [A second `race` method can make the method reference `builder::race` ambiguous] -> Accepted. Code that passes the builder method itself to an
  overloaded method should be very rare, and compiled code keeps working.

## What the review found

GPT-6.3 Astra reviewed the code and this record on December 29: "merge after fixes".

- The test for several trials ran three separate runs, so it would have missed an operation that disappears after the first trial. It is now one
  run with three trials.
- "The compiler can always tell them apart" was too strong. Corrected, and the method reference is listed above.
- Also added: a `null` array, the pool check with different operations, and the number of trials.
