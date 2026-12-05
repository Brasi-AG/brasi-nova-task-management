package de.brasi.nova.taskmanagement.participant.model;

import io.keel.framework.api.validation.EntityValidationException;
import java.util.Collection;
import java.util.Map;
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
}
