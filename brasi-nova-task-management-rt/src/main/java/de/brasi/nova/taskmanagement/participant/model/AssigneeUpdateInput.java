package de.brasi.nova.taskmanagement.participant.model;

import io.keel.framework.api.validation.EntityValidationException;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Eingabe-DTO fuer das Aktualisieren der Assignee-Menge einer Aufgabe.
 *
 * <p>Enthaelt die GEWUENSCHTE Ziel-Menge von Assignees (PROD_BENUTZER.EXTERNALID). Vergleich mit
 * dem aktuellen Stand erfolgt im Service: neue UUIDs werden zugewiesen, nicht mehr enthaltene
 * werden abgewaehlt (EXIT_KIND=UNSUBSCRIBED).
 *
 * <p>Validierungsregeln:
 *
 * <ul>
 *   <li>{@code assignees} darf NICHT {@code null} sein (fehlendes Feld / explizit null im JSON wird
 *       als 400 abgelehnt). Nur ein explizites leeres Array {@code []} ist erlaubt und bewirkt,
 *       dass alle Nicht-Creator-Assignees abgewaehlt werden.
 *   <li>Kein Element innerhalb der Menge darf {@code null} sein.
 *   <li>{@code assigneeFirms} ist optional ({@code null} -> leere Map). Jeder Schluessel muss in
 *       {@code assignees} stehen; weder Schluessel noch Wert duerfen {@code null} sein.
 *   <li>{@code assigneeMemberships} ist optional ({@code null} -> leere Liste). Hoechstens 100
 *       Eintraege (roh); kein {@code null}-Element, kein {@code null}-Feld; jede Person muss in
 *       {@code assignees} stehen.
 * </ul>
 *
 * @param assignees Ziel-Menge der Assignee-UUIDs (darf leer sein [{@code []}], aber nicht null;
 *     kein null-Element)
 * @param assigneeFirms Firma je Assignee (Nutzer-UUID -> Firmen-UUID, Intake #153, Thema 5); nicht
 *     genannte Assignees gehoeren zum Mandanten der Aufgabe; nach der Pruefung nie {@code null}
 * @param assigneeMemberships Paare (Nutzer, Firma) fuer die Zustaendigkeit ueber mehrere Firmen
 *     (Thema {@code tm-multi-firm-participation}); werden mit {@code assigneeFirms} zur Ziel-Menge
 *     der Firmen je Person vereinigt; nach der Pruefung nie {@code null}, dedupliziert
 * @throws EntityValidationException wenn {@code assignees} null ist oder ein null-Element enthaelt,
 *     oder wenn {@code assigneeFirms} oder {@code assigneeMemberships} ungueltig ist
 */
public record AssigneeUpdateInput(
    @ArraySchema(
            schema =
                @Schema(
                    type = "string",
                    format = "uuid",
                    description = "UUID eines Assignee-Benutzers (PROD_BENUTZER.EXTERNALID)."))
        @Schema(
            description =
                "Ziel-Menge der Assignee-UUIDs (PUT-Set-Semantik). Leeres Array = alle abwaehlen.",
            requiredMode = Schema.RequiredMode.REQUIRED)
        Set<UUID> assignees,
    @Schema(
            description =
                "Optionale Firma je Assignee: Benutzer-UUID -> Firmen-UUID (FIRMA.EXTERNALID)."
                    + " Nur fuer Benutzer aus assignees; Benutzer ohne Firmenangabe (weder hier"
                    + " noch in assigneeMemberships) gehoeren zum Mandanten der Aufgabe bzw."
                    + " behalten ihre bestehende Zustaendigkeit. Ein Benutzer einer fremden Firma"
                    + " wird nur aufgenommen, wenn eine Aufnahme-Regel zulaesst (derzeit:"
                    + " Dienstleister oder gemeinsamer Konzern). Ein Eintrag hier allein wechselt"
                    + " die Firma: die Person ist danach genau aus dieser Firma zustaendig, die"
                    + " bisherige Zustaendigkeit wird abgewaehlt. Hat die Person auch Paare in"
                    + " assigneeMemberships, werden Eintrag und Paare vereinigt; Ziel ist genau"
                    + " diese Firmenmenge.",
            example =
                "{\"550e8400-e29b-41d4-a716-446655440000\":"
                    + "\"9b2d4f6a-1c3e-4a5b-8d7f-0e1a2b3c4d5e\"}")
        Map<UUID, UUID> assigneeFirms,
    @Schema(
            description =
                "Optionale Paare (Benutzer, Firma), um eine Person in einem Aufruf ueber mehrere"
                    + " Firmen zustaendig zu machen. Nur fuer Benutzer aus assignees; der Mandant"
                    + " der Aufgabe ist als Firma erlaubt. Die Firmen einer Person sind die"
                    + " Vereinigung aus ihren Paaren und ihrem Eintrag in assigneeFirms; Ziel ist"
                    + " genau diese Menge: Zustaendigkeiten ueber andere Firmen werden abgewaehlt."
                    + " Hoechstens 100 Eintraege.")
        List<MembershipTarget> assigneeMemberships) {

  /**
   * Obergrenze fuer die Anzahl Assignees je Aufgabe. Begrenzt die nachgelagerte {@code
   * findActiveByUuids}-{@code IN (:uuids)}-Validierung, damit eine (absurd) grosse Menge nicht das
   * SQL-Server-Parameterlimit (2100) sprengt und die Zuweisung scheitern laesst. 100 ist konsistent
   * zur Keyset-Seitengroessen-Clamp-Konvention [1,100] + dem Mention-Cap im Modul.
   */
  private static final int MAX_ASSIGNEES = 100;

  /**
   * Kompakter Konstruktor: Validiert, dass {@code assignees} nicht null ist, hoechstens {@link
   * #MAX_ASSIGNEES} Eintraege und keine null-Elemente enthaelt. Nur explizites leeres Array ist
   * zulaessig. Anschliessend wird das Firmenfeld geprueft und unveraenderlich kopiert.
   */
  public AssigneeUpdateInput {
    if (assignees == null) {
      throw new EntityValidationException(
          "Das Feld 'assignees' darf nicht null sein."
              + " Verwende ein leeres Array [], um alle Assignees abzuwaehlen.");
    }
    if (assignees.size() > MAX_ASSIGNEES) {
      throw new EntityValidationException(
          "Das Feld 'assignees' darf hoechstens " + MAX_ASSIGNEES + " Eintraege enthalten.");
    }
    if (assignees.stream().anyMatch(java.util.Objects::isNull)) {
      throw new EntityValidationException(
          "Das Feld 'assignees' darf keine null-Elemente enthalten.");
    }
    assigneeFirms = ParticipantFirms.validFirms(assigneeFirms, assignees, "assigneeFirms");
    assigneeMemberships =
        ParticipantFirms.validMemberships(assigneeMemberships, assignees, "assigneeMemberships");
  }

  /**
   * Konstruktor ohne Paarliste: Firmen nur ueber {@code assigneeFirms}.
   *
   * @param assignees Ziel-Menge der Assignee-UUIDs (Regeln wie im kanonischen Konstruktor)
   * @param assigneeFirms Firma je Assignee, darf {@code null} sein
   */
  public AssigneeUpdateInput(final Set<UUID> assignees, final Map<UUID, UUID> assigneeFirms) {
    this(assignees, assigneeFirms, null);
  }

  /**
   * Konstruktor ohne Firmenfeld: alle Assignees gehoeren zum Mandanten der Aufgabe.
   *
   * @param assignees Ziel-Menge der Assignee-UUIDs (Regeln wie im kanonischen Konstruktor)
   */
  public AssigneeUpdateInput(final Set<UUID> assignees) {
    this(assignees, null, null);
  }
}
