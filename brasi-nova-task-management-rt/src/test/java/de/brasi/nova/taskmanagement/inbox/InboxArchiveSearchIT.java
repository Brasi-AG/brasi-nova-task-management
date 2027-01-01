package de.brasi.nova.taskmanagement.inbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariDataSource;
import de.brasi.nova.taskmanagement.push.NoOpInboxSignalConfig;
import de.brasi.nova.taskmanagement.push.NoOpNotificationPushConfig;
import de.brasi.nova.taskmanagement.security.SecurityContextUserAccessor;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItDb;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItEnabled;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItEnv;
import de.brasi.nova.taskmanagement.security.it.WhoAmIProbeController;
import io.jsonwebtoken.Jwts;
import io.keel.framework.api.security.AuditorProvider;
import io.keel.framework.integration.autoconfigure.KsfIntegrationAutoConfiguration;
import io.keel.framework.persistence.autoconfigure.KsfPersistenceAutoConfiguration;
import io.keel.framework.persistence.factory.EnableNovaRepositories;
import io.keel.framework.security.KsfSecurityAutoConfiguration;
import io.keel.framework.security.web.KsfWebSecurityAutoConfiguration;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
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
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityFilterAutoConfiguration;
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.error.ErrorMvcAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.context.WebApplicationContext;

/**
 * Integration-Test fuer {@code GET /api/v1/tasks/archive/search} (Intake #149) gegen echtes MSSQL
 * (Wegwerf-DB), Nachbar von {@link InboxSnapshotControllerIT} mit demselben Kontext-Aufbau.
 *
 * <p>Beweist: Treffer ueber Titel, Beschreibung, Tag-Bezeichnung und Anzeigename aktiver Teilnehmer
 * (case-insensitiv), auch fremder Teilnehmer aus einer anderen Firma X (Name aus dem Benutzerstamm
 * von X; ausgetretene fremde Teilnehmer treffen nicht, ausgenommen der Ersteller ({@code
 * CREATOR_FLAG = 1}), auch ein ausgetretener fremder Ersteller trifft ueber seinen Namen; in beiden
 * Suchzweigen ({@code OWN_MATCH} und {@code FOREIGN_MATCH}) zaehlt eine Zeile mit der UUID des
 * Anfragers aus einer anderen Firma als seinem Kontext-Mandanten nicht); jede Aufgabe hoechstens
 * einmal; {@code %}, {@code _} und {@code [} werden woertlich gesucht; nur eigene Archivaufgaben
 * (Mitgliedschaft hart, keine aktiven, keine fremden, kein verwaister State); Filter {@code
 * done}/{@code left}/{@code all}; Paging ueber den Cursor ohne Luecke und Dublette; 410 nach
 * Generation-Bump; 400/401 bei ungueltiger Eingabe bzw. ohne Anmeldung.
 *
 * <p>Uebersprungen, wenn kein MSSQL-Zugang konfiguriert ist ({@link RefSchemaItEnabled}).
 */
@SpringBootTest(
    classes = InboxArchiveSearchIT.ItConfig.class,
    webEnvironment = SpringBootTest.WebEnvironment.MOCK,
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
      "ksf.web-security.enabled=true",
      "ksf.web-security.filter-chain.enabled=true",
      "ksf.web-security.principal.profile-claim.enabled=true",
      "ksf.web-security.tenant.context-binding=FILTER",
      "ksf.web-security.tenant.binding.source=JWT",
      "ksf.web-security.tenant.binding.required=false",
      "ksf.web-security.tenant.entity-class=de.brasi.nova.taskmanagement.refentity.Firm",
      "ksf.security.jwt.enabled=true",
      "ksf.module-registration.enabled=false",
    })
@RefSchemaItEnabled
@Execution(ExecutionMode.SAME_THREAD)
class InboxArchiveSearchIT {

  private static final String TEST_KID = "archive-search-it-key";
  private static final String SEARCH_URL = "/api/v1/tasks/archive/search";

  /** Mandant (eigener Block 540, eigene Wegwerf-DB). */
  private static final long TENANT_ID = 540L;

  private static final UUID TENANT_UUID = UUID.randomUUID();

  /** Suchender Benutzer. */
  private static final UUID USER_S_REF = UUID.randomUUID();

  private static final String USER_S_LOGIN = "user-s-search@brasi.de";
  private static final long USER_S_DB_ID = 541L;

  /** Mitbeteiligte mit eindeutigem Anzeigenamen (Treffer ueber Teilnehmername). */
  private static final UUID USER_M_REF = UUID.randomUUID();

  private static final String USER_M_LOGIN = "user-m-search@brasi.de";
  private static final long USER_M_DB_ID = 542L;

  /** Ausgetretener Teilnehmer (Name darf NICHT treffen). */
  private static final UUID USER_E_REF = UUID.randomUUID();

  private static final String USER_E_LOGIN = "user-e-search@brasi.de";
  private static final long USER_E_DB_ID = 543L;

  /** Fremder Benutzer (seine Aufgaben sind fuer S unsichtbar). */
  private static final UUID USER_X_REF = UUID.randomUUID();

  private static final String USER_X_LOGIN = "user-x-search@brasi.de";
  private static final long USER_X_DB_ID = 544L;

  /** Nutzer fuer Paging + 410 (isolierte Generation). */
  private static final UUID USER_P_REF = UUID.randomUUID();

  private static final String USER_P_LOGIN = "user-p-search@brasi.de";
  private static final long USER_P_DB_ID = 545L;

  /** Intake #166: Ersteller der beiden Querschnitt-Aufgaben (aktiver Leser, Akteur). */
  private static final UUID USER_C166_REF = UUID.randomUUID();

  private static final String USER_C166_LOGIN = "user-c166-search@brasi.de";

  /** Intake #166: ausgetretener Archivleser der beiden Querschnitt-Aufgaben. */
  private static final UUID USER_R166_REF = UUID.randomUUID();

  private static final String USER_R166_LOGIN = "user-r166-search@brasi.de";

  /** Intake #166: Assignee mit eindeutigem Namen (Treffer ueber den Teilnehmernamen). */
  private static final UUID USER_P166_REF = UUID.randomUUID();

  /** Intake #166: neu aufzunehmende Person. */
  private static final UUID USER_Q166_REF = UUID.randomUUID();

  /** Intake #166: erledigte Aufgaben, die fuer C und R ueber Titel und Namen von P treffen. */
  private static final UUID T166_A = UUID.randomUUID();

  private static final UUID T166_B = UUID.randomUUID();

  /** Fremde Firma X: ihre Personen nehmen als fremde Teilnehmer an Aufgaben von D teil. */
  private static final long TENANT_X_ID = 560L;

  private static final UUID TENANT_X_UUID = UUID.randomUUID();

  /** Aktiver fremder Teilnehmer aus X (Name nur im Benutzerstamm von X). */
  private static final UUID USER_XA_REF = UUID.randomUUID();

  /** Ausgetretener fremder Teilnehmer aus X (kein Ersteller). */
  private static final UUID USER_XE_REF = UUID.randomUUID();

  /** Teilnehmer aus X mit Stammzeile in D und einem zusaetzlichen Firmenpaar. */
  private static final UUID USER_XD_REF = UUID.randomUUID();

  /** Anfrager F in D, dessen UUID zusaetzlich als fremde Zeile aus X an seiner Aufgabe haengt. */
  private static final UUID USER_F_REF = UUID.randomUUID();

  private static final String USER_F_LOGIN = "user-f-search@brasi.de";

  /** Erledigte Aufgaben von D mit fremden Teilnehmern aus X. */
  private static final UUID T_X_ACTIVE = UUID.randomUUID();

  private static final UUID T_X_EXITED = UUID.randomUUID();
  private static final UUID T_X_SAME_UUID = UUID.randomUUID();
  private static final UUID T_X_REQUESTER = UUID.randomUUID();

  /** Dritte Firma Y: traegt eine Teilnehmerzeile mit der UUID des Anfragers K aus X. */
  private static final long TENANT_Y_ID = 561L;

  private static final UUID TENANT_Y_UUID = UUID.randomUUID();

  /**
   * Anfrager K im Kontext-Mandanten X, fremder Teilnehmer an einer Aufgabe von D (Suche laeuft im
   * fremden Zweig); seine Stammzeile steht in X und sein zusaetzliches Firmenpaar in Y.
   */
  private static final UUID USER_K_REF = UUID.randomUUID();

  private static final String USER_K_LOGIN = "user-k-search@brasi.de";

  /** Ersteller in D der Aufgabe {@link #T_D_FOREIGN_BRANCH} (echter Mitteilnehmer fuer K). */
  private static final UUID USER_DG_REF = UUID.randomUUID();

  /** Aufgabe von D, die K nur ueber den fremden Zweig sieht (Beziehung D-X beendet). */
  private static final UUID T_D_FOREIGN_BRANCH = UUID.randomUUID();

  /** Nur die dritte Firmenzeile ist aktiv; die eigene Beteiligung des Anfragers ist beendet. */
  private static final UUID T_D_THIRD_FIRM_ONLY = UUID.randomUUID();

  private static final UUID T_OWN_FOREIGN_FIRM_ONLY = UUID.randomUUID();

  /**
   * ID-Block: Aufgaben +1..+14 und +300.., Ersteller-Zeilen von S +100+n, States +200+n, weitere
   * Teilnehmer +600+n, Paging +400../+500.., Tags +900.., Zuordnungen +950...
   */
  private static final long ID_BASE = 5400L;

  private static final KeyPair RSA_KEY_PAIR;

  static {
    try {
      final KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
      gen.initialize(2048);
      RSA_KEY_PAIR = gen.generateKeyPair();
    } catch (NoSuchAlgorithmException e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  private static HikariDataSource master;
  private static String dbName;
  private static Path pemTempFile;

  // Aufgaben-UUIDs (Seed einmal je Klasse, alle Tests lesen nur).
  private static final UUID T_TITLE = UUID.randomUUID();
  private static final UUID T_DESC = UUID.randomUUID();
  private static final UUID T_TAG = UUID.randomUUID();
  private static final UUID T_TAG_INACTIVE = UUID.randomUUID();
  private static final UUID T_NAME = UUID.randomUUID();
  private static final UUID T_NAME_EXITED = UUID.randomUUID();
  private static final UUID T_DUP = UUID.randomUUID();
  private static final UUID T_ESC = UUID.randomUUID();
  private static final UUID T_ESC_DECOY = UUID.randomUUID();
  private static final UUID T_FOREIGN = UUID.randomUUID();
  private static final UUID T_ACTIVE = UUID.randomUUID();
  private static final UUID T_ORPHAN = UUID.randomUUID();
  private static final UUID T_LEFT_UNSUB = UUID.randomUUID();
  private static final UUID T_LEFT_EXIT = UUID.randomUUID();
  private static final UUID T_REN_1 = UUID.randomUUID();
  private static final UUID T_REN_2 = UUID.randomUUID();
  private static final UUID T_REN_3 = UUID.randomUUID();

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

    final String pemContent = toPem(RSA_KEY_PAIR.getPublic().getEncoded());
    try {
      pemTempFile = Files.createTempFile("archive-search-it-jwk-", ".pem");
      Files.writeString(pemTempFile, pemContent, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new RuntimeException("Konnte temporaere PEM-Datei nicht erstellen.", e);
    }
    registry.add("ksf.security.jwt.jwk.default-kid", () -> TEST_KID);
    registry.add("ksf.security.jwt.jwk.keys[0].kid", () -> TEST_KID);
    registry.add(
        "ksf.security.jwt.jwk.keys[0].public-pem", () -> "file:" + pemTempFile.toAbsolutePath());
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
      if (pemTempFile != null) {
        try {
          Files.deleteIfExists(pemTempFile);
        } catch (IOException ignored) {
          // Cleanup best-effort
        }
      }
    }
  }

  @Autowired private WebApplicationContext webApplicationContext;
  @Autowired private JdbcTemplate jdbcTemplate;

  /**
   * Seed einmal je Klasse. Jede Aufgabe traegt genau die Eigenschaft, ueber die sie gefunden werden
   * soll; die Suchbegriffe ueberschneiden sich nicht, ausser wo der Test es verlangt.
   */
  @BeforeAll
  static void seed(@Autowired final JdbcTemplate jt) {
    seedFirmaIfAbsent(jt, TENANT_ID, TENANT_UUID);
    seedBenutzer(jt, USER_S_DB_ID, USER_S_REF, USER_S_LOGIN, "Sabine Suchende");
    seedBenutzer(jt, USER_M_DB_ID, USER_M_REF, USER_M_LOGIN, "Mara Mustermann");
    seedBenutzer(jt, USER_E_DB_ID, USER_E_REF, USER_E_LOGIN, "Egon Ehemaliger");
    seedBenutzer(jt, USER_X_DB_ID, USER_X_REF, USER_X_LOGIN, "Xaver Fremd");
    seedBenutzer(jt, USER_P_DB_ID, USER_P_REF, USER_P_LOGIN, "Paul Pager");

    final long open = dicId(jt, "DIC_TASK_STATUS", "OPEN");
    final long done = dicId(jt, "DIC_TASK_STATUS", "DONE");
    final long cancelled = dicId(jt, "DIC_TASK_STATUS", "CANCELLED");
    final LocalDateTime base = LocalDateTime.now().minusHours(2);

    // Titel (gemischte Gross-/Kleinschreibung beweist case-insensitiv).
    archivedFor(jt, 1, T_TITLE, done, base.plusMinutes(1), "QUARTALSBERICHT erstellen", null);
    // Beschreibung.
    archivedFor(jt, 2, T_DESC, done, base.plusMinutes(2), "Inventur", "Abgleich in Halle Sieben");
    // Tag ueber aktive Zuordnung; Tag-Katalogeintrag selbst darf deaktiviert sein.
    archivedFor(jt, 3, T_TAG, cancelled, base.plusMinutes(3), "Tagtraeger", null);
    seedTag(jt, ID_BASE + 900, "Steuerpruefung", "DEACTIVE");
    seedTagAssignment(jt, ID_BASE + 950, ID_BASE + 3, ID_BASE + 900, "ACTIVE");
    // Deaktivierte Zuordnung trifft NICHT.
    archivedFor(jt, 4, T_TAG_INACTIVE, done, base.plusMinutes(4), "Ohne Tag", null);
    seedTag(jt, ID_BASE + 901, "Steuerakte", "ACTIVE");
    seedTagAssignment(jt, ID_BASE + 951, ID_BASE + 4, ID_BASE + 901, "DEACTIVE");
    // Teilnehmername (Assignee M, aktiv).
    archivedFor(jt, 5, T_NAME, done, base.plusMinutes(5), "Namenstreffer", null);
    seedParticipant(jt, ID_BASE + 605, ID_BASE + 5, USER_M_REF, false, true, false, null);
    // Ausgetretener Teilnehmer E (kein Ersteller) trifft NICHT.
    archivedFor(jt, 6, T_NAME_EXITED, done, base.plusMinutes(6), "Exittreffer", null);
    seedParticipant(jt, ID_BASE + 606, ID_BASE + 6, USER_E_REF, false, true, true, "UNSUBSCRIBED");
    // Mehrfachtreffer (Titel + Beschreibung + zwei Tags + Name) -> genau EIN Item.
    archivedFor(jt, 7, T_DUP, done, base.plusMinutes(7), "Alpha Titel", "Alpha Beschreibung");
    seedTag(jt, ID_BASE + 902, "Alpha-Eins", "ACTIVE");
    seedTag(jt, ID_BASE + 903, "Alpha-Zwei", "ACTIVE");
    seedTagAssignment(jt, ID_BASE + 952, ID_BASE + 7, ID_BASE + 902, "ACTIVE");
    seedTagAssignment(jt, ID_BASE + 953, ID_BASE + 7, ID_BASE + 903, "ACTIVE");
    seedBenutzer(jt, ID_BASE + 800, UUID.randomUUID(), "alpha1@brasi.de", "Alpha Eins");
    // Escaping: Treffer nur mit woertlichem %, _ und [.
    archivedFor(jt, 8, T_ESC, done, base.plusMinutes(8), "Rabatt 50% auf Lager_A [neu]", null);
    archivedFor(jt, 9, T_ESC_DECOY, done, base.plusMinutes(9), "Rabatt 500 auf LagerXA neu", null);
    // Sichtbarkeit: fremde Aufgabe (S nicht Mitglied).
    seedTask(
        jt, ID_BASE + 10, T_FOREIGN, done, base.plusMinutes(10), "Quartalsbericht fremd", null);
    seedParticipant(jt, ID_BASE + 110, ID_BASE + 10, USER_X_REF, true, true, true, null);
    seedUserState(jt, ID_BASE + 210, ID_BASE + 10, USER_X_REF, null);
    // Sichtbarkeit: aktive (OPEN) Aufgabe von S ist nicht im Archiv.
    archivedFor(jt, 11, T_ACTIVE, open, base.plusMinutes(11), "Quartalsbericht offen", null);
    // Sichtbarkeit: verwaister State ohne Teilnehmerzeile.
    seedTask(jt, ID_BASE + 12, T_ORPHAN, done, base.plusMinutes(12), "Quartal verwaist", null);
    seedUserState(jt, ID_BASE + 212, ID_BASE + 12, USER_S_REF, null);
    // left ueber UNSUBSCRIBED_AT (Status OPEN).
    seedTask(
        jt, ID_BASE + 13, T_LEFT_UNSUB, open, base.plusMinutes(13), "Quartal abgemeldet", null);
    seedParticipant(jt, ID_BASE + 113, ID_BASE + 13, USER_S_REF, true, true, true, null);
    seedUserState(jt, ID_BASE + 213, ID_BASE + 13, USER_S_REF, base.plusMinutes(30));
    // left ueber EXIT_KIND der Teilnehmerzeile (Status OPEN).
    seedTask(jt, ID_BASE + 14, T_LEFT_EXIT, open, base.plusMinutes(14), "Quartal uebergeben", null);
    seedParticipant(jt, ID_BASE + 114, ID_BASE + 14, USER_S_REF, false, true, true, "HANDOVER");
    seedUserState(jt, ID_BASE + 214, ID_BASE + 14, USER_S_REF, null);

    // Live-Stand der Tag-Namen: T_REN_1 und T_REN_3 tragen "Kobalt", T_REN_2 "Neutral".
    archivedFor(jt, 20, T_REN_1, done, base.plusMinutes(22), "Ren eins", null);
    archivedFor(jt, 21, T_REN_2, done, base.plusMinutes(21), "Ren zwei", null);
    archivedFor(jt, 22, T_REN_3, done, base.plusMinutes(20), "Ren drei", null);
    seedTag(jt, ID_BASE + 910, "Kobalt", "ACTIVE");
    seedTag(jt, ID_BASE + 911, "Neutral", "ACTIVE");
    seedTagAssignment(jt, ID_BASE + 960, ID_BASE + 20, ID_BASE + 910, "ACTIVE");
    seedTagAssignment(jt, ID_BASE + 961, ID_BASE + 21, ID_BASE + 911, "ACTIVE");
    seedTagAssignment(jt, ID_BASE + 962, ID_BASE + 22, ID_BASE + 910, "ACTIVE");

    // Paging-Satz fuer P: fuenf erledigte "Serie"-Aufgaben.
    for (int i = 0; i < 5; i++) {
      final long taskId = ID_BASE + 300 + i;
      seedTask(jt, taskId, UUID.randomUUID(), done, base.plusMinutes(40 + i), "Serie " + i, null);
      seedParticipant(jt, ID_BASE + 400 + i, taskId, USER_P_REF, true, true, true, null);
      seedUserState(jt, ID_BASE + 500 + i, taskId, USER_P_REF, null);
    }

    // Intake #166: zwei erledigte Querschnitt-Aufgaben mit Ersteller C (aktiv), Assignee P (Name
    // Pia Querfeld) und dem ausgetretenen Archivleser R.
    seedBenutzer(jt, 546L, USER_C166_REF, USER_C166_LOGIN, "Carla Querstand");
    seedBenutzer(jt, 547L, USER_R166_REF, USER_R166_LOGIN, "Rolf Rueckblick");
    seedBenutzer(jt, 548L, USER_P166_REF, "user-p166-search@brasi.de", "Pia Querfeld");
    seedBenutzer(jt, 549L, USER_Q166_REF, "user-q166-search@brasi.de", "Quirin Neuling");
    final UUID[] querschnitt = {T166_A, T166_B};
    for (int i = 0; i < querschnitt.length; i++) {
      final long taskId = ID_BASE + 40 + i;
      seedTask(
          jt, taskId, querschnitt[i], done, base.plusMinutes(60 + i), "Querschnitt " + i, null);
      seedParticipant(jt, ID_BASE + 700 + 3 * i, taskId, USER_C166_REF, true, true, true, null);
      seedUserState(jt, ID_BASE + 720 + 3 * i, taskId, USER_C166_REF, null);
      seedParticipant(jt, ID_BASE + 701 + 3 * i, taskId, USER_P166_REF, false, true, true, null);
      seedUserState(jt, ID_BASE + 721 + 3 * i, taskId, USER_P166_REF, null);
      seedParticipant(
          jt, ID_BASE + 702 + 3 * i, taskId, USER_R166_REF, false, false, true, "UNSUBSCRIBED");
      seedUserState(jt, ID_BASE + 722 + 3 * i, taskId, USER_R166_REF, base.plusMinutes(30));
    }

    // Fremde Teilnehmer aus X an erledigten Aufgaben von D (Zeile in D, PARTICIPANT_TENANT_ID = X).
    seedFirmaIfAbsent(jt, TENANT_X_ID, TENANT_X_UUID);
    seedBenutzer(
        jt, 550L, USER_XA_REF, "user-xa-search@brasi.de", "Ximena Auswaertig", TENANT_X_ID);
    seedBenutzer(jt, 551L, USER_XE_REF, "user-xe-search@brasi.de", "Xeno Ausgetreten", TENANT_X_ID);
    // Eine Stammzeile in D; die Beteiligung liegt in X. Ein unbeteiligter Namenssatz trifft nicht.
    seedBenutzer(
        jt, 552L, USER_XD_REF, "user-xd-search@brasi.de", "Xandra Grenzgaengerin", TENANT_ID);
    de.brasi.nova.taskmanagement.personfirm.PersonFirmTestData.seedPair(
        jt, 552L, USER_XD_REF, TENANT_X_ID);
    seedBenutzer(
        jt,
        553L,
        UUID.randomUUID(),
        "unrelated-xd@example.test",
        "Dirk Doppelgaenger",
        TENANT_X_ID);
    // Anfrager F: Stammzeile in D, Paar in X und unbeteiligter Satz als negative Namenskontrolle.
    seedBenutzer(jt, 554L, USER_F_REF, USER_F_LOGIN, "Frieda Fernsucher", TENANT_ID);
    seedBenutzer(
        jt, 555L, UUID.randomUUID(), "unrelated-f@example.test", "Frieda Spiegelname", TENANT_X_ID);
    de.brasi.nova.taskmanagement.personfirm.PersonFirmTestData.seedPair(
        jt, 555L, USER_F_REF, TENANT_X_ID);
    // (a) aktiver fremder Teilnehmer.
    archivedFor(jt, 30, T_X_ACTIVE, done, base.plusMinutes(70), "Fremdname eins", null);
    seedParticipant(
        jt, ID_BASE + 630, ID_BASE + 30, USER_XA_REF, false, true, true, null, TENANT_X_ID);
    // (b) ausgetretener fremder Teilnehmer (kein Ersteller).
    archivedFor(jt, 31, T_X_EXITED, done, base.plusMinutes(71), "Fremdname zwei", null);
    seedParticipant(
        jt,
        ID_BASE + 631,
        ID_BASE + 31,
        USER_XE_REF,
        false,
        true,
        true,
        "UNSUBSCRIBED",
        TENANT_X_ID);
    // (c) fremder Teilnehmer, dessen UUID auch in D einen (anderen) Benutzer hat.
    archivedFor(jt, 32, T_X_SAME_UUID, done, base.plusMinutes(72), "Fremdname drei", null);
    seedParticipant(
        jt, ID_BASE + 632, ID_BASE + 32, USER_XD_REF, false, true, true, null, TENANT_X_ID);
    // (d) Aufgabe von F mit einer fremden Zeile derselben UUID aus X.
    seedTask(jt, ID_BASE + 33, T_X_REQUESTER, done, base.plusMinutes(73), "Fremdname vier", null);
    seedParticipant(jt, ID_BASE + 133, ID_BASE + 33, USER_F_REF, true, true, true, null);
    seedUserState(jt, ID_BASE + 233, ID_BASE + 33, USER_F_REF, null);
    seedParticipant(
        jt, ID_BASE + 633, ID_BASE + 33, USER_F_REF, false, true, true, null, TENANT_X_ID);

    // (e) Fremder Zweig: K sucht im Kontext-Mandanten X nach einer Aufgabe von D. Ohne zulassende
    // Regel ist die Beziehung D-X beendet, D steht in endedOwnerIds; die Aufgabe trifft ueber
    // ENDED (Filter all) und FOREIGN_READ_MEMBER (aktive Zeile von K mit PARTICIPANT_TENANT_ID =
    // X). Dieselbe Aufgabe traegt eine aktive Zeile mit der UUID von K aus der dritten Firma Y.
    seedFirmaIfAbsent(jt, TENANT_Y_ID, TENANT_Y_UUID);
    seedBenutzer(jt, 556L, USER_K_REF, USER_K_LOGIN, "Konrad Kontextsucher", TENANT_X_ID);
    seedBenutzer(
        jt,
        557L,
        UUID.randomUUID(),
        "unrelated-k@example.test",
        "Konrad Drittfirmenname",
        TENANT_Y_ID);
    de.brasi.nova.taskmanagement.personfirm.PersonFirmTestData.seedPair(
        jt, 557L, USER_K_REF, TENANT_Y_ID);
    seedBenutzer(jt, 558L, USER_DG_REF, "user-dg-search@brasi.de", "Gundula Mitwirkend", TENANT_ID);
    seedTask(jt, ID_BASE + 34, T_D_FOREIGN_BRANCH, done, base.plusMinutes(74), "Zweigprobe", null);
    seedParticipant(jt, ID_BASE + 134, ID_BASE + 34, USER_DG_REF, true, true, true, null);
    seedUserState(jt, ID_BASE + 234, ID_BASE + 34, USER_DG_REF, null);
    seedParticipant(
        jt, ID_BASE + 634, ID_BASE + 34, USER_K_REF, false, false, true, null, TENANT_X_ID);
    seedParticipant(
        jt, ID_BASE + 635, ID_BASE + 34, USER_K_REF, false, true, true, null, TENANT_Y_ID);

    // Mit eindeutiger Stammzeile unterscheiden sich die Namen nicht mehr je Firmenzeile.
    // Deshalb fuer beide Suchzweige ein sichtbarer Fall mit beendeter eigener Beteiligung:
    // Die aktive dritte Firmenzeile darf den Namen des Anfragers nicht zum Treffer machen.
    seedTask(
        jt, ID_BASE + 35, T_D_THIRD_FIRM_ONLY, done, base.plusMinutes(75), "Drittzweigprobe", null);
    seedParticipant(jt, ID_BASE + 135, ID_BASE + 35, USER_X_REF, true, true, true, null);
    seedParticipant(
        jt,
        ID_BASE + 636,
        ID_BASE + 35,
        USER_K_REF,
        false,
        false,
        true,
        "UNSUBSCRIBED",
        TENANT_X_ID);
    seedParticipant(
        jt, ID_BASE + 637, ID_BASE + 35, USER_K_REF, false, true, true, null, TENANT_Y_ID);
    seedTask(
        jt,
        ID_BASE + 36,
        T_OWN_FOREIGN_FIRM_ONLY,
        done,
        base.plusMinutes(76),
        "Eigenzweigprobe",
        null);
    seedParticipant(jt, ID_BASE + 136, ID_BASE + 36, USER_X_REF, true, true, true, null);
    seedParticipant(
        jt, ID_BASE + 638, ID_BASE + 36, USER_F_REF, false, false, true, "UNSUBSCRIBED");
    seedParticipant(
        jt, ID_BASE + 639, ID_BASE + 36, USER_F_REF, false, true, true, null, TENANT_X_ID);
  }

  /**
   * Fremder Zweig ({@code FOREIGN_MATCH}) mit demselben Anfrager-Filter wie {@code OWN_MATCH} und
   * {@code InboxSnapshotService#addForeignRows}: eine aktive Zeile mit der UUID des Anfragers aus
   * einer dritten Firma Y (nicht sein Kontext-Mandant X) trifft nicht ueber den Stammnamen. Der
   * Name eines echten Mitteilnehmers und der eigene Name bei aktiver eigener Zeile treffen.
   */
  @Test
  @DisplayName("fremder_zweig_ignoriert_anfrager_zeile_aus_dritter_firma")
  void fremder_zweig_ignoriert_anfrager_zeile_aus_dritter_firma() throws Exception {
    final String tokenK = jwt(USER_K_REF, USER_K_LOGIN, TENANT_X_UUID);
    // Kontrolle: die Aufgabe ist fuer K im fremden Zweig sichtbar und trifft ueber Mitteilnehmer.
    assertThat(search(tokenK, "mitwirkend", null)).containsExactly(T_D_FOREIGN_BRANCH.toString());
    assertThat(search(tokenK, "kontextsucher", null))
        .containsExactly(T_D_FOREIGN_BRANCH.toString());
    assertThat(search(tokenK, "Drittzweigprobe", null))
        .containsExactly(T_D_THIRD_FIRM_ONLY.toString());
    // Die Zeile mit der UUID von K aus Y zaehlt nicht.
    assertThat(search(tokenK, "drittfirmenname", null)).isEmpty();
  }

  @Test
  @DisplayName("fremde_teilnehmer_treffen_ueber_den_namen_aus_ihrer_firma")
  void fremde_teilnehmer_treffen_ueber_den_namen_aus_ihrer_firma() throws Exception {
    // (a) Name eines aktiven fremden Teilnehmers aus X trifft die Aufgabe von D.
    assertThat(search(userS(), "auswaertig", null)).containsExactly(T_X_ACTIVE.toString());
    // (b) ausgetretener fremder Teilnehmer (kein Ersteller) trifft nicht; ein ausgetretener
    // Ersteller (auch fremd) trifft weiterhin.
    assertThat(search(userS(), "ausgetreten", null)).isEmpty();
    // (c) der Name kommt aus der Stammzeile in D, obwohl die Beteiligung zu X gehoert.
    assertThat(search(userS(), "grenzgaengerin", null)).containsExactly(T_X_SAME_UUID.toString());
    assertThat(search(userS(), "doppelgaenger", null)).isEmpty();
    // (d) im eigenen Suchzweig zaehlt eine fremde Zeile mit der UUID des Anfragers nicht; seine
    // eigene Zeile schon.
    final String tokenF = jwt(USER_F_REF, USER_F_LOGIN);
    assertThat(search(tokenF, "spiegelname", null)).isEmpty();
    assertThat(search(tokenF, "fernsucher", null)).containsExactly(T_X_REQUESTER.toString());
    assertThat(search(tokenF, "Eigenzweigprobe", null))
        .containsExactly(T_OWN_FOREIGN_FIRM_ONLY.toString());
  }

  @Test
  void archive_name_from_home_firm_survives_revoked_pair_and_inactive_person() throws Exception {
    try {
      jdbcTemplate.update(
          "UPDATE TASK_PERSON_FIRMA SET ENTITY_STATUS = 'DEACTIVE' WHERE PERSON_REF = ?",
          USER_XD_REF.toString());
      jdbcTemplate.update(
          "UPDATE PROD_BENUTZER SET ENTITY_STATUS = 'DEACTIVE' WHERE EXTERNALID = ?",
          USER_XD_REF.toString());
      assertThat(search(userS(), "grenzgaengerin", null)).containsExactly(T_X_SAME_UUID.toString());
      assertThat(search(userS(), "doppelgaenger", null)).isEmpty();
    } finally {
      jdbcTemplate.update(
          "UPDATE TASK_PERSON_FIRMA SET ENTITY_STATUS = 'ACTIVE' WHERE PERSON_REF = ?",
          USER_XD_REF.toString());
      jdbcTemplate.update(
          "UPDATE PROD_BENUTZER SET ENTITY_STATUS = 'ACTIVE' WHERE EXTERNALID = ?",
          USER_XD_REF.toString());
    }
  }

  @Test
  @DisplayName("treffer_ueber_titel_beschreibung_tag_und_teilnehmername")
  void treffer_ueber_titel_beschreibung_tag_und_teilnehmername() throws Exception {
    assertThat(search(userS(), "quartalsBERICHT", null)).containsExactly(T_TITLE.toString());
    assertThat(search(userS(), "halle sieben", null)).containsExactly(T_DESC.toString());
    // Tag-Treffer trotz deaktiviertem Katalog-Tag; deaktivierte Zuordnung trifft nicht.
    assertThat(search(userS(), "steuer", null)).containsExactly(T_TAG.toString());
    // Name des aktiven Assignees trifft; Name des ausgetretenen Teilnehmers trifft nicht.
    assertThat(search(userS(), "mustermann", null)).containsExactly(T_NAME.toString());
    assertThat(search(userS(), "ehemaliger", null)).isEmpty();
  }

  @Test
  void archive_search_keeps_departed_person_names_in_own_and_foreign_branches() throws Exception {
    final String tokenK = jwt(USER_K_REF, USER_K_LOGIN, TENANT_X_UUID);
    for (final String state : List.of("DEACTIVE", "LOGICALDELETED")) {
      try {
        jdbcTemplate.update(
            "UPDATE PROD_BENUTZER SET ENTITY_STATUS = ? WHERE EXTERNALID IN (?, ?, ?)",
            state,
            USER_M_REF.toString(),
            USER_XA_REF.toString(),
            USER_DG_REF.toString());
        assertThat(search(userS(), "mustermann", null)).containsExactly(T_NAME.toString());
        assertThat(search(userS(), "auswaertig", null)).containsExactly(T_X_ACTIVE.toString());
        assertThat(search(tokenK, "mitwirkend", null))
            .containsExactly(T_D_FOREIGN_BRANCH.toString());
        // Der Austritt aus der Aufgabe bleibt fuer Namen weiterhin massgeblich.
        assertThat(search(userS(), "ehemaliger", null)).isEmpty();
      } finally {
        jdbcTemplate.update(
            "UPDATE PROD_BENUTZER SET ENTITY_STATUS = 'ACTIVE' WHERE EXTERNALID IN (?, ?, ?)",
            USER_M_REF.toString(),
            USER_XA_REF.toString(),
            USER_DG_REF.toString());
      }
    }
  }

  @Test
  @DisplayName("mehrfachtreffer_liefert_jede_aufgabe_genau_einmal")
  void mehrfachtreffer_liefert_jede_aufgabe_genau_einmal() throws Exception {
    // Seed: Teilnehmer "Alpha Eins" an der Dup-Aufgabe (dritte Trefferquelle).
    jdbcTemplate.update(
        "IF NOT EXISTS (SELECT 1 FROM [dbo].[TASK_PARTICIPANT] WHERE ID = ?) "
            + "INSERT INTO [dbo].[TASK_PARTICIPANT] "
            + "(ID, ENTITY_STATUS, ANGELEGT_VON, ANGELEGT_AM, EXTERNALID, VERSION, TENANT_ID,"
            + " TASK_ID, PARTICIPANT_REF, PARTICIPANT_KIND, PARTICIPANT_TENANT_ID,"
            + " CREATOR_FLAG, ASSIGNEE_FLAG, PARTICIPANT_FLAG, EXIT_KIND) "
            + "SELECT ?, 'ACTIVE', 'search-it', getdate(), NEWID(), 1, ?, ?, b.EXTERNALID,"
            + " 'PERSON', ?, 0, 0, 1, NULL FROM [dbo].[PROD_BENUTZER] b WHERE b.ID = ?",
        ID_BASE + 607,
        ID_BASE + 607,
        TENANT_ID,
        ID_BASE + 7,
        TENANT_ID,
        ID_BASE + 800);
    assertThat(search(userS(), "alpha", null)).containsExactly(T_DUP.toString());
  }

  @Test
  @DisplayName("prozent_unterstrich_und_klammer_werden_woertlich_gesucht")
  void prozent_unterstrich_und_klammer_werden_woertlich_gesucht() throws Exception {
    assertThat(search(userS(), "50%", null)).containsExactly(T_ESC.toString());
    assertThat(search(userS(), "lager_a", null)).containsExactly(T_ESC.toString());
    assertThat(search(userS(), "[neu]", null)).containsExactly(T_ESC.toString());
    // Gegenprobe: der Lockvogel ist sichtbar und ueber einen eigenen Begriff auffindbar.
    assertThat(search(userS(), "laGERxa", null)).containsExactly(T_ESC_DECOY.toString());
  }

  @Test
  @DisplayName("nur_eigene_archivaufgaben_und_filter_done_left_all")
  void nur_eigene_archivaufgaben_und_filter_done_left_all() throws Exception {
    // all: eigenes Erledigtes + beide left-Wege; NICHT fremd, aktiv oder verwaist.
    assertThat(search(userS(), "quartal", "all"))
        .containsExactly(T_LEFT_EXIT.toString(), T_LEFT_UNSUB.toString(), T_TITLE.toString());
    assertThat(search(userS(), "quartal", null))
        .containsExactly(T_LEFT_EXIT.toString(), T_LEFT_UNSUB.toString(), T_TITLE.toString());
    assertThat(search(userS(), "quartal", "done")).containsExactly(T_TITLE.toString());
    assertThat(search(userS(), "quartal", "left"))
        .containsExactly(T_LEFT_EXIT.toString(), T_LEFT_UNSUB.toString());
    // Der fremde Benutzer findet seine eigene Aufgabe, aber keine von S.
    assertThat(search(jwt(USER_X_REF, USER_X_LOGIN), "quartal", null))
        .containsExactly(T_FOREIGN.toString());
  }

  @Test
  @DisplayName("paging_ueber_cursor_ohne_luecke_und_dublette_dann_410_nach_bump")
  void paging_ueber_cursor_ohne_luecke_und_dublette_dann_410_nach_bump() throws Exception {
    final MockMvc mvc = buildMvc();
    final String token = jwt(USER_P_REF, USER_P_LOGIN);
    final List<String> all = new ArrayList<>();
    String cursor = null;
    int pages = 0;
    String firstCursor = null;
    do {
      final MockHttpServletRequestBuilder request =
          get(SEARCH_URL).queryParam("query", "serie").queryParam("limit", "2");
      if (cursor != null) {
        request.queryParam("cursor", cursor);
      }
      final JsonNode page = getJson(mvc, request, token);
      all.addAll(idsOf(page));
      cursor = page.hasNonNull("nextCursor") ? page.get("nextCursor").asText() : null;
      if (pages == 0) {
        firstCursor = cursor;
        assertThat(page.get("hasMore").asBoolean()).isTrue();
        assertThat(page.hasNonNull("asOf")).isTrue();
      }
      pages++;
    } while (cursor != null && pages < 10);
    assertThat(pages).isEqualTo(3);
    assertThat(all).hasSize(5).doesNotHaveDuplicates();

    // Cursor ist an Suchbegriff und Filter gebunden: gleiche Suche (normalisiert) 200,
    // anderer Begriff oder Filter 400.
    mvc.perform(
            get(SEARCH_URL)
                .queryParam("query", "  SERIE ")
                .queryParam("limit", "2")
                .queryParam("cursor", firstCursor)
                .header("Authorization", "Bearer " + token))
        .andExpect(status().isOk());
    mvc.perform(
            get(SEARCH_URL)
                .queryParam("query", "seri")
                .queryParam("limit", "2")
                .queryParam("cursor", firstCursor)
                .header("Authorization", "Bearer " + token))
        .andExpect(status().isBadRequest());
    mvc.perform(
            get(SEARCH_URL)
                .queryParam("query", "serie")
                .queryParam("filter", "done")
                .queryParam("limit", "2")
                .queryParam("cursor", firstCursor)
                .header("Authorization", "Bearer " + token))
        .andExpect(status().isBadRequest());
    // Ein Archiv-Cursor (4 Token) gilt in der Suche nicht und umgekehrt.
    final JsonNode archivePage =
        getJson(mvc, get("/api/v1/tasks/archive").queryParam("limit", "2"), token);
    mvc.perform(
            get(SEARCH_URL)
                .queryParam("query", "serie")
                .queryParam("cursor", archivePage.get("nextCursor").asText())
                .header("Authorization", "Bearer " + token))
        .andExpect(status().isBadRequest());
    mvc.perform(
            get("/api/v1/tasks/archive")
                .queryParam("cursor", firstCursor)
                .header("Authorization", "Bearer " + token))
        .andExpect(status().isBadRequest());

    // Mitgliedschafts-Generation des Anfragers aendert sich -> alter Cursor 410.
    bumpGeneration(USER_P_REF);
    final JsonNode gone =
        new ObjectMapper()
            .readTree(
                mvc.perform(
                        get(SEARCH_URL)
                            .queryParam("query", "serie")
                            .queryParam("limit", "2")
                            .queryParam("cursor", firstCursor)
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isGone())
                    .andReturn()
                    .getResponse()
                    .getContentAsString());

    // Das OpenAPI-Beispiel fuer 410 zeigt das echte Fehlerformat: gleiche Felder, gleiche stabile
    // Werte, Grundtext der Exception unter details (timestamp und traceId sind je Aufruf neu).
    final JsonNode example = ArchiveSearchOpenApiExamples.forResponse("410");
    final Set<String> exampleFields = new TreeSet<>();
    example.fieldNames().forEachRemaining(exampleFields::add);
    final Set<String> liveFields = new TreeSet<>();
    gone.fieldNames().forEachRemaining(liveFields::add);
    assertThat(liveFields).as("Felder der 410-Antwort: %s", gone).isEqualTo(exampleFields);
    for (final String stable : List.of("status", "error", "message", "path", "errorKey")) {
      assertThat(gone.get(stable)).as("410-Feld %s", stable).isEqualTo(example.get(stable));
    }
    assertThat(gone.get("details")).isEqualTo(example.get("details"));
    assertThat(gone.get("details").get(0).asText())
        .isEqualTo(new SnapshotExpiredException().getReason());
  }

  /**
   * Dokumentierte Konsistenzgrenze: Tag-Bezeichnungen gelten im Live-Stand. Eine Umbenennung
   * zwischen zwei Seiten fuehrt weder zu 410 noch zu einer Dublette; sie kann einen Treffer
   * hinzufuegen (hinter dem Cursor) oder auslassen.
   */
  @Test
  @DisplayName("tag_umbenennung_zwischen_seiten_live_stand_kein_410_keine_dublette")
  void tag_umbenennung_zwischen_seiten_live_stand_kein_410_keine_dublette() throws Exception {
    final MockMvc mvc = buildMvc();
    final String token = userS();
    final List<String> seen = new ArrayList<>();

    final JsonNode page1 =
        getJson(mvc, get(SEARCH_URL).queryParam("query", "kobalt").queryParam("limit", "1"), token);
    seen.addAll(idsOf(page1));
    assertThat(seen).containsExactly(T_REN_1.toString());

    // "Neutral" -> "Kobalt-Neu": T_REN_2 liegt hinter dem Cursor und erscheint jetzt.
    renameTag(ID_BASE + 911, "Kobalt-Neu");
    final JsonNode page2 =
        getJson(
            mvc,
            get(SEARCH_URL)
                .queryParam("query", "kobalt")
                .queryParam("limit", "1")
                .queryParam("cursor", page1.get("nextCursor").asText()),
            token);
    seen.addAll(idsOf(page2));
    assertThat(page2.get("hasMore").asBoolean()).isTrue();

    // "Kobalt" -> "Kupfer": T_REN_3 trifft nicht mehr und wird ausgelassen.
    renameTag(ID_BASE + 910, "Kupfer");
    final JsonNode page3 =
        getJson(
            mvc,
            get(SEARCH_URL)
                .queryParam("query", "kobalt")
                .queryParam("limit", "1")
                .queryParam("cursor", page2.get("nextCursor").asText()),
            token);
    seen.addAll(idsOf(page3));
    assertThat(page3.get("hasMore").asBoolean()).isFalse();

    assertThat(seen).containsExactly(T_REN_1.toString(), T_REN_2.toString());
  }

  @Test
  @DisplayName("ungueltige_eingaben_400_anonym_401_ohne_grant_200")
  void ungueltige_eingaben_400_anonym_401_ohne_grant_200() throws Exception {
    final MockMvc mvc = buildMvc();
    final String token = userS();
    mvc.perform(get(SEARCH_URL).header("Authorization", "Bearer " + token))
        .andExpect(status().isBadRequest());
    mvc.perform(
            get(SEARCH_URL).queryParam("query", "  ").header("Authorization", "Bearer " + token))
        .andExpect(status().isBadRequest());
    mvc.perform(
            get(SEARCH_URL)
                .queryParam("query", "a".repeat(201))
                .header("Authorization", "Bearer " + token))
        .andExpect(status().isBadRequest());
    mvc.perform(
            get(SEARCH_URL)
                .queryParam("query", "abc")
                .queryParam("filter", "pending")
                .header("Authorization", "Bearer " + token))
        .andExpect(status().isBadRequest());
    mvc.perform(
            get(SEARCH_URL)
                .queryParam("query", "abc")
                .queryParam("cursor", "kaputt")
                .header("Authorization", "Bearer " + token))
        .andExpect(status().isBadRequest());
    mvc.perform(get(SEARCH_URL).queryParam("query", "abc")).andExpect(status().isUnauthorized());
    // Self-Service: angemeldet ohne task-management-Recht -> 200 (aktor-scoped).
    mvc.perform(
            get(SEARCH_URL).queryParam("query", "abc").header("Authorization", "Bearer " + token))
        .andExpect(status().isOk());
  }

  /**
   * Intake #166: PUT {@code /assignees} (Weglassen) und POST {@code /participants} bumpen die
   * Generation ALLER Leser der Aufgabe, also auch eines ausgetretenen Archivlesers und eines
   * unbeteiligten aktiven Lesers. Ihr alter Such-Cursor liefert danach 410 statt 200; vorher
   * bekamen nur die geaenderten Personen einen Bump.
   */
  @Test
  @DisplayName(
      "i166_put_weglassen_und_hinzufuegen_bumpen_alle_leser_alter_such_cursor_410: der alte"
          + " Such-Cursor des ausgetretenen Archivlesers und des Erstellers liefert nach PUT"
          + " (Weglassen) bzw. POST /participants 410")
  void i166_put_and_add_bump_all_readers_old_search_cursor_gone() throws Exception {
    final MockMvc mvc = buildMvc();
    final String reader = jwt(USER_R166_REF, USER_R166_LOGIN);
    final String creator = jwt(USER_C166_REF, USER_C166_LOGIN);
    final String creatorWrite =
        jwtWithAuthorities(
            USER_C166_REF,
            USER_C166_LOGIN,
            "task-management:TASK_WRITE",
            "task-management:TASK_READ");

    // (1) PUT /assignees ohne P: die Aufgabe faellt fuer jeden Leser aus dem Namenstreffer.
    final String readerCursor = firstPageCursor(mvc, reader, "querfeld");
    final String creatorCursor = firstPageCursor(mvc, creator, "querfeld");
    final long readerGenerationBefore = generationOf(USER_R166_REF);
    mvc.perform(
            put("/api/v1/tasks/{id}/assignees", T166_A)
                .header("Authorization", "Bearer " + creatorWrite)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"assignees\":[\"" + USER_C166_REF + "\"]}"))
        .andExpect(status().isNoContent());
    assertThat(generationOf(USER_R166_REF))
        .as("ausgetretener Archivleser bekommt den Bump")
        .isGreaterThan(readerGenerationBefore);
    expectGone(mvc, reader, "querfeld", readerCursor);
    expectGone(mvc, creator, "querfeld", creatorCursor);

    // (2) POST /participants mit einer neuen Person: wieder bekommt jeder Leser den Bump.
    final String readerTitleCursor = firstPageCursor(mvc, reader, "querschnitt");
    final long readerGenerationBeforeAdd = generationOf(USER_R166_REF);
    mvc.perform(
            post("/api/v1/tasks/{id}/participants", T166_B)
                .header("Authorization", "Bearer " + creatorWrite)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"participantIds\":[\"" + USER_Q166_REF + "\"]}"))
        .andExpect(status().isNoContent());
    assertThat(generationOf(USER_R166_REF))
        .as("ausgetretener Archivleser bekommt den Bump")
        .isGreaterThan(readerGenerationBeforeAdd);
    expectGone(mvc, reader, "querschnitt", readerTitleCursor);
  }

  /** Erste Suchseite mit Grenze 1; die Suche hat mindestens zwei Treffer, also einen Cursor. */
  private String firstPageCursor(final MockMvc mvc, final String token, final String query)
      throws Exception {
    final JsonNode page =
        getJson(mvc, get(SEARCH_URL).queryParam("query", query).queryParam("limit", "1"), token);
    assertThat(page.hasNonNull("nextCursor")).as("Cursor fuer '%s': %s", query, page).isTrue();
    return page.get("nextCursor").asText();
  }

  private static void expectGone(
      final MockMvc mvc, final String token, final String query, final String cursor)
      throws Exception {
    mvc.perform(
            get(SEARCH_URL)
                .queryParam("query", query)
                .queryParam("limit", "1")
                .queryParam("cursor", cursor)
                .header("Authorization", "Bearer " + token))
        .andExpect(status().isGone());
  }

  private long generationOf(final UUID userRef) {
    final Long generation =
        jdbcTemplate.queryForObject(
            "SELECT COALESCE(MAX(GENERATION), 0) FROM [dbo].[TASK_INBOX_GENERATION]"
                + " WHERE TENANT_ID = ? AND USER_REF = ?",
            Long.class,
            TENANT_ID,
            userRef);
    return generation == null ? 0L : generation;
  }

  // ---- Hilfsmethoden -------------------------------------------------------------------------

  private String userS() {
    return jwt(USER_S_REF, USER_S_LOGIN);
  }

  private List<String> search(final String token, final String query, final String filter)
      throws Exception {
    final MockHttpServletRequestBuilder request = get(SEARCH_URL).queryParam("query", query);
    if (filter != null) {
      request.queryParam("filter", filter);
    }
    return idsOf(getJson(buildMvc(), request, token));
  }

  private JsonNode getJson(
      final MockMvc mvc, final MockHttpServletRequestBuilder request, final String token)
      throws Exception {
    return new ObjectMapper()
        .readTree(
            mvc.perform(request.header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());
  }

  private MockMvc buildMvc() {
    return MockMvcBuilders.webAppContextSetup(webApplicationContext)
        .apply(SecurityMockMvcConfigurers.springSecurity())
        .build();
  }

  /** IDs der Items; toleriert wie {@link InboxSnapshotControllerIT} alle Collection-Wire-Formen. */
  private static List<String> idsOf(final JsonNode page) {
    JsonNode items = null;
    final JsonNode embedded = page.get("_embedded");
    if (embedded != null && embedded.get("tasks") != null) {
      items = embedded.get("tasks");
    } else if (page.get("content") != null) {
      items = page.get("content");
    } else if (page.get("items") != null) {
      items = page.get("items");
    }
    final List<String> ids = new ArrayList<>();
    if (items == null) {
      assertThat(page.has("hasMore")).as("Unbekannte Collection-Wire-Form: %s", page).isTrue();
      return ids;
    }
    for (final JsonNode item : items) {
      ids.add(item.get("id").asText());
    }
    return ids;
  }

  private void renameTag(final long tagId, final String name) {
    jdbcTemplate.update("UPDATE [dbo].[TASK_TAG] SET BEZEICHNUNG = ? WHERE ID = ?", name, tagId);
  }

  private void bumpGeneration(final UUID userRef) {
    jdbcTemplate.update(
        "IF NOT EXISTS (SELECT 1 FROM [dbo].[TASK_INBOX_GENERATION]"
            + " WHERE TENANT_ID = ? AND USER_REF = ?) "
            + "INSERT INTO [dbo].[TASK_INBOX_GENERATION]"
            + " (ID, EXTERNALID, VERSION, TENANT_ID, USER_REF, GENERATION)"
            + " VALUES (?, NEWID(), 1, ?, ?, 0)",
        TENANT_ID,
        userRef,
        ID_BASE + 990,
        TENANT_ID,
        userRef);
    jdbcTemplate.update(
        "UPDATE [dbo].[TASK_INBOX_GENERATION] SET GENERATION = GENERATION + 1"
            + " WHERE TENANT_ID = ? AND USER_REF = ?",
        TENANT_ID,
        userRef);
  }

  private static long dicId(final JdbcTemplate jt, final String table, final String code) {
    return jt.queryForObject(
        "SELECT ID FROM [dbo].[" + table + "] WHERE CODE = ?", Long.class, code);
  }

  /** Aufgabe von S mit vollstaendiger Mitgliedschaft (Ersteller, aktiver State). */
  private static void archivedFor(
      final JdbcTemplate jt,
      final int offset,
      final UUID uuid,
      final long statusId,
      final LocalDateTime lastActivityAt,
      final String title,
      final String description) {
    final long taskId = ID_BASE + offset;
    seedTask(jt, taskId, uuid, statusId, lastActivityAt, title, description);
    seedParticipant(jt, ID_BASE + 100 + offset, taskId, USER_S_REF, true, true, true, null);
    seedUserState(jt, ID_BASE + 200 + offset, taskId, USER_S_REF, null);
  }

  private static void seedTask(
      final JdbcTemplate jt,
      final long id,
      final UUID externalId,
      final long statusId,
      final LocalDateTime lastActivityAt,
      final String title,
      final String description) {
    jt.update(
        "IF NOT EXISTS (SELECT 1 FROM [dbo].[TASK] WHERE ID = ?) "
            + "INSERT INTO [dbo].[TASK] "
            + "(ID, ENTITY_STATUS, ANGELEGT_VON, ANGELEGT_AM, EXTERNALID, VERSION, TENANT_ID,"
            + " TITLE, DESCRIPTION, TASK_STATUS_ID, PRIORITY_ID, DIRECTION_ID, ORIGIN_TENANT_ID,"
            + " LAST_ACTIVITY_AT, COMMENT_COUNT) "
            + "VALUES (?, 'ACTIVE', 'search-it', ?, ?, 1, ?, ?, ?, ?,"
            + " (SELECT ID FROM [dbo].[DIC_TASK_PRIORITY] WHERE CODE = 'NORMAL'),"
            + " (SELECT ID FROM [dbo].[DIC_TASK_DIRECTION] WHERE CODE = 'CUSTOMER_INTERNAL'),"
            + " ?, ?, 0)",
        id,
        id,
        Timestamp.valueOf(lastActivityAt),
        externalId,
        TENANT_ID,
        title,
        description,
        statusId,
        TENANT_ID,
        Timestamp.valueOf(lastActivityAt));
  }

  private static void seedParticipant(
      final JdbcTemplate jt,
      final long id,
      final long taskId,
      final UUID participantRef,
      final boolean creator,
      final boolean assignee,
      final boolean participant,
      final String exitKind) {
    seedParticipant(
        jt, id, taskId, participantRef, creator, assignee, participant, exitKind, TENANT_ID);
  }

  /** Teilnehmerzeile in D mit dem angegebenen Teilnehmer-Mandanten (fremd: X). */
  private static void seedParticipant(
      final JdbcTemplate jt,
      final long id,
      final long taskId,
      final UUID participantRef,
      final boolean creator,
      final boolean assignee,
      final boolean participant,
      final String exitKind,
      final long participantTenantId) {
    jt.update(
        "IF NOT EXISTS (SELECT 1 FROM [dbo].[TASK_PARTICIPANT] WHERE ID = ?) "
            + "INSERT INTO [dbo].[TASK_PARTICIPANT] "
            + "(ID, ENTITY_STATUS, ANGELEGT_VON, ANGELEGT_AM, EXTERNALID, VERSION, TENANT_ID,"
            + " TASK_ID, PARTICIPANT_REF, PARTICIPANT_KIND, PARTICIPANT_TENANT_ID,"
            + " CREATOR_FLAG, ASSIGNEE_FLAG, PARTICIPANT_FLAG, EXIT_KIND) "
            + "VALUES (?, 'ACTIVE', 'search-it', DATEADD(hour, -3, getdate()), ?, 1, ?, ?, ?,"
            + " 'PERSON', ?, ?, ?, ?, ?)",
        id,
        id,
        UUID.randomUUID(),
        TENANT_ID,
        taskId,
        participantRef,
        participantTenantId,
        creator ? 1 : 0,
        assignee ? 1 : 0,
        participant ? 1 : 0,
        exitKind);
  }

  private static void seedUserState(
      final JdbcTemplate jt,
      final long id,
      final long taskId,
      final UUID userRef,
      final LocalDateTime unsubscribedAt) {
    jt.update(
        "IF NOT EXISTS (SELECT 1 FROM [dbo].[TASK_USER_STATE] WHERE ID = ?) "
            + "INSERT INTO [dbo].[TASK_USER_STATE] "
            + "(ID, ENTITY_STATUS, ANGELEGT_VON, ANGELEGT_AM, EXTERNALID, VERSION, TENANT_ID,"
            + " TASK_ID, USER_REF, USER_TENANT_ID, IS_PINNED, IS_FLAGGED, IS_MUTED, UNSUBSCRIBED_AT) "
            + "VALUES (?, 'ACTIVE', 'search-it', DATEADD(hour, -3, getdate()), ?, 1, ?, ?, ?, ?,"
            + " 0, 0, 0, ?)",
        id,
        id,
        UUID.randomUUID(),
        TENANT_ID,
        taskId,
        userRef,
        TENANT_ID,
        unsubscribedAt == null ? null : Timestamp.valueOf(unsubscribedAt));
  }

  private static void seedTag(
      final JdbcTemplate jt, final long id, final String name, final String entityStatus) {
    jt.update(
        "IF NOT EXISTS (SELECT 1 FROM [dbo].[TASK_TAG] WHERE ID = ?) "
            + "INSERT INTO [dbo].[TASK_TAG] "
            + "(ID, ENTITY_STATUS, BEZEICHNUNG, ENTRY_TYPE, EXTERNALID, VERSION, TENANT_ID) "
            + "VALUES (?, ?, ?, 'SYSTEM_PUBLIC', ?, 1, 0)",
        id,
        id,
        entityStatus,
        name,
        UUID.randomUUID());
  }

  private static void seedTagAssignment(
      final JdbcTemplate jt,
      final long id,
      final long taskId,
      final long tagId,
      final String entityStatus) {
    jt.update(
        "IF NOT EXISTS (SELECT 1 FROM [dbo].[TASK_TAG_ASSIGNMENT] WHERE ID = ?) "
            + "INSERT INTO [dbo].[TASK_TAG_ASSIGNMENT] "
            + "(ID, ENTITY_STATUS, TENANT_ID, TASK_ID, TAG_ID, SETZENDE_FIRMA_ID)"
            + " VALUES (?, ?, ?, ?, ?, ?)",
        id,
        id,
        entityStatus,
        TENANT_ID,
        taskId,
        tagId,
        TENANT_ID);
  }

  private static String jwt(final UUID userUuid, final String loginName) {
    return jwt(userUuid, loginName, TENANT_UUID);
  }

  /** Wie {@link #jwt(UUID, String)}, aber mit dem angegebenen Kontext-Mandanten. */
  private static String jwt(final UUID userUuid, final String loginName, final UUID tenantUuid) {
    final String profileJson =
        "{\"userId\":\""
            + userUuid
            + "\",\"username\":\""
            + loginName
            + "\",\"firstName\":\"IT\",\"lastName\":\"Test\","
            + "\"is2faEnabled\":false,\"is2faVerified\":true}";
    final Instant now = Instant.now();
    return Jwts.builder()
        .header()
        .keyId(TEST_KID)
        .and()
        .subject(loginName)
        .issuedAt(Date.from(now.minusSeconds(60)))
        .expiration(Date.from(now.plusSeconds(600)))
        .claim("lastActiveTenantId", tenantUuid.toString())
        .claim("profile", profileJson)
        .claim("authorities", List.of())
        .claim("global", List.of())
        .claim("byTenant", Map.of())
        .signWith(RSA_KEY_PAIR.getPrivate())
        .compact();
  }

  /** Wie {@link #jwt}, aber mit den angegebenen Authorities (z. B. TASK_WRITE fuer Mutationen). */
  private static String jwtWithAuthorities(
      final UUID userUuid, final String loginName, final String... authorities) {
    final String profileJson =
        "{\"userId\":\""
            + userUuid
            + "\",\"username\":\""
            + loginName
            + "\",\"firstName\":\"IT\",\"lastName\":\"Test\","
            + "\"is2faEnabled\":false,\"is2faVerified\":true}";
    final Instant now = Instant.now();
    return Jwts.builder()
        .header()
        .keyId(TEST_KID)
        .and()
        .subject(loginName)
        .issuedAt(Date.from(now.minusSeconds(60)))
        .expiration(Date.from(now.plusSeconds(600)))
        .claim("lastActiveTenantId", TENANT_UUID.toString())
        .claim("profile", profileJson)
        .claim("authorities", List.of(authorities))
        .claim("global", List.of())
        .claim("byTenant", Map.of())
        .signWith(RSA_KEY_PAIR.getPrivate())
        .compact();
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

  private static void seedBenutzer(
      final JdbcTemplate jt,
      final long id,
      final UUID externalId,
      final String loginName,
      final String fullName) {
    seedBenutzer(jt, id, externalId, loginName, fullName, TENANT_ID);
  }

  /** Benutzer im Stamm des angegebenen Mandanten (fremd: X). */
  private static void seedBenutzer(
      final JdbcTemplate jt,
      final long id,
      final UUID externalId,
      final String loginName,
      final String fullName,
      final long tenantId) {
    jt.update(
        "IF NOT EXISTS (SELECT 1 FROM [dbo].[PROD_BENUTZER] WHERE ID = ?) "
            + "INSERT INTO [dbo].[PROD_BENUTZER] "
            + "(ID, ENTITY_STATUS, EXTERNALID, VERSION, TENANT_ID, LOGIN_NAME, VOLLER_NAME) "
            + "VALUES (?, 'ACTIVE', ?, 1, ?, ?, ?)",
        id,
        id,
        externalId,
        tenantId,
        loginName,
        fullName);
  }

  private static String toPem(final byte[] der) {
    final String base64 =
        java.util.Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(der);
    return "-----BEGIN PUBLIC KEY-----\n" + base64 + "\n-----END PUBLIC KEY-----";
  }

  // ---- IT-Konfigurations-Context (wie InboxSnapshotControllerIT) ----------------------------

  @SpringBootConfiguration
  @AutoConfigurationPackage(
      basePackages = {
        "de.brasi.nova.taskmanagement.entity",
        "de.brasi.nova.taskmanagement.repository",
        "de.brasi.nova.taskmanagement.refentity",
      })
  @org.springframework.context.annotation.ComponentScan(
      basePackages = {
        "de.brasi.nova.taskmanagement.resolver",
        "de.brasi.nova.taskmanagement.attachment",
        "de.brasi.nova.taskmanagement.task",
        "de.brasi.nova.taskmanagement.participant",
        "de.brasi.nova.taskmanagement.comment",
        "de.brasi.nova.taskmanagement.inbox",
        "de.brasi.nova.taskmanagement.notification",
        "de.brasi.nova.taskmanagement.dictionary",
        "de.brasi.nova.taskmanagement.push",
        "de.brasi.nova.taskmanagement.refentity",
        "de.brasi.nova.taskmanagement.repository",
        "de.brasi.nova.taskmanagement.tag",
        "de.brasi.nova.taskmanagement.time",
        "de.brasi.nova.taskmanagement.paging",
      },
      excludeFilters = {
        @org.springframework.context.annotation.ComponentScan.Filter(
            type = org.springframework.context.annotation.FilterType.ANNOTATION,
            classes = org.springframework.boot.SpringBootConfiguration.class)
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
    ServletWebServerFactoryAutoConfiguration.class,
    DispatcherServletAutoConfiguration.class,
    WebMvcAutoConfiguration.class,
    HttpMessageConvertersAutoConfiguration.class,
    JacksonAutoConfiguration.class,
    TaskExecutionAutoConfiguration.class,
    ErrorMvcAutoConfiguration.class,
    SecurityAutoConfiguration.class,
    SecurityFilterAutoConfiguration.class,
    KsfSecurityAutoConfiguration.class,
    KsfIntegrationAutoConfiguration.class,
    AopAutoConfiguration.class,
    io.keel.framework.web.autoconfigure.NovaJacksonInfrastructureAutoConfiguration.class,
    io.keel.framework.web.autoconfigure.NovaExceptionHandlingAutoConfiguration.class,
  })
  @Import({
    KsfWebSecurityAutoConfiguration.class,
    SecurityContextUserAccessor.class,
    WhoAmIProbeController.class,
    de.brasi.nova.taskmanagement.security.TaskMembershipGuard.class,
    NoOpInboxSignalConfig.class,
    NoOpNotificationPushConfig.class,
    // Intake #190: CommentService haengt am DivisionMentionResolver (Paket division).
    de.brasi.nova.taskmanagement.division.DivisionMentionItWiring.class,
  })
  static class ItConfig {

    @Bean
    AuditorProvider testAuditorProvider() {
      return () -> "search-it";
    }
  }
}
