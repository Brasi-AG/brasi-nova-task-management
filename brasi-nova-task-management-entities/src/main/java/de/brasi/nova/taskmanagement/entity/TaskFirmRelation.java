package de.brasi.nova.taskmanagement.entity;

import de.brasi.nova.taskmanagement.openapi.TaskManagementOpenApiGroups;
import io.keel.framework.api.annotation.db.NovaColumn;
import io.keel.framework.api.annotation.db.NovaTable;
import io.keel.framework.api.model.NovaEntity;
import io.keel.framework.api.scaffold.ScaffoldSchema;
import io.keel.framework.api.scaffold.ScaffoldSchemaConfig;
import io.keel.framework.api.scaffold.ScaffoldType;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Kopf der lokalen Firmenbeziehungs-Projektion je Mandant und Firma (Intake #153, Thema 2).
 * ACTIVE = Firma bei application unter diesem Mandanten bekannt (Abruf 200, auch inaktive Firma);
 * DEACTIVE = letzter Abruf 404.
 *
 * <p>Read-only: geschrieben wird nur ueber den Firmenbeziehungs-Abgleich, nie ueber eine
 * oeffentliche Route (nur {@link ScaffoldType#MODEL}).
 */
@NovaTable(name = "TASK_VERBUND_FIRMA")
@ScaffoldSchemaConfig(
    openApiGroupId = TaskManagementOpenApiGroups.TASK_MANAGEMENT,
    value = {@ScaffoldSchema(type = ScaffoldType.MODEL)})
@Getter
@Setter
@NoArgsConstructor
public class TaskFirmRelation extends NovaEntity<TaskFirmRelation> {

  private static final long serialVersionUID = 1L;

  /** UUID der Firma in application. */
  @NovaColumn(name = "FIRMA_REF", nullable = false)
  private UUID firmRef;

  /** VERSION der Firma in application beim uebernommenen Stand (0 = nie mit 200 gesehen). */
  @NovaColumn(name = "QUELL_VERSION", nullable = false)
  private Integer sourceVersion;

  /** Status der Firma in application (ENTITY_STATUS dort); leer nach 404. */
  @NovaColumn(name = "FIRMA_STATUS", nullable = true, length = 255)
  private String firmStatus;

  /** Aktueller Dienstleister laut application; leer = Eigenbearbeitung oder 404. */
  @NovaColumn(name = "DIENSTLEISTER_REF", nullable = true)
  private UUID providerRef;

  /** Startzeit des Abrufs, der den Stand lieferte; ein spaeterer Abruf gewinnt. */
  @NovaColumn(name = "ABGERUFEN_AM", nullable = false)
  private LocalDateTime fetchedAt;
}
