package de.brasi.nova.taskmanagement.participant;

/**
 * Stand einer fremden Beteiligung an einer Aufgabe (Intake #153, Thema 5): ein Nutzer einer
 * betreuten Firma X ist Teilnehmer einer Aufgabe, die im Mandanten seines Dienstleisters liegt.
 */
public enum ForeignParticipationStatus {

  /** Fremder Teilnehmer, der Eigentuemer-Mandant ist gerade Dienstleister seiner Firma. */
  ACTIVE,

  /**
   * Fremder Teilnehmer, die Dienstleister-Beziehung ist beendet: Lesen wie Ausgetretene, kein
   * Bearbeiten, keine Benachrichtigung.
   */
  ENDED,

  /** Kein fremder Teilnehmer der Aufgabe (keine Zeile oder nur mandantengleiche Zeilen). */
  NONE
}
