package com.example.Git_RAG.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Configurable rules and limits for repository tree traversal, file filtering, and extraction.
 */
@Component
@ConfigurationProperties(prefix = "app.indexing")
@Getter
@Setter
public class IndexingProperties {

    /**
     * Maximum allowed file size in bytes (default: 512 KB).
     */
    private long maxFileSizeBytes = 524_288L;

    /**
     * Safety cap on non-recursive tree API calls when a GitHub recursive tree is truncated.
     */
    private int maxTreeRequests = 250;

    /**
     * Safety cap on maximum supported files indexed per repository run.
     */
    private int maxFilesPerRepository = 2_000;

    /**
     * Directory names excluded anywhere in the repository path.
     */
    private List<String> excludedDirectories = new ArrayList<>(List.of(
            ".git",
            "node_modules",
            "target",
            "build",
            "dist",
            ".next",
            ".nuxt",
            "out",
            "bin",
            ".gradle",
            ".idea",
            ".vscode",
            "__pycache__",
            ".venv",
            "venv"
    ));

    /**
     * Map of lowercase file extensions (without leading dot) to language display names.
     */
    private Map<String, String> supportedExtensions = new LinkedHashMap<>(Map.ofEntries(
            Map.entry("java", "Java"),
            Map.entry("py", "Python"),
            Map.entry("js", "JavaScript"),
            Map.entry("jsx", "JavaScript"),
            Map.entry("mjs", "JavaScript"),
            Map.entry("cjs", "JavaScript"),
            Map.entry("ts", "TypeScript"),
            Map.entry("tsx", "TypeScript"),
            Map.entry("html", "HTML"),
            Map.entry("htm", "HTML"),
            Map.entry("css", "CSS"),
            Map.entry("json", "JSON"),
            Map.entry("xml", "XML"),
            Map.entry("yml", "YAML"),
            Map.entry("yaml", "YAML"),
            Map.entry("properties", "Properties"),
            Map.entry("md", "Markdown"),
            Map.entry("markdown", "Markdown"),
            Map.entry("txt", "TXT")
    ));
}
