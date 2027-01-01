package de.brasi.nova.taskmanagement.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import de.brasi.nova.taskmanagement.division.DivisionSyncProperties;
import de.brasi.nova.taskmanagement.entity.TaskMasterDataSyncState;
import de.brasi.nova.taskmanagement.masterdata.MasterDataRequest.Kind;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import de.brasi.nova.taskmanagement.refentity.UserReadRepository;
import de.brasi.nova.taskmanagement.repository.TaskMasterDataSyncStateRepository;
import jakarta.jms.ConnectionFactory;
import java.time.LocalDateTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;
import org.springframework.core.io.support.ResourcePropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

/** Eigener Schalter und gemeinsamer Zugang sind unabhaengig vom Abteilungs-Consumer. */
class MasterDataConfigurationTest {

  @Test
  void default_switch_is_disabled() throws Exception {
    final var properties =
        PropertiesLoaderUtils.loadProperties(new ClassPathResource("application.properties"));
    assertThat(properties.getProperty("task-management.master-data-sync.enabled"))
        .isEqualTo("false");
  }

  @ParameterizedTest
  @CsvSource({"false,false", "false,true", "true,false", "true,true"})
  void shared_technical_tenant_starts_with_default_or_override_and_either_switch(
      final boolean enabled, final boolean override) throws Exception {
    final ResourcePropertySource defaults =
        new ResourcePropertySource("classpath:application.properties");
    final long expectedTenant = override ? 712L : 1000000001L;
    final TaskMasterDataSyncStateRepository states = mock(TaskMasterDataSyncStateRepository.class);
    final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    when(manager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
    ApplicationContextRunner runner =
        new ApplicationContextRunner()
            .withInitializer(ctx -> ctx.getEnvironment().getPropertySources().addLast(defaults))
            .withUserConfiguration(MasterDataWriter.class, MasterDataResyncJob.class)
            .withBean(FirmReadRepository.class, () -> mock(FirmReadRepository.class))
            .withBean(UserReadRepository.class, () -> mock(UserReadRepository.class))
            .withBean(TaskMasterDataSyncStateRepository.class, () -> states)
            .withBean(PlatformTransactionManager.class, () -> manager)
            .withBean(MasterDataProcessor.class, () -> mock(MasterDataProcessor.class))
            .withPropertyValues("task-management.master-data-sync.enabled=" + enabled);
    if (override) {
      runner = runner.withPropertyValues("ksf.sequence.default.tenant-id=" + expectedTenant);
    }
    runner.run(
        ctx -> {
          assertThat(ctx).hasNotFailed().hasSingleBean(MasterDataWriter.class);
          final UUID source = UUID.randomUUID();
          ctx.getBean(MasterDataWriter.class)
              .recordFailure(
                  new MasterDataRequest(
                      Kind.FIRM, source, source, LocalDateTime.of(2026, 12, 31, 10, 0)),
                  "HTTP_404");
          verify(states).findForUpdate("FIRM", source, expectedTenant);
          final ArgumentCaptor<TaskMasterDataSyncState> saved =
              ArgumentCaptor.forClass(TaskMasterDataSyncState.class);
          verify(states).save(saved.capture());
          assertThat(saved.getValue().getTenantId()).isEqualTo(expectedTenant);
          if (enabled) {
            ctx.getBean(MasterDataResyncJob.class).run();
            verify(states).findFailures(expectedTenant);
          } else {
            assertThat(ctx).doesNotHaveBean(MasterDataResyncJob.class);
          }
        });
  }

  @Test
  void enabled_master_data_consumer_checks_connection_even_when_division_consumer_is_off() {
    final var properties =
        new DivisionSyncProperties(false, null, null, null, null, 5, null, null, null);
    assertThatThrownBy(
            () ->
                new MasterDataJmsConfig()
                    .masterDataListenerFactory(mock(ConnectionFactory.class), properties, "test"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("application-base-url")
        .hasMessageContaining("oauth2.client-secret");
  }
}
