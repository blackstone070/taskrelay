package com.taskrelay.handler;

import com.taskrelay.job.JobType;

/**
 * One implementation per job type. Adding a job type = add an enum value + one handler class
 * (the open/closed principle). Throwing any exception means "this attempt failed".
 */
public interface JobHandler {

    JobType type();

    void execute(JobContext context) throws Exception;
}
