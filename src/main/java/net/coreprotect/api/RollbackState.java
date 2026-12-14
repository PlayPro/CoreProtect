package net.coreprotect.api;

/**
 * Filter state for matching whether logged actions have been rolled back.
 */
public enum RollbackState {
    ANY,
    ROLLED_BACK,
    NOT_ROLLED_BACK
}
