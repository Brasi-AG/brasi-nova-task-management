package de.brasi.nova.taskmanagement.participant.model;

import io.keel.framework.api.validation.EntityValidationException;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Gemeinsame Pruefung des Firmenfelds je Nutzer ({@code participantFirms} in {@link
 * ParticipantAddInput}, {@code assigneeFirms} in {@link AssigneeUpdateInput}; Intake #153, Thema
 * 5).
 *
 * <p>Das Feld ordnet einer Nutzer-UUID die UUID der Firma zu, aus der der Nutzer stammt. Fehlt ein
 * Nutzer im Feld, gilt der Mandant der Aufgabe. Ob ein Nutzer einer fremden Firma aufgenommen
 * werden darf, entscheidet der Service ueber die Aufnahme-Regeln; hier wird nur die Form geprueft.
 */
final class ParticipantFirms {

  /**
   * Obergrenze fuer die rohe Laenge einer Paarliste; konsistent zu den Obergrenzen von {@code
   * participantIds} und {@code assignees}.
   */
  static final int MAX_MEMBERSHIPS = 100;

  private ParticipantFirms() {}

  /**
   * Prueft das Firmenfeld gegen die Liste der genannten Nutzer.
   *
   * @param firms Firmenfeld aus der Anfrage (Nutzer-UUID -> Firmen-UUID), darf {@code null} sein
   * @param ids genannte Nutzer-UUIDs der Anfrage (bereits geprueft, nicht {@code null})
   * @param field Feldname fuer die Fehlermeldung
   * @return unveraenderliche Kopie des Felds; leere Map, wenn {@code firms} {@code null} ist
   * @throws EntityValidationException bei {@code null}-Schluessel, {@code null}-Wert oder einem
   *     Schluessel, der nicht unter den genannten Nutzern steht
   */
  static Map<UUID, UUID> validFirms(
      final Map<UUID, UUID> firms, final Collection<UUID> ids, final String field) {
    if (firms == null) {
      return Map.of();
    }
    for (final Map.Entry<UUID, UUID> entry : firms.entrySet()) {
      if (entry.getKey() == null || entry.getValue() == null) {
        throw new EntityValidationException(
            "Das Feld '" + field + "' darf keine null-Schluessel oder null-Werte enthalten.");
      }
      if (!ids.contains(entry.getKey())) {
        throw new EntityValidationException(
            "Das Feld '"
                + field
                + "' darf nur Firmen fuer Benutzer enthalten, die in derselben Anfrage genannt"
                + " sind.");
      }
    }
    return Map.copyOf(firms);
  }

  /**
   * Prueft die Paarliste (Person, Firma) gegen die Liste der genannten Nutzer (Thema {@code
   * tm-multi-firm-participation}).
   *
   * @param memberships Paarliste aus der Anfrage, darf {@code null} sein
   * @param ids genannte Nutzer-UUIDs der Anfrage (bereits geprueft, nicht {@code null})
   * @param field Feldname fuer die Fehlermeldung
   * @return unveraenderliche, deduplizierte Kopie in Anfragereihenfolge; leere Liste, wenn {@code
   *     memberships} {@code null} ist
   * @throws EntityValidationException bei mehr als {@link #MAX_MEMBERSHIPS} Eintraegen (roh), bei
   *     einem {@code null}-Element, einem {@code null}-Feld oder einer Person, die nicht unter den
   *     genannten Nutzern steht
   */
  static List<MembershipTarget> validMemberships(
      final List<MembershipTarget> memberships, final Collection<UUID> ids, final String field) {
    if (memberships == null) {
      return List.of();
    }
    // Rohe Laenge vor der Deduplizierung pruefen: Duplikate umgehen die Grenze nicht.
    if (memberships.size() > MAX_MEMBERSHIPS) {
      throw new EntityValidationException(
          "Das Feld '" + field + "' darf hoechstens " + MAX_MEMBERSHIPS + " Eintraege enthalten.");
    }
    if (memberships.stream().anyMatch(Objects::isNull)
        || memberships.stream().anyMatch(m -> m.userRef() == null || m.firmId() == null)) {
      throw new EntityValidationException(
          "Das Feld '" + field + "' darf keine null-Elemente und keine null-Felder enthalten.");
    }
    for (final MembershipTarget membership : memberships) {
      if (!ids.contains(membership.userRef())) {
        throw new EntityValidationException(
            "Das Feld '"
                + field
                + "' darf nur Firmen fuer Benutzer enthalten, die in derselben Anfrage genannt"
                + " sind.");
      }
    }
    return List.copyOf(new LinkedHashSet<>(memberships));
  }
}
