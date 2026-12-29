# Design

## Goals / Non-Goals

**Goals:** race two or more different operations without extra user code.

**Non-Goals:** finding more races than before. The workers still only start together.

## Decisions

### An overload of `race`, not a new method name
`race(() -> pay(1), () -> cancel(1))` reads like the existing call. The first parameter is a number in one and a lambda in the other, so the
compiler can always tell them apart. Two required parameters make a race with one operation impossible to write.

### One worker for each operation
There is no count per operation. To run one twice, pass it twice. The worker count, the pool check and the limits for expected outcomes use the
number of operations.

### The last `race` call wins
Like the other settings, a second call replaces the first one, in both forms.

## Risks / Trade-offs

- [Users expect pgrace to find every race between different operations] -> The guide already explains what pgrace can miss. The 0.3.0 guide
  must repeat it next to this method.
- [The report does not say which operation succeeded] -> An invariant can check it, for example the final status of an order.
