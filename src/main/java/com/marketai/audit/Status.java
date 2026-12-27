package com.marketai.audit;

/** Outcome of one audit check. BLOCK stops the candidate; WARN is shown but does not stop it. */
public enum Status {
    PASS, WARN, BLOCK;

    public Status worse(Status other) {
        return this.ordinal() >= other.ordinal() ? this : other;
    }
}
