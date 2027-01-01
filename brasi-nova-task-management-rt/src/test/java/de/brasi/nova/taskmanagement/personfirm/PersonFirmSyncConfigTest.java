package de.brasi.nova.taskmanagement.personfirm;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.client.RestTemplateBuilder;

class PersonFirmSyncConfigTest {
  private final ApplicationContextRunner context =
      new ApplicationContextRunner()
          .withBean(RestTemplateBuilder.class, RestTemplateBuilder::new)
          .withUserConfiguration(
              PersonFirmSyncConfig.class,
              PersonFirmTokenProvider.class,
              PersonFirmClient.class,
              PersonFirmSyncJob.class);

  @Test
  void disabled_creates_no_http_token_client_or_scheduled_job() {
    context.run(
        result -> {
          assertThat(result).hasNotFailed();
          assertThat(result)
              .doesNotHaveBean(PersonFirmTokenProvider.class)
              .doesNotHaveBean(PersonFirmClient.class)
              .doesNotHaveBean(PersonFirmSyncJob.class);
          assertThat(result).doesNotHaveBean("personFirmSyncRestTemplate");
        });
  }

  @Test
  void incomplete_enabled_settings_fail_startup_with_key_names() {
    context
        .withPropertyValues("task-management.person-firm-sync.enabled=true")
        .run(
            result -> {
              assertThat(result).hasFailed();
              assertThat(result.getStartupFailure())
                  .hasRootCauseInstanceOf(IllegalStateException.class);
              Throwable failure = result.getStartupFailure();
              while (failure.getCause() != null) failure = failure.getCause();
              assertThat(failure.getMessage())
                  .contains("identity-base-url", "oauth2.client-secret");
            });
  }
}
