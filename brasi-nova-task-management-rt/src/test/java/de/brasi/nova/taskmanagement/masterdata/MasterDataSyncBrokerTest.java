package de.brasi.nova.taskmanagement.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import de.brasi.nova.taskmanagement.division.DivisionSyncProperties;
import de.brasi.nova.taskmanagement.masterdata.MasterDataRequest.Kind;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import de.brasi.nova.taskmanagement.refentity.UserReadRepository;
import de.brasi.nova.taskmanagement.repository.TaskMasterDataSyncStateRepository;
import io.keel.framework.api.event.NovaEventDeliveryMode;
import io.keel.framework.api.event.NovaEventEnvelope;
import io.keel.framework.api.event.NovaEventLinks;
import io.keel.framework.api.event.NovaEventSemantics;
import io.keel.framework.integration.autoconfigure.KsfArtemisTransportAutoConfiguration;
import io.keel.framework.integration.event.KsfEventProperties;
import io.keel.framework.integration.event.consume.NovaEventProfileGuard;
import io.keel.framework.integration.event.publish.NovaEventStandardHeaders;
import io.keel.framework.integration.event.publish.NovaEventTransport;
import jakarta.jms.ConnectionFactory;
import jakarta.jms.Message;
import jakarta.jms.ObjectMessage;
import java.time.Instant;
import java.util.UUID;
import org.apache.activemq.artemis.core.config.impl.ConfigurationImpl;
import org.apache.activemq.artemis.core.server.embedded.EmbeddedActiveMQ;
import org.apache.activemq.artemis.jms.client.ActiveMQConnectionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jms.JmsAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Echter KSF-Sendeweg gegen Artemis in-VM; jede Body-Deserialisierung ist verboten. */
class MasterDataSyncBrokerTest {
  private static final String BROKER = "vm://2101";
  private static final String PROFILE = "master-data-test";
  private static EmbeddedActiveMQ broker;

  @BeforeAll
  static void startBroker() throws Exception {
    for (final String name :
        new String[] {
          "org.apache.activemq.audit.base",
          "org.apache.activemq.audit.message",
          "org.apache.activemq.audit.resource"
        }) {
      if (LoggerFactory.getLogger(name) instanceof ch.qos.logback.classic.Logger logger) {
        logger.setLevel(ch.qos.logback.classic.Level.OFF);
      }
    }
    final ConfigurationImpl config = new ConfigurationImpl();
    config.setPersistenceEnabled(false);
    config.setSecurityEnabled(false);
    config.setJMXManagementEnabled(false);
    config.addAcceptorConfiguration("invm", BROKER);
    broker = new EmbeddedActiveMQ();
    broker.setConfiguration(config);
    broker.start();
  }

  @AfterAll
  static void stopBroker() throws Exception {
    if (broker != null) {
      broker.stop();
    }
  }

  @Test
  void both_resolver_queues_receive_ksf_object_messages_without_reading_the_body() {
    runner(true)
        .run(
            ctx -> {
              assertThat(ctx).hasNotFailed();
              for (final Kind kind : Kind.values()) {
                final UUID tenant = UUID.randomUUID();
                final UUID ref = UUID.randomUUID();
                send(kind, tenant, ref, PROFILE);
                verify(ctx.getBean(MasterDataProcessor.class), timeout(5000))
                    .process(eq(kind), eq(tenant), eq(ref), eq(1));
              }
              final ArgumentCaptor<Message> received = ArgumentCaptor.forClass(Message.class);
              verify(ctx.getBean(MasterDataSignalGuard.class), org.mockito.Mockito.times(2))
                  .parse(received.capture(), any());
              assertThat(received.getAllValues())
                  .allSatisfy(message -> assertThat(message).isInstanceOf(ObjectMessage.class));
            });
  }

  @Test
  void disabled_switch_creates_neither_listener_factory_nor_job_and_preserves_queued_signal() {
    final UUID tenant = UUID.randomUUID();
    final UUID ref = UUID.randomUUID();
    runner(false)
        .run(
            ctx -> {
              assertThat(ctx).hasNotFailed();
              assertThat(ctx).doesNotHaveBean(MasterDataListener.class);
              assertThat(ctx).doesNotHaveBean("masterDataListenerFactory");
              assertThat(ctx).doesNotHaveBean(MasterDataResyncJob.class);
              send(Kind.FIRM, tenant, ref, PROFILE);
              verify(ctx.getBean(MasterDataProcessor.class), never())
                  .process(any(), any(), any(), anyInt());
            });
    runner(true)
        .run(
            ctx ->
                verify(ctx.getBean(MasterDataProcessor.class), timeout(5000))
                    .process(eq(Kind.FIRM), eq(tenant), eq(ref), eq(1)));
  }

  @Test
  void wrong_profile_is_acknowledged_and_next_valid_signal_is_processed() {
    runner(true)
        .run(
            ctx -> {
              final UUID tenant = UUID.randomUUID();
              final UUID foreign = UUID.randomUUID();
              final UUID own = UUID.randomUUID();
              send(Kind.EMPLOYEE, tenant, foreign, "foreign");
              send(Kind.EMPLOYEE, tenant, own, PROFILE);
              verify(ctx.getBean(MasterDataProcessor.class), timeout(5000))
                  .process(eq(Kind.EMPLOYEE), eq(tenant), eq(own), eq(1));
              verify(ctx.getBean(MasterDataProcessor.class), never())
                  .process(eq(Kind.EMPLOYEE), eq(tenant), eq(foreign), anyInt());
            });
  }

  private static ApplicationContextRunner runner(final boolean enabled) {
    return new ApplicationContextRunner()
        .withUserConfiguration(
            ListenerBeans.class,
            MasterDataJmsConfig.class,
            MasterDataListener.class,
            MasterDataResyncJob.class)
        .withPropertyValues(
            "task-management.master-data-sync.enabled=" + enabled,
            "ksf.sequence.default.tenant-id=709",
            "ksf.event.profile=" + PROFILE,
            "spring.jms.listener.auto-startup=false",
            "task-management.division-sync.enabled=false",
            "task-management.division-sync.application-base-url=https://application.example.test",
            "task-management.division-sync.oauth2.token-url=https://identity.example.test/token",
            "task-management.division-sync.oauth2.client-id=synthetic-client",
            "task-management.division-sync.oauth2.client-secret=synthetic-secret",
            "task-management.division-sync.oauth2.scope=masterdata.sync.read");
  }

  private static void send(
      final Kind kind, final UUID tenant, final UUID ref, final String profile) {
    final String event = kind == Kind.FIRM ? "CompanyChanged" : "EmployeeChanged";
    final String category = kind == Kind.FIRM ? "companies" : "employees";
    final var envelope =
        NovaEventEnvelope.builder()
            .schemaVersion(1)
            .eventName(event)
            .tenantId(tenant)
            .aggregateType(kind == Kind.FIRM ? "Firm" : "Employee")
            .aggregateId(ref)
            .aggregateRefId(17L)
            .aggregateVersion(1)
            .eventId(UUID.randomUUID())
            .occurredAt(Instant.parse("2026-12-31T10:00:00Z"))
            .semantics(NovaEventSemantics.FACT)
            .deliveryMode(NovaEventDeliveryMode.SNAPSHOT_LINK_PREFERRED)
            .links(new NovaEventLinks("/synthetic/masterdata", "/synthetic/masterdata/snapshot"))
            .build();
    new ApplicationContextRunner()
        .withConfiguration(
            AutoConfigurations.of(
                JmsAutoConfiguration.class, KsfArtemisTransportAutoConfiguration.class))
        .withBean(ConnectionFactory.class, () -> new ActiveMQConnectionFactory(BROKER))
        .withPropertyValues("ksf.event.profile=" + PROFILE)
        .run(
            ctx -> {
              assertThat(ctx).hasNotFailed();
              ctx.getBean(NovaEventTransport.class)
                  .send(
                      "jms.queue.brasi-nova."
                          + PROFILE
                          + ".task-management."
                          + category
                          + "."
                          + event,
                      envelope,
                      NovaEventStandardHeaders.assemble(
                          envelope, profile, "brasi-nova-application"));
            });
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(DivisionSyncProperties.class)
  static class ListenerBeans {
    @Bean
    ConnectionFactory connectionFactory() {
      final var factory = new ActiveMQConnectionFactory(BROKER);
      factory.setDeserializationDenyList("*");
      return factory;
    }

    @Bean
    NovaEventProfileGuard novaEventProfileGuard() {
      final var properties = new KsfEventProperties();
      properties.setProfile(PROFILE);
      return new NovaEventProfileGuard(properties);
    }

    @Bean
    MasterDataSignalGuard masterDataSignalGuard() {
      return spy(new MasterDataSignalGuard());
    }

    @Bean
    MasterDataProcessor masterDataProcessor() {
      return mock(MasterDataProcessor.class);
    }

    @Bean
    FirmReadRepository firms() {
      return mock(FirmReadRepository.class);
    }

    @Bean
    UserReadRepository users() {
      return mock(UserReadRepository.class);
    }

    @Bean
    TaskMasterDataSyncStateRepository states() {
      return mock(TaskMasterDataSyncStateRepository.class);
    }
  }
}
