# knowledge-graph-mcp

A Quarkus-based MCP (Model Context Protocol) server for working with RDF knowledge
graphs stored as human-editable Turtle files.

## Concepts

- **Graph file** — a `*.ttl` file under the data root (`kg.data.root`, default `data/`).
  Files are parsed into a rich tree that preserves comments, whitespace and ordering;
  they are never re-serialized from a semantic model. The parser supports the full
  Turtle term syntax: IRIs, prefixed names, plain/`@lang`/^^typed literals
  (single-, double- and triple-quoted), blank nodes (`[]` and `[ p o ]`), and
  collections (`( ... )`).
- **Set** — a named working collection of graph files, owned by one MCP session.
  Sessions cannot see or access each other's sets.
- Jena is used only as a read-only SPARQL engine over a model built *from* our parsed
  trees — it never parses file text itself.

## Tools

| Tool | Description |
|---|---|
| `listDatasets` | list this session's datasets |
| `loadDataset` | load a dataset from existing files (paths relative to the data root) |
| `unloadDataset` | unload a dataset from this session (files on disk untouched) |
| `listFiles` | list files of a dataset |
| `loadFile` / `unloadFile` | add an existing file to / remove a file from a dataset (disk untouched) |
| `createFile` | create a new empty Turtle file in the data root and load it |
| `removeFile` | delete a file from disk (writes a `<file>.deleted` tombstone) and unload it |
| `readFile` | read a raw Turtle file (comments/formatting visible) |
| `sparql` | SPARQL query or UPDATE against a dataset, 10s timeout, 1000-row cap; UPDATEs preserve comments/formatting via the tree mutations |
| `addTriple` | add a triple; merges into the subject's block via `;` if present, else appends |
| `removeTriple` | remove a triple; drops the block if it becomes empty |
| `formatGraph` | canonicalize a file: sort statement blocks by subject, order predicates (`a` first, then optional `predicateOrder` arg, then alphabetically), normalize whitespace, keep directives and comments |
| `addComment` | append a `#` comment line at the end of a file |
| `validateGraph` | parse a file and report statement/directive counts, or the parse error |

Deletion uses a **tombstone**: `removeFile` writes `<file>.deleted` before removing the
`.ttl`, so other sessions can tell "intentionally deleted" apart from "missing" — on
their next sync a tombstoned file is dropped from their datasets. Recreating the file
clears the tombstone.

## Concurrency & change detection

- Sidecar `<file>.lock` files give cross-process mutual exclusion; an in-process lock
  covers threads.
- Every access checks the file state (**mtime + size**): reads reload silently (never
  stale); mutations **conflict-abort** if the file changed since the set last synced —
  re-read and retry.
- Another session's write is picked up on your next read (self-heal, plus
  `notifications/resources/updated` if you subscribed); a mutation against a stale
  file always conflicts first, so you can never clobber someone else's change.
- Files are exposed as MCP resources: concrete entries in `resources/list`
  (`kg://set/<set>/<file>` per set file, visible only to the owning session) plus the
  `kg://set/{set}/file/{file}` template for reads. Clients `resources/subscribe` to a
  URI and receive `notifications/resources/updated` when the file changes.
- `notifications/resources/list_changed` is sent to a session when its sets gain files.

## Skill

The server serves an Agent Skill describing how to use it, via the
`io.modelcontextprotocol/skills` extension (`quarkus-mcp-server-skills`):
clients discover it with `skills/list` / `skills/get` and read it as a resource at
`skill://knowledge-graph/SKILL.md`.

## Build & run

```bash
/maven test        # unit tests (test.unit package)
/maven package     # builds BOTH jars side-by-side (see below)
# E2E tests (test.e2e, failsafe) spawn the packaged fast-jar over stdio and exercise
# the MCP protocol incl. the skills extension: mvn verify
java -jar target/quarkus-app/quarkus-run.jar                    # stdio MCP server (fast-jar)
java -jar target/knowledge-graph-mcp-1.0.0-SNAPSHOT-runner.jar  # same, as one self-contained fat jar
```

A single `mvn package` produces two runnable artifacts side-by-side (the Quarkus plugin
runs a second `build` pass with `quarkus.package.jar.type=uber-jar`):

- `target/quarkus-app/quarkus-run.jar` — fast-jar (default); small launcher + `lib/`
- `target/knowledge-graph-mcp-1.0.0-SNAPSHOT-runner.jar` — uber-jar (~33 MB fat jar, all-in-one)

Dev mode: `quarkus_start` (the server speaks MCP on stdio, so there is no HTTP port).

## Auto-start in pi sessions

The server is not tied to this project — it can be used from **any** pi project.
Register it as a **user-level** MCP server in `~/.pi/agent/mcp.json` so it starts
in every session, no project trust needed:

```json
{
  "mcpServers": {
    "knowledge-graph": {
      "command": "java",
      "args": ["-jar", "~/.m2/repository/com/github/t1/knowledge-graph-mcp/1.0.0-SNAPSHOT/knowledge-graph-mcp-1.0.0-SNAPSHOT-runner.jar"],
      "description": "MCP server for RDF knowledge graphs stored as Turtle files"
    }
  }
}
```

Install the fat jar into the local Maven repository first:

```bash
/maven package install   # or: mvn install -DskipTests
```

This copies `knowledge-graph-mcp-1.0.0-SNAPSHOT-runner.jar` to
`~/.m2/repository/com/github/t1/knowledge-graph-mcp/1.0.0-SNAPSHOT/`.

Alternatively, keep it project-scoped in `.pi/mcp.json` (this project's setup):

```json
{
  "mcpServers": {
    "knowledge-graph": {
      "command": "java",
      "args": ["-jar", "target/knowledge-graph-mcp-1.0.0-SNAPSHOT-runner.jar"]
    }
  }
}
```

Project-level `.pi/mcp.json` requires the project to be trusted (saved in
`~/.pi/agent/trust.json`). Verify with `pi mcp list` — it should show
`knowledge-graph: connected, 15 tools`.

## Stack

- Quarkus 4.0.2, JDK 25
- `io.quarkiverse.mcp:quarkus-mcp-server-stdio` 3.0.0.Beta1 (stdio transport; SSE/HTTP planned)
- Apache Jena 6.3.0 (`jena-arq`) for SPARQL

Guides: [Quarkus MCP server guide](https://docs.quarkiverse.io/quarkus-mcp-server/dev/index.html),
[Quarkus getting started](https://quarkus.io/guides/getting-started),
[Jena ARQ](https://jena.apache.org/documentation/query/index.html)
