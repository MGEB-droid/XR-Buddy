---
name: create-pr
description: "Open or update the GitHub pull request of the current branch with the gh CLI: title, description and, when the change is structural, a drawn SVG diagram. Use whenever the user asks to open, create, raise or draft a PR, to put a branch up for review, or to write or rewrite a PR title or description, even if they don't mention gh."
---

# Create PR

The reader is a reviewer who hasn't seen this work. From the title and the description they should know what changes and why before they open the diff.

## 1. Read the branch

Resolve the PR's base first: use `gh pr view --json baseRefName` for an existing PR, or determine the base that `gh pr create` will use, honoring any explicit `--base`. Read everything the branch adds to that base (`git log <base>..HEAD`, `git diff <base>...HEAD`): the description covers the whole branch, not its last commit. If the branch already has a PR, update it in step 5 instead of creating one.

## 2. Write the title and the description

**Title:** `[#<GH issue number>] Area: what changed`, with the issue number taken from the branch name (`45/sbs-recent-videos` → `[#45] SBS: open recent videos`), or `Area: what changed` alone when the number is `000` (see `.github/docs/pr-workflow.md`). The title becomes the commit title on `main`.

**Description:** as long as the change needs and no longer.

- Open with a paragraph, under no heading, that says what the change does and why. For a small fix, that paragraph and how it was checked are the whole description.
- Add a section only for what this PR has: measurements, what whoever merges or deploys must do, what is left before merging.
- Describe behaviour, not files.
- Say how it was checked: what was run, on which phone and glasses, and what it showed, and as plainly what was not run. Never state a check that didn't happen.
- Give ms before and after when a performance-sensitive path changed, and end with `Fixes #<n>` when the branch has an issue.
- Use ASD-STE100 writing style.

## 3. Draw a diagram if the change is structural

Draw one only when the PR changes how parts connect: architecture, networking, data flow, state transitions. Its job is to let the reviewer understand the change faster than the text would, so design each one for what it has to show. Diagrams don't need to look alike.

- Write it as an SVG with every element placed by hand, not in Mermaid, which decides the layout itself. Save it in a temporary directory, outside the repo.
- Show only the change and what is needed to follow it, and make the changed parts stand out. In a before and after, keep everything else in the same place.
- GitHub shows it as an image, so give it its own background, and colours that read on both the light and the dark theme.
- Render it with a headless browser and look at the image before showing it. Text running out of its box and overlapping labels are the usual faults.

## 4. Create or update

- Attach each diagram with `--attach <diagram>.svg`, which `gh pr create` and `gh pr edit` both take. gh uploads the file and puts its URL in the description in place of the file name, provided the description is passed with `--body-file` from the diagrams' directory.
- Afterwards, check with `gh pr view --json body` that no file name is left where a URL should be; if one is, attach that file again with `gh pr edit`.
- This needs gh 2.103 or later. On an older one, ask the user whether to upgrade gh or to open the PR without the diagram.

Finish by giving the user the PR's URL.
