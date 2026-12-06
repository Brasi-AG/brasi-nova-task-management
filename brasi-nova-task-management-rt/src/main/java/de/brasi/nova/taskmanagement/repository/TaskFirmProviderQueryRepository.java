package de.brasi.nova.taskmanagement.repository;

import de.brasi.nova.taskmanagement.entity.TaskFirmProvider;
import io.keel.framework.api.annotation.db.GlobalQuery;
import io.keel.framework.api.annotation.db.NovaQuery;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.query.Param;

/**
 * KSF-Repository des Dienstleister-Verlaufs ({@code TASK_FIRMA_DIENSTLEISTER}, Intake #153, Thema
 * 2). {@link #findOpen} ist ueber {@code :tenantId} an den Kontext-Mandanten gebunden, {@link
 * #findPeriodsOfFirm} ist {@code @GlobalQuery} und laeuft nur unter {@code runAsSystem}.
 */
public interface TaskFirmProviderQueryRepository extends BaseTaskFirmProviderRepository {

  /**
   * Laufender Zeitraum ({@code ENDE} leer) der Firma im Kontext-Mandanten. Der Unique-Index {@code
   * UX_TASK_FIRMA_DIENSTLEISTER_OFFEN} erlaubt hoechstens einen; der Aufrufer haelt die Sperre des
   * Firmenkopfs.
   *
   * @param firmRef UUID der Firma in application
   * @return der laufende Zeitraum, leer ohne Dienstleister
   */
  @NovaQuery(
      value =
          "SELECT * FROM TASK_FIRMA_DIENSTLEISTER WHERE TENANT_ID = :tenantId"
              + " AND FIRMA_REF = :firmRef AND ENDE IS NULL",
      mssql =
          "SELECT * FROM [dbo].[TASK_FIRMA_DIENSTLEISTER] WHERE TENANT_ID = :tenantId"
              + " AND FIRMA_REF = :firmRef AND ENDE IS NULL")
  Optional<TaskFirmProvider> findOpen(@Param("firmRef") UUID firmRef);

  /**
   * Alle Dienstleister-Zeitraeume einer Firma in allen Mandanten (Lesen: Dienstleister zu einem
   * Zeitpunkt, aktueller Dienstleister). {@code BEGINN} einschliesslich, {@code ENDE}
   * ausschliesslich, leer = laufend.
   *
   * @param firmRef UUID der Firma in application
   * @return die Zeitraeume, nach Beginn und ID sortiert
   */
  @GlobalQuery(
      reason =
          "Dienstleister-Lesen: die Firma kann im Mandanten des Lesenden fehlen; liefert nur den"
              + " Verlauf der angefragten Firma.")
  @NovaQuery(
      value =
          "SELECT * FROM TASK_FIRMA_DIENSTLEISTER WHERE FIRMA_REF = :firmRef"
              + " AND ENTITY_STATUS = 'ACTIVE' ORDER BY BEGINN, ID",
      mssql =
          "SELECT * FROM [dbo].[TASK_FIRMA_DIENSTLEISTER] WHERE FIRMA_REF = :firmRef"
              + " AND ENTITY_STATUS = 'ACTIVE' ORDER BY BEGINN, ID")
  List<TaskFirmProvider> findPeriodsOfFirm(@Param("firmRef") UUID firmRef);

  /**
   * Alle aktiven Dienstleister-Zeitraeume der Firmen, die {@code providerRef} je als Dienstleister
   * hatten, in allen Mandanten (Aufzaehlung der aktuell betreuten Firmen, Thema {@code
   * tm-foreign-participant-picker}). Je Firma kommt ihr ganzer Verlauf, auch Zeilen anderer
   * Dienstleister, damit der Aufrufer dieselbe Auswahl wie bei {@link #findPeriodsOfFirm} trifft.
   *
   * @param providerRef UUID des Dienstleisters in application
   * @return die Zeitraeume, nach Firma, Beginn und ID sortiert
   */
  @GlobalQuery(
      reason =
          "Dienstleister-Lesen: die betreuten Firmen liegen in fremden Mandanten; liefert nur den"
              + " Verlauf der Firmen, die der angefragte Dienstleister je betreut hat.")
  @NovaQuery(
      value =
          "SELECT * FROM TASK_FIRMA_DIENSTLEISTER WHERE ENTITY_STATUS = 'ACTIVE'"
              + " AND FIRMA_REF IN (SELECT FIRMA_REF FROM TASK_FIRMA_DIENSTLEISTER"
              + " WHERE DIENSTLEISTER_REF = :providerRef AND ENTITY_STATUS = 'ACTIVE')"
              + " ORDER BY FIRMA_REF, BEGINN, ID",
      mssql =
          "SELECT * FROM [dbo].[TASK_FIRMA_DIENSTLEISTER] WHERE ENTITY_STATUS = 'ACTIVE'"
              + " AND FIRMA_REF IN (SELECT FIRMA_REF FROM [dbo].[TASK_FIRMA_DIENSTLEISTER]"
              + " WHERE DIENSTLEISTER_REF = :providerRef AND ENTITY_STATUS = 'ACTIVE')"
              + " ORDER BY FIRMA_REF, BEGINN, ID")
  List<TaskFirmProvider> findPeriodsOfFirmsServedBy(@Param("providerRef") UUID providerRef);
}
