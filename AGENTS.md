# Relay project instructions

Phases 1–9 are completed and verified. Phase 9 fault verification and bounded performance work is complete. Phase 10 requires a new user request. Read the current project state before continuing with a new user request. The user also said not to worry about the interview walkthrough. Prioritize the functioning project and meaningful verification over presentation scripts or rehearsal.

Read outputs/relay-plan/README.md, outputs/relay-plan/architecture.md, outputs/relay-plan/implementation-roadmap.md, and outputs/relay-plan/project-state.md before continuing. Record actual progress, validation evidence, decisions, and remaining tasks in those documents as work proceeds. Planning recommendations are not implemented features.

The user authorized commits and pull requests after every completed phase, starting with phase 9, in https://github.com/AryanParte/Relay-Event-Processing. Create a codex/ phase branch, commit verified work, push it and open a pull request against main. This standing instruction supersedes earlier Git/publication restrictions. Do not merge PRs, deploy publicly, modify unrelated repositories or infer authorization for later implementation phases. Keep credentials, work/, caches and generated build files local.

Relay and the separate Nexus project must remain independent. Prioritize correct, inspectable delivery and recovery behavior over additional infrastructure or presentation work.

Keep application source and build files at the project root. Use work/ for scratch material, downloaded local toolchains, caches, and logs; use outputs/ for user-facing reports and planning documents. The actual user approval, not the existence of a plan, authorizes implementation.
