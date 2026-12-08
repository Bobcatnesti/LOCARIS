package com.locaris.storage;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/** Persistence boundary that future synchronized stores can implement. */
public interface RecordStore {
    <T> List<T> readList(String filename, Class<T> type) throws IOException;

    <T> void writeList(String filename, List<T> records) throws IOException;

    void appendEvent(Map<String, String> event) throws IOException;
}
