package com.taskrelay.handler;

import com.taskrelay.job.JobType;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** Spring injects every JobHandler bean; we index them by type and fail at startup if one is missing. */
@Component
public class HandlerRegistry {

    private final Map<JobType, JobHandler> handlers = new EnumMap<>(JobType.class);

    public HandlerRegistry(List<JobHandler> all) {
        for (JobHandler handler : all) {
            if (handlers.put(handler.type(), handler) != null) {
                throw new IllegalStateException("Two handlers for " + handler.type());
            }
        }
        for (JobType type : JobType.values()) {
            if (!handlers.containsKey(type)) {
                throw new IllegalStateException("No handler for " + type);
            }
        }
    }

    public JobHandler get(JobType type) {
        return handlers.get(type);
    }
}
