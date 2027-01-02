---
name: knowledge-graph
description: Use this skill for anything about the contents of RDF/Turtle knowledge graphs, normally stored in `.ttl` files, not just when reading or editing such files. That includes answering natural-language questions over the graph. Never read, grep, etc., or even write those files directly; there are tools for those things in here, taking much of the risk and burden.
---

# Knowledge Graph MCP

This server manages RDF knowledge graphs stored as `*.ttl` files. Relative paths in
the tools resolve against the server's working directory (the `kg.data.root` config,
default `.`) — decide yourself where graph files live; absolute and `../`-style paths
work too. Files keep their comments, whitespace and ordering — edits never
re-serialize from a semantic model.

## Concepts

- **Knowledge graph (kg)** — a named working collection of graph files loaded into
  memory, owned by your MCP session. Other sessions cannot see or access your kgs.
- **Graph file** — a Turtle file; exposed as an MCP resource `kg://<kg>/file/<file>`
  (subscribe for change notifications).
- **Remote file** — a Turtle file loaded from an `http(s)://` URL (e.g.
  <https://w3id.org/ddd-knowledge-graph/>). Read-only: it can be listed, read, validated
  and queried, but never modified.

## External files and manifests

- **Never copy external `.ttl` files into the project or the data root.** Load them in
  place with `loadFile` / `loadKg` — absolute and `../`-style paths work, and
  `http(s)://` URLs load remote files read-only. Disk and remote sources stay untouched.
- A project can keep a **manifest**, `knowledge-graph.yaml`, listing the kgs to load:
  ```yaml
  knowledge-graphs:
    domain:
      files:
        - data/ontology.ttl
        - ../shared/vocab.ttl
        - https://w3id.org/ddd-knowledge-graph/
  ```

  The manifest is a plain convention file, never a `.ttl` file, so these tools never
  touch it. File paths inside it are **relative to the manifest's own location**
  (absolute paths, `../` and `http(s)://` URLs also work). `loadManifest` loads every
  entry (default file: `knowledge-graph.yaml` in
  the working directory — an already-loaded kg is an error for that entry, other
  entries still load); `saveManifest` writes this session's kgs in the same format.
  Each kg entry is a mapping with a `files` list, so further per-kg details can be
  added later without a format change.

## Tools

| Tool | Use it for |
|---|---|
| `listKgs` / `loadKg` / `unloadKg` | manage this session's knowledge graphs |
| `loadManifest` / `saveManifest` | load all kgs from / save this session's kgs to a `knowledge-graph.yaml` manifest |
| `listFiles` / `loadFile` / `unloadFile` | add or remove files of a kg — local paths or http(s) URLs (disk/remote untouched) |
| `createFile` / `removeFile` | create a new Turtle file / delete one from disk |
| `readFile` | read raw Turtle (comments and formatting visible) |
| `sparql` | query or update a kg |
| `addTriple` / `removeTriple` | edit a single triple in a file |
| `formatGraph` | canonicalize a file (sort blocks, order predicates, keep comments) |
| `addComment` | append a `#` comment line |
| `validateGraph` | parse a file and report statement/directive counts or the error |

## Typical workflow

1. `loadManifest` (if the project has a `knowledge-graph.yaml`), else `loadKg` with the files to work on
   (paths relative to the working directory)
2. `sparql` SELECT to explore; `listFiles` / `readFile` to inspect raw files
3. edit with `addTriple` / `removeTriple`, or pattern-based changes with a SPARQL UPDATE
4. `formatGraph` to canonicalize, `validateGraph` to check

## SPARQL

- SELECT / ASK / CONSTRUCT / DESCRIBE and UPDATE are all supported.
- Limits: 10s query timeout, 1000-row cap on results.
- UPDATEs are applied to the files through the formatting-preserving edits, so
  comments and layout survive.

## Conflicts

If a file changed on disk since your kg last saw it, a mutation returns
`CONFLICT: ...` — this is recoverable: re-read the file and retry the mutation.
