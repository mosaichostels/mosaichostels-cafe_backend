# .ai/ project state

Shared Claude/Codex state for this repository.

- `tasks/<ID>/`: live task state, written by the task-continuity skill (`task.py`).
- `policy.json`: this project's data-sharing rule and allowed providers. Guidance only: nothing enforces it since agent-cli was retired (2026-12-07).
- `capabilities.json` (optional): recorded project commands (build, test, verify) as argv lists.

Committed: `policy.json`, `capabilities.json`, and `tasks/` only if the owner chose to commit `.ai/`.

Never committed: secrets, session transcripts, logs, and (via `.gitignore`) `tasks/*/attempts/`, `tasks/*/.lock` and `*.tmp`. Logs live in `~/.local/state/agent-runs`.
