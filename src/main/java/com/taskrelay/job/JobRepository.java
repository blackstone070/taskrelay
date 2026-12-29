package com.taskrelay.job;

import org.springframework.data.jpa.repository.JpaRepository;

/** Spring Data generates the implementation: save, findById, findAll(Pageable), ... */
public interface JobRepository extends JpaRepository<Job, Long> {
}
