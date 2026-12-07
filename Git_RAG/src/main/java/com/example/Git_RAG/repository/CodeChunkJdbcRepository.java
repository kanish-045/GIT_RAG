package com.example.Git_RAG.repository;

import com.example.Git_RAG.config.OllamaProperties;
import com.example.Git_RAG.dto.CodeChunkCandidate;
import com.example.Git_RAG.dto.EmbeddedCodeChunk;
import com.example.Git_RAG.dto.PersistedCodeChunk;
import com.example.Git_RAG.dto.RetrievedChunk;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * PostgreSQL + pgvector JDBC store for the code_chunks table using CAST(? AS vector).
 */
@Repository
public class CodeChunkJdbcRepository implements CodeChunkStore {

    static final String SQL_FIND_FILE_IDS_WITH_CHUNKS = """
            SELECT DISTINCT cc.indexed_file_id
            FROM code_chunks cc
            INNER JOIN indexed_files f ON f.id = cc.indexed_file_id
            WHERE f.connected_repository_id = ?
            """;

    static final String SQL_DELETE_BY_INDEXED_FILE_ID = """
            DELETE FROM code_chunks
            WHERE indexed_file_id = ?
            """;

    static final String SQL_INSERT_CHUNK = """
            INSERT INTO code_chunks (
                indexed_file_id,
                chunk_index,
                start_line,
                end_line,
                content,
                embedding
            ) VALUES (?, ?, ?, ?, ?, CAST(? AS vector))
            """;

    static final String SQL_FIND_BY_INDEXED_FILE_ID = """
            SELECT id, indexed_file_id, chunk_index, start_line, end_line, content,
                   embedding::text AS embedding_text, created_at
            FROM code_chunks
            WHERE indexed_file_id = ?
            ORDER BY chunk_index ASC
            """;

    static final String SQL_HAS_CHUNKS_FOR_REPOSITORY = """
            SELECT EXISTS (
                SELECT 1
                FROM code_chunks cc
                INNER JOIN indexed_files f ON f.id = cc.indexed_file_id
                WHERE f.connected_repository_id = ?
            )
            """;

    static final String SQL_FIND_TOP_SIMILAR_CHUNKS = """
            WITH query_vec AS (
                SELECT CAST(? AS vector) AS embedding
            )
            SELECT cc.id AS chunk_id,
                   cc.indexed_file_id AS indexed_file_id,
                   f.file_path AS file_path,
                   f.language AS language,
                   cc.chunk_index AS chunk_index,
                   cc.start_line AS start_line,
                   cc.end_line AS end_line,
                   cc.content AS content,
                   (cc.embedding <=> q.embedding) AS cosine_distance,
                   (1.0 - (cc.embedding <=> q.embedding)) AS similarity
            FROM code_chunks cc
            INNER JOIN indexed_files f ON f.id = cc.indexed_file_id
            INNER JOIN connected_repositories cr ON cr.id = f.connected_repository_id
            CROSS JOIN query_vec q
            WHERE cr.id = ?
              AND cr.user_id = ?
            ORDER BY cc.embedding <=> q.embedding ASC, cc.indexed_file_id ASC, cc.chunk_index ASC
            LIMIT ?
            """;

    private final JdbcTemplate jdbcTemplate;
    private final OllamaProperties ollamaProperties;

    public CodeChunkJdbcRepository(JdbcTemplate jdbcTemplate, OllamaProperties ollamaProperties) {
        this.jdbcTemplate = jdbcTemplate;
        this.ollamaProperties = ollamaProperties;
    }

    @Override
    public Set<Long> findFileIdsWithChunksForRepository(Long connectedRepositoryId) {
        List<Long> ids = jdbcTemplate.query(
                SQL_FIND_FILE_IDS_WITH_CHUNKS,
                (rs, rowNum) -> rs.getLong(1),
                connectedRepositoryId
        );
        return new HashSet<>(ids);
    }

    @Override
    public boolean hasChunksForRepository(Long connectedRepositoryId) {
        if (connectedRepositoryId == null || connectedRepositoryId <= 0) {
            throw new IllegalArgumentException("connectedRepositoryId must be a positive number.");
        }
        Boolean exists = jdbcTemplate.queryForObject(
                SQL_HAS_CHUNKS_FOR_REPOSITORY,
                Boolean.class,
                connectedRepositoryId
        );
        return Boolean.TRUE.equals(exists);
    }

    @Override
    public void replaceChunksForFile(Long indexedFileId, List<EmbeddedCodeChunk> chunks) {
        if (indexedFileId == null || indexedFileId <= 0) {
            throw new IllegalArgumentException("indexedFileId must be a positive number.");
        }

        validateChunksForPersistence(chunks);

        jdbcTemplate.update(SQL_DELETE_BY_INDEXED_FILE_ID, indexedFileId);

        if (chunks == null || chunks.isEmpty()) {
            return;
        }

        jdbcTemplate.batchUpdate(SQL_INSERT_CHUNK, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement ps, int i) throws SQLException {
                EmbeddedCodeChunk item = chunks.get(i);
                CodeChunkCandidate chunk = item.chunk();

                ps.setLong(1, indexedFileId);
                ps.setInt(2, chunk.chunkIndex());
                ps.setInt(3, chunk.startLine());
                ps.setInt(4, chunk.endLine());
                ps.setString(5, chunk.content());
                ps.setString(6, formatVectorLiteral(item.embedding()));
            }

            @Override
            public int getBatchSize() {
                return chunks.size();
            }
        });
    }

    @Override
    public List<PersistedCodeChunk> findByIndexedFileId(Long indexedFileId) {
        return jdbcTemplate.query(
                SQL_FIND_BY_INDEXED_FILE_ID,
                (rs, rowNum) -> {
                    Timestamp ts = rs.getTimestamp("created_at");
                    return new PersistedCodeChunk(
                            rs.getLong("id"),
                            rs.getLong("indexed_file_id"),
                            rs.getInt("chunk_index"),
                            rs.getInt("start_line"),
                            rs.getInt("end_line"),
                            rs.getString("content"),
                            parseVectorText(rs.getString("embedding_text")),
                            ts != null ? ts.toLocalDateTime() : null
                    );
                },
                indexedFileId
        );
    }

    @Override
    public List<RetrievedChunk> findTopSimilarChunks(
            Long connectedRepositoryId,
            Long authenticatedUserId,
            float[] queryEmbedding,
            int topK
    ) {
        if (connectedRepositoryId == null || connectedRepositoryId <= 0) {
            throw new IllegalArgumentException("connectedRepositoryId must be a positive number.");
        }
        if (authenticatedUserId == null || authenticatedUserId <= 0) {
            throw new IllegalArgumentException("authenticatedUserId must be a positive number.");
        }
        if (topK <= 0) {
            throw new IllegalArgumentException("topK must be greater than zero.");
        }
        validateEmbeddingVector(queryEmbedding, ollamaProperties.getExpectedDimensions());

        String vectorLiteral = formatVectorLiteral(queryEmbedding);
        return jdbcTemplate.query(
                SQL_FIND_TOP_SIMILAR_CHUNKS,
                (rs, rowNum) -> new RetrievedChunk(
                        rs.getLong("chunk_id"),
                        rs.getLong("indexed_file_id"),
                        rs.getString("file_path"),
                        rs.getString("language"),
                        rs.getInt("chunk_index"),
                        rs.getInt("start_line"),
                        rs.getInt("end_line"),
                        rs.getString("content"),
                        rs.getDouble("cosine_distance"),
                        rs.getDouble("similarity")
                ),
                vectorLiteral,
                connectedRepositoryId,
                authenticatedUserId,
                topK
        );
    }

    @Override
    public void deleteByIndexedFileId(Long indexedFileId) {
        jdbcTemplate.update(SQL_DELETE_BY_INDEXED_FILE_ID, indexedFileId);
    }

    private void validateChunksForPersistence(List<EmbeddedCodeChunk> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            return;
        }
        int expectedDims = ollamaProperties.getExpectedDimensions();
        Set<Integer> seenIndices = new HashSet<>(chunks.size());

        for (EmbeddedCodeChunk item : chunks) {
            if (item == null || item.chunk() == null) {
                throw new IllegalArgumentException("EmbeddedCodeChunk and candidate must not be null.");
            }
            CodeChunkCandidate chunk = item.chunk();
            if (chunk.chunkIndex() < 0 || !seenIndices.add(chunk.chunkIndex())) {
                throw new IllegalArgumentException("Invalid or duplicate chunkIndex: " + chunk.chunkIndex());
            }
            if (chunk.startLine() < 1 || chunk.endLine() < chunk.startLine()) {
                throw new IllegalArgumentException(
                        "Invalid line range [" + chunk.startLine() + ", " + chunk.endLine() + "]"
                );
            }
            if (chunk.content() == null || chunk.content().isBlank()) {
                throw new IllegalArgumentException("Chunk content must not be blank.");
            }
            validateEmbeddingVector(item.embedding(), expectedDims);
        }
    }

    private void validateEmbeddingVector(float[] vector, int expectedDims) {
        if (vector == null || vector.length != expectedDims) {
            throw new IllegalArgumentException(
                    "Embedding vector must have length " + expectedDims
            );
        }
        for (float v : vector) {
            if (!Float.isFinite(v)) {
                throw new IllegalArgumentException("Embedding vector contains non-finite values.");
            }
        }
    }

    static String formatVectorLiteral(float[] embedding) {
        StringBuilder sb = new StringBuilder(embedding.length * 10 + 2);
        sb.append('[');
        for (int i = 0; i < embedding.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(embedding[i]);
        }
        sb.append(']');
        return sb.toString();
    }

    static float[] parseVectorText(String text) {
        if (text == null || text.isBlank()) {
            return new float[0];
        }
        String trimmed = text.trim();
        if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            trimmed = trimmed.substring(1, trimmed.length() - 1);
        }
        if (trimmed.isBlank()) {
            return new float[0];
        }
        String[] parts = trimmed.split(",");
        float[] result = new float[parts.length];
        for (int i = 0; i < parts.length; i++) {
            result[i] = Float.parseFloat(parts[i].trim());
        }
        return result;
    }
}
