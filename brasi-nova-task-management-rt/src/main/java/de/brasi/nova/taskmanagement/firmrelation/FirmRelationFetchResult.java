package de.brasi.nova.taskmanagement.firmrelation;

import de.brasi.nova.taskmanagement.firmrelation.model.FirmRelationPayloads.FirmRelationStatePayload;

/**
 * Fachliches Ergebnis eines Abrufs der Firmenbeziehungen einer Firma bei application (Intake #153,
 * Thema 2). Technische Fehler sind eine {@link FirmRelationFetchException}.
 */
public sealed interface FirmRelationFetchResult {

  /**
   * HTTP 200 (oder Eintrag des Gesamtabrufs): aktueller Stand der Firma.
   *
   * @param state gepruefter Stand
   */
  record Found(FirmRelationStatePayload state) implements FirmRelationFetchResult {}

  /** HTTP 404: Firma im Mandanten unbekannt oder mandantenfremd. */
  record NotFound() implements FirmRelationFetchResult {}
}
