package aisafe.slots.infrastructure.slotstore;

import aisafe.airports.domain.IataCode;
import aisafe.slots.domain.SlotReservation;
import aisafe.slots.domain.SlotReservationRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

/** The slots in the database shared by the replicas. Each statement commits on its own. */
@Repository
public class SlotReservationJdbcRepository implements SlotReservationRepository {

    private static final String SELECT = "SELECT flight_operation_id, airport_code, slot_hour, slot_number FROM departure_slot";

    private final SlotDatabase database;

    public SlotReservationJdbcRepository(SlotDatabase database) {
        this.database = database;
    }

    @Override
    public Optional<SlotReservation> findByFlightOperationId(String flightOperationId) {
        return database.jdbc().sql(SELECT + " WHERE flight_operation_id = ?")
                .param(flightOperationId)
                .query(SlotReservationJdbcRepository::toDomain).optional();
    }

    @Override
    public boolean saveIfFree(SlotReservation reservation) {
        try {
            save(reservation);
            return true;
        } catch (DuplicateKeyException taken) {
            // The slot number, or the flight operation, was already held. Any other failure (the
            // database down) is not "taken" and goes up as an error.
            return false;
        }
    }

    @Override
    public long count() {
        return database.jdbc().sql("SELECT count(*) FROM departure_slot").query(Long.class).single();
    }

    @Override
    public List<SlotReservation> findAll() {
        return database.jdbc().sql(SELECT).query(SlotReservationJdbcRepository::toDomain).list();
    }

    /** Only new reservations: a flight operation that already holds a slot is refused, not moved. */
    @Override
    public SlotReservation save(SlotReservation reservation) {
        database.jdbc().sql("""
                        INSERT INTO departure_slot (flight_operation_id, airport_code, slot_hour, slot_number)
                        VALUES (?, ?, ?, ?)""")
                .params(reservation.getFlightOperationId(), reservation.getAirport().getCode(),
                        reservation.getHour().atOffset(ZoneOffset.UTC), reservation.getSlotNumber())
                .update();
        return reservation;
    }

    @Override
    public void delete(SlotReservation reservation) {
        database.jdbc().sql("DELETE FROM departure_slot WHERE flight_operation_id = ?")
                .param(reservation.getFlightOperationId())
                .update();
    }

    private static SlotReservation toDomain(ResultSet row, int number) throws SQLException {
        return new SlotReservation(row.getString("flight_operation_id"), new IataCode(row.getString("airport_code")),
                row.getObject("slot_hour", OffsetDateTime.class).toInstant(), row.getInt("slot_number"));
    }
}
