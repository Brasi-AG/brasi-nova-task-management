package de.brasi.nova.taskmanagement.configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import de.brasi.nova.taskmanagement.security.TaskManagementPermissions;
import de.brasi.nova.taskmanagement.security.TaskPermissionCatalog;
import io.keel.framework.authz.contract.ModuleActionMessage;
import io.keel.framework.authz.contract.ModuleRegistrationMessage;
import io.keel.framework.authz.contract.PermissionCatalog;
import io.keel.framework.authz.contract.PermissionDefinition;
import io.keel.framework.security.KsfSecurityAutoConfiguration;
import io.keel.framework.security.registration.ModuleRegistrationClient;
import io.keel.framework.security.registration.ModuleRegistrationProperties;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class TaskModuleRegistrationConfigTest {

  private static final List<Tuple> EXPECTED_REGISTERED_ACTIONS =
      List.of(
          tuple("TASK_READ", "Aufgaben lesen"),
          tuple("TASK_WRITE", "Aufgaben schreiben"),
          tuple("TASK_CREATE", "Aufgaben erstellen"),
          tuple("NOTIFICATION_READ", "Benachrichtigungen lesen"),
          tuple("NOTIFICATION_WRITE", "Benachrichtigungen schreiben"),
          tuple("TAG_ADMIN", "Tags verwalten"),
          tuple("GROUP_TAG_ADMIN", "Verbund-Tags verwalten"));

  private final AtomicInteger requests = new AtomicInteger();
  private final AtomicReference<String> requestBody = new AtomicReference<>();
  private HttpServer server;

  @BeforeEach
  void start_registration_server() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        ModuleRegistrationClient.REGISTRATION_PATH,
        exchange -> {
          try {
            requests.incrementAndGet();
            requestBody.set(
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(204, -1);
          } finally {
            exchange.close();
          }
        });
    server.start();
  }

  @AfterEach
  void stop_registration_server() {
    if (server != null) {
      server.stop(0);
    }
  }

  @Test
  void registers_the_existing_action_keys_and_display_names() {
    runner()
        .run(
            context -> {
              final ModuleRegistrationMessage message =
                  register(context.getBean(ModuleRegistrationClient.class));
              assertThat(message.actions())
                  .extracting(ModuleActionMessage::actionKey, ModuleActionMessage::displayName)
                  .containsExactlyElementsOf(EXPECTED_REGISTERED_ACTIONS);
            });
  }

  @Test
  void registers_the_complete_bare_action_catalog_from_task_permissions() {
    runner()
        .run(
            context -> {
              assertThat(context.getBeanNamesForType(ModuleRegistrationClient.class)).hasSize(1);
              final ModuleRegistrationMessage message =
                  register(context.getBean(ModuleRegistrationClient.class));
              assertThat(message.moduleName()).isEqualTo(TaskManagementPermissions.MODULE_NAME);
              assertThat(message.moduleVersion()).isNotBlank().isEqualTo("1.1.0");
              assertThat(message.displayName()).isNotBlank().isEqualTo("Task Management");
              assertThat(message.actions())
                  .extracting(ModuleActionMessage::actionKey)
                  .containsExactlyElementsOf(TaskManagementPermissions.ALL_ACTION_KEYS);
              assertThat(message.actions())
                  .hasSize(7)
                  .allSatisfy(
                      action -> {
                        assertThat(action.actionKey()).doesNotContain(":");
                        assertThat(action.displayName()).isNotBlank();
                      });
              assertThat(message.actions())
                  .extracting(ModuleActionMessage::actionKey)
                  .contains(TaskManagementPermissions.TASK_CREATE_ACTION);
            });
  }

  @Test
  void runtime_defaults_to_registration_disabled() throws Exception {
    final Properties properties = new Properties();
    try (InputStream input =
        getClass().getClassLoader().getResourceAsStream("application.properties")) {
      assertThat(input).isNotNull();
      properties.load(input);
    }
    assertThat(properties.getProperty("ksf.module-registration.enabled")).isEqualTo("false");

    runner()
        .withPropertyValues(
            "ksf.module-registration.enabled="
                + properties.getProperty("ksf.module-registration.enabled"))
        .run(
            context -> {
              assertThat(context.getBeanNamesForType(ModuleRegistrationClient.class)).isEmpty();
              assertThat(requests.get()).isZero();
            });
  }

  @Test
  void enabled_registration_with_blank_external_key_skips_http() {
    runner()
        .withPropertyValues("ksf.module-registration.api-key= ")
        .run(
            context -> {
              assertThat(context.getBean(ModuleRegistrationProperties.class).getApiKey()).isBlank();
              assertThat(context.getBean(ModuleRegistrationClient.class).register()).isFalse();
              assertThat(requests.get()).isZero();
            });
  }

  @Test
  void exposes_the_module_catalog_without_locked_or_legacy_authorities() {
    runner()
        .run(
            context -> {
              assertThat(context).hasSingleBean(PermissionCatalog.class);
              final PermissionCatalog catalog = context.getBean(PermissionCatalog.class);
              assertThat(catalog.moduleName()).isEqualTo(TaskManagementPermissions.MODULE_NAME);
              assertThat(catalog.moduleVersion()).isEqualTo("1.1.0");
              assertThat(catalog.displayName()).isEqualTo("Task Management");
              assertThat(catalog.lockedAuthorities()).isEmpty();
              assertThat(catalog.legacyAuthorities()).isEmpty();
              assertThat(catalog.permissions())
                  .extracting(PermissionDefinition::authority)
                  .containsExactlyElementsOf(TaskManagementPermissions.ALL_AUTHORITIES);
            });
  }

  @Test
  void registers_the_area_and_level_of_all_seven_permissions() {
    runner()
        .run(
            context -> {
              final ModuleRegistrationMessage message =
                  register(context.getBean(ModuleRegistrationClient.class));
              assertThat(message.actions())
                  .extracting(
                      ModuleActionMessage::actionKey,
                      ModuleActionMessage::areaKey,
                      ModuleActionMessage::areaName,
                      ModuleActionMessage::level)
                  .containsExactly(
                      tuple("TASK_READ", "TASK", "Aufgaben", "READ"),
                      tuple("TASK_WRITE", "TASK", "Aufgaben", null),
                      tuple("TASK_CREATE", "TASK", "Aufgaben", "CREATE"),
                      tuple("NOTIFICATION_READ", "NOTIFICATION", "Benachrichtigungen", "READ"),
                      tuple("NOTIFICATION_WRITE", "NOTIFICATION", "Benachrichtigungen", null),
                      tuple("TAG_ADMIN", "TAG", "Schlagwörter", "SPECIAL"),
                      tuple("GROUP_TAG_ADMIN", "TAG", "Schlagwörter", "SPECIAL"));
            });
  }

  @Test
  void registers_all_seven_permissions_for_brasi_without_second_factor() {
    runner()
        .run(
            context -> {
              final ModuleRegistrationMessage message =
                  register(context.getBean(ModuleRegistrationClient.class));
              assertThat(message.actions())
                  .hasSize(7)
                  .allSatisfy(
                      action -> {
                        assertThat(action.audience()).isEqualTo("BRASI_ONLY");
                        assertThat(action.grantAuthority()).isEqualTo("BRASI");
                        assertThat(action.secondFactorRequired()).isFalse();
                      });
            });
  }

  private ApplicationContextRunner runner() {
    return new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(KsfSecurityAutoConfiguration.class))
        .withUserConfiguration(TaskPermissionCatalog.class)
        .withPropertyValues(
            "ksf.module-registration.enabled=true",
            "ksf.module-registration.api-key=synthetic-registration-test-key",
            "ksf.module-registration.security-server-url=http://127.0.0.1:"
                + server.getAddress().getPort());
  }

  private ModuleRegistrationMessage register(final ModuleRegistrationClient client)
      throws Exception {
    assertThat(client.register()).isTrue();
    assertThat(requests.get()).isEqualTo(1);
    assertThat(requestBody.get()).isNotBlank();
    return new ObjectMapper().readValue(requestBody.get(), ModuleRegistrationMessage.class);
  }
}
