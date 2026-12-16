package dev.kg.mcp;

import java.nio.file.Path;

/** Receives file-change events so they can be pushed to affected MCP sessions. */
public interface ChangeSink {

    void fileChanged(Path file);
}
