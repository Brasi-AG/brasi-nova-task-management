package de.brasi.nova.taskmanagement.repository;

import java.util.UUID;

/**
 * Projektionszeile der Abfrage {@code findUuidsByIds}: je Aufgabe genau EIN {@code (taskId,
 * taskUuid)}-Paar, mandantenuebergreifend gelesen (Benachrichtigungen fremder Teilnehmer zeigen auf
 * Aufgaben des Dienstleisters).
 *
 * <p>Kein {@code @NovaTable}-Entity und kein Skalar -> KSF mappt ueber den {@code NovaDtoRowMapper}
 * die SQL-Aliase {@code taskId}/{@code taskUuid} per Konstruktor (Record-Komponentennamen, {@code
 * -parameters} im Build gesetzt). Beide Werte stammen aus DERSELBEN Zeile, die Paarung ist damit
 * gesichert.
 *
 * @param taskId interne Aufgaben-ID ({@code TASK.ID})
 * @param taskUuid externe UUID der Aufgabe ({@code TASK.EXTERNALID})
 */
public record TaskIdUuidRow(Long taskId, UUID taskUuid) {}
