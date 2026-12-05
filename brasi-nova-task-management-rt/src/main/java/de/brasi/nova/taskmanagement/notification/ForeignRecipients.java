package de.brasi.nova.taskmanagement.notification;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.UnaryOperator;

/**
 * Fremde Empfaenger einer Aufgabe je Firma samt dem Mute-Ergebnis aus derselben State-Lesung in X
 * (Intake #153, Thema 5 Teil 2). Liefert {@link ForeignRecipientReader}; {@link
 * NotificationMuteFilter#withoutMutedForeign} braucht damit keine zweite Lesung.
 *
 * @param recipientsByTenant Empfaenger je fremdem Mandanten X (nur Firmen mit mindestens einer
 *     Person), Mandanten aufsteigend, darin in der Zeilenfolge der Abfrage
 * @param mutedRefsByTenant stummgeschaltete Personen je fremdem Mandanten X ({@code IS_MUTED} im
 *     aktiven State in X); fehlt ein Mandant, ist dort niemand stumm
 */
public record ForeignRecipients(
    Map<Long, List<UUID>> recipientsByTenant, Map<Long, Set<UUID>> mutedRefsByTenant) {

  private static final ForeignRecipients EMPTY = new ForeignRecipients(Map.of(), Map.of());

  /**
   * Kompakter Konstruktor: beide Abbildungen sind Pflicht; sie werden unveraenderlich und nach
   * Mandant aufsteigend kopiert (Ordnung wie {@code PersonalScope#bumpAndSignal}).
   */
  public ForeignRecipients {
    recipientsByTenant =
        ForeignRecipients.<List<UUID>>sortedCopy(recipientsByTenant, List::copyOf);
    mutedRefsByTenant = ForeignRecipients.<Set<UUID>>sortedCopy(mutedRefsByTenant, Set::copyOf);
  }

  /**
   * Keine fremden Empfaenger.
   *
   * @return leeres Ergebnis
   */
  public static ForeignRecipients empty() {
    return EMPTY;
  }

  private static <V> Map<Long, V> sortedCopy(
      final Map<Long, ? extends V> source, final UnaryOperator<V> copy) {
    final TreeMap<Long, V> sorted = new TreeMap<>();
    source.forEach((tenantId, value) -> sorted.put(tenantId, copy.apply(value)));
    return Collections.unmodifiableMap(sorted);
  }
}
