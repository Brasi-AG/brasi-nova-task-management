package de.brasi.nova.taskmanagement.personfirm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class PersonFirmSyncPropertiesTest {
  @Test
  void disabled_needs_no_connection_settings_and_defaults_are_bounded() {
    final var properties =
        new Binder(
                new MapConfigurationPropertySource(
                    Map.of("task-management.person-firm-sync.enabled", "false")))
            .bind(PersonFirmSyncProperties.PREFIX, Bindable.of(PersonFirmSyncProperties.class))
            .get();
    assertThat(properties.enabled()).isFalse();
    assertThat(properties.interval()).isEqualTo(Duration.ofMinutes(10));
    assertThat(properties.pageSize()).isEqualTo(50);
    assertThat(properties.connectTimeout()).isEqualTo(Duration.ofSeconds(5));
    assertThat(properties.readTimeout()).isEqualTo(Duration.ofSeconds(30));
    assertThatCode(properties::requireCompleteWhenEnabled).doesNotThrowAnyException();
  }

  @Test
  void enabled_requires_complete_settings_without_showing_values() {
    final var properties =
        new PersonFirmSyncProperties(true, null, null, Duration.ZERO, 201, null, Duration.ZERO);
    assertThatThrownBy(properties::requireCompleteWhenEnabled)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("identity-base-url")
        .hasMessageContaining("oauth2.client-id")
        .hasMessageContaining("page-size")
        .hasMessageContaining("connect-timeout");
  }

  @Test
  void configuration_to_string_does_not_disclose_connection_or_credentials() {
    final var oauth =
        new PersonFirmSyncProperties.OAuth2(
            "https://identity.example.test/token",
            "synthetic-client",
            "synthetic-secret",
            "identity:effective-permissions:read");
    final var properties =
        new PersonFirmSyncProperties(
            true,
            "https://identity.example.test",
            oauth,
            Duration.ofMinutes(10),
            50,
            Duration.ofSeconds(5),
            Duration.ofSeconds(30));
    assertThatCode(properties::requireCompleteWhenEnabled).doesNotThrowAnyException();
    assertThat(properties.toString()).doesNotContain("synthetic", "example.test");
    assertThat(oauth.toString()).doesNotContain("synthetic", "example.test");
  }

  @ParameterizedTest
  @ValueSource(longs = {-1, 0, Long.MAX_VALUE})
  void invalid_or_unrepresentable_timeouts_fail_with_the_setting_key(final long seconds) {
    final var oauth =
        new PersonFirmSyncProperties.OAuth2(
            "https://identity.example.test/token",
            "synthetic-client",
            "synthetic-secret",
            PersonFirmSyncProperties.SCOPE);
    final var properties =
        new PersonFirmSyncProperties(
            true,
            "https://identity.example.test",
            oauth,
            Duration.ofMinutes(10),
            50,
            Duration.ofSeconds(seconds),
            Duration.ofSeconds(30));
    assertThatThrownBy(properties::requireCompleteWhenEnabled)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("connect-timeout");
  }
}
