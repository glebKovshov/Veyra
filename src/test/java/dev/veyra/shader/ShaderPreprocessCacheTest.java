package dev.veyra.shader;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ShaderPreprocessCacheTest {
    @Test void countsSourceAndOutputAndEvictsAsManyEntriesAsNecessary() {
        var cache = new ShaderPreprocessCache<String>(10, 20);
        cache.put("a", "123", 3);
        cache.put("b", "123", 3);
        cache.put("c", "123", 3);
        assertEquals(18, cache.retainedChars());
        cache.put("d", "123456789", 6);
        assertEquals(1, cache.size());
        assertEquals(15, cache.retainedChars());
        assertNull(cache.get("a"));
        assertNull(cache.get("b"));
        assertNull(cache.get("c"));
        assertEquals("123456789", cache.get("d"));
    }

    @Test void respectsEntryLimitAndAccessOrder() {
        var cache = new ShaderPreprocessCache<String>(2, 100);
        cache.put("a", "a", 1);
        cache.put("b", "b", 1);
        assertEquals("a", cache.get("a")); // Keep the recently used entry.
        cache.put("c", "c", 1);
        assertNull(cache.get("b"));
        assertEquals("a", cache.get("a"));
        assertEquals("c", cache.get("c"));
        assertEquals(2, cache.size());
    }

    @Test void oversizedShaderDoesNotEvictUnrelatedResults() {
        var cache = new ShaderPreprocessCache<String>(10, 10);
        cache.put("a", "12", 2);
        cache.put("huge", "1", 10);
        assertNull(cache.get("huge"));
        assertEquals("12", cache.get("a"));
        assertEquals(4, cache.retainedChars());
    }

    @Test void replacementAndExactBudgetAreAccountedFor() {
        var cache = new ShaderPreprocessCache<String>(10, 10);
        cache.put("a", "1234", 3);
        cache.put("a", "1", 3);
        assertEquals(4, cache.retainedChars());
        cache.put("b", "12", 4);
        assertEquals(10, cache.retainedChars());
        assertEquals(2, cache.size());
        cache.put("a", "too large", 3);
        assertNull(cache.get("a"));
        assertEquals(6, cache.retainedChars());
        assertEquals("12", cache.get("b"));
    }
}
