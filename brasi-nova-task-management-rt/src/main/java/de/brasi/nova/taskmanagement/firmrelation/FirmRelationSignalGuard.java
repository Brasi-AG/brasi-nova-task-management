package de.brasi.nova.taskmanagement.firmrelation;

import io.keel.framework.api.event.NovaEventSemantics;
import io.keel.framework.integration.event.publish.NovaEventHeaders;
import jakarta.jms.JMSException;
import jakarta.jms.Message;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Prueft eine eingegangene JMS-Nachricht auf ein vollstaendiges Firmenbeziehungs-Ereignis (Intake
 * #153, Thema 2) und liefert daraus das {@link FirmRelationSignal}; Vorbild {@code
 * DivisionSignalGuard}.
 *
 * <p>Geprueft werden nur die JMS-Properties nach {@code NovaEventStandardHeaders}: {@code
 * eventName} = der Name des Listeners; {@code novaEventId}, {@code novaTenantId} und {@code
 * aggregateId} als UUID; {@code aggregateType} = {@code Firm} bzw. {@code FirmAssociation}; {@code
 * semantics} = {@code FACT}. Der Zustellversuch kommt aus {@code JMSXDeliveryCount} (fehlend oder
 * unlesbar: 1). Der Body wird nie gelesen; application sendet eine {@code ObjectMessage}.
 *
 * <p>Jeder Verstoss ergibt {@link Optional#empty()} mit WARN (Grund, Nachrichtenklasse,
 * Header-IDs). Das Profil prueft der Listener vorher mit dem KSF-{@code NovaEventProfileGuard}.
 */
@Component
public class FirmRelationSignalGuard {

  /** JMS-Property mit dem Zustellversuch. */
  static final String DELIVERY_COUNT = "JMSXDeliveryCount";

  private static final String SEMANTICS = NovaEventSemantics.FACT.name();

  private static final Logger log = LoggerFactory.getLogger(FirmRelationSignalGuard.class);

  /**
   * Liest und prueft die JMS-Properties der Nachricht; den Body liest der Guard nicht.
   *
   * @param message eingegangene Nachricht beliebigen Typs
   * @param expectedEventName Ereignis des Listeners ({@link
   *     FirmRelationSignal#FIRM_PROVIDER_CHANGED} oder {@link
   *     FirmRelationSignal#CORPORATE_GROUP_EDGE_CHANGED})
   * @return das Signal oder leer, wenn die Nachricht kein gueltiges Ereignis ist
   * @throws JMSException wenn der JMS-Provider die Properties nicht liefern kann
   */
  public Optional<FirmRelationSignal> parse(final Message message, final String expectedEventName)
      throws JMSException {
    final String eventIdHeader = message.getStringProperty(NovaEventHeaders.EVENT_ID);
    final String tenantHeader = message.getStringProperty(NovaEventHeaders.TENANT_ID);
    final String aggregateHeader = message.getStringProperty(NovaEventHeaders.AGGREGATE_ID);
    final Context context =
        new Context(
            message.getClass().getSimpleName(),
            expectedEventName,
            eventIdHeader,
            tenantHeader,
            aggregateHeader);

    final String expectedType = aggregateTypeOf(expectedEventName);
    final String eventName = message.getStringProperty(NovaEventHeaders.EVENT_NAME);
    if (expectedType == null || !expectedEventName.equals(eventName)) {
      return reject("eventName fehlt oder ist nicht " + expectedEventName, context);
    }
    final UUID eventId = uuid(eventIdHeader);
    final UUID tenantUuid = uuid(tenantHeader);
    final UUID aggregateId = uuid(aggregateHeader);
    if (eventId == null || tenantUuid == null || aggregateId == null) {
      return reject(
          "novaEventId, novaTenantId oder aggregateId fehlt oder ist keine UUID", context);
    }
    if (!expectedType.equals(message.getStringProperty(NovaEventHeaders.AGGREGATE_TYPE))) {
      return reject("aggregateType fehlt oder ist nicht " + expectedType, context);
    }
    if (!SEMANTICS.equals(message.getStringProperty(NovaEventHeaders.SEMANTICS))) {
      return reject("semantics fehlt oder ist nicht " + SEMANTICS, context);
    }
    return Optional.of(
        new FirmRelationSignal(
            eventName, eventId, tenantUuid, aggregateId, expectedType, deliveryCount(message)));
  }

  /** Zustellversuch laut Broker; fehlend, unlesbar oder kleiner 1 ergibt 1. */
  static int deliveryCount(final Message message) {
    try {
      if (!message.propertyExists(DELIVERY_COUNT)) {
        return 1;
      }
      return Math.max(1, message.getIntProperty(DELIVERY_COUNT));
    } catch (final JMSException | RuntimeException e) {
      return 1;
    }
  }

  private static String aggregateTypeOf(final String eventName) {
    if (FirmRelationSignal.FIRM_PROVIDER_CHANGED.equals(eventName)) {
      return FirmRelationSignal.FIRM_AGGREGATE;
    }
    if (FirmRelationSignal.CORPORATE_GROUP_EDGE_CHANGED.equals(eventName)) {
      return FirmRelationSignal.EDGE_AGGREGATE;
    }
    return null;
  }

  private static UUID uuid(final String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      return UUID.fromString(value.trim());
    } catch (final IllegalArgumentException e) {
      return null;
    }
  }

  private static Optional<FirmRelationSignal> reject(final String reason, final Context context) {
    log.warn(
        "Firmenbeziehungs-Ereignis verworfen: {} (Listener={}, Nachricht={}, novaEventId={},"
            + " novaTenantId={}, aggregateId={}).",
        reason,
        context.listener(),
        context.messageType(),
        context.eventId(),
        context.tenantId(),
        context.aggregateId());
    return Optional.empty();
  }

  /** Nachrichtenklasse, Listener und Header-IDs fuer das Log, ungeprueft. */
  private record Context(
      String messageType, String listener, String eventId, String tenantId, String aggregateId) {}
}
