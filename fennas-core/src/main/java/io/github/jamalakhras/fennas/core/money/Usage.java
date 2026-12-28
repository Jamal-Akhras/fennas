package io.github.jamalakhras.fennas.core.money;

public record Usage(long inputTokens, long outputTokens, long cacheReadTokens, long cacheWriteTokens) {

    public Usage {
        if (inputTokens < 0 || outputTokens < 0 || cacheReadTokens < 0 || cacheWriteTokens < 0) {
            throw new IllegalArgumentException("Token counts must not be negative");
        }
        if (inputTokens > Long.MAX_VALUE - outputTokens
                || cacheReadTokens > Long.MAX_VALUE - cacheWriteTokens
                || inputTokens + outputTokens > Long.MAX_VALUE - cacheReadTokens - cacheWriteTokens) {
            throw new ArithmeticException("Total token count is too large");
        }
    }

    public long totalTokens() {
        return inputTokens + outputTokens + cacheReadTokens + cacheWriteTokens;
    }
}
