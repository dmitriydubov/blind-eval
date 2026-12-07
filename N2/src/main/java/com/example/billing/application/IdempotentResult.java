package com.example.billing.application;

/**
 * Result of an idempotent write: either the first write of a key or a replay that returns the stored result.
 */
public interface IdempotentResult {

    boolean replayed();
}
