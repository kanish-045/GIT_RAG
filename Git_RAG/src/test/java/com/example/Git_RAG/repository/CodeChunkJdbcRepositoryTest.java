package com.example.Git_RAG.repository;

import com.example.Git_RAG.config.OllamaProperties;
import com.example.Git_RAG.dto.CodeChunkCandidate;
import com.example.Git_RAG.dto.EmbeddedCodeChunk;
import com.example.Git_RAG.dto.RetrievedChunk;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.PreparedStatement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CodeChunkJdbcRepositoryTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    private CodeChunkJdbcRepository repository;

    @BeforeEach
    void setUp() {
        OllamaProperties properties = new OllamaProperties();
        properties.setExpectedDimensions(768);
        repository = new CodeChunkJdbcRepository(jdbcTemplate, properties);
    }

    @Test
    void deletesPreviousChunksAndBatchInsertsPgVectorLiteral() throws Exception {
        float[] vector = constantVector(0.125f);
        EmbeddedCodeChunk embedded = new EmbeddedCodeChunk(
                new CodeChunkCandidate("src/App.java", "METHOD", "App.main", 1, 5, "void main() {}", 0, "Java", "sha"),
                vector
        );

        repository.replaceChunksForFile(42L, List.of(embedded));

        verify(jdbcTemplate).update(CodeChunkJdbcRepository.SQL_DELETE_BY_INDEXED_FILE_ID, 42L);

        ArgumentCaptor<BatchPreparedStatementSetter> setterCaptor =
                ArgumentCaptor.forClass(BatchPreparedStatementSetter.class);
        verify(jdbcTemplate).batchUpdate(eq(CodeChunkJdbcRepository.SQL_INSERT_CHUNK), setterCaptor.capture());

        BatchPreparedStatementSetter setter = setterCaptor.getValue();
        assertEquals(1, setter.getBatchSize());

        PreparedStatement ps = mock(PreparedStatement.class);
        setter.setValues(ps, 0);

        verify(ps).setLong(1, 42L);
        verify(ps).setInt(2, 0);
        verify(ps).setInt(3, 1);
        verify(ps).setInt(4, 5);
        verify(ps).setString(5, "void main() {}");

        ArgumentCaptor<String> vectorCaptor = ArgumentCaptor.forClass(String.class);
        verify(ps).setString(eq(6), vectorCaptor.capture());
        assertTrue(vectorCaptor.getValue().startsWith("[0.125,0.125,"));
        assertTrue(vectorCaptor.getValue().endsWith("]"));
        assertEquals(768, CodeChunkJdbcRepository.parseVectorText(vectorCaptor.getValue()).length);
    }

    @Test
    void rejectsInvalidDimensionsAndNonFiniteVectorsAndCheckViolations() {
        float[] badDims = new float[10];
        EmbeddedCodeChunk wrongDimChunk = new EmbeddedCodeChunk(
                new CodeChunkCandidate("A.java", "METHOD", "A.m", 1, 2, "x", 0, "Java", "sha"),
                badDims
        );
        assertThrows(IllegalArgumentException.class,
                () -> repository.replaceChunksForFile(1L, List.of(wrongDimChunk)));

        float[] nanVec = constantVector(0.1f);
        nanVec[100] = Float.NaN;
        EmbeddedCodeChunk nanChunk = new EmbeddedCodeChunk(
                new CodeChunkCandidate("A.java", "METHOD", "A.m", 1, 2, "x", 0, "Java", "sha"),
                nanVec
        );
        assertThrows(IllegalArgumentException.class,
                () -> repository.replaceChunksForFile(1L, List.of(nanChunk)));

        EmbeddedCodeChunk badLines = new EmbeddedCodeChunk(
                new CodeChunkCandidate("A.java", "METHOD", "A.m", 5, 2, "x", 0, "Java", "sha"),
                constantVector(0.1f)
        );
        assertThrows(IllegalArgumentException.class,
                () -> repository.replaceChunksForFile(1L, List.of(badLines)));
    }

    @Test
    @SuppressWarnings("unchecked")
    void findTopSimilarChunksBindsVectorOnceRepoUserAndTopK() {
        RetrievedChunk sample = new RetrievedChunk(
                10L, 20L, "src/Main.java", "Java", 0, 1, 8, "class Main {}", 0.12, 0.88
        );
        when(jdbcTemplate.query(
                eq(CodeChunkJdbcRepository.SQL_FIND_TOP_SIMILAR_CHUNKS),
                any(RowMapper.class),
                anyString(),
                anyLong(),
                anyLong(),
                anyInt()
        )).thenReturn(List.of(sample));

        float[] queryVector = constantVector(0.25f);
        List<RetrievedChunk> results = repository.findTopSimilarChunks(7L, 99L, queryVector, 5);

        assertEquals(1, results.size());
        assertEquals("src/Main.java", results.getFirst().filePath());

        ArgumentCaptor<String> vecCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate).query(
                eq(CodeChunkJdbcRepository.SQL_FIND_TOP_SIMILAR_CHUNKS),
                any(RowMapper.class),
                vecCaptor.capture(),
                eq(7L),
                eq(99L),
                eq(5)
        );
        assertEquals(768, CodeChunkJdbcRepository.parseVectorText(vecCaptor.getValue()).length);
    }

    @Test
    void findTopSimilarChunksRejectsInvalidArguments() {
        float[] valid = constantVector(0.1f);
        assertThrows(IllegalArgumentException.class, () -> repository.findTopSimilarChunks(0L, 1L, valid, 5));
        assertThrows(IllegalArgumentException.class, () -> repository.findTopSimilarChunks(1L, 0L, valid, 5));
        assertThrows(IllegalArgumentException.class, () -> repository.findTopSimilarChunks(1L, 1L, valid, 0));
        assertThrows(IllegalArgumentException.class, () -> repository.findTopSimilarChunks(1L, 1L, new float[10], 5));

        float[] infVec = constantVector(0.1f);
        infVec[0] = Float.POSITIVE_INFINITY;
        assertThrows(IllegalArgumentException.class, () -> repository.findTopSimilarChunks(1L, 1L, infVec, 5));
    }

    private float[] constantVector(float value) {
        float[] v = new float[768];
        for (int i = 0; i < v.length; i++) {
            v[i] = value;
        }
        return v;
    }
}
