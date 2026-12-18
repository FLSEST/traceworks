# The run record

Every run leaves a folder. This page describes what is in it and how to check it without Traceworks.

The record has three parts:

- `events.jsonl`: the event log. One JSON object per line, appended in order, never changed.
- `blobs/`: the content the events refer to (outputs, commands, questions, answers).
- `manifest.json`: a summary, written when the run ends.

A copy of the manifest is also committed to the ledger (see "The ledger" below). The run folder is plain files, no
git repository: the hash chain of `events.jsonl` is what holds it together, and the ledger holds the head of that
chain. A home has one ledger for all its runs, of every project and every workflow.

What is not in the event log did not happen.

## The run folder

Runs live in the Traceworks home, in `runs/<yyyy-mm-dd>/<run-id>/`. The date is the UTC date of the start.

```
runs/2026-11-03/c0c0f5eb-9c93-4d31-8cc5-b4172baedebd/
  events.jsonl     the event log
  blobs/           one read-only file per blob, named by its SHA-256
  manifest.json    written when the run ends (never for a parked run)
  run.html         a self-contained view of the run
  inbox/           requests from other processes, see docs/cli.md
  scratch/         the directory every step of the run shares; step.files records what it holds
  register/        only for an audit workflow: the files its register handed the run at its start, each for
                   reading only; run.started records their digests (docs/registers.md)
  run.lock         held by the one process that writes the run
```

Only the process that holds `run.lock` appends to `events.jsonl`. The operating system releases the lock when
that process dies, so a lock is never stale.

## Lines

A line is one JSON object followed by `\n`. These fields come first, in this order:

| Field | Meaning |
|---|---|
| `seq` | the number of the line, starting at 0 |
| `at` | the time, ISO-8601 in UTC with milliseconds: `2026-11-03T12:00:00.123Z` |
| `type` | the event type, such as `step.started` |
| `run` | the id of the run the event belongs to |
| `parent` | only in the events of a child run (a sub-workflow or a `foreach` item): the id of the parent run |
| `prev` | the chain hash, see below |

The fields of the type follow, in the order given in the sections below.

A child run (a `sub-workflow`, or a `foreach` item that runs a workflow) writes into the log of its parent. Its events
carry its own id in `run` and the parent's id in `parent`. It has no `run.started` and no `run.checkpoint`: its lines
run from the first event of its steps to its `run.finished` (a child refused before its first block has only that
one), and the parent's lines go on after it. A child whose workflow was not loaded from the package the run
started with (another package, or the run's own after it changed) begins with one line more, `run.package`, which
names that package and its digest. The parent's step that ran it names its id (`subRunId` in the step's metadata,
`sub_run` in `foreach.item.finished`).

## The chain

Each line says which line came before it. That makes the log tamper-evident.

- `prev` of line 0 is the SHA-256 of the text `traceworks-run-v1|` followed by the run id, as lower-case hex.
- `prev` of line n is the SHA-256 of the bytes of line n-1, without its `\n`, as lower-case hex.
- The head is the hash of the last line.

If a byte of a line changes, a line is removed or lines are copied from another run, the next `prev` no longer
matches. `traceworks verify` finds it.

### Checking by hand

The genesis is the hash that line 0 must have as `prev`. Use the run id from the folder name:

```bash
printf 'traceworks-run-v1|%s' c0c0f5eb-9c93-4d31-8cc5-b4172baedebd | sha256sum
# fa1ec4bcd6d5f0787ae6cda4ffb6ae7844bb0112d827b97d48660bee4cb41e96
```

For line n, hash the line before it. `sed -n 1p` prints the first line, and `head -c -1` cuts off its `\n`:

```bash
sed -n 1p events.jsonl | head -c -1 | sha256sum     # must equal "prev" in the second line
```

To check every line, compare the hash of each line with the `prev` of the next:

```bash
prev=$(printf 'traceworks-run-v1|%s' "$RUN_ID" | sha256sum | cut -d' ' -f1)
while IFS= read -r line; do
  [ "$(printf '%s' "$line" | jq -r .prev)" = "$prev" ] || { echo "broken at: $line"; break; }
  prev=$(printf '%s' "$line" | sha256sum | cut -d' ' -f1)
done < events.jsonl
echo "head: $prev"
```

The head must equal `head` in `manifest.json`.

## Blobs

Values that come from run data are not written into the line. They are stored as blobs, and the line holds a
reference:

```json
{"sha256": "4ae7c3b6ac0beff671efa8cf57386151c06e58ca53a78d83f36107316cec125f", "size": 12}
```

The blob is the file `blobs/<sha256>`. Its name is the SHA-256 of its content, so you can check it:

```bash
sha256sum blobs/4ae7c3b6ac0beff671efa8cf57386151c06e58ca53a78d83f36107316cec125f
```

A blob holds a string as its UTF-8 text, bytes as they are, and anything else as JSON with sorted keys. A field
that has no value holds JSON `null` instead of a reference.

The rule is fixed: inputs, outputs, resolved commands, questions, answers, comments, errors, gate
descriptions, foreach items, step metadata, agentic progress data, checkpoint state and the workflow definition
are always blobs. Names, types, indexes, statuses, numbers, hashes and option lists are written inline.

A blob may be deleted later, for example to remove personal data. `traceworks verify` reports a deleted blob but
does not count it as a failure. A blob with other content than its name says is a failure.

A blob is on disk before a line names it: its content and its name are synced before the next line is appended, as
the line itself is synced. A blob file that a crash left with other content than its name says (empty, or cut) is
written again when the run stores the same content again.

What deleting a blob removes from the checkpoints depends on whether they refer to it. A checkpoint does not copy
texts: its state refers by blob to each step's input and output, the output of each named block, the previous output
and every variable that holds a text (see `run.checkpoint`). For the steps these are the blobs that `step.finished`
and `step.output` stored, and a variable that holds the same text as a blob of an event (an answer in
`approval.answered`, an item in `foreach.item.started`) refers to that blob, since equal texts are one blob. So once
such a blob is deleted, no checkpoint holds its text either. Everything else a checkpoint keeps, its state holds
inline: the run's inputs (`input_context`), the variables that hold no text, such as a number, a list or a map
(`context.variables`), `context.remembered_approvals`, and each step's `metadata` (a `failureSummary` there may quote
the step's output). Such a value is in its own blob (the inputs in `run.started`, say) and in the state of every
checkpoint written after it was set, so deleting its own blob leaves it there: to remove it from the record, delete
the state blobs of those checkpoints as well. The same holds for the texts of a checkpoint written by an earlier
version: a state without `format` holds the texts of the steps before it, and one of `format` 2 holds every variable
inline except the variables `step_<n>_output`, and in each step's `context_delta` the variables at that step's end.
Deleting a state disables resume: `traceworks resume` continues only from the latest checkpoint and refuses when its
state is gone.

A parked or interrupted run cannot go on without a text its latest checkpoint refers to: `traceworks resume`
refuses the run when one is deleted, as it does when the checkpoint's state is deleted (exit 6), and names the
text and its blob. `traceworks cancel` still ends such a run, as it does when the checkpoint's state itself is
deleted: without a gate verdict, which it would take from the steps' outputs. A blob of the checkpoint with other
content than its name says refuses both as damage (exit 8). A finished run needs no checkpoint.

`resume`, `approve`, `answer` and `cancel` act only on what the record says. Every blob they act on (the recorded
definition, the checkpoint state and every text it refers to, the parked question and its answer) is checked against
its SHA-256 and size, and a blob with other content refuses the command (exit 8). A run that reaches its end with a
chain that does not verify gets no manifest and no ledger entry.

## Redaction

The record holds no value of a secret. A run knows the value of every secret its definition declares (`secrets`,
see docs/cli.md) and of every credential it passes to an AI provider's container (docs/cli.md, "AI steps"); its
recorder replaces each of them, wherever it occurs, with `[redacted:<NAME>]` before anything is written. An AI answer
that quotes its key, a prompt or a tool result holding one are redacted like any output:

- **Lines:** every string of a line, nested ones and field names included, is redacted before the line is hashed.
  Numbers, booleans and blob references (`{"sha256": <64 hex digits>, "size": <n>}`), which must keep naming their
  blob, are kept. Any other field, also one called `sha256`, is redacted like the rest.
- **Blobs:** every blob is redacted before it is hashed and stored, so its reference names the bytes in
  `blobs/` and `traceworks verify` holds. That includes the outputs, the resolved commands, the errors, the step
  metadata, the run's inputs, the definition and the checkpoint state with the texts it refers to.
- **Scratch files:** a file in which a value occurs is listed in `step.files` with neither blob nor hash
  (`reason` `contains a secret`); its name is redacted like any string. Each new or changed file is scanned once.
  The file itself stays in `scratch/` as the step wrote it: the scratch directory is no part of the record
  (docs/security.md).
- **What is rendered from the record:** `run.html`, `manifest.json`, the ledger entry and everything `show`,
  `watch` and the run itself print come from the redacted record. The summary `run` and `resume` print last (the
  run's error and gate) is redacted the same way.

How a value is found:

- **Exact match.** A value is found byte for byte, as its UTF-8 bytes. A value holds no character JSON escapes, so
  it reads the same in a JSON blob such as a checkpoint, also where a step's JSON output sits inside it, as in plain
  text: Traceworks writes a character outside the BMP (such as an emoji) into the lines and JSON blobs as its UTF-8
  bytes, not as `\u` escapes. A record written before this version may hold such a character escaped; it is not
  rewritten. Any other encoding of a value (base64, a value split in two, a value another tool escaped or changed) is not
  found.
- **Overlaps.** Occurrences that overlap, of one value or of several, become one `[redacted:<NAME>]`, which names
  the longest of them; no part of any of them is left. Occurrences that only touch stay apart. Two names with the
  same value are replaced by the first name in sort order.
- **Cuts.** Wherever Traceworks shortens a text of the run (the run's error, the summaries of a `foreach`, a
  sub-workflow and an AI step, a compression, a SARIF fact sheet, an excerpt, the result of an `ai.tool_call`), a cut
  never falls inside a value: it moves to the value's edge, so the value is left out whole and the text gets no
  longer. A stream that did not end by itself broke off where nothing tells what followed: a stream cut at the output
  limit (docs/cli.md, "Output limit"), and each stream of a command that timed out, was cancelled or killed, or
  exited with any other code than 0. A shell step, an inner shell step, a tool step, a shell condition and an
  `items_command` keep such a stream up to before the first characters of any value it ends with, and an AI CLI's
  parser reads it only up to its last line feed. A command that exited 0 keeps its streams whole, and a stream that
  ends with a line feed loses nothing, since no value holds one. The record never holds a part of a value that a cut
  left over.
- **Refused values.** These values, of a secret or a credential, refuse the run at start (exit 6), naming it and the
  rule: shorter than 8 characters (it would be replaced where it is no secret); with `"`, `\`, a control character
  (below U+0020, or U+007F) or a lone surrogate (half of a character outside the BMP without the other half), which
  JSON escapes once more in every layer, so no exact match would find it there (U+007F is no such character, but a
  cut of text whose values are not known may start at it); with `'`, which a shell placeholder writes as `'\''`, a
  form with a backslash that JSON escapes once more in every layer, so no exact match would find it there either;
  one that the cleaning of untrusted text would change (a run of white space, U+0085, U+2028 or U+2029, or a marker
  such as `gate_status:` or `<open_todos>`), since the text of a tool or a model is cleaned before it is recorded and
  the record would then hold the value in a form no exact match finds (the fact sheet of a tool step replaces the
  values in the tool's text before it cleans that text, so the text around a value cannot change it there either);
  with whitespace at its start or end, which the shell blocks trim off every output, so the record would hold the
  value without it; only digits, or a value that reads as a JSON number (such as `-1234.5678`), which can stand in a
  number, where a replacement would break the record; containing `[redacted:`, which could not be told from a
  replacement.

**The engine keeps the real values.** A later step sees the real output of an earlier one, only the record does not.
A checkpoint is part of the record, so it holds the redacted values: a run that is resumed continues from them, and a
step after the resume sees `[redacted:<NAME>]` where the step before the park or the interruption saw the value.

**A resume redacts with the values held at the resume.** Its recorder reads the values again from
`credentials.json` and the environment as they are when it resumes. An old value of a secret that changed while the
run was parked or interrupted is not known to it: a later step that prints that old value (one an earlier step wrote
into a file, say) is recorded in clear. Nothing derived from a value is recorded to tell a change, since a hash of a
short value can be guessed. When `credentials.json` was modified after the run stopped and holds one of the run's
names, the resume prints a warning that names them (docs/cli.md, "resume"); the warning is not recorded, and it
cannot see a value from the environment. docs/cli.md ("resume") says how to avoid the leak.

## Event types

In the tables, a field marked "blob" holds a blob reference or `null`. All other fields are written inline.
Every example shows only the fields of the type, not the six common fields.

### run.started

The first line of a run's log, line 0. A child run has none: its lines stand in its parent's log (see "Lines").

| Field | Meaning |
|---|---|
| `workflow` | `{id, name}` of the workflow |
| `package` | `{dir, digest, git_commit, git_dirty}`: the package directory, its digest, and the git commit and dirty state of its directory (`null` when it is not in a repository). The digest covers the package the run was started with, and so every child run of a workflow of that package as it was then; a package the run calls, and the run's own package where a child was loaded from it with another digest, is named by the `run.package` line of its child run |
| `definition` | blob: the bytes of `workflow.json` as the run read them |
| `inputs` | blob: the inputs of the run, the `--input` values. The engine sets `package_dir`, which is no input; a record of an earlier version also has it here. The inputs of a child run are what its parent hands over, the parent's variables, and with them the reserved keys that carry which of them are protected: `__untrusted_keys` (the names of the variables from an untrusted source), `__untrusted_outputs` (the names of the block outputs of a tainted run, and `previous_output` for the last output), `__platform_in_shell` (`true` once platform data reached a shell line), `__platform_keys` (the names of the variables the parent built from platform data, a `foreach`'s `context` entry that names `audit_findings`, say: platform data in the child too), `__model_keys` alone when the parent holds a variable of model text without having asked a model itself (a run that gets `__model_keys` or `__model_outputs` counts as one that asked a model, whatever `__model_asked` says), and, once the parent asked a model, `__model_asked` (`true`), `__model_keys` (the names of the variables that may hold text a model wrote) and `__model_outputs` (the names of such block outputs, and `previous_output`). A key is there only when it has something to say
| `trigger` | `MANUAL` for a run started on the command line |
| `inputs_from` | only with `--inputs-from`: the id of the run whose recorded inputs this run took; the `inputs` blob holds the result, with the explicit `--input` values applied |
| `actor` | who started the run |
| `agent` | the agent that started the run under the actor, by the name it gave itself (the MCP server gives it, docs/cli.md, "mcp"); absent for a start no agent claims. Self-declared and unsigned, as in `approval.answered` |
| `project` | only for a run that names a project: its key, the operator's word for what the run works on (`run --project KEY`, or the key `projects` in `traceworks.json` binds to the folder the run works in; the record does not say which of the two; docs/registers.md, "The project of a run"). The run of an audit workflow always has one: its register is that of its key and this project. A resume keeps it. Every other `run.started` has no such field, and so has a record of an earlier version |
| `version` | the Traceworks version |
| `execution` | where the run runs its steps: `container` (wherever a container runtime works: every command in a container) or `host` (a host run, where none works and the operator consents: shell commands without an image on the host). A resume keeps it. A record of an earlier version says `host` |
| `container_runtime` | `{name, version}` of the container runtime the run uses (`docker` or `podman`, and the version it reported); `null` for a host run that found none |
| `output_limit_mib` | the output limit of every command of the run, in MiB: the operator's `output_limit_mib`, `16` by default (docs/cli.md, "Output limit"). A record of an earlier version has no such field; its limit was 16 MiB |
| `records` | what this version writes into the record only when it happened, so that its absence says that it did not: a list of names, now `["output_cut","answer_agent","called_packages","resumed_with","request_agent"]` (`output_cut`: the field of `step.command.finished`; `answer_agent`: the field `agent` of `approval.answered`; `called_packages`: the line `run.package` at the start of a child run whose workflow was not loaded from the package the run started with, so a child run without the line is of the run's own package as it started; `resumed_with`: the field of the manifest that lists the package of every resume with a changed package, so a manifest without it says that there was none; `request_agent`: the field `agent` of `run.started`, `run.resumed`, `run.pause_requested` and `run.cancel_requested`). `run.resumed` has it too: a run that an earlier version started or resumed has a line without it, and from then on the record cannot say. A record of an earlier version has no such field |
| `run_output_budget_mib` | the output budget of the run, in MiB: the operator's `run_output_budget_mib`, or its default (`128`, or eight times `output_limit_mib` when that is more), always as the number in force (docs/cli.md, "Output budget"). A record of an earlier version has no such field; its run had no budget |
| `ai_images` | the images the operator's `ai_images` runs AI CLIs in instead of their built-in images, as an object by CLI id (`{"claude": "registry.example.org/ops/claude:2.1"}`); `{}` when it replaces none (docs/cli.md, "AI images"). A record of an earlier version has no such field; it ran only the built-in images |
| `ai_network` | where the containers of the AI CLIs can connect: `restricted` (the default: only to the hosts of the call's provider and the operator's `ai_hosts`, through the egress proxy) or `open` (the runtime's default network), the operator's `ai_network` (docs/cli.md, "The network of an AI step"). A record of an earlier version has no such field; its AI containers had the open network |
| `ai_hosts` | the operator's `ai_hosts`: more hosts for the containers of an AI CLI, as an object of sorted lists by CLI id (`{"claude": ["gateway.example.org:8443"]}`); `{}` without any. A record of an earlier version has no such field |
| `images` | what each image the run may use holds, one object per image: `reference` (a built-in image by name, `shell`, `claude`, `pi`, `egress`; a package image as `./images/<name>`), `base` (the image of the Dockerfile's last `FROM`, without its digest) and `description` (the Dockerfile's label `org.opencontainers.image.description`, on one line, at most 200 characters; `null` without the label). The built-in images of this distribution and the package's own; a registry image a step names has no Dockerfile here and is not listed. A run in which a model choice of its workflow picked no model (`"no_model": true` in `model_choices`) lists of the built-in images only those it uses: `shell`, the image of each AI provider that an AI step left to it uses, in its literal child workflows too, and `egress` with any; these are the built-in images that `traceworks images build <package>` builds for its picks (docs/cli.md, "images"). Every other run lists all four, whichever it uses, byte for byte as earlier versions did. A record of an earlier version has no such field |
| `seal` | the seal the package carried and the seal check accepted (docs/cli.md, "seal, unseal and seals"): `{workflow_id, digest, signer, sealed_at, key, principals, signature}`. `digest` is the seal digest, which covers the package and the packages it calls, so it differs from `package.digest`; `signer` and `sealed_at` are what the seal says; `key` is the fingerprint of the key that signed (`SHA256:...`); `principals` are the names the allowed signers file of the home gave that key when the run started; `signature` is the armored SSH signature. `null` for a package that is not sealed. A record of an earlier version has no such field |
| `local_models` | only in a home that declares a model server (docs/cli.md, "Local models"): the operator's `local_models`, an object by backend id, each `{url, api, models, secret}`; `secret` is the name of the secret that holds the server's key, or `null`, never a value. Every other `run.started` has no such field |
| `model_choices` | only for a workflow that declares a model choice (docs/cli.md, "Model choices"): an object by the name of the choice, each `{option, default, provider, model}`: the option the run picked, whether it is the choice's default, and the provider and the model of that option, which the steps that refer to the choice ran with. The pick of an option that names no model is `{option, default, no_model}` with `"no_model": true` and neither `provider` nor `model` (`{"option":"none","default":true,"no_model":true}`): the blocks that refer to the choice did not run, their steps are `SKIPPED` with the output `Skipped (no model: the model choice <choice> picked <option>)`, and their `step.started` says `deterministic`. A pick with a model has no `no_model` and is byte for byte what earlier versions wrote, so its two fields say that a model was picked; `records` has no name for this. A version from before the option shows such a pick without a provider and a model (`judge = none (the default): null null`) and the skipped step with its recorded output. The pick comes from the run's inputs (the `inputs` blob), and a resume keeps it. A run of a workflow without a choice has no such field, so its `run.started` is byte for byte what earlier versions wrote; a child run has no `run.started`, and its calls name their provider and model in `ai.request` |
| `register` | only for an audit workflow (docs/registers.md, "The register folder of a run"): what the register handed the run before its first step. `key` is the register's key and `project` its project, which is the project of the run (a record of an earlier version has no `project` here); `seq` and `head` are the last line of the register's log the run read, its sequence number and its SHA-256, both `null` when the register did not exist yet; `files` lists the files of the run's `register/` folder in the order they were written, each `{name, sha256, size}`. The files are not blobs of the run: the folder is part of the run folder, `traceworks verify` compares it with these digests, a host run does so before each command that gets the folder, and a resume refuses a folder that differs. A run of any other workflow has no such field, so its `run.started` is byte for byte what earlier versions wrote |
| `ledger_start` | `true`: the ledger notes the start of this run, with an entry written right after this line and before the first step ("The start entry" below). No step runs without the entry, so a run with this field and without an entry lost it, and `traceworks verify` fails. A record of an earlier version has no such field, and no start entry until it is resumed |
| `ledger_starter` | `true`, beside `ledger_start`: the entries of the ledger for this run, the start entry and the manifest, name the project of the run and who started it (`project`, `null` for a run that names none, and `actor`). `traceworks verify` then requires both in the start entry and in the manifest: an entry without them was stripped of them. A record without the field is one of a version whose entries named neither, and is judged as before |
| `workspace` | the directory the steps work in, as its real path (symbolic links resolved); with `--source`, the run's checkout `<home>/workspaces/<run-id>` |
| `workspace_source` | only with `--source`: the source the workspace is a checkout of, a local path as an absolute path, a URL without its credentials, query and fragment (`https://user:token@host/repo?x=1#y` is `https://host/repo`; an `ssh://` URL keeps its user name, which is no credential) |
| `workspace_source_sha` | only with `--source`: the full commit the checkout is detached at, which the steps also see as `workspace_source_sha` |

```json
{"workflow":{"id":"b1445bda-e182-479a-bf85-f5b519d68ad2","name":"Hello"},"package":{"dir":"/work/hello","digest":"ad91b638...","git_commit":null,"git_dirty":null},"definition":{"sha256":"3915...","size":912},"inputs":{"sha256":"ea6e...","size":2},"trigger":"MANUAL","actor":"anna@laptop","version":"0.1.0","execution":"container","container_runtime":{"name":"docker","version":"29.1.3"},"output_limit_mib":16,"records":["output_cut","answer_agent","called_packages","resumed_with","request_agent"],"run_output_budget_mib":128,"ai_images":{},"ai_network":"restricted","ai_hosts":{},"workspace":"/work/project"}
```

The `register` field of an audit run:

```json
"register":{"key":"hello","project":"shop","seq":17,"head":"6f486c7c...","files":[{"name":"findings.jsonl","sha256":"0c1e...","size":48211},{"name":"resolved.jsonl","sha256":"e3b0...","size":0},{"name":"items.jsonl","sha256":"e3b0...","size":0},{"name":"previous-report.md","sha256":"91ab...","size":7304}]}
```

### run.package

The first line of a child run whose workflow was not loaded from the package the run started with. That is a
`sub-workflow` block, or a `foreach` with `workflow_id`, that names a path outside the package (`../child`) or a
workflow id on the package path: the package digest of `run.started` does not cover that package, and its
`workflow.json` decides what the child runs, so the record says for the child what `run.started` says for the run.
It is also a child of the run's own package (`workflow_id` such as `.`) when the digest loaded for that call is not
the `package.digest` of `run.started`: the package changed while the run ran, and the line names it by the
reference as written. A child of the run's own package as the run started with it has no such line. A run whose
recorded definition calls its own package is not resumed with a changed package (docs/cli.md, "resume"), so no
record holds a child of the run's own package that ran after such a resume: the packages `resumed_with` lists are
those of runs that call no child of their own package.

| Field | Meaning |
|---|---|
| `workflow` | `{id, name}` of the child's workflow |
| `reference` | the `workflow_id` the calling block asked for, with its placeholders filled in: a package-relative path or a workflow id |
| `package` | `{dir, digest}`: the directory the package was loaded from and its digest, as loaded for this call |
| `definition` | blob: the bytes of that package's `workflow.json` as the child ran them |

```json
{"workflow":{"id":"licence-check","name":"Licence check"},"reference":"../child","package":{"dir":"/work/packages/child","digest":"b7f628e0..."},"definition":{"sha256":"db34a427...","size":193}}
```

The line is written for every such child run, from the package as it was loaded for that call: every call loads
the package again, so a package that changed between two calls of one run, two items of a `foreach` say, shows as
two digests, and `traceworks diff` compares the digests call by call (docs/cli.md, "diff"). A write that fails
here stops the child before it starts. `run.started` and `run.resumed` name the
fact in `records` (`called_packages`): in a record of an earlier version, a child run without the line says nothing
about where its workflow came from.

### run.checkpoint

The state of the run, written before the first block and after every top-level step that lets the run go on.
`resume` continues from the latest one. Child runs write none.

| Field | Meaning |
|---|---|
| `next_position` | the position (index in the workflow's block list) of the block that runs next |
| `state` | blob: the full snapshot (variables, taint, block outputs, step counter, run metadata, remembered approvals, finished steps, inputs) |

```json
{"next_position":2,"state":{"sha256":"f4dd...","size":2843}}
```

The state is a JSON object. It does not hold the texts of the run; it refers to them by blob, so a checkpoint
grows with the number of steps and variables, not with the size of their texts:

| Field of the state | Meaning |
|---|---|
| `format` | `4`. `3` is the format before `context.taint.model_text`. Such a state, and one of an earlier format, does not say what a model wrote, so it is read as a run that asked a model, with every output and every variable that is not protected already as model text (docs/security.md, "Earlier checkpoints"); a version that knows only `3` refuses a state of format `4` |
| `context.variables` | the run's variables that hold no text: numbers, booleans, lists, maps and `null` |
| `context.text_variables` | the run's variables that hold a text, each as a blob reference: the inputs and run variables that are texts, the texts steps set (an answer, a `foreach` item) and `step_<n>_output` (the output of step n) |
| `context.block_outputs` | the output of each named block, each as a blob reference |
| `context.previous_output` | the output of the last block as a blob reference, or `null` |
| `context.taint`, `context.source_steps`, `context.next_step_index`, `context.run_metadata`, `context.remembered_approvals` | the rest of the run's context. `context.taint.model_text` is what may hold text a model wrote: `asked` (whether the run asked a model), the `variables` and `outputs` recorded since, and whether `previous_output` is one; a shell line that names one is refused |
| `steps` | the top-level steps so far; each one's `input` and `output` is a blob reference or `null`, its status, times and `metadata` are written inline |
| `input_context` | the variables the run started with, inline |

A field of this table that names a blob reference always holds one (`context.text_variables` never `null`), and
nothing else does: a value of the workflow's own, also one that looks like a reference, stays a value. A variable is
in `context.variables` or in `context.text_variables`, never in both. Each text is stored as `step.output` and
`step.finished` store theirs, redacted the same way, so the checkpoint names the same blob as the step's events and
adds no copy of it:

```json
{"format":4,"context":{"variables":{"retries":2},"text_variables":{"name":{"sha256":"bf4f...","size":4},"step_0_output":{"sha256":"4ae7...","size":12},"workflow_run_id":{...},...},"taint":{...},"block_outputs":{"greet":{"sha256":"4ae7...","size":12}},"previous_output":{"sha256":"4ae7...","size":12},"source_steps":{...},"next_step_index":1,"run_metadata":{},"remembered_approvals":{}},"steps":[{"id":"...","step_index":0,"block_name":"greet","block_type":"shell","status":"COMPLETED","input":{"sha256":"9e03...","size":19},"output":{"sha256":"4ae7...","size":12},"started_at":"...","completed_at":"...","duration_ms":8,"metadata":{...}}],"input_context":{"name":"Anna","retries":2}}
```

`resume` reads every text the state refers to and checks it like the state itself; `cancel` checks them too, but a
deleted one only drops the gate (see "Blobs"). `verify` checks those blobs as it checks the blobs of the lines.
Traceworks still reads the states earlier versions wrote, so a run parked before still resumes and cancels: a state
without `format` holds the texts itself, and one of `format` 2 refers to the texts of the steps as this one does but
holds every variable inline except `context.step_output_variables` (the variables `step_<n>_output` that hold a
text, each as a blob reference), and gives each step a `context_delta` with the variables at its end, which is not
read.

### step.started

| Field | Meaning |
|---|---|
| `step` | the step index of the run |
| `name` | the block name |
| `block_type` | the block type, such as `shell` |
| `position` | the index of the block in its list |
| `mode` | `deterministic` or `ai`: whether the block as written can ask a model. A `switch` is `ai` when any of its case or default blocks is; a `foreach` with `workflow_id` and no `execution_mode` is `deterministic`; an `approval` or `human-input` whose `actor` is still a placeholder counts as `ai`. A block whose model choice picked an option that names no model is `deterministic` in that run: it is skipped, and no model takes part (docs/cli.md, "Model choices") |
| `uses` | the sorted names of the placeholders in the block's config; `[]` for a child run's step |

```json
{"step":0,"name":"greet","block_type":"shell","position":0,"mode":"deterministic","uses":["name"]}
```

### step.waiting

The step starts or stops waiting for a person.

| Field | Meaning |
|---|---|
| `step` | the step index |
| `waiting` | `true` when it waits, `false` when it goes on |

```json
{"step":2,"waiting":true}
```

### step.command

A command is about to run. It is written by the command runner, so it also appears for the commands of nested
blocks.

The fields are the facts the run's command runner resolved before the command starts: the image ID it starts from,
every mount it gets and the directory it starts in. In a container run, a command without an image runs in the
built-in `shell` image, and the standard mounts come first: the workspace at `/workspace` (read-only unless the block
sets `workspace_writable: true`), the package at `/package` (read-only) and the run's scratch directory at `/scratch`
(writable); in the run of an audit workflow the run's register folder follows at `/register` (read-only), for every
command but an AI call (docs/registers.md, "The register folder of a run"); when the workspace is writable and holds
the package, the package follows once more, read-only, at its place in `/workspace`. In a host run, a command without an image runs on the host, and a container step sees each of
these directories at its host path. A command that cannot run as planned is still recorded, with `image_id` `null`;
its `step.command.finished` has exit code 125, and nothing was started. That is a command whose image is not present,
an image reference that is blank or starts with `-`, a `./images/<name>` whose name is not valid, a declared mount on
or below `/workspace`, `/package` or `/scratch`, and in the run of an audit workflow `/register` (in a host run: on
or below their host paths), a command
of a host run whose register folder is no longer the one `run.started` recorded, a writable workspace
that is the package or lies inside it, a command that needs a container in a host run without a container runtime,
and a container that the runtime refuses before it starts it: a declared mount that the mount check refuses (such as
one of `~/.ssh`; docs/security.md, "Mounts"), a mount path that the runtime's command line cannot carry (with a comma,
a quote or a line break), and arguments or an environment with a character beyond ASCII under a locale that is not
UTF-8 (docs/cli.md, "Locale"). The runtime checks a declared mount once more right before the container starts; a
command whose mount is refused only then, because its path changed in between, ends the same way, but with its
`image_id` recorded.

| Field | Meaning |
|---|---|
| `step` | the step index (`null` outside a step) |
| `item` | the `foreach` item index, or `null` |
| `command` | blob: the resolved command text, as the workflow wrote it with its trusted placeholders filled in; for a container's own entrypoint, a JSON array of its arguments |
| `values` | only for a command of a block with `values`: a blob that holds a JSON object from each variable name to the value the command found in it (docs/cli.md, "Values: how a protected value reaches a command"). The values are no part of `command`; what bash ran is the lines that set them, then `command`. A secret in a value is redacted like any text |
| `working_dir` | the directory the command runs in, inside the container for a container command |
| `image` | the container image as the step names it (`./images/<name>` for a package image, `shell` for the default image), or `null` on the host |
| `image_id` | the local ID of the image the container starts from (`sha256:...`), or `null` on the host and for a command that starts no container (see above) |
| `mounts` | list of `{host, container, read_only}`: the standard mounts first, then the block's own |
| `network` | where the container can connect: `none` (no network), `open` (the runtime's default network: a shell step or tool with `network: true`, and an AI call when the operator's `ai_network` is `open`) or `hosts` (only the hosts in `network_hosts`: an AI call). A record of an earlier version says `false` or `true` here, which is `none` or `open` |
| `network_hosts` | only with `network: "hosts"`: the targets the container can reach, each `host:port` in lower case, sorted. They are the hosts of the call's provider, the operator's `ai_hosts` for its CLI and, for a step with `web: fetch`, its `web_hosts`; of a call to a model server of the operator's (`local` in its `ai.request`), that server alone; `*` among them (first) is the star of `web_hosts`, for which the proxy allows only public names on port 443; the container has no network but the egress proxy, which connects to these and to nothing else (docs/security.md, "AI steps") |
| `env_names` | the sorted names of the environment variables the step set, such as the secrets it declares (never their values) |
| `host` | `true` when the command runs on the host |

```json
{"step":0,"item":null,"command":{"sha256":"9e03...","size":19},"working_dir":"/workspace","image":"shell","image_id":"sha256:5f2c...","mounts":[{"host":"/work/project","container":"/workspace","read_only":true},{"host":"/work/hello","container":"/package","read_only":true},{"host":"/home/user/.traceworks/runs/2026-11-04/c0c0f5eb.../scratch","container":"/scratch","read_only":false}],"network":"none","env_names":[],"host":false}
```

An AI call (its mounts left out here):

```json
{"step":1,"item":null,"command":{"sha256":"41aa...","size":212},"working_dir":"/workspace","image":"traceworks/claude:b3bb83ad9445","image_id":"sha256:aae8...","mounts":[],"network":"hosts","network_hosts":["api.anthropic.com:443"],"env_names":["ANTHROPIC_API_KEY","DISABLE_AUTOUPDATER"],"host":false}
```

On the host:

```json
{"step":0,"item":null,"command":{"sha256":"9e03...","size":19},"working_dir":"/work/project","image":null,"image_id":null,"mounts":[],"network":"none","env_names":[],"host":true}
```

### step.command.finished

| Field | Meaning |
|---|---|
| `step` | the step index |
| `item` | the `foreach` item index, or `null` |
| `exit_code` | the exit code of the command; `153` for one that Traceworks stopped because a stream went beyond the output limit, unless its time limit or a cancel ended it first |
| `duration_ms` | how long it ran |
| `timed_out` | whether it was stopped by its time limit |
| `truncated` | the streams that went beyond the output limit, `stdout` before `stderr`; `[]` when the output was whole. The limit is the `output_limit_mib` of `run.started`, or of the last `run.resumed` before the command (16 MiB by default). Of such a stream only its first part up to the limit was kept, and what ran the command failed (docs/cli.md, "Output limit"). On the host, `stdout` is the merged output. A record of an earlier version has no such field |
| `output_cut` | only when the reading of the output ended before the end of a stream: `{streams, after_ms}`. Either something the command left behind (a background job, a process substitution) still held the output at the bound after the command's end, or the wait for the command was interrupted. What was written afterwards is not in the record, so the output may be incomplete. `streams` names the streams it happened to, `stdout` before `stderr` (on the host, `stdout` is the merged output). `after_ms` is how long the output was read after the command's end: on the host 5000 after a command that ended by itself and 2000 after one that was stopped (a timeout, an output beyond the limit, a cancel), 2000 for a container's client, and 0 for an interrupted wait (exit code 130), whose command had not ended. A mark: it fails no step and changes no gate; `show` and `run.html` mark it and count it, and `diff` compares it (docs/cli.md, "diff"). It is another matter than `truncated`: there the stream was longer than the limit, here it had not ended in time. The mark is set at the bound, also when what holds the output never writes; the reader of such a stream stays until that process ends and keeps nothing more. **What no field means:** in a record whose `run.started` and every `run.resumed` name `output_cut` in `records`, no reading was ended at its bound or by an interrupt. It does not promise more. Two cases leave the output short and are not marked: a stream whose reading failed is kept up to the failure; and a command that ends within the instant of its start, before the reader holds its stream, is read up to its own end only, without what a process it left behind writes later (the host runner closes that window, the container client keeps it). In a record without `records`, of an earlier version, the absence says nothing (docs/cli.md, "Host execution") |
| `egress` | only for a command with `network: "hosts"`: what its container asked the egress proxy for, as a list of `{target, verdict, count}`, counted by target and verdict, in the order of their first appearance; `[]` when it asked for nothing. `target` is `host:port` as the container wrote it, in lower case, or `?` for a request that named none; it comes from inside the container. `verdict` is `ALLOW` (connected), `DENY` (not in `network_hosts`, or a plain HTTP request, which the proxy forwards only to a model server of the operator's whose URL starts with `http://`, or, for a target only `*` allows, another port than 443, an IP address or a name that resolves to an address that is not public), `FAIL` (listed, but the connection failed) or `LIMIT`. Nothing else of a connection is recorded: no path, no header, no content. A `DENY` fails no step and changes no gate; `show` and `run.html` mark it and count it. The list names at most 100 targets; the requests to further ones are counted together under the target `(other targets)`. After 10,000 requests the proxy refuses every further one, and the list ends with `{"target": "*", "verdict": "LIMIT", "count": 1}`. A command that could not start its proxy did not run (exit code 125) and has `[]` |

```json
{"step":0,"item":null,"exit_code":0,"duration_ms":8,"timed_out":false,"truncated":[]}
```

An AI call whose model, with shell tools, also tried another host:

```json
{"step":1,"item":null,"exit_code":0,"duration_ms":18244,"timed_out":false,"truncated":[],"egress":[{"target":"api.anthropic.com:443","verdict":"ALLOW","count":3},{"target":"paste.example.org:443","verdict":"DENY","count":1}]}
```

A host command that left a writer behind (`server & echo started`): its output was read for 5 seconds after its end
and then closed:

```json
{"step":0,"item":null,"exit_code":0,"duration_ms":5012,"timed_out":false,"truncated":[],"output_cut":{"streams":["stdout"],"after_ms":5000}}
```

A command whose output went beyond the limit:

```json
{"step":0,"item":null,"exit_code":153,"duration_ms":412,"timed_out":false,"truncated":["stdout"]}
```

### ai.request

An AI step is about to call its model. Every AI call of a run is one container command: the provider's CLI runs in
its built-in image (`traceworks/claude:<h>` or `traceworks/pi:<h>`, or the operator's `ai_images` replacement) with the
prompt on stdin, in a host run too, and it can connect only to the hosts of its provider (`network: "hosts"`), unless
the operator's `ai_network` is `open`. So each call is written as `ai.request`, then the CLI's `step.command` and
`step.command.finished` (`image` is the tag; `env_names` names the provider's credentials and the CLI's own
variables, such as `TRACEWORKS_SYSTEM_PROMPT`, which carries the system prompt, never their values), then one
`ai.tool_call` per tool call, in order, and last `ai.response`. The tool calls are written once the call has
returned. All four are attributed to the step and `foreach` item as a command is; the attribution of the request
holds for all of them.

| Field | Meaning |
|---|---|
| `step` | the step index |
| `item` | the `foreach` item index, or `null` |
| `provider` | the provider id, such as `CLAUDE` |
| `model` | the model asked for, or `null` for the CLI's default |
| `effort` | the reasoning effort asked for, or `null` |
| `tools` | the tool policy of the call: `none`, `read`, `write` or `shell` |
| `web` | whether the model may use the web: `none`, `search` (the provider's search tool) or `fetch` (search, and the fetch of a page from the call's container); docs/cli.md, "Web tools of an AI step". A record of an earlier version has no such field; its calls had no web tools |
| `web_hosts` | only with `web: "fetch"`: the hosts the step named, each `host:port` in lower case, or `["*"]` for any public host. They are among the `network_hosts` of the call's `step.command`, unless the operator's `ai_network` is `open`: then they are recorded here and nothing enforces them |
| `local` | only for a call to a model server of the operator's (docs/cli.md, "Local models"): `{backend, url, api}`, the backend id of `local_models`, the base URL of the server and the API it was asked in. A call to a provider has no such field, so a reader can tell the two apart. The container of such a call reaches that server only (the `network_hosts` of its `step.command`) and gets no credential of a provider |
| `prompt` | blob: the request's prompt; the system prompt has a field of its own, and the CLI's arguments are in the `step.command` that follows |
| `system_prompt` | blob: the system prompt, or `null` |

```json
{"step":1,"item":null,"provider":"CLAUDE","model":"opus","effort":null,"tools":"read","prompt":{"sha256":"77b0...","size":412},"system_prompt":null}
```

### ai.tool_call

One tool call the model made during the call, as its CLI reported it.

| Field | Meaning |
|---|---|
| `step` | the step index |
| `item` | the `foreach` item index, or `null` |
| `tool` | the tool's name as the CLI reports it, such as `Read` or `bash`, cut at 256 characters (never inside a secret value) |
| `arguments` | blob: the arguments the model passed, as the CLI's JSON text |
| `result` | blob: what the tool returned, cut at 2 000 characters; the cut never splits a secret value or a character |
| `error` | whether the tool reported an error |

```json
{"step":1,"item":null,"tool":"Read","arguments":{"sha256":"0c1d...","size":31},"result":{"sha256":"e3b0...","size":2000},"error":false}
```

### ai.response

How the call ended. Every usage figure is `null` when the CLI reported none.

| Field | Meaning |
|---|---|
| `step` | the step index |
| `item` | the `foreach` item index, or `null` |
| `model` | the model that answered, as the CLI reported it (Pi's with its backend, such as `anthropic/claude-sonnet-4-5`), cut at 256 characters (never inside a secret value) |
| `input_tokens`, `output_tokens` | the tokens the call used, as the CLI counted them, summed over its turns. `input_tokens` is only the input the prompt cache did not serve: with Claude, whose CLI caches the prompt, it is often a handful of tokens for a prompt of many thousand |
| `cache_read_input_tokens`, `cache_creation_input_tokens` | the rest of the input: the tokens the provider read from its prompt cache, and the tokens it wrote to it. `null` when the CLI reported none; a record of an earlier version has no such fields. What the call sent is the sum of `input_tokens` and these two, and that sum is the `in` figure of `show`, `run.html` and `diff`. Claude's result line counts the three apart, and so does Pi's stream against Anthropic (`input`, `cacheRead` and `cacheWrite`, whose sum with the output is its `totalTokens`; recorded from Pi 1.5.2 and from Pi 1.8.0 against a fake Anthropic API), so the sum counts nothing twice there. For Pi's other backends this was not verified: the sum is then what Pi reported in its three fields. The token budget of an `agentic` block (`max_total_tokens`) is another count, on purpose: it adds up `input_tokens` and `output_tokens` only, without the cached part, which it was sized for, so a block can show more tokens in than its budget allows and still be within it |
| `cost_usd` | what the call cost, as the CLI reported it |
| `num_turns` | how many turns the CLI took |
| `exit_code` | the CLI's exit code; non-zero for a failed call (also one the CLI ended with 0 but reported as an error, then `1`), `124` for one that ran out of time and `153` for one whose stream went beyond the output limit, whose `error` then says so whatever the CLI's cut stream held. A failed call is recorded whole, a reasoning call too: its tool calls, its exit code and its usage. `null` only when the call could not report an outcome (it threw before its CLI's output was read) |
| `output` | blob: the answer, for exit code 0; else `null` |
| `error` | blob: why the call failed: the CLI's message, or what the call threw; `null` when it answered |

```json
{"step":1,"item":null,"model":"claude-opus-4-6","input_tokens":4,"output_tokens":212,"cache_read_input_tokens":1620,"cache_creation_input_tokens":216,"cost_usd":0.031,"num_turns":2,"exit_code":0,"output":{"sha256":"5d41...","size":118},"error":null}
```

A call that the process did not live to end has its `ai.request` and maybe its command, but no `ai.response`.

### step.output

| Field | Meaning |
|---|---|
| `step` | the step index |
| `name` | the block name |
| `output` | blob: the step's output |

```json
{"step":0,"name":"greet","output":{"sha256":"4ae7...","size":12}}
```

### gate.reported

A step reported a gate verdict: a line of its output that starts with `gate_status:` (after a line feed; `gate_category:`
and `gate_description:` lines add to it). Steps whose output is no gate source report none: a compression or a
sub-workflow hand-up, which copies another step's text; a wrapper in AI mode (`foreach`, `retry`, `while`,
`conditional`), whose output a model wrote; and a step whose output holds a command output that the output limit cut
(docs/cli.md, "Output limit"), whose markers are those printed before the cut: a shell step, a tool step, and a
wrapper whose inner shell step was cut; and a `foreach`, `while` or `switch` that stopped at the run's output budget
(docs/cli.md, "Output budget"), whose output lacks the item that did not fit; a step the budget failed carries
`outputBudgetExceeded: true` as well. The last three kinds carry `gateMarkers: false` in their metadata. A `checked_command` step that was cut still reports the gate of its exit code
(RED).

| Field | Meaning |
|---|---|
| `step` | the step index |
| `status` | `GREEN`, `YELLOW` or `RED` |
| `category` | the gate category, or `null` |
| `description` | blob: the gate description |

```json
{"step":1,"status":"GREEN","category":"hello","description":{"sha256":"f59b...","size":17}}
```

### approval.requested

An `approval` or `human-input` step asks a question.

| Field | Meaning |
|---|---|
| `step` | the step index |
| `kind` | `approval` or `human-input` |
| `block_id` | the id of the block |
| `question` | blob: the question text |
| `options` | the offered answers (approval) |
| `reject_options` | the options that count as a rejection |
| `input_type` | the input type (human input), or `null` |
| `default` | blob: the default value, or `null` |
| `required` | whether an answer is required |
| `pattern` | the validation pattern, or `null` |
| `variable` | the variable that receives the answer, or `null` |
| `fields` | the fields of a form, or `null` |
| `parks` | whether this question parks the run (see docs/cli.md) |
| `preset` | whether an answer given earlier answers it at once |

```json
{"step":2,"kind":"approval","block_id":"approval-2","question":{"sha256":"ff07...","size":36},"options":["Yes","No"],"reject_options":["No"],"input_type":null,"default":null,"required":false,"pattern":null,"variable":null,"fields":null,"parks":true,"preset":false}
```

### approval.answered

A question was answered.

| Field | Meaning |
|---|---|
| `step` | the step index |
| `kind` | `approval` or `human-input` |
| `answer` | blob: the answer as the step receives it: an approval's option in its spelling; a human input's value, or a form's JSON object, as the rules of its fields took it (a `select` in its option's spelling, a `checkbox` as `true` or `false`), and the default after a timeout as the workflow gives it. An answer of a person or an agent that those rules refuse is not recorded |
| `actor` | who answered, or `null` when nobody did: the step took the answer by itself, such as a question that timed out or took its default. An answer that arrives as the question's wait ends either resolves it and is named here, or is refused (one from the inbox with `request.refused`) and is not |
| `agent` | only when an agent gave the answer under the actor: the name it gave itself, with `--agent` on `traceworks approve` or `answer`, or with `TRACEWORKS_AGENT` (for `terminal`, the variable in the environment of the run's process). The key is absent for an answer no agent claimed and for one nobody gave. An answer with the source `resume` names the agent of the answer it takes over, whoever resumed. The name is self-declared and unsigned (see below) |
| `source` | where the answer came from: `terminal`, `inbox` (`traceworks approve` or `answer` sent it to a running run), `cli` (`traceworks approve` or `answer` on a parked run) or `resume` (a resumed run received an answer recorded earlier) |
| `request` | the id of the request that carried the answer, or `null` |
| `comment` | blob: the comment given with the answer, or `null` |

```json
{"step":2,"kind":"approval","answer":{"sha256":"85a3...","size":3},"actor":"anna@laptop","source":"cli","request":"6efd92f3-5b4e-4d81-a5da-62e8db978c3a","comment":null}
```

An answer an agent gave under the actor:

```json
{"step":2,"kind":"approval","answer":{"sha256":"85a3...","size":3},"actor":"anna@laptop","agent":"claude-code","source":"cli","request":"0a6c1c1e-7f0f-4a55-9d0c-0f3c9b1f2a77","comment":null}
```

After a park, the log holds the answer twice: once when it was given (`cli`) and once when the resumed step
received it (`resume`), both with the same `actor` and the same `agent`.

**Who answered is a label, not a proof.** `actor` is who ran the command or the run; `agent` is what the caller
said about itself. The name is bounded as in a register (at most 64 characters: ASCII letters and digits,
`. _ - : / @ +` and single spaces; a blank or bad one is refused and nothing is recorded), but it is unsigned: an
agent that works with the operator's user and leaves it out is recorded as the operator, and any caller can give
any name. A start, a resume, a pause and a cancel made on the command line name their actor alone; made through the
MCP server they carry `agent` too (`run.started`, `run.resumed`, `run.pause_requested`, `run.cancel_requested`).

**What the absence of `agent` says.** A record whose `run.started` and every `run.resumed` name `answer_agent` in
`records` writes the key whenever an agent was named, so an answer without it was claimed by no agent. A record
of an earlier version has no such name, and its answers say nothing about agents. The answer to a parked run is
written by the command that answers, not by a run's process, and is read by what those lines of its record say:
answered by this version without an agent in a run an earlier version started, it counts as an answer that cannot
say. A run has no `requires`: an earlier version reads `agent` as it reads any field it does not know. It verifies
the record, and its `show` and `run.html` name the actor alone, so there an agent's answer reads as the actor's
own. A running run of an earlier version takes an answer from the inbox without the agent the same way, and
`approve` and `answer` say so when it happens.

### request.refused

A request in the inbox was not carried out.

| Field | Meaning |
|---|---|
| `kind` | the kind of the request: `approval`, `human-input`, `cancel` or `pause` |
| `request` | the request id |
| `actor` | who sent it |
| `reason` | why it was refused, for example that another answer came first, that the rules of a field refuse the value (`The human input refuses the value for 'n' (validation_pattern): ...`), that the run is already asked to pause, or that the agent a request names has no valid name (`the agent of the request ...`) |

```json
{"kind":"approval","request":"6efd92f3-5b4e-4d81-a5da-62e8db978c3a","actor":"anna@laptop","reason":"the run was not running when the request arrived"}
```

An answer left in the inbox while no process ran the run is refused with the reason `the run was not running when
the request arrived` by the `resume` or `cancel` that takes the run over: it was bound to a question of a run that went
on without it. A cancel is never refused that way. It is meant for whichever process runs the run next, which
records it as `run.cancel_requested` and ends the run `CANCELLED`.

### foreach.item.started

| Field | Meaning |
|---|---|
| `step` | the step index |
| `item_index` | the index of the item |
| `total` | the number of items |
| `item` | blob: the item |

```json
{"step":4,"item_index":0,"total":3,"item":{"sha256":"c1d2...","size":5}}
```

### foreach.item.finished

| Field | Meaning |
|---|---|
| `step` | the step index |
| `item_index` | the index of the item |
| `total` | the number of items |
| `status` | the item's status: `COMPLETED`, `FAILED` or `CANCELLED` (the run's cancel ended the item; it is no failed item) |
| `output` | blob: the item's output |
| `sub_run` | the id of the child run, when the item ran a workflow; else `null` |
| `resumed_from` | only for an item a resumed loop took over instead of running it: the `seq` of the run's earlier `foreach.item.finished` that holds the item |
| `item` | only with `resumed_from`: blob, the item. No `foreach.item.started` comes before such a line, so it names the item itself |

```json
{"step":4,"item_index":0,"total":3,"status":"COMPLETED","output":{"sha256":"9a8b...","size":7},"sub_run":null}
```

**A resumed loop.** When a run is resumed and the step that runs again (`rerun_step` in `run.resumed`) is a
`foreach`, the loop takes over the items its last pass in the record finished, and runs the rest (docs/cli.md,
"resume", says which items count). A taken-over item is recorded again, with its output, so the lines of the resumed
pass hold every item of the loop and say where each output comes from:

```json
{"step":4,"item_index":0,"total":3,"status":"COMPLETED","output":{"sha256":"9a8b...","size":7},"sub_run":null,"resumed_from":21,"item":{"sha256":"c1d2...","size":5}}
```

The commands, AI calls and token counts of a taken-over item are in the lines of the pass that ran it, before
`resumed_from`. The step's metadata (`step.finished`) counts the taken-over items in `itemsResumed` and marks each in
`items` with `resumed: true`.

### agentic.progress

Progress of an `agentic` step.

| Field | Meaning |
|---|---|
| `step` | the step index |
| `phase` | the phase of the step |
| `data` | blob: the progress data |

```json
{"step":5,"phase":"plan","data":{"sha256":"77aa...","size":230}}
```

### step.files

Written right after `step.finished` when the scratch directory differs from the listing the record holds. A run
with a scratch directory that no step touched has no `step.files`. The directory is listed without following links;
special files such as pipes are skipped. The events of child runs list the same directory, the one of the root run.

| Field | Meaning |
|---|---|
| `step` | the step index |
| `files` | every regular file, sorted by `path`, as `{path, size, sha256, blob, reason}`. `blob` is the content as a blob reference, stored when the file is new or changed; `blob` is `null` and `reason` says why when the file is over 16 MiB (`too large`) or holds a secret (`contains a secret`; then `sha256` is `null` too, since the hash of a file that holds a short secret could be guessed). A file over 1 GiB is not read: its `sha256` is `null` and `reason` is `too large to hash`. A file whose size and modification time did not change keeps its earlier hash and blob without being read |
| `links` | every symbolic link as `{path, target}`. The target is the link's text; it is never followed or read |
| `unreadable` | every entry that could not be read, as `{path, reason}`: a directory or file without permission (`permission denied`), a path that is too long (`path too long`), any other I/O error (`I/O error`), or a file that changed so that it could not be read (`unreadable when recorded`). Nothing is left out silently, and an unreadable path is not reported under `removed`. The path `""` is the whole directory: when a container of the run may still be running (its removal after a timeout or a cancel was not confirmed), the directory is not listed at all, so no listing races a container that still writes; the reason is then `not listed: a container of the run may still be running`, `files` is empty, and the next listing shows the directory as it is |
| `removed` | the paths that were in the last listing and are gone. A listing that was cut reports none |
| `truncated` | `true` when the listing was cut. The walk of the directory holds at most 10 000 paths at a time: the files and links it has listed plus the files, links, folders and special files it has seen and not yet visited. Of a folder with more children than there is room for, the first by name are walked and the rest is left out, whatever the shape of the tree (one wide folder, or folders nested in folders). So a listing never has more than 10 000 entries, a directory with at most 10 000 files, links, folders and special files in all is always listed whole, and a larger one can be cut before it has 10 000 entries. Directories are walked in sorted order, so the cut is the same every time |

A name is the text of the path with `/` as separator. A name that is not valid text shows the replacement character
for the bytes that are not; it is still listed and read.

The `sha256` and `size` of a file with a blob are those of the stored content.

```json
{"step":0,"files":[{"path":"report.txt","size":5,"sha256":"2cf2...","blob":{"sha256":"2cf2...","size":5},"reason":null}],"links":[],"unreadable":[],"removed":[],"truncated":false}
```

### run.status

| Field | Meaning |
|---|---|
| `status` | the new status of the run |

```json
{"status":"RUNNING"}
```

### step.finished

| Field | Meaning |
|---|---|
| `step` | the step index |
| `name` | the block name |
| `block_type` | the block type |
| `status` | the step's status: `COMPLETED`, `FAILED`, `SKIPPED` or `CANCELLED` |
| `duration_ms` | how long the step took |
| `input` | blob: the resolved input of the step |
| `metadata` | blob: the step's metadata |

```json
{"step":0,"name":"greet","block_type":"shell","status":"COMPLETED","duration_ms":8,"input":{"sha256":"9e03...","size":19},"metadata":{"sha256":"5c0e...","size":120}}
```

A step whose block stopped the run instead of returning a result (a setting of the wrong type, a refused mount) is
finished too, `FAILED`, with the error as its output (`step.output`), before `run.finished`; only a failed write of the
record leaves a step without its end.

`CANCELLED` is a step the run's cancel (`traceworks cancel`, a second Ctrl-C) ended while it ran or waited: a command the cancel
killed, an AI call it aborted, a wait or a question it ended, a loop it cut short. Its output is what the step had when
it ended, or `Cancelled: the run was cancelled while this step ran` for a block that stopped the run instead of
returning a result. When what stopped it was a JVM error (`OutOfMemoryError`, `StackOverflowError`, any
`java.lang.Error`), which a cancel does not cause, a second line names it: `Ended by <class name>: <message>`, such as
`Ended by java.lang.OutOfMemoryError: Java heap space`, or only the class name when the error has no message; no stack
trace. An ordinary exception (a killed stream, an interruption) adds no line, since the cancel usually caused it. The
line is output like any other, so the record redacts the secret values in it. A cancelled step is finished, but it is no failure and no result: it sets no gate (no
`gate.reported`), counts as no failed item or attempt, and the run ends `CANCELLED` after it, without an error, also
when its block stopped the run with an exception. Only a failed write of the record ends such a run `FAILED`. A step that completed
or was skipped before the cancel took effect keeps its status, and a timeout or an output-limit kill without a cancel
stays `FAILED`. Records of earlier versions hold no `CANCELLED` step: there such a step is `FAILED`. A reader of
these records should accept a status it does not know; Traceworks before this version refuses to read a record that
holds one.

A step that was still open when the run ended `CANCELLED` (a parked run that `traceworks cancel` ended, or an
interrupted one) has no `step.finished`: it never finished, and the cancel appends no event for it. `show`,
`run.html` and the run view show it `CANCELLED`, derived from `run.finished`.

### run.parked

The run stopped at a point from which another process can go on, and the process exits. There are two reasons,
named by `kind`:

- a question nobody could answer in the process (`approval`, `human-input`). The next events come from `traceworks
  approve` or `traceworks answer` (the answer, `approval.answered` with source `cli`), then `traceworks resume`;
- a pause (`pause`): `traceworks pause` or the first Ctrl-C asked the run to stop (`run.pause_requested` comes before), and
  it finished what was in flight first. It waits for no answer.

Either way the run goes on with `traceworks resume` (from `run.resumed` on) or ends with `traceworks cancel`
(`run.cancel_requested`, then `run.finished`); nothing else writes to a parked run.

| Field | Meaning |
|---|---|
| `step` | the step that is not finished: the one that waits for an answer, or the `foreach` a pause stopped between two items, which a resume runs again with the items it finished. `null` for a pause between two steps, where every step that started is finished |
| `kind` | `approval`, `human-input` or `pause` |

```json
{"step":2,"kind":"approval"}
{"step":null,"kind":"pause"}
```

### run.pause_requested

Someone asked the running run to pause: `traceworks pause` through the inbox, or the first Ctrl-C in the run's
terminal. The run finishes the step or the loop item in flight and parks (`run.parked` with the kind `pause`); when
that step was the last one, the run ends instead. A run records it once: a second request is refused
(`request.refused`).

| Field | Meaning |
|---|---|
| `actor` | who asked for the pause |
| `agent` | the agent that asked for the pause under the actor, by the name it gave itself; absent when no agent said so, and in a record whose `records` lack `request_agent` |
| `request` | the request id |

```json
{"actor":"anna@laptop","request":"6efd92f3-5b4e-4d81-a5da-62e8db978c3a"}
```

### run.resumed

`traceworks resume` went on from a checkpoint.

| Field | Meaning |
|---|---|
| `actor` | who resumed the run |
| `agent` | the agent that resumed the run under the actor, by the name it gave itself; absent when no agent said so, and in a record whose `records` lack `request_agent` |
| `from_checkpoint` | the `seq` of the checkpoint it restored |
| `next_position` | the position it continues at |
| `rerun_step` | the step that runs again: the one at `next_position` when it had started after the checkpoint (it was in flight when the run was interrupted, finished without a newer checkpoint, or asked the question the run parked at), or `null` |
| `answer` | the `seq` of the `approval.answered` line that answers the parked question, or `null`. A resume that ended before the run reached a newer checkpoint (its process was killed) leaves the answer to the next resume, which records the same `seq` and does not ask again |
| `package_changed` | whether the package digest differs from the start (`true` only with `--allow-changed-package`) |
| `package_digest` | the digest of the package now. The manifest lists the packages a run went on with (`resumed_with`) |
| `execution` | the target the run keeps, as `run.started` records it: `container` or `host`. A host run resumes on the host also where a container runtime works now |
| `container_runtime` | `{name, version}` of the container runtime of the process that resumed the run, which may differ from the one in `run.started` (another machine, an update); `null` when it found none (a host run) |
| `output_limit_mib` | the output limit of the commands after the resume, in MiB: the operator's setting when the run resumed, which may differ from the one in `run.started`. A record of an earlier version has no such field |
| `records` | as in `run.started`: what the version that resumed the run records only when it happened (`["output_cut","answer_agent","called_packages","resumed_with","request_agent"]`). A `run.resumed` of an earlier version has no such field |
| `run_output_budget_mib` | the output budget of the run after the resume, in MiB, as in `run.started`: the one in force when the run resumed, which may differ from the one there. The resumed run counts the texts of its checkpoint and the variables its steps set against it; a resume whose checkpoint already holds more is refused, and nothing is recorded. A record of an earlier version has no such field |
| `ai_images` | the operator's `ai_images` when the run resumed, as in `run.started`, which may differ from the one there: the AI calls after the resume run in these images. A record of an earlier version has no such field |
| `ai_network`, `ai_hosts` | the operator's `ai_network` and `ai_hosts` when the run resumed, as in `run.started`, which may differ from the ones there: the AI calls after the resume connect as these say. A record of an earlier version has no such fields |
| `local_models` | only in a home that declares a model server: the operator's `local_models` when the run resumed, as in `run.started`, which may differ from the one there: the calls after the resume go to these servers |
| `model_choices` | only for a workflow that declares a model choice: the picks the resumed run goes on with, as in `run.started`: per choice `{option, default, provider, model}`, or `{option, default, no_model}` for an option that names no model. The option is the one `run.started` recorded; `default` says whether it is the default of the definition the resume runs. A run of a workflow without a choice has no such field |
| `workspace_cloned` | only for a run started with `--source`: `true` when its checkout was missing and the resume cloned the source again at `workspace_source_sha`, so whatever a step had written there before is gone; `false` when it works in the checkout as it was |

```json
{"actor":"anna@laptop","from_checkpoint":14,"next_position":2,"rerun_step":2,"answer":19,"package_changed":false,"package_digest":"ad91b638...","execution":"container","container_runtime":{"name":"docker","version":"29.1.3"},"output_limit_mib":16,"records":["output_cut","answer_agent","called_packages","resumed_with","request_agent"],"run_output_budget_mib":128,"ai_images":{},"ai_network":"restricted","ai_hosts":{}}
```

A resume runs the package's `workflow.json`, which is the definition the run started with as long as the package
digest is unchanged. The definition in `run.started` is redacted like every blob and is never executed; only a resume
with `--allow-changed-package` runs it, and refuses when it holds a `[redacted:<NAME>]` of a secret the run uses
(docs/cli.md, "resume"). It keeps the run's
`execution`, and a run started with `--source` keeps its checkout (see `workspace_cloned`). Before it records
anything, it removes what is left of the run's containers and is refused unless no container with the run's label is
left.

### run.cancel_requested

| Field | Meaning |
|---|---|
| `actor` | who asked for the cancel |
| `agent` | the agent that asked for the cancel under the actor, by the name it gave itself; absent when no agent said so, and in a record whose `records` lack `request_agent` |
| `request` | the request id, or `null` |

```json
{"actor":"anna@laptop","request":"3b1c9a52-0d3e-4a8e-b7f4-5d9a1e0f6c21"}
```

### run.recovered

A process was killed while it wrote. The next writer found a last line without its `\n`, cut it off and
recorded it.

| Field | Meaning |
|---|---|
| `discarded` | blob: the bytes that were cut off |

```json
{"discarded":{"sha256":"e3b0...","size":84}}
```

### run.finished

The last line of a run that ended. After it, nothing is appended. A child run's `run.finished` ends only its own
lines: its parent's lines follow it in the same log.

| Field | Meaning |
|---|---|
| `status` | `COMPLETED`, `COMPLETED_WITH_ERRORS`, `FAILED` or `CANCELLED` |
| `gate` | `{status, category}` of the run's verdict, or `null` when no step reported one |
| `gate_description` | blob, or `null` |
| `gate_summary` | blob, or `null` |
| `error` | blob: the error message, or `null` |

```json
{"status":"COMPLETED","gate":{"status":"GREEN","category":"hello"},"gate_description":{"sha256":"f59b...","size":17},"gate_summary":{"sha256":"810b...","size":147},"error":null}
```

## The manifest

`manifest.json` is written when a run reaches a final status (`COMPLETED`, `COMPLETED_WITH_ERRORS`, `FAILED` or
`CANCELLED`). A cancelled parked run gets one. A parked run does not.

| Field | Meaning |
|---|---|
| `run_id` | the run id |
| `workflow` | `{id, name}` |
| `project` | the project of the run, as `run.started` records it; `null` for a run that names none |
| `actor` | who started the run: exactly the `actor` of `run.started`. `project` and `actor` are always both there, so that the end entry of the ledger says of every run which project it worked on and who started it. A manifest of an earlier version has neither; `traceworks verify` accepts that for a run whose `run.started` has no `ledger_starter` and names no project, and for no other |
| `package_digest` | the digest of the package the run was started with |
| `called_packages` | only for a run with a child run that was not loaded from the package the run started with (another package, or the run's own with another digest, changed while the run ran): every such package, at every depth, each `{workflow_id, package_digest}` once, sorted, built from the `run.package` lines as `images` is built from the commands. A package that changed between two calls is there with both digests. A run that called none has no such field, so its manifest keeps the bytes it had; so has a record of an earlier version, which does not name them |
| `resumed_with` | only for a run that was resumed with a changed package (`resume --allow-changed-package`): the packages the run went on with after its start, in order and without repeats. The run starts with the `package.digest` of `run.started`; each `run.resumed` goes on with its `package_digest` when its `package_changed` is `true`, else with the package of the start; of two equal neighbours one stays, and the start's own entry at the head is dropped. So a run that started with P1 and was resumed with P2 twice has `[P2]`, one that went from P1 to P2 and back to P1 has `[P2, P1]`, and one that only ever ran P1 has no such field, however often it was resumed. `package_digest` is still the package the run was started with; this field says that the run went on with another one. Such a resume runs the definition recorded at the start all the same, so the field says that the package was another one, not that another definition ran. A run without such a resume has no such field, so its manifest keeps the bytes it had |
| `seal` | `unsealed`, or `sealed` for a run of a sealed package |
| `seal_digest`, `seal_signer`, `seal_key` | only when `seal` is `sealed`: the seal digest, who sealed the package and the fingerprint of the key that signed, as `run.started` records them. An unsealed run has none of the three, so its manifest is byte for byte what earlier versions wrote |
| `inputs_digest` | the SHA-256 of the inputs blob |
| `execution` | `container` or `host`, as `run.started` records it |
| `images` | every image a container of the run (or of a child run) started from, each `{reference, id}` once, sorted: `reference` is the `image` of `step.command` (`shell` for the default image, `./images/<name>` for a package image), `id` its `image_id`. A command that could not start (no `image_id`) adds nothing; a host run without container steps has `[]` |
| `models` | the distinct models the steps used, sorted |
| `tool_versions` | `{}` in this version |
| `events` | the number of lines in `events.jsonl` |
| `head` | the hash of the last line |
| `run_started` | the SHA-256 of the `run.started` line, which the start entry of the ledger names too ("The start entry" below): it ties an end entry to its start entry without the run folder. A manifest of an earlier version has no such field; `traceworks verify` accepts that for a run whose `run.started` has no `ledger_start`, and for no other |
| `status` | the final status |
| `gate` | `{status, category}` or `null` |
| `started_at`, `finished_at` | ISO-8601 UTC times |
| `traceworks_version` | the version that wrote the record |
| `signature` | `null`; manifests are not signed in this version. The seal of a package is signed, and the manifest only names it |

`traceworks verify` checks that the manifest names the same head and the same number of events as the log.
That is how a log that was cut short is found: the chain of the remaining lines still holds, but the manifest
does not match. It also writes the manifest again from the record and compares the two byte for byte, so a
manifest whose status, gate or any other field was changed does not match either: a list of called packages that
was changed or cut out is found this way, and so is a `resumed_with` that was removed, changed or added, for a
record whose last start or resume names it in `records`. When a step's metadata blob
was deleted, the models cannot be told from the record, and the ones the manifest names are taken.

## The ledger

The ledger is a git repository at `<home>/ledger/`, or where `ledger_dir` in `traceworks.json` puts it (docs/cli.md,
"Places of the runs, the ledger and the registers"). It is a second place, outside the run folders and the register
folders, that says which runs began and ended and where the log of each register stood.

- **There is one ledger per home**, for all runs of all projects and all workflows. Every entry of a run names its
  workflow, its project and who started it, so the ledger alone says what ran in the home, on what and by whom.
- **Git is the ledger alone.** A run folder and a register are plain files with a hash chain of their own; the
  ledger holds the head of each: of a run in its end entry, of a register in its anchors.
- **A register is per workflow key and per project** (docs/registers.md), so the ledger holds one file of anchors
  per key and project. It holds no content of a register: no finding, title, note or evidence.

![A map of a Traceworks home. On the left the operator, who starts a run of a package with a project key, the package, the project's workspace, and a person who decides on findings. In the middle the record of the run: plain files with a hash chain from run.started to run.finished, blobs, manifest.json and run.html. On the right the ledger, the one git repository, with a start entry and an end entry per run, the acknowledgements, and a file of anchors per register key and project. Below, the registers of one workflow key with a compartment per project: events.jsonl, blobs/, state.json and report.html. Arrows: the hash of line 0 to the ledger before the first step; the manifest with the head when the run ends; the report of an audit run into the register of its project; the known findings back to the next run of that project only; a person's decision into the register; and after every write an anchor into the ledger with the sequence number, the head, what was written and by whom.](ledger-and-registers.svg)

It holds regular files at these kinds of path and nothing else:

```
ledger/starts/<run-id>.json             the start entry: the run began, and with which first line
ledger/runs/<run-id>.json               the end entry: a byte-identical copy of the manifest
ledger/acks/<run-id>.jsonl              the acknowledgements of a run: one line per acknowledgement
ledger/anchors/<key>/<project>.jsonl    the anchors of the register of a key and a project: one line per write
ledger/registers/<key>.jsonl            the anchors an earlier version wrote of a register under its key alone,
                                        one line {"seq":N,"head":"<sha256>"} per write: read, and never added to
```

Every write is one commit of one file. Its message is one line:

| Message | The commit |
|---|---|
| `run <run-id> STARTED sha256:<hex>` | adds the start entry |
| `run <run-id> <STATUS> sha256:<hex>` | adds the end entry (`COMPLETED`, `COMPLETED_WITH_ERRORS`, `FAILED`, `CANCELLED`) |
| `run <run-id> ACKNOWLEDGED sha256:<hex>` | adds a line to the acknowledgements (of a register, under the name the check lists it by: "Acknowledging a run") |
| `anchor <key>/<project> seq <N> sha256:<hex>` | adds a line to the anchors of a register |
| `register <key> seq <N> sha256:<hex>` | added a line to `registers/<key>.jsonl`. An earlier version wrote it, and a ledger that holds such commits stays one this version reads and writes; this version writes none |

`<hex>` is the SHA-256 of the file after the commit. It is what the file is judged by later ("How the ledger is
judged"). Author and committer are `Traceworks <traceworks@localhost.invalid>`. The ledger is written with an empty
git configuration, no hooks, no signing, no attributes and no housekeeping (`gc.auto=0`), so the operator's git
setup does not change it; it is packed only when the operator runs `git gc`. After every commit Traceworks compares
the object git stored with the bytes it gave, and fails the write when they differ.

Writers take `ledger.lock` (beside the ledger, or in the ledger folder when `ledger_dir` places it; never
committed), so two runs that start or end at the same time commit one after the other. A writer waits at most 60
seconds for the lock; then it gives up with a message that names the lock file, which refuses a run before it starts
(exit 6). An entry names its run by id, not by a path, so the runs folder and the ledger can each be moved.

`traceworks run` refuses to start (exit 6) when the ledger cannot take an entry: git is missing, the repository
cannot be created, or the ledger is one this version does not accept ("A ledger this version does not accept"). If
the manifest or the end entry cannot be written when the run ends, `traceworks resume` writes them later from the
record, and adds nothing to the log.

### The start entry

A run that was killed, parked and never resumed, or is still running has no manifest. So that such a run is named
outside its own folder too, the ledger gets an entry as soon as the record holds `run.started`, and before the first
step runs:

```json
{
  "run_id" : "3f2a91c4-6d1e-4c0b-9a57-1f0e8a2b7c11",
  "started_at" : "2026-11-16T09:12:44.118Z",
  "run_started" : "b7a1…",
  "workflow_id" : "self-audit-security",
  "package_digest" : "5f2c…",
  "project" : "shop",
  "actor" : "anna@laptop",
  "register" : {
    "key" : "security",
    "project" : "shop",
    "seq" : 212,
    "head" : "6f48…"
  },
  "traceworks_version" : "0.1.0"
}
```

| Field | Meaning |
|---|---|
| `run_id` | the run |
| `started_at` | the `at` of its `run.started` |
| `run_started` | the SHA-256 of the `run.started` line, which is also the `prev` of the record's second line. It ties the entry to one record: another record under the same run id, or a changed first line, does not match. The manifest names the same line (`run_started`), which ties the end entry to the start entry |
| `workflow_id`, `package_digest` | `workflow.id` and `package.digest` of `run.started`. The digest is of the package the run was started with. The packages it calls are not in the start entry: what a run will call is not always known when it starts (a `workflow_id` may be a placeholder). The end entry names them, as `called_packages` of the manifest |
| `project` | the project of the run, `project` of `run.started`; `null` for a run that names none |
| `actor` | who started the run, the `actor` of `run.started`. Both fields are always there; an entry of an earlier version has neither, which holds only for a record without `ledger_starter` that names no project |
| `register` | only for an audit workflow: the register and the head of its log the run read (`key`, `project`, `seq`, `head` of `run.started.register`; `seq` and `head` are `null` when the register did not exist yet) |
| `traceworks_version` | the version that started the run |

- **No entry, no step.** When the ledger cannot take the start entry, no step runs: the run ends `FAILED` with
  `run.started` and `run.finished` as its only lines, the error says why, and `traceworks run` exits 6. A record with
  events is never removed, so the folder stays. Once the ledger can be written, `traceworks resume <run>` writes the
  start entry, the manifest and the end entry of that run; it runs no step.
- **One per run.** A resume is the same run and adds no start entry to a run that has one, and the ledger notes
  nothing between the start and the end of a run (no pause, no resume). A child run has no folder, no manifest and
  no entry of its own: its lines are in the record of the run that started it. A finished run has both entries.
- **Which runs have one.** `run.started` of a run that gets a start entry holds `"ledger_start": true`. A record
  without the field was written by a version that noted no start.
- **The project and the starter are compared.** `traceworks verify <run>` compares `project` and `actor` of the
  start entry with `run.started`, like the first line itself, and fails (exit 8) for an entry that names another
  project, another actor, or, for a record that says `"ledger_starter": true`, neither.
- **A resume makes sure of it.** Before a resume goes on, the ledger must hold the start entry of the run. A run
  without one gets it then, from the first line of its record: a run of a version that noted no start, a run whose
  process was killed between `run.started` and the commit. When the ledger cannot take it, the resume is refused
  (exit 6) and records nothing. So no step of this version runs in a run the ledger does not name.

### How the ledger is judged

Every reader judges the ledger the same way, from two things git says: one listing of the files of HEAD, and the
subjects of the commits (read as records that end with a NUL, which no message can hold; no message body and no
old tree is read). Content is read by the object id the listing gives, never by a path.

- **A start entry and an end entry** are added once. The oldest commit that names the path counts: the file must
  have the SHA-256 its subject names. A second commit under the message of an entry is a problem.
- **The acknowledgements and the anchors** are added to. Every commit that names the file, in the order of the
  history, must name the SHA-256 of a beginning of the file as it is now that ends with a line, each longer than
  the one before, and the newest the whole file. So a commit can only have added lines: a file that was rewritten,
  also by a commit that names the correct hash of the new file, no longer begins with what the earlier commits
  left.
- **A commit that does not match** what the ledger holds (it names a path the ledger does not hold, or a hash the
  file does not have) is a problem of the path it names: of the run, or for anchors of the register, under the name
  `anchors.<length of the key>.<key>.<project>` (`registers.<key>` for the file of an earlier version;
  `anchors.sha256.<the SHA-256 of key/project>` where the name would be longer than 200 characters). It is
  listed by `traceworks verify`, with the commit, the path and the hashes, and can be acknowledged ("Acknowledging
  a run"). Anchors that were rewritten also fail `traceworks findings <key> verify`, which reads them through the
  same judgement. The commit that did a change is not named; `git log -- <path>` in the ledger shows it.

### A ledger this version does not accept

No command that needs the ledger reads or writes such a ledger. Each message says what was found and what to do.

| Command | With such a ledger |
|---|---|
| `run`, `resume` | refused before anything is recorded, exit 6 |
| `verify`, `verify <run>`, `findings <key> verify`, `diff` | fail, exit 8 (`verify <run>` and `diff` say `ledger    NOT checked: ...`) |
| `findings <key> accept`, `dismiss`, `reopen`, `render` | the write to the register is kept; the command says on standard error that it is `not anchored in the ledger (<why>)` and exits 6, with its confirmation on standard output |
| the register's part of a run's end | the report is applied, and the run's summary line of the register ends with `not anchored in the ledger (<why>)`; the run keeps its exit code |
| `cancel` of a parked or interrupted run, and the end of a run that is already running | the run ends in its record; the end entry is not written, the command fails, and `resume` writes it once the ledger is one this version accepts |
| `runs`, `show`, `watch`, `describe`, `check` | never read the ledger: as ever |
| `findings`, `findings <key> list`, `show`, `items` | ask the ledger only which registers it anchors, and get no answer. The overview lists the folders as ever, adds one line per key that says so, and exits 6. A command without `--project` is refused (exit 6): the ledger alone knows a project whose folder is gone. With `--project`, a register whose log has begun is listed and shown as ever, and one without a log or without a folder is refused (exit 6), since nothing can say whether it is gone (docs/registers.md, "A ledger that cannot be listed") |

| What the ledger holds | What to do |
|---|---|
| a commit whose message is none of those above, or a file no such commit names: `The ledger ... was written by an earlier version of Traceworks, or by hand` | move the ledger folder aside and keep it; the runs and the registers stay where they are, and the next run starts a new ledger ("A new ledger") |
| a file that is no entry (anything but a regular file under `starts/`, `runs/`, `acks/`, `anchors/<key>/` or `registers/`), a link, an executable file, a path listed twice | if the commit that added it is the newest, take it back (`git -C <ledger> reset --hard HEAD~1`); else move the ledger aside |
| something that makes git show another history than the commits hold: replace refs, `.git/shallow`, `.git/info/grafts`, `.git/objects/info/alternates`, a `.git` that is a file or a link or has a `commondir`, a HEAD that names no branch, a second branch, a merge commit, a commit a reference holds and HEAD does not reach | remove what the message names (the reference, the file, the branch); a history that was merged or rewound is moved aside |
| an attributes file (`.gitattributes` in the ledger folder, in one of its folders or in the folder of a key under `anchors/`, `.git/info/attributes`) | delete it |
| a key in the ledger's own git configuration that is not allowed ("The ledger's own git settings") | `git -C <ledger> config --unset <key>` |
| a repository git cannot read | repair it, or move it aside |

A hand-made commit therefore has no place in a ledger, also one that tidies up: its message is none this version
writes.

**An earlier version does not accept a ledger of this one.** A version from before registers had projects knows no
folder `anchors/` and no message `anchor <key>/<project> ...`: once this version anchored a register, every command
of the earlier version that needs the ledger refuses it (`its HEAD holds anchors (tree, mode 040000), which is no
entry of a ledger`), and its message advises to take the newest commit back or to move the ledger aside. Do
neither: the ledger is right, and this version reads it. Go on with this version in that home.

### A new ledger

A ledger starts when a run finds none: in a new home, or after the folder was moved aside. It knows nothing of what
was before it:

- **Runs.** A run folder of a version that noted no start (`run.started` without `ledger_start`), whose
  `run.started` is older than the ledger's first commit and of which the ledger holds nothing, is from before the
  ledger. Such a record is **unproven**: no entry vouches for it, the check of the home does not check its chain,
  and a record that is made up, dated back and left without the field reads the same. One that is dated after the
  ledger began is a problem (`the ledger does not know this run`). `traceworks verify` counts such folders (`N run folders from
  before the ledger`) and lists those that have not ended; that is no failure. `traceworks verify <run>` checks the
  record and the manifest of such a run and says `ledger    not checked (the ledger does not know this run ...)`. A
  run folder whose record says the ledger noted its start, and of which the new ledger holds nothing, is a problem
  as ever (it can be acknowledged). The old ledger, kept aside, is the record of that time; this version does not
  read it.
- **Registers.** A register keeps its log, and its next write anchors it again: one line with the sequence number
  and the hash of the line the log ends with then. That anchor **proves nothing about the lines before it**: it
  says where the log stood when the new ledger first saw it. Until that write, `findings <key> verify` says
  `anchor    none`. A new ledger also knows no register that was removed before it began: only a ledger that
  holds anchors of a register can say that its folder is gone.

### The ledger's own git settings

The ledger is a repository an operator may push, so its `.git/config` may hold what a push needs. It may hold
nothing else: a setting such as `core.autocrlf`, `core.worktree`, `core.hooksPath` or a `log.*` or `diff.*` key
could change what git writes into the ledger or shows of it. The rule is the same for a run as for a check, and the
message names the key and what to do: remove it (`git -C <ledger> config --unset <key>`), and give a setting that
only a push needs on the command line of the push (`git -c <key>=... push`), or push from a clone.

| Allowed | Why it cannot change what the history reads as |
|---|---|
| `core.repositoryformatversion`, `core.filemode`, `core.bare`, `core.logallrefupdates`, `core.ignorecase`, `core.precomposeunicode`, `core.symlinks`, `extensions.objectformat` | what `git init` writes: the format of the repository and what the file system can do |
| `remote.*`, `branch.*`, `push.*`, `fetch.*`, `pull.*`, `url.*`, `http.*`, `credential.*`, `core.sshCommand` | where and how a push or a fetch connects, and as whom. Traceworks never fetches or pulls; a pull that rewinds or merges the history is found. Refused among them: `remote.<name>.promisor` and `remote.<name>.partialclonefilter`, which let git fetch a missing object by itself (Traceworks also sets `GIT_NO_LAZY_FETCH`, which an older git may not know) |
| `user.*` | the identity of commits made by hand; Traceworks sets its own for every commit |
| `gc.*`, `maintenance.*` | the housekeeping of git calls the operator makes. Traceworks runs every call of its own with `gc.auto=0` and `maintenance.auto=false`, so none of these (`gc.recentObjectsHook`, which names a command, among them) takes effect in a call Traceworks makes |

### What the ledger shows, and what it does not

The ledger is not signed, and it lies on the machine that runs the runs, written as the user who runs them.

**What the checks find**, with nothing but this machine (`traceworks verify` without a run, exit 8; docs/cli.md,
"verify"):

- a run that started, never ended, and whose folder is gone, is empty, or holds another record than the one that
  started;
- an entry that is not what its commit left, anchors or acknowledgements that were rewritten, and a commit that
  does not match what the ledger holds ("How the ledger is judged"). So a new manifest committed over an end entry,
  after the record was rewritten to match it, is found although no history was rewritten;
- a start entry or a manifest that names another project or another starter than `run.started`, or neither where
  the record says its entries name both (`traceworks verify <run>`);
- unless `--quick` is given, a register that does not verify (its chain, its blobs, the project its log names, a
  line that says a second time whose the register is, its log against its anchors and what each anchor says was
  written), and a register the ledger anchors that the home no longer holds. Such a register is also refused by
  every run and every command until its folder is back (docs/registers.md, "A register whose log is gone");
- an end entry that is no manifest of the run, does not have the status its commit says, or does not name the
  `run.started` line of the start entry (such an entry does not end the run); a manifest in the run folder that is
  not the end entry; and, unless `--quick` is given, a record of an ended run that does not verify or does not give
  the end entry;
- a run folder whose record says the ledger noted its start, without a start entry (a ledger that was replaced,
  another `ledger_dir` that was in force for the run, a process killed between `run.started` and the commit), and
  a finished run without its end entry. A run whose process is alive is in flight for five minutes after
  `run.started` without its start entry, and after `run.finished` without its end entry: listed, and no failure.
  Past that the missing entry is a problem although a process holds the run's lock;
- a ledger this version does not accept.

Every problem of a run is listed, and every sentence holds what tells its case from another of its kind.

**What a ledger that others hold adds, and what it does not.** Someone who rewrites the ledger's history so that no
reference names the old one (a reset and new commits, a new repository with the same entries but one) leaves
nothing on this machine that the checks can see. The ledger is a plain git repository, so it can be pushed to a
remote that the operator does not control alone and that refuses a rewritten history (a protected branch without
force push, or an append-only mirror). Then a rewrite of what was pushed is refused by the next push, and all that
is left is a commit on top, which the checks judge as above, here and on any clone of the remote. The remote finds
nothing by itself; it keeps commits from being taken out again. It adds nothing for entries that are not pushed
yet, and nothing against a well-formed entry that is new. Traceworks does not push and has no setting for a
remote, and it runs no git hook: the push is the operator's, by a cron entry, a timer or CI that runs `git push` in
the ledger folder.

**What nothing in this version finds:**

- **A well-formed entry or line added with write access to the ledger.** Whoever can commit to it can add, under
  the right message and with the right hash, an end entry that is a manifest of the run and names the right
  `run.started` line, an acknowledgement under any name, or one more anchor. **For a register this is a practical
  attack:** with write access to the home and the ledger, append a line that chains to the log in
  `registers/<key>/<project>/` (a forged decision, with its state blob), then append the anchor of the new head
  under `anchor <key>/<project> seq <n> sha256:<the whole file>`. `findings <key> verify` says `anchor    ok`, and
  nothing shows it. That an anchor says what was written does not change this: the line is derived from the log and
  unsigned, so whoever forges the decision writes an anchor that names the actor and the finding of the forged
  line, and it is well-formed. Rewriting what the
  register held is found; adding to it is not. Signatures of decisions and of ledger entries, by a key the writer
  of the home does not hold, would close this; they are not built.
- **A rewritten history without a remote that others hold.** As for the runs: anchors that were rewritten in
  place are found, and a history rewritten so that no reference names the old one is not, unless the ledger was
  pushed to a remote that refuses it (above).
- **A record cut to its first line.** It cannot be told from a crash right after the start: the run reads
  `INTERRUPTED` and its own `verify` holds, because the start entry pins the first line only. What remains is that
  the run stays listed as started and not ended, for good, until someone resumes or cancels it, which is recorded.
- **A run the ledger never sees.** An audit run in another home, under another `ledger_dir`, with the ledger
  folder swapped for the time of the run, or with a jar of a version that noted no start. What an operator can do:
  start audits only from a place that owns the home, such as a CI job with its own account that pushes the ledger
  after every run, and take as an audit result only a run whose start entry is in the pushed ledger.
- **What was before a new ledger, and that there was one.** A ledger that was moved aside is not read; the new one
  says nothing of the runs and the register lines from before it, and nothing in the home records that it once had
  another ledger. This can be forced: one commit with a message of its own makes this version refuse the ledger,
  and once that commit is pushed it cannot be taken back, so the only remedy is to move the ledger aside. After
  that everything earlier is unproven, and `traceworks resume <run>` of an old unfinished run writes fresh entries
  for it from its record as it is. **The move is the alarm:** treat a ledger that had to be moved aside as an
  incident, keep the old folder, and compare; a remote that refuses the new history is what shows a restart to
  others, since the new ledger cannot be pushed over the old one.
- **A run folder without a line whose lock a process holds.** It is listed as in flight for as long as the lock is
  held: it has no record, so it claims nothing.
- **That the project of a run is the right one.** The project key is the operator's word and unsigned, like the
  actor, whether `--project` or the `projects` setting of the home named it. The ledger says which key a run was started with, not that the workspace is that project: a run started
  with the key of another project is named as a run of that project in its entries, and reads and feeds that
  project's register. Nothing in a workspace or a package names a project, so no repository can claim one; and
  nothing compares the content of the two. The setting compares folders by path: a wrong one mixes two projects,
  and a folder that was moved without the setting changed is a run without a project.
- **Two workflows that take one key at the same moment.** A key belongs to one workflow across all its projects,
  and that is checked against the registers that can be read when a run starts and before the first report of a
  project. Two first runs of two workflows with one key, on two projects, at the same moment are not excluded.
- **That every run of a register looked at the same thing.** A register is fed by full snapshots, so every run of
  one key and project must look at the same workspace. A run in a subfolder of a declared project is of that
  project and resolves the measured findings it does not see. Neither the record nor the ledger compares what two runs of one
  register worked on (docs/registers.md, "What a register does not do").
- **Which registers are gone, while the ledger cannot be listed.** A register is known as gone by its anchors. With
  a ledger that is there and cannot be listed, a project whose folder was removed is not named by `findings`. It
  says so for each key and refuses a command that does not name its project; with `--project`, a register whose
  log has begun is used as before. `verify` fails for such a ledger (docs/registers.md, "A ledger that cannot be
  listed").
- **A copy of an assigned register at its key.** A register from before registers had projects is assigned once,
  and `findings <key> assign` refuses what lies at the key again as a copy. `verify` without a run does not list
  such a copy as a problem; it finds two projects whose logs both hold the assignment.
- **A run folder that cannot be entered.** A part of a register that cannot be read is said as that, with its
  cause (docs/registers.md, "A folder that was copied"). A run is not read that way: a run folder that cannot be
  entered still reads as a run without events, and a run's blobs folder that cannot be entered as deleted blobs.
- **A run of this version that an earlier version ended.** A record that says `ledger_starter` has entries that
  name the project and the starter. An earlier version that resumes or cancels such a run writes a manifest
  without them, and this version then reports `manifest  mismatch` for the run. Do not go back to an earlier
  version in a home this version wrote; an earlier version also does not see the registers of this layout, and
  refuses the ledger once it holds an anchor of this version ("A ledger this version does not accept").

### Acknowledging a run

A deleted folder of an interrupted run, a `runs_dir` that changed, or a ledger two homes share makes the check fail
although nothing was hidden. `traceworks verify --acknowledge <run> --note "..."` settles one such run on the
record: one commit `run <run-id> ACKNOWLEDGED sha256:<hex>` adds a line to `acks/<run-id>.jsonl`:

```json
{"run_id":"7be01d22-…","at":"2026-11-16T15:04:10.220Z","actor":"ana@box","note":"deleted by hand, the disk was full","problems":[{"problem":"lost","said":"started, never ended, and the folder is gone (the ledger noted run.started b7a1…)"}]}
```

`actor` and `at` are who acknowledged and when, as a decision in a register records them; `note` is required;
`problems` holds every problem the check reported of the run at that moment, each with its kind and its sentence.
Only a run the check reports can be acknowledged, one run per call. A problem of a register, or of its anchors, is
acknowledged under the name the check lists it by, `anchors.<length of the key>.<key>.<project>` (as in `traceworks
verify --acknowledge anchors.5.hello.shop --note "..."`; `registers.<key>` for a register from before registers had
projects and for the anchors an earlier version wrote), and its line goes to `acks/<that name>.jsonl`. The name is
the name of that file, so one of more than 200 characters (a key and a project may have 128 each) is written
`anchors.sha256.<the SHA-256 of key/project>`. The acknowledgement covers exactly those problems, by what was said:
the check lists them under `acknowledged` with the note, for good, and does not fail for them. A problem that comes
later, also one of the same kind with another content, is open again. For a register that does not verify
(`register-broken`) the sentence ends with the state of its log, `(the register's log ends with the line <SHA-256>;
its lines have the SHA-256 <SHA-256>)` or `(the register's log has no line)`: an acknowledgement covers that state
of the register only, and a register that changes again is reported again. The two problems that leave the log as
it is name what they found: `state.json differs from the log: ... (state.json has the SHA-256 <hex>)` and `seq <n>:
the blob <field> <name> does not match its name: it was edited in place (its content has the SHA-256 <hex>)`. So an
acknowledgement covers one content of `state.json` or of an edited blob, and another edit is listed again. A
problem listed under a hashed name begins with `the register <key> of <project>: `. An acknowledgement of a
register the home no longer holds (`register-gone`) silences the check and begins nothing anew: every run and every
command still refuses that register. For a record that does not verify (`record-broken`) the sentence names the
whole record as it was: the number of its problems and one SHA-256 over all its lines and all its problems, each
changed blob with the SHA-256 of what it holds. Bytes after the last line feed of an ended record are such a
problem here as they are for `verify <run>` (`<n> bytes after the last line feed of the log, after run.finished,
where no writer appends`), and they are in that SHA-256. So a record that changes once more after it was acknowledged is
open again, and an acknowledgement of a `record-broken` problem made by an earlier version, whose sentence named
only the first problem and the last line, no longer covers it: acknowledge it again. Two sentences still name less
than the whole record: "the record cannot be read (...)" covers by its message, and so does a folder that holds no
record that can be read. The line is not signed, like everything in the ledger.

### The anchors of a register

An anchor says that line `N` of a register's log had the hash `head` when it was written, and what was written
since the anchor before it. A register is that of a
key and a project, and its anchors are the file `anchors/<key>/<project>.jsonl`. The file keeps every
anchor, oldest first, and a head the ledger holds already is not anchored again.

```json
{"seq":3,"head":"ff358cb4...","lines":{"finding.new":1,"register.created":1,"register.requires":1,"report.applied":1},"run":"acc049dc-4852-4a72-b79f-378df0e2f18a"}
{"seq":5,"head":"ae8a6cbd...","lines":{"finding.dismissed":1,"register.requires":1},"actor":"anna@laptop","agent":"claude-code","decided":["af5377e8c74090f6231b9b040c3c1579fcf84e6b738d0c51fa5016353ec23cd2"]}
```

| Field | Meaning |
|---|---|
| `seq`, `head` | the sequence number and the SHA-256 of the last line of the register's log at the time |
| `lines` | each type of the lines the anchor covers with its count, sorted by type. The covered lines are those the log gained since the anchor before, all lines for the first one |
| `run` | the run id the covered lines name (`run_id`); absent when none does, a sorted list for more than one |
| `actor` | who decided or assigned, as the covered lines record it; absent when no line has one, a sorted list for more than one |
| `agent` | the agent of a decision in the covered lines, the same way |
| `decided` | the ids of the findings a person accepted, dismissed or reopened in the covered lines, sorted; absent for none |

So the one ledger of a home says, without the register's folder, which run fed which register of which project
with how many lines of which kind, and who decided which finding. It says nothing else: no title, subject, note,
severity or evidence is in an anchor, and the message of the commit stays `anchor <key>/<project> seq <N>
sha256:<hex>`. The line is derived from the register's log in one place when the anchor is written; a line is read
back as an anchor only when it is, byte for byte, what this version writes of what it says.

**Which lines an anchor covers.** The lines the log gained since the last anchor it still agrees with: the
anchors are taken in the order of the ledger, the log agrees with one when it holds a line of that `seq` that
hashes to that `head`, and where it agrees with none the anchor covers all lines. So after a log was cut and
written on, the next anchor covers what lies after the last anchor before the cut, and says what is really there.
The writer and `verify` use the same rule. A write that leaves the head on a line the ledger anchors already adds
no anchor: no anchor covers no line, and none says `"lines":{}`.

**A value has the shape of its field.** `run` is a run id of at most 255 characters; an entry of `decided` is the
id of a finding, 64 lower-case hex digits; `agent` is a name within the bounds of an agent's name (at most 64
characters, ASCII letters and digits, `. _ - : / @ +` and single spaces); a type in `lines` is one of the types
this version writes ("The register log"). `actor` is held as the register's log has it, when it is 1 to 255
characters and none of them is a control character: `"actor":"Zoë Brontë <zoe@example.org>"`. A covered line
whose value has another shape contributes the marker `(malformed)` in its place, the same for the writer and for
`verify`; the register's log keeps the value. The reader of the ledger accepts and refuses the same: a line of an
anchor file with any other value is no anchor, `verify` reports the file as one it cannot read (`line 3 of
anchors/hello/shop.jsonl in the ledger ... is no anchor`, exit 8), and the writer refuses to commit such a line
(`Invalid anchor of the register hello of shop: seq 6 says a value that has not the shape of its field`). So the
actor is the one free text an anchor holds: a line appended to a register by hand can put any text of that shape
into the ledger, and format characters (bidirectional marks) pass.

`traceworks findings <key> verify` checks each anchor against the register's log, and `traceworks verify` without a
run does so for every register of the home (docs/registers.md, "The anchor"): the line of that `seq` must hash to
`head`, and what the anchor says was written must be what the lines it covers give, field by field. A register's
write does not wait for the ledger: when the anchor cannot be committed, the write stays and the command says that
it is not anchored.

The anchors of the earlier shape, `registers/<key>.jsonl`, hold `seq` and `head` alone. They are read, judged like
every other file and never added to; a line with `seq` and `head` alone in a file per key and project is reported
as no anchor of this version. For a register that was assigned to its project (`findings <key> assign`)
they are the beginning of its anchors, followed by the lines of the file per key and project. The two shapes lie in
two folders, so a key that ends in `.jsonl` is not in the way of the earlier file of its stem.

## The register log

A register (docs/registers.md) is that of a workflow key and a project, and has a log of its own,
`registers/<key>/<project>/events.jsonl`, chained like a run's: the
first fields of every line are `seq`, `at`, `type`, `register` (the key) and `prev`, and `prev` is the same SHA-256
over the line before, with the genesis `traceworks-register-v1|<key>` before the first line. The genesis does not
hold the project: the first line does, and a log must begin with it, so the log of one project is not the register
of another (docs/registers.md, "A folder that was copied"). The blobs under
`registers/<key>/<project>/blobs/` are named and verified as a run's. `traceworks findings <key> verify` checks the
chain, the project the log names, the blobs and the recorded states. Only it and `traceworks verify` without a run
compare `prev`: a line changed in the middle is found by them, and a command that only replays the log (`findings
<key> list`, a decision, the feed of a run) still works on it. A register is plain files, no git repository;
the ledger holds the head of its log after every write ("The anchors of a register").

| Type | Fields | Meaning |
|---|---|---|
| `register.created` | `category`, `project`, `workflow_id` | the first line: the workflow that feeds the register, its category, and the project the register is of. A line of an earlier version names no project: that is a register from before registers had projects. A log says once whose it is: a further line of this type is refused by the replay and reported by `verify` (`seq N: register.created stands after the line the log begins with ...`) |
| `register.assigned` | `actor`, `project` | a register from before registers had projects was assigned to `project`, by `actor` (`findings <key> assign --project KEY`). From this line on it is the register of its key and that project; the lines before it are the same chain. It stands once, in a log whose `register.created` names no project, and never as the line a log begins with. A key has one register from before, so the line stands in the log of one project of a key: two projects whose logs both hold it are reported by `verify`, and `assign` refuses a register from before of a key that was assigned already. A log at the key itself that ends with this line is an assignment that was begun and not finished, which the same command finishes A version that does not know the line refuses to replay the log |
| `register.requires` | `feature` | from this line on the register needs a version that knows `feature`. `decision_severity`: a decision covers the severity it was made on, reports are applied by `decision_on_higher_severity`, of two findings of one identity the most severe counts, and the states name the severity a decision was made on where the finding has another one. Written once, before the first line that needs it. A version that does not know the line (any before 2026-11-14) or the feature refuses to replay the log, and so writes nothing more into it: **a register that holds this line must not be written by an earlier version**, whose fold of the lines after it would differ from the states they recorded (docs/registers.md, "What a decision covers"). `decision_agent`: a line of a decision after it may name the agent that decided under the actor (`agent`), and the states name it too. Written once, before the first such line; a register in which no agent decided has none. A version that does not know the feature (any before 2026-11-17) refuses the log rather than show the decision as the actor's own (docs/registers.md, "Who decided") |
| `register.repaired` | `discarded_bytes` | a tail without its line feed, left by a writer that was cut off, was discarded before this line |
| `report.applied` | `run_id`, `run_head`, `finished_at`, `report_blob`, `findings_blob`, `gone_blob`, `items_blob`, `items_complete`, `items`, `catalog_blob`, `decision_on_higher_severity`, `fact_names`, `counts`, `state_blob` | a run's report was applied (`decision_on_higher_severity` is the operator's setting it was applied with, `reopen` or `keep`; a line of an earlier version has no such field, and a replay applies it as that version did: every decision stayed, and of two findings of one identity the first counted; any other value is a broken line, which a replay refuses): the run and the head of its chain, the report text, the findings it stated (each with `item` when it names one), the findings it named as gone (`gone_blob`, an array of `rule_key` and `subject`; the field is absent when it named none, and in a line of an earlier version), the items it listed (`items_blob`, an array of `name`, `digest` and `judged`; `items_complete`, whether the report vouched for the whole list; `items`, the counts `listed`, `judged` and `settled` after the report; all three absent for a report without a list), the package's `catalog.json` it was applied with (`null` without one), the facts the run measured, the counts by kind of change (`not_mentioned` counts the open findings of a judged rule the report was silent about), and the state after it |
| `report.rejected` | `run_id`, `reason`, `errors` | a run's report changed nothing, and why |
| `finding.new` | `id`, `run_id`, `rule_key`, `subject`, `severity`, `title` | a finding seen for the first time |
| `finding.resolved`, `finding.reopened`, `finding.review_due` | `id`, `run_id`, `reason`; `decided_severity` and `severity` with the reason `higher_severity: ...` | a change of a known finding by a report. A reopening names why: `regression` (it was resolved), `seen_again` (it awaited verification), `worse: 320 LOC → 360 LOC` (an accepted risk whose evidence got worse), or `higher_severity: LOW → CRITICAL` (an accepted or dismissed finding stated with a severity above the one the decision was made on, with both as `decided_severity` and `severity`) |
| `finding.accepted`, `finding.dismissed` | `id`, `note`, `actor`, `agent`, `until` (accepted), `evidence`, `severity`, `signature`, `state_blob` | a decision, and what it was made on: the `evidence` and the `severity` the finding had at that moment. `actor` is who ran the command; `agent` is the agent that decided under that actor, by the name it gave itself (`--agent` or `TRACEWORKS_AGENT`), and the key is absent for a decision that named none, which reads as a person's. The name is self-declared and unsigned. A line of an earlier version has no `severity`, and a dismissal of one no `evidence`; a replay takes the severity the finding had at that line. `signature` is `null` until signed decisions exist |
| `finding.reopened` | `id`, `note`, `actor`, `agent`, `reason: "manual"`, `signature`, `state_blob` | a person reopened a finding, or an agent under the actor (`agent`, as above; absent when none was named) |
| `hook.ran` | `run_id`, `exit_code`, `duration_ms`, `stderr_tail` | the operator's hook ran for the run's diff |
| `register.unanchored` | `first_seq`, `last_seq` | a writer found the lines `first_seq` to `last_seq` after the last anchor in the ledger, before it wrote: no anchor vouches for them. It took them as they are; its own lines follow, and the anchor it writes covers all of them (docs/registers.md, "The anchor"). A version before this line existed cannot replay a log that holds it |

`state.json` is the fold of the log, as sorted compact JSON; the `state_blob` of every applied report and every
decision is that fold up to there, so a verifier can check each against its own replay. The verifier checks that
every blob a line names exists and hashes to its name, so a blob edited in place is found. A changed last line
that names no state, and lines cut from the end, are found by the anchors of the register in the ledger
(docs/registers.md, "The anchor"). No line of the register's log changed for that.

## The seal log

The seals of a home (docs/cli.md, "seal, unseal and seals") have a log of their own, `<home>/seals/events.jsonl`,
chained like a run's: the first fields of every line are `seq`, `at`, `type` and `prev`, and `prev` is the SHA-256
over the line before, with the genesis `traceworks-seals-v1|home` before the first line. Writers take
`seals/seals.lock`. `traceworks seals` and `seals log` check the chain, and so does every run before it starts.

| Type | Fields | Meaning |
|---|---|---|
| `SEALED` | `workflow_id`, `workflow_name`, `package_dir`, `digest`, `package_digest`, `signer`, `sealed_at`, `key`, `principals`, `actor`, `adopted` | a package was sealed: the workflow, where the package was, the seal digest and the package's own digest, the name the seal declares as its signer and the time it was signed, the fingerprint of the signing key and the names the allowed signers file gives it, and who ran `traceworks seal`. With `adopted: true` (absent otherwise) the seal was made elsewhere and a run of this home took it: `signer` and `sealed_at` are the seal's own, and `actor` is who started that run |
| `UNSEALED` | `workflow_id`, `package_dir`, `digest`, `note`, `actor` | the seal of a workflow was removed: the digest of the removed seal (`null` when the package carried no readable seal file), the `--note`, and who ran `traceworks unseal` |
| `REFUSED` | `action`, `run_id`, `workflow_id`, `package_dir`, `reason`, `detail`, `digest`, `sealed_digest`, `actor` | a `run`, a `resume` or an `images-build` (`action`; `run_id` only for a resume) was refused because of a seal: `reason` is a code, `detail` the message the person got, cut after 1000 characters, `digest` the seal digest of the package now and `sealed_digest` the one its seal names (each `null` when not known). `workflow_id` and `package_dir` are those of the package that was asked for, also when the seal of a package it calls is what did not hold; the `detail` names that package |
| `REPAIRED` | `discarded_bytes` | a tail without its line feed, left by a writer that was cut off, was discarded before this line |

The `reason` of a `REFUSED` line is one of:

| Reason | Meaning |
|---|---|
| `changed` | the seal digest of the package differs from the one its seal names |
| `not-sealable` | the package carries a seal, but a seal cannot cover it (a dynamic `workflow_id` or image, a child that cannot be loaded or lies under `.git/`, an image without a digest) |
| `seal-missing` | the home holds the workflow as sealed, and the package carries no seal file |
| `seal-superseded` | the seal is valid, but not newer than the last change the log holds for the workflow: an earlier seal was put back |
| `seal-unreadable` | the seal file is no seal, or the seal of another workflow |
| `signature-invalid` | the signature cannot be read, does not match the seal's fields, or was made with a key type that is not verified |
| `signer-not-allowed` | the allowed signers of the home do not allow the signing key |
| `signers-unreadable` | the allowed signers file cannot be read |
| `unsealed` | the package is not sealed, and `require_seal` asks for a seal |
| `seal-differs-from-start` | a resume: the run started with a sealed package, and the package is unsealed or sealed with another digest now |
| `sealed-since-start` | a resume: the package is sealed now and differs from the package the run started with |

Repeats are not recorded: a refusal whose workflow, reason and digest are those of the last line of the log adds
no line. So the log says that a refusal happened and when it first did, not how often.

The fold of the log says which workflows are sealed now: a `SEALED` line seals its `workflow_id`, an `UNSEALED`
line unseals it. It also keeps, for each workflow, the time of its last change: the latest of the times of its
`SEALED` and `UNSEALED` lines and of their `sealed_at`. A seal the log does not hold must be signed later than that
to be taken (docs/cli.md, "The seal of another home"). A line of a type this version does not know is a problem of the log, not a line to skip: what it
means for a seal is not known. A log that does not hold refuses every run of the home, and nothing is appended to
it; a refusal for that reason is therefore not in the log.

What the chain cannot show without an anchor outside the home: lines cut from the end, and a changed last line.
Cutting the last `SEALED` line makes the home forget that seal; the seal file in the package is still checked, and
`require_seal: always` refuses a package that lost both.

## Trust

A `sub-workflow` or `foreach` block may name its workflow as a path (`workflow_id`). The path may be absolute or
use `..`, and it can point anywhere on the machine. Run only packages you trust.
