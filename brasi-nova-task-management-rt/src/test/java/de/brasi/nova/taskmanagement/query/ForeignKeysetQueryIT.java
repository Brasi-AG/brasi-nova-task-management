package de.brasi.nova.taskmanagement.query;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import de.brasi.nova.taskmanagement.entity.Task;
import de.brasi.nova.taskmanagement.repository.TaskKeysetQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskParticipantQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskTagAssignmentQueryRepository;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItDb;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItEnabled;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItEnv;
import io.keel.framework.api.security.AuditorProvider;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import io.keel.framework.persistence.autoconfigure.KsfPersistenceAutoConfiguration;
import io.keel.framework.persistence.factory.EnableNovaRepositories;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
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
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.EnableTransactionManagement;

/**
 * Repository-IT fuer den fremden Zweig der Inbox- und Archiv-Abfragen (Intake #153, Thema 5 Teil 2)
 * gegen eine echte MSSQL-Wegwerf-DB (Flyway).
 *
 * <p>Aufbau: Eigentuemer-Mandant D besitzt die Aufgaben, der Nutzer gehoert zur Firma X. Die fremde
 * PERSON-Zeile liegt in D ({@code TENANT_ID = D}, {@code PARTICIPANT_TENANT_ID = X}), die
 * persoenliche State-Zeile in X ({@code TENANT_ID = USER_TENANT_ID = X}). Alle Aufrufe laufen im
 * Kontext X. Jedes Szenario hat einen eigenen Nutzer, damit sich die Faelle nicht beeinflussen.
 *
 * <p>Uebersprungen, wenn kein MSSQL-Zugang konfiguriert ist ({@link RefSchemaItEnabled}).
 */
@SpringBootTest(
    classes = ForeignKeysetQueryIT.ItConfig.class,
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
      "ksf.module-registration.enabled=false",
    })
@RefSchemaItEnabled
@Execution(ExecutionMode.SAME_THREAD)
class ForeignKeysetQueryIT {

  /** Eigentuemer-Mandant der fremden Aufgaben. */
  private static final long TENANT_D = 801L;

  /** Firma des Nutzers (Kontext-Mandant). */
  private static final long TENANT_X = 802L;

  private static final long OPEN = 101L;
  private static final long DONE = 102L;
  private static final long CANCELLED = 103L;

  /** Sentinel fuer eine leere Mandantenliste (wie {@code ForeignInboxScope.NONE}). */
  private static final List<Long> NONE = List.of(-1L);

  private static final List<Long> ONLY_D = List.of(TENANT_D);

  private static final UUID MAX_UUID = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff");

  /** Feste Basiszeit fuer {@code LAST_ACTIVITY_AT}; deutlich vor {@code asOf}. */
  private static final LocalDateTime BASE = LocalDateTime.of(2026, 1, 1, 12, 0);

  private static final UUID USER_ACTIVE = UUID.fromString("f0000000-0000-0000-0000-00000000000a");
  private static final UUID USER_ENDED = UUID.fromString("f0000000-0000-0000-0000-00000000000b");
  private static final UUID USER_DONE = UUID.fromString("f0000000-0000-0000-0000-00000000000c");
  private static final UUID USER_KEYSET = UUID.fromString("f0000000-0000-0000-0000-00000000000d");
  private static final UUID USER_NO_STATE = UUID.fromString("f0000000-0000-0000-0000-00000000000e");
  private static final UUID USER_SEARCH = UUID.fromString("f0000000-0000-0000-0000-00000000000f");

  private static final long TASK_ACTIVE = 80001L;
  private static final long TASK_ENDED = 80002L;
  private static final long TASK_DONE = 80003L;
  private static final long TASK_NO_STATE_OPEN = 80004L;
  private static final long TASK_NO_STATE_DONE = 80005L;
  private static final long TASK_SEARCH = 80006L;

  /** Keyset-Szenario: eigene (X) und fremde (D) Aufgaben, absteigend nach Aktivitaet. */
  private static final long OWN_1 = 80011L;

  private static final long FOREIGN_1 = 80012L;
  private static final long OWN_2 = 80013L;
  private static final long FOREIGN_2 = 80014L;
  private static final long OWN_3 = 80015L;
  private static final long FOREIGN_3 = 80016L;

  private static final String SEARCH_TITLE = "Fremdsuche-Zielaufgabe";

  /** Tag-Suche (Thema 6): erledigte D-Aufgabe mit Verbund-Tags verschiedener Eigentuemer. */
  private static final UUID USER_TAG = UUID.fromString("f0000000-0000-0000-0000-000000000010");

  private static final long TASK_TAG = 80007L;

  /** Eigentuemer eines Verbund-Tags, den D waehlen darf, X nicht. */
  private static final long OWNER_D_GROUP = 811L;

  /** Eigentuemer eines Verbund-Tags, den X waehlen darf, D nicht. */
  private static final long OWNER_X_GROUP = 812L;

  /** Eigentuemer eines Verbund-Tags, den weder D noch X waehlen darf. */
  private static final long OWNER_FOREIGN_GROUP = 813L;

  /** Sichtbare Eigentuemer fuer X (wie {@code visibleOwnerIds(..., X)}): global und X-Verbund. */
  private static final List<Long> VIEWER_OWNERS = List.of(0L, OWNER_X_GROUP);

  /** Paare "D:Eigentuemer" (wie {@code visibleOwnerIds(..., D)}): nur der D-Verbund. */
  private static final List<String> D_PAIRS = List.of(TENANT_D + ":" + OWNER_D_GROUP);

  /** Sentinel fuer eine leere Paarliste. */
  private static final List<String> NO_PAIRS = List.of("-1:-1");

  private static HikariDataSource master;
  private static String dbName;
  private static long nextRowId = 81000L;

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

  @BeforeAll
  static void seed(@Autowired final JdbcTemplate jt) {
    firm(jt, TENANT_D);
    firm(jt, TENANT_X);

    // (a) laufende Beziehung: offene D-Aufgabe, fremde Teilnehmerzeile, State in X
    foreignTask(jt, TASK_ACTIVE, "Fremd aktiv", OPEN, BASE, USER_ACTIVE, true);

    // (b) beendete Beziehung: offene D-Aufgabe, nur ueber endedOwnerIds sichtbar
    foreignTask(jt, TASK_ENDED, "Fremd beendet", OPEN, BASE, USER_ENDED, true);

    // (c) erledigte D-Aufgabe bei laufender Beziehung
    foreignTask(jt, TASK_DONE, "Fremd erledigt", DONE, BASE, USER_DONE, true);

    // (e) ohne State in X; State faelschlich in D (TENANT_ID = D) darf nicht zaehlen
    foreignTask(jt, TASK_NO_STATE_OPEN, "Fremd ohne State", OPEN, BASE, USER_NO_STATE, false);
    foreignTask(jt, TASK_NO_STATE_DONE, "Fremd ohne State 2", DONE, BASE, USER_NO_STATE, false);
    state(jt, TENANT_D, TASK_NO_STATE_OPEN, USER_NO_STATE);

    // (f) Archivsuche: erledigte D-Aufgabe mit eindeutigem Titel
    foreignTask(jt, TASK_SEARCH, SEARCH_TITLE, DONE, BASE, USER_SEARCH, true);

    // (h) Archivsuche ueber Tags (Thema 6): Verbund-Tags an einer D-Aufgabe
    foreignTask(jt, TASK_TAG, "Tag-Zielaufgabe", DONE, BASE, USER_TAG, true);
    tagOnTask(jt, 80031L, "tagdverbund", OWNER_D_GROUP, TASK_TAG, TENANT_D);
    tagOnTask(jt, 80032L, "tagdaltbestand", OWNER_D_GROUP, TASK_TAG, null);
    tagOnTask(jt, 80033L, "tagxverbund", OWNER_X_GROUP, TASK_TAG, TENANT_X);
    tagOnTask(jt, 80034L, "tagfremdvonx", OWNER_D_GROUP, TASK_TAG, TENANT_X);
    tagOnTask(jt, 80035L, "tagfremdvond", OWNER_FOREIGN_GROUP, TASK_TAG, TENANT_D);

    // (d)/(g) Keyset: eigene und fremde Aufgaben mit verschraenktem LAST_ACTIVITY_AT
    ownTask(jt, OWN_1, "Eigen 1", BASE.plusMinutes(6), USER_KEYSET);
    foreignTask(jt, FOREIGN_1, "Fremd 1", OPEN, BASE.plusMinutes(5), USER_KEYSET, true);
    ownTask(jt, OWN_2, "Eigen 2", BASE.plusMinutes(4), USER_KEYSET);
    foreignTask(jt, FOREIGN_2, "Fremd 2", OPEN, BASE.plusMinutes(3), USER_KEYSET, true);
    ownTask(jt, OWN_3, "Eigen 3", BASE.plusMinutes(2), USER_KEYSET);
    foreignTask(jt, FOREIGN_3, "Fremd 3", OPEN, BASE.plusMinutes(1), USER_KEYSET, true);
  }

  @Autowired private TaskKeysetQueryRepository repo;

  @Autowired private TaskParticipantQueryRepository participantRepo;

  @Autowired private TaskTagAssignmentQueryRepository tagAssignmentRepo;

  @BeforeEach
  void setTenantX() {
    TenantContextHolder.setTenant(new TenantInfo(UUID.randomUUID(), TENANT_X));
  }

  @AfterEach
  void clearTenantContext() {
    TenantContextHolder.clear();
  }

  // ---- (a) laufende Beziehung -> aktive Seite ------------------------------------------------

  @Test
  @DisplayName("aktive_seite_enthaelt_fremde_aufgabe_nur_mit_laufendem_eigentuemer")
  void aktive_seite_enthaelt_fremde_aufgabe_nur_mit_laufendem_eigentuemer() {
    assertThat(ids(active(USER_ACTIVE, ONLY_D))).containsExactly(TASK_ACTIVE);
    assertThat(active(USER_ACTIVE, NONE)).isEmpty();
  }

  // ---- (b) beendete Beziehung -> nur left/all ------------------------------------------------

  @Test
  @DisplayName("beendete_beziehung_erscheint_nur_in_left_und_all")
  void beendete_beziehung_erscheint_nur_in_left_und_all() {
    final LocalDateTime asOf = asOf();
    assertThat(active(USER_ENDED, NONE)).isEmpty();
    assertThat(
            repo.findArchiveDonePage(USER_ENDED, NONE, DONE, CANCELLED, asOf, asOf, MAX_UUID, 10))
        .isEmpty();
    assertThat(ids(repo.findArchiveLeftPage(USER_ENDED, NONE, ONLY_D, asOf, asOf, MAX_UUID, 10)))
        .containsExactly(TASK_ENDED);
    assertThat(
            ids(
                repo.findArchiveAllPage(
                    USER_ENDED, NONE, ONLY_D, DONE, CANCELLED, asOf, asOf, MAX_UUID, 10)))
        .containsExactly(TASK_ENDED);

    assertThat(repo.countArchiveLeft(USER_ENDED, NONE, ONLY_D, asOf))
        .isEqualTo(repo.countArchiveLeft(USER_ENDED, NONE, NONE, asOf) + 1);
    assertThat(repo.countArchiveAll(USER_ENDED, NONE, ONLY_D, DONE, CANCELLED, asOf))
        .isEqualTo(repo.countArchiveAll(USER_ENDED, NONE, NONE, DONE, CANCELLED, asOf) + 1);
    assertThat(repo.countArchiveDone(USER_ENDED, NONE, DONE, CANCELLED, asOf)).isZero();
  }

  // ---- (c) erledigte Aufgabe bei laufender Beziehung -> done ---------------------------------

  @Test
  @DisplayName("erledigte_fremde_aufgabe_erscheint_in_done")
  void erledigte_fremde_aufgabe_erscheint_in_done() {
    final LocalDateTime asOf = asOf();
    assertThat(
            ids(
                repo.findArchiveDonePage(
                    USER_DONE, ONLY_D, DONE, CANCELLED, asOf, asOf, MAX_UUID, 10)))
        .containsExactly(TASK_DONE);
    assertThat(repo.countArchiveDone(USER_DONE, ONLY_D, DONE, CANCELLED, asOf)).isEqualTo(1L);
    assertThat(repo.findArchiveDonePage(USER_DONE, NONE, DONE, CANCELLED, asOf, asOf, MAX_UUID, 10))
        .isEmpty();
    assertThat(active(USER_DONE, ONLY_D)).isEmpty();
  }

  // ---- (d) Keyset ueber beide Zweige ---------------------------------------------------------

  @Test
  @DisplayName("keyset_ueber_eigenen_und_fremden_zweig_ohne_dublette_und_luecke")
  void keyset_ueber_eigenen_und_fremden_zweig_ohne_dublette_und_luecke() {
    final LocalDateTime asOf = asOf();
    final List<Long> collected = new ArrayList<>();
    LocalDateTime lastActivity = asOf;
    UUID lastExternal = MAX_UUID;
    for (int round = 0; round < 10; round++) {
      final List<Task> page =
          repo.findActivePage(USER_KEYSET, ONLY_D, OPEN, asOf, lastActivity, lastExternal, 2);
      assertThat(page).hasSizeLessThanOrEqualTo(2);
      if (page.isEmpty()) {
        break;
      }
      collected.addAll(ids(page));
      final Task last = page.get(page.size() - 1);
      lastActivity = last.getLastActivityAt();
      lastExternal = last.getUuid();
      if (page.size() < 2) {
        break;
      }
    }
    assertThat(collected).containsExactly(OWN_1, FOREIGN_1, OWN_2, FOREIGN_2, OWN_3, FOREIGN_3);
  }

  // ---- (e) ohne State in X keine fremde Zeile ------------------------------------------------

  @Test
  @DisplayName("ohne_state_in_x_keine_fremde_zeile_in_aktiv_und_done")
  void ohne_state_in_x_keine_fremde_zeile_in_aktiv_und_done() {
    final LocalDateTime asOf = asOf();
    assertThat(active(USER_NO_STATE, ONLY_D)).isEmpty();
    assertThat(
            repo.findArchiveDonePage(
                USER_NO_STATE, ONLY_D, DONE, CANCELLED, asOf, asOf, MAX_UUID, 10))
        .isEmpty();
    assertThat(repo.countArchiveDone(USER_NO_STATE, ONLY_D, DONE, CANCELLED, asOf)).isZero();
  }

  // ---- (f) Archivsuche findet den Titel der D-Aufgabe ----------------------------------------

  @Test
  @DisplayName("archivsuche_findet_titel_der_fremden_aufgabe")
  void archivsuche_findet_titel_der_fremden_aufgabe() {
    assertThat(ids(search(USER_SEARCH, ONLY_D, NONE))).containsExactly(TASK_SEARCH);
    assertThat(search(USER_SEARCH, NONE, NONE)).isEmpty();
  }

  // ---- (h) Archivsuche ueber Tags: Regel aus Thema 6 -----------------------------------------

  @Test
  @DisplayName("archivsuche_findet_verbund_tag_von_d_den_x_nicht_waehlen_darf_von_d_gesetzt")
  void archivsuche_findet_verbund_tag_von_d_den_x_nicht_waehlen_darf_von_d_gesetzt() {
    assertThat(ids(searchTag("%tagdverbund%", VIEWER_OWNERS, D_PAIRS))).containsExactly(TASK_TAG);
    // Altbestand ohne setzende Firma zaehlt als vom Aufgaben-Mandanten gesetzt
    assertThat(ids(searchTag("%tagdaltbestand%", VIEWER_OWNERS, D_PAIRS)))
        .containsExactly(TASK_TAG);
    // ohne Paar fuer D (Sentinel) bleibt der D-Verbund unsichtbar
    assertThat(searchTag("%tagdverbund%", VIEWER_OWNERS, NO_PAIRS)).isEmpty();
  }

  @Test
  @DisplayName("archivsuche_findet_verbund_tag_von_x_an_der_d_aufgabe")
  void archivsuche_findet_verbund_tag_von_x_an_der_d_aufgabe() {
    assertThat(ids(searchTag("%tagxverbund%", VIEWER_OWNERS, D_PAIRS))).containsExactly(TASK_TAG);
    assertThat(ids(searchTag("%tagxverbund%", VIEWER_OWNERS, NO_PAIRS)))
        .containsExactly(TASK_TAG);
  }

  @Test
  @DisplayName("archivsuche_findet_keinen_verbund_tag_den_weder_x_waehlen_darf_noch_d_gesetzt_hat")
  void archivsuche_findet_keinen_verbund_tag_den_weder_x_waehlen_darf_noch_d_gesetzt_hat() {
    // D-Verbund, aber von X gesetzt: X darf ihn nicht waehlen, D hat ihn nicht gesetzt
    assertThat(searchTag("%tagfremdvonx%", VIEWER_OWNERS, D_PAIRS)).isEmpty();
    // von D gesetzt, aber weder fuer X noch fuer D sichtbar
    assertThat(searchTag("%tagfremdvond%", VIEWER_OWNERS, D_PAIRS)).isEmpty();
  }

  @Test
  @DisplayName("findGroupTagOwnerIdsOfForeignTasks_liefert_eigentuemer_der_fremden_aufgaben")
  void findGroupTagOwnerIdsOfForeignTasks_liefert_eigentuemer_der_fremden_aufgaben() {
    assertThat(tagAssignmentRepo.findGroupTagOwnerIdsOfForeignTasks(USER_TAG, ONLY_D))
        .containsExactlyInAnyOrder(OWNER_D_GROUP, OWNER_X_GROUP, OWNER_FOREIGN_GROUP);
    assertThat(tagAssignmentRepo.findGroupTagOwnerIdsOfForeignTasks(USER_TAG, NONE)).isEmpty();
    assertThat(tagAssignmentRepo.findGroupTagOwnerIdsOfForeignTasks(USER_SEARCH, ONLY_D))
        .isEmpty();
  }

  // ---- (g) NONE/NONE -> nur eigene Aufgaben --------------------------------------------------

  @Test
  @DisplayName("ohne_fremde_eigentuemer_nur_eigene_aufgaben")
  void ohne_fremde_eigentuemer_nur_eigene_aufgaben() {
    final LocalDateTime asOf = asOf();
    assertThat(ids(active(USER_KEYSET, NONE))).containsExactly(OWN_1, OWN_2, OWN_3);
    assertThat(repo.findArchiveLeftPage(USER_KEYSET, NONE, NONE, asOf, asOf, MAX_UUID, 10))
        .isEmpty();
    assertThat(repo.countArchiveAll(USER_KEYSET, NONE, NONE, DONE, CANCELLED, asOf)).isZero();
  }

  // ---- Kandidaten fuer ForeignInboxScope -----------------------------------------------------

  @Test
  @DisplayName("findForeignTaskTenantIds_liefert_eigentuemer_d_nicht_firma_x")
  void findForeignTaskTenantIds_liefert_eigentuemer_d_nicht_firma_x() {
    assertThat(participantRepo.findForeignTaskTenantIds(USER_KEYSET))
        .containsExactly(TENANT_D)
        .doesNotContain(TENANT_X);
  }

  // ---- Hilfen --------------------------------------------------------------------------------

  private List<Task> active(final UUID userRef, final List<Long> foreignOwnerIds) {
    final LocalDateTime asOf = asOf();
    return repo.findActivePage(userRef, foreignOwnerIds, OPEN, asOf, asOf, MAX_UUID, 10);
  }

  private List<Task> search(
      final UUID userRef, final List<Long> foreignOwnerIds, final List<Long> endedOwnerIds) {
    final LocalDateTime asOf = asOf();
    return repo.findArchiveSearchPage(
        userRef,
        foreignOwnerIds,
        endedOwnerIds,
        DONE,
        CANCELLED,
        1,
        1,
        "%fremdsuche%",
        List.of(0L),
        NO_PAIRS,
        asOf,
        asOf,
        MAX_UUID,
        10);
  }

  /** Archivsuche des Tag-Nutzers ueber D mit vorgegebenen Sichtbarkeitslisten. */
  private List<Task> searchTag(
      final String pattern, final List<Long> visibleTagOwnerIds, final List<String> pairs) {
    final LocalDateTime asOf = asOf();
    return repo.findArchiveSearchPage(
        USER_TAG,
        ONLY_D,
        NONE,
        DONE,
        CANCELLED,
        1,
        1,
        pattern,
        visibleTagOwnerIds,
        pairs,
        asOf,
        asOf,
        MAX_UUID,
        10);
  }

  private static LocalDateTime asOf() {
    return LocalDateTime.now().plusYears(10);
  }

  private static List<Long> ids(final List<Task> tasks) {
    return tasks.stream().map(Task::getId).toList();
  }

  private static void firm(final JdbcTemplate jt, final long tenantId) {
    jt.update(
        "IF NOT EXISTS (SELECT 1 FROM [dbo].[PROD_FIRMA] WHERE ID = ?)"
            + " INSERT INTO [dbo].[PROD_FIRMA]"
            + " (ID, ENTITY_STATUS, EXTERNALID, VERSION, TENANT_ID, GUELTIG_VON)"
            + " VALUES (?, 'ACTIVE', NEWID(), 1, ?, CAST(GETDATE() AS DATE))",
        tenantId,
        tenantId,
        tenantId);
  }

  /** Aufgabe in D mit fremder PERSON-Zeile; optional State-Zeile in X. */
  private static void foreignTask(
      final JdbcTemplate jt,
      final long taskId,
      final String title,
      final long statusId,
      final LocalDateTime lastActivityAt,
      final UUID userRef,
      final boolean withStateInX) {
    task(jt, taskId, TENANT_D, title, statusId, lastActivityAt);
    participant(jt, TENANT_D, taskId, userRef);
    if (withStateInX) {
      state(jt, TENANT_X, taskId, userRef);
    }
  }

  /** Offene Aufgabe in X mit eigener PERSON-Zeile und State-Zeile. */
  private static void ownTask(
      final JdbcTemplate jt,
      final long taskId,
      final String title,
      final LocalDateTime lastActivityAt,
      final UUID userRef) {
    task(jt, taskId, TENANT_X, title, OPEN, lastActivityAt);
    participant(jt, TENANT_X, taskId, userRef);
    state(jt, TENANT_X, taskId, userRef);
  }

  private static void task(
      final JdbcTemplate jt,
      final long taskId,
      final long tenantId,
      final String title,
      final long statusId,
      final LocalDateTime lastActivityAt) {
    jt.update(
        "INSERT INTO [dbo].[TASK]"
            + " (ID, ENTITY_STATUS, ANGELEGT_VON, ANGELEGT_AM, EXTERNALID, VERSION, TENANT_ID,"
            + "  TITLE, TASK_STATUS_ID, PRIORITY_ID, DIRECTION_ID, ORIGIN_TENANT_ID,"
            + "  LAST_ACTIVITY_AT, COMMENT_COUNT)"
            + " VALUES (?, 'ACTIVE', 'foreign-keyset-it', GETDATE(), NEWID(), 1, ?,"
            + "  ?, ?, 202, 302, ?, ?, 0)",
        taskId,
        tenantId,
        title,
        statusId,
        tenantId,
        lastActivityAt);
  }

  /** PERSON-Zeile des Nutzers aus X; {@code tenantId} ist der Eigentuemer der Aufgabe. */
  private static void participant(
      final JdbcTemplate jt, final long tenantId, final long taskId, final UUID userRef) {
    jt.update(
        "INSERT INTO [dbo].[TASK_PARTICIPANT]"
            + " (ID, ENTITY_STATUS, ANGELEGT_VON, ANGELEGT_AM, EXTERNALID, VERSION, TENANT_ID,"
            + "  TASK_ID, PARTICIPANT_REF, PARTICIPANT_KIND, PARTICIPANT_TENANT_ID,"
            + "  CREATOR_FLAG, ASSIGNEE_FLAG, PARTICIPANT_FLAG, EXIT_KIND, EXIT_AT)"
            + " VALUES (?, 'ACTIVE', 'foreign-keyset-it', GETDATE(), NEWID(), 1, ?,"
            + "  ?, ?, 'PERSON', ?, 0, 1, 1, NULL, NULL)",
        nextRowId++,
        tenantId,
        taskId,
        userRef,
        TENANT_X);
  }

  /**
   * Verbund-Tag des Eigentuemers {@code ownerId} und aktive Zuordnung an der D-Aufgabe; {@code
   * settingFirmId = null} ist Altbestand.
   */
  private static void tagOnTask(
      final JdbcTemplate jt,
      final long tagId,
      final String name,
      final long ownerId,
      final long taskId,
      final Long settingFirmId) {
    jt.update(
        "INSERT INTO [dbo].[TASK_TAG]"
            + " (ID, ENTITY_STATUS, BEZEICHNUNG, ENTRY_TYPE, EXTERNALID, VERSION, TENANT_ID)"
            + " VALUES (?, 'ACTIVE', ?, 'SYSTEM_PUBLIC', NEWID(), 1, ?)",
        tagId,
        name,
        ownerId);
    jt.update(
        "INSERT INTO [dbo].[TASK_TAG_ASSIGNMENT]"
            + " (ID, ENTITY_STATUS, TENANT_ID, TASK_ID, TAG_ID, SETZENDE_FIRMA_ID)"
            + " VALUES (?, 'ACTIVE', ?, ?, ?, ?)",
        nextRowId++,
        TENANT_D,
        taskId,
        tagId,
        new SqlParameterValue(Types.BIGINT, settingFirmId));
  }

  /** State-Zeile des Nutzers aus X; {@code tenantId} ist der Mandant der Zeile. */
  private static void state(
      final JdbcTemplate jt, final long tenantId, final long taskId, final UUID userRef) {
    jt.update(
        "INSERT INTO [dbo].[TASK_USER_STATE]"
            + " (ID, ENTITY_STATUS, ANGELEGT_VON, ANGELEGT_AM, EXTERNALID, VERSION, TENANT_ID,"
            + "  TASK_ID, USER_REF, USER_TENANT_ID, IS_PINNED, IS_FLAGGED, IS_MUTED)"
            + " VALUES (?, 'ACTIVE', 'foreign-keyset-it', GETDATE(), NEWID(), 1, ?,"
            + "  ?, ?, ?, 0, 0, 0)",
        nextRowId++,
        tenantId,
        taskId,
        userRef,
        TENANT_X);
  }

  // ---- IT-Konfigurations-Context -------------------------------------------------------------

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
      return () -> "foreign-keyset-it";
    }
  }
}
