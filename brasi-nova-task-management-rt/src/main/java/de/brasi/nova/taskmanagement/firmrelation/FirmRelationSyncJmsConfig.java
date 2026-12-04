package de.brasi.nova.taskmanagement.firmrelation;

import de.brasi.nova.taskmanagement.division.DivisionSyncProperties;
import jakarta.jms.ConnectionFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jms.annotation.EnableJms;
import org.springframework.jms.config.DefaultJmsListenerContainerFactory;

/**
 * JMS-Verdrahtung des Firmenbeziehungs-Consumers (Intake #153, Thema 2), nur bei {@code
 * task-management.firm-relation-sync.enabled=true}; Vorbild {@code DivisionSyncJmsConfig}.
 *
 * <p>Geteilte, dauerhafte Topic-Subscription (JMS 2.0, ohne Client-ID), transaktionale Session, ein
 * Consumer je Instanz. Fest {@code autoStartup=true}: das globale {@code
 * spring.jms.listener.auto-startup} wird bewusst nicht gelesen (dev-ui setzt es auf {@code false}).
 * Kein {@code transactionManager} an der Factory, sonst entfaellt {@code CACHE_CONSUMER}.
 *
 * <p>Beim Aufbau prueft {@link FirmRelationSyncProperties#requireCompleteWhenEnabled} die
 * Pflichtwerte samt division-sync-Zugang und {@code ksf.event.profile}; fehlt einer, bricht der
 * Start ab.
 */
@Configuration(proxyBeanMethods = false)
@EnableJms
@ConditionalOnProperty(
    prefix = FirmRelationSyncProperties.PREFIX,
    name = "enabled",
    havingValue = "true")
public class FirmRelationSyncJmsConfig {

  /** Bean-Name der Listener-Factory. */
  public static final String FACTORY = "firmRelationSyncListenerFactory";

  /**
   * Listener-Factory des Firmenbeziehungs-Consumers.
   *
   * @param connectionFactory JMS-Verbindung der Anwendung
   * @param properties Konfiguration des Firmenbeziehungs-Abgleichs
   * @param divisionSync Konfiguration des Abteilungs-Abgleichs (S2S-Zugang)
   * @param eventProfile Wert von {@code ksf.event.profile}
   * @return Factory fuer geteilte, dauerhafte Topic-Subscriptions
   * @throws IllegalStateException wenn ein Pflichtwert fehlt
   */
  @Bean(FACTORY)
  public DefaultJmsListenerContainerFactory firmRelationSyncListenerFactory(
      final ConnectionFactory connectionFactory,
      final FirmRelationSyncProperties properties,
      final DivisionSyncProperties divisionSync,
      @Value("${ksf.event.profile:}") final String eventProfile) {
    properties.requireCompleteWhenEnabled(eventProfile, divisionSync);
    final DefaultJmsListenerContainerFactory factory = new DefaultJmsListenerContainerFactory();
    factory.setConnectionFactory(connectionFactory);
    factory.setPubSubDomain(true);
    factory.setSubscriptionDurable(true);
    factory.setSubscriptionShared(true);
    factory.setSessionTransacted(true);
    factory.setConcurrency("1");
    factory.setAutoStartup(true);
    return factory;
  }
}
