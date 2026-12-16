# Project skill library

The engineering skill library lives in [`skills/`](skills/) and is the single canonical copy of every skill. Agents that scan the standard `.agents/skills/<name>/SKILL.md` location will find them there; there is no second copy to keep in sync.

Start with [`skills/README.md`](skills/README.md), classify the task, and read the complete `SKILL.md` for each selected skill before planning or editing. Keep the manual selection workflow in `AGENTS.md` and `skills/README.md` as the portable fallback for agents that do not auto-discover this location.
