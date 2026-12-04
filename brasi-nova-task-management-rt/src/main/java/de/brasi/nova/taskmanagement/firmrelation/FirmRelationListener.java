package de.brasi.nova.taskmanagement.firmrelation;

import io.keel.framework.integration.event.consume.NovaEventProfileGuard;
import jakarta.jms.JMSException;
import jakarta.jms.Message;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jms.annotation.JmsListener;
import org.springframework.stereotype.Component;

/**
 * Empfaengt {@code FirmProviderChanged} und {@code CorporateGroupEdgeChanged} (Intake #153, Thema
 * 2) je auf einer eigenen geteilten, dauerhaften Subscription, nur bei {@code
 * task-management.firm-relation-sync.enabled=true}; Vorbild {@code DivisionMembershipListener}.
 *
 * <p>Je Nachricht: {@link NovaEventProfileGuard} (fremdes Profil: verwerfen), {@link
 * FirmRelationSignalGuard} (nur JMS-Properties, Body nie gelesen; ungueltig: verwerfen mit WARN),
 * dann {@link FirmRelationSignalProcessor#process}. Verworfene Nachrichten werden bestaetigt; eine
 * Ausnahme des Processors rollt die Session zurueck und loest die Redelivery aus.
 */
@Component
@ConditionalOnProperty(
    prefix = FirmRelationSyncProperties.PREFIX,
    name = "enabled",
    havingValue = "true")
public class FirmRelationListener {

  private final NovaEventProfileGuard profileGuard;
  private final FirmRelationSignalGuard signalGuard;
  private final FirmRelationSignalProcessor processor;

  /**
   * Konstruktor-Injektion.
   *
   * @param profileGuard KSF-Pruefung des {@code brasiProfile}
   * @param signalGuard Pruefung der JMS-Properties
   * @param processor Verarbeitung des Signals
   */
  public FirmRelationListener(
      final NovaEventProfileGuard profileGuard,
      final FirmRelationSignalGuard signalGuard,
      final FirmRelationSignalProcessor processor) {
    this.profileGuard = profileGuard;
    this.signalGuard = signalGuard;
    this.processor = processor;
  }

  /**
   * Verarbeitet ein {@code FirmProviderChanged}.
   *
   * @param message eingegangene Nachricht
   * @throws JMSException wenn der JMS-Provider die Properties nicht liefern kann
   */
  @JmsListener(
      destination = "${task-management.firm-relation-sync.provider-destination}",
      subscription = "${task-management.firm-relation-sync.provider-subscription-name}",
      containerFactory = FirmRelationSyncJmsConfig.FACTORY)
  public void onProviderSignal(final Message message) throws JMSException {
    handle(message, FirmRelationSignal.FIRM_PROVIDER_CHANGED);
  }

  /**
   * Verarbeitet ein {@code CorporateGroupEdgeChanged}.
   *
   * @param message eingegangene Nachricht
   * @throws JMSException wenn der JMS-Provider die Properties nicht liefern kann
   */
  @JmsListener(
      destination = "${task-management.firm-relation-sync.group-edge-destination}",
      subscription = "${task-management.firm-relation-sync.group-edge-subscription-name}",
      containerFactory = FirmRelationSyncJmsConfig.FACTORY)
  public void onGroupEdgeSignal(final Message message) throws JMSException {
    handle(message, FirmRelationSignal.CORPORATE_GROUP_EDGE_CHANGED);
  }

  private void handle(final Message message, final String eventName) throws JMSException {
    if (!profileGuard.accepts(message)) {
      return;
    }
    final Optional<FirmRelationSignal> signal = signalGuard.parse(message, eventName);
    if (signal.isPresent()) {
      processor.process(signal.get());
    }
  }
}
