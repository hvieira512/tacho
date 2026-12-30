package io.github.hvieira512.tacho.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

public interface JobEventRepository extends JpaRepository<JobEventRow, JobEventRow.Key> {}
