package de.brasi.nova.taskmanagement.repository;

import de.brasi.nova.taskmanagement.entity.TaskPersonFirm;
import io.keel.framework.api.annotation.db.GlobalQuery;
import io.keel.framework.api.annotation.db.NovaQuery;
import io.keel.framework.api.repository.NovaRepository;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.query.Param;

/** Technische Projektion, globale Abrufe ausschliesslich unter runAsSystem. */
public interface TaskPersonFirmRepository extends NovaRepository<TaskPersonFirm> {
  /** Sperrt auch die Schluesselluecke bei gleichzeitiger Erstanlage einer Person. */
  @GlobalQuery(reason = "Identity-Abgleich je Person ueber alle Firmen unter runAsSystem.")
  @NovaQuery(
      value = "SELECT * FROM TASK_PERSON_FIRMA WHERE PERSON_REF = :personRef ORDER BY TENANT_ID",
      mssql =
          "SELECT * FROM [dbo].[TASK_PERSON_FIRMA] WITH (UPDLOCK, HOLDLOCK)"
              + " WHERE PERSON_REF = :personRef ORDER BY TENANT_ID")
  List<TaskPersonFirm> findForPersonForUpdate(@Param("personRef") UUID personRef);

  @GlobalQuery(reason = "Nach vollstaendigem Bulk fehlende Personen einzeln pruefen; nur UUIDs.")
  @NovaQuery(
      value =
          "SELECT DISTINCT PERSON_REF FROM TASK_PERSON_FIRMA WHERE ENTITY_STATUS = 'ACTIVE' ORDER BY PERSON_REF",
      mssql =
          "SELECT DISTINCT PERSON_REF FROM [dbo].[TASK_PERSON_FIRMA] WHERE ENTITY_STATUS = 'ACTIVE' ORDER BY PERSON_REF")
  List<UUID> findActivePersonRefs();
}
