package com.example.Git_RAG.service;

import com.example.Git_RAG.config.IndexingProperties;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.Set;

/**
 * Configurable filter that decides which repository directories and files are safe and supported for indexing.
 */
@Service
public class RepositoryFileFilter {

    private static final Set<String> SECRET_EXACT_NAMES = Set.of(
            ".env",
            ".npmrc",
            ".pypirc",
            ".netrc",
            ".htpasswd",
            "id_rsa",
            "id_dsa",
            "id_ecdsa",
            "id_ed25519"
    );

    private static final Set<String> SECRET_EXTENSIONS = Set.of(
            "pem", "key", "p12", "pfx", "jks", "keystore", "crt", "cer", "der", "pub"
    );

    private static final Set<String> LOCK_AND_GENERATED_NAMES = Set.of(
            "package-lock.json",
            "yarn.lock",
            "pnpm-lock.yaml",
            "composer.lock",
            "cargo.lock",
            "poetry.lock"
    );

    private static final Set<String> GENERATED_SUFFIXES = Set.of(
            ".min.js",
            ".min.css",
            ".bundle.js",
            ".bundle.css",
            ".chunk.js",
            ".js.map",
            ".css.map"
    );

    private final IndexingProperties properties;

    public RepositoryFileFilter(IndexingProperties properties) {
        this.properties = properties;
    }

    /**
     * Returns true if any segment of the directory path matches a configured excluded directory.
     */
    public boolean isExcludedDirectory(String directoryPath) {
        if (directoryPath == null || directoryPath.isBlank()) {
            return false;
        }
        String[] segments = directoryPath.split("/");
        for (String segment : segments) {
            if (isExcludedSegment(segment)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Evaluates whether a Git tree blob entry should be extracted and persisted.
     */
    public FilterDecision evaluate(String filePath, long fileSize) {
        if (filePath == null || filePath.isBlank() || filePath.contains("..")) {
            return FilterDecision.excluded("Invalid file path");
        }

        String normalizedPath = filePath.startsWith("/") ? filePath.substring(1) : filePath;
        int lastSlash = normalizedPath.lastIndexOf('/');
        if (lastSlash > 0 && isExcludedDirectory(normalizedPath.substring(0, lastSlash))) {
            return FilterDecision.excluded("Excluded directory");
        }

        String fileName = lastSlash >= 0 ? normalizedPath.substring(lastSlash + 1) : normalizedPath;
        String lowerName = fileName.toLowerCase(Locale.ROOT);

        if (isSensitiveOrGeneratedFile(lowerName)) {
            return FilterDecision.excluded("Sensitive, credential, or generated file");
        }

        if (fileSize < 0 || fileSize > properties.getMaxFileSizeBytes()) {
            return FilterDecision.excluded("File exceeds size limit");
        }

        String extension = extractExtension(lowerName);
        if (extension.isEmpty()) {
            return FilterDecision.excluded("No supported extension");
        }

        String language = properties.getSupportedExtensions().get(extension);
        if (language == null) {
            return FilterDecision.excluded("Unsupported extension");
        }

        return FilterDecision.included(fileName, extension, language);
    }

    private boolean isExcludedSegment(String segment) {
        String lower = segment.toLowerCase(Locale.ROOT);
        for (String excluded : properties.getExcludedDirectories()) {
            if (lower.equals(excluded.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private boolean isSensitiveOrGeneratedFile(String lowerName) {
        if (SECRET_EXACT_NAMES.contains(lowerName)
                || lowerName.startsWith(".env.")
                || lowerName.startsWith("id_rsa.")
                || lowerName.startsWith("id_ed25519.")) {
            return true;
        }

        if (LOCK_AND_GENERATED_NAMES.contains(lowerName)) {
            return true;
        }

        for (String suffix : GENERATED_SUFFIXES) {
            if (lowerName.endsWith(suffix)) {
                return true;
            }
        }

        String ext = extractExtension(lowerName);
        if (SECRET_EXTENSIONS.contains(ext)) {
            return true;
        }

        boolean isConfigFormat = Set.of("json", "yml", "yaml", "properties", "xml", "txt").contains(ext);
        if (isConfigFormat && (lowerName.contains("secret")
                || lowerName.contains("credential")
                || lowerName.startsWith("service-account")
                || lowerName.startsWith("application-prod"))) {
            return true;
        }

        return false;
    }

    private String extractExtension(String lowerFileName) {
        int lastDot = lowerFileName.lastIndexOf('.');
        if (lastDot <= 0 || lastDot == lowerFileName.length() - 1) {
            return "";
        }
        return lowerFileName.substring(lastDot + 1);
    }

    public record FilterDecision(
            boolean supported,
            String fileName,
            String fileExtension,
            String language,
            String reason
    ) {
        public static FilterDecision included(String fileName, String fileExtension, String language) {
            return new FilterDecision(true, fileName, fileExtension, language, null);
        }

        public static FilterDecision excluded(String reason) {
            return new FilterDecision(false, null, null, null, reason);
        }
    }
}
