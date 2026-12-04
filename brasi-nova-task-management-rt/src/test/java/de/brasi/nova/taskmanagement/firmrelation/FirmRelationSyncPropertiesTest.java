package de.brasi.nova.taskmanagement.firmrelation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.brasi.nova.taskmanagement.division.DivisionSyncProperties;
import java.io.IOException;
import java.time.Duration;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;

/**
 * Prueft {@link FirmRelationSyncProperties} (Intake #153, Thema 2): Pflichtpruefung bei {@code
 * enabled=true} samt der division-sync-Schluessel (der Abgleich nutzt deren S2S-Client) und die
 * Vorgaben aus {@code application.properties}. Die Meldung nennt nur Schluessel, nie Werte.
 */
class FirmRelationSyncPropertiesTest {

  private static final String PREFIX = FirmRelationSyncProperties.PREFIX;
  private static final String DIV = DivisionSyncProperties.PREFIX;
  private static final String SECRET = "test-secret-value";

  @Test
  void disabled_needs_no_values() {
    props(false, null, null, null, null).requireCompleteWhenEnabled("", division(null, null));
  }

  @Test
  void complete_values_pass() {
    complete().requireCompleteWhenEnabled("dev-ui", division("https://app.test", SECRET));
  }

  @Test
  void enabled_without_values_names_all_missing_keys() {
    assertThatThrownBy(
            () ->
                props(true, null, " ", null, null)
                    .requireCompleteWhenEnabled("", division(null, null)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(PREFIX + ".provider-destination")
        .hasMessageContaining(PREFIX + ".provider-subscription-name")
        .hasMessageContaining(PREFIX + ".group-edge-destination")
        .hasMessageContaining(PREFIX + ".group-edge-subscription-name")
        .hasMessageContaining(DIV + ".application-base-url")
        .hasMessageContaining(DIV + ".oauth2.token-url")
        .hasMessageContaining(DIV + ".oauth2.client-id")
        .hasMessageContaining(DIV + ".oauth2.client-secret")
        .hasMessageContaining(DIV + ".oauth2.scope")
        .hasMessageContaining("ksf.event.profile");
  }

  @Test
  void missing_division_sync_keys_fail_without_values() {
    assertThatThrownBy(
            () -> complete().requireCompleteWhenEnabled("dev-ui", division(null, SECRET)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(DIV + ".application-base-url")
        .hasMessageNotContaining(PREFIX + ".provider-destination")
        .hasMessageNotContaining(SECRET);
  }

  @Test
  void same_subscription_names_or_bad_page_size_rejected() {
    final FirmRelationSyncProperties same =
        new FirmRelationSyncProperties(
            true,
            "jms.topic.a",
            "task-management.same",
            "jms.topic.b",
            "task-management.same",
            5,
            new FirmRelationSyncProperties.Resync("0 45 3 * * *", 500),
            Duration.ofDays(30));
    assertThatThrownBy(
            () -> same.requireCompleteWhenEnabled("dev-ui", division("https://a.test", SECRET)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("subscription-name");

    final FirmRelationSyncProperties page =
        new FirmRelationSyncProperties(
            true,
            "jms.topic.a",
            "task-management.a",
            "jms.topic.b",
            "task-management.b",
            5,
            new FirmRelationSyncProperties.Resync("0 45 3 * * *", 1001),
            Duration.ofDays(30));
    assertThatThrownBy(
            () -> page.requireCompleteWhenEnabled("dev-ui", division("https://a.test", SECRET)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(PREFIX + ".resync.page-size");
  }

  @Test
  void defaults_from_application_properties_bound_to_profile() throws IOException {
    final Properties raw =
        PropertiesLoaderUtils.loadProperties(new ClassPathResource("application.properties"));
    raw.setProperty("ksf.event.profile", "dev-ui");
    final MutablePropertySources sources = new MutablePropertySources();
    sources.addFirst(new PropertiesPropertySource("test", raw));
    final FirmRelationSyncProperties bound =
        new Binder(
                ConfigurationPropertySources.from(sources),
                new PropertySourcesPlaceholdersResolver(sources))
            .bind(PREFIX, FirmRelationSyncProperties.class)
            .get();

    assertThat(bound.enabled()).isFalse();
    assertThat(bound.providerDestination())
        .isEqualTo("jms.topic.brasi-nova.dev-ui.firm-relations.FirmProviderChanged");
    assertThat(bound.groupEdgeDestination())
        .isEqualTo("jms.topic.brasi-nova.dev-ui.firm-relations.CorporateGroupEdgeChanged");
    assertThat(bound.providerSubscriptionName()).isEqualTo("task-management.firm-provider.dev-ui");
    assertThat(bound.groupEdgeSubscriptionName())
        .isEqualTo("task-management.corporate-group-edge.dev-ui");
    assertThat(bound.maxDeliveryAttempts()).isEqualTo(5);
    assertThat(bound.resync().cron()).isNotBlank();
    assertThat(bound.resync().pageSize()).isEqualTo(500);
    assertThat(bound.receiptRetention()).isEqualTo(Duration.ofDays(30));
  }

  // ---- Hilfsmethoden --------------------------------------------------------------------------

  private static FirmRelationSyncProperties complete() {
    return props(
        true,
        "jms.topic.brasi-nova.dev-ui.firm-relations.FirmProviderChanged",
        "task-management.firm-provider.dev-ui",
        "jms.topic.brasi-nova.dev-ui.firm-relations.CorporateGroupEdgeChanged",
        "task-management.corporate-group-edge.dev-ui");
  }

  private static FirmRelationSyncProperties props(
      final boolean enabled,
      final String providerDestination,
      final String providerSubscription,
      final String edgeDestination,
      final String edgeSubscription) {
    return new FirmRelationSyncProperties(
        enabled,
        providerDestination,
        providerSubscription,
        edgeDestination,
        edgeSubscription,
        5,
        new FirmRelationSyncProperties.Resync("0 45 3 * * *", 500),
        Duration.ofDays(30));
  }

  private static DivisionSyncProperties division(final String baseUrl, final String secret) {
    return new DivisionSyncProperties(
        false,
        null,
        null,
        baseUrl,
        new DivisionSyncProperties.OAuth2(
            baseUrl == null ? null : "https://identity.test/oauth2/token",
            baseUrl == null ? null : "tm-client",
            secret,
            baseUrl == null ? null : "masterdata.sync.read"),
        5,
        null,
        null,
        null);
  }
}
