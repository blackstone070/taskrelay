package com.taskrelay.api;

import com.taskrelay.IntegrationTestBase;
import com.taskrelay.job.JobRun;
import com.taskrelay.job.JobRunRepository;
import com.taskrelay.security.ApiKeyFilter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Instant;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Full-stack API tests: real Spring context, real PostgreSQL, real Flyway migrations. */
@AutoConfigureMockMvc
class JobApiIT extends IntegrationTestBase {

    @Autowired
    MockMvc mvc;

    @Autowired
    JobRunRepository jobRunRepository;

    @Autowired
    JdbcClient jdbc;

    private static final String ONE_TIME_JOB = """
            {
              "name": "say hello",
              "type": "LOG_MESSAGE",
              "payload": { "message": "hello" },
              "scheduleType": "ONE_TIME",
              "runAt": "2030-01-01T08:00:00Z"
            }
            """;

    private static final String CRON_JOB = """
            {
              "name": "nightly",
              "type": "LOG_MESSAGE",
              "scheduleType": "CRON",
              "cronExpression": "0 0 2 * * *",
              "timeZone": "Asia/Kolkata"
            }
            """;

    // Small helpers that add the API key to every request.
    private static MockHttpServletRequestBuilder get(String url, Object... vars) {
        return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(url, vars)
                .header(ApiKeyFilter.HEADER, API_KEY);
    }

    private static MockHttpServletRequestBuilder post(String url, Object... vars) {
        return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(url, vars)
                .header(ApiKeyFilter.HEADER, API_KEY);
    }

    private static MockHttpServletRequestBuilder postJson(String body) {
        return post("/api/jobs").contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private long createJob(String body) throws Exception {
        MvcResult result = mvc.perform(postJson(body)).andExpect(status().isCreated()).andReturn();
        Matcher m = Pattern.compile("\"id\"\\s*:\\s*(\\d+)").matcher(result.getResponse().getContentAsString());
        assertThat(m.find()).isTrue();
        return Long.parseLong(m.group(1));
    }

    // ---------- Stage 1 ----------

    @Test
    void createThenGetJob() throws Exception {
        mvc.perform(postJson(ONE_TIME_JOB))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", containsString("/api/jobs/")))
                .andExpect(jsonPath("$.name").value("say hello"))
                .andExpect(jsonPath("$.payload.message").value("hello"))
                .andExpect(jsonPath("$.maxAttempts").value(3))
                .andExpect(jsonPath("$.paused").value(false));

        long id = createJob(ONE_TIME_JOB);
        mvc.perform(get("/api/jobs/{id}", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.runAt").value("2030-01-01T08:00:00Z"));
    }

    @Test
    void oneTimeJobGetsExactlyOneScheduledRun() throws Exception {
        long id = createJob(ONE_TIME_JOB);

        mvc.perform(get("/api/jobs/{id}/runs", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].status").value("SCHEDULED"))
                .andExpect(jsonPath("$.content[0].idempotencyKey")
                        .value(JobRun.idempotencyKeyFor(id, Instant.parse("2030-01-01T08:00:00Z"))));
    }

    @Test
    void missingRequiredFieldsReturn400WithFieldErrors() throws Exception {
        mvc.perform(postJson("{\"name\": \"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.path").value("/api/jobs"))
                .andExpect(jsonPath("$.fieldErrors[?(@.field == 'name')]").exists())
                .andExpect(jsonPath("$.fieldErrors[?(@.field == 'type')]").exists())
                .andExpect(jsonPath("$.fieldErrors[?(@.field == 'scheduleType')]").exists());
    }

    @Test
    void oneTimeJobWithoutRunAtIsRejected() throws Exception {
        mvc.perform(postJson(ONE_TIME_JOB.replace("\"runAt\": \"2030-01-01T08:00:00Z\"", "\"runAt\": null")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors[?(@.field == 'scheduleValid')]").exists());
    }

    @Test
    void unknownEnumValueReturns400() throws Exception {
        mvc.perform(postJson(ONE_TIME_JOB.replace("LOG_MESSAGE", "RUN_SHELL")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Malformed JSON request body"));
    }

    @Test
    void unknownJobReturns404InSameFormat() throws Exception {
        mvc.perform(get("/api/jobs/{id}", 999_999))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.message").value("Job 999999 not found"))
                .andExpect(jsonPath("$.fieldErrors").isEmpty());
    }

    @Test
    void listIsPaginated() throws Exception {
        createJob(ONE_TIME_JOB);
        createJob(ONE_TIME_JOB);

        mvc.perform(get("/api/jobs").param("page", "0").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.size").value(1))
                .andExpect(jsonPath("$.totalElements").value(greaterThanOrEqualTo(2)));
    }

    @Test
    void pageSizeAbove100IsRejected() throws Exception {
        mvc.perform(get("/api/jobs").param("size", "500"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors[0].field").value("size"));
    }

    /** Rule 8: the database itself refuses a second run for the same (job, scheduled time). */
    @Test
    void duplicateRunForSameSlotIsRejectedByDatabase() throws Exception {
        long id = createJob(ONE_TIME_JOB);
        Instant sameSlot = Instant.parse("2030-01-01T08:00:00Z");

        assertThatThrownBy(() -> jobRunRepository.saveAndFlush(JobRun.scheduled(id, sameSlot, Instant.now())))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    // ---------- Stage 4 ----------

    @Test
    void cronJobGetsNextFireTime() throws Exception {
        mvc.perform(postJson(CRON_JOB))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.scheduleType").value("CRON"))
                .andExpect(jsonPath("$.nextFireAt").exists());
    }

    @Test
    void invalidCronOrZoneIsRejected() throws Exception {
        mvc.perform(postJson(CRON_JOB.replace("0 0 2 * * *", "not a cron")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("Invalid cron expression")));
        mvc.perform(postJson(CRON_JOB.replace("Asia/Kolkata", "Mars/Olympus")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("Invalid time zone")));
    }

    @Test
    void httpCallToHostOutsideAllowlistIsRejected() throws Exception {
        String body = """
                { "name": "x", "type": "HTTP_CALL", "scheduleType": "ONE_TIME",
                  "runAt": "2030-01-01T08:00:00Z",
                  "payload": { "url": "http://169.254.169.254/latest/meta-data" } }
                """;
        mvc.perform(postJson(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("not in taskrelay.http.allowed-hosts")));
    }

    @Test
    void pauseAndResume() throws Exception {
        long id = createJob(CRON_JOB);
        mvc.perform(post("/api/jobs/{id}/pause", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paused").value(true));
        mvc.perform(post("/api/jobs/{id}/pause", id)) // idempotent
                .andExpect(status().isOk());
        mvc.perform(post("/api/jobs/{id}/resume", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paused").value(false))
                .andExpect(jsonPath("$.nextFireAt").exists());
    }

    @Test
    void retryOnlyAllowedForDeadRuns() throws Exception {
        long jobId = createJob(ONE_TIME_JOB);
        long runId = jdbc.sql("SELECT id FROM job_runs WHERE job_id = :id").param("id", jobId).query(Long.class).single();

        mvc.perform(post("/api/runs/{id}/retry", runId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("only DEAD runs can be retried")));

        jdbc.sql("UPDATE job_runs SET status = 'DEAD', attempt = 3 WHERE id = :id").param("id", runId).update();

        mvc.perform(post("/api/runs/{id}/retry", runId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SCHEDULED"))
                .andExpect(jsonPath("$.attempt").value(0));

        mvc.perform(post("/api/runs/{id}/retry", 999_999))
                .andExpect(status().isNotFound());
    }

    // ---------- Stage 5 ----------

    @Test
    void rootServesDashboardWithoutApiKey() throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/"))
                .andExpect(status().isOk())
                .andExpect(forwardedUrl("/index.html"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/index.html"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("TaskRelay Dashboard")));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/dashboard.js"))
                .andExpect(status().isOk());
    }

    // ---------- Dashboard endpoints ----------

    @Test
    void statsCountJobsRunsAndWorkers() throws Exception {
        long id = createJob(ONE_TIME_JOB);
        jdbc.sql("UPDATE job_runs SET status = 'SUCCESS', worker_id = 'stats-test-worker' WHERE job_id = :id")
                .param("id", id)
                .update();

        mvc.perform(get("/api/stats"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobs.total").value(greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.jobs.oneTime").value(greaterThanOrEqualTo(1)))
                // all four statuses are always present, even when their count is 0
                .andExpect(jsonPath("$.runsByStatus.SCHEDULED").exists())
                .andExpect(jsonPath("$.runsByStatus.RUNNING").exists())
                .andExpect(jsonPath("$.runsByStatus.DEAD").exists())
                .andExpect(jsonPath("$.runsByStatus.SUCCESS").value(greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.workers[?(@.workerId == 'stats-test-worker')].succeeded").value(hasItem(1)));
    }

    @Test
    void listAllRunsFiltersByStatus() throws Exception {
        long id = createJob(ONE_TIME_JOB);
        jdbc.sql("UPDATE job_runs SET status = 'DEAD', last_error = 'boom' WHERE job_id = :id")
                .param("id", id)
                .update();

        mvc.perform(get("/api/runs").param("status", "DEAD").param("size", "100"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].status").value(everyItem(is("DEAD"))))
                .andExpect(jsonPath("$.content[?(@.jobId == " + id + ")].lastError").value(hasItem("boom")));

        mvc.perform(get("/api/runs").param("status", "NOT_A_STATUS"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void requestsWithoutApiKeyAreRejected() throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/jobs"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/jobs")
                        .header(ApiKeyFilter.HEADER, "wrong-key-wrong-key"))
                .andExpect(status().isUnauthorized());
    }

    /** (Spring Boot switches metric exporters off in tests, so /actuator/prometheus is checked in the Docker demo.) */
    @Test
    void healthDoesNotNeedApiKey() throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/actuator/health"))
                .andExpect(status().isOk());
    }
}
