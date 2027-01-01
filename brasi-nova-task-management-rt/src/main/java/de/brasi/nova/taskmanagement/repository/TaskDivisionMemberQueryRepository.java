package de.brasi.nova.taskmanagement.repository;

import de.brasi.nova.taskmanagement.personfirm.PersonFirmEligibilitySql;
import de.brasi.nova.taskmanagement.personfirm.PersonFirmSelectionQueries;
import io.keel.framework.api.annotation.db.NovaQuery;
import io.keel.framework.api.annotation.db.NovaQueryDelegate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.query.Param;

/**
 * KSF-Repository der Mitglieder der Abteilungs-Projektion ({@code TASK_ABTEILUNG_MITGLIED}, Intake
 * #190). Alle Queries sind ueber {@code :tenantId} an den Kontext-Mandanten gebunden.
 */
public interface TaskDivisionMemberQueryRepository extends BaseTaskDivisionMemberRepository {

  /**
   * Loescht die Mitglieder einer Abteilung physisch. Die Zeilen sind abgeleitete Daten ohne
   * fachliche Historie und werden bei jedem neuen Stand ersetzt (V15).
   *
   * @param divisionId interne ID des Abteilungskopfs ({@code TASK_ABTEILUNG.ID})
   * @return Zahl der geloeschten Zeilen
   */
  @NovaQuery(
      modifying = true,
      value =
          "DELETE FROM TASK_ABTEILUNG_MITGLIED WHERE TENANT_ID = :tenantId"
              + " AND ABTEILUNG_ID = :divisionId",
      mssql =
          "DELETE FROM [dbo].[TASK_ABTEILUNG_MITGLIED] WHERE TENANT_ID = :tenantId"
              + " AND ABTEILUNG_ID = :divisionId")
  int deleteByDivisionId(@Param("divisionId") Long divisionId);

  /** Bestehende Grenzpruefung bei ausgeschaltetem Abgleich: alle aktiven Rohmitglieder. */
  @NovaQuery(
      value =
          "SELECT DISTINCT TOP (:limit) MITARBEITER_REF FROM TASK_ABTEILUNG_MITGLIED"
              + " WHERE TENANT_ID = :tenantId AND ENTITY_STATUS = 'ACTIVE'"
              + " AND ABTEILUNG_ID IN (:divisionIds)",
      mssql =
          "SELECT DISTINCT TOP (:limit) MITARBEITER_REF FROM [dbo].[TASK_ABTEILUNG_MITGLIED]"
              + " WHERE TENANT_ID = :tenantId AND ENTITY_STATUS = 'ACTIVE'"
              + " AND ABTEILUNG_ID IN (:divisionIds)")
  List<UUID> findRawEmployeeRefsByDivisionIds(
      @Param("divisionIds") Collection<Long> divisionIds, @Param("limit") int limit);

  /** Aktive auswaehlbare Personen, vor der Groessengrenze mit derselben Regel wie die Vorschau. */
  @NovaQuery(
      value =
          "SELECT DISTINCT TOP (:limit) m.MITARBEITER_REF FROM TASK_ABTEILUNG_MITGLIED m"
              + " JOIN PROD_BENUTZER b ON b.EXTERNALID = m.MITARBEITER_REF"
              + " AND b.ENTITY_STATUS = 'ACTIVE' AND "
              + PersonFirmEligibilitySql.STANDARD
              + " WHERE m.TENANT_ID = :tenantId AND m.ENTITY_STATUS = 'ACTIVE'"
              + " AND m.ABTEILUNG_ID IN (:divisionIds)",
      mssql =
          "SELECT DISTINCT TOP (:limit) m.MITARBEITER_REF FROM [dbo].[TASK_ABTEILUNG_MITGLIED] m"
              + " JOIN [dbo].[PROD_BENUTZER] b ON b.EXTERNALID = m.MITARBEITER_REF"
              + " AND b.ENTITY_STATUS = 'ACTIVE' AND "
              + PersonFirmEligibilitySql.MSSQL
              + " WHERE m.TENANT_ID = :tenantId AND m.ENTITY_STATUS = 'ACTIVE'"
              + " AND m.ABTEILUNG_ID IN (:divisionIds)")
  List<UUID> findEligibleEmployeeRefsByDivisionIds(
      @Param("divisionIds") Collection<Long> divisionIds,
      @Param("limit") int limit,
      @Param("personFirmSyncEnabled") boolean personFirmSyncEnabled);

  /** Der Delegat bindet den Schalter fuer alle bestehenden Aufrufer. */
  @NovaQueryDelegate(implementation = PersonFirmSelectionQueries.class)
  List<UUID> findDistinctEmployeeRefsByDivisionIds(
      @Param("divisionIds") Collection<Long> divisionIds, @Param("limit") int limit);
}
