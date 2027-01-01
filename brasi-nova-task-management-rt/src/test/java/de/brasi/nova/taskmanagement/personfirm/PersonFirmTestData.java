package de.brasi.nova.taskmanagement.personfirm;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** Synthetische Paare fuer Wegwerf-Datenbanken; die Personen-UUID bleibt global eindeutig. */
public final class PersonFirmTestData {
  private PersonFirmTestData() {}

  public static void seedPair(
      final JdbcTemplate jdbc, final long id, final UUID person, final long tenantId) {
    jdbc.update(
        "IF NOT EXISTS (SELECT 1 FROM TASK_PERSON_FIRMA WHERE PERSON_REF = ? AND TENANT_ID = ?)"
            + " INSERT INTO TASK_PERSON_FIRMA (ID, TENANT_ID, PERSON_REF, ABGERUFEN_AM) VALUES (?, ?, ?, '2027-01-01T10:00:00')",
        person.toString(),
        tenantId,
        id,
        tenantId,
        person.toString());
  }
}
