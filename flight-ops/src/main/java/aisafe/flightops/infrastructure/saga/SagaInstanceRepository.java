package aisafe.flightops.infrastructure.saga;

import aisafe.flights.domain.SagaStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;

@Repository
public interface SagaInstanceRepository extends JpaRepository<SagaInstanceJpaEntity, String> {

    List<SagaInstanceJpaEntity> findByStatusInAndUpdatedAtBefore(Collection<SagaStatus> statuses, OffsetDateTime threshold);

    List<SagaInstanceJpaEntity> findByAircraftRegistrationAndStatusIn(String aircraftRegistration, Collection<SagaStatus> statuses);
}
