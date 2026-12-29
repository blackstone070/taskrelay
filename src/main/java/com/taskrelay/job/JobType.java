package com.taskrelay.job;

/** The only kinds of work TaskRelay can do. No shell commands, no user-supplied code. */
public enum JobType {
    LOG_MESSAGE,
    HTTP_CALL
}
