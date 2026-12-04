package de.brasi.nova.taskmanagement.entity;

import de.brasi.nova.taskmanagement.openapi.TaskManagementOpenApiGroups;
import io.keel.framework.api.annotation.db.NovaColumn;
import io.keel.framework.api.annotation.db.NovaTable;
import io.keel.framework.api.model.NovaEntity;
import io.keel.framework.api.scaffold.ScaffoldSchema;
import io.keel.framework.api.scaffold.ScaffoldSchemaConfig;
import io.keel.framework.api.scaffold.ScaffoldType;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Konzern-Kante (Mutter zu Tochter) der lokalen Verbund-Projektion (Intake #153, Thema 2), je
 * Mandant der beobachtenden Firma. Dieselbe Kante kann in zwei Mandanten liegen (Mutter und Tochter
 * unter verschiedenen Mandanten); beim Lesen gilt je Kante die Zeile mit der hoechsten {@code
 * QUELL_VERSION}, bei Gleichstand die mit dem spaeteren Abruf.
 *
 * <p>ENTITY_STATUS ACTIVE = Kante war im letzten Abruf enthalten; DEACTIVE = sie fehlte (geloescht
 * oder keine Konzern-Kante mehr). Der Status der Kante in application steht in {@code
 * KANTEN_STATUS}. Die Gueltigkeit wird beim Lesen zum Zeitpunkt ausgewertet. Read-only wie {@link
 * TaskFirmRelation}.
 */
@NovaTable(name = "TASK_KONZERN_KANTE")
@ScaffoldSchemaConfig(
    openApiGroupId = TaskManagementOpenApiGroups.TASK_MANAGEMENT,
    value = {@ScaffoldSchema(type = ScaffoldType.MODEL)})
@Getter
@Setter
@NoArgsConstructor
public class TaskGroupEdge extends NovaEntity<TaskGroupEdge> {

  private static final long serialVersionUID = 1L;

  /** UUID der Kante (FirmAssociation) in application. */
  @NovaColumn(name = "KANTE_REF", nullable = false)
  private UUID edgeRef;

  /** UUID der Mutter. */
  @NovaColumn(name = "MUTTER_REF", nullable = false)
  private UUID parentRef;

  /** UUID der Tochter. */
  @NovaColumn(name = "TOCHTER_REF", nullable = false)
  private UUID childRef;

  /** UUID der Verbundart in application, nur zur Auskunft. */
  @NovaColumn(name = "VERBUNDART_REF", nullable = true)
  private UUID associationTypeRef;

  /** Status der Kante in application (ENTITY_STATUS dort). */
  @NovaColumn(name = "KANTEN_STATUS", nullable = true, length = 255)
  private String edgeStatus;

  /** Beginn der Gueltigkeit (einschliesslich); leer = unbegrenzt. */
  @NovaColumn(name = "GUELTIG_AB", nullable = true)
  private LocalDate validFrom;

  /** Ende der Gueltigkeit (einschliesslich); leer = unbegrenzt. */
  @NovaColumn(name = "GUELTIG_BIS", nullable = true)
  private LocalDate validTo;

  /** VERSION der Kante in application beim uebernommenen Stand. */
  @NovaColumn(name = "QUELL_VERSION", nullable = false)
  private Integer sourceVersion;

  /** Startzeit des Abrufs, der den Stand lieferte. */
  @NovaColumn(name = "ABGERUFEN_AM", nullable = false)
  private LocalDateTime fetchedAt;
}
