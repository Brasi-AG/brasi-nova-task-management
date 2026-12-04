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
 * Zeitraum, in dem eine Firma einen Dienstleister hatte (Intake #153, Thema 2). application fuehrt
 * keinen Verlauf; task-management schreibt Beginn und Ende selbst mit (Abrufstart des Stands, der
 * den Wechsel zeigte). Je Firma hoechstens eine offene Zeile ({@code ENDE} leer). Read-only wie
 * {@link TaskFirmRelation}.
 */
@NovaTable(name = "TASK_FIRMA_DIENSTLEISTER")
@ScaffoldSchemaConfig(
    openApiGroupId = TaskManagementOpenApiGroups.TASK_MANAGEMENT,
    value = {@ScaffoldSchema(type = ScaffoldType.MODEL)})
@Getter
@Setter
@NoArgsConstructor
public class TaskFirmProvider extends NovaEntity<TaskFirmProvider> {

  private static final long serialVersionUID = 1L;

  /** UUID der betreuten Firma. */
  @NovaColumn(name = "FIRMA_REF", nullable = false)
  private UUID firmRef;

  /** UUID des Dienstleisters. */
  @NovaColumn(name = "DIENSTLEISTER_REF", nullable = false)
  private UUID providerRef;

  /** Beginn (einschliesslich). */
  @NovaColumn(name = "BEGINN", nullable = false)
  private LocalDateTime startsAt;

  /** Ende (ausschliesslich); leer = laufend. */
  @NovaColumn(name = "ENDE", nullable = true)
  private LocalDateTime endsAt;
}
