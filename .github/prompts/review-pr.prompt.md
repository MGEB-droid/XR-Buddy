---
description: 'Perform a code review for a GitHub PR, posting the findings as review comments.'
argument-hint: 'PR URL (e.g. https://github.com/Nargarnd/XR-Buddy/pull/59)'
agent: 'agent'
tools: [vscode, execute, read, agent, browser, edit, search, web, 'context7/*', 'github/*', todo]
---

# Review PR on GitHub

You are performing a code review for a GitHub PR. Follow these guidelines for quality, maintainability, and reliability. The PR URL is the argument given with this command; if none was given, ask the user for it.

## GitHub Access

Use the GitHub MCP tools if they are available, otherwise the `gh` CLI. If neither the GitHub MCP nor an authenticated `gh` is available, notify the user immediately and ask them if you should proceed with a local-only review.

## Context Gathering

- **Fetch existing PR comments, review comments, and all replies** before starting. This avoids repeating suggestions, reopening resolved conversations, or restating what's been said.
- Only add comments to open discussions if you have new technical context, a concrete alternative, or can answer a specific question.
- **Full code context**: If the diff alone gives insufficient context (e.g., truncated diffs, missing file contents), fall back to `git` to fetch the entire branch locally (`git fetch origin <branch> && git checkout <branch>`) so you can read the full source files and run tools against them.
- If GitHub access is unavailable entirely, rely on the local codebase and `git` tools (diff, log) to perform the review. If everything fails, notify the user immediately that you cannot perform the review due to lack of access to the complete code changes.

## Review Guidelines

Read the `code-review` skill in its entirety to understand the review guidelines and follow them.

### Additional rules on how to provide feedback

- **Feedback only** — do NOT approve or reject PRs. Only post review comments.
- **AI Identification**: ALWAYS prefix review comments with your model name (e.g., `[Claude Opus 4.6]`) so readers know which AI provided the feedback. This prefix goes before the severity level (e.g., `[Claude Opus 4.6] [BLOCKING]`).
- Always use GitHub's inline review comments on the specific file and line(s) rather than bare comments, unless the comment is a general comment about the PR or a reply to an existing discussion.
- Use `suggestion` code blocks for concrete fixes:
  ````
  ```suggestion
  corrected_code_here()
  ```
  ````
