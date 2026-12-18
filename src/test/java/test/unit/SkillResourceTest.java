package test.unit;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.BDDAssertions.then;

class SkillResourceTest {

    @Test void shouldServeKnowledgeGraphSkillFromClasspath() throws Exception {
        var url = getClass().getClassLoader().getResource("skills/knowledge-graph/SKILL.md");
        then(url).as("skills/knowledge-graph/SKILL.md on the classpath").isNotNull();
        var content = new String(url.openStream().readAllBytes(), StandardCharsets.UTF_8);
        then(content).startsWith("---\n");
        then(content).contains("name: knowledge-graph");
        then(content).contains("description:");
    }
}
