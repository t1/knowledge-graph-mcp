package test.e2e;

import io.quarkiverse.mcp.server.test.McpAssured;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static java.nio.file.Files.createDirectories;
import static java.nio.file.Files.writeString;
import static org.assertj.core.api.BDDAssertions.then;

/**
 * End-to-end over real stdio: a tool that throws must not surface as a bare
 * "Internal error" — the client gets the exception class + message in the tool result.
 */
class ToolErrorE2EIT {

    @Test
    void toolFailuresAreDescriptiveNotBareInternalError(@TempDir Path workDir) throws Exception {
        var data = createDirectories(workDir.resolve("data"));
        writeString(data.resolve("people.ttl"), """
                @prefix p: <https://example.org/people/> .
                p:alice a p:Person .
                """);

        try (var client = McpAssured.newStdioClient()
                .setWorkingDirectory(workDir)
                .build().connect()) {
            client.when()
                    .toolsCall("loadDataset",
                            Map.of("name", "ds", "files", List.of("people.ttl")),
                            r -> then(r.isError()).isFalse())
                    .thenAssertResults();

            // the reported repro: addComment / removeFile used to fail with a bare "Internal error"
            var calls = List.<Map.Entry<String, Map<String, Object>>>of(
                    Map.entry("createFile", Map.of("dataset", "ds", "file", "new.ttl")),
                    Map.entry("addComment", Map.of("dataset", "ds", "file", "new.ttl", "comment", "a note")),
                    Map.entry("removeFile", Map.of("dataset", "ds", "file", "new.ttl")));
            for (var call : calls) {
                client.when()
                        .toolsCall(call.getKey(), call.getValue(), r -> {
                            var text = r.firstContent().toString();
                            then(text).as("tool %s must not surface a bare Internal error", call.getKey())
                                    .doesNotContain("Internal error");
                            if (r.isError() || text.startsWith("error in ")) {
                                then(text).as("tool %s failure must name the exception", call.getKey())
                                        .containsPattern("error in " + call.getKey() + ": [\\w.$]+");
                            }
                        })
                        .thenAssertResults();
            }
        }
    }
}
