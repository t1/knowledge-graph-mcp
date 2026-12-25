---
name: knowledge-graph
description: Work with RDF knowledge graphs stored as human-editable Turtle (.ttl) files — load datasets, query with SPARQL, and edit triples while comments and formatting are preserved. Use this skill whenever the task involves reading, creating, editing, querying, validating, or formatting .ttl / Turtle / RDF files.
---

# Knowledge Graph MCP

This server manages RDF knowledge graphs stored as `*.ttl` files under a data root.
Files keep their comments, whitespace and ordering — edits never re-serialize from a
semantic model.

## Concepts

- **Dataset** — a named working collection of graph files, owned by your MCP session.
  Other sessions cannot see or access your datasets.
- **Graph file** — a Turtle file; exposed as an MCP resource `kg://set/<dataset>/<file>`
  (subscribe for change notifications).
- **Remote file** — a Turtle file loaded from an `http(s)://` URL (e.g.
  <https://w3id.org/ddd-knowledge-graph/>). Read-only: it can be listed, read, validated
  and queried, but never modified.

## Tools

| Tool | Use it for |
|---|---|
| `listDatasets` / `loadDataset` / `unloadDataset` | manage this session's datasets |
| `listFiles` / `loadFile` / `unloadFile` | add or remove files of a dataset — local paths or http(s) URLs (disk/remote untouched) |
| `createFile` / `removeFile` | create a new Turtle file / delete one from disk |
| `readFile` | read raw Turtle (comments and formatting visible) |
| `sparql` | query or update a dataset |
| `addTriple` / `removeTriple` | edit a single triple in a file |
| `formatGraph` | canonicalize a file (sort blocks, order predicates, keep comments) |
| `addComment` | append a `#` comment line |
| `validateGraph` | parse a file and report statement/directive counts or the error |

## Typical workflow

1. `loadDataset` with the files to work on
2. `sparql` SELECT to explore; `listFiles` / `readFile` to inspect raw files
3. edit with `addTriple` / `removeTriple`, or pattern-based changes with a SPARQL UPDATE
4. `formatGraph` to canonicalize, `validateGraph` to check

## SPARQL

- SELECT / ASK / CONSTRUCT / DESCRIBE and UPDATE are all supported.
- Limits: 10s query timeout, 1000-row cap on results.
- UPDATEs are applied to the files through the formatting-preserving edits, so
  comments and layout survive.

## Conflicts

If a file changed on disk since your dataset last saw it, a mutation returns
`CONFLICT: ...` — this is recoverable: re-read the file and retry the mutation.
