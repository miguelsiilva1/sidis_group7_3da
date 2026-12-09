package aisafe.slots.infrastructure.persistence.jpa;

import aisafe.airports.domain.IataCode;
import aisafe.slots.domain.SlotReservation;
import aisafe.slots.domain.SlotReservationRepository;
import jakarta.persistence.EntityExistsException;
import jakarta.persistence.EntityManager;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Optional;

@Repository
@Profile("jpa")
public class SlotReservationJpaRepository implements SlotReservationRepository {

    private final SpringDataDepartureSlotRepository springRepo;
    private final EntityManager entityManager;
    /** saveIfFree writes in a transaction of its own: a refused insert must not undo the caller's. */
    private final TransactionTemplate ownTransaction;

    public SlotReservationJpaRepository(SpringDataDepartureSlotRepository springRepo, EntityManager entityManager,
                                        PlatformTransactionManager transactionManager) {
        this.springRepo = springRepo;
        this.entityManager = entityManager;
        this.ownTransaction = new TransactionTemplate(transactionManager);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public Optional<SlotReservation> findByFlightOperationId(String flightOperationId) {
        return springRepo.findById(flightOperationId).map(SlotReservationJpaRepository::toDomain);
    }

    @Override
    public boolean saveIfFree(SlotReservation reservation) {
        try {
            // persist, never merge: a flight operation that already holds a slot must be refused, not moved
            ownTransaction.executeWithoutResult(status -> {
                entityManager.persist(toEntity(reservation));
                entityManager.flush();
            });
            return true;
        } catch (DataIntegrityViolationException | EntityExistsException | ConstraintViolationException taken) {
            // The slot number, or the flight operation, was already held. Any other failure (the
            // database down) is not "taken" and goes up as an error.
            return false;
        }
    }

    @Override
    public long count() {
        return springRepo.count();
    }

    @Override
    public List<SlotReservation> findAll() {
        return springRepo.findAll().stream().map(SlotReservationJpaRepository::toDomain).toList();
    }

    @Override
    public SlotReservation save(SlotReservation reservation) {
        springRepo.save(toEntity(reservation));
        return reservation;
    }

    @Override
    public void delete(SlotReservation reservation) {
        springRepo.deleteById(reservation.getFlightOperationId());
    }

    private static DepartureSlotJpaEntity toEntity(SlotReservation r) {
        return new DepartureSlotJpaEntity(r.getFlightOperationId(), r.getAirport().getCode(), r.getHour(), r.getSlotNumber());
    }

    private static SlotReservation toDomain(DepartureSlotJpaEntity e) {
        return new SlotReservation(e.getFlightOperationId(), new IataCode(e.getAirportCode()), e.getSlotHour(), e.getSlotNumber());
    }
}
