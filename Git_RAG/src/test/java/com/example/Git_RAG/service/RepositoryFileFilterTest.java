package com.example.Git_RAG.service;

import com.example.Git_RAG.config.IndexingProperties;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RepositoryFileFilterTest {

    private final IndexingProperties properties = new IndexingProperties();
    private final RepositoryFileFilter filter = new RepositoryFileFilter(properties);

    @Test
    void allowsAllSupportedLanguages() {
        assertSupported("src/main/java/App.java", "Java");
        assertSupported("scripts/ingest.py", "Python");
        assertSupported("web/index.js", "JavaScript");
        assertSupported("web/App.jsx", "JavaScript");
        assertSupported("web/client.ts", "TypeScript");
        assertSupported("web/Page.tsx", "TypeScript");
        assertSupported("public/index.html", "HTML");
        assertSupported("styles/app.css", "CSS");
        assertSupported("config/settings.json", "JSON");
        assertSupported("pom.xml", "XML");
        assertSupported("config/app.yml", "YAML");
        assertSupported("config/app.yaml", "YAML");
        assertSupported("src/main/resources/application.properties", "Properties");
        assertSupported("README.md", "Markdown");
        assertSupported("NOTES.txt", "TXT");
    }

    @Test
    void excludesIgnoredDirectoriesSecretsGeneratedAndLargeFiles() {
        assertExcluded(".git/config");
        assertExcluded("frontend/node_modules/react/index.js");
        assertExcluded("backend/target/classes/App.java");
        assertExcluded("build/output/app.js");
        assertExcluded("frontend/dist/assets/index.js");

        assertExcluded(".env");
        assertExcluded(".env.production");
        assertExcluded("certs/private.pem");
        assertExcluded("keys/server.key");
        assertExcluded("config/credentials.json");
        assertExcluded("config/secrets.yml");
        assertExcluded("src/main/resources/application-prod.properties");

        assertExcluded("assets/app.min.js");
        assertExcluded("package-lock.json");
        assertExcluded("images/logo.png");
        assertExcluded("bin/app.jar");
        assertExcluded("../outside.java");

        assertFalse(filter.evaluate("src/BigFile.java", properties.getMaxFileSizeBytes() + 1).supported());
    }

    private void assertSupported(String path, String expectedLanguage) {
        RepositoryFileFilter.FilterDecision decision = filter.evaluate(path, 1024);
        assertTrue(decision.supported(), () -> "Expected supported for " + path);
        assertEquals(expectedLanguage, decision.language());
    }

    private void assertExcluded(String path) {
        RepositoryFileFilter.FilterDecision decision = filter.evaluate(path, 1024);
        assertFalse(decision.supported(), () -> "Expected excluded for " + path);
    }
}
