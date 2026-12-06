package de.brasi.nova.taskmanagement.participant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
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
 * Integration-Test fuer den Zugriff fremder Teilnehmer (Intake #153, Thema 5, Schritt B6) gegen
 * echtes MSSQL (Wegwerf-DB) ueber die REST-API.
 *
 * <p>Dienstleister D legt eine Aufgabe an und nimmt einen Nutzer seiner betreuten Firma X mit
 * {@code participantFirms} auf. Mit einem JWT im Kontext X beweist der Test:
 *
 * <ul>
 *   <li>Detail 200 mit {@code update}/{@code add-comment} und {@code pin}/{@code flag}/{@code
 *       mute}, ohne {@code participants}/{@code assignees}; Tags von D sichtbar mit {@code
 *       removable=false} (Thema 6), {@code source} fehlt (Entscheid 8c)
 *   <li>Kommentare lesen 200, Titel patchen 204 (Verlauf in D), {@code tagIds: []} laesst die
 *       Zuordnungen des Dienstleisters unveraendert (Thema 6, loest 8b ab), Kommentar anlegen 201
 *   <li>Beteiligte aufnehmen 403; {@code pin}/{@code flag}/{@code mute} 204 mit {@code
 *       TASK_USER_STATE}-Zeile und gesetzten Markern in X (Detail liest sie aus X), „gesehen“ 204
 *       setzt {@code SEEN_AT} in X; nie eine Zeile in D
 *   <li>Kommentarliste: ein Kommentar von D ist fuer X neu, nach seen {@code isNew=false}
 *   <li>Austritt mit Uebergabe an ein echtes D-Mitglied 204 (der Mitgliedscheck laeuft unter D)
 *   <li>beendete Beziehung: Detail 200 ohne Schreib-Links, Patch, Kommentar und {@code pin} 404,
 *       „gesehen“ 204 mit {@code SEEN_AT} in X
 *   <li>Nutzer einer nicht betreuten Firma Y und Nutzer der von E betreuten Firma Z: 404
 * </ul>
 *
 * <p>Der Kontext bootet wie {@code TaskDetailAffordanceIT} den vollen Autoconfig-Graph (sonst
 * entstehen keine HATEOAS-Links) und laedt zusaetzlich {@link FirmRelationReadService}; die
 * Dienstleister-Projektion ({@code TASK_FIRMA_DIENSTLEISTER}) wird per JDBC befuellt. Die beendete
 * Beziehung laeuft ueber eine eigene Firma W, damit die uebrigen Faelle unabhaengig bleiben.
 *
 * <p>Uebersprungen, wenn kein MSSQL-Zugang konfiguriert ist ({@link RefSchemaItEnabled}).
 */
@SpringBootTest(
    classes = {ForeignParticipantAccessIT.ItConfig.class, FirmRelationReadService.class},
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
class ForeignParticipantAccessIT {

  private static final String TEST_KID = "foreign-access-it-key";

  /** Dienstleister D: Eigentuemer der Aufgaben, betreut X und W. */
  private static final long TENANT_D_ID = 1560L;

  private static final UUID TENANT_D_UUID = UUID.randomUUID();

  /** Firma X: von D betreut (laufend). */
  private static final long TENANT_X_ID = 1561L;

  private static final UUID TENANT_X_UUID = UUID.randomUUID();

  /** Firma Y: ohne Dienstleister. */
  private static final long TENANT_Y_ID = 1562L;

  private static final UUID TENANT_Y_UUID = UUID.randomUUID();

  /** Zweiter Dienstleister E: betreut Z. */
  private static final long TENANT_E_ID = 1563L;

  private static final UUID TENANT_E_UUID = UUID.randomUUID();

  /** Firma Z: von E betreut. */
  private static final long TENANT_Z_ID = 1564L;

  private static final UUID TENANT_Z_UUID = UUID.randomUUID();

  /** Firma W: von D betreut; die Beziehung wird im Test beendet. */
  private static final long TENANT_W_ID = 1565L;

  private static final UUID TENANT_W_UUID = UUID.randomUUID();

  /** Projektionszeile D betreut W (wird im Test beendet). */
  private static final long PROVIDER_W_ROW_ID = 1582L;

  private static final UUID ACTOR_D_REF = UUID.randomUUID();
  private static final String ACTOR_D_LOGIN = "foreign-access-actor-d@brasi.de";
  private static final long ACTOR_D_DB_ID = 1570L;

  private static final UUID MEMBER_D_REF = UUID.randomUUID();
  private static final String MEMBER_D_LOGIN = "foreign-access-member-d@brasi.de";
  private static final long MEMBER_D_DB_ID = 1571L;

  private static final UUID USER_X_REF = UUID.randomUUID();
  private static final String USER_X_LOGIN = "foreign-access-user-x@brasi.de";
  private static final long USER_X_DB_ID = 1572L;

  private static final UUID USER_Y_REF = UUID.randomUUID();
  private static final String USER_Y_LOGIN = "foreign-access-user-y@brasi.de";
  private static final long USER_Y_DB_ID = 1573L;

  private static final UUID USER_Z_REF = UUID.randomUUID();
  private static final String USER_Z_LOGIN = "foreign-access-user-z@brasi.de";
  private static final long USER_Z_DB_ID = 1574L;

  private static final UUID USER_W_REF = UUID.randomUUID();
  private static final String USER_W_LOGIN = "foreign-access-user-w@brasi.de";
  private static final long USER_W_DB_ID = 1575L;

  /** Globaler Katalog-Tag, den D an die Aufgabe haengt. */
  private static final long TAG_DB_ID = 1590L;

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
      pemTempFile = Files.createTempFile("foreign-access-it-jwk-", ".pem");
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
    seedFirmaIfAbsent(jt, TENANT_Y_ID, TENANT_Y_UUID);
    seedFirmaIfAbsent(jt, TENANT_E_ID, TENANT_E_UUID);
    seedFirmaIfAbsent(jt, TENANT_Z_ID, TENANT_Z_UUID);
    seedFirmaIfAbsent(jt, TENANT_W_ID, TENANT_W_UUID);
    // Dienstleister-Projektion: D betreut X und W, E betreut Z (laufend seit vorgestern)
    seedProviderIfAbsent(jt, 1580L, TENANT_X_ID, TENANT_X_UUID, TENANT_D_UUID);
    seedProviderIfAbsent(jt, 1581L, TENANT_Z_ID, TENANT_Z_UUID, TENANT_E_UUID);
    seedProviderIfAbsent(jt, PROVIDER_W_ROW_ID, TENANT_W_ID, TENANT_W_UUID, TENANT_D_UUID);
    seedBenutzerIfAbsent(jt, ACTOR_D_DB_ID, ACTOR_D_REF, ACTOR_D_LOGIN, TENANT_D_ID);
    seedBenutzerIfAbsent(jt, MEMBER_D_DB_ID, MEMBER_D_REF, MEMBER_D_LOGIN, TENANT_D_ID);
    seedBenutzerIfAbsent(jt, USER_X_DB_ID, USER_X_REF, USER_X_LOGIN, TENANT_X_ID);
    seedBenutzerIfAbsent(jt, USER_Y_DB_ID, USER_Y_REF, USER_Y_LOGIN, TENANT_Y_ID);
    seedBenutzerIfAbsent(jt, USER_Z_DB_ID, USER_Z_REF, USER_Z_LOGIN, TENANT_Z_ID);
    seedBenutzerIfAbsent(jt, USER_W_DB_ID, USER_W_REF, USER_W_LOGIN, TENANT_W_ID);
    tagRef = seedGlobalTag(jt, TAG_DB_ID, "Foreign-Access-IT-Tag");
  }

  // ---- Fall 1: Detail im Fremdpfad (Links, Tags 8b, Quelle 8c) ------------------------------

  @Test
  @DisplayName(
      "fremder_teilnehmer_sieht_detail_mit_schreib_und_marker_links_ohne_pflege: 200,"
          + " update/add-comment/pin/flag/mute, keine participants/assignees, Tags von D, ohne"
          + " source")
  void fremder_teilnehmer_sieht_detail_mit_schreib_und_marker_links_ohne_pflege() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID taskId = createTaskWithForeignParticipant(mvc, "Foreign-Access-Detail");

    final JsonNode root = getDetail(mvc, tokenX(), taskId);

    final JsonNode links = root.path("_links");
    assertThat(links.path("self").path("href").isTextual()).as("self. Body=" + root).isTrue();
    assertThat(links.has("update")).as("update. Links=" + links).isTrue();
    assertThat(links.has("add-comment")).as("add-comment. Links=" + links).isTrue();
    for (final String rel : List.of("pin", "flag", "mute")) {
      assertThat(links.has(rel)).as(rel + " muss da sein. Links=" + links).isTrue();
    }
    for (final String rel : List.of("participants", "assignees")) {
      assertThat(links.has(rel)).as(rel + " darf fehlen. Links=" + links).isFalse();
    }
    final JsonNode tags = root.path("tags");
    assertThat(tags.isArray()).as("tags. Body=" + root).isTrue();
    assertThat(tags.size()).isEqualTo(1);
    assertThat(tags.get(0).path("id").asText()).isEqualTo(tagRef.toString());
    assertThat(tags.get(0).path("removable").isBoolean()).as("removable. Tag=" + tags).isTrue();
    assertThat(tags.get(0).path("removable").asBoolean())
        .as("Zuordnung von D fuer X nicht entfernbar (Thema 6)")
        .isFalse();
    assertThat(root.path("source").isMissingNode() || root.path("source").isNull())
        .as("source im Fremdpfad ausgeblendet. Body=" + root)
        .isTrue();
    // Teil 2: die persoenliche Zeile des fremden Teilnehmers liegt in seiner Firma X, nie in D.
    assertThat(userStateRowsInTenant(USER_X_REF, TENANT_D_ID)).isZero();
    assertThat(userStateRowsInTenant(USER_X_REF, TENANT_X_ID)).isPositive();
  }

  @Test
  @DisplayName(
      "detail_nennt_firma_je_beteiligung: memberships mit Ersteller in D und fremdem Teilnehmer"
          + " in X, gleich in Eigentuemer- und Fremdsicht (tm-foreign-participant-picker, Teil B)")
  void detail_nennt_firma_je_beteiligung() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID taskId = createTaskWithForeignParticipant(mvc, "Foreign-Access-Memberships");

    for (final String token : List.of(tokenD(), tokenX())) {
      final JsonNode root = getDetail(mvc, token, taskId);
      final JsonNode memberships = root.path("memberships");
      assertThat(memberships.isArray()).as("memberships. Body=" + root).isTrue();
      assertThat(memberships.size()).as("memberships=" + memberships).isEqualTo(2);
      // Sortierung: Mandant der Aufgabe (D) zuerst.
      final JsonNode creator = memberships.get(0);
      assertThat(creator.path("userRef").asText()).isEqualTo(ACTOR_D_REF.toString());
      assertThat(creator.path("firmId").asText()).isEqualTo(TENANT_D_UUID.toString());
      assertThat(creator.path("assignee").asBoolean()).as("Ersteller ist zustaendig").isTrue();
      final JsonNode foreign = memberships.get(1);
      assertThat(foreign.path("userRef").asText()).isEqualTo(USER_X_REF.toString());
      assertThat(foreign.path("firmId").asText()).isEqualTo(TENANT_X_UUID.toString());
      assertThat(foreign.path("assignee").asBoolean()).isFalse();
      // Bestehende Felder bleiben: der fremde Teilnehmer steht weiter in participantIds.
      assertThat(root.path("participantIds").toString()).contains(USER_X_REF.toString());
    }
  }

  // ---- Fall 2: Schreibpfade im Fremdpfad -----------------------------------------------------

  @Test
  @DisplayName(
      "fremder_teilnehmer_schreibt_unter_d: Kommentare 200, Patch Titel 204 mit Verlauf in D,"
          + " Patch mit tagIds=[] 204 und Zuordnungen des Dienstleisters unveraendert, Kommentar"
          + " 201")
  void fremder_teilnehmer_schreibt_unter_d() throws Exception {
    final MockMvc mvc = buildMvc();
    final ObjectMapper om = new ObjectMapper();
    final UUID taskId = createTaskWithForeignParticipant(mvc, "Foreign-Access-Schreiben");
    final long taskDbId = taskDbId(taskId);
    final String tokenX = tokenX();

    mvc.perform(
            get("/api/v1/tasks/" + taskId + "/comments").header("Authorization", bearer(tokenX)))
        .andExpect(status().isOk());

    patchTask(mvc, tokenX, taskId, om.writeValueAsString(Map.of("title", "Titel von X")))
        .andExpect(status().isNoContent());
    assertThat(getDetail(mvc, tokenD(), taskId).path("title").asText()).isEqualTo("Titel von X");
    final List<Map<String, Object>> history =
        jdbcTemplate.queryForList(
            "SELECT TENANT_ID FROM [dbo].[TASK_HISTORY_ENTRY] WHERE TASK_ID = ? AND ACTOR_REF = ?",
            taskDbId,
            USER_X_REF);
    assertThat(history).isNotEmpty();
    assertThat(history)
        .allSatisfy(
            row -> assertThat(((Number) row.get("TENANT_ID")).longValue()).isEqualTo(TENANT_D_ID));

    // Thema 6 (loest Entscheid 8b ab): tagIds von X sind die Wunschmenge der Zuordnungen von X;
    // die Zuordnungen des Dienstleisters bleiben bei [] unveraendert, kein 403
    patchTask(mvc, tokenX, taskId, om.writeValueAsString(Map.of("tagIds", List.of())))
        .andExpect(status().isNoContent());
    assertThat(activeTagAssignments(taskDbId)).isEqualTo(1);
    final JsonNode tagsForD = getDetail(mvc, tokenD(), taskId).path("tags");
    assertThat(tagsForD.size()).isEqualTo(1);
    assertThat(tagsForD.get(0).path("id").asText()).isEqualTo(tagRef.toString());
    assertThat(tagsForD.get(0).path("removable").asBoolean())
        .as("Zuordnung von D fuer D entfernbar. Tag=" + tagsForD.get(0))
        .isTrue();

    mvc.perform(
            post("/api/v1/tasks/" + taskId + "/comments")
                .header("Authorization", bearer(tokenX))
                .contentType(MediaType.APPLICATION_JSON)
                .content(om.writeValueAsString(Map.of("text", "Kommentar von X"))))
        .andExpect(status().isCreated());
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM [dbo].[TASK_COMMENT] WHERE TASK_ID = ? AND TENANT_ID = ?",
                Integer.class,
                taskDbId,
                TENANT_D_ID))
        .isEqualTo(1);
    // Teil 2: die persoenliche Zeile des fremden Teilnehmers liegt in seiner Firma X, nie in D.
    assertThat(userStateRowsInTenant(USER_X_REF, TENANT_D_ID)).isZero();
    assertThat(userStateRowsInTenant(USER_X_REF, TENANT_X_ID)).isPositive();
  }

  // ---- Fall 3: Beteiligte gesperrt, Marker und „gesehen“ schreiben in X -------------------

  @Test
  @DisplayName(
      "fremder_teilnehmer_darf_keine_beteiligten_aber_marker: participants 403, pin/flag/mute 204"
          + " mit State-Zeile in X (Detail liest sie aus X), seen 204 mit SEEN_AT in X, nie in D")
  void fremder_teilnehmer_darf_keine_beteiligten_aber_marker() throws Exception {
    final MockMvc mvc = buildMvc();
    final ObjectMapper om = new ObjectMapper();
    final UUID taskId = createTaskWithForeignParticipant(mvc, "Foreign-Access-Marker");
    final long taskDbId = taskDbId(taskId);
    final String tokenX = tokenX();

    mvc.perform(
            post("/api/v1/tasks/" + taskId + "/participants")
                .header("Authorization", bearer(tokenX))
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    om.writeValueAsString(
                        Map.of("participantIds", List.of(MEMBER_D_REF.toString())))))
        .andExpect(status().isForbidden());
    assertThat(participantRows(taskId, MEMBER_D_REF)).isEmpty();

    // Marker: ACTIVE darf schreiben; die Zeile entsteht in X und traegt die gesetzten Marker.
    for (final String marker : List.of("pin", "flag", "mute")) {
      putMarker(mvc, tokenX, taskId, marker).andExpect(status().isNoContent());
    }
    final List<Map<String, Object>> stateX = userStateRows(taskDbId, USER_X_REF, TENANT_X_ID);
    assertThat(stateX).hasSize(1);
    assertThat(stateX.get(0).get("IS_PINNED")).isEqualTo(Boolean.TRUE);
    assertThat(stateX.get(0).get("IS_FLAGGED")).isEqualTo(Boolean.TRUE);
    assertThat(stateX.get(0).get("IS_MUTED")).isEqualTo(Boolean.TRUE);
    assertThat(stateX.get(0).get("SEEN_AT")).as("SEEN_AT vor seen").isNull();
    assertThat(userStateRows(taskDbId, USER_X_REF, TENANT_D_ID)).isEmpty();

    // Das Detail liest die Marker aus X.
    final JsonNode detail = getDetail(mvc, tokenX, taskId);
    assertThat(detail.path("isPinned").asBoolean()).as("isPinned. Body=" + detail).isTrue();
    assertThat(detail.path("isFlagged").asBoolean()).as("isFlagged. Body=" + detail).isTrue();
    assertThat(detail.path("isMuted").asBoolean()).as("isMuted. Body=" + detail).isTrue();

    // „gesehen“: SEEN_AT in X, keine Zeile in D.
    mvc.perform(put("/api/v1/tasks/" + taskId + "/seen").header("Authorization", bearer(tokenX)))
        .andExpect(status().isNoContent());
    final List<Map<String, Object>> seenX = userStateRows(taskDbId, USER_X_REF, TENANT_X_ID);
    assertThat(seenX).hasSize(1);
    assertThat(seenX.get(0).get("SEEN_AT")).as("SEEN_AT nach seen").isNotNull();
    assertThat(userStateRows(taskDbId, USER_X_REF, TENANT_D_ID)).isEmpty();

    // Teil 2: die persoenliche Zeile des fremden Teilnehmers liegt in seiner Firma X, nie in D.
    assertThat(userStateRowsInTenant(USER_X_REF, TENANT_D_ID)).isZero();
    assertThat(userStateRowsInTenant(USER_X_REF, TENANT_X_ID)).isPositive();
  }

  @Test
  @DisplayName(
      "fremder_teilnehmer_seen_setzt_is_new_zurueck: Kommentar von D ist fuer X neu, nach PUT"
          + " /seen (SEEN_AT in X) liefert GET /comments isNew=false")
  void fremder_teilnehmer_seen_setzt_is_new_zurueck() throws Exception {
    final MockMvc mvc = buildMvc();
    final ObjectMapper om = new ObjectMapper();
    final UUID taskId = createTaskWithForeignParticipant(mvc, "Foreign-Access-IsNew");
    final long taskDbId = taskDbId(taskId);
    final String tokenX = tokenX();

    mvc.perform(
            post("/api/v1/tasks/" + taskId + "/comments")
                .header("Authorization", bearer(tokenD()))
                .contentType(MediaType.APPLICATION_JSON)
                .content(om.writeValueAsString(Map.of("text", "Kommentar von D"))))
        .andExpect(status().isCreated());

    // Ohne Gesehen-Zeitpunkt: der Kommentar eines anderen ist fuer X neu.
    final JsonNode before = getComments(mvc, tokenX, taskId);
    assertThat(before).as("Kommentare vor seen. Body=" + before).hasSize(1);
    assertThat(before.get(0).path("isNew").asBoolean()).as("isNew vor seen").isTrue();

    mvc.perform(put("/api/v1/tasks/" + taskId + "/seen").header("Authorization", bearer(tokenX)))
        .andExpect(status().isNoContent());
    assertThat(userStateRows(taskDbId, USER_X_REF, TENANT_X_ID).get(0).get("SEEN_AT"))
        .as("SEEN_AT in X nach seen")
        .isNotNull();

    // Nach seen liest die Liste den Gesehen-Zeitpunkt aus X: nichts mehr neu.
    final JsonNode after = getComments(mvc, tokenX, taskId);
    assertThat(after).as("Kommentare nach seen. Body=" + after).hasSize(1);
    assertThat(after.get(0).path("isNew").asBoolean()).as("isNew nach seen").isFalse();
  }

  // ---- Fall 4: Austritt mit Uebergabe an ein D-Mitglied ------------------------------------

  @Test
  @DisplayName(
      "fremder_teilnehmer_tritt_mit_uebergabe_an_d_mitglied_aus: exit HANDOVER an Mitglied von D"
          + " -> 204, EXIT_KIND=HANDOVER, Ziel wird Assignee")
  void fremder_teilnehmer_tritt_mit_uebergabe_an_d_mitglied_aus() throws Exception {
    final MockMvc mvc = buildMvc();
    final ObjectMapper om = new ObjectMapper();
    final String tokenD = tokenD();
    final UUID taskId = createTask(mvc, tokenD, "Foreign-Access-Austritt", false);
    mvc.perform(
            post("/api/v1/tasks/" + taskId + "/participants")
                .header("Authorization", bearer(tokenD))
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    om.writeValueAsString(
                        Map.of("participantIds", List.of(MEMBER_D_REF.toString())))))
        .andExpect(status().isNoContent());
    addForeignParticipant(mvc, tokenD, taskId, USER_X_REF, TENANT_X_UUID)
        .andExpect(status().isNoContent());

    final Map<String, Object> body = new HashMap<>();
    body.put("exitKind", "HANDOVER");
    body.put("handedOverToIds", List.of(MEMBER_D_REF.toString()));
    mvc.perform(
            post("/api/v1/tasks/" + taskId + "/exit")
                .header("Authorization", bearer(tokenX()))
                .contentType(MediaType.APPLICATION_JSON)
                .content(om.writeValueAsString(body)))
        .andExpect(status().isNoContent());

    final List<Map<String, Object>> xRows = participantRows(taskId, USER_X_REF);
    assertThat(xRows).hasSize(1);
    assertThat(xRows.get(0).get("EXIT_KIND")).isEqualTo("HANDOVER");
    final List<Map<String, Object>> memberRows = participantRows(taskId, MEMBER_D_REF);
    assertThat(memberRows).hasSize(1);
    assertThat(memberRows.get(0).get("ASSIGNEE_FLAG")).isEqualTo(Boolean.TRUE);
    assertThat(memberRows.get(0).get("EXIT_KIND")).isNull();
    // Teil 2: die persoenliche Zeile des fremden Teilnehmers liegt in seiner Firma X, nie in D.
    assertThat(userStateRowsInTenant(USER_X_REF, TENANT_D_ID)).isZero();
    assertThat(userStateRowsInTenant(USER_X_REF, TENANT_X_ID)).isPositive();
  }

  // ---- Fall 5: beendete Beziehung -> nur noch lesen -----------------------------------------

  @Test
  @DisplayName(
      "beendete_beziehung_nur_lesen: ENDE gestern -> Detail 200 ohne update/add-comment/pin,"
          + " Patch, Kommentar und pin 404, seen 204 mit SEEN_AT in W, keine Zeile in D")
  void beendete_beziehung_nur_lesen() throws Exception {
    final MockMvc mvc = buildMvc();
    final ObjectMapper om = new ObjectMapper();
    final String tokenD = tokenD();
    final UUID taskId = createTask(mvc, tokenD, "Foreign-Access-Beendet", false);
    addForeignParticipant(mvc, tokenD, taskId, USER_W_REF, TENANT_W_UUID)
        .andExpect(status().isNoContent());

    jdbcTemplate.update(
        "UPDATE [dbo].[TASK_FIRMA_DIENSTLEISTER] SET ENDE = DATEADD(day, -1, GETDATE())"
            + " WHERE ID = ?",
        PROVIDER_W_ROW_ID);

    final String tokenW = actorToken(TENANT_W_UUID, USER_W_REF, USER_W_LOGIN);
    final JsonNode root = getDetail(mvc, tokenW, taskId);
    final JsonNode links = root.path("_links");
    assertThat(links.path("self").path("href").isTextual()).as("self. Body=" + root).isTrue();
    for (final String rel :
        List.of("update", "add-comment", "participants", "assignees", "pin", "flag", "mute")) {
      assertThat(links.has(rel)).as(rel + " darf fehlen. Links=" + links).isFalse();
    }

    patchTask(mvc, tokenW, taskId, om.writeValueAsString(Map.of("title", "Titel von W")))
        .andExpect(status().isNotFound());
    mvc.perform(
            post("/api/v1/tasks/" + taskId + "/comments")
                .header("Authorization", bearer(tokenW))
                .contentType(MediaType.APPLICATION_JSON)
                .content(om.writeValueAsString(Map.of("text", "Kommentar von W"))))
        .andExpect(status().isNotFound());

    // Marker brauchen eine laufende Beziehung: pin -> neutrale 404; „gesehen“ geht auch danach.
    putMarker(mvc, tokenW, taskId, "pin").andExpect(status().isNotFound());
    mvc.perform(put("/api/v1/tasks/" + taskId + "/seen").header("Authorization", bearer(tokenW)))
        .andExpect(status().isNoContent());
    final List<Map<String, Object>> stateW =
        userStateRows(taskDbId(taskId), USER_W_REF, TENANT_W_ID);
    assertThat(stateW).hasSize(1);
    assertThat(stateW.get(0).get("IS_PINNED")).isEqualTo(Boolean.FALSE);
    assertThat(stateW.get(0).get("SEEN_AT")).as("SEEN_AT nach seen").isNotNull();

    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM [dbo].[TASK_USER_STATE] WHERE USER_REF = ? AND TENANT_ID = ?",
                Integer.class,
                USER_W_REF,
                TENANT_D_ID))
        .isZero();
  }

  // ---- Fall 6: nicht betreute Firma Y und Firma Z des zweiten Dienstleisters ----------------

  @Test
  @DisplayName(
      "fremde_ohne_beziehung_sehen_nichts: Nutzer von Y GET/PATCH 404, Nutzer von Z GET 404")
  void fremde_ohne_beziehung_sehen_nichts() throws Exception {
    final MockMvc mvc = buildMvc();
    final ObjectMapper om = new ObjectMapper();
    final UUID taskId = createTaskWithForeignParticipant(mvc, "Foreign-Access-Ohne-Beziehung");

    final String tokenY = actorToken(TENANT_Y_UUID, USER_Y_REF, USER_Y_LOGIN);
    mvc.perform(get("/api/v1/tasks/" + taskId).header("Authorization", bearer(tokenY)))
        .andExpect(status().isNotFound());
    patchTask(mvc, tokenY, taskId, om.writeValueAsString(Map.of("title", "Titel von Y")))
        .andExpect(status().isNotFound());

    final String tokenZ = actorToken(TENANT_Z_UUID, USER_Z_REF, USER_Z_LOGIN);
    mvc.perform(get("/api/v1/tasks/" + taskId).header("Authorization", bearer(tokenZ)))
        .andExpect(status().isNotFound());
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
    return actorToken(TENANT_D_UUID, ACTOR_D_REF, ACTOR_D_LOGIN);
  }

  private static String tokenX() {
    return actorToken(TENANT_X_UUID, USER_X_REF, USER_X_LOGIN);
  }

  private static String actorToken(final UUID tenantUuid, final UUID userRef, final String login) {
    return buildJwtWithAuthority(
        tenantUuid, userRef, login, "task-management:TASK_WRITE", "task-management:TASK_READ");
  }

  /** D legt eine Aufgabe mit dem Katalog-Tag an und nimmt den Nutzer von X fremd auf. */
  private UUID createTaskWithForeignParticipant(final MockMvc mvc, final String title)
      throws Exception {
    final String tokenD = tokenD();
    final UUID taskId = createTask(mvc, tokenD, title, true);
    addForeignParticipant(mvc, tokenD, taskId, USER_X_REF, TENANT_X_UUID)
        .andExpect(status().isNoContent());
    return taskId;
  }

  /** Legt eine Aufgabe per REST an (optional mit dem Katalog-Tag) und liefert ihre externe ID. */
  private static UUID createTask(
      final MockMvc mvc, final String token, final String title, final boolean withTag)
      throws Exception {
    final ObjectMapper om = new ObjectMapper();
    final Map<String, Object> body = new HashMap<>();
    body.put("title", title);
    if (withTag) {
      body.put("tagIds", List.of(tagRef.toString()));
    }
    final String response =
        mvc.perform(
                post("/api/v1/tasks")
                    .header("Authorization", bearer(token))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(om.writeValueAsString(body)))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(om.readValue(response, JsonNode.class).get("id").asText());
  }

  /** POST /participants mit Firmenfeld fuer genau einen Nutzer. */
  private static ResultActions addForeignParticipant(
      final MockMvc mvc, final String token, final UUID taskId, final UUID userRef, final UUID firm)
      throws Exception {
    final ObjectMapper om = new ObjectMapper();
    final Map<String, Object> body = new HashMap<>();
    body.put("participantIds", List.of(userRef.toString()));
    body.put("participantFirms", Map.of(userRef.toString(), firm.toString()));
    return mvc.perform(
        post("/api/v1/tasks/" + taskId + "/participants")
            .header("Authorization", bearer(token))
            .contentType(MediaType.APPLICATION_JSON)
            .content(om.writeValueAsString(body)));
  }

  private static ResultActions patchTask(
      final MockMvc mvc, final String token, final UUID taskId, final String json)
      throws Exception {
    return mvc.perform(
        patch("/api/v1/tasks/" + taskId)
            .header("Authorization", bearer(token))
            .contentType(MediaType.APPLICATION_JSON)
            .content(json));
  }

  /** GET Detail mit 200 und geparstem Body. */
  private static JsonNode getDetail(final MockMvc mvc, final String token, final UUID taskId)
      throws Exception {
    final String body =
        mvc.perform(get("/api/v1/tasks/" + taskId).header("Authorization", bearer(token)))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return new ObjectMapper().readTree(body);
  }

  /** GET Kommentarliste mit 200 und geparstem Body (JSON-Array). */
  private static JsonNode getComments(final MockMvc mvc, final String token, final UUID taskId)
      throws Exception {
    final String body =
        mvc.perform(
                get("/api/v1/tasks/" + taskId + "/comments").header("Authorization", bearer(token)))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return new ObjectMapper().readTree(body);
  }

  /** Interne TASK.ID zur externen UUID. */
  private long taskDbId(final UUID taskExternalId) {
    return jdbcTemplate.queryForObject(
        "SELECT ID FROM [dbo].[TASK] WHERE EXTERNALID = ?", Long.class, taskExternalId);
  }

  /** Aktive TASK_PARTICIPANT-Zeilen eines Nutzers an einer Aufgabe, mandantenunabhaengig. */
  private List<Map<String, Object>> participantRows(final UUID taskId, final UUID userRef) {
    return jdbcTemplate.queryForList(
        "SELECT p.TENANT_ID, p.PARTICIPANT_TENANT_ID, p.ASSIGNEE_FLAG, p.EXIT_KIND"
            + " FROM [dbo].[TASK_PARTICIPANT] p JOIN [dbo].[TASK] t ON p.TASK_ID = t.ID"
            + " WHERE t.EXTERNALID = ? AND p.PARTICIPANT_REF = ? AND p.ENTITY_STATUS = 'ACTIVE'",
        taskId,
        userRef);
  }

  /** PUT eines Markers ({@code pin}, {@code flag}, {@code mute}) mit {@code value=true}. */
  private static ResultActions putMarker(
      final MockMvc mvc, final String token, final UUID taskId, final String marker)
      throws Exception {
    return mvc.perform(
        put("/api/v1/tasks/" + taskId + "/" + marker)
            .header("Authorization", bearer(token))
            .contentType(MediaType.APPLICATION_JSON)
            .content(new ObjectMapper().writeValueAsString(Map.of("value", true))));
  }

  /** Marker und SEEN_AT der TASK_USER_STATE-Zeilen einer Person an einer Aufgabe im Mandanten. */
  private List<Map<String, Object>> userStateRows(
      final long taskDbId, final UUID userRef, final long tenantId) {
    return jdbcTemplate.queryForList(
        "SELECT IS_PINNED, IS_FLAGGED, IS_MUTED, SEEN_AT FROM [dbo].[TASK_USER_STATE]"
            + " WHERE TASK_ID = ? AND USER_REF = ? AND TENANT_ID = ?",
        taskDbId,
        userRef,
        tenantId);
  }

  /** Anzahl der TASK_USER_STATE-Zeilen eines Nutzers im Mandanten {@code tenantId}. */
  private int userStateRowsInTenant(final UUID userRef, final long tenantId) {
    return jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM [dbo].[TASK_USER_STATE] WHERE USER_REF = ? AND TENANT_ID = ?",
        Integer.class,
        userRef,
        tenantId);
  }

  private int activeTagAssignments(final long taskDbId) {
    return jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM [dbo].[TASK_TAG_ASSIGNMENT] WHERE TASK_ID = ?"
            + " AND ENTITY_STATUS = 'ACTIVE'",
        Integer.class,
        taskDbId);
  }

  private static String buildJwtWithAuthority(
      final UUID tenantUuid,
      final UUID userUuid,
      final String loginName,
      final String... authorities) {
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

  private static void seedBenutzerIfAbsent(
      final JdbcTemplate jt,
      final long id,
      final UUID externalId,
      final String loginName,
      final long tenantId) {
    jt.update(
        "IF NOT EXISTS (SELECT 1 FROM [dbo].[PROD_BENUTZER] WHERE ID = ?) "
            + "INSERT INTO [dbo].[PROD_BENUTZER] "
            + "(ID, ENTITY_STATUS, EXTERNALID, VERSION, TENANT_ID, LOGIN_NAME, VOLLER_NAME) "
            + "VALUES (?, 'ACTIVE', ?, 1, ?, ?, 'IT Test User')",
        id,
        id,
        externalId,
        tenantId,
        loginName);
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

  // ---- IT-Context: wie TaskDetailAffordanceIT (voller Autoconfig-Graph fuer die Links) -------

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
    io.keel.framework.api.security.AuditorProvider foreignAccessAuditorProvider() {
      return () -> "foreign-access-it";
    }
  }
}
