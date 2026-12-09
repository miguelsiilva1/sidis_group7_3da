package aisafe.slots.infrastructure.persistence.jpa;

import org.springframework.data.jpa.repository.JpaRepository;

public interface SpringDataDepartureSlotRepository extends JpaRepository<DepartureSlotJpaEntity, String> {
}
