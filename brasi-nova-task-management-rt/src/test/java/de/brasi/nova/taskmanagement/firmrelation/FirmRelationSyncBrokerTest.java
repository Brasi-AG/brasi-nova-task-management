package de.brasi.nova.taskmanagement.firmrelation;

import static de.brasi.nova.taskmanagement.firmrelation.FirmRelationSignalTestSupport.PROFILE;
import static de.brasi.nova.taskmanagement.firmrelation.FirmRelationSignalTestSupport.awaitSubscribed;
import static de.brasi.nova.taskmanagement.firmrelation.FirmRelationSignalTestSupport.completeProperties;
import static de.brasi.nova.taskmanagement.firmrelation.FirmRelationSignalTestSupport.edgeSignal;
import static de.brasi.nova.taskmanagement.firmrelation.FirmRelationSignalTestSupport.providerSignal;
import static de.brasi.nova.taskmanagement.firmrelation.FirmRelationSignalTestSupport.sendViaKsf;
import static de.brasi.nova.taskmanagement.firmrelation.FirmRelationSignalTestSupport.withAttempt;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import jakarta.jms.ConnectionFactory;
import jakarta.jms.Message;
import jakarta.jms.ObjectMessage;
import java.util.UUID;
import org.apache.activemq.artemis.core.server.embedded.EmbeddedActiveMQ;
import org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;

/**
 * Broker-Test des Firmenbeziehungs-Listeners (Intake #153, Thema 2) gegen einen eingebetteten
 * Artemis (in-VM, {@code vm://1531}, ohne Datenbank). Kleiner Kontext: {@link
 * FirmRelationSyncJmsConfig}, {@link FirmRelationListener}, echter KSF-Profil-Guard und {@link
 * FirmRelationSignalGuard}, gemockter {@link FirmRelationSignalProcessor} (aus {@link
 * FirmRelationSignalTestSupport.ListenerBeans}).
 *
 * <p>Jedes Ereignis geht ueber den echten KSF-Sendeweg ({@link
 * FirmRelationSignalTestSupport#sendViaKsf}) und kommt als {@link ObjectMessage} an. Der
 * Listener-Client verbietet jede Deserialisierung ({@code deserializationDenyList=*}); kommt das
 * Signal trotzdem mit Zustellversuch 1 am Processor an, hat niemand den Body gelesen.
 *
 * <p>Der Broker lebt ueber alle Kontexte der Klasse; jeder Test nutzt eigene Subscriptions. Vor dem
 * Senden wartet jeder Test, bis beide Consumer fest am Topic registriert sind. „Container stoppen“
 * heisst im Dauerhaftigkeitstest: den Kontext schliessen (bei {@code CACHE_CONSUMER} bliebe der
 * Consumer sonst offen).
 */
class FirmRelationSyncBrokerTest {

  private static final String BROKER_URL = "vm://1531";
  private static final UUID TEN = UUID.fromString("00000153-0000-0153-0000-000000000531");
  private static final UUID FIRM = UUID.fromString("00000153-0000-0153-ffff-000000000001");
  private static final UUID EDGE = UUID.fromString("00000153-0000-0153-eeee-000000000001");

  private static EmbeddedActiveMQ broker;

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withUserConfiguration(
              FirmRelationSignalTestSupport.ListenerBeans.class,
              FirmRelationSyncJmsConfig.class,
              FirmRelationListener.class);

  @BeforeAll
  static void startBroker() throws Exception {
    broker = FirmRelationSignalTestSupport.startBroker(BROKER_URL);
  }

  @AfterAll
  static void stopBroker() throws Exception {
    if (broker != null) {
      broker.stop();
    }
  }

  @Test
  @DisplayName("FirmProviderChanged ueber den KSF-Transport: ObjectMessage, Zustellversuch 1")
  void i153_provider_signal_via_ksf_transport_reaches_processor() {
    runner
        .withPropertyValues(completeProperties(BROKER_URL, subscription("provider")))
        .run(
            ctx -> {
              assertThat(ctx).hasNotFailed();
              assertThat(ctx.getBean(ConnectionFactory.class))
                  .isInstanceOfSatisfying(
                      ActiveMQConnectionFactory.class,
                      factory ->
                          assertThat(factory.getDeserializationDenyList())
                              .isEqualTo(FirmRelationSignalTestSupport.DENY_ALL_DESERIALIZATION));
              awaitSubscribed(ctx);
              final FirmRelationSignal signal = providerSignal(TEN, FIRM);

              sendViaKsf(BROKER_URL, PROFILE, signal);

              verify(processor(ctx), timeout(5000)).process(eq(signal));
              final ArgumentCaptor<Message> received = ArgumentCaptor.forClass(Message.class);
              verify(ctx.getBean(FirmRelationSignalGuard.class))
                  .parse(received.capture(), eq(FirmRelationSignal.FIRM_PROVIDER_CHANGED));
              assertThat(received.getValue()).isInstanceOf(ObjectMessage.class);
            });
  }

  @Test
  @DisplayName("CorporateGroupEdgeChanged ueber den KSF-Transport: ObjectMessage, Zustellversuch 1")
  void i153_group_edge_signal_via_ksf_transport_reaches_processor() {
    runner
        .withPropertyValues(completeProperties(BROKER_URL, subscription("group-edge")))
        .run(
            ctx -> {
              assertThat(ctx).hasNotFailed();
              awaitSubscribed(ctx);
              final FirmRelationSignal signal = edgeSignal(TEN, EDGE);

              sendViaKsf(BROKER_URL, PROFILE, signal);

              verify(processor(ctx), timeout(5000)).process(eq(signal));
              final ArgumentCaptor<Message> received = ArgumentCaptor.forClass(Message.class);
              verify(ctx.getBean(FirmRelationSignalGuard.class))
                  .parse(received.capture(), eq(FirmRelationSignal.CORPORATE_GROUP_EDGE_CHANGED));
              assertThat(received.getValue()).isInstanceOf(ObjectMessage.class);
            });
  }

  @Test
  @DisplayName("fremdes brasiProfile wird nicht verarbeitet; ein gueltiges danach schon")
  void i153_foreign_profile_not_processed() {
    runner
        .withPropertyValues(completeProperties(BROKER_URL, subscription("foreign-profile")))
        .run(
            ctx -> {
              assertThat(ctx).hasNotFailed();
              awaitSubscribed(ctx);
              final FirmRelationSignal foreign = providerSignal(TEN, FIRM);
              final FirmRelationSignal own = providerSignal(TEN, FIRM);

              sendViaKsf(BROKER_URL, "anderes", foreign);

              verify(processor(ctx), after(1000).never()).process(any());
              // Positivkontrolle: der Listener lebt, das fremde Ereignis kommt nicht wieder.
              sendViaKsf(BROKER_URL, PROFILE, own);
              verify(processor(ctx), timeout(5000)).process(eq(own));
              verify(processor(ctx), never()).process(eq(foreign));
            });
  }

  @Test
  @DisplayName("dauerhafte Subscriptions behalten Signale, die ohne laufenden Listener kommen")
  void i153_durable_subscriptions_keep_messages_while_stopped() {
    final String[] properties = completeProperties(BROKER_URL, subscription("durable"));
    // Erster Start legt beide Subscriptions an; das Schliessen des Kontexts stoppt die Container.
    runner
        .withPropertyValues(properties)
        .run(
            ctx -> {
              assertThat(ctx).hasNotFailed();
              awaitSubscribed(ctx);
            });
    final FirmRelationSignal provider = providerSignal(TEN, FIRM);
    final FirmRelationSignal edge = edgeSignal(TEN, EDGE);

    sendViaKsf(BROKER_URL, PROFILE, provider);
    sendViaKsf(BROKER_URL, PROFILE, edge);

    runner
        .withPropertyValues(properties)
        .run(
            ctx -> {
              assertThat(ctx).hasNotFailed();
              verify(processor(ctx), timeout(5000)).process(eq(provider));
              verify(processor(ctx), timeout(5000)).process(eq(edge));
            });
  }

  @Test
  @DisplayName("Ausnahme im Processor: Rollback, erneute Zustellung mit Zustellversuch 2")
  void i153_processor_exception_redelivers() {
    runner
        .withPropertyValues(completeProperties(BROKER_URL, subscription("redelivery")))
        .run(
            ctx -> {
              assertThat(ctx).hasNotFailed();
              final FirmRelationSignalProcessor processor = processor(ctx);
              doThrow(new FirmRelationFetchException("Abruf fehlgeschlagen: HTTP 503"))
                  .doNothing()
                  .when(processor)
                  .process(any());
              awaitSubscribed(ctx);
              final FirmRelationSignal signal = providerSignal(TEN, FIRM);

              sendViaKsf(BROKER_URL, PROFILE, signal);

              verify(processor, timeout(5000)).process(eq(signal));
              verify(processor, timeout(5000)).process(eq(withAttempt(signal, 2)));
            });
  }

  // ---- Hilfsmethoden --------------------------------------------------------------------------

  private static FirmRelationSignalProcessor processor(final ApplicationContext ctx) {
    return ctx.getBean(FirmRelationSignalProcessor.class);
  }

  private static String subscription(final String test) {
    return "tm-firm-relation-broker-test." + test;
  }
}
