package de.brasi.nova.taskmanagement.participant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariDataSource;
import de.brasi.nova.taskmanagement.firmrelation.FirmRelationReadService;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItDb;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItEnabled;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItEnv;
import io.jsonwebtoken.Jwts;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.context.WebApplicationContext;

/**
 * Integration-Test fuer Inbox, Archiv, Benachrichtigungen und persoenliche Marker fremder
 * Teilnehmer (Intake #153, Thema 5 Teil 2, Schritt B7) gegen echtes MSSQL (Wegwerf-DB) ueber die
 * REST-API.
 *
 * <p>Dienstleister D legt Aufgaben an und weist Nutzer seiner betreuten Firma X als Assignee zu
 * ({@code PUT /assignees} mit {@code assigneeFirms}). Mit JWTs im Kontext X beweist der Test:
 *
 * <ul>
 *   <li>(1) Inbox-Snapshot ({@code GET /api/v1/tasks/snapshot}) und aktive Liste ({@code GET
 *       /api/v1/tasks}) zeigen die D-Aufgabe in X, mit Assignees (auch der fremden Person, deren
 *       Name aus {@code PROD_BENUTZER} in X stammt) und den Tags, wie D sie sieht
 *   <li>(2) ein Kommentar von D erzeugt eine Benachrichtigung mit {@code TENANT_ID = X}; die Liste
 *       von X ({@code GET /api/v1/notifications}) liefert die UUID der D-Aufgabe, die Generation
 *       von X steigt
 *   <li>(3) {@code pin}/{@code flag}/{@code mute} und „gesehen“ durch X schreiben die State-Zeile
 *       mit {@code TENANT_ID = USER_TENANT_ID = X}; die Liste zeigt die Marker, {@code mute}
 *       unterdrueckt die naechste COMMENT-Benachrichtigung, {@code mute=false} hebt das auf
 *   <li>(4) beendete Beziehung: Aufgabe nicht mehr in der aktiven Seite, aber in Archiv {@code
 *       left} und {@code all} (Zaehler stimmen); kein COMMENT mehr fuer X; keine Marker-Links,
 *       Marker 404, Detail 200, „gesehen“ 204 mit {@code SEEN_AT} in X
 *   <li>(5) Kontrolle: die D-Sicht (Liste, Zaehler, State des Dienstleisters) bleibt unveraendert,
 *       es gibt keine Zeile von X in D (State, Generation, Benachrichtigung)
 *   <li>(7) dieselbe UUID ist fremde Beteiligte in X und Y (Entscheid #153 Punkt 24): eine Antwort
 *       von D mit Erwaehnung ergibt je Firma genau ein REPLY und keine MENTION; nach dem Ende der
 *       Beziehung zu Y erreicht eine Erwaehnung nur noch X; die Erwaehnung nimmt niemanden auf
 *   <li>(8) die Inbox des Eigentuemers D (Snapshot und {@code GET /api/v1/tasks}) zeigt die fremden
 *       Personen aus X mit Namen in {@code participantSummaries} und in {@code
 *       assigneeIds}/{@code participantIds}; eine ausgetretene fremde Zeile erscheint dort nicht
 * </ul>
 *
 * <p>Jedes Szenario nutzt eine eigene Person, damit Zaehler und Listen unabhaengig von der
 * Testreihenfolge exakt bleiben. Die beendete Beziehung laeuft ueber die eigene Firma W. Der
 * Kontext bootet wie {@code ForeignParticipantAccessIT} den vollen Autoconfig-Graph; die
 * Dienstleister-Projektion ({@code TASK_FIRMA_DIENSTLEISTER}) wird per JDBC befuellt.
 *
 * <p>Uebersprungen, wenn kein MSSQL-Zugang konfiguriert ist ({@link RefSchemaItEnabled}).
 */
@SpringBootTest(
    classes = {ForeignParticipantInboxIT.ItConfig.class, FirmRelationReadService.class},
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
      "ksf.security.tenant.entity-class=de.brasi.nova.taskmanagement.refentity.Firm",
      "ksf.web-security.tenant.entity-class=de.brasi.nova.taskmanagement.refentity.Firm",
      "ksf.security.jwt.enabled=true",
      "ksf.module-registration.enabled=false",
      "ksf.web.dev.enabled=true",
    })
@RefSchemaItEnabled
@Execution(ExecutionMode.SAME_THREAD)
class ForeignParticipantInboxIT {

  private static final String TEST_KID = "foreign-inbox-it-key";

  /** Dienstleister D: Eigentuemer der Aufgaben, betreut X und W. */
  private static final long TENANT_D_ID = 1600L;

  private static final UUID TENANT_D_UUID = UUID.randomUUID();

  /** Firma X: von D betreut (laufend). */
  private static final long TENANT_X_ID = 1601L;

  private static final UUID TENANT_X_UUID = UUID.randomUUID();

  /** Firma W: von D betreut; die Beziehung wird im Test beendet. */
  private static final long TENANT_W_ID = 1602L;

  private static final UUID TENANT_W_UUID = UUID.randomUUID();

  /** Projektionszeile D betreut W (wird im Test beendet). */
  private static final long PROVIDER_W_ROW_ID = 1612L;

  private static final UUID ACTOR_D_REF = UUID.randomUUID();
  private static final String ACTOR_D_LOGIN = "foreign-inbox-actor-d@brasi.de";
  private static final String ACTOR_D_NAME = "Dora Dienstleister";
  private static final long ACTOR_D_DB_ID = 1620L;

  /** Szenario 1: Inbox und Liste. */
  private static final UUID USER_X1_REF = UUID.randomUUID();

  private static final String USER_X1_LOGIN = "foreign-inbox-user-x1@brasi.de";
  private static final String USER_X1_NAME = "Xaver Eins";
  private static final long USER_X1_DB_ID = 1621L;

  /** Szenario 2: Benachrichtigung und Generation. */
  private static final UUID USER_X2_REF = UUID.randomUUID();

  private static final String USER_X2_LOGIN = "foreign-inbox-user-x2@brasi.de";
  private static final String USER_X2_NAME = "Xenia Zwei";
  private static final long USER_X2_DB_ID = 1622L;

  /** Szenario 3: Marker, gesehen und Mute. */
  private static final UUID USER_X3_REF = UUID.randomUUID();

  private static final String USER_X3_LOGIN = "foreign-inbox-user-x3@brasi.de";
  private static final String USER_X3_NAME = "Xaver Drei";
  private static final long USER_X3_DB_ID = 1623L;

  /** Szenario 5: Kontrolle der D-Sicht. */
  private static final UUID USER_X4_REF = UUID.randomUUID();

  private static final String USER_X4_LOGIN = "foreign-inbox-user-x4@brasi.de";
  private static final String USER_X4_NAME = "Xenia Vier";
  private static final long USER_X4_DB_ID = 1624L;

  /** Szenario 6: Bestandszeile ohne State (Selbstheilung). */
  private static final UUID USER_X5_REF = UUID.randomUUID();

  private static final String USER_X5_LOGIN = "foreign-inbox-user-x5@brasi.de";
  private static final String USER_X5_NAME = "Xaver Fuenf";
  private static final long USER_X5_DB_ID = 1626L;

  /** Szenario 4: beendete Beziehung (Firma W). */
  private static final UUID USER_W_REF = UUID.randomUUID();

  private static final String USER_W_LOGIN = "foreign-inbox-user-w@brasi.de";
  private static final String USER_W_NAME = "Wanda Fuenf";
  private static final long USER_W_DB_ID = 1625L;

  /** Firma Y: von D betreut; zweite Firma derselben Person u (Szenario 7), wird dort beendet. */
  private static final long TENANT_Y_ID = 1603L;

  private static final UUID TENANT_Y_UUID = UUID.randomUUID();

  /** Projektionszeile D betreut Y (wird in Szenario 7 beendet). */
  private static final long PROVIDER_Y_ROW_ID = 1613L;

  /** Szenario 7: dieselbe UUID u als fremde Beteiligte in X und in Y. */
  private static final UUID USER_U_REF = UUID.randomUUID();

  private static final String USER_U_LOGIN = "foreign-inbox-user-u@brasi.de";
  private static final String USER_U_NAME = "Ulla Zweifirma";
  private static final long USER_U_DB_ID = 1627L;

  /** TASK_PARTICIPANT.ID der per JDBC angelegten Zeile (Y, u); weit ueber generierten IDs. */
  private static final long PARTICIPANT_U_IN_Y_ROW_ID = 8_230_000_001L;

  /** Szenario 8: fremde Assignee aus X in der Inbox von D. */
  private static final UUID USER_X6_REF = UUID.randomUUID();

  private static final String USER_X6_LOGIN = "foreign-inbox-user-x6@brasi.de";
  private static final String USER_X6_NAME = "Xaver Sechs";
  private static final long USER_X6_DB_ID = 1628L;

  /** Szenario 8: fremde Beteiligte aus X ohne Assignee-Flag (per JDBC). */
  private static final UUID USER_X7_REF = UUID.randomUUID();

  private static final String USER_X7_LOGIN = "foreign-inbox-user-x7@brasi.de";
  private static final String USER_X7_NAME = "Xenia Sieben";
  private static final long USER_X7_DB_ID = 1629L;

  /** Szenario 8: ausgetretene fremde Beteiligte aus X (per JDBC). */
  private static final UUID USER_X8_REF = UUID.randomUUID();

  private static final String USER_X8_LOGIN = "foreign-inbox-user-x8@brasi.de";
  private static final String USER_X8_NAME = "Xaver Acht";
  private static final long USER_X8_DB_ID = 1630L;

  /** TASK_PARTICIPANT.ID der Zeile (X, x7) in Szenario 8. */
  private static final long PARTICIPANT_X7_ROW_ID = 8_230_000_002L;

  /** TASK_PARTICIPANT.ID der ausgetretenen Zeile (X, x8) in Szenario 8. */
  private static final long PARTICIPANT_X8_ROW_ID = 8_230_000_003L;

  /** Globaler Katalog-Tag, den D an die Aufgaben haengt. */
  private static final long TAG_DB_ID = 1690L;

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
  private static UUID tagRef;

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
      pemTempFile = Files.createTempFile("foreign-inbox-it-jwk-", ".pem");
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

  @BeforeAll
  static void seedPrerequisites(@Autowired JdbcTemplate jt) {
    seedFirmaIfAbsent(jt, TENANT_D_ID, TENANT_D_UUID);
    seedFirmaIfAbsent(jt, TENANT_X_ID, TENANT_X_UUID);
    seedFirmaIfAbsent(jt, TENANT_W_ID, TENANT_W_UUID);
    seedFirmaIfAbsent(jt, TENANT_Y_ID, TENANT_Y_UUID);
    // Dienstleister-Projektion: D betreut X, W und Y (laufend seit vorgestern)
    seedProviderIfAbsent(jt, 1610L, TENANT_X_ID, TENANT_X_UUID, TENANT_D_UUID);
    seedProviderIfAbsent(jt, PROVIDER_W_ROW_ID, TENANT_W_ID, TENANT_W_UUID, TENANT_D_UUID);
    seedProviderIfAbsent(jt, PROVIDER_Y_ROW_ID, TENANT_Y_ID, TENANT_Y_UUID, TENANT_D_UUID);
    seedBenutzerIfAbsent(jt, ACTOR_D_DB_ID, ACTOR_D_REF, ACTOR_D_LOGIN, ACTOR_D_NAME, TENANT_D_ID);
    seedBenutzerIfAbsent(jt, USER_X1_DB_ID, USER_X1_REF, USER_X1_LOGIN, USER_X1_NAME, TENANT_X_ID);
    seedBenutzerIfAbsent(jt, USER_X2_DB_ID, USER_X2_REF, USER_X2_LOGIN, USER_X2_NAME, TENANT_X_ID);
    seedBenutzerIfAbsent(jt, USER_X3_DB_ID, USER_X3_REF, USER_X3_LOGIN, USER_X3_NAME, TENANT_X_ID);
    seedBenutzerIfAbsent(jt, USER_X4_DB_ID, USER_X4_REF, USER_X4_LOGIN, USER_X4_NAME, TENANT_X_ID);
    seedBenutzerIfAbsent(jt, USER_X5_DB_ID, USER_X5_REF, USER_X5_LOGIN, USER_X5_NAME, TENANT_X_ID);
    seedBenutzerIfAbsent(jt, USER_W_DB_ID, USER_W_REF, USER_W_LOGIN, USER_W_NAME, TENANT_W_ID);
    seedBenutzerIfAbsent(jt, USER_U_DB_ID, USER_U_REF, USER_U_LOGIN, USER_U_NAME, TENANT_X_ID);
    seedBenutzerIfAbsent(jt, USER_X6_DB_ID, USER_X6_REF, USER_X6_LOGIN, USER_X6_NAME, TENANT_X_ID);
    seedBenutzerIfAbsent(jt, USER_X7_DB_ID, USER_X7_REF, USER_X7_LOGIN, USER_X7_NAME, TENANT_X_ID);
    seedBenutzerIfAbsent(jt, USER_X8_DB_ID, USER_X8_REF, USER_X8_LOGIN, USER_X8_NAME, TENANT_X_ID);
    tagRef = seedGlobalTag(jt, TAG_DB_ID, "Foreign-Inbox-IT-Tag");
  }

  // ---- (1) Inbox-Snapshot und Liste mit Anreicherung -----------------------------------------

  @Test
  @DisplayName(
      "inbox_and_list_show_provider_task: Snapshot und GET /tasks im Kontext X zeigen die"
          + " D-Aufgabe mit Assignees (fremde Person mit Namen aus PROD_BENUTZER in X) und Tags"
          + " von D, Zaehler Archiv 0")
  void inbox_and_list_show_provider_task() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID taskId = createAssignedTask(mvc, "Foreign-Inbox-Anreicherung", USER_X1_REF);
    final String token = tokenX(USER_X1_REF, USER_X1_LOGIN);

    final JsonNode snapshot = getJson(mvc, token, "/api/v1/tasks/snapshot");
    final JsonNode snapshotItem = findById(snapshot.path("tasks").path("items"), taskId);
    assertThat(snapshotItem).as("Aufgabe im Snapshot. Body=" + snapshot).isNotNull();
    assertThat(textsOf(snapshotItem.path("assigneeIds")))
        .contains(ACTOR_D_REF.toString(), USER_X1_REF.toString());
    assertThat(textsOf(snapshotItem.path("tagIds"))).containsExactly(tagRef.toString());
    final JsonNode summaries = snapshot.path("participantSummaries");
    assertThat(fullNameOf(summaries, USER_X1_REF))
        .as("Name der fremden Person aus PROD_BENUTZER in X. Body=" + summaries)
        .isEqualTo(USER_X1_NAME);
    assertThat(fullNameOf(summaries, ACTOR_D_REF)).isEqualTo(ACTOR_D_NAME);
    assertThat(snapshot.path("archiveTotals").path("all").asLong()).isZero();

    final JsonNode page = getJson(mvc, token, "/api/v1/tasks");
    final JsonNode listItem = findById(itemsOf(page, "tasks"), taskId);
    assertThat(listItem).as("Aufgabe in GET /tasks. Body=" + page).isNotNull();
    assertThat(textsOf(listItem.path("assigneeIds")))
        .contains(ACTOR_D_REF.toString(), USER_X1_REF.toString());
    assertThat(textsOf(listItem.path("tagIds"))).containsExactly(tagRef.toString());
  }

  // ---- (2) Benachrichtigung in X und Generation von X ----------------------------------------

  @Test
  @DisplayName(
      "comment_in_d_notifies_x_in_x: COMMENT mit TENANT_ID=X, Liste und Snapshot von X liefern die"
          + " UUID der D-Aufgabe, Generation von X steigt, nichts in D")
  void comment_in_d_notifies_x_in_x() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID taskId = createAssignedTask(mvc, "Foreign-Inbox-Benachrichtigung", USER_X2_REF);
    final String token = tokenX(USER_X2_REF, USER_X2_LOGIN);
    final long generationBefore = generation(USER_X2_REF, TENANT_X_ID);
    assertThat(notificationCount(USER_X2_REF, TENANT_X_ID, "COMMENT")).isZero();

    postComment(mvc, tokenD(), taskId, "Kommentar von D");

    assertThat(notificationCount(USER_X2_REF, TENANT_X_ID, "COMMENT")).isEqualTo(1);
    assertThat(notificationCount(USER_X2_REF, TENANT_D_ID, "COMMENT")).isZero();
    assertThat(generation(USER_X2_REF, TENANT_X_ID))
        .as("Generation von X nach dem Kommentar")
        .isGreaterThan(generationBefore);
    assertThat(generation(USER_X2_REF, TENANT_D_ID)).isZero();

    final JsonNode list = getJson(mvc, token, "/api/v1/notifications");
    final JsonNode comment = findNotification(itemsOf(list, "notifications"), "COMMENT");
    assertThat(comment).as("COMMENT in der Liste von X. Body=" + list).isNotNull();
    assertThat(comment.path("taskId").asText())
        .as("UUID der D-Aufgabe ueber findUuidsByIds")
        .isEqualTo(taskId.toString());
    final JsonNode snapshot = getJson(mvc, token, "/api/v1/tasks/snapshot");
    assertThat(findNotification(snapshot.path("notifications").path("items"), "COMMENT"))
        .as("COMMENT im Snapshot. Body=" + snapshot)
        .isNotNull();
  }

  // ---- (3) Marker, gesehen und Mute ----------------------------------------------------------

  @Test
  @DisplayName(
      "markers_seen_and_mute_live_in_x: State-Zeile TENANT_ID=USER_TENANT_ID=X, Detail und Liste"
          + " zeigen Marker, mute unterdrueckt COMMENT, mute=false hebt es auf")
  void markers_seen_and_mute_live_in_x() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID taskId = createAssignedTask(mvc, "Foreign-Inbox-Marker", USER_X3_REF);
    final long taskDbId = taskDbId(taskId);
    final String token = tokenX(USER_X3_REF, USER_X3_LOGIN);

    for (final String marker : List.of("pin", "flag", "mute")) {
      putMarker(mvc, token, taskId, marker, true).andExpect(status().isNoContent());
    }
    mvc.perform(put("/api/v1/tasks/" + taskId + "/seen").header("Authorization", bearer(token)))
        .andExpect(status().isNoContent());

    final List<Map<String, Object>> rows =
        jdbcTemplate.queryForList(
            "SELECT TENANT_ID, USER_TENANT_ID, IS_PINNED, IS_FLAGGED, IS_MUTED, SEEN_AT"
                + " FROM [dbo].[TASK_USER_STATE] WHERE TASK_ID = ? AND USER_REF = ?",
            taskDbId,
            USER_X3_REF);
    assertThat(rows).hasSize(1);
    final Map<String, Object> row = rows.get(0);
    assertThat(((Number) row.get("TENANT_ID")).longValue()).isEqualTo(TENANT_X_ID);
    assertThat(((Number) row.get("USER_TENANT_ID")).longValue()).isEqualTo(TENANT_X_ID);
    assertThat(row.get("IS_PINNED")).isEqualTo(Boolean.TRUE);
    assertThat(row.get("IS_FLAGGED")).isEqualTo(Boolean.TRUE);
    assertThat(row.get("IS_MUTED")).isEqualTo(Boolean.TRUE);
    assertThat(row.get("SEEN_AT")).as("SEEN_AT nach seen").isNotNull();

    final JsonNode detail = getJson(mvc, token, "/api/v1/tasks/" + taskId);
    assertThat(detail.path("isPinned").asBoolean()).as("isPinned. Body=" + detail).isTrue();
    assertThat(detail.path("isFlagged").asBoolean()).as("isFlagged. Body=" + detail).isTrue();
    assertThat(detail.path("isMuted").asBoolean()).as("isMuted. Body=" + detail).isTrue();
    final JsonNode page = getJson(mvc, token, "/api/v1/tasks");
    final JsonNode listItem = findById(itemsOf(page, "tasks"), taskId);
    assertThat(listItem).as("Aufgabe in GET /tasks. Body=" + page).isNotNull();
    assertThat(listItem.path("isPinned").asBoolean()).isTrue();
    assertThat(listItem.path("isMuted").asBoolean()).isTrue();

    // Mute unterdrueckt die naechste COMMENT-Benachrichtigung, mute=false hebt es auf.
    postComment(mvc, tokenD(), taskId, "Kommentar waehrend Mute");
    assertThat(notificationCount(USER_X3_REF, TENANT_X_ID, "COMMENT")).isZero();
    putMarker(mvc, token, taskId, "mute", false).andExpect(status().isNoContent());
    postComment(mvc, tokenD(), taskId, "Kommentar nach Mute");
    assertThat(notificationCount(USER_X3_REF, TENANT_X_ID, "COMMENT")).isEqualTo(1);
  }

  // ---- (4) Beziehung beendet -----------------------------------------------------------------

  @Test
  @DisplayName(
      "ended_relationship_archives_task_and_stops_notifications: nicht aktiv, in Archiv left und"
          + " all (Zaehler), kein COMMENT, keine Marker-Links, Marker 404, Detail 200, seen 204")
  void ended_relationship_archives_task_and_stops_notifications() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID taskId = createAssignedTask(mvc, "Foreign-Inbox-Beendet", USER_W_REF, TENANT_W_UUID);
    final String token = tokenX(TENANT_W_UUID, USER_W_REF, USER_W_LOGIN);
    final JsonNode before = getJson(mvc, token, "/api/v1/tasks");
    assertThat(findById(itemsOf(before, "tasks"), taskId))
        .as("laufende Beziehung: aktiv. Body=" + before)
        .isNotNull();

    jdbcTemplate.update(
        "UPDATE [dbo].[TASK_FIRMA_DIENSTLEISTER] SET ENDE = DATEADD(day, -1, GETDATE())"
            + " WHERE ID = ?",
        PROVIDER_W_ROW_ID);

    final JsonNode active = getJson(mvc, token, "/api/v1/tasks");
    assertThat(findById(itemsOf(active, "tasks"), taskId))
        .as("beendet: nicht in der aktiven Seite. Body=" + active)
        .isNull();
    final JsonNode left = getJson(mvc, token, "/api/v1/tasks/archive?filter=left");
    assertThat(findById(itemsOf(left, "tasks"), taskId))
        .as("beendet: in Archiv left. Body=" + left)
        .isNotNull();
    final JsonNode all = getJson(mvc, token, "/api/v1/tasks/archive?filter=all");
    assertThat(findById(itemsOf(all, "tasks"), taskId))
        .as("beendet: in Archiv all. Body=" + all)
        .isNotNull();
    final JsonNode done = getJson(mvc, token, "/api/v1/tasks/archive?filter=done");
    assertThat(findById(itemsOf(done, "tasks"), taskId)).as("nicht in done").isNull();
    final JsonNode totals = getJson(mvc, token, "/api/v1/tasks/snapshot").path("archiveTotals");
    assertThat(totals.path("left").asLong()).as("left. Body=" + totals).isEqualTo(1L);
    assertThat(totals.path("all").asLong()).as("all. Body=" + totals).isEqualTo(1L);
    assertThat(totals.path("done").asLong()).as("done. Body=" + totals).isZero();

    postComment(mvc, tokenD(), taskId, "Kommentar nach Ende");
    assertThat(notificationCount(USER_W_REF, TENANT_W_ID, "COMMENT")).isZero();

    final JsonNode detail = getJson(mvc, token, "/api/v1/tasks/" + taskId);
    final JsonNode links = detail.path("_links");
    assertThat(links.path("self").path("href").isTextual()).as("self. Body=" + detail).isTrue();
    for (final String rel : List.of("pin", "flag", "mute", "update", "add-comment")) {
      assertThat(links.has(rel)).as(rel + " darf fehlen. Links=" + links).isFalse();
    }
    putMarker(mvc, token, taskId, "pin", true).andExpect(status().isNotFound());
    mvc.perform(put("/api/v1/tasks/" + taskId + "/seen").header("Authorization", bearer(token)))
        .andExpect(status().isNoContent());
    final List<Map<String, Object>> stateRows =
        jdbcTemplate.queryForList(
            "SELECT SEEN_AT FROM [dbo].[TASK_USER_STATE]"
                + " WHERE TASK_ID = ? AND USER_REF = ? AND TENANT_ID = ?",
            taskDbId(taskId),
            USER_W_REF,
            TENANT_W_ID);
    assertThat(stateRows).hasSize(1);
    assertThat(stateRows.get(0).get("SEEN_AT")).as("SEEN_AT nach seen").isNotNull();
  }

  // ---- (5) Kontrolle: D-Sicht unveraendert, nichts von X in D --------------------------------

  @Test
  @DisplayName(
      "provider_view_unchanged_and_no_rows_of_x_in_d: Marker, gesehen und Kommentar durch X"
          + " lassen Liste, Zaehler und State von D unveraendert, keine Zeilen von X in D")
  void provider_view_unchanged_and_no_rows_of_x_in_d() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID taskId = createAssignedTask(mvc, "Foreign-Inbox-Kontrolle", USER_X4_REF);
    final long taskDbId = taskDbId(taskId);
    final String tokenD = tokenD();
    final JsonNode snapshotBefore = getJson(mvc, tokenD, "/api/v1/tasks/snapshot");
    final long generationD = generation(ACTOR_D_REF, TENANT_D_ID);
    final int stateRowsD = userStateRows(taskDbId, ACTOR_D_REF, TENANT_D_ID);

    final String token = tokenX(USER_X4_REF, USER_X4_LOGIN);
    for (final String marker : List.of("pin", "flag", "mute")) {
      putMarker(mvc, token, taskId, marker, true).andExpect(status().isNoContent());
    }
    mvc.perform(put("/api/v1/tasks/" + taskId + "/seen").header("Authorization", bearer(token)))
        .andExpect(status().isNoContent());

    final JsonNode snapshotAfter = getJson(mvc, tokenD, "/api/v1/tasks/snapshot");
    final JsonNode itemBefore = findById(snapshotBefore.path("tasks").path("items"), taskId);
    final JsonNode itemAfter = findById(snapshotAfter.path("tasks").path("items"), taskId);
    assertThat(itemBefore).as("Aufgabe in der D-Inbox vorher").isNotNull();
    assertThat(itemAfter).as("Aufgabe in der D-Inbox nachher").isNotNull();
    assertThat(itemAfter.path("isPinned").asBoolean()).as("Marker von X nicht in D").isFalse();
    assertThat(itemAfter.path("isMuted").asBoolean()).isFalse();
    assertThat(textsOf(itemAfter.path("assigneeIds")))
        .containsExactlyInAnyOrderElementsOf(textsOf(itemBefore.path("assigneeIds")));
    // Die fremde Assignee aus X steht auch in der Inbox von D (Szenario 8).
    assertThat(textsOf(itemAfter.path("assigneeIds")))
        .containsExactlyInAnyOrder(ACTOR_D_REF.toString(), USER_X4_REF.toString());
    assertThat(snapshotAfter.path("archiveTotals")).isEqualTo(snapshotBefore.path("archiveTotals"));
    assertThat(generation(ACTOR_D_REF, TENANT_D_ID)).isEqualTo(generationD);
    assertThat(userStateRows(taskDbId, ACTOR_D_REF, TENANT_D_ID)).isEqualTo(stateRowsD);

    // Keine Zeile von X in D: State, Generation und Benachrichtigung liegen allein in X.
    assertThat(userStateRowsOf(USER_X4_REF, TENANT_D_ID)).isZero();
    assertThat(userStateRowsOf(USER_X4_REF, TENANT_X_ID)).isPositive();
    assertThat(generation(USER_X4_REF, TENANT_D_ID)).isZero();
    assertThat(notificationRowsOf(USER_X4_REF, TENANT_D_ID)).isZero();
  }

  // ---- (6) Selbstheilung: Bestandszeile ohne State in X --------------------------------------

  @Test
  @DisplayName(
      "legacy_row_without_state_heals_into_active_inbox: aktive fremde Zeile ohne State in X (vor"
          + " dem Thema angelegt) erscheint nach dem ersten Lesen in der aktiven Inbox, der State"
          + " liegt danach genau einmal in X, ein weiteres Lesen aendert nichts")
  void legacy_row_without_state_heals_into_active_inbox() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID taskId = createAssignedTask(mvc, "Foreign-Inbox-Bestand", USER_X5_REF);
    final long taskDbId = taskDbId(taskId);
    // Bestandszeile von vor dem Thema nachstellen: die Teilnehmerzeile bleibt, der State fehlt.
    jdbcTemplate.update(
        "DELETE FROM [dbo].[TASK_USER_STATE] WHERE TASK_ID = ? AND USER_REF = ? AND TENANT_ID = ?",
        taskDbId,
        USER_X5_REF,
        TENANT_X_ID);
    assertThat(userStateRows(taskDbId, USER_X5_REF, TENANT_X_ID)).as("State entfernt").isZero();
    final String token = tokenX(USER_X5_REF, USER_X5_LOGIN);

    final JsonNode page = getJson(mvc, token, "/api/v1/tasks");

    assertThat(findById(itemsOf(page, "tasks"), taskId))
        .as("selbstgeheilt: Aufgabe in der aktiven Inbox. Body=" + page)
        .isNotNull();
    assertThat(userStateRows(taskDbId, USER_X5_REF, TENANT_X_ID))
        .as("State in X angelegt")
        .isEqualTo(1);
    assertThat(userStateRows(taskDbId, USER_X5_REF, TENANT_D_ID)).as("nichts in D").isZero();
    final JsonNode snapshot = getJson(mvc, token, "/api/v1/tasks/snapshot");
    assertThat(findById(snapshot.path("tasks").path("items"), taskId))
        .as("auch im Snapshot. Body=" + snapshot)
        .isNotNull();
    assertThat(userStateRows(taskDbId, USER_X5_REF, TENANT_X_ID))
        .as("idempotent: weiterhin genau ein State")
        .isEqualTo(1);
  }

  // ---- (7) Dieselbe Person in zwei Firmen: Antwort und Erwaehnung je Firma -------------------

  @Test
  @DisplayName(
      "same_user_in_two_firms_mention_and_reply_in_each: u ist fremd schreibend in X und Y; die"
          + " Antwort von D mit Erwaehnung ergibt je Firma genau ein REPLY und keine MENTION; nach"
          + " dem Ende von Y erreicht eine Erwaehnung nur noch X; keine Aufnahme ueber Erwaehnung")
  void same_user_in_two_firms_mention_and_reply_in_each() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID taskId = createAssignedTask(mvc, "Foreign-Inbox-Zwei-Firmen", USER_U_REF);
    final long taskDbId = taskDbId(taskId);
    // Zweite Beteiligung derselben UUID in Firma Y. Die Zuweisung kennt je UUID nur eine Firma (ein
    // Firmenwechsel waehlt die alte Zeile ab), deshalb die Zeile (Y, u) per JDBC: PERSON, ACTIVE,
    // nicht ausgetreten, Teilnehmerin ohne Assignee-Flag, im Mandanten der Aufgabe D.
    insertForeignParticipant(PARTICIPANT_U_IN_Y_ROW_ID, taskDbId, USER_U_REF, TENANT_Y_ID);
    final int participantRowsBefore = participantRows(taskDbId);

    // u kommentiert als (X, u) die D-Aufgabe.
    final UUID parent =
        postCommentForId(
            mvc, tokenX(USER_U_REF, USER_U_LOGIN), taskId, Map.of("text", "Kommentar von u aus X"));
    final int xBeforeReply = notificationRowsOf(USER_U_REF, TENANT_X_ID);
    final int yBeforeReply = notificationRowsOf(USER_U_REF, TENANT_Y_ID);

    // D antwortet und erwaehnt u: je (Firma, UUID) hat REPLY Vorrang vor MENTION.
    postCommentForId(
        mvc,
        tokenD(),
        taskId,
        Map.of(
            "text", "Antwort von D an u",
            "parentCommentId", parent.toString(),
            "mentions", List.of(USER_U_REF.toString())));

    assertThat(notificationRowsOf(USER_U_REF, TENANT_X_ID) - xBeforeReply)
        .as("Antwort: genau eine Benachrichtigung in X")
        .isEqualTo(1);
    assertThat(notificationRowsOf(USER_U_REF, TENANT_Y_ID) - yBeforeReply)
        .as("Antwort: genau eine Benachrichtigung in Y")
        .isEqualTo(1);
    assertThat(notificationCount(USER_U_REF, TENANT_X_ID, "REPLY")).isEqualTo(1);
    assertThat(notificationCount(USER_U_REF, TENANT_Y_ID, "REPLY")).isEqualTo(1);
    assertThat(notificationCount(USER_U_REF, TENANT_X_ID, "MENTION")).as("Vorrang X").isZero();
    assertThat(notificationCount(USER_U_REF, TENANT_Y_ID, "MENTION")).as("Vorrang Y").isZero();
    assertThat(notificationRowsOf(USER_U_REF, TENANT_D_ID)).as("nichts in D").isZero();
    assertThat(participantRows(taskDbId))
        .as("Erwaehnung nimmt niemanden auf (Antwort)")
        .isEqualTo(participantRowsBefore);

    // Beziehung D-Y endet (wie in Szenario 4); erneute Erwaehnung durch D.
    jdbcTemplate.update(
        "UPDATE [dbo].[TASK_FIRMA_DIENSTLEISTER] SET ENDE = DATEADD(day, -1, GETDATE())"
            + " WHERE ID = ?",
        PROVIDER_Y_ROW_ID);
    final int xBeforeMention = notificationRowsOf(USER_U_REF, TENANT_X_ID);
    final int yBeforeMention = notificationRowsOf(USER_U_REF, TENANT_Y_ID);

    postCommentForId(
        mvc,
        tokenD(),
        taskId,
        Map.of("text", "Nochmals an u", "mentions", List.of(USER_U_REF.toString())));

    assertThat(notificationRowsOf(USER_U_REF, TENANT_X_ID) - xBeforeMention)
        .as("Erwaehnung nach Ende von Y: genau eine Benachrichtigung in X")
        .isEqualTo(1);
    assertThat(notificationCount(USER_U_REF, TENANT_X_ID, "MENTION"))
        .as("MENTION vor COMMENT in X")
        .isEqualTo(1);
    assertThat(notificationRowsOf(USER_U_REF, TENANT_Y_ID) - yBeforeMention)
        .as("beendete Beziehung: nichts in Y")
        .isZero();
    assertThat(notificationRowsOf(USER_U_REF, TENANT_D_ID)).as("nichts in D").isZero();
    assertThat(participantRows(taskDbId))
        .as("Erwaehnung nimmt niemanden auf (nach Ende von Y)")
        .isEqualTo(participantRowsBefore);
  }

  // ---- (8) Inbox des Eigentuemers D zeigt fremde Teilnehmer ----------------------------------

  @Test
  @DisplayName(
      "provider_snapshot_shows_foreign_participants: Snapshot und GET /tasks von D zeigen die"
          + " fremden Personen aus X mit Namen und in assigneeIds/participantIds, eine ausgetretene"
          + " fremde Zeile erscheint nicht")
  void provider_snapshot_shows_foreign_participants() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID taskId = createAssignedTask(mvc, "Foreign-Inbox-D-Snapshot", USER_X6_REF);
    final long taskDbId = taskDbId(taskId);
    insertForeignParticipant(PARTICIPANT_X7_ROW_ID, taskDbId, USER_X7_REF, TENANT_X_ID);
    insertExitedForeignParticipant(PARTICIPANT_X8_ROW_ID, taskDbId, USER_X8_REF, TENANT_X_ID);
    final String tokenD = tokenD();

    final JsonNode snapshot = getJson(mvc, tokenD, "/api/v1/tasks/snapshot");
    final JsonNode item = findById(snapshot.path("tasks").path("items"), taskId);
    assertThat(item).as("Aufgabe in der D-Inbox. Body=" + snapshot).isNotNull();
    assertThat(item.path("createdById").asText()).isEqualTo(ACTOR_D_REF.toString());
    assertThat(textsOf(item.path("assigneeIds")))
        .as("fremde Assignee aus X. Body=" + item)
        .containsExactlyInAnyOrder(ACTOR_D_REF.toString(), USER_X6_REF.toString());
    assertThat(textsOf(item.path("participantIds")))
        .as("fremde Beteiligte aus X, ohne ausgetretene Zeile. Body=" + item)
        .containsExactly(USER_X7_REF.toString());
    final JsonNode summaries = snapshot.path("participantSummaries");
    assertThat(fullNameOf(summaries, ACTOR_D_REF)).isEqualTo(ACTOR_D_NAME);
    assertThat(fullNameOf(summaries, USER_X6_REF))
        .as("Name der fremden Assignee aus PROD_BENUTZER in X. Body=" + summaries)
        .isEqualTo(USER_X6_NAME);
    assertThat(fullNameOf(summaries, USER_X7_REF))
        .as("Name der fremden Beteiligten. Body=" + summaries)
        .isEqualTo(USER_X7_NAME);
    assertThat(fullNameOf(summaries, USER_X8_REF))
        .as("ausgetretene fremde Person nicht in den Summaries. Body=" + summaries)
        .isNull();

    final JsonNode page = getJson(mvc, tokenD, "/api/v1/tasks");
    final JsonNode listItem = findById(itemsOf(page, "tasks"), taskId);
    assertThat(listItem).as("Aufgabe in GET /tasks von D. Body=" + page).isNotNull();
    assertThat(textsOf(listItem.path("assigneeIds")))
        .containsExactlyInAnyOrder(ACTOR_D_REF.toString(), USER_X6_REF.toString());
    assertThat(textsOf(listItem.path("participantIds")))
        .containsExactly(USER_X7_REF.toString());
  }

  // ---- Hilfsmethoden -------------------------------------------------------------------------

  private MockMvc buildMvc() {
    return MockMvcBuilders.webAppContextSetup(webApplicationContext)
        .apply(SecurityMockMvcConfigurers.springSecurity())
        .build();
  }

  private static String bearer(final String token) {
    return "Bearer " + token;
  }

  private static String tokenD() {
    return buildJwtWithAuthority(TENANT_D_UUID, ACTOR_D_REF, ACTOR_D_LOGIN);
  }

  private static String tokenX(final UUID userRef, final String login) {
    return tokenX(TENANT_X_UUID, userRef, login);
  }

  private static String tokenX(final UUID firm, final UUID userRef, final String login) {
    return buildJwtWithAuthority(firm, userRef, login);
  }

  /** D legt eine Aufgabe mit Katalog-Tag an und weist sich und den Nutzer aus X zu. */
  private UUID createAssignedTask(final MockMvc mvc, final String title, final UUID userRef)
      throws Exception {
    return createAssignedTask(mvc, title, userRef, TENANT_X_UUID);
  }

  private UUID createAssignedTask(
      final MockMvc mvc, final String title, final UUID userRef, final UUID firm) throws Exception {
    final ObjectMapper om = new ObjectMapper();
    final String tokenD = tokenD();
    final Map<String, Object> createBody = new HashMap<>();
    createBody.put("title", title);
    createBody.put("tagIds", List.of(tagRef.toString()));
    final String response =
        mvc.perform(
                post("/api/v1/tasks")
                    .header("Authorization", bearer(tokenD))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(om.writeValueAsString(createBody)))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    final UUID taskId = UUID.fromString(om.readTree(response).get("id").asText());

    final Map<String, Object> body = new HashMap<>();
    body.put("assignees", List.of(ACTOR_D_REF.toString(), userRef.toString()));
    body.put("assigneeFirms", Map.of(userRef.toString(), firm.toString()));
    mvc.perform(
            put("/api/v1/tasks/" + taskId + "/assignees")
                .header("Authorization", bearer(tokenD))
                .contentType(MediaType.APPLICATION_JSON)
                .content(om.writeValueAsString(body)))
        .andExpect(status().isNoContent());
    return taskId;
  }

  private static void postComment(
      final MockMvc mvc, final String token, final UUID taskId, final String text)
      throws Exception {
    mvc.perform(
            post("/api/v1/tasks/" + taskId + "/comments")
                .header("Authorization", bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(new ObjectMapper().writeValueAsString(Map.of("text", text))))
        .andExpect(status().isCreated());
  }

  /** POST eines Kommentars mit beliebigem Body (201); liefert die externe ID des Kommentars. */
  private static UUID postCommentForId(
      final MockMvc mvc, final String token, final UUID taskId, final Map<String, Object> body)
      throws Exception {
    final ObjectMapper om = new ObjectMapper();
    final String response =
        mvc.perform(
                post("/api/v1/tasks/" + taskId + "/comments")
                    .header("Authorization", bearer(token))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(om.writeValueAsString(body)))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(om.readTree(response).get("id").asText());
  }

  /**
   * Fremde Teilnehmerzeile (PERSON, ACTIVE, nicht ausgetreten, ohne Assignee-Flag) im Mandanten der
   * Aufgabe D mit {@code PARTICIPANT_TENANT_ID} = Firma.
   */
  private void insertForeignParticipant(
      final long partId, final long taskDbId, final UUID ref, final long firmTenantId) {
    jdbcTemplate.update(
        "INSERT INTO [dbo].[TASK_PARTICIPANT] "
            + "(ID, ENTITY_STATUS, ANGELEGT_VON, ANGELEGT_AM, EXTERNALID, VERSION, TENANT_ID,"
            + " TASK_ID, PARTICIPANT_REF, PARTICIPANT_KIND, PARTICIPANT_TENANT_ID, CREATOR_FLAG,"
            + " ASSIGNEE_FLAG, PARTICIPANT_FLAG, EXIT_KIND, EXIT_AT) "
            + "VALUES (?, 'ACTIVE', 'it', GETDATE(), NEWID(), 1, ?, ?, ?, 'PERSON', ?, 0, 0, 1,"
            + " NULL, NULL)",
        partId,
        TENANT_D_ID,
        taskDbId,
        ref,
        firmTenantId);
  }

  /**
   * Ausgetretene fremde Teilnehmerzeile (PERSON, ACTIVE, {@code EXIT_KIND = UNSUBSCRIBED} seit einer
   * Minute, ohne Assignee-Flag) im Mandanten der Aufgabe D.
   */
  private void insertExitedForeignParticipant(
      final long partId, final long taskDbId, final UUID ref, final long firmTenantId) {
    jdbcTemplate.update(
        "INSERT INTO [dbo].[TASK_PARTICIPANT] "
            + "(ID, ENTITY_STATUS, ANGELEGT_VON, ANGELEGT_AM, EXTERNALID, VERSION, TENANT_ID,"
            + " TASK_ID, PARTICIPANT_REF, PARTICIPANT_KIND, PARTICIPANT_TENANT_ID, CREATOR_FLAG,"
            + " ASSIGNEE_FLAG, PARTICIPANT_FLAG, EXIT_KIND, EXIT_AT) "
            + "VALUES (?, 'ACTIVE', 'it', DATEADD(minute, -2, GETDATE()), NEWID(), 1, ?, ?, ?,"
            + " 'PERSON', ?, 0, 0, 1, 'UNSUBSCRIBED', DATEADD(minute, -1, GETDATE()))",
        partId,
        TENANT_D_ID,
        taskDbId,
        ref,
        firmTenantId);
  }

  /** Anzahl aller Teilnehmerzeilen einer Aufgabe (alle Mandanten, alle Status). */
  private int participantRows(final long taskDbId) {
    return jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM [dbo].[TASK_PARTICIPANT] WHERE TASK_ID = ?", Integer.class, taskDbId);
  }

  /** PUT eines Markers ({@code pin}, {@code flag}, {@code mute}) mit gesetztem {@code value}. */
  private static ResultActions putMarker(
      final MockMvc mvc,
      final String token,
      final UUID taskId,
      final String marker,
      final boolean value)
      throws Exception {
    return mvc.perform(
        put("/api/v1/tasks/" + taskId + "/" + marker)
            .header("Authorization", bearer(token))
            .contentType(MediaType.APPLICATION_JSON)
            .content(new ObjectMapper().writeValueAsString(Map.of("value", value))));
  }

  /** GET mit 200 und geparstem Body. */
  private static JsonNode getJson(final MockMvc mvc, final String token, final String path)
      throws Exception {
    final String body =
        mvc.perform(get(path).header("Authorization", bearer(token)))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return new ObjectMapper().readTree(body);
  }

  /**
   * Items einer HAL-Collection ({@code _embedded.<rel>}), toleranter Fallback auf {@code content}
   * und {@code items}; leer, wenn nichts vorhanden ist.
   */
  private static JsonNode itemsOf(final JsonNode page, final String rel) {
    final JsonNode embedded = page.path("_embedded").path(rel);
    if (embedded.isArray()) {
      return embedded;
    }
    for (final String field : List.of("content", "items")) {
      if (page.path(field).isArray()) {
        return page.path(field);
      }
    }
    return new ObjectMapper().createArrayNode();
  }

  /** Das Element mit {@code id == taskId} oder {@code null}. */
  private static JsonNode findById(final JsonNode items, final UUID taskId) {
    for (final JsonNode item : items) {
      if (taskId.toString().equals(item.path("id").asText())) {
        return item;
      }
    }
    return null;
  }

  /** Die erste Benachrichtigung mit dem Typ-CODE oder {@code null}. */
  private static JsonNode findNotification(final JsonNode items, final String typeCode) {
    for (final JsonNode item : items) {
      if (typeCode.equals(item.path("typeCode").asText())) {
        return item;
      }
    }
    return null;
  }

  private static List<String> textsOf(final JsonNode array) {
    final List<String> texts = new java.util.ArrayList<>();
    for (final JsonNode node : array) {
      texts.add(node.asText());
    }
    return texts;
  }

  /** Anzeigename der Person in {@code participantSummaries} oder {@code null}. */
  private static String fullNameOf(final JsonNode summaries, final UUID userRef) {
    for (final JsonNode summary : summaries) {
      if (userRef.toString().equals(summary.path("userRef").asText())) {
        return summary.path("fullName").asText();
      }
    }
    return null;
  }

  /** Interne TASK.ID zur externen UUID. */
  private long taskDbId(final UUID taskExternalId) {
    return jdbcTemplate.queryForObject(
        "SELECT ID FROM [dbo].[TASK] WHERE EXTERNALID = ?", Long.class, taskExternalId);
  }

  /** Anzahl der Benachrichtigungen eines Typ-CODEs fuer einen Empfaenger im Mandanten. */
  private int notificationCount(final UUID recipientRef, final long tenantId, final String code) {
    return jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM [dbo].[TASK_NOTIFICATION] n"
            + " JOIN [dbo].[DIC_NOTIFICATION_TYPE] d ON n.TYPE_ID = d.ID"
            + " WHERE n.RECIPIENT_REF = ? AND n.TENANT_ID = ? AND d.CODE = ?",
        Integer.class,
        recipientRef,
        tenantId,
        code);
  }

  /** Anzahl aller Benachrichtigungen eines Empfaengers im Mandanten. */
  private int notificationRowsOf(final UUID recipientRef, final long tenantId) {
    return jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM [dbo].[TASK_NOTIFICATION] WHERE RECIPIENT_REF = ? AND TENANT_ID = ?",
        Integer.class,
        recipientRef,
        tenantId);
  }

  /** Inbox-Generation der Person im Mandanten; 0, wenn keine Zeile existiert. */
  private long generation(final UUID userRef, final long tenantId) {
    final List<Long> rows =
        jdbcTemplate.queryForList(
            "SELECT GENERATION FROM [dbo].[TASK_INBOX_GENERATION]"
                + " WHERE USER_REF = ? AND TENANT_ID = ?",
            Long.class,
            userRef,
            tenantId);
    return rows.isEmpty() ? 0L : rows.get(0);
  }

  /** Anzahl der TASK_USER_STATE-Zeilen einer Person an einer Aufgabe im Mandanten. */
  private int userStateRows(final long taskDbId, final UUID userRef, final long tenantId) {
    return jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM [dbo].[TASK_USER_STATE]"
            + " WHERE TASK_ID = ? AND USER_REF = ? AND TENANT_ID = ?",
        Integer.class,
        taskDbId,
        userRef,
        tenantId);
  }

  /** Anzahl der TASK_USER_STATE-Zeilen einer Person im Mandanten, aufgabenunabhaengig. */
  private int userStateRowsOf(final UUID userRef, final long tenantId) {
    return jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM [dbo].[TASK_USER_STATE] WHERE USER_REF = ? AND TENANT_ID = ?",
        Integer.class,
        userRef,
        tenantId);
  }

  private static String buildJwtWithAuthority(
      final UUID tenantUuid, final UUID userUuid, final String loginName) {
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
        .claim(
            "authorities",
            List.of(
                "task-management:TASK_WRITE",
                "task-management:TASK_READ",
                "task-management:NOTIFICATION_READ",
                "task-management:NOTIFICATION_WRITE"))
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

  private static void seedBenutzerIfAbsent(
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

  /**
   * Laufender Dienstleister-Zeitraum (seit vorgestern, ohne Ende) in der Projektion {@code
   * TASK_FIRMA_DIENSTLEISTER}; uebrige Basisspalten per Default. Beginn vorgestern, damit ein im
   * Test gesetztes Ende „gestern“ nach dem Beginn liegt.
   */
  private static void seedProviderIfAbsent(
      final JdbcTemplate jt,
      final long id,
      final long firmTenantId,
      final UUID firmRef,
      final UUID providerRef) {
    jt.update(
        "IF NOT EXISTS (SELECT 1 FROM [dbo].[TASK_FIRMA_DIENSTLEISTER] WHERE ID = ?) "
            + "INSERT INTO [dbo].[TASK_FIRMA_DIENSTLEISTER] "
            + "(ID, TENANT_ID, FIRMA_REF, DIENSTLEISTER_REF, BEGINN, ENDE) "
            + "VALUES (?, ?, ?, ?, DATEADD(day, -2, GETDATE()), NULL)",
        id,
        id,
        firmTenantId,
        firmRef,
        providerRef);
  }

  /** Globaler Katalog-Tag (SYSTEM_PUBLIC, Mandant 0); liefert seine externe ID. */
  private static UUID seedGlobalTag(final JdbcTemplate jt, final long id, final String name) {
    jt.update(
        "IF NOT EXISTS (SELECT 1 FROM [dbo].[TASK_TAG] WHERE ID = ?) "
            + "INSERT INTO [dbo].[TASK_TAG] "
            + "(ID, ENTITY_STATUS, EXTERNALID, VERSION, TENANT_ID, BEZEICHNUNG, ENTRY_TYPE,"
            + " GUELTIG_VON, SEVERITY_ID) "
            + "VALUES (?, 'ACTIVE', ?, 1, 0, ?, 'SYSTEM_PUBLIC', CAST(GETDATE() AS DATE), 601)",
        id,
        id,
        UUID.randomUUID(),
        name);
    return jt.queryForObject(
        "SELECT EXTERNALID FROM [dbo].[TASK_TAG] WHERE ID = ?", UUID.class, id);
  }

  private static String toPem(final byte[] der) {
    final String base64 =
        java.util.Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(der);
    return "-----BEGIN PUBLIC KEY-----\n" + base64 + "\n-----END PUBLIC KEY-----";
  }

  // ---- IT-Context: wie ForeignParticipantAccessIT (voller Autoconfig-Graph fuer die Links) ---

  @SpringBootConfiguration
  @org.springframework.boot.autoconfigure.EnableAutoConfiguration(
      exclude = {
        org.springframework.boot.autoconfigure.data.jdbc.JdbcRepositoriesAutoConfiguration.class
      })
  @org.springframework.boot.autoconfigure.AutoConfigurationPackage(
      basePackages = {
        "de.brasi.nova.taskmanagement.entity",
        "de.brasi.nova.taskmanagement.repository",
        "de.brasi.nova.taskmanagement.refentity",
      })
  @ComponentScan(
      basePackages = {
        "de.brasi.nova.taskmanagement.resolver",
        "de.brasi.nova.taskmanagement.task",
        "de.brasi.nova.taskmanagement.participant",
        "de.brasi.nova.taskmanagement.comment",
        "de.brasi.nova.taskmanagement.attachment",
        "de.brasi.nova.taskmanagement.inbox",
        "de.brasi.nova.taskmanagement.tag",
        "de.brasi.nova.taskmanagement.notification",
        "de.brasi.nova.taskmanagement.push",
        "de.brasi.nova.taskmanagement.refentity",
        "de.brasi.nova.taskmanagement.repository",
        "de.brasi.nova.taskmanagement.security",
        "de.brasi.nova.taskmanagement.time",
      },
      excludeFilters = {
        @ComponentScan.Filter(
            type = FilterType.ANNOTATION,
            classes = SpringBootConfiguration.class),
        // Test-only Security-Probes (security.it) explizit ausschliessen.
        @ComponentScan.Filter(
            type = FilterType.REGEX,
            pattern = "de\\.brasi\\.nova\\.taskmanagement\\.security\\.it\\..*")
      })
  @EnableTransactionManagement
  @io.keel.framework.persistence.factory.EnableNovaRepositories(
      basePackages = {
        "de.brasi.nova.taskmanagement.entity",
        "de.brasi.nova.taskmanagement.repository",
        "de.brasi.nova.taskmanagement.refentity",
      })
  @org.springframework.context.annotation.Import({
    de.brasi.nova.taskmanagement.push.NoOpInboxSignalConfig.class,
    // Intake #190: CommentService haengt am DivisionMentionResolver (Paket division).
    de.brasi.nova.taskmanagement.division.DivisionMentionItWiring.class,
  })
  static class ItConfig {

    @Bean
    io.keel.framework.api.security.AuditorProvider foreignInboxAuditorProvider() {
      return () -> "foreign-inbox-it";
    }
  }
}
