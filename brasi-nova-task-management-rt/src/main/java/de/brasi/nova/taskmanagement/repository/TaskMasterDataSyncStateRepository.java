package de.brasi.nova.taskmanagement.repository;

import de.brasi.nova.taskmanagement.entity.TaskMasterDataSyncState;
import io.keel.framework.api.annotation.db.GlobalQuery;
import io.keel.framework.api.annotation.db.NovaQuery;
import io.keel.framework.api.repository.NovaRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.query.Param;

/** KSF-Schreibweg und Schluesselsperre fuer Abrufe im technischen Mandanten. */
public interface TaskMasterDataSyncStateRepository extends NovaRepository<TaskMasterDataSyncState> {

  /** Sperrt auch die Schluesselluecke bei gleichzeitiger Erstanlage derselben UUID. */
  @GlobalQuery(
      reason = "Stammdaten-Abgleich: Abrufstand im technischen Mandanten, nur unter runAsSystem.")
  @NovaQuery(
      value =
          "SELECT * FROM TASK_STAMMDATEN_ABRUF"
              + " WHERE ART = :kind AND QUELL_REF = :sourceRef AND TENANT_ID = :technicalTenantId",
      mssql =
          "SELECT * FROM [dbo].[TASK_STAMMDATEN_ABRUF] WITH (UPDLOCK, HOLDLOCK)"
              + " WHERE ART = :kind AND QUELL_REF = :sourceRef AND TENANT_ID = :technicalTenantId")
  Optional<TaskMasterDataSyncState> findForUpdate(
      @Param("kind") String kind,
      @Param("sourceRef") UUID sourceRef,
      @Param("technicalTenantId") long technicalTenantId);

  /** Fehler verschwinden erst nach einem erfolgreichen spaeteren Abruf. */
  @GlobalQuery(
      reason =
          "Nachtlauf: Fehler ohne lokale Firma im technischen Mandanten lesen, nur runAsSystem.")
  @NovaQuery(
      value =
          "SELECT * FROM TASK_STAMMDATEN_ABRUF WHERE TENANT_ID = :technicalTenantId"
              + " AND ERGEBNIS IN ('ERROR', 'CONFLICT') ORDER BY ART, QUELL_REF",
      mssql =
          "SELECT * FROM [dbo].[TASK_STAMMDATEN_ABRUF] WHERE TENANT_ID = :technicalTenantId"
              + " AND ERGEBNIS IN ('ERROR', 'CONFLICT') ORDER BY ART, QUELL_REF")
  List<TaskMasterDataSyncState> findFailures(@Param("technicalTenantId") long technicalTenantId);
}
