package de.brasi.nova.taskmanagement.participant;

import java.util.Comparator;
import java.util.Objects;
import java.util.UUID;

/**
 * Empfaenger einer persoenlichen Schreibung (Benachrichtigung, Generation, Signal) mit seinem
 * Mandanten (Intake #153, Thema 5 Teil 2). Fremde Teilnehmer der Firma X haben ihre persoenlichen
 * Zeilen in X, nicht im Mandanten der Aufgabe.
 *
 * <p>Die natuerliche Ordnung (Mandant aufsteigend, darin UUID) ist die totale Ordnung, in der
 * {@link PersonalScope} persoenliche Zeilen sperrt.
 *
 * @param tenantId interne ID des Mandanten der Person ({@code PROD_FIRMA.ID})
 * @param ref UUID der Person ({@code PROD_BENUTZER.EXTERNALID})
 */
public record Recipient(long tenantId, UUID ref) implements Comparable<Recipient> {

  private static final Comparator<Recipient> ORDER =
      Comparator.comparingLong(Recipient::tenantId).thenComparing(Recipient::ref);

  /** Kompakter Konstruktor: die UUID der Person ist Pflicht. */
  public Recipient {
    Objects.requireNonNull(ref, "ref");
  }

  /**
   * Vergleicht nach Mandant aufsteigend, darin nach UUID ({@code UUID.compareTo}).
   *
   * @param other anderer Empfaenger
   * @return Vergleichsergebnis
   */
  @Override
  public int compareTo(final Recipient other) {
    return ORDER.compare(this, other);
  }
}
