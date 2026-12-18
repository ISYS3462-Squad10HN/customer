# Project agent skills

For browser work, [Modern Web Guidance and Taste](../docs/M2-Agent-Workflow.md#browser-and-design-review) have explicit triggers and manual fallbacks. The review evidence travels with the PR. A personal installation does not travel with the repository, and its local output stays untracked.

The reviewed, vendored [ICM Architect skill](skills/icm-architect/SKILL.md) is available for routing work and maintaining component context. Its [license](skills/icm-architect/LICENSE) travels with it. Start with [the repository entry](../AGENTS.md) and [agent workflow](../docs/M2-Agent-Workflow.md); a normal build does not require an agent or plugin.

Third-party plugins, including Ponytail and Taste Skill, are not provisioned or enabled from tracked settings. If a teammate wants one, review its upstream source, hooks, requested permissions and exact revision first. Use the team's approved installation method in private settings only. If the revision cannot be pinned and verified, leave it disabled. Do not enable a session-start hook or wider permissions for the whole repository as a shortcut. A local install is never a CI or review requirement.
