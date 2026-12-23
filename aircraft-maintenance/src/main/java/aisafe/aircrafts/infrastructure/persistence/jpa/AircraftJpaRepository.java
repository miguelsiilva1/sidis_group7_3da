package aisafe.aircrafts.infrastructure.persistence.jpa;

import aisafe.aircrafts.domain.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

@Repository
@Profile("jpa")
public class AircraftJpaRepository implements AircraftRepository {

    private final SpringDataAircraftRepository springRepo;
    private final SpringDataAircraftModelRepository modelSpringRepo;

    public AircraftJpaRepository(SpringDataAircraftRepository springRepo, SpringDataAircraftModelRepository modelSpringRepo) {
        this.springRepo = springRepo;
        this.modelSpringRepo = modelSpringRepo;
    }

    @Override
    public long count() {
        return springRepo.count();
    }

    @Override
    public Optional<Aircraft> findByRegistrationNumber(RegistrationNumber number) {
        return springRepo.findByRegistrationNumber(new RegistrationNumberJpaEmbeddable(number.getNumber()))
                .map(jpa -> AircraftMapper.toDomain(jpa, AircraftModelMapper.toDomain(jpa.getModel())));
    }

    @Override
    public boolean existsByRegistrationNumber(RegistrationNumber number) {
        return springRepo.existsByRegistrationNumber(new RegistrationNumberJpaEmbeddable(number.getNumber()));
    }

    @Override
    public List<Aircraft> findAll() {
        return springRepo.findAll().stream()
                .map(jpa -> AircraftMapper.toDomain(jpa, AircraftModelMapper.toDomain(jpa.getModel())))
                .collect(Collectors.toList());
    }

    @Override
    public Aircraft save(Aircraft aircraft) {
        AircraftJpaEntity existingEntity = springRepo.findByRegistrationNumber(
                new RegistrationNumberJpaEmbeddable(aircraft.getRegistrationNumber().getNumber()))
                .orElse(null);

        AircraftModelJpaEntity managedModel = modelSpringRepo.findByModelName(aircraft.getModel().getModelName())
                .orElseThrow(() -> new AircraftModelNotFoundException(
                        "Aircraft model not found in DB: " + aircraft.getModel().getModelName()));

        AircraftJpaEntity newJpaData = AircraftMapper.toJpa(aircraft, managedModel);

        if (existingEntity != null) {
            newJpaData.setId(existingEntity.getId());
            newJpaData.setVersion(existingEntity.getVersion());
        }

        // Written only by the projection of the event store (AircraftTableProjection), on every
        // replica: no A1 replication and no aircraft.* event from here (AircraftEventPublication)
        springRepo.saveAndFlush(newJpaData);
        return aircraft;
    }

    @Override
    public Long findVersionFor(RegistrationNumber reg) {
        return springRepo.findByRegistrationNumber(new RegistrationNumberJpaEmbeddable(reg.getNumber()))
                .map(AircraftJpaEntity::getVersion)
                .orElse(0L);
    }

    @Override
    public void delete(Aircraft aircraft) {
        AircraftJpaEntity jpaEntity = springRepo.findByRegistrationNumber(new RegistrationNumberJpaEmbeddable(aircraft.getRegistrationNumber().getNumber()))
                .orElseThrow(() -> new AircraftNotFoundException("Aircraft not found: " + aircraft.getRegistrationNumber().getNumber()));
        springRepo.delete(jpaEntity);
    }
}
