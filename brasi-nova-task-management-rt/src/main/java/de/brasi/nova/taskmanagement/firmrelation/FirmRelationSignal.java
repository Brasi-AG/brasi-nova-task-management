package de.brasi.nova.taskmanagement.firmrelation;

import java.util.UUID;

/**
 * Gepruefte Eingabe eines Firmenbeziehungs-Signals (Intake #153, Thema 2), allein aus den
 * JMS-Properties gewonnen; den Body liest niemand. Namen und Aggregattypen nach application
 * ({@code FirmRelationEvents}, {@code FirmRelationEventWriter}, Merge {@code 520551ed9f08}).
 *
 * @param eventName {@code FirmProviderChanged} oder {@code CorporateGroupEdgeChanged}
 * @param eventId novaEventId (Idempotenzschluessel je Mandant)
 * @param tenantUuid novaTenantId: Mandant der Firma bzw. der Kante
 * @param aggregateId Firmen-UUID ({@code Firm}) bzw. Kanten-UUID ({@code FirmAssociation})
 * @param aggregateType {@code Firm} oder {@code FirmAssociation}
 * @param deliveryAttempt Zustellversuch ({@code JMSXDeliveryCount}, ab 1)
 */
public record FirmRelationSignal(
    String eventName,
    UUID eventId,
    UUID tenantUuid,
    UUID aggregateId,
    String aggregateType,
    int deliveryAttempt) {

  /** Signal zu Dienstleister und Status einer Firma. */
  public static final String FIRM_PROVIDER_CHANGED = "FirmProviderChanged";

  /** Signal einer Konzern-Kante. */
  public static final String CORPORATE_GROUP_EDGE_CHANGED = "CorporateGroupEdgeChanged";

  /** Aggregattyp von {@link #FIRM_PROVIDER_CHANGED}. */
  public static final String FIRM_AGGREGATE = "Firm";

  /** Aggregattyp von {@link #CORPORATE_GROUP_EDGE_CHANGED}. */
  public static final String EDGE_AGGREGATE = "FirmAssociation";

  /**
   * Ob das Signal eine Kante betrifft.
   *
   * @return {@code true} bei {@link #CORPORATE_GROUP_EDGE_CHANGED}
   */
  public boolean isEdgeSignal() {
    return CORPORATE_GROUP_EDGE_CHANGED.equals(eventName);
  }

  /**
   * Ob das Signal eine Firma betrifft.
   *
   * @return {@code true} bei {@link #FIRM_PROVIDER_CHANGED}
   */
  public boolean isFirmSignal() {
    return FIRM_PROVIDER_CHANGED.equals(eventName);
  }
}
