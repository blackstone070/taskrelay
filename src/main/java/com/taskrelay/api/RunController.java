package com.taskrelay.api;

import com.taskrelay.api.dto.RunResponse;
import com.taskrelay.service.JobService;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/runs")
public class RunController {

    private final JobService jobService;

    public RunController(JobService jobService) {
        this.jobService = jobService;
    }

    /** 200 with the rescheduled run; 404 if unknown; 409 if the run is not DEAD. */
    @PostMapping("/{id}/retry")
    public RunResponse retry(@PathVariable Long id) {
        return jobService.retryRun(id);
    }
}
