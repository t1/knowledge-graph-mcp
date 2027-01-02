# knowledge-graph-mcp

A Quarkus-based MCP (Model Context Protocol) server for working with RDF knowledge
graphs stored as human-editable Turtle files.

## Concepts

- **Graph file** — a `*.ttl` file; relative paths resolve against the data root (`kg.data.root`, default: the server's working directory `.`) — you decide where files live.
  Files are parsed into a rich tree that preserves comments, whitespace and ordering;
  they are never re-serialized from a semantic model. The parser supports the full
  Turtle term syntax: IRIs, prefixed names, plain/`@lang`/^^typed literals
  (single-, double- and triple-quoted), boolean and numeric literals
  (`true`/`false`, `42`, `3.14`, `1e3`), blank nodes (`[]` and `[ p o ]`), and
  collections (`( ... )`).
- **Knowledge graph (kg)** — a named working collection of graph files loaded into
  memory, owned by one MCP session. Sessions cannot see or access each other's kgs.
  (Internally a kg wraps a Jena `Dataset`, but that term is only used at the Jena
  boundary — the MCP surface speaks "kg" throughout.)
- **Remote file** — a graph loaded from an `http(s)://` URL (e.g. the TTL files at
  <https://w3id.org/ddd-knowledge-graph/>). Fetched once at load time via `HttpClient`
  and kept as a read-only snapshot: it participates in `readFile`/`listFiles`/`sparql`/
  `validateGraph`, but all mutating tools (`addTriple`, `removeTriple`, `formatGraph`,
  `addComment`, `removeFile`) reject it with a `read-only` message. Requests send
  `Accept: text/turtle` (content-negotiating servers redirect to the file); if the URL
  returns an HTML landing page instead (e.g. <https://w3id.org/ddd-knowledge-graph/>),
  its Turtle links are followed — `<link rel="alternate" type="text/turtle">` first,
  otherwise `<a href="*.ttl">` anchors. `owl:imports` in fetched documents are followed
  recursively as well; everything is cycle-safe via a visited set. Loads are guarded
  by two limits, both exposed as optional args on `loadKg`/`loadFile`: at most
  `maxRemoteFiles` (default 100) resources per URL including transitive imports and
  HTML links, and at most `maxRemoteFileBytes` (default 10 MB) per fetched response
  (checked against Content-Length and enforced while streaming).
- Jena is used only as a read-only SPARQL engine over a model built *from* our parsed
  trees — it never parses file text itself.

## Tools

| Tool | Description |
|---|---|
| `listKgs` | list this session's knowledge graphs |
| `loadKg` | load a kg from existing files (paths relative to the data root; absolute and `../`-style paths also work; missing files are reported as `no such file: ...`), or http(s) URLs for read-only remote files (`owl:imports` followed recursively); optional `maxRemoteFiles` (default 100) and `maxRemoteFileBytes` (default 10 MB) guard remote fetches |
| `unloadKg` | unload a kg from this session (files on disk untouched) |
| `loadManifest` / `saveManifest` | load all kgs from / save this session's kgs to a `knowledge-graph.yaml` manifest (`knowledge-graphs.<name>.files: [...]`; default: `knowledge-graph.yaml` in the working directory; must never be a `.ttl` file) |
| `listFiles` | list files of a kg (local paths and remote URLs) |
| `loadFile` / `unloadFile` | add an existing file or remote URL to / remove it from a kg (disk/remote untouched) |
| `createFile` | create a new empty Turtle file (relative to the data root) and load it |
| `removeFile` | delete a file from disk (writes a `<file>.deleted` tombstone) and unload it |
| `readFile` | read a raw Turtle file by relative path or remote URL (comments/formatting visible) |
| `sparql` | SPARQL query or UPDATE against a kg, 10s timeout, 1000-row cap; UPDATEs preserve comments/formatting via the tree mutations |
| `addTriple` | add a triple; merges into the subject's block via `;` if present, else appends |
| `removeTriple` | remove a triple; drops the block if it becomes empty |
| `formatGraph` | canonicalize a file: sort statement blocks by subject, order predicates (`a` first, then optional `predicateOrder` arg, then alphabetically), normalize whitespace, keep directives and comments |
| `addComment` | append a `#` comment line at the end of a file |
| `validateGraph` | parse a file and report statement/directive counts, or the parse error |

Deletion uses a **tombstone**: `removeFile` writes `<file>.deleted` before removing the
`.ttl`, so other sessions can tell "intentionally deleted" apart from "missing" — on
their next sync a tombstoned file is dropped from their kgs. Recreating the file
clears the tombstone.

## Manifests

A project can list the kgs to load in `knowledge-graph.yaml` (in the server's working
directory by default):

```yaml
knowledge-graphs:
  domain:
    files:
      - ontology.ttl
      - ../shared/vocab.ttl        # external files are loaded in place, never copied in
      - https://w3id.org/ddd-knowledge-graph/
```

`loadManifest` turns each entry into a loaded kg — file paths in the manifest are
resolved **relative to the manifest's own location** (absolute paths, `../` and
`http(s)://` URLs also work); an already-loaded kg is an error
for that entry — `unloadKg` first to reload — while the other entries still load;
`saveManifest` writes the session's current kgs back in the same format, with paths
relativized against the manifest's directory. Each kg
entry is a mapping with a `files` list, so further
per-kg details can be added later without a format change. The manifest itself must
never be a `.ttl` file. The codec (`dev.kg.manifest.KgManifestCodec`) is strict about
the nested shape and rejects the old bare-list style.

## Concurrency & change detection

- Sidecar `<file>.lock` files give cross-process mutual exclusion; an in-process lock
  covers threads.
- Every access checks the file state (**mtime + size**): reads reload silently (never
  stale); mutations **conflict-abort** if the file changed since the kg last synced —
  re-read and retry.
- Another session's write is picked up on your next read (self-heal, plus
  `notifications/resources/updated` if you subscribed); a mutation against a stale
  file always conflicts first, so you can never clobber someone else's change.
- Files are exposed as MCP resources: concrete entries in `resources/list`
  (`kg://<kg>/file/<file>` per kg file, visible only to the owning session) plus the
  `kg://{kg}/file/{file}` template for reads. Clients `resources/subscribe` to a
  URI and receive `notifications/resources/updated` when the file changes.
- `notifications/resources/list_changed` is sent to a session when its kgs gain files.

## Error reporting

The server runs over stdio, so its stderr — where the MCP framework logs tool
exceptions — is discarded and an unhandled tool error would surface to the client as a
bare `Internal error`. Instead, every tool wraps its body in a guard that returns the
exception class + message as the tool result, e.g.
`error in addComment: java.io.UncheckedIOException: ...`.

- `KG_MCP_DEBUG=true` — also include the full stack trace in the tool result.
- `KG_MCP_LOG_ENABLED=true` — additionally append server-side errors (with stack trace)
  to `~/.knowledge-graph-mcp/server.log` (override the path with `KG_MCP_LOG_FILE`).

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

Note: the stdio transport writes JSON through `System.out`, whose charset follows the
platform locale, so run in a UTF-8 locale (the sandbox image sets `LANG`/`LC_ALL=C.UTF-8`);
under `LANG=C` multibyte characters (e.g. em-dashes in SKILL.md) would be mangled and
skill manifest digests would not match.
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
`knowledge-graph: connected, 17 tools`.

## Stack

- Quarkus 4.0.2, JDK 25
- `io.quarkiverse.mcp:quarkus-mcp-server-stdio` 3.0.0.Beta1 (stdio transport; SSE/HTTP planned)
- Apache Jena 6.4.0 (`jena-arq`) for SPARQL
- snakeyaml (Quarkus BOM managed) for `knowledge-graph.yaml` manifests

Guides: [Quarkus MCP server guide](https://docs.quarkiverse.io/quarkus-mcp-server/dev/index.html),
[Quarkus getting started](https://quarkus.io/guides/getting-started),
[Jena ARQ](https://jena.apache.org/documentation/query/index.html)
