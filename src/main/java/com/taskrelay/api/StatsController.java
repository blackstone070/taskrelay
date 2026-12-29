package com.taskrelay.api;

import com.taskrelay.api.dto.StatsResponse;
import com.taskrelay.service.StatsService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class StatsController {

    private final StatsService statsService;

    public StatsController(StatsService statsService) {
        this.statsService = statsService;
    }

    /** Job counts, run counts per status and per-worker activity, for the dashboard. */
    @GetMapping("/api/stats")
    public StatsResponse stats() {
        return statsService.stats();
    }
}
