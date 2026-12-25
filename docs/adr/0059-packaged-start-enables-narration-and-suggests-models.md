# ADR 0059: The packaged start enables the narration runtime and suggests a model per text slot

- Status: Accepted (24 December 2026), implemented in P21.3-F.1; read, not run
- Amends: [ADR 0020](0020-selectable-narration-runtime.md) and
  [ADR 0021](0021-inference-backends-and-model-selection.md), which leave every slot unassigned until the owner acts

## Context

`./start.sh --login` signed the runtime in, but nothing else changed: the packaged engine kept its transport at the
`disabled` default and no text slot had a model. An owner who followed every documented step still got no narration, and
no message said why.

## Decision

1. **`compose.yaml` selects the `unix` transport.** Before sign-in the adapter reports that sign-in is required and
   retries by itself, so signing in later needs no engine restart. An empty setting also means `unix`, because the
   engine refuses a blank transport. `ENGINE_INFERENCE_CODEX_TRANSPORT=disabled` runs the engine without narration.
2. **`.env.example` suggests a model and an effort for each text slot**, and Compose passes the nine lines to the engine:
   `gpt-6-luna` at `low` for light, `gpt-6.1-sol` at `low` for standard and at `medium` for deliberate. The last two list
   `gpt-6-luna` at `low` as an approved alternative, the only pair that has completed a live turn in this project.
3. **The engine itself still has no default model.** Without the lines a slot stays unassigned. An assignment saved in
   Settings > Models wins over them.
4. **An existing `.env` is never rewritten.** (Since P20.2-E, `./start.sh --runtime` sets its own two lines there, and
   nothing else does.) The launcher prints the three assignments before the build, tells an older
   installation how to assign its slots, and warns about a half-assigned slot, which stops the engine.

## Alternatives

- Keep the transport disabled and document a manual setting: the current state, in which the sign-in has no effect.
- Default models inside the engine: a renamed model would then need a release, and hosted use would not be visible in the
  owner's own file.
- One pair for all three slots: simpler, but short replies and long planning would share one cost.

## Consequences

- After sign-in, narration sends public story text to the runtime vendor and counts against the owner's plan. Nothing is
  sent before the owner signs in. `.env.example` says so beside the lines.
- A test compares every suggested pair with the pinned runtime's own catalog, so an upgrade that drops a name fails there
  first. Whether an account may use a pair is only known at run time.
- There is still no failover to another backend or billing class.
- Not shown: the packaged stack was not started with this change, so no narrated turn stands behind it.
