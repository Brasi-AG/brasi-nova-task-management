package de.brasi.nova.taskmanagement.personfirm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariDataSource;
import de.brasi.nova.taskmanagement.refentity.UserReadRepository;
import de.brasi.nova.taskmanagement.repository.TaskDivisionMemberQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskDivisionQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskPersonFirmRepository;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItDb;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItEnabled;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItEnv;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import io.keel.framework.integration.autoconfigure.KsfIntegrationAutoConfiguration;
import io.keel.framework.persistence.autoconfigure.KsfPersistenceAutoConfiguration;
import io.keel.framework.persistence.factory.EnableNovaRepositories;
import io.keel.framework.security.audit.DefaultAuditorProvider;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Echte KSF-Projektion und V22 gegen die isolierte SQL-Server-Testdatenbank. */
@SpringBootTest(
    classes = PersonFirmProjectionIT.ItConfig.class,
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
      "spring.main.banner-mode=off", "spring.cloud.config.enabled=false",
      "spring.cloud.bootstrap.enabled=false", "spring.cloud.config.import-check.enabled=false",
      "spring.cloud.discovery.enabled=false", "spring.flyway.enabled=true",
      "spring.flyway.baseline-on-migrate=true", "spring.flyway.baseline-version=0",
      "spring.flyway.locations=classpath:db/migration", "ksf.persistence.dialect=MSSQL",
      "ksf.persistence.ddl-auto=none", "ksf.sequence.default.tenant-id=1000000001"
    })
@RefSchemaItEnabled
@Execution(ExecutionMode.SAME_THREAD)
class PersonFirmProjectionIT {
  private static HikariDataSource master;
  private static String database;
  private static final UUID HOME = UUID.randomUUID();
  private static final UUID EXTRA = UUID.randomUUID();
  private static final LocalDateTime FETCHED = LocalDateTime.of(2027, 1, 1, 10, 0);

  @Autowired private PersonFirmWriter writer;
  @Autowired private TaskPersonFirmRepository pairs;
  @Autowired private UserReadRepository users;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private TaskDivisionQueryRepository divisions;
  @Autowired private TaskDivisionMemberQueryRepository members;

  @DynamicPropertySource
  static void database(final DynamicPropertyRegistry registry) {
    master = RefSchemaItDb.masterDataSource();
    database = RefSchemaItDb.createThrowawayDb(master);
    registry.add("spring.datasource.url", () -> RefSchemaItDb.throwawayJdbcUrl(database));
    registry.add("spring.datasource.username", RefSchemaItEnv::user);
    registry.add("spring.datasource.password", RefSchemaItEnv::password);
    registry.add(
        "spring.datasource.driver-class-name",
        () -> "com.microsoft.sqlserver.jdbc.SQLServerDriver");
  }

  @BeforeAll
  static void seedFirms(@Autowired final JdbcTemplate seed) {
    // Erst V21 erlaubt mehrere Firmen ohne Diamant-Mandantennummer.
    assertThat(
            seed.queryForObject(
                "SELECT has_filter FROM sys.indexes WHERE object_id = OBJECT_ID('dbo.PROD_FIRMA')"
                    + " AND name = 'UX_PF_DIAMANT_MANDANT'",
                Boolean.class))
        .isTrue();
    seed.update(
        "INSERT INTO PROD_FIRMA (ID, ENTITY_STATUS, EXTERNALID, TENANT_ID) VALUES (701, 'ACTIVE', ?, 701)",
        HOME.toString());
    seed.update(
        "INSERT INTO PROD_FIRMA (ID, ENTITY_STATUS, EXTERNALID, TENANT_ID) VALUES (702, 'ACTIVE', ?, 702)",
        EXTRA.toString());
  }

  @AfterAll
  static void closeDatabase() {
    try {
      if (master != null && database != null) RefSchemaItDb.dropThrowawayDb(master, database);
    } finally {
      if (master != null) master.close();
    }
  }

  @Test
  void unknown_person_repeat_revocation_and_reactivation_keep_one_row_and_its_identity() {
    final UUID person = UUID.randomUUID();
    assertThat(writer.apply(person, Set.of(EXTRA, UUID.randomUUID()), FETCHED))
        .isEqualTo(new PersonFirmWriter.Counts(1, 0, 1));
    final var first = rows(person).getFirst();
    assertThat(first.getCreatedBy()).isEqualTo("SYSTEM");
    writer.apply(person, Set.of(EXTRA), FETCHED.plusMinutes(10));
    assertThat(rows(person)).hasSize(1);
    assertThat(rows(person).getFirst().getId()).isEqualTo(first.getId());
    assertThat(writer.apply(person, Set.of(), FETCHED.plusMinutes(20)).revoked()).isEqualTo(1);
    assertThat(TenantContextHolder.runAsSystem(pairs::findActivePersonRefs)).doesNotContain(person);
    final var revoked = rows(person).getFirst();
    assertThat(writer.apply(person, Set.of(), FETCHED.plusMinutes(25)))
        .isEqualTo(new PersonFirmWriter.Counts(0, 0, 0));
    assertThat(rows(person)).hasSize(1);
    assertThat(rows(person).getFirst().getVersion()).isEqualTo(revoked.getVersion());
    assertThat(rows(person).getFirst().getFetchedAt()).isEqualTo(revoked.getFetchedAt());
    writer.apply(person, Set.of(EXTRA), FETCHED.plusMinutes(30));
    assertThat(rows(person)).hasSize(1);
    assertThat(rows(person).getFirst().getId()).isEqualTo(first.getId());
    assertThat(rows(person).getFirst().getFetchedAt()).isEqualTo(FETCHED.plusMinutes(30));
  }

  @Test
  void v22_has_required_indexes_fk_and_global_user_uuid_remains_unique() {
    assertThat(indexColumns("TASK_PARTICIPANT", "IX_TASK_PARTICIPANT_PERSON", false))
        .containsExactly("PARTICIPANT_REF", "PARTICIPANT_TENANT_ID");
    assertThat(indexColumns("TASK_PARTICIPANT", "IX_TASK_PARTICIPANT_PERSON", true))
        .containsExactly("TENANT_ID", "PARTICIPANT_KIND");
    assertThat(
            jdbc.queryForObject(
                "SELECT type FROM sys.indexes WHERE object_id = OBJECT_ID('dbo.TASK_PARTICIPANT')"
                    + " AND name = 'IX_TASK_PARTICIPANT_PERSON'",
                Integer.class))
        .isEqualTo(2);
    assertThat(
            jdbc.queryForList(
                "SELECT name FROM sys.indexes WHERE object_id = OBJECT_ID('dbo.TASK_PERSON_FIRMA')",
                String.class))
        .contains("UQ_TASK_PERSON_FIRMA_PERSON", "IX_TASK_PERSON_FIRMA_FIRMA");
    assertThat(indexColumns("IX_TASK_PERSON_FIRMA_FIRMA"))
        .containsExactly("TENANT_ID", "PERSON_REF");
    assertThat(indexColumns("UQ_TASK_PERSON_FIRMA_PERSON"))
        .containsExactly("PERSON_REF", "TENANT_ID");
    assertThat(
            jdbc.queryForObject(
                "SELECT is_unique FROM sys.indexes WHERE object_id ="
                    + " OBJECT_ID('dbo.TASK_PERSON_FIRMA') AND name = 'UQ_TASK_PERSON_FIRMA_PERSON'",
                Boolean.class))
        .isTrue();
    assertThat(
            jdbc.queryForList(
                "SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS"
                    + " WHERE TABLE_SCHEMA = 'dbo' AND TABLE_NAME = 'TASK_PERSON_FIRMA'",
                String.class))
        .containsExactlyInAnyOrder(
            "ID",
            "ENTITY_STATUS",
            "ANGELEGT_VON",
            "AKTUALISIERT_VON",
            "GELOESCHT_VON",
            "ANGELEGT_AM",
            "AKTUALISIERT_AM",
            "GELOESCHT_AM",
            "EXTERNALID",
            "VERSION",
            "TENANT_ID",
            "PERSON_REF",
            "ABGERUFEN_AM");
    assertThat(
            jdbc.queryForObject(
                "SELECT DATETIME_PRECISION FROM INFORMATION_SCHEMA.COLUMNS"
                    + " WHERE TABLE_NAME = 'TASK_PERSON_FIRMA' AND COLUMN_NAME = 'ABGERUFEN_AM'",
                Integer.class))
        .isEqualTo(7);
    final UUID person = UUID.randomUUID();
    seedUser(person, 801L);
    assertThatThrownBy(
            () ->
                jdbc.update(
                    "INSERT INTO PROD_BENUTZER"
                        + " (ID, ENTITY_STATUS, EXTERNALID, TENANT_ID, LOGIN_NAME) VALUES (802, 'ACTIVE', ?, 702, 'duplicate-it')",
                    person.toString()))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys.foreign_keys WHERE name = 'FK_TASK_PERSON_FIRMA_Firma'",
                Integer.class))
        .isEqualTo(1);
  }

  private List<String> indexColumns(final String index) {
    return indexColumns("TASK_PERSON_FIRMA", index, false);
  }

  private List<String> indexColumns(
      final String table, final String index, final boolean included) {
    return jdbc.queryForList(
        "SELECT c.name FROM sys.index_columns i JOIN sys.columns c"
            + " ON c.object_id = i.object_id AND c.column_id = i.column_id"
            + " JOIN sys.indexes x ON x.object_id = i.object_id AND x.index_id = i.index_id"
            + " WHERE x.object_id = OBJECT_ID(?) AND x.name = ? AND i.is_included_column = ?"
            + " ORDER BY i.key_ordinal, i.index_column_id",
        String.class,
        "dbo." + table,
        index,
        included);
  }

  private void seedUser(final UUID person, final long id) {
    jdbc.update(
        "INSERT INTO PROD_BENUTZER (ID, ENTITY_STATUS, EXTERNALID, TENANT_ID, LOGIN_NAME, VOLLER_NAME)"
            + " VALUES (?, 'ACTIVE', ?, 701, ?, 'IT Person')",
        id,
        person.toString(),
        "person-" + person);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void search_target_validation_and_division_counts_share_eligibility(final boolean enabled) {
    final UUID person = UUID.randomUUID();
    final long id = enabled ? 811L : 812L;
    seedUser(person, id);
    writer.apply(person, Set.of(EXTRA), FETCHED);
    final UUID division = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO TASK_ABTEILUNG (ID, TENANT_ID, ABTEILUNG_REF, NAME, ABGERUFEN_AM) VALUES (?, 702, ?, 'IT Abteilung', ?)",
        id,
        division.toString(),
        FETCHED);
    jdbc.update(
        "INSERT INTO TASK_ABTEILUNG_MITGLIED (ID, TENANT_ID, ABTEILUNG_ID, MITARBEITER_REF, KERNMITGLIED) VALUES (?, 702, ?, ?, 1)",
        id,
        id,
        person.toString());
    TenantContextHolder.runWithTenant(
        new TenantInfo(EXTRA, 702L),
        () -> {
          assertThat(users.findEligibleByUuids(List.of(person), enabled)).hasSize(enabled ? 1 : 0);
          assertThat(users.findEligibleFirstPage("%" + person + "%", 50, enabled))
              .hasSize(enabled ? 1 : 0);
          assertThat(users.findEligiblePage("%" + person + "%", new UUID(0, 0), 50, enabled))
              .hasSize(enabled ? 1 : 0);
          assertThat(
                  divisions
                      .findEligibleCandidatesByRefs(List.of(division), enabled)
                      .getFirst()
                      .memberCount())
              .isEqualTo(enabled ? 1 : 0);
          assertThat(members.findEligibleEmployeeRefsByDivisionIds(List.of(id), 2, enabled))
              .hasSize(enabled ? 1 : 0);
          return null;
        });
    writer.apply(person, Set.of(), FETCHED.plusMinutes(10));
    TenantContextHolder.runWithTenant(
        new TenantInfo(EXTRA, 702L),
        () -> {
          assertThat(users.findEligibleByUuids(List.of(person), enabled)).isEmpty();
          assertThat(users.findEligibleFirstPage("%" + person + "%", 50, enabled)).isEmpty();
          assertThat(
                  divisions
                      .findEligibleCandidatesByRefs(List.of(division), enabled)
                      .getFirst()
                      .memberCount())
              .isZero();
          assertThat(members.findEligibleEmployeeRefsByDivisionIds(List.of(id), 2, enabled))
              .isEmpty();
          return null;
        });
    TenantContextHolder.runWithTenant(
        new TenantInfo(HOME, 701L),
        () -> assertThat(users.findEligibleByUuids(List.of(person), enabled)).hasSize(1));
  }

  private List<de.brasi.nova.taskmanagement.entity.TaskPersonFirm> rows(final UUID person) {
    return TenantContextHolder.runAsSystem(() -> pairs.findForPersonForUpdate(person));
  }

  @SpringBootConfiguration
  @AutoConfigurationPackage(
      basePackages = {
        "de.brasi.nova.taskmanagement.entity",
        "de.brasi.nova.taskmanagement.repository",
        "de.brasi.nova.taskmanagement.refentity"
      })
  @EnableNovaRepositories(
      basePackages = {
        "de.brasi.nova.taskmanagement.entity",
        "de.brasi.nova.taskmanagement.repository",
        "de.brasi.nova.taskmanagement.refentity"
      })
  @ImportAutoConfiguration({
    DataSourceAutoConfiguration.class,
    DataSourceTransactionManagerAutoConfiguration.class,
    JdbcTemplateAutoConfiguration.class,
    FlywayAutoConfiguration.class,
    KsfPersistenceAutoConfiguration.class,
    KsfIntegrationAutoConfiguration.class,
    AopAutoConfiguration.class
  })
  @Import({PersonFirmWriter.class, DefaultAuditorProvider.class})
  static class ItConfig {}
}
