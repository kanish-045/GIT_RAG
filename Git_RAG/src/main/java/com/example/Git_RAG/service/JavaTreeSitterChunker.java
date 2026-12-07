package com.example.Git_RAG.service;

import com.example.Git_RAG.config.ChunkingProperties;
import com.example.Git_RAG.dto.CodeChunkCandidate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.treesitter.TSInputEncoding;
import org.treesitter.TSLanguage;
import org.treesitter.TSNode;
import org.treesitter.TSParser;
import org.treesitter.TSReader;
import org.treesitter.TSTree;
import org.treesitter.TreeSitterJava;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Extracts semantic Java code chunks (types, methods, constructors, nested types)
 * using Tree-sitter with UTF-8 byte-safe source slicing.
 */
@Service
public class JavaTreeSitterChunker {

    private static final Map<String, String> TYPE_NODE_TO_CHUNK_TYPE = Map.of(
            "class_declaration", "CLASS_HEADER",
            "interface_declaration", "INTERFACE_HEADER",
            "enum_declaration", "ENUM_HEADER",
            "record_declaration", "RECORD_HEADER",
            "annotation_type_declaration", "ANNOTATION_HEADER"
    );

    private static final Set<String> METHOD_AND_CTOR_TYPES = Set.of(
            "method_declaration",
            "constructor_declaration",
            "compact_constructor_declaration"
    );

    private static final Set<String> COMMENT_TYPES = Set.of(
            "line_comment",
            "block_comment"
    );

    private static final Logger log = LoggerFactory.getLogger(JavaTreeSitterChunker.class);

    static {
        ensureSameFilesystemLibStore();
    }

    private volatile TSLanguage javaLanguage;
    private volatile boolean nativeUnavailable;
    private final ChunkingProperties properties;
    private final FallbackLineChunker fallbackLineChunker;

    public JavaTreeSitterChunker(
            ChunkingProperties properties,
            FallbackLineChunker fallbackLineChunker
    ) {
        this.properties = properties;
        this.fallbackLineChunker = fallbackLineChunker;
    }

    /**
     * Parses Java source into semantic AST chunks, falling back to line-window chunking
     * if parsing fails or produces syntax errors.
     */
    public List<CodeChunkCandidate> chunk(
            String filePath,
            String githubBlobSha,
            String source
    ) {
        if (source == null || source.isBlank()) {
            return List.of();
        }

        byte[] utf8Bytes = source.getBytes(StandardCharsets.UTF_8);
        TSTree tree;
        try {
            tree = parseUtf8(utf8Bytes);
        } catch (LinkageError | RuntimeException ex) {
            log.warn("Tree-sitter native parsing unavailable for {}; falling back to line chunking: {}",
                    filePath, ex.getMessage());
            return fallbackLineChunker.chunkFile(filePath, "Java", githubBlobSha, source);
        }
        if (tree == null) {
            return fallbackLineChunker.chunkFile(filePath, "Java", githubBlobSha, source);
        }

        TSNode root = tree.getRootNode();
        if (root == null || root.isNull() || root.hasError()) {
            return fallbackLineChunker.chunkFile(filePath, "Java", githubBlobSha, source);
        }

        String packageAndImportContext = extractPackageAndImports(root, utf8Bytes);
        List<CodeChunkCandidate> collected = new ArrayList<>();

        int childCount = root.getNamedChildCount();
        PendingComment pendingComment = null;

        for (int i = 0; i < childCount; i++) {
            TSNode child = root.getNamedChild(i);
            String type = child.getType();

            if (COMMENT_TYPES.contains(type)) {
                pendingComment = accumulateComment(pendingComment, child);
                continue;
            }

            if (TYPE_NODE_TO_CHUNK_TYPE.containsKey(type)) {
                extractTypeDeclaration(
                        child,
                        pendingComment,
                        "",
                        packageAndImportContext,
                        filePath,
                        githubBlobSha,
                        utf8Bytes,
                        collected
                );
                pendingComment = null;
            } else {
                pendingComment = null;
            }
        }

        if (collected.isEmpty()) {
            return fallbackLineChunker.chunkFile(filePath, "Java", githubBlobSha, source);
        }

        return reindex(collected);
    }

    /**
     * Creates a fresh {@link TSParser} per parsing invocation because {@link TSParser} is not thread-safe.
     */
    protected TSParser createParser() {
        TSLanguage language = getOrLoadJavaLanguage();
        TSParser parser = new TSParser();
        if (!parser.setLanguage(language)) {
            throw new IllegalStateException("Failed to initialize TreeSitterJava language on TSParser.");
        }
        return parser;
    }

    private TSLanguage getOrLoadJavaLanguage() {
        if (nativeUnavailable) {
            throw new IllegalStateException("Tree-sitter native library previously failed to load.");
        }
        TSLanguage cached = this.javaLanguage;
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            if (this.javaLanguage == null) {
                ensureSameFilesystemLibStore();
                try {
                    this.javaLanguage = new TreeSitterJava();
                } catch (LinkageError ex) {
                    this.nativeUnavailable = true;
                    throw ex;
                }
            }
            return this.javaLanguage;
        }
    }

    /**
     * Tree-sitter's NativeUtils creates temp libraries in java.io.tmpdir (/tmp tmpfs on Linux)
     * and renames them into tree-sitter-lib (default user.home/.tree-sitter). Keeping both on
     * the same filesystem avoids cross-device rename failures on Linux/WSL2.
     */
    private static void ensureSameFilesystemLibStore() {
        if (System.getProperty("tree-sitter-lib") == null) {
            String tmpDir = System.getProperty("java.io.tmpdir");
            if (tmpDir != null && !tmpDir.isBlank()) {
                System.setProperty(
                        "tree-sitter-lib",
                        Path.of(tmpDir, "git-rag-tree-sitter").toString()
                );
            }
        }
    }

    private TSTree parseUtf8(byte[] utf8Bytes) {
        TSParser parser = createParser();
        byte[] buffer = new byte[Math.min(4096, Math.max(1, utf8Bytes.length))];
        TSReader reader = (buf, offset, point) -> {
            if (offset >= utf8Bytes.length) {
                return 0;
            }
            int len = Math.min(buf.length, utf8Bytes.length - offset);
            System.arraycopy(utf8Bytes, offset, buf, 0, len);
            return len;
        };
        return parser.parse(buffer, null, reader, TSInputEncoding.TSInputEncodingUTF8);
    }

    private void extractTypeDeclaration(
            TSNode typeNode,
            PendingComment leadingComment,
            String enclosingTypeName,
            String contextHeader,
            String filePath,
            String githubBlobSha,
            byte[] utf8Bytes,
            List<CodeChunkCandidate> out
    ) {
        String simpleName = extractIdentifier(typeNode, utf8Bytes, "AnonymousType");
        String qualifiedName = enclosingTypeName.isEmpty()
                ? simpleName
                : enclosingTypeName + "." + simpleName;

        String chunkType = TYPE_NODE_TO_CHUNK_TYPE.get(typeNode.getType());
        TSNode bodyNode = typeNode.getChildByFieldName("body");

        int headerStartByte = leadingComment != null ? leadingComment.startByte() : typeNode.getStartByte();
        int headerStartLine = leadingComment != null
                ? leadingComment.startLine()
                : typeNode.getStartPoint().getRow() + 1;

        List<TSNode> memberNodes = collectBodyMembers(bodyNode);
        String headerBody = buildTypeHeaderText(typeNode, bodyNode, headerStartByte, memberNodes, utf8Bytes);
        int headerEndLine = computeHeaderEndLine(typeNode, bodyNode, memberNodes);

        emitChunkWithSplitIfNeeded(
                filePath,
                chunkType,
                qualifiedName,
                headerStartLine,
                headerEndLine,
                contextHeader,
                headerBody,
                githubBlobSha,
                out
        );

        PendingComment memberComment = null;
        for (TSNode member : memberNodes) {
            String memberType = member.getType();
            if (COMMENT_TYPES.contains(memberType)) {
                memberComment = accumulateComment(memberComment, member);
                continue;
            }

            if (METHOD_AND_CTOR_TYPES.contains(memberType)) {
                String memberKind = "method_declaration".equals(memberType) ? "METHOD" : "CONSTRUCTOR";
                String memberName = extractIdentifier(member, utf8Bytes, simpleName);
                String memberSymbol = qualifiedName + "." + memberName;

                int startByte = memberComment != null ? memberComment.startByte() : member.getStartByte();
                int startLine = memberComment != null
                        ? memberComment.startLine()
                        : member.getStartPoint().getRow() + 1;
                int endLine = member.getEndPoint().getRow() + 1;
                String memberBody = sliceUtf8(utf8Bytes, startByte, member.getEndByte());

                emitChunkWithSplitIfNeeded(
                        filePath,
                        memberKind,
                        memberSymbol,
                        startLine,
                        endLine,
                        contextHeader,
                        memberBody,
                        githubBlobSha,
                        out
                );
                memberComment = null;
            } else if (TYPE_NODE_TO_CHUNK_TYPE.containsKey(memberType)) {
                extractTypeDeclaration(
                        member,
                        memberComment,
                        qualifiedName,
                        contextHeader,
                        filePath,
                        githubBlobSha,
                        utf8Bytes,
                        out
                );
                memberComment = null;
            } else {
                memberComment = null;
            }
        }
    }

    private List<TSNode> collectBodyMembers(TSNode bodyNode) {
        if (bodyNode == null || bodyNode.isNull()) {
            return List.of();
        }
        List<TSNode> members = new ArrayList<>();
        int count = bodyNode.getNamedChildCount();
        for (int i = 0; i < count; i++) {
            TSNode child = bodyNode.getNamedChild(i);
            if ("enum_body_declarations".equals(child.getType())) {
                int innerCount = child.getNamedChildCount();
                for (int j = 0; j < innerCount; j++) {
                    members.add(child.getNamedChild(j));
                }
            } else {
                members.add(child);
            }
        }
        return members;
    }

    private String buildTypeHeaderText(
            TSNode typeNode,
            TSNode bodyNode,
            int headerStartByte,
            List<TSNode> memberNodes,
            byte[] utf8Bytes
    ) {
        if (bodyNode == null || bodyNode.isNull()) {
            return sliceUtf8(utf8Bytes, headerStartByte, typeNode.getEndByte());
        }

        int signatureEndByte = Math.min(utf8Bytes.length, bodyNode.getStartByte() + 1);
        StringBuilder sb = new StringBuilder();
        sb.append(sliceUtf8(utf8Bytes, headerStartByte, signatureEndByte));

        boolean hasStructuralMembers = false;
        for (TSNode member : memberNodes) {
            String memberType = member.getType();
            if ("field_declaration".equals(memberType)
                    || "constant_declaration".equals(memberType)
                    || "enum_constant".equals(memberType)
                    || "static_initializer".equals(memberType)
                    || "block".equals(memberType)) {
                sb.append("\n    ").append(sliceUtf8(utf8Bytes, member.getStartByte(), member.getEndByte()));
                hasStructuralMembers = true;
            }
        }

        if (hasStructuralMembers) {
            sb.append("\n}");
        } else {
            sb.append(" ... }");
        }
        return sb.toString();
    }

    private int computeHeaderEndLine(TSNode typeNode, TSNode bodyNode, List<TSNode> memberNodes) {
        if (bodyNode == null || bodyNode.isNull()) {
            return typeNode.getEndPoint().getRow() + 1;
        }
        int endLine = bodyNode.getStartPoint().getRow() + 1;
        for (TSNode member : memberNodes) {
            String memberType = member.getType();
            if ("field_declaration".equals(memberType)
                    || "constant_declaration".equals(memberType)
                    || "enum_constant".equals(memberType)
                    || "static_initializer".equals(memberType)
                    || "block".equals(memberType)) {
                endLine = Math.max(endLine, member.getEndPoint().getRow() + 1);
            }
        }
        return endLine;
    }

    private void emitChunkWithSplitIfNeeded(
            String filePath,
            String chunkType,
            String symbolName,
            int startLine,
            int endLine,
            String contextHeader,
            String bodyText,
            String githubBlobSha,
            List<CodeChunkCandidate> out
    ) {
        String normalizedContext = (contextHeader != null && !contextHeader.isBlank())
                ? contextHeader.stripTrailing() + "\n\n"
                : "";
        String fullContent = normalizedContext + bodyText;

        if (fullContent.length() <= properties.getMaxChunkChars()) {
            out.add(new CodeChunkCandidate(
                    filePath,
                    chunkType,
                    symbolName,
                    startLine,
                    Math.max(startLine, endLine),
                    fullContent,
                    0,
                    "Java",
                    githubBlobSha
            ));
            return;
        }

        List<CodeChunkCandidate> splits = fallbackLineChunker.splitOversizedBody(
                filePath,
                chunkType,
                symbolName,
                startLine,
                contextHeader,
                bodyText,
                "Java",
                githubBlobSha
        );
        out.addAll(splits);
    }

    private String extractPackageAndImports(TSNode root, byte[] utf8Bytes) {
        StringBuilder sb = new StringBuilder();
        int importCount = 0;
        int maxImports = Math.max(0, properties.getMaxImportLines());
        boolean importsTruncated = false;

        int count = root.getNamedChildCount();
        for (int i = 0; i < count; i++) {
            TSNode child = root.getNamedChild(i);
            String type = child.getType();
            if ("package_declaration".equals(type)) {
                sb.append(sliceUtf8(utf8Bytes, child.getStartByte(), child.getEndByte())).append("\n");
            } else if ("import_declaration".equals(type)) {
                if (importCount < maxImports) {
                    sb.append(sliceUtf8(utf8Bytes, child.getStartByte(), child.getEndByte())).append("\n");
                    importCount++;
                } else {
                    importsTruncated = true;
                }
            }
        }

        if (importsTruncated) {
            sb.append("// ... additional imports omitted\n");
        }
        return sb.toString().stripTrailing();
    }

    private String extractIdentifier(TSNode node, byte[] utf8Bytes, String fallback) {
        TSNode nameNode = node.getChildByFieldName("name");
        if (nameNode != null && !nameNode.isNull()) {
            String name = sliceUtf8(utf8Bytes, nameNode.getStartByte(), nameNode.getEndByte()).trim();
            if (!name.isEmpty()) {
                return name;
            }
        }
        return fallback;
    }

    private PendingComment accumulateComment(PendingComment existing, TSNode commentNode) {
        int commentStartByte = commentNode.getStartByte();
        int commentStartLine = commentNode.getStartPoint().getRow() + 1;
        int commentEndLine = commentNode.getEndPoint().getRow() + 1;

        if (existing != null && commentStartLine <= existing.endLine() + 2) {
            return new PendingComment(existing.startByte(), existing.startLine(), commentEndLine);
        }
        return new PendingComment(commentStartByte, commentStartLine, commentEndLine);
    }

    private String sliceUtf8(byte[] utf8Bytes, int startByte, int endByte) {
        int safeStart = Math.max(0, Math.min(startByte, utf8Bytes.length));
        int safeEnd = Math.max(safeStart, Math.min(endByte, utf8Bytes.length));
        return new String(Arrays.copyOfRange(utf8Bytes, safeStart, safeEnd), StandardCharsets.UTF_8);
    }

    private List<CodeChunkCandidate> reindex(List<CodeChunkCandidate> raw) {
        List<CodeChunkCandidate> indexed = new ArrayList<>(raw.size());
        for (int i = 0; i < raw.size(); i++) {
            CodeChunkCandidate item = raw.get(i);
            indexed.add(new CodeChunkCandidate(
                    item.filePath(),
                    item.chunkType(),
                    item.symbolName(),
                    item.startLine(),
                    item.endLine(),
                    item.content(),
                    i,
                    item.language(),
                    item.githubBlobSha()
            ));
        }
        return indexed;
    }

    private record PendingComment(int startByte, int startLine, int endLine) {
    }
}
