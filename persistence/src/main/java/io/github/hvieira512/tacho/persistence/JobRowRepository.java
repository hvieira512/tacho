package io.github.hvieira512.tacho.persistence;

import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.repository.query.Param;

/** The queries are the named native queries declared on {@link JobRow}, found by method name. */
public interface JobRowRepository extends JpaRepository<JobRow, String> {

    /** The version of the last event applied to this job; empty if the job isn't here yet. */
    Optional<Integer> findVersion(@Param("jobId") String jobId);

    @Modifying
    void upsert(
            @Param("jobId") String jobId,
            @Param("boardId") String boardId,
            @Param("companyId") String companyId,
            @Param("title") String title,
            @Param("url") String url,
            @Param("locations") String[] locations,
            @Param("workMode") String workMode,
            @Param("sourceDate") String sourceDate,
            @Param("postedAt") Instant postedAt,
            @Param("firstSeenAt") Instant firstSeenAt,
            @Param("origin") String origin,
            @Param("version") int version);

    @Modifying
    void close(@Param("jobId") String jobId, @Param("closedAt") Instant closedAt, @Param("version") int version);
}
