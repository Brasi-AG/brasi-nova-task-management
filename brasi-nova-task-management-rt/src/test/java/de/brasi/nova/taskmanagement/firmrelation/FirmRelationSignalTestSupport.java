package de.brasi.nova.taskmanagement.firmrelation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;

import de.brasi.nova.taskmanagement.division.DivisionSyncProperties;
import io.keel.framework.api.event.NovaEventDeliveryMode;
import io.keel.framework.api.event.NovaEventEnvelope;
import io.keel.framework.api.event.NovaEventLinks;
import io.keel.framework.api.event.NovaEventSemantics;
import io.keel.framework.integration.autoconfigure.KsfArtemisTransportAutoConfiguration;
import io.keel.framework.integration.event.ArtemisJmsNovaEventTransport;
import io.keel.framework.integration.event.KsfEventProperties;
import io.keel.framework.integration.event.consume.NovaEventProfileGuard;
import io.keel.framework.integration.event.publish.NovaEventStandardHeaders;
import io.keel.framework.integration.event.publish.NovaEventTransport;
import jakarta.jms.ConnectionFactory;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.activemq.artemis.core.config.Configuration;
import org.apache.activemq.artemis.core.config.impl.ConfigurationImpl;
import org.apache.activemq.artemis.core.server.embedded.EmbeddedActiveMQ;
import org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jms.JmsAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.jms.config.JmsListenerEndpointRegistry;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.jms.listener.DefaultMessageListenerContainer;
import org.springframework.jms.listener.MessageListenerContainer;
import org.springframework.jms.support.converter.MessageConverter;
import org.springframework.jms.support.converter.SimpleMessageConverter;

/**
 * Gemeinsame Test-Hilfen fuer den Consumer des Firmenbeziehungs-Abgleichs (Intake #153, Thema 2):
 * Envelope und Header der Ereignisse {@code FirmProviderChanged} (Aggregat {@code Firm}) und {@code
 * CorporateGroupEdgeChanged} (Aggregat {@code FirmAssociation}) wie in application, ein
 * eingebetteter Artemis-Broker (in-VM, ohne Persistenz, ohne Sicherheit), der echte KSF-Sendeweg
 * und die Beans des kleinen Listener-Kontexts.
 *
 * <p>Gesendet wird nur ueber den echten Weg: {@link ArtemisJmsNovaEventTransport#send} mit Headern
 * aus {@link NovaEventStandardHeaders#assemble}, in einem Sender-Kontext mit Boots {@link
 * JmsAutoConfiguration} ohne {@link MessageConverter}-Bean und der KSF-{@link
 * KsfArtemisTransportAutoConfiguration}. Das {@code Serializable}-Envelope kommt so als {@code
 * ObjectMessage} an; geprueft werden beim Empfang nur die Header, der Body wird nie gelesen.
 */
final class FirmRelationSignalTestSupport {

  /** {@code ksf.event.profile} der Test-Kontexte. */
  static final String PROFILE = "tm-test";

  /** Topic von {@code FirmProviderChanged} im Test. */
  static final String PROVIDER_DESTINATION =
      "jms.topic.brasi-nova." + PROFILE + ".firm-relations.FirmProviderChanged";

  /** Topic von {@code CorporateGroupEdgeChanged} im Test. */
  static final String GROUP_EDGE_DESTINATION =
      "jms.topic.brasi-nova." + PROFILE + ".firm-relations.CorporateGroupEdgeChanged";

  /** Schluessel, unter dem die Test-Kontexte die URL des eingebetteten Brokers lesen. */
  static final String BROKER_URL_PROPERTY = "test.firm-relation-sync.broker-url";

  /** Quelle ({@code brasiSourceService}) der Test-Ereignisse. */
  static final String SOURCE_SERVICE = "brasi-nova-application";

  /**
   * Deserialisierungs-Sperre des Listener-Clients: {@code *} verbietet jede Klasse. Ein Zugriff auf
   * den Body einer {@code ObjectMessage} wuerde damit scheitern.
   */
  static final String DENY_ALL_DESERIALIZATION = "*";

  private static final String APPLICATION_BASE = "/api/v1/application/";
  private static final Instant OCCURRED_AT = Instant.parse("2026-12-04T09:00:00Z");
  private static final UUID CORRELATION_ID =
      UUID.fromString("00000153-0000-0153-cccc-000000000153");

  /** Audit-Logger des eingebetteten Artemis (siehe {@link #startBroker}). */
  private static final List<String> ARTEMIS_AUDIT_LOGGERS =
      List.of(
          "org.apache.activemq.audit.base",
          "org.apache.activemq.audit.message",
          "org.apache.activemq.audit.resource");

  private FirmRelationSignalTestSupport() {}

  // ---- Ereignis ---------------------------------------------------------------------------------

  /**
   * Signal von {@code FirmProviderChanged} mit neuer Ereignis-ID und Zustellversuch 1.
   *
   * @param tenantUuid Mandant des Ereignisses
   * @param firmRef Firma (aggregateId)
   * @return Signal, wie der Guard es beim ersten Zustellversuch liefert
   */
  static FirmRelationSignal providerSignal(final UUID tenantUuid, final UUID firmRef) {
    return new FirmRelationSignal(
        FirmRelationSignal.FIRM_PROVIDER_CHANGED,
        UUID.randomUUID(),
        tenantUuid,
        firmRef,
        FirmRelationSignal.FIRM_AGGREGATE,
        1);
  }

  /**
   * Signal von {@code CorporateGroupEdgeChanged} mit neuer Ereignis-ID und Zustellversuch 1.
   *
   * @param tenantUuid Mandant der Kante
   * @param edgeRef Kante (aggregateId)
   * @return Signal, wie der Guard es beim ersten Zustellversuch liefert
   */
  static FirmRelationSignal edgeSignal(final UUID tenantUuid, final UUID edgeRef) {
    return new FirmRelationSignal(
        FirmRelationSignal.CORPORATE_GROUP_EDGE_CHANGED,
        UUID.randomUUID(),
        tenantUuid,
        edgeRef,
        FirmRelationSignal.EDGE_AGGREGATE,
        1);
  }

  /**
   * Dasselbe Signal mit anderem Zustellversuch.
   *
   * @param signal Signal
   * @param deliveryAttempt Zustellversuch
   * @return Kopie mit dem Zustellversuch
   */
  static FirmRelationSignal withAttempt(
      final FirmRelationSignal signal, final int deliveryAttempt) {
    return new FirmRelationSignal(
        signal.eventName(),
        signal.eventId(),
        signal.tenantUuid(),
        signal.aggregateId(),
        signal.aggregateType(),
        deliveryAttempt);
  }

  /**
   * Topic des Ereignisses im Test.
   *
   * @param signal Signal
   * @return {@link #GROUP_EDGE_DESTINATION} bei Kanten, sonst {@link #PROVIDER_DESTINATION}
   */
  static String destinationOf(final FirmRelationSignal signal) {
    return signal.isEdgeSignal() ? GROUP_EDGE_DESTINATION : PROVIDER_DESTINATION;
  }

  /**
   * KSF-Envelope zum Signal, aufgebaut wie beim Senden in application.
   *
   * @param signal Inhalt des Ereignisses
   * @return Envelope ({@code Serializable})
   */
  static NovaEventEnvelope envelope(final FirmRelationSignal signal) {
    final String link =
        APPLICATION_BASE
            + signal.tenantUuid()
            + "/masterdata/firm-relations/"
            + signal.aggregateId();
    return NovaEventEnvelope.builder()
        .schemaVersion(1)
        .eventName(signal.eventName())
        .tenantId(signal.tenantUuid())
        .aggregateType(signal.aggregateType())
        .aggregateId(signal.aggregateId())
        .aggregateVersion(2)
        .aggregateRefId(4711L)
        .occurredAt(OCCURRED_AT)
        .correlationId(CORRELATION_ID)
        .semantics(NovaEventSemantics.FACT)
        .deliveryMode(NovaEventDeliveryMode.SNAPSHOT_LINK_PREFERRED)
        .links(new NovaEventLinks(link, link))
        .eventId(signal.eventId())
        .build();
  }

  /**
   * KSF-Standard-Header zum Envelope ({@link NovaEventStandardHeaders#assemble}).
   *
   * @param envelope Envelope
   * @param profile Wert fuer {@code brasiProfile}
   * @return Header, wie der KSF-Transport sie als JMS-Properties setzt
   */
  static Map<String, Object> ksfHeaders(final NovaEventEnvelope envelope, final String profile) {
    return NovaEventStandardHeaders.assemble(envelope, profile, SOURCE_SERVICE);
  }

  /**
   * Sendet das Ereignis zum Signal ueber den echten KSF-Sendeweg an sein Topic: Sender-Kontext mit
   * Boots JMS-Autokonfiguration (ein {@link JmsTemplate} ohne eigenen Konverter) und der
   * KSF-Transport-Autokonfiguration, dann {@link NovaEventTransport#send}.
   *
   * @param brokerUrl in-VM-URL des Brokers
   * @param profile Wert des Headers {@code brasiProfile}
   * @param signal Inhalt des Ereignisses
   */
  static void sendViaKsf(
      final String brokerUrl, final String profile, final FirmRelationSignal signal) {
    final NovaEventEnvelope envelope = envelope(signal);
    ksfSender(brokerUrl)
        .run(
            sender -> {
              assertThat(sender).hasNotFailed().doesNotHaveBean(MessageConverter.class);
              assertThat(sender.getBean(JmsTemplate.class).getMessageConverter())
                  .isInstanceOf(SimpleMessageConverter.class);
              final NovaEventTransport transport = sender.getBean(NovaEventTransport.class);
              assertThat(transport).isInstanceOf(ArtemisJmsNovaEventTransport.class);
              transport.send(destinationOf(signal), envelope, ksfHeaders(envelope, profile));
            });
  }

  private static ApplicationContextRunner ksfSender(final String brokerUrl) {
    return new ApplicationContextRunner()
        .withConfiguration(
            AutoConfigurations.of(
                JmsAutoConfiguration.class, KsfArtemisTransportAutoConfiguration.class))
        .withBean(ConnectionFactory.class, () -> new ActiveMQConnectionFactory(brokerUrl))
        .withPropertyValues("ksf.event.profile=" + PROFILE);
  }

  // ---- Broker -----------------------------------------------------------------------------------

  /**
   * Startet einen eingebetteten Artemis mit in-VM-Acceptor.
   *
   * <p>Vor dem Start werden die Audit-Logger von Artemis ausgeschaltet: Steht {@code
   * org.apache.activemq.audit.base} auf INFO, ruft {@code AuditLogger#getCaller} {@code
   * Subject.getSubject} auf, und das wirft unter Java 25 eine {@link
   * UnsupportedOperationException}. Der Broker startet dann nicht (AMQ224000).
   *
   * @param brokerUrl in-VM-URL, etwa {@code vm://1531}
   * @return laufender Broker
   * @throws Exception wenn der Start scheitert
   */
  static EmbeddedActiveMQ startBroker(final String brokerUrl) throws Exception {
    disableArtemisAuditLoggers();
    final Configuration configuration = new ConfigurationImpl();
    configuration.setPersistenceEnabled(false);
    configuration.setSecurityEnabled(false);
    configuration.setJMXManagementEnabled(false);
    configuration.addAcceptorConfiguration("invm", brokerUrl);
    final EmbeddedActiveMQ broker = new EmbeddedActiveMQ();
    broker.setConfiguration(configuration);
    broker.start();
    return broker;
  }

  /**
   * Setzt die drei Audit-Logger von Artemis auf OFF; ohne Logback als Logging-Backend bleibt alles
   * unveraendert.
   */
  private static void disableArtemisAuditLoggers() {
    for (final String name : ARTEMIS_AUDIT_LOGGERS) {
      if (LoggerFactory.getLogger(name) instanceof ch.qos.logback.classic.Logger logger) {
        logger.setLevel(ch.qos.logback.classic.Level.OFF);
      }
    }
  }

  // ---- Listener-Kontext -------------------------------------------------------------------------

  /**
   * Vollstaendige Konfiguration bei eingeschaltetem Abgleich (nur Testwerte), einschliesslich der
   * mitgeprueften division-sync-Schluessel (Basis-URL und OAuth2 werden wiederverwendet).
   *
   * @param brokerUrl in-VM-URL des Brokers
   * @param subscriptionPrefix Praefix der beiden geteilten, dauerhaften Subscriptions
   * @return Property-Paare fuer den {@code ApplicationContextRunner}
   */
  static String[] completeProperties(final String brokerUrl, final String subscriptionPrefix) {
    final String prefix = FirmRelationSyncProperties.PREFIX;
    final String div = DivisionSyncProperties.PREFIX;
    return new String[] {
      BROKER_URL_PROPERTY + "=" + brokerUrl,
      prefix + ".enabled=true",
      prefix + ".provider-destination=" + PROVIDER_DESTINATION,
      prefix + ".provider-subscription-name=" + subscriptionPrefix + ".provider",
      prefix + ".group-edge-destination=" + GROUP_EDGE_DESTINATION,
      prefix + ".group-edge-subscription-name=" + subscriptionPrefix + ".group-edge",
      prefix + ".max-delivery-attempts=5",
      prefix + ".resync.cron=0 45 3 * * *",
      prefix + ".resync.page-size=500",
      prefix + ".receipt-retention=P30D",
      div + ".application-base-url=https://application.example.test",
      div + ".oauth2.token-url=https://identity.example.test/oauth2/token",
      div + ".oauth2.client-id=tm-test-client",
      div + ".oauth2.client-secret=test-secret-value",
      div + ".oauth2.scope=masterdata.sync.read",
      "ksf.event.profile=" + PROFILE,
    };
  }

  /**
   * Wartet, bis jeder Listener-Container des Kontexts (Dienstleister und Kante) seinen Consumer
   * fest am Topic registriert hat; erst dann geht keine gesendete Nachricht verloren.
   *
   * @param context laufender Kontext
   */
  static void awaitSubscribed(final ApplicationContext context) {
    final JmsListenerEndpointRegistry registry = context.getBean(JmsListenerEndpointRegistry.class);
    final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    while (true) {
      final Collection<MessageListenerContainer> containers = registry.getListenerContainers();
      final boolean registered =
          containers.size() == 2
              && containers.stream()
                  .allMatch(
                      container ->
                          container instanceof DefaultMessageListenerContainer dmlc
                              && dmlc.isRegisteredWithDestination());
      if (registered) {
        return;
      }
      if (System.nanoTime() > deadline) {
        fail("Listener-Container haben sich nicht innerhalb von 15 s am Topic registriert.");
      }
      try {
        Thread.sleep(25);
      } catch (final InterruptedException e) {
        Thread.currentThread().interrupt();
        fail("Warten auf die Registrierung unterbrochen.");
      }
    }
  }

  /**
   * Beans des kleinen Listener-Kontexts: Verbindung zum eingebetteten Broker mit
   * Deserialisierungs-Sperre fuer alle Klassen ({@link #DENY_ALL_DESERIALIZATION}),
   * KSF-Profil-Guard mit {@link #PROFILE}, echter {@link FirmRelationSignalGuard} als Mockito-Spy
   * (zeigt den empfangenen Nachrichtentyp) und gemockter {@link FirmRelationSignalProcessor}. Die
   * Factory prueft beim Start beide Properties-Klassen.
   */
  @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties({FirmRelationSyncProperties.class, DivisionSyncProperties.class})
  static class ListenerBeans {

    @Bean
    ConnectionFactory connectionFactory(@Value("${" + BROKER_URL_PROPERTY + "}") final String url) {
      final ActiveMQConnectionFactory factory = new ActiveMQConnectionFactory(url);
      factory.setDeserializationDenyList(DENY_ALL_DESERIALIZATION);
      return factory;
    }

    @Bean
    NovaEventProfileGuard novaEventProfileGuard() {
      final KsfEventProperties properties = new KsfEventProperties();
      properties.setProfile(PROFILE);
      return new NovaEventProfileGuard(properties);
    }

    @Bean
    FirmRelationSignalGuard firmRelationSignalGuard() {
      return spy(new FirmRelationSignalGuard());
    }

    @Bean
    FirmRelationSignalProcessor firmRelationSignalProcessor() {
      return mock(FirmRelationSignalProcessor.class);
    }
  }
}
