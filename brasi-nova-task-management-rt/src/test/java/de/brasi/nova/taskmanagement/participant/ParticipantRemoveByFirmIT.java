package de.brasi.nova.taskmanagement.participant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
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
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * Integration-Test fuer eine Person mit Zeilen mehrerer Firmen an derselben Aufgabe (Thema {@code
 * tm-group-participants}, Intake #153, Bauplan 1a) gegen echtes MSSQL ueber die REST-API.
 *
 * <p>Dienstleister D betreut X und Y (laufend); u hat eine Stammzeile in D und Firmenpaare fuer X
 * und Y. Belegt werden die zweite Firma per zweitem POST, die Grenze "zustaendig aus genau einer
 * Firma" und {@code DELETE /{id}/participants/{userId}} mit und ohne {@code firmId}. "Entfernt"
 * heisst wie im Code: Zeile bleibt {@code ENTITY_STATUS=ACTIVE}, {@code EXIT_KIND=UNSUBSCRIBED},
 * {@code ASSIGNEE_FLAG=0}; aktiv beteiligt ist eine Zeile mit {@code EXIT_KIND IS NULL}. Mit {@code
 * firmId} entstehen State-Abmeldung und REMOVED-Benachrichtigung von u nur in der gewaehlten Firma
 * (Vorher/Nachher je Firma per JDBC).
 *
 * <p>Thema {@code tm-multi-firm-participation}: Paare aus Person und Firma ({@code
 * participantMemberships} beim POST, {@code assigneeMemberships} beim PUT) beteiligen u in einem
 * Aufruf in D und X; ein Paar einer nicht zugelassenen oder unbekannten Firma lehnt den ganzen
 * Aufruf mit 400 ab. Belegt ueber {@code memberships} im Detail der Aufgabe.
 *
 * <p>Uebersprungen, wenn kein MSSQL-Zugang konfiguriert ist ({@link RefSchemaItEnabled}).
 */
@SpringBootTest(
    classes = {AssigneeControllerIT.ItConfig.class, FirmRelationReadService.class},
    webEnvironment = SpringBootTest.WebEnvironment.MOCK,
    properties = {
      "spring.main.banner-mode=off",
      "task-management.person-firm-sync.enabled=true",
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
class ParticipantRemoveByFirmIT {

  private static final String TEST_KID = "participant-remove-by-firm-it-key";

  /** Dienstleister D (Eigentuemer der Aufgaben), betreute Firmen X und Y, Firma Z ohne Bezug. */
  private static final long TENANT_D_ID = 1730L;

  private static final long TENANT_X_ID = 1731L;
  private static final long TENANT_Y_ID = 1732L;
  private static final long TENANT_Z_ID = 1733L;
  private static final UUID TENANT_D_UUID = UUID.randomUUID();
  private static final UUID TENANT_X_UUID = UUID.randomUUID();
  private static final UUID TENANT_Y_UUID = UUID.randomUUID();
  private static final UUID TENANT_Z_UUID = UUID.randomUUID();

  /** Akteur in D (Ersteller der Aufgaben). */
  private static final UUID ACTOR_REF = UUID.randomUUID();

  private static final String ACTOR_LOGIN = "remove-by-firm-it-actor@brasi.de";

  /** Mehrfirmen-Person u: eine Stammzeile in D und Firmenpaare fuer X und Y. */
  private static final UUID USER_U_REF = UUID.randomUUID();

  private static final String EXITED = "UNSUBSCRIBED";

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
    final String base64 =
        java.util.Base64.getMimeEncoder(64, new byte[] {'\n'})
            .encodeToString(RSA_KEY_PAIR.getPublic().getEncoded());
    try {
      pemTempFile = Files.createTempFile("participant-remove-by-firm-it-jwk-", ".pem");
      Files.writeString(
          pemTempFile,
          "-----BEGIN PUBLIC KEY-----\n" + base64 + "\n-----END PUBLIC KEY-----",
          StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new RuntimeException("Konnte temporaere PEM-Datei nicht erstellen.", e);
    }
    registry.add("ksf.security.jwt.jwk.default-kid", () -> TEST_KID);
    registry.add("ksf.security.jwt.jwk.keys[0].kid", () -> TEST_KID);
    registry.add(
        "ksf.security.jwt.jwk.keys[0].public-pem", () -> "file:" + pemTempFile.toAbsolutePath());
  }

  @AfterAll
  static void teardown() throws IOException {
    try {
      if (master != null && dbName != null) {
        RefSchemaItDb.dropThrowawayDb(master, dbName);
      }
    } finally {
      if (master != null) {
        master.close();
      }
      if (pemTempFile != null) {
        Files.deleteIfExists(pemTempFile);
      }
    }
  }

  @Autowired private WebApplicationContext webApplicationContext;
  @Autowired private JdbcTemplate jdbcTemplate;

  @BeforeAll
  static void seedPrerequisites(@Autowired JdbcTemplate jt) {
    seedFirm(jt, TENANT_D_ID, TENANT_D_UUID);
    seedFirm(jt, TENANT_X_ID, TENANT_X_UUID);
    seedFirm(jt, TENANT_Y_ID, TENANT_Y_UUID);
    seedFirm(jt, TENANT_Z_ID, TENANT_Z_UUID);
    // Dienstleister-Projektion: D betreut X und Y, laufend seit gestern; Z ohne Beziehung.
    seedProvider(jt, 1740L, TENANT_X_ID, TENANT_X_UUID);
    seedProvider(jt, 1741L, TENANT_Y_ID, TENANT_Y_UUID);
    seedUser(jt, 1750L, ACTOR_REF, ACTOR_LOGIN, TENANT_D_ID);
    // Eine Stammzeile in D und zusaetzliche Identity-Paare fuer X und Y.
    seedUser(jt, 1751L, USER_U_REF, "remove-by-firm-it-u-d@brasi.de", TENANT_D_ID);
    de.brasi.nova.taskmanagement.personfirm.PersonFirmTestData.seedPair(
        jt, 1752L, USER_U_REF, TENANT_X_ID);
    de.brasi.nova.taskmanagement.personfirm.PersonFirmTestData.seedPair(
        jt, 1753L, USER_U_REF, TENANT_Y_ID);
  }

  @Test
  @DisplayName("Zweiter POST mit Firma Y legt eine zweite fremde Zeile an, die X-Zeile bleibt")
  void second_post_adds_second_foreign_row() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID taskId = createTask(mvc, "Remove-By-Firm-Zweiter-POST");
    perform(mvc, addRequest(taskId, TENANT_X_UUID));
    final Map<String, Object> xBefore = rowsByFirm(taskId).get(TENANT_X_ID);

    perform(mvc, addRequest(taskId, TENANT_Y_UUID));

    assertThat(activeFirms(taskId)).containsExactly(TENANT_X_ID, TENANT_Y_ID);
    assertThat(rowsByFirm(taskId).get(TENANT_X_ID)).as("X-Zeile unveraendert").isEqualTo(xBefore);
  }

  @Test
  @DisplayName("Grenze: Zustaendigkeit aus genau einer Firma, Wechsel X->Y waehlt X ab")
  void assignee_firm_switch_deselects_previous_firm() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID taskId = createTask(mvc, "Remove-By-Firm-Zustaendig");
    perform(mvc, assigneeRequest(taskId, TENANT_X_UUID));
    assertThat(rowsByFirm(taskId).get(TENANT_X_ID).get("ASSIGNEE_FLAG")).isEqualTo(Boolean.TRUE);

    perform(mvc, assigneeRequest(taskId, TENANT_Y_UUID));

    final Map<Long, Map<String, Object>> rows = rowsByFirm(taskId);
    assertThat(rows.get(TENANT_X_ID).get("ASSIGNEE_FLAG")).isEqualTo(Boolean.FALSE);
    assertThat(rows.get(TENANT_X_ID).get("EXIT_KIND")).isEqualTo(EXITED);
    assertThat(rows.get(TENANT_Y_ID).get("ASSIGNEE_FLAG")).isEqualTo(Boolean.TRUE);
    assertThat(rows.get(TENANT_Y_ID).get("EXIT_KIND")).isNull();
    assertThat(activeFirms(taskId)).containsExactly(TENANT_Y_ID);
  }

  @Test
  @DisplayName(
      "DELETE ohne firmId wie heute: mit D-Zeile geht nur sie, ohne D-Zeile alle fremden Zeilen")
  void delete_without_firm_keeps_current_behavior() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID withOwn = taskWithRows(mvc, "Remove-By-Firm-Ohne-FirmId-D", true);
    final UUID foreignOnly = taskWithRows(mvc, "Remove-By-Firm-Ohne-FirmId-fremd", false);

    perform(mvc, removeRequest(withOwn, null));
    perform(mvc, removeRequest(foreignOnly, null));

    assertThat(activeFirms(withOwn)).containsExactly(TENANT_X_ID, TENANT_Y_ID);
    assertThat(rowsByFirm(withOwn).get(TENANT_D_ID).get("EXIT_KIND")).isEqualTo(EXITED);
    assertThat(activeFirms(foreignOnly)).isEmpty();
    assertThat(rowsByFirm(foreignOnly).keySet()).containsExactly(TENANT_X_ID, TENANT_Y_ID);
  }

  @Test
  @DisplayName("DELETE mit firmId=X: nur die X-Zeile geht, State und REMOVED nur in X")
  void delete_with_foreign_firm_removes_only_that_row() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID taskId = taskWithRows(mvc, "Remove-By-Firm-FirmId-X", true);
    final Map<Long, Map<String, Object>> rowsBefore = rowsByFirm(taskId);
    final Map<Long, FirmSnapshot> snapshotBefore = snapshotByFirm(taskId);

    perform(mvc, removeRequest(taskId, TENANT_X_UUID));

    assertThat(activeFirms(taskId)).containsExactly(TENANT_D_ID, TENANT_Y_ID);
    final Map<Long, Map<String, Object>> rowsAfter = rowsByFirm(taskId);
    final Map<String, Object> xRow = rowsAfter.get(TENANT_X_ID);
    assertThat(xRow.get("EXIT_KIND")).isEqualTo(EXITED);
    assertThat(xRow.get("ASSIGNEE_FLAG")).isEqualTo(Boolean.FALSE);
    assertThat(rowsAfter.get(TENANT_D_ID))
        .as("D-Zeile unberuehrt")
        .isEqualTo(rowsBefore.get(TENANT_D_ID));
    assertThat(rowsAfter.get(TENANT_Y_ID))
        .as("Y-Zeile unberuehrt")
        .isEqualTo(rowsBefore.get(TENANT_Y_ID));
    assertOnlyFirmAffected(snapshotBefore, snapshotByFirm(taskId), TENANT_X_ID);
  }

  @Test
  @DisplayName("DELETE mit firmId=D: nur die D-Zeile geht, State und REMOVED nur in D")
  void delete_with_owner_firm_removes_only_own_row() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID taskId = taskWithRows(mvc, "Remove-By-Firm-FirmId-D", true);
    final Map<Long, Map<String, Object>> rowsBefore = rowsByFirm(taskId);
    final Map<Long, FirmSnapshot> snapshotBefore = snapshotByFirm(taskId);

    perform(mvc, removeRequest(taskId, TENANT_D_UUID));

    assertThat(activeFirms(taskId)).containsExactly(TENANT_X_ID, TENANT_Y_ID);
    final Map<Long, Map<String, Object>> rowsAfter = rowsByFirm(taskId);
    assertThat(rowsAfter.get(TENANT_D_ID).get("EXIT_KIND")).isEqualTo(EXITED);
    assertThat(rowsAfter.get(TENANT_X_ID))
        .as("X-Zeile unberuehrt")
        .isEqualTo(rowsBefore.get(TENANT_X_ID));
    assertThat(rowsAfter.get(TENANT_Y_ID))
        .as("Y-Zeile unberuehrt")
        .isEqualTo(rowsBefore.get(TENANT_Y_ID));
    assertOnlyFirmAffected(snapshotBefore, snapshotByFirm(taskId), TENANT_D_ID);
  }

  @Test
  @DisplayName("DELETE mit firmId ohne Beteiligung oder unbekannt: 204 ohne Aenderung")
  void delete_with_uninvolved_or_unknown_firm_changes_nothing() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID taskId = taskWithRows(mvc, "Remove-By-Firm-FirmId-fremd", true);
    final Map<Long, Map<String, Object>> before = rowsByFirm(taskId);

    perform(mvc, removeRequest(taskId, TENANT_Z_UUID));
    assertThat(rowsByFirm(taskId)).as("Firma Z ohne Beteiligung").isEqualTo(before);

    perform(mvc, removeRequest(taskId, UUID.randomUUID()));
    assertThat(rowsByFirm(taskId)).as("unbekannte Firma").isEqualTo(before);
    assertThat(activeFirms(taskId)).containsExactly(TENANT_D_ID, TENANT_X_ID, TENANT_Y_ID);
  }

  // ---- Thema tm-multi-firm-participation: Paare aus Person und Firma --------------------------

  @Test
  @DisplayName("POST mit participantMemberships D und X in einem Aufruf: zwei Beteiligungen von u")
  void post_memberships_adds_person_in_two_firms() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID taskId = createTask(mvc, "Remove-By-Firm-Paare-POST");

    perform(mvc, membershipAddRequest(taskId, TENANT_D_UUID, TENANT_X_UUID));

    final List<JsonNode> all = detailMemberships(mvc, taskId);
    assertThat(firmIdsOf(all, USER_U_REF))
        .as("memberships=" + all)
        .containsExactlyInAnyOrder(TENANT_D_UUID.toString(), TENANT_X_UUID.toString());
    assertThat(activeFirms(taskId)).containsExactly(TENANT_D_ID, TENANT_X_ID);
  }

  @Test
  @DisplayName("PUT mit assigneeMemberships D und X: u ist in beiden Firmen zustaendig")
  void put_memberships_assigns_person_in_two_firms() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID taskId = createTask(mvc, "Remove-By-Firm-Paare-PUT");

    perform(mvc, membershipAssigneeRequest(taskId, TENANT_D_UUID, TENANT_X_UUID));

    final List<JsonNode> all = detailMemberships(mvc, taskId);
    final List<JsonNode> assigned =
        all.stream().filter(m -> m.path("assignee").asBoolean()).toList();
    assertThat(assigned).as("memberships=" + all).hasSize(2);
    // Beide zustaendigen Eintraege gehoeren u, je einer in D und X.
    assertThat(firmIdsOf(assigned, USER_U_REF))
        .as("memberships=" + all)
        .containsExactlyInAnyOrder(TENANT_D_UUID.toString(), TENANT_X_UUID.toString());
  }

  @Test
  @DisplayName(
      "POST mit Paar einer nicht zugelassenen oder unbekannten Firma neben gueltigem Paar: 400,"
          + " memberships unveraendert")
  void post_memberships_with_invalid_firm_changes_nothing() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID taskId = createTask(mvc, "Remove-By-Firm-Paare-400");
    // Ausgangslage: u ist bereits in D beteiligt.
    perform(mvc, addRequest(taskId, null));
    final List<JsonNode> before = detailMemberships(mvc, taskId);
    final Map<Long, Map<String, Object>> rowsBefore = rowsByFirm(taskId);

    // Z: ohne Dienstleister-Beziehung zu D; Zufalls-UUID: unbekannte Firma.
    for (final UUID firm : List.of(TENANT_Z_UUID, UUID.randomUUID())) {
      mvc.perform(
              membershipAddRequest(taskId, TENANT_X_UUID, firm)
                  .header("Authorization", "Bearer " + actorToken()))
          .andExpect(status().isBadRequest());

      assertThat(detailMemberships(mvc, taskId))
          .as("memberships nach Firma " + firm)
          .isEqualTo(before);
      assertThat(rowsByFirm(taskId)).as("Zeilen nach Firma " + firm).isEqualTo(rowsBefore);
    }
  }

  // ---- Hilfsmethoden -------------------------------------------------------------------------

  private MockMvc buildMvc() {
    return MockMvcBuilders.webAppContextSetup(webApplicationContext)
        .apply(SecurityMockMvcConfigurers.springSecurity())
        .build();
  }

  /** Fuehrt eine Anfrage mit dem Token des Akteurs in D aus und erwartet 204. */
  private static void perform(final MockMvc mvc, final MockHttpServletRequestBuilder request)
      throws Exception {
    mvc.perform(request.header("Authorization", "Bearer " + actorToken()))
        .andExpect(status().isNoContent());
  }

  /** Aufgabe von D mit u aus X und Y, wahlweise zuerst mit eigener Zeile in D. */
  private static UUID taskWithRows(final MockMvc mvc, final String title, final boolean own)
      throws Exception {
    final UUID taskId = createTask(mvc, title);
    if (own) {
      perform(mvc, addRequest(taskId, null));
    }
    perform(mvc, addRequest(taskId, TENANT_X_UUID));
    perform(mvc, addRequest(taskId, TENANT_Y_UUID));
    return taskId;
  }

  /** Legt eine Aufgabe in D per REST an und liefert ihre externe ID. */
  private static UUID createTask(final MockMvc mvc, final String title) throws Exception {
    final ObjectMapper om = new ObjectMapper();
    final String response =
        mvc.perform(
                post("/api/v1/tasks")
                    .header("Authorization", "Bearer " + actorToken())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(om.writeValueAsString(Map.of("title", title))))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(om.readValue(response, JsonNode.class).get("id").asText());
  }

  /** POST /participants fuer u, mit Firmenfeld oder ({@code firm == null}) ohne. */
  private static MockHttpServletRequestBuilder addRequest(final UUID taskId, final UUID firm)
      throws Exception {
    final Map<String, Object> body = new HashMap<>();
    body.put("participantIds", List.of(USER_U_REF.toString()));
    if (firm != null) {
      body.put("participantFirms", Map.of(USER_U_REF.toString(), firm.toString()));
    }
    return post("/api/v1/tasks/" + taskId + "/participants")
        .contentType(MediaType.APPLICATION_JSON)
        .content(new ObjectMapper().writeValueAsString(body));
  }

  /** PUT /assignees mit u als einzigem Zustaendigen aus der genannten Firma. */
  private static MockHttpServletRequestBuilder assigneeRequest(final UUID taskId, final UUID firm)
      throws Exception {
    final Map<String, Object> body = new HashMap<>();
    body.put("assignees", List.of(USER_U_REF.toString()));
    body.put("assigneeFirms", Map.of(USER_U_REF.toString(), firm.toString()));
    return put("/api/v1/tasks/" + taskId + "/assignees")
        .contentType(MediaType.APPLICATION_JSON)
        .content(new ObjectMapper().writeValueAsString(body));
  }

  /** POST /participants fuer u mit je einem Paar (u, Firma) in {@code participantMemberships}. */
  private static MockHttpServletRequestBuilder membershipAddRequest(
      final UUID taskId, final UUID... firms) throws Exception {
    final Map<String, Object> body = new HashMap<>();
    body.put("participantIds", List.of(USER_U_REF.toString()));
    body.put("participantMemberships", pairs(firms));
    return post("/api/v1/tasks/" + taskId + "/participants")
        .contentType(MediaType.APPLICATION_JSON)
        .content(new ObjectMapper().writeValueAsString(body));
  }

  /** PUT /assignees mit u als Zustaendigem und je einem Paar (u, Firma) als Zielmenge. */
  private static MockHttpServletRequestBuilder membershipAssigneeRequest(
      final UUID taskId, final UUID... firms) throws Exception {
    final Map<String, Object> body = new HashMap<>();
    body.put("assignees", List.of(USER_U_REF.toString()));
    body.put("assigneeMemberships", pairs(firms));
    return put("/api/v1/tasks/" + taskId + "/assignees")
        .contentType(MediaType.APPLICATION_JSON)
        .content(new ObjectMapper().writeValueAsString(body));
  }

  /** Paare (u, Firma) in der Form von {@code MembershipTarget}. */
  private static List<Map<String, String>> pairs(final UUID... firms) {
    final List<Map<String, String>> result = new ArrayList<>();
    for (final UUID firm : firms) {
      result.add(Map.of("userRef", USER_U_REF.toString(), "firmId", firm.toString()));
    }
    return result;
  }

  /** Liest {@code memberships} aus dem Detail der Aufgabe (GET mit dem Token des Akteurs). */
  private static List<JsonNode> detailMemberships(final MockMvc mvc, final UUID taskId)
      throws Exception {
    final String body =
        mvc.perform(
                get("/api/v1/tasks/" + taskId).header("Authorization", "Bearer " + actorToken()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    final JsonNode memberships = new ObjectMapper().readTree(body).path("memberships");
    assertThat(memberships.isArray()).as("memberships. Body=" + body).isTrue();
    final List<JsonNode> result = new ArrayList<>();
    memberships.forEach(result::add);
    return result;
  }

  /** Firmen-UUIDs der memberships-Eintraege einer Person, in Antwortreihenfolge. */
  private static List<String> firmIdsOf(final List<JsonNode> memberships, final UUID userRef) {
    return memberships.stream()
        .filter(m -> userRef.toString().equals(m.path("userRef").asText()))
        .map(m -> m.path("firmId").asText())
        .toList();
  }

  /** DELETE /participants/{u}, mit {@code firmId} oder ({@code firm == null}) ohne. */
  private static MockHttpServletRequestBuilder removeRequest(final UUID taskId, final UUID firm) {
    final MockHttpServletRequestBuilder request =
        delete("/api/v1/tasks/" + taskId + "/participants/" + USER_U_REF);
    return firm == null ? request : request.param("firmId", firm.toString());
  }

  /** Alle ACTIVE-Zeilen von u an der Aufgabe je {@code PARTICIPANT_TENANT_ID}. */
  private Map<Long, Map<String, Object>> rowsByFirm(final UUID taskId) {
    final Map<Long, Map<String, Object>> result = new TreeMap<>();
    jdbcTemplate
        .queryForList(
            "SELECT p.ID, p.VERSION, p.TENANT_ID, p.PARTICIPANT_TENANT_ID, p.ASSIGNEE_FLAG,"
                + " p.PARTICIPANT_FLAG, p.EXIT_KIND FROM [dbo].[TASK_PARTICIPANT] p"
                + " JOIN [dbo].[TASK] t ON p.TASK_ID = t.ID WHERE t.EXTERNALID = ?"
                + " AND p.PARTICIPANT_REF = ? AND p.ENTITY_STATUS = 'ACTIVE'",
            taskId,
            USER_U_REF)
        .forEach(r -> result.put(((Number) r.get("PARTICIPANT_TENANT_ID")).longValue(), r));
    return result;
  }

  /** Firmen, in denen u aktiv beteiligt ist ({@code EXIT_KIND IS NULL}), aufsteigend. */
  private List<Long> activeFirms(final UUID taskId) {
    return rowsByFirm(taskId).entrySet().stream()
        .filter(e -> e.getValue().get("EXIT_KIND") == null)
        .map(Map.Entry::getKey)
        .toList();
  }

  /** Persoenlicher Zustand von u an einer Aufgabe in einer Firma (Vorher/Nachher-Vergleich). */
  private record FirmSnapshot(
      int removedCount, Integer stateVersion, boolean unsubscribed, long generation) {}

  /** Snapshot von u an der Aufgabe je Firma D, X und Y, Firmen aufsteigend. */
  private Map<Long, FirmSnapshot> snapshotByFirm(final UUID taskId) {
    final Long taskDbId =
        jdbcTemplate.queryForObject(
            "SELECT ID FROM [dbo].[TASK] WHERE EXTERNALID = ?", Long.class, taskId);
    final Map<Long, FirmSnapshot> result = new TreeMap<>();
    for (final long firm : List.of(TENANT_D_ID, TENANT_X_ID, TENANT_Y_ID)) {
      result.put(firm, firmSnapshot(taskDbId, firm));
    }
    return result;
  }

  /**
   * Liest die persoenlichen Zeilen von u in einer Firma: REMOVED-Benachrichtigungen der Aufgabe,
   * State (Version und Abmeldung) und Inbox-Generation. Fehlt eine Zeile, bleibt der Wert leer
   * ({@code null} bzw. 0).
   */
  private FirmSnapshot firmSnapshot(final long taskDbId, final long firm) {
    final Integer removed =
        jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM [dbo].[TASK_NOTIFICATION] n"
                + " JOIN [dbo].[DIC_NOTIFICATION_TYPE] d ON n.TYPE_ID = d.ID"
                + " WHERE n.RECIPIENT_REF = ? AND n.TENANT_ID = ? AND n.TASK_ID = ?"
                + " AND d.CODE = 'REMOVED'",
            Integer.class,
            USER_U_REF,
            firm,
            taskDbId);
    final List<Map<String, Object>> states =
        jdbcTemplate.queryForList(
            "SELECT VERSION, UNSUBSCRIBED_AT FROM [dbo].[TASK_USER_STATE]"
                + " WHERE TASK_ID = ? AND USER_REF = ? AND TENANT_ID = ?",
            taskDbId,
            USER_U_REF,
            firm);
    final List<Long> generations =
        jdbcTemplate.queryForList(
            "SELECT GENERATION FROM [dbo].[TASK_INBOX_GENERATION]"
                + " WHERE USER_REF = ? AND TENANT_ID = ?",
            Long.class,
            USER_U_REF,
            firm);
    return new FirmSnapshot(
        removed,
        states.isEmpty() ? null : ((Number) states.get(0).get("VERSION")).intValue(),
        !states.isEmpty() && states.get(0).get("UNSUBSCRIBED_AT") != null,
        generations.isEmpty() ? 0L : generations.get(0));
  }

  /**
   * Belegt: das Entfernen wirkt in der gewaehlten Firma (State abgemeldet, genau eine neue
   * REMOVED-Benachrichtigung, Generation gestiegen); in den uebrigen Firmen bleiben State und
   * Benachrichtigungen unveraendert, eine fehlende Zeile bleibt fehlend. Die Generation der
   * uebrigen Firmen bleibt ungeprueft: alle Leser der Aufgabe werden gebumpt (Intake #166), auch u
   * in den anderen Firmen.
   */
  private static void assertOnlyFirmAffected(
      final Map<Long, FirmSnapshot> before,
      final Map<Long, FirmSnapshot> after,
      final long chosenFirm) {
    for (final Map.Entry<Long, FirmSnapshot> entry : before.entrySet()) {
      final long firm = entry.getKey();
      final FirmSnapshot b = entry.getValue();
      final FirmSnapshot a = after.get(firm);
      if (firm == chosenFirm) {
        assertThat(b.stateVersion()).as("State von u in " + firm + " vorhanden").isNotNull();
        assertThat(b.unsubscribed()).as("State vorher aktiv in " + firm).isFalse();
        assertThat(a.unsubscribed()).as("State abgemeldet in " + firm).isTrue();
        assertThat(a.removedCount()).as("REMOVED in " + firm).isEqualTo(b.removedCount() + 1);
        assertThat(a.generation()).as("Generation in " + firm).isGreaterThan(b.generation());
      } else {
        assertThat(a.removedCount()).as("REMOVED in " + firm).isEqualTo(b.removedCount());
        assertThat(a.stateVersion()).as("State-Version in " + firm).isEqualTo(b.stateVersion());
        assertThat(a.unsubscribed()).as("Abmeldung in " + firm).isEqualTo(b.unsubscribed());
      }
    }
  }

  private static String actorToken() {
    final String profileJson =
        String.format(
            "{\"userId\":\"%s\",\"username\":\"%s\",\"firstName\":\"IT\",\"lastName\":\"Test\","
                + "\"is2faEnabled\":false,\"is2faVerified\":true}",
            ACTOR_REF, ACTOR_LOGIN);
    final Instant now = Instant.now();
    return Jwts.builder()
        .header()
        .keyId(TEST_KID)
        .and()
        .subject(ACTOR_LOGIN)
        .issuedAt(Date.from(now.minusSeconds(60)))
        .expiration(Date.from(now.plusSeconds(600)))
        .claim("lastActiveTenantId", TENANT_D_UUID.toString())
        .claim("profile", profileJson)
        .claim("authorities", List.of("task-management:TASK_WRITE", "task-management:TASK_READ"))
        .claim("global", List.of())
        .claim("byTenant", Map.of())
        .signWith(RSA_KEY_PAIR.getPrivate())
        .compact();
  }

  private static void seedFirm(final JdbcTemplate jt, final long id, final UUID externalId) {
    jt.update(
        "INSERT INTO [dbo].[PROD_FIRMA] "
            + "(ID, ENTITY_STATUS, EXTERNALID, VERSION, TENANT_ID, GUELTIG_VON) "
            + "VALUES (?, 'ACTIVE', ?, 1, ?, CAST(GETDATE() AS DATE))",
        id,
        externalId,
        id);
  }

  private static void seedUser(
      final JdbcTemplate jt,
      final long id,
      final UUID externalId,
      final String loginName,
      final long tenantId) {
    jt.update(
        "INSERT INTO [dbo].[PROD_BENUTZER] "
            + "(ID, ENTITY_STATUS, EXTERNALID, VERSION, TENANT_ID, LOGIN_NAME, VOLLER_NAME) "
            + "VALUES (?, 'ACTIVE', ?, 1, ?, ?, 'IT Test User')",
        id,
        externalId,
        tenantId,
        loginName);
  }

  /** Laufender Dienstleister-Zeitraum von D fuer die Firma (seit gestern, ohne Ende). */
  private static void seedProvider(
      final JdbcTemplate jt, final long id, final long firmTenantId, final UUID firmRef) {
    jt.update(
        "INSERT INTO [dbo].[TASK_FIRMA_DIENSTLEISTER] "
            + "(ID, TENANT_ID, FIRMA_REF, DIENSTLEISTER_REF, BEGINN, ENDE) "
            + "VALUES (?, ?, ?, ?, DATEADD(day, -1, GETDATE()), NULL)",
        id,
        firmTenantId,
        firmRef,
        TENANT_D_UUID);
  }
}
