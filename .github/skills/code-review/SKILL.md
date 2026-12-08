---
name: code-review
description: A guide for performing code reviews.
---

# Code Review

Standard procedure for performing code reviews. Follow these guidelines for quality, maintainability, and reliability.

## What to Review

- **Correctness**: Does the code do what it's supposed to?
- **Readability & Naming**: Descriptive names, clear intent. Suggest alternatives for unclear naming.
- **Style**: Must follow project standards. Flag anti-patterns.
- **Simplicity**: Prefer simple solutions. Flag dead code, over-engineering, and functions that should be split.
- **Performance**: Identify bottlenecks or inefficient algorithms.
- **Testing**: Logic changes need unit tests. Tests must be reliable and readable.
- **Security**: No hardcoded secrets, proper input validation, no PII in logs.
- **Error handling**: Catch specific exceptions (no `catch (e: Throwable)` or `runCatching` that hides a failure), useful logged error messages.
- **Logging**: Appropriate levels, sufficient context (entity IDs, state), meaningful messages on critical paths.
- **Documentation**: Update KDoc for complex functions, and any doc under `docs/` whose content changed.
- **TODOs**: Actionable TODOs should be created as issues in the GH repository using the appropriate template, not left in the code.

### Production context

This section contains relevant context regarding the production environment and usage of the codebase. It is important to take this into consideration when reviewing code, as it can affect the severity of issues and the need for optimizations.

- XR Buddy runs on Android 15+ phones (arm64) driving USB-C display glasses. The reference devices are a VITURE Beast and a POCO F8 Ultra (Android 16 and 17, HyperOS): a regression there is blocking.
- Hardware that can't do a feature greys it out with its reason (`SessionManager.unavailableReason`); a feature that is hidden or crashes on other hardware is blocking.
- Performance-sensitive paths (depth engine, `StereoView`, session start) run every frame or while the user waits: a slowdown there needs ms before and after in the PR.
- The project rules in `AGENTS.md` (hard rules, project rules) are standards to review against.

## How to Provide Feedback

### Severity Levels

Always prefix your comments with the appropriate severity level.

- 🛑 **[BLOCKING]**: Critical bugs, security issues, major architectural flaws. Must fix before merge.
- ⚠️ **[NON-BLOCKING]**: Improvements or minor issues that don't block merging.
- 🎨 **[NITPICK]**: Only mention nitpicks that:
  - Could catch potential bugs or edge cases (even minor ones)
  - Improve consistency with existing codebase patterns (not your personal preference)
  - Significantly improve readability or maintainability
  - Point out violations of documented project standards
  - **Avoid**: Personal style preferences, purely subjective wording changes, or suggestions that don't add clear value


### Other Guidelines
- Use ASD-STE100 writing style for comments: clear, concise, and unambiguous.
- **Fundamentally wrong PRs**: Write ONE comprehensive comment with all issues and the correct approach. Skip nitpicks.
- **Repeated issues**: Group into one comment with 1-2 examples and note "This pattern appears throughout the PR."
- Be specific, explain *why*, and suggest alternatives.
- Only include comments that are warranted — don't fill a quota. It's fine if you have no comments, or if you only include some of the severity levels and not others.
- For code that is clearly throw-away, such as research or one-off scripts, ONLY leave a comment if you find a critical issue, such as incorrect logic or major bugs that could invalidate the results. Do NOT treat the code as if it were production code.
