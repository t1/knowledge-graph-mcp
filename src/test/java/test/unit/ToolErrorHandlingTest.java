package test.unit;

import dev.kg.mcp.DatasetRegistry;
import dev.kg.mcp.KgTools;
import dev.kg.store.GraphFileStore;
import io.quarkiverse.mcp.server.InitialRequest;
import io.quarkiverse.mcp.server.McpConnection;
import io.quarkiverse.mcp.server.McpLog;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.BDDAssertions.then;

/**
 * Unexpected tool exceptions must surface to the MCP client as a readable tool result
 * (not a bare "Internal error") and optionally in a log file — over stdio the server's
 * stderr, where the MCP framework logs tool exceptions, is discarded.
 */
class ToolErrorHandlingTest {

    @TempDir Path dir;

    private record FakeConnection(String id) implements McpConnection {
        @Override public Status status() { return Status.IN_OPERATION; }
        @Override public InitialRequest initialRequest() { return null; }
        @Override public McpLog.LogLevel logLevel() { return McpLog.LogLevel.INFO; }
        @Override public String serverName() { return "test"; }
        @Override public boolean isTransient() { return false; }
    }

    @AfterEach
    void clearProperties() {
        System.clearProperty("kg.mcp.log.enabled");
        System.clearProperty("kg.mcp.log.file");
        System.clearProperty("kg.mcp.debug");
    }

    private KgTools tools() {
        return new KgTools(new GraphFileStore(dir), new DatasetRegistry());
    }

    /** Loads a dataset with one file, then deletes the file behind the dataset's back. */
    private KgTools toolsWithVanishedFile() throws Exception {
        var file = dir.resolve("a.ttl");
        Files.writeString(file, "@prefix ex: <https://ex/> .\nex:s ex:p ex:o .\n");
        var tools = tools();
        tools.loadDataset(new FakeConnection("s1"), "work", List.of("a.ttl"));
        Files.delete(file); // no tombstone: the next sync/load hits a raw IOException
        return tools;
    }

    @Test
    void shouldReturnExceptionClassAndMessageInsteadOfInternalError() throws Exception {
        var tools = toolsWithVanishedFile();

        var result = tools.readFile(new FakeConnection("s1"), "work", "a.ttl");

        then(result).startsWith("error in readFile: java.io.UncheckedIOException");
    }

    @Test
    void shouldNotIncludeStackTraceUnlessDebugEnabled() throws Exception {
        var tools = toolsWithVanishedFile();

        var result = tools.readFile(new FakeConnection("s1"), "work", "a.ttl");

        then(result).doesNotContain("\tat ");
    }

    @Test
    void shouldIncludeStackTraceInDebugMode() throws Exception {
        System.setProperty("kg.mcp.debug", "true");
        var tools = toolsWithVanishedFile();

        var result = tools.readFile(new FakeConnection("s1"), "work", "a.ttl");

        then(result).contains("error in readFile: java.io.UncheckedIOException");
        then(result).contains("\tat ");
    }

    @Test
    void shouldAppendErrorToLogFileWhenEnabled() throws Exception {
        var logFile = dir.resolve("server.log");
        System.setProperty("kg.mcp.log.enabled", "true");
        System.setProperty("kg.mcp.log.file", logFile.toString());
        var tools = toolsWithVanishedFile();

        tools.readFile(new FakeConnection("s1"), "work", "a.ttl");

        then(logFile).exists();
        var log = Files.readString(logFile);
        then(log).contains("[readFile]");
        then(log).contains("java.io.UncheckedIOException");
        then(log).contains("\tat ");
    }

    @Test
    void shouldNotWriteLogFileWhenDisabled() throws Exception {
        var logFile = dir.resolve("server.log");
        System.setProperty("kg.mcp.log.file", logFile.toString());
        var tools = toolsWithVanishedFile();

        var result = tools.readFile(new FakeConnection("s1"), "work", "a.ttl");

        then(result).startsWith("error in readFile");
        then(logFile).doesNotExist();
    }
}
