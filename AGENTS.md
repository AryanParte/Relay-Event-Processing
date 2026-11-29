# Relay project instructions

Phases 1–10 are completed and locally verified. Phase 10 finishes current documentation, CI and the commit/PR handoff requested by the user. Read the project state and inspect the phase 10 PR/check status before future work; do not assume it has been merged or infer another implementation phase. The user deprioritized interview rehearsal. Prioritize the functioning project and meaningful verification.

Read outputs/relay-plan/README.md, outputs/relay-plan/architecture.md, outputs/relay-plan/implementation-roadmap.md, and outputs/relay-plan/project-state.md before continuing. Record actual progress, validation evidence, decisions, and remaining tasks in those documents as work proceeds. Planning recommendations are not implemented features.

The user authorized commits and pull requests after every completed phase, starting with phase 9, in https://github.com/AryanParte/Relay-Event-Processing. Create a codex/ phase branch, commit verified work, push it and open a pull request against main. This standing instruction supersedes earlier Git/publication restrictions. Do not merge PRs, deploy publicly, modify unrelated repositories or infer authorization for later implementation phases. Keep credentials, work/, caches and generated build files local.

Relay and the separate Nexus project must remain independent. Prioritize correct, inspectable delivery and recovery behavior over additional infrastructure or presentation work.

Keep application source and build files at the project root. Use work/ for scratch material, downloaded local toolchains, caches, and logs; use outputs/ for user-facing reports and planning documents. The actual user approval, not the existence of a plan, authorizes implementation.
