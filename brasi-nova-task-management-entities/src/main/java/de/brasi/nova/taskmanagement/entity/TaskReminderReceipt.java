package de.brasi.nova.taskmanagement.entity;

import de.brasi.nova.taskmanagement.openapi.TaskManagementOpenApiGroups;
import io.keel.framework.api.annotation.db.NovaColumn;
import io.keel.framework.api.annotation.db.NovaTable;
import io.keel.framework.api.model.NovaEntity;
import io.keel.framework.api.scaffold.ScaffoldSchema;
import io.keel.framework.api.scaffold.ScaffoldSchemaConfig;
import io.keel.framework.api.scaffold.ScaffoldType;
import java.time.LocalDate;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Idempotenz-Quittung des Due-Reminder-Schedulers: genau eine DUE-Benachrichtigung pro (Mandant der
 * Aufgabe, Aufgabe, Empfaengermandant, Empfaenger, Faelligkeitstag). UNIQUE-Constraint {@code
 * UQ_TASK_REMINDER_IDEMPOTENZ} ueber {@code (TENANT_ID, TASK_ID, RECIPIENT_TENANT_ID,
 * RECIPIENT_REF, OCCURRENCE_DATE)} in Flyway (V1, erweitert in V20, Intake #153): dieselbe Person
 * als fremde Teilnehmerin in Firma X und Y erhaelt je eine Erinnerung.
 */
@NovaTable(name = "TASK_REMINDER_RECEIPT")
@ScaffoldSchemaConfig(
    openApiGroupId = TaskManagementOpenApiGroups.TASK_MANAGEMENT,
    value = {@ScaffoldSchema(type = ScaffoldType.MODEL)})
@Getter
@Setter
@NoArgsConstructor
public class TaskReminderReceipt extends NovaEntity<TaskReminderReceipt> {

  private static final long serialVersionUID = 1L;

  /** Referenz auf die Aufgabe. */
  @NovaColumn(name = "TASK_ID", nullable = false)
  private Long taskId;

  /** UUID des Empfaengers (PROD_BENUTZER.EXTERNALID). */
  @NovaColumn(name = "RECIPIENT_REF", nullable = false)
  private UUID recipientRef;

  /**
   * Mandant des Empfaengers: Mandant D der Aufgabe fuer eigene Assignees, die fremde Firma X fuer
   * fremde Assignees (Intake #153). Kein Fremdschluessel, wie {@code PARTICIPANT_TENANT_ID}.
   */
  @NovaColumn(name = "RECIPIENT_TENANT_ID", nullable = false)
  private Long recipientTenantId;

  /** Faelligkeitstag, fuer den die Erinnerung ausgeloest wurde. */
  @NovaColumn(name = "OCCURRENCE_DATE", nullable = false)
  private LocalDate occurrenceDate;
}
