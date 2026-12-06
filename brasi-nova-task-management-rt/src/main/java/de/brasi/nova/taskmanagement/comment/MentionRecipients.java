package de.brasi.nova.taskmanagement.comment;

import de.brasi.nova.taskmanagement.participant.Recipient;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Ergebnis der Ermittlung der Erwaehnungs-Empfaenger ({@link MentionRecipientService#admit}, auch
 * als {@link MentionRecipientService#collect} in einem Schritt).
 *
 * @param notifyTargets Personen, die eine MENTION bekommen: erwaehnte WRITE-Mitglieder und die per
 *     Erwaehnung aufgenommenen Personen; ohne Akteur und ohne den ausgenommenen Empfaenger
 * @param admitted Personen, die durch die Erwaehnung Beteiligte wurden (Teilmenge von {@code
 *     notifyTargets}); sie gehoeren zusaetzlich in Generation-Bump und Signal des Aufrufers
 * @param foreignTargets fremde MENTION-Ziele je (Firma X, UUID), eines je laufender, nicht
 *     ausgetretener fremder Beteiligung (Intake #153, B3); dieselbe Person kann in mehreren Firmen
 *     stehen. Sortiert nach der natuerlichen Ordnung von {@link Recipient}
 */
public record MentionRecipients(
    Set<UUID> notifyTargets, Set<UUID> admitted, Set<Recipient> foreignTargets) {

  /**
   * Kompakter Konstruktor: unveraenderliche Kopien; eigene Ziele in Eingangsreihenfolge, fremde
   * Ziele deterministisch sortiert.
   */
  public MentionRecipients {
    notifyTargets = Collections.unmodifiableSet(new LinkedHashSet<>(notifyTargets));
    admitted = Collections.unmodifiableSet(new LinkedHashSet<>(admitted));
    foreignTargets = Collections.unmodifiableSortedSet(new TreeSet<>(foreignTargets));
  }

  /**
   * Ohne fremde Ziele.
   *
   * @param notifyTargets Ziele der MENTION im Mandanten der Aufgabe
   * @param admitted per Erwaehnung Aufgenommene
   */
  public MentionRecipients(final Set<UUID> notifyTargets, final Set<UUID> admitted) {
    this(notifyTargets, admitted, Set.of());
  }
}
