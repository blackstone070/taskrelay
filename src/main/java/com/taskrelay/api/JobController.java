package com.taskrelay.api;

import com.taskrelay.api.dto.CreateJobRequest;
import com.taskrelay.api.dto.JobResponse;
import com.taskrelay.api.dto.PageResponse;
import com.taskrelay.api.dto.RunResponse;
import com.taskrelay.service.JobService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.net.URI;

/** HTTP layer only: read the request, call the service, shape the response. */
@RestController
@RequestMapping("/api/jobs")
public class JobController {

    private final JobService jobService;

    public JobController(JobService jobService) {
        this.jobService = jobService;
    }

    /** 201 Created, with a Location header pointing at the new job. */
    @PostMapping
    public ResponseEntity<JobResponse> create(@Valid @RequestBody CreateJobRequest request) {
        JobResponse created = jobService.createJob(request);
        URI location = ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{id}")
                .buildAndExpand(created.id())
                .toUri();
        return ResponseEntity.created(location).body(created);
    }

    /** Newest first. size is capped at 100 so one request can't load the whole table. */
    @GetMapping
    public PageResponse<JobResponse> list(
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return jobService.listJobs(PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "id")));
    }

    @GetMapping("/{id}")
    public JobResponse get(@PathVariable Long id) {
        return jobService.getJob(id);
    }

    /** Idempotent: pausing a paused job just returns it. Runs already executing are not stopped. */
    @PostMapping("/{id}/pause")
    public JobResponse pause(@PathVariable Long id) {
        return jobService.pause(id);
    }

    @PostMapping("/{id}/resume")
    public JobResponse resume(@PathVariable Long id) {
        return jobService.resume(id);
    }

    /** Executions of one job, newest scheduled time first. */
    @GetMapping("/{id}/runs")
    public PageResponse<RunResponse> runs(
            @PathVariable Long id,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return jobService.listRuns(id, PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "scheduledTime")));
    }
}
