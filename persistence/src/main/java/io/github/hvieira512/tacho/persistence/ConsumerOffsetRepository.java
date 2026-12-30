package io.github.hvieira512.tacho.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

public interface ConsumerOffsetRepository extends JpaRepository<ConsumerOffset, ConsumerOffset.Key> {}
