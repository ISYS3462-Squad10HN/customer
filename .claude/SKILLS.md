# Project agent skills

Every teammate gets these skills in Claude Code for this repository.

| Skill | What it is for | How it reaches you |
|---|---|---|
| `icm-architect` | Design a process or repository into an ICM workspace, or audit one | Committed in [skills/icm-architect](skills/icm-architect/SKILL.md) |
| `ponytail`, `ponytail-audit`, `ponytail-debt`, `ponytail-gain`, `ponytail-help`, `ponytail-review` | Keep code minimal and correct; audit for over-engineering | Plugin from [dietrichgebert/ponytail](https://github.com/dietrichgebert/ponytail) |
| `design-taste-frontend` | Visual design direction and critique for frontend work | Plugin from [leonxlnx/taste-skill](https://github.com/leonxlnx/taste-skill) |

## First use

1. Open the repository in Claude Code and trust the folder when asked.
2. Accept the prompt to install the `ponytail` and `taste-skill` plugins. [settings.json](settings.json) declares them, so everyone installs the same ones.
3. Type `/` to see the skills. Plugin skills appear with their plugin name, for example `/ponytail:ponytail-audit`.

If you skipped the prompt, run `/plugin` and install them from the `ponytail` and `taste-skill` marketplaces.

## Notes

- The ponytail plugin also adds a session-start hook that turns its mode on. Say "stop ponytail" to switch it off for a session.
- Personal settings belong in `settings.local.json`, which git ignores.
- All three skills are MIT-licensed. `icm-architect` keeps its upstream [LICENSE](skills/icm-architect/LICENSE).
