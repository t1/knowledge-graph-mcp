package dev.kg.mcp;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;

/**
 * Server-side error log for tool failures. The server runs over stdio, so its stderr
 * (where the MCP framework logs tool exceptions) is discarded by the client and the
 * caller only sees a bare "Internal error". Unexpected tool exceptions are therefore
 * also returned to the caller as the tool result (see {@code KgTools#guard}) and can be
 * appended to a log file on disk.
 *
 * <p>File logging is off by default and enabled with {@code KG_MCP_LOG_ENABLED=true}
 * (or the {@code kg.mcp.log.enabled} system property); the file defaults to
 * {@code ~/.knowledge-graph-mcp/server.log} and can be moved with {@code KG_MCP_LOG_FILE}
 * (or {@code kg.mcp.log.file}). Set {@code KG_MCP_DEBUG=true} (or {@code kg.mcp.debug})
 * to also include the stack trace in the tool result itself.
 */
public final class KgErrorLog {

    private KgErrorLog() {
    }

    static boolean enabled() {
        return flag("KG_MCP_LOG_ENABLED", "kg.mcp.log.enabled");
    }

    static boolean debug() {
        return flag("KG_MCP_DEBUG", "kg.mcp.debug");
    }

    private static boolean flag(String env, String property) {
        var value = System.getProperty(property);
        if (value == null) value = System.getenv(env);
        return value != null && (value.equalsIgnoreCase("true") || value.equals("1"));
    }

    private static Path logFile() {
        var value = System.getProperty("kg.mcp.log.file");
        if (value == null) value = System.getenv("KG_MCP_LOG_FILE");
        if (value != null && !value.isBlank()) return Path.of(value);
        return Path.of(System.getProperty("user.home"), ".knowledge-graph-mcp", "server.log");
    }

    /**
     * Appends the failure to the log file. Best effort only — logging must never mask
     * the original error or break the tool call.
     */
    public static synchronized void log(String tool, Throwable t) {
        if (!enabled()) return;
        try {
            var file = logFile();
            Files.createDirectories(file.getParent());
            Files.writeString(file,
                    Instant.now() + " [" + tool + "] " + t.getClass().getName()
                            + (t.getMessage() != null ? ": " + t.getMessage() : "") + "\n"
                            + stackTrace(t) + "\n",
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException | RuntimeException ignored) {
            // never let logging break the tool call
        }
    }

    public static String stackTrace(Throwable t) {
        var out = new StringWriter();
        t.printStackTrace(new PrintWriter(out));
        return out.toString();
    }
}
