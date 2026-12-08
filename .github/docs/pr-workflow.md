# PR Workflow

Branch, commit and PR conventions for XR Buddy (`Nargarnd/XR-Buddy` on GitHub).

## ID

- Each task is identified by the number of its GitHub issue.
- A task with no issue uses the id `000`. Small changes only (a typo, a doc fix); anything users hit or
  that needs tracking gets an issue first (the `create-gh-issue` prompt).

## Branches

- One branch per task, from `main`. Never commit to `main`.
- Name: `<issue number>/<area>-<topic>`, without `#` (e.g. `45/sbs-recent-videos`, `000/docs-typo`).
  A `#` starts a comment in bash.
- One working directory per agent (own clone or `git worktree`).
- Stage only your own files: `git add <paths>`, never `git add -A`.

## Commits

- `Area: what changed` (e.g. `SBS screen: compact player`), one line, a body for the why.
- No issue number in commit messages: only in the PR title.
- Mark AI help with a `Co-Authored-By:` trailer.

## Pull Requests

- Open and update them with the `create-pr` skill. Open a draft early; mark it ready when the build
  and unit tests pass.
- **Title**: `[#<issue number>] Area: what changed` (e.g. `[#45] SBS: open recent videos`); for `000`,
  only `Area: what changed`. Merges are squash only, so the title becomes the commit title on `main`.
- **Description**: proportional to the change. Small fix = short description. Large refactor = longer
  explanation. It always says:
  - what changed and why;
  - **what was tested on which hardware** (phone, glasses), and what was not tested;
  - ms before and after when a performance-sensitive path changed;
  - `Fixes #<n>`, so the merge closes the issue.
- Update any doc whose content changed. Work found along the way that is out of scope becomes a new
  issue, not a TODO in the code.
- CI runs "Build and unit tests"; a PR can't merge until it passes on a branch up to date with `main`.
- Recommended: review the diff with a fresh-context agent (the `code-review` skill) before asking for
  review.
- The maintainer reviews and merges. Never push to `main`, never force-push shared branches. The rules
  and why: [docs/REPOSITORY-SETTINGS.md](../../docs/REPOSITORY-SETTINGS.md).
