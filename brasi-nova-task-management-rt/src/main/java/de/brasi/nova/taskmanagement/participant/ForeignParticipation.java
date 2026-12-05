package de.brasi.nova.taskmanagement.participant;

import java.util.Objects;

/**
 * Ergebnis der Pruefung „Nutzer ist fremder Teilnehmer der Aufgabe, aktiv oder beendet“ (Intake
 * #153, Thema 5; Schnittstelle fuer Thema 6 {@code tm-provider-task-tags}).
 *
 * @param status Stand der fremden Beteiligung
 * @param firmTenantId Firma der Beteiligung ({@code PARTICIPANT_TENANT_ID}, interne ID der Firma
 *     X); {@code null} bei {@link ForeignParticipationStatus#NONE}
 * @param exited ob der Teilnehmer selbst ausgetreten ist ({@code EXIT_KIND} gesetzt)
 */
public record ForeignParticipation(
    ForeignParticipationStatus status, Long firmTenantId, boolean exited) {

  private static final ForeignParticipation NONE =
      new ForeignParticipation(ForeignParticipationStatus.NONE, null, false);

  /**
   * Kompakter Konstruktor: Status Pflicht; eine Firma genau dann, wenn eine fremde Beteiligung
   * besteht.
   */
  public ForeignParticipation {
    Objects.requireNonNull(status, "status");
    if ((status == ForeignParticipationStatus.NONE) != (firmTenantId == null)) {
      throw new IllegalArgumentException(
          "Firma der Beteiligung genau bei fremder Beteiligung erwartet: " + status);
    }
  }

  /**
   * Ergebnis ohne fremde Beteiligung.
   *
   * @return das gemeinsame NONE-Ergebnis
   */
  public static ForeignParticipation none() {
    return NONE;
  }

  /**
   * Ob der Nutzer fremder Teilnehmer ist, aktiv oder beendet.
   *
   * @return {@code true} bei {@code ACTIVE} oder {@code ENDED}
   */
  public boolean isForeign() {
    return status != ForeignParticipationStatus.NONE;
  }

  /**
   * Ob der fremde Teilnehmer lesen darf: aktiv oder beendet, auch nach eigenem Austritt (wie
   * Ausgetretene).
   *
   * @return {@code true} bei fremder Beteiligung
   */
  public boolean mayRead() {
    return isForeign();
  }

  /**
   * Ob der fremde Teilnehmer bearbeiten darf und Benachrichtigungen bekommt: nur bei laufender
   * Beziehung und ohne eigenen Austritt.
   *
   * @return {@code true} bei {@code ACTIVE} und nicht ausgetreten
   */
  public boolean mayWrite() {
    return status == ForeignParticipationStatus.ACTIVE && !exited;
  }
}
