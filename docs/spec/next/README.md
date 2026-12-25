# Spec: after chat rendering

What to build from the decisions on [map #64](https://github.com/fiechtor/agent-lab-android/issues/64). Words as in [`CONTEXT.md`](../../../CONTEXT.md). Chat rendering, the first part of that map, has its own build issue (#93).

## Build order

| Step | Spec | Waits for |
|---|---|---|
| 1 | [Private content](01-private-content.md) | #93 |
| 2 | [Private sending](02-private-sending.md) | step 1 |
| 3 | [Default prompts and the prompt design skill](03-prompts.md) | step 1 (the base prompt names private content) |
| 4 | [Intent routing](04-intent-routing.md) | #93, #91 |

The [rules for every slice](../README.md#rules-for-every-slice) still hold, except that device checks go on the emulator (see `AGENTS.md`).

Each spec ends with what is not decided. A slice that meets one asks the owner.
