package test.e2e;

import io.quarkiverse.mcp.server.ClientCapability;
import io.quarkiverse.mcp.server.TextResourceContents;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static io.quarkiverse.mcp.server.JsonRpcErrorCodes.MISSING_REQUIRED_CLIENT_CAPABILITY;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.Files.createDirectories;
import static java.nio.file.Files.writeString;
import static org.assertj.core.api.BDDAssertions.then;

/**
 * End-to-end test over real stdio: spawns the packaged server
 * (target/quarkus-app/quarkus-run.jar) and speaks MCP from the client side,
 * the same way the tdder mcp-skills extension does (skills/list + resources/read
 * + SHA-256 verification).
 */
class SkillE2EIT {

    private static final String SKILL_URI = "skill://knowledge-graph/SKILL.md";
    private static final ClientCapability SKILLS_CAP =
            new ClientCapability("extensions", Map.of("io.modelcontextprotocol/skills", Map.of()));

    @Test
    void skillsListRejectedWithoutClientCapability() {
        try (var client = McpAssured.newStdioClient().build().connect()) {
            client.when()
                    .message(client.newRequest("skills/list"))
                    .withErrorAssert(err -> then(err.code()).isEqualTo(MISSING_REQUIRED_CLIENT_CAPABILITY))
                    .send()
                    .thenAssertResults();
        }
    }

    @Test
    void skillIsListedAndDigestVerified() {
        try (var client = McpAssured.newStdioClient()
                .setClientCapabilities(SKILLS_CAP)
                // the stdio transport writes JSON with the platform charset; force UTF-8
                // so multibyte characters survive and the manifest digest matches
                .setEnvironment(Map.of("LANG", "C.UTF-8", "LC_ALL", "C.UTF-8"))
                .build().connect()) {
            // skills/list advertises the skill with frontmatter and a sha256 manifest
            var digest = new String[1];
            client.when()
                    .message(client.newRequest("skills/list"))
                    .withAssert(response -> {
                        var skills = response.getJsonObject("result").getJsonArray("skills");
                        then(skills).hasSize(1);
                        var skill = skills.getJsonObject(0);
                        then(skill.getString("uri")).isEqualTo(SKILL_URI);
                        then(skill.getJsonObject("frontmatter").getString("name"))
                                .isEqualTo("knowledge-graph");
                        var manifest = skill.getJsonArray("resources");
                        var skillMd = manifest.stream()
                                .map(o -> (JsonObject) o)
                                .filter(r -> r.getString("uri").equals(SKILL_URI))
                                .findFirst().orElseThrow();
                        digest[0] = skillMd.getString("digest");
                        then(digest[0]).startsWith("sha256:");
                    })
                    .send()
                    .thenAssertResults();

            // resources/read returns the SKILL.md bytes matching the advertised digest
            client.when()
                    .resourcesRead(SKILL_URI, r -> {
                        var text = ((TextResourceContents) r.firstContents()).text();
                        then(text).contains("Typical workflow");
                        then("sha256:" + sha256(text)).isEqualTo(digest[0]);
                    })
                    .thenAssertResults();
        }
    }

    @Test
    void skillWorkflowAddsValueOverMcp(@TempDir Path workDir) throws Exception {
        var data = createDirectories(workDir.resolve("data"));
        writeString(data.resolve("people.ttl"), """
                @prefix p: <https://example.org/people/> .
                p:alice a p:Person .
                """);

        try (var client = McpAssured.newStdioClient()
                .setClientCapabilities(SKILLS_CAP)
                .setWorkingDirectory(workDir)
                .build().connect()) {
            // the workflow the skill prescribes: load -> query -> update -> validate
            client.when()
                    .toolsCall("loadDataset",
                            Map.of("name", "ds", "files", List.of("people.ttl")),
                            r -> then(r.isError()).isFalse())
                    .thenAssertResults();

            client.when()
                    .toolsCall("sparql",
                            Map.of("dataset", "ds", "query", "SELECT ?s WHERE { ?s a <https://example.org/people/Person> }"),
                            r -> then(r.firstContent().toString()).contains("alice"))
                    .thenAssertResults();

            client.when()
                    .toolsCall("sparql",
                            Map.of("dataset", "ds", "query",
                                    "INSERT { <https://example.org/alice> <https://example.org/name> \"Alice\" } WHERE { }"),
                            r -> then(r.firstContent().toString()).contains("+1"))
                    .thenAssertResults();

            client.when()
                    .toolsCall("validateGraph", Map.of("dataset", "ds", "file", "people.ttl"),
                            r -> then(r.isError()).isFalse())
                    .thenAssertResults();
        }
    }

    private static String sha256(String text) {
        try {
            var md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(text.getBytes(UTF_8)));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
