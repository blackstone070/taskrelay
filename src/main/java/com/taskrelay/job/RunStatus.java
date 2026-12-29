package com.taskrelay.job;

/**
 * Life cycle of one execution.
 * SCHEDULED -> RUNNING -> SUCCESS
 * RUNNING -> SCHEDULED (failed, retry later) or DEAD (failed, out of attempts)
 */
public enum RunStatus {
    SCHEDULED,
    RUNNING,
    SUCCESS,
    DEAD
}
