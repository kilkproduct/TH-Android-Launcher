# Skill source and applicability review

Review date: 2026-11-29. Research used read-only shallow clones; no source-repository installer, hook, or script was executed. The five requested repositories were inspected at the commits below before import decisions were made.

| Repository | Inspected commit | License finding | Relevant strengths |
|---|---|---|---|
| [`addyosmani/agent-skills`](https://github.com/addyosmani/agent-skills) | `e997ac5b9a74eab332d5e9793bb38a38c8cfdd74` | Repository MIT license | Broad engineering workflows: frontend UI, accessibility, API/interface design, review, debugging, TDD, security, performance, simplification |
| [`obra/superpowers`](https://github.com/obra/superpowers) | `22f0b463e7a5e579904dd6211a520321035526f7` | Repository MIT license | Strong, focused systematic debugging, TDD, and evidence-before-completion workflows |
| [`JPeetz/agent-skills`](https://github.com/JPeetz/agent-skills) | `26db0773f65ad616095ab36013211cbaf1068051` | No single root license found; selected `repo-recon` and `anti-over-engineering` each include their own MIT license | Exact repo reconnaissance and scope-control skills; many other skills duplicate Addy or target unrelated stacks/services |
| [`anthropics/skills`](https://github.com/anthropics/skills) | `e4bb5d960d87126ff3b3a8af1a104b7db67560ba` | Per-skill licensing; selected `frontend-design` contains Apache-2.0 license | Deliberate visual direction and self-critique; most other skills target documents, Claude API, MCP, or web artifacts |
| [`CODE-SAURABH/OpenSkills`](https://github.com/CODE-SAURABH/OpenSkills) | `71d3c6d75f504b3693a93e3dada42207b1a6d221` | Repository MIT license | Broad role-based API, backend, database, QA, review, security, and performance skills, mostly web/service-oriented |

## Project fit used for decisions

This is one native Android application, not a web/full-stack system. The launcher is Kotlin/JVM 17 with Jetpack Compose and Material 3. Native work is C++17 through CMake/NDK with JNI and a pinned TH07 C++/SDL3 gitlink; TH06 currently has bounded PBG3 import/validation infrastructure. Builds use Gradle/AGP, host native tests use CMake/CTest, JVM tests use JUnit 4, Android lint/build run in GitHub Actions, and package checks use a reviewed Bash script. There is no web frontend, backend service, database, external API, authentication/authorization layer, browser test suite, container/orchestrator, or deployment runtime. Original game data is user-owned and must not be bundled or downloaded.

## Candidate decisions

`INCLUDE` means retained essentially as sourced. `ADAPT` means core workflow retained but project/platform-specific portions changed. `SKIP` means not copied. `REVIEW` identifies a future capability that should be reassessed only if the architecture changes.

| Desired capability / closest source candidates | Decision | Reason |
|---|---|---|
| Anthropic `frontend-design`; Addy `frontend-ui-engineering`; OpenSkills `frontend-design`; JPeetz `frontend-ui-engineering`/`design-to-code` | **ADAPT** Anthropic + Addy | The native launcher needs design/component/responsive/performance discipline. Anthropic supplies a compact design process and Addy supplies production UI principles. Web/CSS/React advice was replaced with Compose and the existing project design system. OpenSkills/JPeetz variants were redundant and more web-oriented. |
| Addy `accessibility-engineering`; JPeetz `accessibility-compliance-audit`; browser audit skills | **ADAPT** Addy | Audit discipline and manual-plus-automated evidence are useful. axe, pa11y, DOM, and browser tooling do not apply. Imported guidance is Android/Compose/TalkBack specific; no untrusted audit script was copied. |
| Superpowers `systematic-debugging`; Addy/JPeetz `debugging-and-error-recovery`; OpenSkills `debugger` | **ADAPT** Superpowers | Best focused root-cause workflow with useful references. Namespaces and platform assumptions were localized; alternatives duplicate it and add stack-generic breadth. |
| Superpowers `test-driven-development`; Addy/JPeetz TDD; OpenSkills `test-writer`/`qa-engineer` | **ADAPT** Superpowers | Strong red-green-refactor discipline and test-quality reference. Project evidence tiers and copyrighted-fixture constraints were added. Addy/JPeetz TDD duplicates it; OpenSkills QA is browser/live-app oriented and presumes atomic commits. |
| Superpowers `verification-before-completion` | **ADAPT** | Exact required capability with no close equivalent as focused. Added project verification tiers and explicit Arena-compatible loading. |
| Addy `code-review-and-quality`; JPeetz review skills; OpenSkills `code-reviewer` | **ADAPT** Addy | Multi-axis, severity-ordered review is directly useful. Condensed and specialized for Android/JNI/C++, gitlinks, legal/data boundaries, and evidence claims. Alternatives duplicate this workflow. |
| Addy `security-and-hardening`; JPeetz security suite; OpenSkills `security-engineer` | **ADAPT** Addy | Threat-model-first security and supply-chain review apply, but the current risk center is files/parsers/native/import/signing, not OWASP web auth. JPeetz scanner skills can depend on scripts/services and duplicate the selected workflow; OpenSkills is predominantly web/JWT/RBAC. |
| Addy `api-and-interface-design`; JPeetz `api-and-interface-design`/`api-design-first`; OpenSkills `api-design` | **ADAPT** Addy | Existing APIs are Kotlin/JNI/native/engine/file-format contracts. The skill explicitly records that HTTP/backend/database/auth do not exist. Full REST/GraphQL/gRPC workflows would be needless now. |
| JPeetz `repo-recon`; Addy `context-engineering`/`source-driven-development` | **ADAPT** JPeetz | Exact lightweight reconnaissance capability and per-skill MIT license. Mandatory committed recon output was relaxed; project gitlink, provenance, and execution safeguards were added. Addy alternatives overlap but are broader context/documentation workflows. |
| JPeetz `anti-over-engineering`; Addy `code-simplification`/`constraint-driven-development` | **ADAPT** JPeetz | Exact requested scope-control capability with a per-skill MIT license. Rigid line/file limits and agent-role content could conflict with required safety/accessibility work, so proportional completeness replaces them. Addy simplification is a useful refactor skill but broader than scope control. |
| Addy/OpenSkills performance optimization | **SKIP as standalone** | Performance guidance is embedded in frontend design, debugging, code review, and anti-over-engineering. Generic web Core Web Vitals and server/database advice would be mostly noise. Reassess if a measured performance initiative requires a dedicated skill. |
| JPeetz `safe-refactor`; Addy `code-simplification` | **SKIP** | Valuable but overlaps code review, TDD, verification, and anti-over-engineering for the current small library. Import only for a concrete large refactor. |
| Addy/JPeetz browser testing; Anthropic/OpenSkills `webapp-testing`; OpenSkills Playwright QA | **SKIP** | There is no web application or browser surface. Android emulator/device UI automation is a real gap; browser tooling cannot fill it. |
| OpenSkills/JPeetz database architecture/schema skills | **SKIP / REVIEW** | No database exists. Importing database design guidance now would be speculative. Reassess only if persistence moves beyond Android preferences/private files. |
| OpenSkills `backend-dev`, JPeetz Node/GraphQL/MCP/backend skills | **SKIP / REVIEW** | No backend/service/API deployment exists. `api-design` covers current in-process contracts. Reassess only for an approved backend feature. |
| Authentication/authorization-specialized skills | **SKIP / REVIEW** | Current app has no accounts or remote authorization boundary. `security-review` flags the gap and requires a new threat model if one is added. |
| Anthropic document, PDF, PPTX, XLSX, Claude API, MCP, web artifact skills | **SKIP** | Unrelated to repository engineering and several assume Claude-specific capabilities or external dependencies. |
| Superpowers subagent-driven, parallel-agent, worktree, branch-finishing, plugin bootstrap skills | **SKIP** | Arena session/branch rules govern these operations. Subagent/plugin/worktree assumptions are unnecessary or conflict with the fixed branch workflow. |
| JPeetz agent/marketing/business/compliance/video/data/finance skills; OpenSkills AI/product/marketing/office/release/SRE roles | **SKIP** | Unrelated, duplicative, or disproportionate to this native Android repository. Existing release docs/workflows are project-specific and should not be displaced by a generic release persona. |

## Compatibility adaptations

- Canonical skills remain under `skills/`; relative links under `.agents/skills/` make them visible to tools that scan the standard discovery location. `AGENTS.md` still requires explicit complete-file reads because discovery behavior varies by agent.
- No imported skill requires Claude Code plugins, hooks, slash commands, `Task`, `TodoWrite`, or Claude-only subagents.
- Superpowers namespace references were changed to local skill names; optional subagent work is performed by the main agent when unavailable.
- No executable source script was imported. Supporting files are Markdown references only.
- Commands in skills are examples constrained by repository discovery; agents must not guess or run uninspected third-party installers.
- Project-specific architecture, copyright/data handling, licensing, branch rules, and evidence boundaries take precedence over source advice.

## Known gaps

- There is no dedicated Android instrumentation/Compose UI automation skill because the surveyed closest candidates are browser/Playwright based. The accessibility and verification skills require emulator/device evidence without pretending browser tools apply.
- There is no database architecture implementation skill because the project has no database.
- There is no backend/auth implementation skill because the project has no backend or identity system.
- There is no standalone native/Compose performance skill; current skills require measurement and route performance work through domain workflows.
- `.agents/skills/` improves discovery but cannot guarantee that every Arena or third-party agent auto-loads or follows a skill. Root `AGENTS.md` therefore keeps explicit selection and complete-file reading as the portable fallback.
