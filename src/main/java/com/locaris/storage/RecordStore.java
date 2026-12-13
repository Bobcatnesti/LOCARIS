package com.locaris.storage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/** Persistence boundary that future synchronized stores can implement. */
public interface RecordStore {
    <T> List<T> readList(String filename, Class<T> type) throws IOException;

    <T> void writeList(String filename, List<T> records) throws IOException;

    void appendEvent(Map<String, String> event) throws IOException;

    /** Cache-validity stamp for a record file (mtime+size); null when unknown (callers must not cache). */
    default String recordStamp(String filename) {
        return null;
    }

    // --- JSON-object/config access (Phase 5: PolicyService depends on the
    // interface, not on the local Storage class). Defaults fail loudly so
    // simple test doubles keep compiling; real stores override all four.

    /** Reads a whole JSON document by path (config files live outside {@code records/}). */
    default JsonNode readJson(Path path) throws IOException {
        throw new UnsupportedOperationException("readJson not supported by " + getClass().getSimpleName());
    }

    /** Reads a JSON object; stores should throw IOException when the document is not an object. */
    default ObjectNode readObject(Path path) throws IOException {
        JsonNode node = readJson(path);
        if (!node.isObject()) {
            throw new IOException("Expected JSON object: " + path);
        }
        return (ObjectNode) node;
    }

    /** Atomically replaces a JSON document by path. */
    default void writeJson(Path path, JsonNode data) throws IOException {
        throw new UnsupportedOperationException("writeJson not supported by " + getClass().getSimpleName());
    }

    /** Resolves a path inside the store's data directory (e.g. {@code config/policies.json}). */
    default Path resolvePath(String directory, String filename) {
        throw new UnsupportedOperationException(
                "resolvePath not supported by " + getClass().getSimpleName());
    }

    /** The store's JSON mapper (a copy; callers must not reconfigure shared state). */
    default ObjectMapper mapper() {
        throw new UnsupportedOperationException("mapper not supported by " + getClass().getSimpleName());
    }

    /**
     * Cache-validity stamp for a JSON path (config files), or null when
     * this store cannot stamp paths (e.g. remote stores) — callers must
     * then not cache. Local stores return mtime+size ("" when absent).
     */
    default String pathStamp(Path path) {
        return null;
    }

    /** Batch append; stores may override with a single-write implementation. */
    default void appendEvents(Collection<? extends Map<String, String>> events) throws IOException {
        if (events == null) {
            return;
        }
        for (Map<String, String> event : events) {
            appendEvent(event);
        }
    }
}
