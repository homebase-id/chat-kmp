# Issues

What to do with an issue: reading it, what to write on screen, weighing the options, working on it, opening
its PR, and filing one. The PR rules in CLAUDE.md ("Simplify, then code review" and "Opening a PR") still apply in full; this
adds to them.

## Reading an issue

Before reading code or planning, write the issue's essence on screen: in one or two sentences, the problem as
the person who hit it sees it (what goes wrong, for whom, when), not the fix.

- If the issue holds several unrelated problems, say so, name the one you're taking, and leave the rest for
  their own PRs.
- If, after a first look at the code, you still can't state the essence, or the issue reads two ways, ask.

## Before planning: the options

An issue's fix is a proposal unless it sits under "Decided" with the user's reason. Even then, check that
the code still bears the reason out. Once the essence is on screen and you've read the code it touches,
step back before planning:

1. **What does the problem need?** Say what has to be true when it's fixed, in terms of the essence, not
   of the issue's steps. Check the issue's claims against the code: what a state is used for, who reads
   it, what already happens without the fix.
2. **List the real options**, usually two to four, including the one the issue prescribes and the
   smallest one (sometimes: do less, or nothing). For each, one line on what it costs and what it gives.
3. **Question the fix the issue asks for.** Why that fix? If the issue gives no reason, or the code shows
   the reason is wrong, it's only a guess. Fixed numbers like "once a day" or "retry 3 times" are often
   guesses like that.

Then:

- **The prescribed fix is the best option:** say so in one line and go on.
- **Another option is clearly better, or the prescribed one has no reason the code supports:** stop
  before writing code. Put the options on screen, recommend one, and ask the user to confirm or change
  the direction. If they change it, rewrite the issue (title and body) before starting, so the issue
  says what will be built.
- Don't stop for a matter of taste or a detail the issue leaves open: pick the conventional default
  and mention it.

## Working on it

- **Stay with the problem.** Fix it where it's caused, even when that's far from where it shows: a root-cause
  fix is part of the problem, and a workaround at the symptom is not a good fix. The same bug in other places
  is the same problem, so fix it there too. Small changes in the code you're already touching are fine when
  they make the fix clean, such as a rename, a test, or a caller that has to follow. Code that works and
  isn't part of the problem stays as it is, even if you'd have written it differently. Every change the
  problem didn't need is one more place to break something.
- **Check each change:** can you say in a few words how it serves the essence? If not, leave it out. If what
  you found is really broken, mention it or file it.
- If the work shows the real problem is a different one, say so and restate the essence before going on.

## Opening its PR

Everything in CLAUDE.md, "Opening a PR", applies. On top of it, start the description with two lines:

```
Problem: <the essence from "Reading an issue", updated if the work changed it>
Core change: <file:line> <the essence of the code that fixes it>: why it fixes the Problem
```

The Core change is the heart of the fix, not the whole diff: often one line, sometimes a few lines or a short
block, quoted or named. If the Core change doesn't answer the Problem, the PR solves something else.

After opening the PR, print on screen the PR title followed by its bare full URL, then the Problem and Core
change lines.

## Filing an issue

This is the playbook Claude follows when the user asks it to file a bug or feature
issue against the **`homebase-id/chat-kmp`** repository. The user describes the
problem in chat; Claude turns it into a well-structured, plan-ready GitHub issue and
creates it with the `gh` CLI.

The goal: every issue body should read like a **`/plan` prompt** — enough context,
evidence, and scope that a Claude agent (or a human) could open the repo and produce a
reasonable implementation plan without a back-and-forth.

If an issue has no clear evidence of a bug / solution, don't guess, but instead turn
the issue into one of either making additional TESTs and / or log instrumentation so
that the real issue can be discovered.

- **Problem first, fix second.** Keep the problem and its evidence apart from the fix.
- **"Decided" is earned, not assumed.** A fix goes under "Decided" only when the user insisted it is the
  right solution, and it carries their reason in one line. Something the user mentioned in passing, an
  idea from the discussion, or Claude's own suggestion is a "Proposal", however sure it sounds. When in
  doubt, it's a Proposal. A decision with no reason the user stated is filed as a Proposal or an open
  question.
- **Open questions in the open.** Anything not yet settled gets its own "Open question" section with the
  options, so whoever picks the issue up asks before building.

---

### Quick reference

- **Repo:** `homebase-id/chat-kmp`
- **Tool:** `gh issue create`
- **Issue author (current gh login):** `Seifert69`
- **Assignable users:** `2002Bishwajeet`, `acarlsen`, `odindevops`, `sebbarg`,
  `Seifert69`, `stef-coenen`, `toddmitchell`, `xcarpentier`
- **Key people (name → GitHub login for `--assignee`):**
  - Todd Mitchell → `toddmitchell`
  - Michael Seifert → `Seifert69`
  - Bishwajeet Prahi → `2002Bishwajeet` (heard as "Bishwa", and autocorrected to "Bushes")
- **Labels in use:** `bug`, `enhancement`, `documentation`, `question`,
  `help wanted`, `good first issue`, `duplicate`, `invalid`, `wontfix`, `post-merge`
- **After a merge:** an issue about something a merged PR got wrong starts with
  "Found after #<PR>" and gets `post-merge`. A fix that didn't hold reopens its issue
  ("Still broken on <platform>: …") instead of a new one.

---

### The process (what Claude does each time)

1. **Read this file first.** It defines the body format, labels, and assignee rules.
2. **Classify** the request: bug, enhancement, or other. Pick the matching label(s)
   and body template below.
3. **Draft the body** as a `/plan`-ready prompt (see template). Fill every section
   that applies; omit sections that genuinely don't (don't leave empty headings).
4. **Resolve the assignee.** If the user did **not** say who to assign, **ask** —
   never guess or leave it unassigned silently. (See "Assignees".)
5. **Handle attachments.** If the user attached files, process them per the
   "Attachments" section before creating the issue.
6. **Confirm the title + labels + assignee** in chat (one line), then create the
   issue with `gh`.
7. **Report back** the issue URL that `gh` prints.

#### Updating an issue after new information (corrections)

When the user clarifies, corrects, or adds evidence to an **already-filed** issue,
**prefer editing the main issue description in place** (`gh issue edit <n> --body-file`)
over appending a comment. The top description must always read as the single, current
source of truth — a `/plan` agent (or a human) should get the correct, consolidated
picture from the body alone, without scrolling a trail of "correction:" comments.

- **Fold corrections into the relevant sections** (reproduction, root cause, evidence,
  acceptance) and update the **title** if the framing changed.
- If earlier correction **comments** you posted are now fully folded into the body,
  **delete them** to keep the thread clean
  (`gh api -X DELETE repos/homebase-id/chat-kmp/issues/comments/<comment_id>`).
- Reserve **comments** for genuinely additive discussion that isn't a correction to the
  spec (e.g. a question back to the assignee, a cross-link, a status note) — not for
  restating what the issue now is.
- Rewriting the whole body is cheap: fetch it (`gh issue view <n> --json body --jq .body`),
  edit, and re-`--body-file`. Do that rather than stacking deltas.

---

### Assignees

> **If the user forgets to say who to assign an issue to, ask before creating it.**

Phrase it simply, e.g. *"Who should I assign this to?"* and offer the known
assignable users. Do not invent usernames; only use names from the assignable list
above (refresh it with `gh api repos/homebase-id/chat-kmp/assignees --jq '.[].login'`
if someone new joined).

Pass the chosen user with `--assignee <login>`. Multiple assignees are allowed
(`--assignee a --assignee b`).

---

### Attachments

When the user attaches files to the chat, include them in the issue.

- **Text-ish files** — stack traces, `homebase.log` excerpts, `adb logcat` dumps,
  JSON descriptors, crash tombstones, diffs:
  **embed inline** in the issue body inside a fenced code block, under a
  `<details>` block if long. This is the most reliable path and keeps the evidence
  with the issue.

  ```
  <details><summary>homebase.log (relevant excerpt)</summary>

  ```text
  ...paste...
  ```
  </details>
  ```

- **Images / screenshots / binary files:**
  GitHub's drag-and-drop attachment CDN (`user-attachments`) is **not** reachable
  from the `gh` CLI. But **`homebase-id/chat-kmp` is a public repo**, so a committed
  file's `raw.githubusercontent.com` URL **renders inline** in the issue body with no
  auth. The working method:

  1. Copy the attachment into a worktree on a dedicated long-lived **`issue-assets`**
     branch (keeps `main` and feature branches clean), under
     `docs/issue-assets/<short-issue-slug>/<filename>`:
     ```bash
     # create the branch from main the first time, or check out the existing one
     git worktree add -B issue-assets /tmp/issue-assets-wt origin/main   # first time
     # (if it already exists on origin: git worktree add /tmp/issue-assets-wt issue-assets)
     cp <uploaded-file> /tmp/issue-assets-wt/docs/issue-assets/<slug>/<filename>
     cd /tmp/issue-assets-wt && git add -A && git commit -m "issue-assets: <slug> ..." && git push -u origin issue-assets
     git worktree remove /tmp/issue-assets-wt   # clean up; return to the original branch
     ```
  2. Embed it in the issue body via the raw URL (verify it returns HTTP 200 with
     `curl -so /dev/null -w '%{http_code}'` before creating the issue):
     ```
     ![description](https://raw.githubusercontent.com/homebase-id/chat-kmp/issue-assets/docs/issue-assets/<slug>/<filename>)
     ```

  Pushing to the `issue-assets` branch is authorized by the standing "upload any files
  I attach" instruction — it never touches `main` or the working feature branch. If
  the repo ever goes private, this stops rendering (raw URLs would then need auth); in
  that case fall back to telling the user to drag the image into the issue on
  github.com.

If you're unsure whether an attachment is text or binary, prefer inline embedding for
anything human-readable.

#### When an attachment doesn't arrive (it often doesn't — check first)

Chat uploads are **unreliable** — an image/log the user "attached" frequently does **not**
reach the workspace. Before assuming you have it:

- **Check the uploads dir by mtime:**
  `ls -lat /home/seifert/.claude/uploads/<session-id>/ | head`. The freshest file (right
  extension, timestamp ≈ now) is the new attachment. If the newest file is old/unrelated,
  it **didn't arrive.**
- **If it didn't arrive:** say so plainly and ask the user to **re-attach** — for a
  visual/layout bug the image is load-bearing, so prefer waiting over guessing. If they've
  tried more than once (or it's urgent), **file text-only** with a clear *"screenshot
  didn't come through — root cause below is a hypothesis; confirm against the image and
  I'll embed it"* note, and mark any visual root cause as **tentative**.
- A missing attachment is a workspace glitch, not the user forgetting — don't ask "did you
  attach it?", just check the dir and re-request.

#### PII discretion on screenshots

Default to **text-only** (describe the bug precisely) when a screenshot shows a **real
face** or **real contact names / handles / addresses** — even if the user says "not PII" —
unless they explicitly clear that specific image. Test/fictional identities
(`frodo.baggins.demo.rocks`, `gandalf.grey.demo.rocks`, etc.) are fine to embed; a real
**third-party** person's avatar or a real contact's name is not. A precise written
description of the visual usually lets the assignee reproduce without the image.

**Exception — the team is fine to show.** It's OK to embed a screenshot even if it shows
a real **team member** — **Michael Seifert, Todd Mitchell, Bishwa(jeet), or Sebastian**
(the insiders / assignees). The concern is a *third party's* face / name / handle, not
the team's own.

---

### Body template — Bug

Use label `bug` (add others as relevant). Title: short, specific, imperative or
symptom-first — e.g. *"Live location map freezes UI when conversation has 0 items"*.

```markdown
## Summary
<One or two sentences: what's broken and the user-visible impact.>

## Environment
- Platform(s): <Android / iOS / Desktop (macOS|Windows|Linux) / Web>
- Build: <debug|release>, version / commit if known
- Device / OS: <e.g. Pixel 7, Android 14 — or "all platforms">

## Steps to reproduce
1. …
2. …
3. …

## Expected vs actual
- **Expected:** …
- **Actual:** …

## Evidence
<Stack trace, ANR dump, logcat/homebase.log excerpt, screenshot path, profiler
sample. Per CLAUDE.md's "Debugging & root cause" rule, an issue is stronger with
concrete evidence than with a guessed cause. If no evidence is captured yet, name the
instrumentation that would capture it.>

## Suspected area (optional)
<Module + file(s) you suspect, e.g. homebase-chat ConversationContent.kt. Don't
assert a root cause you haven't proven — frame as a lead.>

## Scope for the plan
<What a fix should and shouldn't touch. Constraints (KMP targets affected, must not
regress X). This is the part that makes it a good `/plan` prompt.>
```

### Body template — Enhancement / Feature

Use label `enhancement`. Title: capability-framed — e.g. *"Add tap-to-share live
location duration picker"*.

```markdown
## Problem / motivation
<What can't the user do today, or what's awkward? Why does it matter?>

## Proposed behaviour
<Describe the desired UX/flow. Reference existing patterns in the app where
relevant — e.g. "like the Event composer in ADDING_TYPED_MESSAGE_KIND.md".>

## Decided (optional)
<Only what the user insisted on, each with their reason in one line.>

## Open questions (optional)
<Anything not settled, with the options.>

## Affected modules / targets
<homebase-api / common / chat / core; which platforms.>

## Design / constraints
<Material 3 requirements, string-resource rules, descriptor size budgets, etc. —
call out the CLAUDE.md rules the implementer must respect.>

## Acceptance criteria
- [ ] …
- [ ] …

## Scope for the plan
<Boundaries: what's in, what's explicitly out of scope for this issue.>
```

---

### Creating the issue with `gh`

Write the body to a temp file (avoids shell-quoting pain with multi-line markdown),
then:

```bash
gh issue create \
  --repo homebase-id/chat-kmp \
  --title "<title>" \
  --label bug \
  --assignee <login> \
  --body-file /tmp/issue-body.md
```

Notes:
- Use `--body-file`, not `--body`, for anything longer than one line.
- Multiple labels: repeat `--label`. Multiple assignees: repeat `--assignee`.
- `gh` prints the new issue URL on success — relay it to the user.
- To verify afterward: `gh issue view <number> --repo homebase-id/chat-kmp`.

---

### Conventions / house style

- **Title:** specific and searchable. Lead with the symptom for bugs, the capability
  for features. No trailing period.
- **One issue per problem.** Don't bundle unrelated bugs.
- **Correct in place, not in comments.** When new info arrives for a filed issue, edit
  the body (and title) so it stays the single source of truth; delete correction
  comments once folded in. See "Updating an issue after new information".
- **Search before filing; cross-link.** Check open issues
  (`gh issue list --search "…"`) for an existing/related ticket before creating a new
  one — extend or cross-reference rather than duplicate. When a bug shares a root cause
  or surface with another (a shared widget, a dedup key, a verify state, a crash class),
  say so and link it so it's fixed once.
- **Ground it, but don't overclaim.** File with exact `file:line` refs (an Explore pass
  first), yet mark an unproven mechanism as a **hypothesis**, not fact — and never state
  an *inference* as an *observation* (e.g. "the whole list blanks" when only one section
  was seen; "the build includes X" without checking git ancestry). If a claim rests on a
  guess, say what would confirm it. Hold a well-grounded position when the user pushes
  back, but concede immediately when they give a real counter-argument and say what
  changed your mind.
- **Plan-ready over terse.** Err toward more context. The "Scope for the plan"
  section is what separates a filed ticket from a `/plan` prompt.
- **Evidence over guesses** (see CLAUDE.md). Prefer a stack trace to a hunch; if the
  cause is unproven, label it a lead, not a conclusion.
- **Web crash traces: symbolicate first.** A raw `wasm-function[N]:0xOFF` trace tells the
  assignee nothing. Resolve it per [`WASM_CRASH_SYMBOLS.md`](WASM_CRASH_SYMBOLS.md) and put
  the Kotlin frames in the issue, with the `.wasm` hash and chat-kmp commit they came from.
- **Respect repo rules** when describing fixes: Material 3, `stringResource()` for all
  user-facing text, RTL padding, no duplicated envelope fields in descriptors, etc.
- Don't create labels or milestones on the fly; if a new label seems needed, ask the
  user first.
