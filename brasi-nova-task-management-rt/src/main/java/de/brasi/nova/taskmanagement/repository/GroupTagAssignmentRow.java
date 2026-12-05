package de.brasi.nova.taskmanagement.repository;

import java.util.UUID;

/**
 * Projektionszeile der Abfrage {@code findGroupTagRowsByTaskIds} (Intake #153, Thema 4): je aktiver
 * Zuordnung eines Verbund-Tags ({@code TASK_TAG.TENANT_ID <> 0}) genau eine Zeile mit allem, was
 * die Sichtbarkeitspruefung der Anzeige braucht.
 *
 * <p>Kein {@code @NovaTable}-Entity -&gt; KSF mappt ueber den {@code NovaDtoRowMapper} die
 * SQL-Aliase per Konstruktor (Record-Komponentennamen). Alle Werte stammen aus derselben
 * Ergebniszeile.
 *
 * @param taskId interne Aufgaben-ID ({@code TASK_TAG_ASSIGNMENT.TASK_ID})
 * @param tagId interne Tag-ID ({@code TASK_TAG_ASSIGNMENT.TAG_ID})
 * @param tagUuid externe UUID des Tags ({@code TASK_TAG.EXTERNALID})
 * @param ownerTenantId Eigentuemer des Tags ({@code TASK_TAG.TENANT_ID}, oberste Mutter)
 * @param settingFirmId Firma, die die Zuordnung gesetzt hat ({@code SETZENDE_FIRMA_ID})
 */
public record GroupTagAssignmentRow(
    Long taskId, Long tagId, UUID tagUuid, Long ownerTenantId, Long settingFirmId) {}
