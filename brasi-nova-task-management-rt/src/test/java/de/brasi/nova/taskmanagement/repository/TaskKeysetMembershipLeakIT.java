package de.brasi.nova.taskmanagement.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import de.brasi.nova.taskmanagement.entity.Task;
import de.brasi.nova.taskmanagement.entity.TaskParticipant;
import de.brasi.nova.taskmanagement.entity.TaskUserState;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItDb;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItEnabled;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItEnv;
import io.keel.framework.api.security.AuditorProvider;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import io.keel.framework.integration.autoconfigure.KsfIntegrationAutoConfiguration;
import io.keel.framework.persistence.autoconfigure.KsfPersistenceAutoConfiguration;
import io.keel.framework.persistence.factory.EnableNovaRepositories;
import java.time.LocalDateTime;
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
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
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
 * Slice-6-IT (Auflage 5, kritisch): der state-only Listen/Counts-Leak muss ueber ALLE
 * requester-scoped Sichten + Counts geschlossen sein. Jede Treffer-/Zaehl-Zeile setzt jetzt
 * Membership voraus (REQUIRED {@code EXISTS TASK_PARTICIPANT}-Konjunkt): die aktive Seite verlangt
 * WRITE-Member (PERSON, ACTIVE, {@code EXIT_KIND IS NULL}, beide Tenant-Spalten), die sechs
 * Archiv-Queries verlangen READ-Member (wie WRITE, aber {@code EXIT_KIND} egal -> Ex-Member liest
 * sein Archiv).
 *
 * <p><b>Orphan-State-Gegenproben (ASYMMETRISCH):</b> Eine {@code TASK_USER_STATE}-Zeile OHNE
 * passende {@code TASK_PARTICIPANT}-Row (Orphan-State) wuerde unter dem alten, reinen State-SQL
 * faelschlich erscheinen/gezaehlt. Der neue Membership-Konjunkt schliesst sie aus. Die Gegenproben
 * (echte READ-/WRITE-Member) belegen, dass legitime Mitglieder NICHT faelschlich verschwinden (kein
 * False-Negative).
 *
 * <p><b>Voller Unique-Schluessel (Intake #170):</b> Jede Lesung auf {@code TASK_USER_STATE} bindet
 * {@code USER_TENANT_ID = :tenantId}. Diskriminator: eine State-Zeile mit Request-Mandant in {@code
 * TENANT_ID}, aber FREMDEM {@code USER_TENANT_ID} (der Unique-Index erlaubt sie neben der eigenen
 * Zeile) darf weder von {@link TaskUserStateQueryRepository} noch von den Inbox-/Archiv- Lesern des
 * {@link TaskKeysetQueryRepository} als State des Anfragers gewertet werden. Review R1 ergaenzt
 * dieselbe Gegenprobe fuer die Archivsuche ({@code findArchiveSearchPage}), die Stummschalt-Lesung
 * ({@code findMutedByTaskId}) und die Archivleser ({@code findArchiveReadersByTaskId}).
 *
 * <p>Uebersprungen, wenn kein MSSQL-Zugang konfiguriert ist ({@link RefSchemaItEnabled}).
 */
@SpringBootTest(
    classes = TaskKeysetMembershipLeakIT.ItConfig.class,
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
    })
@RefSchemaItEnabled
@Execution(ExecutionMode.SAME_THREAD)
class TaskKeysetMembershipLeakIT {

  private static final long TENANT_ID = 591L;
  private static final UUID TENANT_UUID = UUID.fromString("00000059-0000-0059-0000-000000000591");
  // Mandant eines fremden Teilnehmers (fuer die "fremde Exit-Zeile"-Gegenprobe).
  private static final long FOREIGN_TENANT_ID = 592L;
  private static final UUID FOREIGN_TENANT_UUID =
      UUID.fromString("00000059-0000-0059-0000-000000000592");

  private static final UUID USER_B_REF = UUID.fromString("00000059-0002-0059-0002-000000000591");
  // Intake #170, Review R1: eigene Person fuer Archivsuche, Stummschaltung und Archivleser, damit
  // die Zaehler und Seiten der bestehenden Tests (USER_B_REF) unveraendert bleiben.
  private static final UUID USER_C_REF = UUID.fromString("00000059-0003-0059-0003-000000000591");

  // feste Task-IDs (ausserhalb KSF-Sequenz; Namensraum 5910xx fuer diesen IT)
  private static final long TASK_ORPHAN_ACTIVE_ID = 591001L;
  private static final long TASK_ORPHAN_DONE_ID = 591002L;
  private static final long TASK_ORPHAN_LEFT_ID = 591003L;
  private static final long TASK_MEMBER_ACTIVE_ID = 591004L;
  private static final long TASK_EXMEMBER_LEFT_ID = 591005L;
  private static final long TASK_MEMBER_DONE_ID = 591006L;
  private static final long TASK_FOREIGN_EXIT_ONLY_ID = 591007L;
  // Intake #170: State-Zeilen mit FREMDEM USER_TENANT_ID (TENANT_ID = Request-Mandant)
  private static final long TASK_FOREIGN_USER_TENANT_ACTIVE_ID = 591008L;
  private static final long TASK_FOREIGN_USER_TENANT_DONE_ID = 591009L;
  private static final long TASK_FOREIGN_USER_TENANT_LEFT_ID = 591010L;
  private static final long TASK_TWO_STATES_ID = 591011L;
  // Intake #170, Review R1: Archivsuche (Person USER_C_REF), Stummschaltung, Archivleser
  private static final long TASK_SEARCH_FOREIGN_DONE_ID = 591012L;
  private static final long TASK_SEARCH_FOREIGN_LEFT_ID = 591013L;
  private static final long TASK_SEARCH_OWN_DONE_ID = 591014L;
  private static final long TASK_SEARCH_OWN_LEFT_ID = 591015L;
  private static final long TASK_MUTED_ID = 591016L;
  private static final long TASK_ARCHIVE_READERS_ID = 591017L;

  private static final UUID TASK_ORPHAN_ACTIVE_UUID =
      UUID.fromString("00000059-0000-0059-bbbb-000000591001");
  private static final UUID TASK_ORPHAN_DONE_UUID =
      UUID.fromString("00000059-0000-0059-bbbb-000000591002");
  private static final UUID TASK_ORPHAN_LEFT_UUID =
      UUID.fromString("00000059-0000-0059-bbbb-000000591003");
  private static final UUID TASK_MEMBER_ACTIVE_UUID =
      UUID.fromString("00000059-0000-0059-bbbb-000000591004");
  private static final UUID TASK_EXMEMBER_LEFT_UUID =
      UUID.fromString("00000059-0000-0059-bbbb-000000591005");
  private static final UUID TASK_MEMBER_DONE_UUID =
      UUID.fromString("00000059-0000-0059-bbbb-000000591006");
  private static final UUID TASK_FOREIGN_EXIT_ONLY_UUID =
      UUID.fromString("00000059-0000-0059-bbbb-000000591007");
  private static final UUID TASK_FOREIGN_USER_TENANT_ACTIVE_UUID =
      UUID.fromString("00000059-0000-0059-bbbb-000000591008");
  private static final UUID TASK_FOREIGN_USER_TENANT_DONE_UUID =
      UUID.fromString("00000059-0000-0059-bbbb-000000591009");
  private static final UUID TASK_FOREIGN_USER_TENANT_LEFT_UUID =
      UUID.fromString("00000059-0000-0059-bbbb-000000591010");
  private static final UUID TASK_TWO_STATES_UUID =
      UUID.fromString("00000059-0000-0059-bbbb-000000591011");
  private static final UUID TASK_SEARCH_FOREIGN_DONE_UUID =
      UUID.fromString("00000059-0000-0059-bbbb-000000591012");
  private static final UUID TASK_SEARCH_FOREIGN_LEFT_UUID =
      UUID.fromString("00000059-0000-0059-bbbb-000000591013");
  private static final UUID TASK_SEARCH_OWN_DONE_UUID =
      UUID.fromString("00000059-0000-0059-bbbb-000000591014");
  private static final UUID TASK_SEARCH_OWN_LEFT_UUID =
      UUID.fromString("00000059-0000-0059-bbbb-000000591015");
  private static final UUID TASK_MUTED_UUID =
      UUID.fromString("00000059-0000-0059-bbbb-000000591016");
  private static final UUID TASK_ARCHIVE_READERS_UUID =
      UUID.fromString("00000059-0000-0059-bbbb-000000591017");

  // Bekannte Seed-IDs aus V1-Migration
  private static final long STATUS_OPEN = 101L;
  private static final long STATUS_DONE = 102L;
  private static final long STATUS_CANCELLED = 103L;
  private static final long PRIORITY_LOW = 201L;
  private static final long DIRECTION_BRASI_CUSTOMER = 301L;

  // Zeitachse: alle Seeds liegen VOR asOf=T0 (Membership galt beim Wasserzeichen).
  private static final LocalDateTime T0 = LocalDateTime.of(2026, 1, 1, 10, 0, 0);
  private static final LocalDateTime T_BEFORE = LocalDateTime.of(2026, 1, 1, 8, 0, 0);

  /** Keyset-Cursor fuer erste Seite (groesser als alle Tasks bis asOf). */
  private static final LocalDateTime CURSOR_LAST_ACTIVITY = LocalDateTime.of(9999, 12, 31, 0, 0, 0);

  private static final UUID CURSOR_EXT_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

  /** LIKE-Muster der Archivsuche: klein, ohne Sonderzeichen, trifft nur die Titel der Suchseeds. */
  private static final String ARCHIVE_SEARCH_PATTERN = "%intake170-archivsuche%";

  private static HikariDataSource master;
  private static String dbName;

  @DynamicPropertySource
  static void configureProperties(final DynamicPropertyRegistry registry) {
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
  static void seedData(@Autowired JdbcTemplate jt) {
    seedFirmaIfAbsent(jt, TENANT_ID, TENANT_UUID);
    seedFirmaIfAbsent(jt, FOREIGN_TENANT_ID, FOREIGN_TENANT_UUID);

    // (1) Orphan-State aktiv: OPEN, aktiver State (UNSUBSCRIBED_AT NULL), KEIN Participant.
    //     -> darf NICHT in findActivePage erscheinen (WRITE-Member fehlt).
    insertTask(
        jt,
        TASK_ORPHAN_ACTIVE_ID,
        TASK_ORPHAN_ACTIVE_UUID,
        TENANT_ID,
        STATUS_OPEN,
        T0,
        "Slice6-OrphanActive");
    insertUserState(jt, 591010L, TASK_ORPHAN_ACTIVE_ID, TENANT_ID, USER_B_REF, null, T_BEFORE);

    // (2) Orphan-State DONE: DONE, aktiver State, KEIN Participant.
    //     -> darf NICHT in done/all/countArchiveDone/countArchiveAll erscheinen.
    insertTask(
        jt,
        TASK_ORPHAN_DONE_ID,
        TASK_ORPHAN_DONE_UUID,
        TENANT_ID,
        STATUS_DONE,
        T0,
        "Slice6-OrphanDone");
    insertUserState(jt, 591020L, TASK_ORPHAN_DONE_ID, TENANT_ID, USER_B_REF, null, T_BEFORE);

    // (3) Orphan-State abgemeldet: OPEN, State mit UNSUBSCRIBED_AT, KEIN Participant.
    //     -> darf NICHT in left/all/countArchiveLeft/countArchiveAll erscheinen.
    insertTask(
        jt,
        TASK_ORPHAN_LEFT_ID,
        TASK_ORPHAN_LEFT_UUID,
        TENANT_ID,
        STATUS_OPEN,
        T0,
        "Slice6-OrphanLeft");
    insertUserState(jt, 591030L, TASK_ORPHAN_LEFT_ID, TENANT_ID, USER_B_REF, T_BEFORE, T_BEFORE);

    // (4) Gegenprobe aktiver WRITE-Member: OPEN, aktiver State + aktiver PERSON-Participant
    //     (EXIT_KIND NULL). -> MUSS in findActivePage erscheinen.
    insertTask(
        jt,
        TASK_MEMBER_ACTIVE_ID,
        TASK_MEMBER_ACTIVE_UUID,
        TENANT_ID,
        STATUS_OPEN,
        T0,
        "Slice6-MemberActive");
    insertUserState(jt, 591040L, TASK_MEMBER_ACTIVE_ID, TENANT_ID, USER_B_REF, null, T_BEFORE);
    insertActiveParticipant(
        jt, 591041L, TASK_MEMBER_ACTIVE_ID, TENANT_ID, USER_B_REF, TENANT_ID, T_BEFORE);

    // (5) Gegenprobe ausgetretener READ-Member: OPEN, State abgemeldet + Participant mit EXIT_KIND.
    //     -> MUSS in left + all + countArchiveLeft/countArchiveAll; NICHT in done.
    insertTask(
        jt,
        TASK_EXMEMBER_LEFT_ID,
        TASK_EXMEMBER_LEFT_UUID,
        TENANT_ID,
        STATUS_OPEN,
        T0,
        "Slice6-ExMemberLeft");
    insertUserState(jt, 591050L, TASK_EXMEMBER_LEFT_ID, TENANT_ID, USER_B_REF, T_BEFORE, T_BEFORE);
    insertExitedParticipant(
        jt, 591051L, TASK_EXMEMBER_LEFT_ID, TENANT_ID, USER_B_REF, TENANT_ID, T_BEFORE, T_BEFORE);

    // (6) Gegenprobe aktiver READ-Member auf DONE: DONE, aktiver State + aktiver
    // PERSON-Participant.
    //     -> MUSS in done + all + countArchiveDone/countArchiveAll.
    insertTask(
        jt,
        TASK_MEMBER_DONE_ID,
        TASK_MEMBER_DONE_UUID,
        TENANT_ID,
        STATUS_DONE,
        T0,
        "Slice6-MemberDone");
    insertUserState(jt, 591060L, TASK_MEMBER_DONE_ID, TENANT_ID, USER_B_REF, null, T_BEFORE);
    insertActiveParticipant(
        jt, 591061L, TASK_MEMBER_DONE_ID, TENANT_ID, USER_B_REF, TENANT_ID, T_BEFORE);

    // (7) Fremde Exit-Zeile, Task-Status OPEN: KEINE task-tenant-Membership, nur eine
    //     fremd-PARTICIPANT_TENANT_ID-Zeile mit EXIT_KIND, KEIN abgemeldeter State.
    //     -> darf NICHT in left/all erscheinen (READ-Member im task-tenant fehlt);
    //        countArchiveLeft/countArchiveAll zaehlen sie nicht.
    insertTask(
        jt,
        TASK_FOREIGN_EXIT_ONLY_ID,
        TASK_FOREIGN_EXIT_ONLY_UUID,
        TENANT_ID,
        STATUS_OPEN,
        T0,
        "Slice6-ForeignExitOnly");
    insertExitedParticipant(
        jt,
        591071L,
        TASK_FOREIGN_EXIT_ONLY_ID,
        TENANT_ID,
        USER_B_REF,
        FOREIGN_TENANT_ID,
        T_BEFORE,
        T_BEFORE);

    // (8) Intake #170, aktiv: OPEN, aktiver WRITE-Member (eigener Mandant), aber die EINZIGE
    //     State-Zeile der Person hat TENANT_ID = Request-Mandant und FREMDEN USER_TENANT_ID.
    //     -> darf NICHT in findActivePage erscheinen (vorher: erschien, weil die Lesung
    //        USER_TENANT_ID nicht band).
    insertTask(
        jt,
        TASK_FOREIGN_USER_TENANT_ACTIVE_ID,
        TASK_FOREIGN_USER_TENANT_ACTIVE_UUID,
        TENANT_ID,
        STATUS_OPEN,
        T0,
        "Intake170-ForeignUserTenantActive");
    insertUserStateWithUserTenant(
        jt,
        591080L,
        TASK_FOREIGN_USER_TENANT_ACTIVE_ID,
        TENANT_ID,
        USER_B_REF,
        FOREIGN_TENANT_ID,
        null,
        T_BEFORE);
    insertActiveParticipant(
        jt,
        591081L,
        TASK_FOREIGN_USER_TENANT_ACTIVE_ID,
        TENANT_ID,
        USER_B_REF,
        TENANT_ID,
        T_BEFORE);

    // (9) Intake #170, done: DONE, aktiver READ-Member, einzige State-Zeile mit fremdem
    //     USER_TENANT_ID -> darf NICHT in done/all und nicht in den Zaehlern erscheinen.
    insertTask(
        jt,
        TASK_FOREIGN_USER_TENANT_DONE_ID,
        TASK_FOREIGN_USER_TENANT_DONE_UUID,
        TENANT_ID,
        STATUS_DONE,
        T0,
        "Intake170-ForeignUserTenantDone");
    insertUserStateWithUserTenant(
        jt,
        591090L,
        TASK_FOREIGN_USER_TENANT_DONE_ID,
        TENANT_ID,
        USER_B_REF,
        FOREIGN_TENANT_ID,
        null,
        T_BEFORE);
    insertActiveParticipant(
        jt, 591091L, TASK_FOREIGN_USER_TENANT_DONE_ID, TENANT_ID, USER_B_REF, TENANT_ID, T_BEFORE);

    // (10) Intake #170, left: OPEN, aktiver Member (kein EXIT_KIND), einzige State-Zeile mit
    //      fremdem USER_TENANT_ID und UNSUBSCRIBED_AT -> darf NICHT in left/all erscheinen.
    insertTask(
        jt,
        TASK_FOREIGN_USER_TENANT_LEFT_ID,
        TASK_FOREIGN_USER_TENANT_LEFT_UUID,
        TENANT_ID,
        STATUS_OPEN,
        T0,
        "Intake170-ForeignUserTenantLeft");
    insertUserStateWithUserTenant(
        jt,
        591100L,
        TASK_FOREIGN_USER_TENANT_LEFT_ID,
        TENANT_ID,
        USER_B_REF,
        FOREIGN_TENANT_ID,
        T_BEFORE,
        T_BEFORE);
    insertActiveParticipant(
        jt, 591101L, TASK_FOREIGN_USER_TENANT_LEFT_ID, TENANT_ID, USER_B_REF, TENANT_ID, T_BEFORE);

    // (11) Intake #170, Gegenprobe/Diskriminator: dieselbe Person hat auf DERSELBEN Aufgabe zwei
    //      State-Zeilen - eine eigene (USER_TENANT_ID = Request-Mandant) und eine mit fremdem
    //      USER_TENANT_ID. Der Unique-Index (TASK_ID, USER_TENANT_ID, USER_REF) erlaubt beide.
    //      -> findByTaskIdAndUserRef liefert genau die eigene Zeile (vorher: beide);
    //         die Aufgabe MUSS in findActivePage erscheinen (eigene Zeile vorhanden).
    insertTask(
        jt,
        TASK_TWO_STATES_ID,
        TASK_TWO_STATES_UUID,
        TENANT_ID,
        STATUS_OPEN,
        T0,
        "Intake170-TwoStates");
    insertUserState(jt, 591110L, TASK_TWO_STATES_ID, TENANT_ID, USER_B_REF, null, T_BEFORE);
    insertUserStateWithUserTenant(
        jt, 591112L, TASK_TWO_STATES_ID, TENANT_ID, USER_B_REF, FOREIGN_TENANT_ID, null, T_BEFORE);
    insertActiveParticipant(
        jt, 591111L, TASK_TWO_STATES_ID, TENANT_ID, USER_B_REF, TENANT_ID, T_BEFORE);

    // (12) Intake #170, Review R1, Archivsuche done: DONE, aktiver Member USER_C_REF, einzige
    //      State-Zeile mit fremdem USER_TENANT_ID. Titel trifft den Suchbegriff.
    //      -> darf auch bei passendem Suchbegriff NICHT im done-Zweig der Archivsuche erscheinen.
    insertTask(
        jt,
        TASK_SEARCH_FOREIGN_DONE_ID,
        TASK_SEARCH_FOREIGN_DONE_UUID,
        TENANT_ID,
        STATUS_DONE,
        T0,
        "Intake170-Archivsuche-FremdDone");
    insertUserStateWithUserTenant(
        jt,
        591120L,
        TASK_SEARCH_FOREIGN_DONE_ID,
        TENANT_ID,
        USER_C_REF,
        FOREIGN_TENANT_ID,
        null,
        T_BEFORE);
    insertActiveParticipant(
        jt, 591121L, TASK_SEARCH_FOREIGN_DONE_ID, TENANT_ID, USER_C_REF, TENANT_ID, T_BEFORE);

    // (13) Intake #170, Review R1, Archivsuche left: OPEN, aktiver Member USER_C_REF, einzige
    //      State-Zeile mit fremdem USER_TENANT_ID und UNSUBSCRIBED_AT. Titel trifft den
    //      Suchbegriff. -> darf NICHT im left-Zweig der Archivsuche erscheinen.
    insertTask(
        jt,
        TASK_SEARCH_FOREIGN_LEFT_ID,
        TASK_SEARCH_FOREIGN_LEFT_UUID,
        TENANT_ID,
        STATUS_OPEN,
        T0,
        "Intake170-Archivsuche-FremdLeft");
    insertUserStateWithUserTenant(
        jt,
        591130L,
        TASK_SEARCH_FOREIGN_LEFT_ID,
        TENANT_ID,
        USER_C_REF,
        FOREIGN_TENANT_ID,
        T_BEFORE,
        T_BEFORE);
    insertActiveParticipant(
        jt, 591131L, TASK_SEARCH_FOREIGN_LEFT_ID, TENANT_ID, USER_C_REF, TENANT_ID, T_BEFORE);

    // (14) Intake #170, Review R1, Gegenprobe done: DONE, aktiver Member USER_C_REF, eigene
    //      State-Zeile (USER_TENANT_ID = Request-Mandant), gleicher Suchbegriff im Titel.
    //      -> MUSS im done-Zweig der Archivsuche erscheinen.
    insertTask(
        jt,
        TASK_SEARCH_OWN_DONE_ID,
        TASK_SEARCH_OWN_DONE_UUID,
        TENANT_ID,
        STATUS_DONE,
        T0,
        "Intake170-Archivsuche-EigenDone");
    insertUserState(jt, 591140L, TASK_SEARCH_OWN_DONE_ID, TENANT_ID, USER_C_REF, null, T_BEFORE);
    insertActiveParticipant(
        jt, 591141L, TASK_SEARCH_OWN_DONE_ID, TENANT_ID, USER_C_REF, TENANT_ID, T_BEFORE);

    // (15) Intake #170, Review R1, Gegenprobe left: OPEN, aktiver Member USER_C_REF, eigene
    //      abgemeldete State-Zeile, gleicher Suchbegriff im Titel.
    //      -> MUSS im left-Zweig der Archivsuche erscheinen.
    insertTask(
        jt,
        TASK_SEARCH_OWN_LEFT_ID,
        TASK_SEARCH_OWN_LEFT_UUID,
        TENANT_ID,
        STATUS_OPEN,
        T0,
        "Intake170-Archivsuche-EigenLeft");
    insertUserState(
        jt, 591150L, TASK_SEARCH_OWN_LEFT_ID, TENANT_ID, USER_C_REF, T_BEFORE, T_BEFORE);
    insertActiveParticipant(
        jt, 591151L, TASK_SEARCH_OWN_LEFT_ID, TENANT_ID, USER_C_REF, TENANT_ID, T_BEFORE);

    // (16) Intake #170, Review R1, Stummschaltung: eine Aufgabe, drei State-Zeilen, kein
    //      Participant (findMutedByTaskId liest nur TASK_USER_STATE).
    //      - 591160: USER_B_REF, eigener USER_TENANT_ID, NICHT stumm
    //      - 591161: USER_B_REF, FREMDER USER_TENANT_ID, stumm  -> darf nicht geliefert werden
    //      - 591162: USER_C_REF, eigener USER_TENANT_ID, stumm  -> MUSS geliefert werden
    insertTask(
        jt, TASK_MUTED_ID, TASK_MUTED_UUID, TENANT_ID, STATUS_OPEN, T0, "Intake170-Stummschaltung");
    insertUserState(jt, 591160L, TASK_MUTED_ID, TENANT_ID, USER_B_REF, null, T_BEFORE);
    insertUserStateWithUserTenant(
        jt, 591161L, TASK_MUTED_ID, TENANT_ID, USER_B_REF, FOREIGN_TENANT_ID, null, T_BEFORE);
    muteUserState(jt, 591161L);
    insertUserState(jt, 591162L, TASK_MUTED_ID, TENANT_ID, USER_C_REF, null, T_BEFORE);
    muteUserState(jt, 591162L);

    // (17) Intake #170, Review R1, Archivleser: eine Aufgabe, zwei aktive PERSON-Participants
    //      ohne Austritt (EXIT_KIND NULL), jeweils mit abgemeldetem State.
    //      - USER_B_REF: einzige State-Zeile mit FREMDEM USER_TENANT_ID -> KEIN Archivleser
    //      - USER_C_REF: eigene State-Zeile (USER_TENANT_ID = Request-Mandant) -> Archivleser
    insertTask(
        jt,
        TASK_ARCHIVE_READERS_ID,
        TASK_ARCHIVE_READERS_UUID,
        TENANT_ID,
        STATUS_OPEN,
        T0,
        "Intake170-Archivleser");
    insertUserStateWithUserTenant(
        jt,
        591170L,
        TASK_ARCHIVE_READERS_ID,
        TENANT_ID,
        USER_B_REF,
        FOREIGN_TENANT_ID,
        T_BEFORE,
        T_BEFORE);
    insertActiveParticipant(
        jt, 591171L, TASK_ARCHIVE_READERS_ID, TENANT_ID, USER_B_REF, TENANT_ID, T_BEFORE);
    insertUserState(
        jt, 591172L, TASK_ARCHIVE_READERS_ID, TENANT_ID, USER_C_REF, T_BEFORE, T_BEFORE);
    insertActiveParticipant(
        jt, 591173L, TASK_ARCHIVE_READERS_ID, TENANT_ID, USER_C_REF, TENANT_ID, T_BEFORE);
  }

  @BeforeEach
  void setTenantContext() {
    TenantContextHolder.setTenant(new TenantInfo(TENANT_UUID, TENANT_ID));
  }

  @AfterEach
  void clearTenantContext() {
    TenantContextHolder.clear();
  }

  // ---- Aktive Inbox (items/hasMore, KEIN aktiver Count) -----------------------------------

  @Test
  @DisplayName(
      "findActivePage_schliesst_orphan_state_aus: aktiver State ohne Participant -> nicht sichtbar,"
          + " aktiver WRITE-Member sichtbar")
  void findActivePage_schliesst_orphan_state_aus(@Autowired TaskKeysetQueryRepository repo) {
    final List<Task> page =
        repo.findActivePage(
            USER_B_REF, List.of(-1L), STATUS_OPEN, T0, CURSOR_LAST_ACTIVITY, CURSOR_EXT_ID, 50);

    assertThat(page)
        .as("Orphan-State (kein Participant) darf NICHT in der aktiven Inbox erscheinen")
        .extracting(Task::getId)
        .doesNotContain(TASK_ORPHAN_ACTIVE_ID);
    assertThat(page)
        .as("aktiver WRITE-Member MUSS in der aktiven Inbox erscheinen (kein False-Negative)")
        .extracting(Task::getId)
        .contains(TASK_MEMBER_ACTIVE_ID);
  }

  // ---- Archiv: done + countArchiveDone ----------------------------------------------------

  @Test
  @DisplayName(
      "findArchiveDonePage_und_count_schliessen_orphan_done_aus: erwartet genau {MemberDone}")
  void findArchiveDonePage_und_count_schliessen_orphan_done_aus(
      @Autowired TaskKeysetQueryRepository repo) {
    final List<Task> page =
        repo.findArchiveDonePage(
            USER_B_REF,
            List.of(-1L),
            STATUS_DONE,
            STATUS_CANCELLED,
            T0,
            CURSOR_LAST_ACTIVITY,
            CURSOR_EXT_ID,
            50);
    final long count =
        repo.countArchiveDone(USER_B_REF, List.of(-1L), STATUS_DONE, STATUS_CANCELLED, T0);

    assertThat(page)
        .as("Orphan-State DONE (kein Participant) darf NICHT in done erscheinen")
        .extracting(Task::getId)
        .doesNotContain(TASK_ORPHAN_DONE_ID);
    assertThat(page)
        .as("aktiver READ-Member auf DONE MUSS in done erscheinen")
        .extracting(Task::getId)
        .contains(TASK_MEMBER_DONE_ID);
    assertThat(page)
        .as("Ausgetretener (OPEN) darf NICHT in done erscheinen")
        .extracting(Task::getId)
        .doesNotContain(TASK_EXMEMBER_LEFT_ID);
    assertThat(count)
        .as("done zum Wasserzeichen T0 = {MemberDone}; Orphan-DONE zaehlt nicht")
        .isEqualTo(1L);
  }

  // ---- Archiv: left + countArchiveLeft ----------------------------------------------------

  @Test
  @DisplayName(
      "findArchiveLeftPage_und_count_schliessen_orphan_left_und_fremde_exit_aus:"
          + " erwartet genau {ExMemberLeft}")
  void findArchiveLeftPage_und_count_schliessen_orphan_left_und_fremde_exit_aus(
      @Autowired TaskKeysetQueryRepository repo) {
    final List<Task> page =
        repo.findArchiveLeftPage(
            USER_B_REF, List.of(-1L), List.of(-1L), T0, CURSOR_LAST_ACTIVITY, CURSOR_EXT_ID, 50);
    final long count = repo.countArchiveLeft(USER_B_REF, List.of(-1L), List.of(-1L), T0);

    assertThat(page)
        .as("Orphan-State abgemeldet (kein Participant) darf NICHT in left erscheinen")
        .extracting(Task::getId)
        .doesNotContain(TASK_ORPHAN_LEFT_ID);
    assertThat(page)
        .as("nur fremde Exit-Zeile (OPEN, kein task-tenant-Member) darf NICHT in left erscheinen")
        .extracting(Task::getId)
        .doesNotContain(TASK_FOREIGN_EXIT_ONLY_ID);
    assertThat(page)
        .as("ausgetretener READ-Member MUSS in left erscheinen (kein False-Negative)")
        .extracting(Task::getId)
        .contains(TASK_EXMEMBER_LEFT_ID);
    assertThat(count)
        .as("left zum Wasserzeichen T0 = {ExMemberLeft}; Orphan-Left + fremde Exit zaehlen nicht")
        .isEqualTo(1L);
  }

  // ---- Archiv: all + countArchiveAll ------------------------------------------------------

  @Test
  @DisplayName(
      "findArchiveAllPage_und_count_schliessen_orphans_aus: erwartet genau {ExMemberLeft, MemberDone}")
  void findArchiveAllPage_und_count_schliessen_orphans_aus(
      @Autowired TaskKeysetQueryRepository repo) {
    final List<Task> page =
        repo.findArchiveAllPage(
            USER_B_REF,
            List.of(-1L),
            List.of(-1L),
            STATUS_DONE,
            STATUS_CANCELLED,
            T0,
            CURSOR_LAST_ACTIVITY,
            CURSOR_EXT_ID,
            50);
    final long count =
        repo.countArchiveAll(
            USER_B_REF, List.of(-1L), List.of(-1L), STATUS_DONE, STATUS_CANCELLED, T0);

    assertThat(page)
        .as("Orphan-State DONE darf NICHT in all erscheinen")
        .extracting(Task::getId)
        .doesNotContain(TASK_ORPHAN_DONE_ID);
    assertThat(page)
        .as("Orphan-State abgemeldet darf NICHT in all erscheinen")
        .extracting(Task::getId)
        .doesNotContain(TASK_ORPHAN_LEFT_ID);
    assertThat(page)
        .as("nur fremde Exit-Zeile (OPEN) darf NICHT in all erscheinen")
        .extracting(Task::getId)
        .doesNotContain(TASK_FOREIGN_EXIT_ONLY_ID);
    assertThat(page)
        .as("ausgetretener READ-Member + aktiver READ-Member auf DONE MUESSEN in all erscheinen")
        .extracting(Task::getId)
        .contains(TASK_EXMEMBER_LEFT_ID, TASK_MEMBER_DONE_ID);
    assertThat(count)
        .as("all zum Wasserzeichen T0 = {ExMemberLeft, MemberDone}; Orphans zaehlen nicht")
        .isEqualTo(2L);
  }

  // ---- Intake #170: voller Unique-Schluessel (USER_TENANT_ID) -------------------------------

  @Test
  @DisplayName(
      "Intake170_findByTaskIdAndUserRef_liefert_nur_die_eigene_state_zeile_bei_fremdem_user_tenant")
  void findByTaskIdAndUserRef_liefert_nur_die_eigene_state_zeile_bei_fremdem_user_tenant(
      @Autowired TaskUserStateQueryRepository repo) {
    // Diskriminator: dieselbe Aufgabe + derselbe USER_REF, zwei Zeilen (eigene + fremder
    // USER_TENANT_ID). Ohne USER_TENANT_ID-Bindung lieferte die Query beide Zeilen.
    assertThat(repo.findByTaskIdAndUserRef(TASK_TWO_STATES_ID, USER_B_REF))
        .as("genau die eigene Zeile (USER_TENANT_ID = Request-Mandant), nicht die fremde")
        .singleElement()
        .satisfies(
            s -> {
              assertThat(s.getId()).isEqualTo(591110L);
              assertThat(s.getUserTenantId()).isEqualTo(TENANT_ID);
            });

    // dieselbe Bindung in der sperrenden Variante, der Aufgaben-Lesung und der Seiten-Lesung
    assertThat(repo.lockByTaskIdAndUserRef(TASK_TWO_STATES_ID, USER_B_REF))
        .extracting(TaskUserState::getId)
        .containsExactly(591110L);
    assertThat(repo.findByTaskId(TASK_TWO_STATES_ID))
        .extracting(TaskUserState::getId)
        .containsExactly(591110L);
    assertThat(
            repo.findByTaskIdsAndUserRef(
                List.of(TASK_TWO_STATES_ID, TASK_FOREIGN_USER_TENANT_ACTIVE_ID), USER_B_REF))
        .extracting(TaskUserState::getId)
        .containsExactly(591110L);

    // Aufgabe mit NUR einer State-Zeile des fremden USER_TENANT_ID: fuer den Anfrager kein State
    assertThat(repo.findByTaskIdAndUserRef(TASK_FOREIGN_USER_TENANT_ACTIVE_ID, USER_B_REF))
        .as("einzige Zeile hat fremden USER_TENANT_ID -> kein State des Anfragers")
        .isEmpty();
    assertThat(repo.lockByTaskIdAndUserRef(TASK_FOREIGN_USER_TENANT_ACTIVE_ID, USER_B_REF))
        .isEmpty();
    assertThat(repo.findByTaskId(TASK_FOREIGN_USER_TENANT_ACTIVE_ID)).isEmpty();
    assertThat(repo.findActiveUserRefsByTaskId(TASK_FOREIGN_USER_TENANT_ACTIVE_ID)).isEmpty();
  }

  @Test
  @DisplayName(
      "Intake170_inbox_und_archiv_leser_werten_state_mit_fremdem_user_tenant_nicht_als_eigenen")
  void inbox_und_archiv_leser_werten_state_mit_fremdem_user_tenant_nicht_als_eigenen(
      @Autowired TaskKeysetQueryRepository repo) {
    final List<Task> active =
        repo.findActivePage(
            USER_B_REF, List.of(-1L), STATUS_OPEN, T0, CURSOR_LAST_ACTIVITY, CURSOR_EXT_ID, 50);
    assertThat(active)
        .as("aktiv: State mit fremdem USER_TENANT_ID zaehlt nicht als eigener State")
        .extracting(Task::getId)
        .doesNotContain(TASK_FOREIGN_USER_TENANT_ACTIVE_ID);
    assertThat(active)
        .as("aktiv, Gegenprobe: mit eigener State-Zeile (neben der fremden) erscheint die Aufgabe")
        .extracting(Task::getId)
        .contains(TASK_TWO_STATES_ID, TASK_MEMBER_ACTIVE_ID);

    final List<Task> done =
        repo.findArchiveDonePage(
            USER_B_REF,
            List.of(-1L),
            STATUS_DONE,
            STATUS_CANCELLED,
            T0,
            CURSOR_LAST_ACTIVITY,
            CURSOR_EXT_ID,
            50);
    assertThat(done)
        .as("done: State mit fremdem USER_TENANT_ID zaehlt nicht als aktiver eigener State")
        .extracting(Task::getId)
        .doesNotContain(TASK_FOREIGN_USER_TENANT_DONE_ID);
    assertThat(done)
        .as("done, Gegenprobe: mit eigener State-Zeile erscheint die Aufgabe")
        .extracting(Task::getId)
        .contains(TASK_MEMBER_DONE_ID);
    assertThat(repo.countArchiveDone(USER_B_REF, List.of(-1L), STATUS_DONE, STATUS_CANCELLED, T0))
        .as("done-Zaehler: nur {MemberDone}")
        .isEqualTo(1L);

    final List<Task> left =
        repo.findArchiveLeftPage(
            USER_B_REF, List.of(-1L), List.of(-1L), T0, CURSOR_LAST_ACTIVITY, CURSOR_EXT_ID, 50);
    assertThat(left)
        .as("left: abgemeldeter State mit fremdem USER_TENANT_ID zaehlt nicht als eigenes Abmelden")
        .extracting(Task::getId)
        .doesNotContain(TASK_FOREIGN_USER_TENANT_LEFT_ID);
    assertThat(left)
        .as("left, Gegenprobe: ausgetretener Member mit eigener State-Zeile erscheint")
        .extracting(Task::getId)
        .contains(TASK_EXMEMBER_LEFT_ID);
    assertThat(repo.countArchiveLeft(USER_B_REF, List.of(-1L), List.of(-1L), T0))
        .as("left-Zaehler: nur {ExMemberLeft}")
        .isEqualTo(1L);

    final List<Task> all =
        repo.findArchiveAllPage(
            USER_B_REF,
            List.of(-1L),
            List.of(-1L),
            STATUS_DONE,
            STATUS_CANCELLED,
            T0,
            CURSOR_LAST_ACTIVITY,
            CURSOR_EXT_ID,
            50);
    assertThat(all)
        .as("all: weder fremd-done noch fremd-left erscheinen")
        .extracting(Task::getId)
        .doesNotContain(TASK_FOREIGN_USER_TENANT_DONE_ID, TASK_FOREIGN_USER_TENANT_LEFT_ID);
    assertThat(
            repo.countArchiveAll(
                USER_B_REF, List.of(-1L), List.of(-1L), STATUS_DONE, STATUS_CANCELLED, T0))
        .as("all-Zaehler: nur {ExMemberLeft, MemberDone}")
        .isEqualTo(2L);
  }

  // ---- Intake #170, Review R1: Archivsuche, Stummschaltung, Archivleser --------------------

  @Test
  @DisplayName(
      "Intake170_findArchiveSearchPage_wertet_state_mit_fremdem_user_tenant_nicht_als_eigenen")
  void findArchiveSearchPage_wertet_state_mit_fremdem_user_tenant_nicht_als_eigenen(
      @Autowired TaskKeysetQueryRepository repo) {
    // Der Suchbegriff trifft alle vier Seed-Titel; nur die Zeilen mit eigenem USER_TENANT_ID
    // duerfen die Sichtbarkeit des Archivs begruenden.
    final List<Task> done = searchArchive(repo, 1, 0);
    assertThat(done)
        .as("done-Zweig: State mit fremdem USER_TENANT_ID zaehlt auch bei Treffer nicht")
        .extracting(Task::getId)
        .doesNotContain(TASK_SEARCH_FOREIGN_DONE_ID);
    assertThat(done)
        .as("done-Zweig, Gegenprobe: eigene State-Zeile mit demselben Begriff erscheint")
        .extracting(Task::getId)
        .containsExactly(TASK_SEARCH_OWN_DONE_ID);

    final List<Task> left = searchArchive(repo, 0, 1);
    assertThat(left)
        .as("left-Zweig: Abmeldung mit fremdem USER_TENANT_ID zaehlt auch bei Treffer nicht")
        .extracting(Task::getId)
        .doesNotContain(TASK_SEARCH_FOREIGN_LEFT_ID);
    assertThat(left)
        .as("left-Zweig, Gegenprobe: eigene Abmeldung mit demselben Begriff erscheint")
        .extracting(Task::getId)
        .containsExactly(TASK_SEARCH_OWN_LEFT_ID);

    assertThat(searchArchive(repo, 1, 1))
        .as("beide Zweige: nur die Aufgaben mit eigener State-Zeile erscheinen")
        .extracting(Task::getId)
        .containsExactlyInAnyOrder(TASK_SEARCH_OWN_DONE_ID, TASK_SEARCH_OWN_LEFT_ID);
  }

  @Test
  @DisplayName(
      "Intake170_findMutedByTaskId_liefert_nur_stumme_state_zeilen_des_eigenen_user_tenants")
  void findMutedByTaskId_liefert_nur_stumme_state_zeilen_des_eigenen_user_tenants(
      @Autowired TaskUserStateQueryRepository repo) {
    // USER_B_REF hat eine eigene, nicht stumme und eine fremde, stumme Zeile; USER_C_REF hat eine
    // eigene, stumme Zeile. Ohne USER_TENANT_ID-Bindung lieferte die Query beide stummen Zeilen.
    assertThat(repo.findMutedByTaskId(TASK_MUTED_ID))
        .as("nur die stumme Zeile mit eigenem USER_TENANT_ID, nicht die fremde stumme Zeile")
        .singleElement()
        .satisfies(
            s -> {
              assertThat(s.getId()).isEqualTo(591162L);
              assertThat(s.getUserRef()).isEqualTo(USER_C_REF);
              assertThat(s.getUserTenantId()).isEqualTo(TENANT_ID);
              assertThat(s.isMuted()).isTrue();
            });
  }

  @Test
  @DisplayName("Intake170_findArchiveReadersByTaskId_ignoriert_abmeldung_mit_fremdem_user_tenant")
  void findArchiveReadersByTaskId_ignoriert_abmeldung_mit_fremdem_user_tenant(
      @Autowired TaskParticipantQueryRepository repo) {
    // Beide Personen sind aktive, nicht ausgetretene Participants mit abgemeldetem State. Nur die
    // Abmeldung in der Zeile mit eigenem USER_TENANT_ID macht die Person zum Archivleser.
    assertThat(repo.findArchiveReadersByTaskId(TASK_ARCHIVE_READERS_ID))
        .as("Archivleser: nur USER_C_REF (eigene Abmeldung), nicht USER_B_REF (fremde Abmeldung)")
        .extracting(TaskParticipant::getParticipantRef)
        .containsExactly(USER_C_REF);
  }

  // ---- Hilfsmethoden -----------------------------------------------------------------------

  /**
   * Ruft die Archivsuche fuer {@code USER_C_REF} mit dem Suchmuster der Seeds auf (erste Seite,
   * Wasserzeichen {@code T0}).
   *
   * @param includeDone 1 = Zweig "erledigt" aktiv, sonst 0
   * @param includeLeft 1 = Zweig "verlassen" aktiv, sonst 0
   */
  private static List<Task> searchArchive(
      final TaskKeysetQueryRepository repo, final int includeDone, final int includeLeft) {
    return repo.findArchiveSearchPage(
        USER_C_REF,
        List.of(-1L),
        List.of(-1L),
        STATUS_DONE,
        STATUS_CANCELLED,
        includeDone,
        includeLeft,
        ARCHIVE_SEARCH_PATTERN,
        List.of(0L),
        List.of("-1:-1"),
        T0,
        CURSOR_LAST_ACTIVITY,
        CURSOR_EXT_ID,
        50);
  }

  private static void seedFirmaIfAbsent(
      final JdbcTemplate jt, final long id, final UUID externalId) {
    jt.update(
        "IF NOT EXISTS (SELECT 1 FROM [dbo].[PROD_FIRMA] WHERE ID = ?) "
            + "INSERT INTO [dbo].[PROD_FIRMA] "
            + "(ID, ENTITY_STATUS, EXTERNALID, VERSION, TENANT_ID, GUELTIG_VON) "
            + "VALUES (?, 'ACTIVE', ?, 1, ?, CAST(GETDATE() AS DATE))",
        id,
        id,
        externalId,
        id);
  }

  private static void insertTask(
      final JdbcTemplate jt,
      final long id,
      final UUID externalId,
      final long tenantId,
      final long statusId,
      final LocalDateTime lastActivityAt,
      final String title) {
    jt.update(
        "IF NOT EXISTS (SELECT 1 FROM [dbo].[TASK] WHERE ID = ?) "
            + "INSERT INTO [dbo].[TASK] "
            + "(ID, ENTITY_STATUS, EXTERNALID, VERSION, TENANT_ID, TITLE, TASK_STATUS_ID, "
            + " PRIORITY_ID, DIRECTION_ID, ORIGIN_TENANT_ID, LAST_ACTIVITY_AT, COMMENT_COUNT, "
            + " ANGELEGT_VON, ANGELEGT_AM) "
            + "VALUES (?, 'ACTIVE', ?, 1, ?, ?, ?, ?, ?, ?, ?, 0, 'it-seed', GETDATE())",
        id,
        id,
        externalId,
        tenantId,
        title,
        statusId,
        PRIORITY_LOW,
        DIRECTION_BRASI_CUSTOMER,
        tenantId,
        lastActivityAt);
  }

  /**
   * Fuegt einen TASK_USER_STATE-Eintrag ein.
   *
   * @param unsubscribedAt null = aktiv (abonniert); Wert = Abmeldezeitpunkt
   * @param angelegtAm Beitrittszeitpunkt (ANGELEGT_AM)
   */
  private static void insertUserState(
      final JdbcTemplate jt,
      final long id,
      final long taskId,
      final long tenantId,
      final UUID userRef,
      final LocalDateTime unsubscribedAt,
      final LocalDateTime angelegtAm) {
    insertUserStateWithUserTenant(
        jt, id, taskId, tenantId, userRef, tenantId, unsubscribedAt, angelegtAm);
  }

  /**
   * Fuegt einen TASK_USER_STATE-Eintrag mit eigenem {@code USER_TENANT_ID} ein (Intake #170): die
   * Zeile liegt im Mandanten {@code tenantId}, der Benutzer-Mandant kann davon abweichen. Der
   * Unique-Index (TASK_ID, USER_TENANT_ID, USER_REF) erlaubt dieselbe Person mit verschiedenen
   * {@code USER_TENANT_ID} auf derselben Aufgabe.
   *
   * @param userTenantId Wert fuer {@code USER_TENANT_ID}
   * @param unsubscribedAt null = aktiv (abonniert); Wert = Abmeldezeitpunkt
   * @param angelegtAm Beitrittszeitpunkt (ANGELEGT_AM)
   */
  private static void insertUserStateWithUserTenant(
      final JdbcTemplate jt,
      final long id,
      final long taskId,
      final long tenantId,
      final UUID userRef,
      final long userTenantId,
      final LocalDateTime unsubscribedAt,
      final LocalDateTime angelegtAm) {
    jt.update(
        "IF NOT EXISTS (SELECT 1 FROM [dbo].[TASK_USER_STATE] WHERE ID = ?) "
            + "INSERT INTO [dbo].[TASK_USER_STATE] "
            + "(ID, ENTITY_STATUS, EXTERNALID, VERSION, TENANT_ID, TASK_ID, USER_REF, "
            + " USER_TENANT_ID, IS_PINNED, IS_FLAGGED, IS_MUTED, UNSUBSCRIBED_AT, "
            + " ANGELEGT_VON, ANGELEGT_AM) "
            + "VALUES (?, 'ACTIVE', NEWID(), 1, ?, ?, ?, ?, 0, 0, 0, ?, 'it-seed', ?)",
        id,
        id,
        tenantId,
        taskId,
        userRef,
        userTenantId,
        unsubscribedAt,
        angelegtAm);
  }

  /** Schaltet eine bestehende TASK_USER_STATE-Zeile stumm ({@code IS_MUTED = 1}). */
  private static void muteUserState(final JdbcTemplate jt, final long id) {
    jt.update("UPDATE [dbo].[TASK_USER_STATE] SET IS_MUTED = 1 WHERE ID = ?", id);
  }

  /** Aktiver PERSON-Participant (EXIT_KIND NULL) = WRITE-/READ-Member. */
  private static void insertActiveParticipant(
      final JdbcTemplate jt,
      final long id,
      final long taskId,
      final long tenantId,
      final UUID participantRef,
      final long participantTenantId,
      final LocalDateTime angelegtAm) {
    jt.update(
        "IF NOT EXISTS (SELECT 1 FROM [dbo].[TASK_PARTICIPANT] WHERE ID = ?) "
            + "INSERT INTO [dbo].[TASK_PARTICIPANT] "
            + "(ID, ENTITY_STATUS, EXTERNALID, VERSION, TENANT_ID, TASK_ID, PARTICIPANT_REF, "
            + " PARTICIPANT_KIND, PARTICIPANT_TENANT_ID, CREATOR_FLAG, ASSIGNEE_FLAG, "
            + " PARTICIPANT_FLAG, EXIT_KIND, EXIT_AT, ANGELEGT_VON, ANGELEGT_AM) "
            + "VALUES (?, 'ACTIVE', NEWID(), 1, ?, ?, ?, 'PERSON', ?, 0, 1, 1, NULL, NULL, "
            + " 'it-seed', ?)",
        id,
        id,
        tenantId,
        taskId,
        participantRef,
        participantTenantId,
        angelegtAm);
  }

  /** Ausgetretener PERSON-Participant (EXIT_KIND HANDOVER) = READ-Member, KEIN WRITE-Member. */
  private static void insertExitedParticipant(
      final JdbcTemplate jt,
      final long id,
      final long taskId,
      final long tenantId,
      final UUID participantRef,
      final long participantTenantId,
      final LocalDateTime exitAt,
      final LocalDateTime angelegtAm) {
    jt.update(
        "IF NOT EXISTS (SELECT 1 FROM [dbo].[TASK_PARTICIPANT] WHERE ID = ?) "
            + "INSERT INTO [dbo].[TASK_PARTICIPANT] "
            + "(ID, ENTITY_STATUS, EXTERNALID, VERSION, TENANT_ID, TASK_ID, PARTICIPANT_REF, "
            + " PARTICIPANT_KIND, PARTICIPANT_TENANT_ID, CREATOR_FLAG, ASSIGNEE_FLAG, "
            + " PARTICIPANT_FLAG, EXIT_KIND, EXIT_AT, ANGELEGT_VON, ANGELEGT_AM) "
            + "VALUES (?, 'ACTIVE', NEWID(), 1, ?, ?, ?, 'PERSON', ?, 0, 0, 1, 'HANDOVER', ?, "
            + " 'it-seed', ?)",
        id,
        id,
        tenantId,
        taskId,
        participantRef,
        participantTenantId,
        exitAt,
        angelegtAm);
  }

  // ---- IT-Konfigurations-Context --------------------------------------------------------

  @SpringBootConfiguration
  @AutoConfigurationPackage(
      basePackages = {
        "de.brasi.nova.taskmanagement.entity",
        "de.brasi.nova.taskmanagement.repository",
        "de.brasi.nova.taskmanagement.refentity",
      })
  @EnableTransactionManagement
  @EnableNovaRepositories(
      basePackages = {
        "de.brasi.nova.taskmanagement.entity",
        "de.brasi.nova.taskmanagement.repository",
        "de.brasi.nova.taskmanagement.refentity",
      })
  @ImportAutoConfiguration({
    DataSourceAutoConfiguration.class,
    DataSourceTransactionManagerAutoConfiguration.class,
    JdbcTemplateAutoConfiguration.class,
    FlywayAutoConfiguration.class,
    KsfPersistenceAutoConfiguration.class,
    KsfIntegrationAutoConfiguration.class,
    AopAutoConfiguration.class,
  })
  static class ItConfig {

    @Bean
    AuditorProvider testAuditorProvider() {
      return () -> "keyset-membership-leak-it";
    }
  }
}
