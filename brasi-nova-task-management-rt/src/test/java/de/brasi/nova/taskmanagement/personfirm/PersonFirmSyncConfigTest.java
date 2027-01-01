package de.brasi.nova.taskmanagement.personfirm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import de.brasi.nova.taskmanagement.repository.TaskPersonFirmRepository;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

class PersonFirmSyncConfigTest {
  private final List<SimpleClientHttpRequestFactory> requestFactories = new ArrayList<>();
  private final ApplicationContextRunner context =
      new ApplicationContextRunner()
          .withBean(
              RestTemplateBuilder.class,
              () ->
                  new RestTemplateBuilder()
                      .requestFactory(
                          () -> {
                            final var factory = new SimpleClientHttpRequestFactory();
                            requestFactories.add(factory);
                            return factory;
                          }))
          .withUserConfiguration(
              PersonFirmSyncConfig.class,
              PersonFirmTokenProvider.class,
              PersonFirmClient.class,
              PersonFirmSyncJob.class);

  @Test
  void enabled_wires_own_token_bearer_client_timeouts_and_resolvable_schedule() {
    context
        .withUserConfiguration(SchedulingConfig.class)
        .withBean(
            TaskScheduler.class,
            () -> {
              final var scheduler = mock(TaskScheduler.class);
              when(scheduler.getClock()).thenReturn(Clock.systemUTC());
              return scheduler;
            })
        .withBean(PersonFirmWriter.class, () -> mock(PersonFirmWriter.class))
        .withBean(TaskPersonFirmRepository.class, () -> mock(TaskPersonFirmRepository.class))
        .withBean("unrelatedRestTemplate", RestTemplate.class, RestTemplate::new)
        .withPropertyValues(
            "task-management.person-firm-sync.enabled=true",
            "task-management.person-firm-sync.identity-base-url=https://identity.example.test",
            "task-management.person-firm-sync.oauth2.token-url=https://identity.example.test/token",
            "task-management.person-firm-sync.oauth2.client-id=synthetic-client",
            "task-management.person-firm-sync.oauth2.client-secret=synthetic-secret",
            "task-management.person-firm-sync.oauth2.scope=identity:effective-permissions:read",
            "task-management.person-firm-sync.interval=37s",
            "task-management.person-firm-sync.page-size=7",
            "task-management.person-firm-sync.connect-timeout=1250ms",
            "task-management.person-firm-sync.read-timeout=2750ms")
        .run(
            result -> {
              assertThat(result).hasNotFailed();
              assertThat(result)
                  .hasSingleBean(PersonFirmTokenProvider.class)
                  .hasSingleBean(PersonFirmClient.class)
                  .hasSingleBean(PersonFirmSyncJob.class);
              final RestTemplate template =
                  result.getBean("personFirmSyncRestTemplate", RestTemplate.class);
              final RestTemplate unrelated =
                  result.getBean("unrelatedRestTemplate", RestTemplate.class);
              assertThat(result.getBean(RestTemplate.class)).isSameAs(unrelated);
              assertThat(requestFactories)
                  .hasSize(2)
                  .allSatisfy(
                      factory -> {
                        assertThat(ReflectionTestUtils.getField(factory, "connectTimeout"))
                            .isEqualTo(1250);
                        assertThat(ReflectionTestUtils.getField(factory, "readTimeout"))
                            .isEqualTo(2750);
                      });
              assertThat(
                      result
                          .getBean(ScheduledAnnotationBeanPostProcessor.class)
                          .getScheduledTasks())
                  .singleElement()
                  .satisfies(
                      task ->
                          assertThat(((FixedDelayTask) task.getTask()).getIntervalDuration())
                              .isEqualTo(Duration.ofSeconds(37)));

              final var tokens = result.getBean(PersonFirmTokenProvider.class);
              final RestTemplate tokenTemplate =
                  (RestTemplate) ReflectionTestUtils.getField(tokens, "template");
              assertThat(tokenTemplate).isNotSameAs(template);
              final var tokenServer = MockRestServiceServer.bindTo(tokenTemplate).build();
              final var identityServer = MockRestServiceServer.bindTo(template).build();
              final var unrelatedServer = MockRestServiceServer.bindTo(unrelated).build();
              tokenServer
                  .expect(requestTo("https://identity.example.test/token"))
                  .andExpect(
                      header("Authorization", "Basic c3ludGhldGljLWNsaWVudDpzeW50aGV0aWMtc2VjcmV0"))
                  .andExpect(
                      content()
                          .string(
                              "grant_type=client_credentials&scope=identity%3Aeffective-permissions%3Aread"))
                  .andRespond(
                      withSuccess(
                          "{\"access_token\":\"synthetic-token\",\"expires_in\":300}",
                          MediaType.APPLICATION_JSON));
              identityServer
                  .expect(
                      requestTo(
                          "https://identity.example.test/api/v1/security/effective-permissions?page=0&size=7"))
                  .andExpect(header("Authorization", "Bearer synthetic-token"))
                  .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
              result.getBean(PersonFirmSyncJob.class).run();
              assertThat(tokens.accessToken()).isEqualTo("synthetic-token");
              tokenServer.verify();
              identityServer.verify();
              unrelatedServer.verify();
            });
  }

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

  @Configuration(proxyBeanMethods = false)
  @EnableScheduling
  static class SchedulingConfig {}
}
