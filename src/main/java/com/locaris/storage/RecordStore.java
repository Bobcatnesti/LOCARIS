package com.locaris.storage;

import java.io.IOException;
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
