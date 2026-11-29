# Agent skill discovery bridge

The entries under `.agents/skills/` are relative symbolic links to the canonical project skills under [`../skills/`](../skills/). This standard discovery location makes the skills visible to agents that scan `.agents/skills/<name>/SKILL.md`, while keeping one authoritative copy of every skill.

Do not edit through this directory as if it were a second library. Update the canonical files under `skills/`, keep the link names synchronized with their `name` frontmatter, and retain the manual selection workflow in `AGENTS.md` and `skills/README.md` for agents that do not support automatic discovery.
