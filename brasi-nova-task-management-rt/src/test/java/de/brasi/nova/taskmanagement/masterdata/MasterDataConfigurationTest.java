package de.brasi.nova.taskmanagement.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import de.brasi.nova.taskmanagement.division.DivisionSyncProperties;
import jakarta.jms.ConnectionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;

/** Eigener Schalter und gemeinsamer Zugang sind unabhaengig vom Abteilungs-Consumer. */
class MasterDataConfigurationTest {

  @Test
  void default_switch_is_disabled() throws Exception {
    final var properties =
        PropertiesLoaderUtils.loadProperties(new ClassPathResource("application.properties"));
    assertThat(properties.getProperty("task-management.master-data-sync.enabled"))
        .isEqualTo("false");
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
