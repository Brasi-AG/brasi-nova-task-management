package de.brasi.nova.taskmanagement.dictionary;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import de.brasi.nova.taskmanagement.repository.TaskTagRepository;
import de.brasi.nova.taskmanagement.repository.dictionary.NotificationSeverityRepository;
import de.brasi.nova.taskmanagement.repository.dictionary.NotificationTypeRepository;
import de.brasi.nova.taskmanagement.repository.dictionary.TagSeverityRepository;
import de.brasi.nova.taskmanagement.repository.dictionary.TaskDirectionRepository;
import de.brasi.nova.taskmanagement.repository.dictionary.TaskPriorityRepository;
import de.brasi.nova.taskmanagement.repository.dictionary.TaskStatusRepository;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItDb;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItEnabled;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItEnv;
import io.keel.framework.api.model.HasEntityId;
import io.keel.framework.api.security.AuditorProvider;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import io.keel.framework.persistence.autoconfigure.KsfPersistenceAutoConfiguration;
import io.keel.framework.persistence.factory.EnableNovaRepositories;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.EnableTransactionManagement;

/**
 * Repository-IT fuer die Info-Summary-Queries {@code findAllInfoSummaries} und {@code
 * findInfoSummary} der sieben Dictionary-Repositories (TaskTag, TaskStatus, TaskPriority,
 * TaskDirection, NotificationType, NotificationSeverity, TagSeverity) gegen echte MSSQL-Wegwerf-DB
 * (Flyway-Schema).
 *
 * <p>Hintergrund: Der KSF-2.3.40-Regen hat beide Queries umgestellt (Gueltigkeit auf Datumsebene,
 * neuer Parameter {@code :dictPublicGlobal}, Schalter {@code ksf.dictionary.system-public-global},
 * in task-management aus). Beweist je Repository:
 *
 * <ul>
 *   <li>beide Queries laufen fehlerfrei (Bindung von {@code :dictPublicGlobal} funktioniert)
 *   <li>Gueltigkeitsfenster auf Datumsebene: Beginn heute zaehlt, Beginn morgen zaehlt nicht, Ende
 *       heute zaehlt, Ende gestern zaehlt nicht
 *   <li>die per Flyway geseedeten Eintraege sind weiter sichtbar
 *   <li>TaskTag: bei ausgeschaltetem Schalter sieht ein Mandantenkontext nur die eigenen Tags,
 *       nicht die globalen
 * </ul>
 *
 * <p>Uebersprungen, wenn kein MSSQL-Zugang konfiguriert ist ({@link RefSchemaItEnabled}).
 */
@SpringBootTest(
    classes = DictionaryInfoSummaryQueryIT.ItConfig.class,
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
      "spring.main.banner-mode=off",
      "spring.cloud.config.enabled=false",
      "spring.cloud.bootstrap.enabled=false",
      "spring.cloud.config.import-check.enabled=false",
      "spring.cloud.discovery.enabled=false",
      "spring.flyway.enabled=true",
      "spring.flyway.baseline-on-migrate=true",
      "spring.flyway.baseline-version=0",
      "spring.flyway.locations=classpath:db/migration",
      "ksf.persistence.dialect=MSSQL",
      "ksf.persistence.ddl-auto=none",
      // Wie in task-management produktiv: globale SYSTEM_PUBLIC-Eintraege nicht fuer Mandanten.
      "ksf.dictionary.system-public-global=false",
      "ksf.module-registration.enabled=false",
    })
@RefSchemaItEnabled
@Execution(ExecutionMode.SAME_THREAD)
class DictionaryInfoSummaryQueryIT {

  /** Mandant fuer den Verbund-Tag (TASK_TAG.TENANT_ID &gt; 0 erlaubt seit V19). */
  private static final long TENANT_ID = 720L;

  /** Die sieben Dictionary-Tabellen mit Seed-Id-Block und einer per Flyway geseedeten Id. */
  enum Dict {
    TASK_TAG("TASK_TAG", 880100L, null, false),
    TASK_STATUS("DIC_TASK_STATUS", 880200L, 101L, true),
    TASK_PRIORITY("DIC_TASK_PRIORITY", 880300L, 201L, true),
    TASK_DIRECTION("DIC_TASK_DIRECTION", 880400L, 301L, true),
    NOTIFICATION_TYPE("DIC_NOTIFICATION_TYPE", 880500L, 401L, true),
    NOTIFICATION_SEVERITY("DIC_NOTIFICATION_SEVERITY", 880600L, 501L, true),
    TAG_SEVERITY("DIC_TAG_SEVERITY", 880700L, 601L, true);

    final String table;
    final long baseId;

    /** Per Flyway geseedete Id (V1), {@code null} bei TASK_TAG (kein Seed). */
    final Long seededId;

    /** Tabelle hat die Spalte CODE (TASK_TAG nicht). */
    final boolean hasCode;

    Dict(final String table, final long baseId, final Long seededId, final boolean hasCode) {
      this.table = table;
      this.baseId = baseId;
      this.seededId = seededId;
      this.hasCode = hasCode;
    }

    long validFromTodayId() {
      return baseId + 1;
    }

    long startsTomorrowId() {
      return baseId + 2;
    }

    long endsTodayId() {
      return baseId + 3;
    }

    long endedYesterdayId() {
      return baseId + 4;
    }
  }

  /** Verbund-Tag des Mandanten {@link #TENANT_ID}, heute gueltig. */
  private static final long TENANT_TAG_ID = 880190L;

  private static HikariDataSource master;
  private static String dbName;

  @DynamicPropertySource
  static void configureDb(final DynamicPropertyRegistry registry) {
    master = RefSchemaItDb.masterDataSource();
    dbName = RefSchemaItDb.createThrowawayDb(master);

    registry.add("spring.datasource.url", () -> RefSchemaItDb.throwawayJdbcUrl(dbName));
    registry.add("spring.datasource.username", RefSchemaItEnv::user);
    registry.add("spring.datasource.password", RefSchemaItEnv::password);
    registry.add(
        "spring.datasource.driver-class-name",
        () -> "com.microsoft.sqlserver.jdbc.SQLServerDriver");
  }

  @AfterAll
  static void teardown() {
    try {
      if (master != null && dbName != null) {
        RefSchemaItDb.dropThrowawayDb(master, dbName);
      }
    } finally {
      if (master != null) {
        master.close();
      }
    }
  }

  /** Legt je Tabelle vier Zeilen fuer die Grenzfaelle des Gueltigkeitsfensters an. */
  @BeforeAll
  static void seedValidityWindowRows(@Autowired final JdbcTemplate jt) {
    for (final Dict d : Dict.values()) {
      insert(jt, d, d.validFromTodayId(), 0, "CAST(GETDATE() AS DATE)", "NULL");
      insert(jt, d, d.startsTomorrowId(), 0, "CAST(DATEADD(day, 1, GETDATE()) AS DATE)", "NULL");
      insert(
          jt,
          d,
          d.endsTodayId(),
          0,
          "CAST(DATEADD(day, -10, GETDATE()) AS DATE)",
          "CAST(GETDATE() AS DATE)");
      insert(
          jt,
          d,
          d.endedYesterdayId(),
          0,
          "CAST(DATEADD(day, -10, GETDATE()) AS DATE)",
          "CAST(DATEADD(day, -1, GETDATE()) AS DATE)");
    }
    // Verbund-Tag eines Mandanten (V19: TASK_TAG.TENANT_ID darf > 0 sein), heute gueltig.
    insert(jt, Dict.TASK_TAG, TENANT_TAG_ID, TENANT_ID, "CAST(GETDATE() AS DATE)", "NULL");
  }

  private static void insert(
      final JdbcTemplate jt,
      final Dict d,
      final long id,
      final long tenantId,
      final String gueltigVon,
      final String gueltigBis) {
    final String codeColumn = d.hasCode ? ", CODE" : "";
    final String codeValue = d.hasCode ? ", 'IT_" + id + "'" : "";
    jt.update(
        "INSERT INTO [dbo].["
            + d.table
            + "] (ID, ENTITY_STATUS, BEZEICHNUNG, ENTRY_TYPE, GUELTIG_VON, GUELTIG_BIS,"
            + " ANGELEGT_VON, ANGELEGT_AM, EXTERNALID, VERSION, TENANT_ID"
            + codeColumn
            + ") VALUES (?, 'ACTIVE', ?, 'SYSTEM_PUBLIC', "
            + gueltigVon
            + ", "
            + gueltigBis
            + ", 'info-summary-it', GETDATE(), NEWID(), 1, ?"
            + codeValue
            + ")",
        id,
        "IT " + id,
        tenantId);
  }

  @Autowired private TaskTagRepository taskTagRepository;
  @Autowired private TaskStatusRepository taskStatusRepository;
  @Autowired private TaskPriorityRepository taskPriorityRepository;
  @Autowired private TaskDirectionRepository taskDirectionRepository;
  @Autowired private NotificationTypeRepository notificationTypeRepository;
  @Autowired private NotificationSeverityRepository notificationSeverityRepository;
  @Autowired private TagSeverityRepository tagSeverityRepository;

  @BeforeEach
  void setGlobalTenantContext() {
    // Global-Scope fuer Dictionary-Reads (TENANT_ID=0)
    TenantContextHolder.setTenant(TenantInfo.global());
  }

  @AfterEach
  void clearTenantContext() {
    TenantContextHolder.clear();
  }

  private Supplier<List<? extends HasEntityId>> allOf(final Dict d) {
    return switch (d) {
      case TASK_TAG -> taskTagRepository::findAllInfoSummaries;
      case TASK_STATUS -> taskStatusRepository::findAllInfoSummaries;
      case TASK_PRIORITY -> taskPriorityRepository::findAllInfoSummaries;
      case TASK_DIRECTION -> taskDirectionRepository::findAllInfoSummaries;
      case NOTIFICATION_TYPE -> notificationTypeRepository::findAllInfoSummaries;
      case NOTIFICATION_SEVERITY -> notificationSeverityRepository::findAllInfoSummaries;
      case TAG_SEVERITY -> tagSeverityRepository::findAllInfoSummaries;
    };
  }

  private Function<Long, HasEntityId> oneOf(final Dict d) {
    return switch (d) {
      case TASK_TAG -> taskTagRepository::findInfoSummary;
      case TASK_STATUS -> taskStatusRepository::findInfoSummary;
      case TASK_PRIORITY -> taskPriorityRepository::findInfoSummary;
      case TASK_DIRECTION -> taskDirectionRepository::findInfoSummary;
      case NOTIFICATION_TYPE -> notificationTypeRepository::findInfoSummary;
      case NOTIFICATION_SEVERITY -> notificationSeverityRepository::findInfoSummary;
      case TAG_SEVERITY -> tagSeverityRepository::findInfoSummary;
    };
  }

  private List<Long> allIds(final Dict d) {
    return allOf(d).get().stream().map(HasEntityId::entityId).collect(Collectors.toList());
  }

  // ---- findAllInfoSummaries: Bindung + Gueltigkeitsfenster -------------------------------

  @ParameterizedTest(name = "{0}")
  @EnumSource(Dict.class)
  @DisplayName("findAllInfoSummaries_laeuft_und_beachtet_gueltigkeitsfenster_auf_datumsebene")
  void findAllInfoSummaries_beachtet_gueltigkeitsfenster(final Dict d) {
    final List<Long> ids = allIds(d);

    assertThat(ids)
        .as("%s: Beginn heute und Ende heute zaehlen als gueltig", d)
        .contains(d.validFromTodayId(), d.endsTodayId());
    assertThat(ids)
        .as("%s: Beginn morgen und Ende gestern zaehlen nicht", d)
        .doesNotContain(d.startsTomorrowId(), d.endedYesterdayId());
    if (d.seededId != null) {
      assertThat(ids).as("%s: Flyway-Seed bleibt sichtbar", d).contains(d.seededId);
    }
  }

  // ---- findInfoSummary: Bindung + Gueltigkeitsfenster ------------------------------------

  @ParameterizedTest(name = "{0}")
  @EnumSource(Dict.class)
  @DisplayName("findInfoSummary_laeuft_und_beachtet_gueltigkeitsfenster_auf_datumsebene")
  void findInfoSummary_beachtet_gueltigkeitsfenster(final Dict d) {
    final Function<Long, HasEntityId> one = oneOf(d);

    assertThat(one.apply(d.validFromTodayId()))
        .as("%s: Beginn heute zaehlt", d)
        .isNotNull()
        .extracting(HasEntityId::entityId)
        .isEqualTo(d.validFromTodayId());
    assertThat(one.apply(d.endsTodayId()))
        .as("%s: Ende heute zaehlt", d)
        .isNotNull()
        .extracting(HasEntityId::entityId)
        .isEqualTo(d.endsTodayId());
    assertThat(one.apply(d.startsTomorrowId())).as("%s: Beginn morgen zaehlt nicht", d).isNull();
    assertThat(one.apply(d.endedYesterdayId())).as("%s: Ende gestern zaehlt nicht", d).isNull();
    if (d.seededId != null) {
      assertThat(one.apply(d.seededId)).as("%s: Flyway-Seed bleibt sichtbar", d).isNotNull();
    }
  }

  // ---- Schalter ksf.dictionary.system-public-global aus (task-management) -----------------

  @Test
  @DisplayName("task_tag_info_summaries_im_mandantenkontext_nur_eigene_tags")
  void taskTagInfoSummaries_imMandantenkontext_nurEigeneTags() {
    TenantContextHolder.setTenant(new TenantInfo(UUID.randomUUID(), TENANT_ID));

    final List<Long> ids = allIds(Dict.TASK_TAG);

    assertThat(ids).as("eigener Verbund-Tag ist sichtbar").contains(TENANT_TAG_ID);
    assertThat(ids)
        .as("globale Tags (TENANT_ID=0) bleiben bei Schalter aus unsichtbar")
        .doesNotContain(Dict.TASK_TAG.validFromTodayId(), Dict.TASK_TAG.endsTodayId());
    assertThat(taskTagRepository.findInfoSummary(TENANT_TAG_ID))
        .as("findInfoSummary des eigenen Verbund-Tags")
        .isNotNull();
    assertThat(taskTagRepository.findInfoSummary(Dict.TASK_TAG.validFromTodayId()))
        .as("findInfoSummary eines globalen Tags im Mandantenkontext bei Schalter aus")
        .isNull();
  }

  // ---- IT-Konfigurations-Context -----------------------------------------------------------

  /** Minimaler Spring-Kontext: DataSource + Flyway (Schema) + KSF-Persistence. */
  @SpringBootConfiguration
  @AutoConfigurationPackage(
      basePackages = {
        "de.brasi.nova.taskmanagement.entity",
        "de.brasi.nova.taskmanagement.repository",
      })
  @EnableTransactionManagement
  @EnableNovaRepositories(
      basePackages = {
        "de.brasi.nova.taskmanagement.entity",
        "de.brasi.nova.taskmanagement.repository",
      })
  @ImportAutoConfiguration({
    DataSourceAutoConfiguration.class,
    DataSourceTransactionManagerAutoConfiguration.class,
    JdbcTemplateAutoConfiguration.class,
    FlywayAutoConfiguration.class,
    KsfPersistenceAutoConfiguration.class,
  })
  static class ItConfig {

    /** Pflichtbean fuer KSF-Audit-Felder. */
    @Bean
    AuditorProvider testAuditorProvider() {
      return () -> "info-summary-it";
    }
  }
}
