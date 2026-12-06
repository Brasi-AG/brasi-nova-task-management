package de.brasi.nova.taskmanagement.participant;

/**
 * Grund, aus dem ein Nutzer einer fremden Firma Teilnehmer einer Aufgabe sein darf (Intake #153,
 * Thema 5). Jede {@link ForeignAdmissionRule} liefert genau einen Grund.
 *
 * <p>Heute gibt es {@link #PROVIDER} und {@link #GROUP}. Ein spaeterer Grund kommt als neuer Wert
 * mit eigener Regel dazu, ohne {@link ForeignParticipantPolicy} oder die Aufrufer umzubauen.
 */
public enum AdmissionReason {

  /** Der Eigentuemer-Mandant der Aufgabe ist gerade Dienstleister der fremden Firma. */
  PROVIDER,

  /**
   * Eigentuemer-Mandant und fremde Firma haben heute eine gemeinsame oberste Konzernmutter ({@link
   * GroupAdmissionRule}, Thema {@code tm-group-participants}).
   */
  GROUP
}
