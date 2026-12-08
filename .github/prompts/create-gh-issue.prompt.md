---
description: 'Create a GitHub issue that fills one of the repository issue templates, with the right title and labels.'
argument-hint: 'What the issue is about (e.g. "HUD: text on filled buttons comes out garbled after switching to Wide")'
agent: 'agent'
tools: [vscode, execute, read, agent, edit, search, web, 'github/*', todo]
---

# Create a GitHub Issue

You are creating an issue in the XR Buddy repository. Every issue must fill one of the templates in `.github/ISSUE_TEMPLATE/`; an issue that doesn't is not created. The description of the issue is the argument given with this command; if none was given, ask the user for it.

## Context Gathering

- **Read the templates first, every time.** Read every `.yml` file in `.github/ISSUE_TEMPLATE/` (except `config.yml`). They are the only source of truth for the section names, which sections are required, the allowed dropdown options and the default labels. Never write the sections from memory.
- **Look for duplicates** before writing anything: search open and closed issues for the same problem (`gh issue list --state all --search "<keywords>"`). If one exists, tell the user and offer to comment on it instead of opening a new issue.
- Gather what the issue builds on: related issues, PRs, docs under `docs/`, and the files or diag checks involved. Read the code when the issue is about it, so the issue states what is observed and what is guessed.

## Choosing the Template

Pick the template that fits from its `name` and `description`:

| Template | Use it for |
|---|---|
| Bug report (`bug.yml`) | Something in the app doesn't work as it should |
| Feature request (`feature.yml`) | Something the app should do, or do better |
| Task (`task.yml`) | Planned work that is neither: research, a test on hardware, housekeeping |
| Device report (`device-report.yml`) | Results of trying the app on hardware other than the reference devices |

Blank issues are disabled (`config.yml`: `blank_issues_enabled: false`). If nothing fits, use Task. If the choice is unclear, ask the user.

## Writing the Issue

### Body

Issue forms only apply in the web UI. `gh issue create` and the API skip them, so build the body by hand exactly as a form would:

- One `### <label>` heading per field of the chosen template, **in the template's order**, using the field's `label` **verbatim** (same words, same capitals, same apostrophe). Skip `type: markdown` blocks; they are instructions, not fields.
- **Required fields** (`validations.required: true`) must each have real text under their heading. Use the field's `description` as a guide to what goes there and its `placeholder` as an example of the form, never as the content.
- **Dropdown fields**: the text is exactly one of the field's `options`, copied verbatim.
- **Fields with `render: text`**: put the text in a fenced code block.
- **Optional fields**: include them when there is something to say; otherwise leave the heading out.
- No other headings at `##` or `###` level in the body, because the check would read them as sections. Use bold text or lists for structure inside a section.
- If you don't know what goes in a required field (the phone, the glasses firmware, the app version, how often it happens…), **ask the user**. Never invent it and never write "unknown" or "N/A" to get past the check. For something found by reading code, say so in the field (e.g. Phone: "Not seen on a phone; found by reading the code").

### Title

`Area: what is wrong or wanted`, specific enough to tell it apart from the other issues (e.g. `HUD: text on filled buttons comes out garbled`). The area is the part of the app or repository, as in the commit titles.

### Labels

- The template's own `labels` (e.g. `bug`, `enhancement`, `device-report`). `gh` doesn't add them for you.
- One priority label: `P1` (what users hit or what blocks a release), `P2` (quality, follow-ups) or `P3` (housekeeping). Propose one and say why.
- `needs-hardware`, `research` and `manual-testing` when their descriptions apply (`gh label list`).
- Only existing labels. Never create a new label, and never add `needs-details` yourself.

### Content Rules

- English only.
- Use ASD-STE100 writing style.
- Say what was observed and what is guessed, and link the issues, PRs and docs it builds on.
