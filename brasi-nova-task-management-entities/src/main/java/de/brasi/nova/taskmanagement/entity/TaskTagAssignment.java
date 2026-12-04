package de.brasi.nova.taskmanagement.entity;

import de.brasi.nova.taskmanagement.openapi.TaskManagementOpenApiGroups;
import io.keel.framework.api.annotation.db.NovaColumn;
import io.keel.framework.api.annotation.db.NovaFkScope;
import io.keel.framework.api.annotation.db.NovaForeignKey;
import io.keel.framework.api.annotation.db.NovaTable;
import io.keel.framework.api.model.NovaEntity;
import io.keel.framework.api.scaffold.ScaffoldSchema;
import io.keel.framework.api.scaffold.ScaffoldSchemaConfig;
import io.keel.framework.api.scaffold.ScaffoldType;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Zuordnung eines Tags (global oder Verbund-Tag) zu einer Aufgabe.
 *
 * <p>{@code settingFirmId} haelt die Firma fest, die die Zuordnung gesetzt hat (Intake #153, Thema
 * 4). Die Sichtbarkeit einer Verbund-Tag-Zuordnung richtet sich nach dieser Firma und dem
 * Eigentuemer des Tags.
 */
@NovaTable(name = "TASK_TAG_ASSIGNMENT")
@ScaffoldSchemaConfig(
    openApiGroupId = TaskManagementOpenApiGroups.TASK_MANAGEMENT,
    value = {@ScaffoldSchema(type = ScaffoldType.MODEL)})
@Getter
@Setter
@NoArgsConstructor
public class TaskTagAssignment extends NovaEntity<TaskTagAssignment> {

  private static final long serialVersionUID = 1L;

  /** Referenz auf die Aufgabe (Tenant der Aufgabe). */
  @NovaColumn(name = "TASK_ID", nullable = false)
  private Long taskId;

  /** FK auf den globalen {@code TASK_TAG}-Katalog (Tenant 0). */
  @NovaColumn(
      name = "TAG_ID",
      nullable = false,
      foreignKey = @NovaForeignKey(referencedEntity = TaskTag.class))
  @NovaFkScope(mode = NovaFkScope.Mode.GLOBAL)
  private Long tagId;

  /**
   * Setzende Firma ({@code PROD_FIRMA.ID}). Der FK liegt nur in der Datenbank (V19); bewusst ohne
   * {@code @NovaForeignKey}, damit der Wert beim Reaktivieren einer Zuordnung aktualisierbar
   * bleibt.
   */
  @NovaColumn(name = "SETZENDE_FIRMA_ID", nullable = false)
  private Long settingFirmId;
}
