# Repository settings

How `main` is protected and why. The rules live in the repository and are applied with
`tools/github/apply-repo-settings.sh` (run it again after changing them). Rulesets need a public
repository or GitHub Pro; the script stops without changing anything when they aren't available.

## Who can do what

- **The maintainer (repository admin)** bypasses every rule: direct pushes to `main`, merging
  without a review (also their own and their agents' PRs, which they can't approve themselves),
  release tags.
- **Everyone else** works through pull requests to `main`, which merge only when:
  - the maintainer approved it (CODEOWNERS makes them the owner of every file, and the ruleset
    requires a code owner's approval);
  - the CI check **Build and unit tests** passed, on a branch that is up to date with `main`;
  - every review thread is resolved.

## Rules and reasons

| Rule | Where | Why |
|---|---|---|
| Pull request with a code owner's approval | ruleset `main` | Only the maintainer can test changes on the reference hardware, so nothing lands without them. |
| Approval of the latest push; new pushes dismiss approvals | ruleset `main` | An approval covers what was reviewed, not code pushed after it. |
| Required check "Build and unit tests", branch up to date | ruleset `main`, `.github/workflows/ci.yml` | The tests must pass on what actually lands, not on a stale base. |
| Review threads resolved | ruleset `main` | Review comments are answered before merging, not lost. |
| No force-push, no deletion of `main` | ruleset `main` | History others built on can't be rewritten or lost by accident. |
| Squash merge only, linear history | ruleset `main`, repo settings | One commit per PR on `main`, titled after the PR, easy to read and to revert. |
| Branches deleted after merge, "Update branch" button | repo settings | No stale branches; contributors can bring a PR up to date in one click. |
| Only the maintainer creates, moves or deletes `v*` tags | ruleset `release tags` | A release can't be re-pointed at other code. |
| Secret scanning with push protection | repo settings | A pushed key or token is blocked before it becomes public. |
| Dependabot alerts | repo settings | Known vulnerabilities in dependencies are reported. |
| Actions from a first-time contributor's PR wait for approval | Actions settings | A stranger's PR can't run arbitrary code on the repository's runners unreviewed. |
| Read-only `GITHUB_TOKEN`, can't approve PRs | Actions settings | A workflow can't push or approve its own changes. |

## CI

`.github/workflows/ci.yml` builds the debug app and runs the unit tests on every PR to `main` and
every push to `main`. It builds without VITURE's SDK and without Git LFS (the depth models aren't
needed to compile or test, and LFS downloads count against the repository's quota). Renaming its
job means changing the required check in `.github/rulesets/main.json` too.
