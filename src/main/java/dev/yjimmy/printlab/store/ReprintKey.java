package dev.yjimmy.printlab.store;

/**
 * A reprint's Idempotency-Key as it was stored: the child job it made, and a hash of what was
 * asked for, so the same key can't be reused for a different request.
 */
public record ReprintKey(String jobId, String requestHash) {}
