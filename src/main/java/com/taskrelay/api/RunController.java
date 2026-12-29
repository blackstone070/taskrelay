package com.taskrelay.api;

import com.taskrelay.api.dto.PageResponse;
import com.taskrelay.api.dto.RunResponse;
import com.taskrelay.job.RunStatus;
import com.taskrelay.service.JobService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/runs")
public class RunController {

    private final JobService jobService;

    public RunController(JobService jobService) {
        this.jobService = jobService;
    }

    /**
     * Runs of all jobs, most recently changed first (the dashboard's live feed).
     * Optional ?status=DEAD; an unknown status is a 400 from the type-mismatch handler.
     */
    @GetMapping
    public PageResponse<RunResponse> list(
            @RequestParam(required = false) RunStatus status,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        Sort newestFirst = Sort.by(Sort.Direction.DESC, "updatedAt").and(Sort.by(Sort.Direction.DESC, "id"));
        return jobService.listAllRuns(status, PageRequest.of(page, size, newestFirst));
    }

    /** 200 with the rescheduled run; 404 if unknown; 409 if the run is not DEAD. */
    @PostMapping("/{id}/retry")
    public RunResponse retry(@PathVariable Long id) {
        return jobService.retryRun(id);
    }
}
