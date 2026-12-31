package de.brasi.nova.taskmanagement.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.zaxxer.hikari.HikariDataSource;
import de.brasi.nova.taskmanagement.entity.TaskMasterDataSyncState;
import de.brasi.nova.taskmanagement.inbox.InboxSignalService;
import de.brasi.nova.taskmanagement.masterdata.MasterDataRequest.Kind;
import de.brasi.nova.taskmanagement.masterdata.MasterDataSnapshot.EmployeeSnapshot;
import de.brasi.nova.taskmanagement.masterdata.MasterDataSnapshot.FirmSnapshot;
import de.brasi.nova.taskmanagement.masterdata.MasterDataSnapshot.State;
import de.brasi.nova.taskmanagement.masterdata.MasterDataWriter.Outcome;
import de.brasi.nova.taskmanagement.notification.NotificationService;
import de.brasi.nova.taskmanagement.participant.InboxGenerationService;
import de.brasi.nova.taskmanagement.participant.PersonalScope;
import de.brasi.nova.taskmanagement.refentity.Firm;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import de.brasi.nova.taskmanagement.refentity.User;
import de.brasi.nova.taskmanagement.refentity.UserReadRepository;
import de.brasi.nova.taskmanagement.repository.TaskMasterDataSyncStateRepository;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItDb;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItEnabled;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItEnv;
import io.keel.framework.api.cache.IdMappingService;
import io.keel.framework.api.model.EntityState;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import io.keel.framework.integration.autoconfigure.KsfIntegrationAutoConfiguration;
import io.keel.framework.persistence.autoconfigure.KsfPersistenceAutoConfiguration;
import io.keel.framework.persistence.factory.EnableNovaRepositories;
import io.keel.framework.security.audit.DefaultAuditorProvider;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.aop.support.AopUtils;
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
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

/** Vollstaendiger KSF-Proxy gegen eine Wegwerf-DB, einschliesslich Validierung und Audit. */
@SpringBootTest(
    classes = MasterDataWriterIT.ItConfig.class,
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
class MasterDataWriterIT {

  private static final LocalDateTime T1 = LocalDateTime.of(2026, 12, 31, 10, 0);
  private static final UUID STOCK_FIRM = UUID.randomUUID();
  private static final UUID STOCK_USER = UUID.randomUUID();
  private static final long STOCK_USER_ID = 1_500_000_123L;
  private static HikariDataSource master;
  private static String dbName;

  @Autowired private MasterDataWriter writer;
  @Autowired private FirmReadRepository firms;
  @Autowired private UserReadRepository users;
  @Autowired private TaskMasterDataSyncStateRepository states;
  @Autowired private PlatformTransactionManager manager;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private IdMappingService mapping;

  @DynamicPropertySource
  static void database(final DynamicPropertyRegistry registry) {
    master = RefSchemaItDb.masterDataSource();
    dbName = RefSchemaItDb.createThrowawayDb(master);
    // Der Bestand muss vor dem SequenceInitializer existieren.
    try (var source = RefSchemaItDb.throwawayDataSource(dbName, 1)) {
      final JdbcTemplate seed = new JdbcTemplate(source);
      assertThat(
              seed.queryForObject(
                  "SELECT has_filter FROM sys.indexes WHERE object_id ="
                      + " OBJECT_ID('dbo.PROD_FIRMA') AND name = 'UX_PF_DIAMANT_MANDANT'",
                  Boolean.class))
          .isFalse();
      seed.update(
          "INSERT INTO PROD_FIRMA (ID, ENTITY_STATUS, EXTERNALID, TENANT_ID)"
              + " VALUES (701, 'ACTIVE', ?, 701)",
          STOCK_FIRM.toString());
      seed.update(
          "INSERT INTO PROD_BENUTZER"
              + " (ID, ENTITY_STATUS, EXTERNALID, TENANT_ID, VOLLER_NAME, LOGIN_NAME)"
              + " VALUES (?, 'ACTIVE', ?, 701, 'IT Bestand', 'it-bestand')",
          STOCK_USER_ID,
          STOCK_USER.toString());
    }
    registry.add("spring.datasource.url", () -> RefSchemaItDb.throwawayJdbcUrl(dbName));
    registry.add("spring.datasource.username", RefSchemaItEnv::user);
    registry.add("spring.datasource.password", RefSchemaItEnv::password);
    registry.add(
        "spring.datasource.driver-class-name",
        () -> "com.microsoft.sqlserver.jdbc.SQLServerDriver");
  }

  @AfterAll
  static void closeDatabase() {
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

  @Test
  void firm_root_sequence_and_system_audit_through_full_proxy() {
    assertThat(AopUtils.isAopProxy(firms)).isTrue();
    assertThat(firms)
        .isNotInstanceOf(io.keel.framework.api.repository.NovaValidityRepository.class);
    final UUID ref = UUID.randomUUID();
    assertThat(
            TenantContextHolder.runAsSystem(
                () -> mapping.resolveUuidToIdOptional(ref.toString(), Firm.class, null)))
        .isEmpty();
    assertThat(writer.applyFirm(request(Kind.FIRM, ref, ref, 0), firm(ref, "ACTIVE")))
        .isEqualTo(Outcome.APPLIED);
    final Firm saved = firm(ref);
    assertThat(saved.getId()).isNotEqualTo(17L);
    assertThat(saved.getTenantId()).isEqualTo(saved.getId());
    assertThat(saved.getUuid()).isEqualTo(ref);
    assertThat(saved.getCreatedBy()).isEqualTo("SYSTEM");
    assertThat(saved.getValidFrom()).isEqualTo(T1.toLocalDate());
    assertThat(saved.getValidTo()).isNull();
    assertThat(
            TenantContextHolder.runAsSystem(
                () -> mapping.resolveUuidToIdOptional(ref.toString(), Firm.class, null)))
        .contains(saved.getId());
    writer.applyFirm(
        request(Kind.FIRM, ref, ref, 1),
        new FirmSnapshot(ref, "Geaenderte IT Firma", null, null, new State("ACTIVE")));
    assertThat(firm(ref).getName()).isEqualTo("Geaenderte IT Firma");
    assertThat(firm(ref).getId()).isEqualTo(saved.getId());
  }

  @Test
  void user_sequence_starts_above_stock_and_stock_ids_are_unchanged() {
    final UUID ref = UUID.randomUUID();
    writer.applyEmployee(
        request(Kind.EMPLOYEE, STOCK_FIRM, ref, 0), employee(ref, "ACTIVE", "new-" + ref));
    assertThat(user(ref).getId()).isGreaterThan(STOCK_USER_ID);
    assertThat(user(ref).getCreatedBy()).isEqualTo("SYSTEM");
    writer.applyEmployee(
        request(Kind.EMPLOYEE, STOCK_FIRM, STOCK_USER, 0),
        employee(STOCK_USER, "ACTIVE", "it-bestand"));
    assertThat(user(STOCK_USER).getId()).isEqualTo(STOCK_USER_ID);
    writer.applyFirm(request(Kind.FIRM, STOCK_FIRM, STOCK_FIRM, 0), firm(STOCK_FIRM, "ACTIVE"));
    assertThat(firm(STOCK_FIRM).getId()).isEqualTo(701L);
  }

  @Test
  void all_status_pairs_reactivate_and_clear_validity_end() {
    for (final EntityState from : EntityState.values()) {
      for (final EntityState to : EntityState.values()) {
        final UUID company = UUID.randomUUID();
        final UUID person = UUID.randomUUID();
        writer.applyFirm(request(Kind.FIRM, company, company, 0), firm(company, "ACTIVE"));
        writer.applyEmployee(
            request(Kind.EMPLOYEE, company, person, 0),
            employee(person, "ACTIVE", person.toString()));
        writer.applyFirm(request(Kind.FIRM, company, company, 1), firm(company, from.name()));
        writer.applyEmployee(
            request(Kind.EMPLOYEE, company, person, 1),
            employee(person, from.name(), person.toString()));
        jdbc.update(
            "UPDATE PROD_FIRMA SET GUELTIG_BIS = '20261230' WHERE EXTERNALID = ?",
            company.toString());
        writer.applyFirm(request(Kind.FIRM, company, company, 2), firm(company, to.name()));
        writer.applyEmployee(
            request(Kind.EMPLOYEE, company, person, 2),
            employee(person, to.name(), person.toString()));
        assertThat(firm(company).getEntityState()).as("Firma %s -> %s", from, to).isEqualTo(to);
        assertThat(firm(company).getValidTo()).isNull();
        assertThat(user(person).getEntityState()).as("Person %s -> %s", from, to).isEqualTo(to);
      }
    }
  }

  @Test
  void unknown_inactive_rows_are_not_created_but_have_a_state() {
    final UUID company = UUID.randomUUID();
    assertThat(writer.applyFirm(request(Kind.FIRM, company, company, 0), firm(company, "DEACTIVE")))
        .isEqualTo(Outcome.SKIPPED);
    assertThat(count("PROD_FIRMA", company)).isZero();
    final UUID person = UUID.randomUUID();
    assertThat(
            writer.applyEmployee(
                request(Kind.EMPLOYEE, company, person, 0),
                employee(person, "LOGICALDELETED", person.toString())))
        .isEqualTo(Outcome.SKIPPED);
    assertThat(count("PROD_BENUTZER", person)).isZero();
  }

  @Test
  void reversed_fetches_and_equal_fetch_starts_change_nothing() {
    final UUID ref = UUID.randomUUID();
    writer.applyFirm(request(Kind.FIRM, ref, ref, 2), firm(ref, "ACTIVE"));
    final int version = firm(ref).getVersion();
    for (final int earlier : new int[] {0, 2}) {
      assertThat(writer.applyFirm(request(Kind.FIRM, ref, ref, earlier), firm(ref, "DEACTIVE")))
          .isEqualTo(Outcome.STALE);
      assertThat(writer.recordFailure(request(Kind.FIRM, ref, ref, earlier), "HTTP_404"))
          .isEqualTo(Outcome.STALE);
    }
    assertThat(firm(ref).getVersion()).isEqualTo(version);
    assertThat(firm(ref).getEntityState()).isEqualTo(EntityState.ACTIVE);
  }

  @ParameterizedTest
  @EnumSource(Kind.class)
  void simultaneous_initial_creation_has_one_identity(final Kind kind) throws Exception {
    final UUID ref = UUID.randomUUID();
    final CountDownLatch start = new CountDownLatch(1);
    try (var executor = Executors.newFixedThreadPool(2)) {
      final List<Future<Outcome>> results = new ArrayList<>();
      for (int i = 0; i < 2; i++) {
        results.add(
            executor.submit(
                () -> {
                  assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                  return kind == Kind.FIRM
                      ? writer.applyFirm(request(Kind.FIRM, ref, ref, 0), firm(ref, "ACTIVE"))
                      : writer.applyEmployee(
                          request(Kind.EMPLOYEE, STOCK_FIRM, ref, 0),
                          employee(ref, "ACTIVE", ref.toString()));
                }));
      }
      start.countDown();
      assertThat(
              List.of(
                  results.get(0).get(15, TimeUnit.SECONDS),
                  results.get(1).get(15, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(Outcome.APPLIED, Outcome.STALE);
    }
    assertThat(count(kind == Kind.FIRM ? "PROD_FIRMA" : "PROD_BENUTZER", ref)).isEqualTo(1);
  }

  @Test
  void duplicate_login_and_tenant_change_preserve_stock() {
    final UUID ref = UUID.randomUUID();
    assertThat(
            writer.applyEmployee(
                request(Kind.EMPLOYEE, STOCK_FIRM, ref, 0), employee(ref, "ACTIVE", "it-bestand")))
        .isEqualTo(Outcome.CONFLICT);
    assertThat(count("PROD_BENUTZER", ref)).isZero();
    final UUID foreign = UUID.randomUUID();
    writer.applyFirm(request(Kind.FIRM, foreign, foreign, 0), firm(foreign, "ACTIVE"));
    final User before = user(STOCK_USER);
    assertThat(
            writer.applyEmployee(
                request(Kind.EMPLOYEE, foreign, STOCK_USER, 5),
                employee(STOCK_USER, "ACTIVE", "changed")))
        .isEqualTo(Outcome.CONFLICT);
    assertThat(user(STOCK_USER).getTenantId()).isEqualTo(before.getTenantId());
    assertThat(user(STOCK_USER).getLoginName()).isEqualTo(before.getLoginName());
  }

  @Test
  void receipt_failure_rolls_back_firm_insert() {
    final UUID ref = UUID.randomUUID();
    final TaskMasterDataSyncStateRepository failing = mock(TaskMasterDataSyncStateRepository.class);
    when(failing.findForUpdate(anyString(), any(), anyLong()))
        .thenAnswer(
            invocation ->
                states.findForUpdate(
                    invocation.getArgument(0),
                    invocation.getArgument(1),
                    invocation.getArgument(2)));
    when(failing.save(any(TaskMasterDataSyncState.class)))
        .thenThrow(new IllegalStateException("synthetischer Schreibfehler"));
    final MasterDataWriter failingWriter =
        new MasterDataWriter(firms, users, failing, manager, 1000000001L);
    assertThatThrownBy(
            () -> failingWriter.applyFirm(request(Kind.FIRM, ref, ref, 0), firm(ref, "ACTIVE")))
        .isInstanceOf(IllegalStateException.class);
    assertThat(count("PROD_FIRMA", ref)).isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM TASK_STAMMDATEN_ABRUF WHERE QUELL_REF = ?",
                Integer.class,
                ref.toString()))
        .isZero();
  }

  @Test
  void migration_allows_null_numbers_but_still_rejects_duplicate_numbers() {
    final UUID a = UUID.randomUUID();
    final UUID b = UUID.randomUUID();
    writer.applyFirm(request(Kind.FIRM, a, a, 0), firm(a, "ACTIVE"));
    writer.applyFirm(request(Kind.FIRM, b, b, 0), firm(b, "ACTIVE"));
    jdbc.update(
        "UPDATE PROD_FIRMA SET DIAMAND_MANDANT_NR = 987654 WHERE EXTERNALID = ?", a.toString());
    writer.applyFirm(request(Kind.FIRM, a, a, 1), firm(a, "ACTIVE"));
    assertThat(
            jdbc.queryForObject(
                "SELECT DIAMAND_MANDANT_NR FROM PROD_FIRMA WHERE EXTERNALID = ?",
                Integer.class,
                a.toString()))
        .isEqualTo(987654);
    assertThatThrownBy(
            () ->
                jdbc.update(
                    "UPDATE PROD_FIRMA SET DIAMAND_MANDANT_NR = 987654 WHERE EXTERNALID = ?",
                    b.toString()))
        .isInstanceOf(DataAccessException.class);
    assertThat(
            jdbc.queryForObject(
                "SELECT has_filter FROM sys.indexes WHERE object_id ="
                    + " OBJECT_ID('dbo.PROD_FIRMA') AND name = 'UX_PF_DIAMANT_MANDANT'",
                Boolean.class))
        .isTrue();
  }

  @Test
  void failure_is_saved_without_local_firm_in_technical_tenant() {
    final UUID ref = UUID.randomUUID();
    writer.recordFailure(request(Kind.FIRM, ref, ref, 0), "HTTP_403");
    final TaskMasterDataSyncState state =
        TenantContextHolder.runAsSystem(
            () -> states.findForUpdate("FIRM", ref, 1000000001L).orElseThrow());
    assertThat(state.getTenantId()).isEqualTo(1000000001L);
    assertThat(state.getErrorReason()).isEqualTo("HTTP_403");
    assertThat(count("PROD_FIRMA", ref)).isZero();
  }

  @Test
  void inactive_person_keeps_name_on_existing_participation_but_is_not_selectable() {
    final UUID company = UUID.randomUUID();
    final UUID person = UUID.randomUUID();
    writer.applyFirm(request(Kind.FIRM, company, company, 0), firm(company, "ACTIVE"));
    writer.applyEmployee(
        request(Kind.EMPLOYEE, company, person, 0), employee(person, "ACTIVE", person.toString()));
    final long tenant = firm(company).getId();
    final long taskId = 9_000_000_001L;
    jdbc.update(
        "INSERT INTO TASK (ID, TENANT_ID, TITLE, TASK_STATUS_ID, PRIORITY_ID, DIRECTION_ID,"
            + " ORIGIN_TENANT_ID, LAST_ACTIVITY_AT) VALUES (?, ?, 'IT Aufgabe',"
            + " (SELECT TOP 1 ID FROM DIC_TASK_STATUS ORDER BY ID),"
            + " (SELECT TOP 1 ID FROM DIC_TASK_PRIORITY ORDER BY ID),"
            + " (SELECT TOP 1 ID FROM DIC_TASK_DIRECTION ORDER BY ID), ?, ?)",
        taskId,
        tenant,
        tenant,
        T1);
    jdbc.update(
        "INSERT INTO TASK_PARTICIPANT (ID, TENANT_ID, TASK_ID, PARTICIPANT_REF,"
            + " PARTICIPANT_KIND, PARTICIPANT_TENANT_ID, CREATOR_FLAG, ASSIGNEE_FLAG, PARTICIPANT_FLAG)"
            + " VALUES (?, ?, ?, ?, 'PERSON', ?, 1, 1, 1)",
        taskId,
        tenant,
        taskId,
        person.toString(),
        tenant);
    writer.applyEmployee(
        request(Kind.EMPLOYEE, company, person, 1),
        employee(person, "DEACTIVE", person.toString()));
    TenantContextHolder.runWithTenant(
        new TenantInfo(company, tenant),
        () -> {
          assertThat(users.findActiveParticipantsForTasks(List.of(taskId)))
              .extracting(User::getFullName)
              .containsExactly("Anna Test");
          assertThat(users.findFirstPage(null, 50)).isEmpty();
          assertThat(users.findActiveByUuids(List.of(person))).isEmpty();
          return null;
        });
    assertThat(
            jdbc.queryForObject(
                "SELECT ASSIGNEE_FLAG FROM TASK_PARTICIPANT WHERE ID = ?", Boolean.class, taskId))
        .isTrue();
    assertThat(jdbc.queryForObject("SELECT VERSION FROM TASK WHERE ID = ?", Integer.class, taskId))
        .isEqualTo(1);
  }

  @Test
  void personal_scope_resolves_real_inactive_foreign_firm() {
    final UUID company = UUID.randomUUID();
    writer.applyFirm(request(Kind.FIRM, company, company, 0), firm(company, "ACTIVE"));
    writer.applyFirm(request(Kind.FIRM, company, company, 1), firm(company, "DEACTIVE"));
    final long tenant = firm(company).getId();
    final PersonalScope scope =
        new PersonalScope(
            firms,
            mock(InboxGenerationService.class),
            mock(InboxSignalService.class),
            mock(NotificationService.class));
    final TenantInfo seen =
        TenantContextHolder.runWithTenant(
            TenantInfo.global(),
            () -> scope.inTenantOf(tenant, () -> TenantContextHolder.getTenant().orElseThrow()));
    assertThat(seen).isEqualTo(new TenantInfo(company, tenant));
  }

  private Firm firm(final UUID ref) {
    return TenantContextHolder.runAsSystem(() -> firms.findByUuid(ref.toString()).orElseThrow());
  }

  private User user(final UUID ref) {
    return TenantContextHolder.runAsSystem(() -> users.findByUuid(ref.toString()).orElseThrow());
  }

  private int count(final String table, final UUID ref) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM " + table + " WHERE EXTERNALID = ?", Integer.class, ref.toString());
  }

  private static MasterDataRequest request(
      final Kind kind, final UUID tenant, final UUID ref, final int minute) {
    return new MasterDataRequest(kind, tenant, ref, T1.plusMinutes(minute));
  }

  private static FirmSnapshot firm(final UUID ref, final String state) {
    return new FirmSnapshot(ref, "IT Firma", "IT", "IT", new State(state));
  }

  private static EmployeeSnapshot employee(final UUID ref, final String state, final String login) {
    return new EmployeeSnapshot(ref, "Test", "Anna", login, new State(state));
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
  @EnableTransactionManagement
  @ImportAutoConfiguration({
    DataSourceAutoConfiguration.class,
    DataSourceTransactionManagerAutoConfiguration.class,
    JdbcTemplateAutoConfiguration.class,
    FlywayAutoConfiguration.class,
    KsfPersistenceAutoConfiguration.class,
    KsfIntegrationAutoConfiguration.class,
    AopAutoConfiguration.class
  })
  @Import({MasterDataWriter.class, DefaultAuditorProvider.class})
  static class ItConfig {}
}
