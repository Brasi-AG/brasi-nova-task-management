package de.brasi.nova.taskmanagement.firmrelation.model;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Antwort-Records der S2S-Abrufe der Firmenbeziehungen bei application (Intake #153, Thema 2).
 * Feldnamen nach application (Merge {@code 520551ed9f08}, Paket {@code core.firm.relation.model}):
 * {@code FirmRelationsResponse}, {@code TenantFirmRelationsResponse}, {@code FirmRelationState},
 * {@code CorporateGroupEdge}, {@code FirmRelationsPage}, {@code FirmRelationLinks}. Zahlen als
 * Wrapper, damit der Client fehlende Pflichtfelder erkennt.
 */
public final class FirmRelationPayloads {

  private FirmRelationPayloads() {}

  /**
   * Konzern-Kante wie {@code CorporateGroupEdge} in application.
   *
   * @param edgeId EXTERNALID der Kante
   * @param version VERSION der Kante (monoton je Kante)
   * @param status ENTITY_STATUS der Kante
   * @param parentFirmId Mutter
   * @param childFirmId Tochter
   * @param associationTypeId Verbundart
   * @param validFrom Beginn der Gueltigkeit (einschliesslich), leer = offen
   * @param validTo Ende der Gueltigkeit (einschliesslich), leer = offen
   */
  public record CorporateGroupEdgePayload(
      UUID edgeId,
      Integer version,
      String status,
      UUID parentFirmId,
      UUID childFirmId,
      UUID associationTypeId,
      LocalDate validFrom,
      LocalDate validTo) {}

  /**
   * Einzelantwort {@code GET .../masterdata/firm-relations/{firmId}}.
   *
   * @param firmId EXTERNALID der Firma
   * @param version VERSION der Firma
   * @param status ENTITY_STATUS der Firma (auch inaktive Firmen)
   * @param providerFirmId Dienstleister, leer = keiner
   * @param asParent Kanten mit der Firma als Mutter
   * @param asChild Kanten mit der Firma als Tochter
   * @param links nur {@code self}
   */
  public record FirmRelationsPayload(
      UUID firmId,
      Integer version,
      String status,
      UUID providerFirmId,
      List<CorporateGroupEdgePayload> asParent,
      List<CorporateGroupEdgePayload> asChild,
      FirmRelationLinksPayload links) {

    /**
     * Stand ohne Links, gleiche Form wie ein Eintrag des Gesamtabrufs.
     *
     * @return der Stand der Firma
     */
    public FirmRelationStatePayload toState() {
      return new FirmRelationStatePayload(
          firmId, version, status, providerFirmId, asParent, asChild);
    }
  }

  /**
   * Stand einer Firma (Eintrag des Gesamtabrufs, {@code FirmRelationState} in application).
   *
   * @param firmId EXTERNALID der Firma
   * @param version VERSION der Firma
   * @param status ENTITY_STATUS der Firma
   * @param providerFirmId Dienstleister, leer = keiner
   * @param asParent Kanten mit der Firma als Mutter
   * @param asChild Kanten mit der Firma als Tochter
   */
  public record FirmRelationStatePayload(
      UUID firmId,
      Integer version,
      String status,
      UUID providerFirmId,
      List<CorporateGroupEdgePayload> asParent,
      List<CorporateGroupEdgePayload> asChild) {}

  /**
   * Seite des Gesamtabrufs {@code GET .../masterdata/firm-relations?page=&size=}.
   *
   * @param tenantId EXTERNALID des Mandanten
   * @param firms Firmen der Seite
   * @param page Seiteninfo
   * @param links nur {@code self}
   */
  public record TenantFirmRelationsPayload(
      UUID tenantId,
      List<FirmRelationStatePayload> firms,
      FirmRelationsPagePayload page,
      FirmRelationLinksPayload links) {}

  /**
   * Seiteninfo des Gesamtabrufs. Die Felder sind {@code Integer}, damit ein fehlendes Feld als
   * {@code null} erkennbar bleibt und der Client es abweisen kann (ein {@code int} wuerde still zu
   * 0).
   *
   * @param number Seitennummer ab 0
   * @param size Seitengroesse
   * @param totalFirms Zahl aller Firmen des Mandanten
   * @param totalPages Zahl der Seiten (mindestens 1)
   */
  public record FirmRelationsPagePayload(
      Integer number, Integer size, Integer totalFirms, Integer totalPages) {}

  /**
   * Links einer Antwort.
   *
   * @param self relativer Pfad der Antwort
   */
  public record FirmRelationLinksPayload(String self) {}
}
