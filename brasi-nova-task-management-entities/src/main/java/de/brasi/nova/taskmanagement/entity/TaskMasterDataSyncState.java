package de.brasi.nova.taskmanagement.entity;

import de.brasi.nova.taskmanagement.entity.query.QTaskMasterDataSyncState;
import io.keel.framework.api.annotation.db.NovaColumn;
import io.keel.framework.api.annotation.db.NovaQClass;
import io.keel.framework.api.annotation.db.NovaTable;
import io.keel.framework.api.model.NovaEntity;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Abrufstand je Application-Objekt im technischen KSF-Mandanten, ohne Ereignis-Quittung. */
@NovaTable(name = "TASK_STAMMDATEN_ABRUF")
@NovaQClass(QTaskMasterDataSyncState.class)
@Getter
@Setter
@NoArgsConstructor
public class TaskMasterDataSyncState extends NovaEntity<TaskMasterDataSyncState> {

  private static final long serialVersionUID = 1L;

  /** Objektart FIRM oder EMPLOYEE. */
  @NovaColumn(name = "ART", nullable = false, length = 20)
  private String kind;

  /** EXTERNALID des Objekts in Application. */
  @NovaColumn(name = "QUELL_REF", nullable = false)
  private UUID sourceRef;

  /** Mandanten-UUID des geprueften Signals beziehungsweise Abrufs. */
  @NovaColumn(name = "MANDANT_REF", nullable = false)
  private UUID tenantRef;

  /** Start des zuletzt angenommenen Abrufs in der Persistenz-Zone. */
  @NovaColumn(name = "ABRUFSTART", nullable = false)
  private LocalDateTime fetchStartedAt;

  /** APPLIED, SKIPPED, ERROR oder CONFLICT. */
  @NovaColumn(name = "ERGEBNIS", nullable = false, length = 20)
  private String outcome;

  /** Technischer Fehlercode, ohne Antwortinhalt, Namen oder Login. */
  @NovaColumn(name = "FEHLERGRUND", nullable = true, length = 255)
  private String errorReason;
}
