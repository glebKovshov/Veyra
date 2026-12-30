package dev.veyra.shader;

import java.util.LinkedHashMap;

/** Access-ordered cache with strict entry and retained-source/result character budgets. */
final class ShaderPreprocessCache<K> {
    private final int maxEntries;
    private final long maxChars;
    private final LinkedHashMap<K, Value> entries = new LinkedHashMap<>(16, 0.75f, true);
    private long chars;

    private record Value(String text, long weight) { }

    ShaderPreprocessCache(int maxEntries, long maxChars) {
        if (maxEntries <= 0 || maxChars <= 0) throw new IllegalArgumentException("Invalid shader cache limits");
        this.maxEntries = maxEntries;
        this.maxChars = maxChars;
    }

    synchronized String get(K key) {
        Value value = entries.get(key);
        return value == null ? null : value.text();
    }

    synchronized void put(K key, String result, int sourceChars) {
        if (sourceChars < 0) throw new IllegalArgumentException("Negative shader source length");
        long weight = (long) sourceChars + result.length();
        Value previous = entries.remove(key);
        if (previous != null) chars -= previous.weight();
        // An oversized shader can still be compiled; it must not purge the entire useful cache.
        if (weight > maxChars) return;
        entries.put(key, new Value(result, weight));
        chars += weight;
        if (entries.size() <= maxEntries && chars <= maxChars) return;
        var iterator = entries.entrySet().iterator();
        while (entries.size() > maxEntries || chars > maxChars) {
            var eldest = iterator.next();
            chars -= eldest.getValue().weight();
            iterator.remove();
        }
    }

    synchronized int size() { return entries.size(); }
    synchronized long retainedChars() { return chars; }
}
