package de.brasi.nova.taskmanagement.participant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariDataSource;
import de.brasi.nova.taskmanagement.entity.TaskParticipant;
import de.brasi.nova.taskmanagement.firmrelation.FirmRelationReadService;
import de.brasi.nova.taskmanagement.repository.TaskParticipantQueryRepository;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItDb;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItEnabled;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItEnv;
import io.jsonwebtoken.Jwts;
import io.keel.framework.api.security.tenant.TenantContextHolder;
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
import java.util.Set;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * Integration-Test fuer die Aufnahme fremder Teilnehmer (Intake #153, Thema 5) gegen echtes MSSQL
 * (Wegwerf-DB) ueber die REST-API.
 *
 * <p>Beweist:
 *
 * <ul>
 *   <li>Dienstleister D nimmt einen Nutzer seiner betreuten Firma X mit {@code participantFirms}
 *       auf -> 204; Zeile mit {@code TENANT_ID} = D und {@code PARTICIPANT_TENANT_ID} = X (dabei
 *       bindet Jackson den kanonischen Record-Konstruktor)
 *   <li>{@link TaskParticipantQueryRepository#findForeignPersonRows} liefert diese Zeile unter
 *       {@code runAsSystem}
 *   <li>Nutzer einer nicht betreuten Firma Y -> 400, keine Zeile
 *   <li>zweiter Dienstleister E (ID ungleich 1) nimmt Nutzer seiner Firma Z auf -> 204, Nutzer von
 *       X -> 400
 *   <li>D setzt einen Nutzer von X per {@code PUT /assignees} mit {@code assigneeFirms} -> 204,
 *       Zeile mit {@code ASSIGNEE_FLAG} = 1
 *   <li>Aufnahme ohne Firmenfeld (eigener Nutzer in D) -> unveraendert 204
 * </ul>
 *
 * <p>Die Dienstleister-Projektion ({@code TASK_FIRMA_DIENSTLEISTER}) wird per JDBC befuellt; der
 * Kontext von {@link AssigneeControllerIT} scannt {@code firmrelation} nicht, deshalb wird {@link
 * FirmRelationReadService} zusaetzlich geladen (ohne ihn lehnt die Aufnahme-Regel fail-closed ab).
 *
 * <p>Uebersprungen, wenn kein MSSQL-Zugang konfiguriert ist ({@link RefSchemaItEnabled}).
 */
@SpringBootTest(
    classes = {AssigneeControllerIT.ItConfig.class, FirmRelationReadService.class},
    webEnvironment = SpringBootTest.WebEnvironment.MOCK,
    properties = {
      "spring.main.banner-mode=off",
      "spring.cloud.config.enabled=false",
      "spring.cloud.bootstrap.enabled=false",
      "spring.cloud.config.import-check.enabled=false",
      "spring.cloud.discovery.enabled=false",
      // Flyway: Schema via Migrationen aufbauen
      "spring.flyway.enabled=true",
      "spring.flyway.baseline-on-migrate=true",
      "spring.flyway.baseline-version=0",
      "spring.flyway.locations=classpath:db/migration",
      // KSF: Dialekt explizit + kein DDL-Auto
      "ksf.persistence.dialect=MSSQL",
      "ksf.persistence.ddl-auto=none",
      // KSF Filterchain (FILTER-Modus)
      "ksf.web-security.enabled=true",
      "ksf.web-security.filter-chain.enabled=true",
      "ksf.web-security.principal.profile-claim.enabled=true",
      "ksf.web-security.tenant.context-binding=FILTER",
      "ksf.web-security.tenant.binding.source=JWT",
      "ksf.web-security.tenant.binding.required=false",
      "ksf.web-security.tenant.entity-class=de.brasi.nova.taskmanagement.refentity.Firm",
      "ksf.security.jwt.enabled=true",
      // Modul-Registrierung deaktivieren
      "ksf.module-registration.enabled=false",
    })
@RefSchemaItEnabled
@Execution(ExecutionMode.SAME_THREAD)
class ForeignParticipantAdmissionIT {

  private static final String TEST_KID = "foreign-participant-it-key";

  /** Dienstleister D: Eigentuemer der Aufgaben, betreut X. */
  private static final long TENANT_D_ID = 1530L;

  private static final UUID TENANT_D_UUID = UUID.randomUUID();

  /** Firma X: von D betreut. */
  private static final long TENANT_X_ID = 1531L;

  private static final UUID TENANT_X_UUID = UUID.randomUUID();

  /** Firma Y: ohne Dienstleister. */
  private static final long TENANT_Y_ID = 1532L;

  private static final UUID TENANT_Y_UUID = UUID.randomUUID();

  /** Zweiter Dienstleister E: betreut Z. */
  private static final long TENANT_E_ID = 1533L;

  private static final UUID TENANT_E_UUID = UUID.randomUUID();

  /** Firma Z: von E betreut. */
  private static final long TENANT_Z_ID = 1534L;

  private static final UUID TENANT_Z_UUID = UUID.randomUUID();

  /** Akteur in D (TASK_WRITE/TASK_READ). */
  private static final UUID ACTOR_D_REF = UUID.randomUUID();

  private static final String ACTOR_D_LOGIN = "foreign-it-actor-d@brasi.de";
  private static final long ACTOR_D_DB_ID = 1540L;

  /** Weiterer Nutzer in D (Aufnahme ohne Firmenfeld). */
  private static final UUID MEMBER_D_REF = UUID.randomUUID();

  private static final String MEMBER_D_LOGIN = "foreign-it-member-d@brasi.de";
  private static final long MEMBER_D_DB_ID = 1541L;

  /** Akteur in E (TASK_WRITE/TASK_READ). */
  private static final UUID ACTOR_E_REF = UUID.randomUUID();

  private static final String ACTOR_E_LOGIN = "foreign-it-actor-e@brasi.de";
  private static final long ACTOR_E_DB_ID = 1542L;

  /** Nutzer der Firma X (Teilnehmer). */
  private static final UUID USER_X_REF = UUID.randomUUID();

  private static final String USER_X_LOGIN = "foreign-it-user-x@brasi.de";
  private static final long USER_X_DB_ID = 1543L;

  /** Zweiter Nutzer der Firma X (Assignee). */
  private static final UUID USER_X2_REF = UUID.randomUUID();

  private static final String USER_X2_LOGIN = "foreign-it-user-x2@brasi.de";
  private static final long USER_X2_DB_ID = 1544L;

  /** Nutzer der Firma Y. */
  private static final UUID USER_Y_REF = UUID.randomUUID();

  private static final String USER_Y_LOGIN = "foreign-it-user-y@brasi.de";
  private static final long USER_Y_DB_ID = 1545L;

  /** Nutzer der Firma Z. */
  private static final UUID USER_Z_REF = UUID.randomUUID();

  private static final String USER_Z_LOGIN = "foreign-it-user-z@brasi.de";
  private static final long USER_Z_DB_ID = 1546L;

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

    final String pemContent = toPem(RSA_KEY_PAIR.getPublic().getEncoded());
    try {
      pemTempFile = Files.createTempFile("foreign-participant-it-jwk-", ".pem");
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
  @Autowired private TaskParticipantQueryRepository participantQueryRepository;

  @BeforeAll
  static void seedPrerequisites(@Autowired JdbcTemplate jt) {
    // PROD_FIRMA: Dienstleister D und E, betreute Firmen X und Z, Firma Y ohne Dienstleister
    seedFirmaIfAbsent(jt, TENANT_D_ID, TENANT_D_UUID);
    seedFirmaIfAbsent(jt, TENANT_X_ID, TENANT_X_UUID);
    seedFirmaIfAbsent(jt, TENANT_Y_ID, TENANT_Y_UUID);
    seedFirmaIfAbsent(jt, TENANT_E_ID, TENANT_E_UUID);
    seedFirmaIfAbsent(jt, TENANT_Z_ID, TENANT_Z_UUID);
    // Dienstleister-Projektion: D betreut X, E betreut Z (laufend seit gestern)
    seedProviderIfAbsent(jt, 1550L, TENANT_X_ID, TENANT_X_UUID, TENANT_D_UUID);
    seedProviderIfAbsent(jt, 1551L, TENANT_Z_ID, TENANT_Z_UUID, TENANT_E_UUID);
    // PROD_BENUTZER: Akteure in D und E, Nutzer in D, X, Y, Z
    seedBenutzerIfAbsent(jt, ACTOR_D_DB_ID, ACTOR_D_REF, ACTOR_D_LOGIN, TENANT_D_ID);
    seedBenutzerIfAbsent(jt, MEMBER_D_DB_ID, MEMBER_D_REF, MEMBER_D_LOGIN, TENANT_D_ID);
    seedBenutzerIfAbsent(jt, ACTOR_E_DB_ID, ACTOR_E_REF, ACTOR_E_LOGIN, TENANT_E_ID);
    seedBenutzerIfAbsent(jt, USER_X_DB_ID, USER_X_REF, USER_X_LOGIN, TENANT_X_ID);
    seedBenutzerIfAbsent(jt, USER_X2_DB_ID, USER_X2_REF, USER_X2_LOGIN, TENANT_X_ID);
    seedBenutzerIfAbsent(jt, USER_Y_DB_ID, USER_Y_REF, USER_Y_LOGIN, TENANT_Y_ID);
    seedBenutzerIfAbsent(jt, USER_Z_DB_ID, USER_Z_REF, USER_Z_LOGIN, TENANT_Z_ID);
  }

  // ---- Fall 1 + 6: D nimmt Nutzer von X auf, fremde Zeile global lesbar -----------------------

  @Test
  @DisplayName(
      "dienstleister_nimmt_nutzer_der_betreuten_firma_auf: 204, Zeile TENANT_ID=D,"
          + " PARTICIPANT_TENANT_ID=X, findForeignPersonRows liefert sie")
  void dienstleister_nimmt_nutzer_der_betreuten_firma_auf() throws Exception {
    final MockMvc mvc = buildMvc();
    final String tokenD = actorToken(TENANT_D_UUID, ACTOR_D_REF, ACTOR_D_LOGIN);
    final UUID taskId = createTask(mvc, tokenD, "Foreign-IT-Aufnahme-X");

    addParticipants(mvc, tokenD, taskId, USER_X_REF, TENANT_X_UUID)
        .andExpect(status().isNoContent());

    final List<Map<String, Object>> rows = participantRows(taskId, USER_X_REF);
    assertThat(rows).hasSize(1);
    assertThat(((Number) rows.get(0).get("TENANT_ID")).longValue()).isEqualTo(TENANT_D_ID);
    assertThat(((Number) rows.get(0).get("PARTICIPANT_TENANT_ID")).longValue())
        .isEqualTo(TENANT_X_ID);
    assertThat(rows.get(0).get("PARTICIPANT_KIND")).isEqualTo("PERSON");
    assertThat(rows.get(0).get("EXIT_KIND")).isNull();

    // Fall 6: globale Abfrage der fremden Zeile nur unter runAsSystem
    final long taskDbId = taskDbId(taskId);
    final List<TaskParticipant> foreign =
        TenantContextHolder.runAsSystem(
            () -> participantQueryRepository.findForeignPersonRows(taskDbId, USER_X_REF));
    assertThat(foreign).hasSize(1);
    assertThat(foreign.get(0).getParticipantRef()).isEqualTo(USER_X_REF);
    assertThat(foreign.get(0).getParticipantTenantId()).isEqualTo(TENANT_X_ID);
    assertThat(foreign.get(0).getTenantId()).isEqualTo(TENANT_D_ID);
  }

  // ---- Fall 2: Nutzer einer nicht betreuten Firma Y -> 400 ------------------------------------

  @Test
  @DisplayName(
      "nutzer_einer_nicht_betreuten_firma_wird_abgelehnt: Firma Y ohne Dienstleister -> 400")
  void nutzer_einer_nicht_betreuten_firma_wird_abgelehnt() throws Exception {
    final MockMvc mvc = buildMvc();
    final String tokenD = actorToken(TENANT_D_UUID, ACTOR_D_REF, ACTOR_D_LOGIN);
    final UUID taskId = createTask(mvc, tokenD, "Foreign-IT-Aufnahme-Y");

    addParticipants(mvc, tokenD, taskId, USER_Y_REF, TENANT_Y_UUID)
        .andExpect(status().isBadRequest());

    assertThat(participantRows(taskId, USER_Y_REF)).isEmpty();
  }

  // ---- Fall 3: zweiter Dienstleister E nimmt nur Nutzer seiner Firma Z auf -------------------

  @Test
  @DisplayName(
      "zweiter_dienstleister_nimmt_nur_eigene_betreute_firma_auf: E nimmt Z auf -> 204,"
          + " Nutzer von X -> 400")
  void zweiter_dienstleister_nimmt_nur_eigene_betreute_firma_auf() throws Exception {
    final MockMvc mvc = buildMvc();
    final String tokenE = actorToken(TENANT_E_UUID, ACTOR_E_REF, ACTOR_E_LOGIN);
    final UUID taskId = createTask(mvc, tokenE, "Foreign-IT-Aufnahme-E");

    addParticipants(mvc, tokenE, taskId, USER_Z_REF, TENANT_Z_UUID)
        .andExpect(status().isNoContent());

    final List<Map<String, Object>> zRows = participantRows(taskId, USER_Z_REF);
    assertThat(zRows).hasSize(1);
    assertThat(((Number) zRows.get(0).get("TENANT_ID")).longValue()).isEqualTo(TENANT_E_ID);
    assertThat(((Number) zRows.get(0).get("PARTICIPANT_TENANT_ID")).longValue())
        .isEqualTo(TENANT_Z_ID);

    addParticipants(mvc, tokenE, taskId, USER_X_REF, TENANT_X_UUID)
        .andExpect(status().isBadRequest());

    assertThat(participantRows(taskId, USER_X_REF)).isEmpty();
  }

  // ---- Fall 4: D setzt Nutzer von X als Assignee --------------------------------------------

  @Test
  @DisplayName(
      "dienstleister_setzt_fremden_nutzer_als_assignee: PUT /assignees mit assigneeFirms -> 204,"
          + " ASSIGNEE_FLAG=1, PARTICIPANT_TENANT_ID=X")
  void dienstleister_setzt_fremden_nutzer_als_assignee() throws Exception {
    final MockMvc mvc = buildMvc();
    final ObjectMapper om = new ObjectMapper();
    final String tokenD = actorToken(TENANT_D_UUID, ACTOR_D_REF, ACTOR_D_LOGIN);
    final UUID taskId = createTask(mvc, tokenD, "Foreign-IT-Assignee-X");

    final Map<String, Object> body = new HashMap<>();
    body.put("assignees", Set.of(USER_X2_REF.toString()));
    body.put("assigneeFirms", Map.of(USER_X2_REF.toString(), TENANT_X_UUID.toString()));
    mvc.perform(
            put("/api/v1/tasks/" + taskId + "/assignees")
                .header("Authorization", "Bearer " + tokenD)
                .contentType(MediaType.APPLICATION_JSON)
                .content(om.writeValueAsString(body)))
        .andExpect(status().isNoContent());

    final List<Map<String, Object>> rows = participantRows(taskId, USER_X2_REF);
    assertThat(rows).hasSize(1);
    assertThat(((Number) rows.get(0).get("TENANT_ID")).longValue()).isEqualTo(TENANT_D_ID);
    assertThat(((Number) rows.get(0).get("PARTICIPANT_TENANT_ID")).longValue())
        .isEqualTo(TENANT_X_ID);
    assertThat(rows.get(0).get("ASSIGNEE_FLAG")).isEqualTo(Boolean.TRUE);
    assertThat(rows.get(0).get("EXIT_KIND")).isNull();
  }

  // ---- Fall 5: Aufnahme ohne Firmenfeld bleibt unveraendert ---------------------------------

  @Test
  @DisplayName(
      "aufnahme_ohne_firmenfeld_unveraendert: eigener Nutzer in D ohne participantFirms -> 204,"
          + " PARTICIPANT_TENANT_ID=D")
  void aufnahme_ohne_firmenfeld_unveraendert() throws Exception {
    final MockMvc mvc = buildMvc();
    final ObjectMapper om = new ObjectMapper();
    final String tokenD = actorToken(TENANT_D_UUID, ACTOR_D_REF, ACTOR_D_LOGIN);
    final UUID taskId = createTask(mvc, tokenD, "Foreign-IT-Aufnahme-eigen");

    mvc.perform(
            post("/api/v1/tasks/" + taskId + "/participants")
                .header("Authorization", "Bearer " + tokenD)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    om.writeValueAsString(
                        Map.of("participantIds", List.of(MEMBER_D_REF.toString())))))
        .andExpect(status().isNoContent());

    final List<Map<String, Object>> rows = participantRows(taskId, MEMBER_D_REF);
    assertThat(rows).hasSize(1);
    assertThat(((Number) rows.get(0).get("TENANT_ID")).longValue()).isEqualTo(TENANT_D_ID);
    assertThat(((Number) rows.get(0).get("PARTICIPANT_TENANT_ID")).longValue())
        .isEqualTo(TENANT_D_ID);
  }

  // ---- Thema tm-foreign-participant-picker: zulaessige Firmen -------------------------------

  @Test
  @DisplayName(
      "participant_firms_liefert_betreute_firma: Token D -> X mit PROVIDER, nicht D, Y oder Z")
  void participant_firms_liefert_betreute_firma() throws Exception {
    final MockMvc mvc = buildMvc();
    final String tokenD = actorToken(TENANT_D_UUID, ACTOR_D_REF, ACTOR_D_LOGIN);

    final String body =
        mvc.perform(
                get("/api/v1/tasks/participant-firms").header("Authorization", "Bearer " + tokenD))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);

    final JsonNode list = new ObjectMapper().readTree(body);
    assertThat(list.isArray()).isTrue();
    final Map<String, JsonNode> byFirm = new HashMap<>();
    for (final JsonNode entry : list) {
      byFirm.put(entry.get("firmId").asText(), entry);
    }
    assertThat(byFirm).containsKey(TENANT_X_UUID.toString());
    final JsonNode x = byFirm.get(TENANT_X_UUID.toString());
    assertThat(x.get("reasons").size()).isEqualTo(1);
    assertThat(x.get("reasons").get(0).asText()).isEqualTo("PROVIDER");
    assertThat(byFirm)
        .doesNotContainKeys(
            TENANT_D_UUID.toString(), TENANT_Y_UUID.toString(), TENANT_Z_UUID.toString());
  }

  @Test
  @DisplayName(
      "kandidatensuche_mit_firmId_liefert_nutzer_der_betreuten_firma: firmId=X -> USER_X und"
          + " USER_X2 mit firmId X; ohne firmId firmId D")
  void kandidatensuche_mit_firmId_liefert_nutzer_der_betreuten_firma() throws Exception {
    final MockMvc mvc = buildMvc();
    final String tokenD = actorToken(TENANT_D_UUID, ACTOR_D_REF, ACTOR_D_LOGIN);

    final JsonNode foreign =
        searchCandidates(mvc, tokenD, TENANT_X_UUID.toString(), "foreign-it-user-x")
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8)
            .transform(ForeignParticipantAdmissionIT::readJson);
    final Map<String, String> firmByUser = new HashMap<>();
    for (final JsonNode item : foreign.get("items")) {
      firmByUser.put(item.get("userRef").asText(), item.get("firmId").asText());
    }
    assertThat(firmByUser)
        .containsEntry(USER_X_REF.toString(), TENANT_X_UUID.toString())
        .containsEntry(USER_X2_REF.toString(), TENANT_X_UUID.toString());
    assertThat(firmByUser.values()).containsOnly(TENANT_X_UUID.toString());

    final JsonNode own =
        searchCandidates(mvc, tokenD, null, "foreign-it-actor-d")
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8)
            .transform(ForeignParticipantAdmissionIT::readJson);
    assertThat(own.get("items").size()).isEqualTo(1);
    assertThat(own.get("items").get(0).get("userRef").asText()).isEqualTo(ACTOR_D_REF.toString());
    assertThat(own.get("items").get(0).get("firmId").asText()).isEqualTo(TENANT_D_UUID.toString());
  }

  @Test
  @DisplayName(
      "kandidatensuche_mit_unzulaessiger_oder_unbekannter_firma_400: firmId=Y und Zufalls-UUID"
          + " -> 400 NOVA_VALIDATION_FAILED")
  void kandidatensuche_mit_unzulaessiger_oder_unbekannter_firma_400() throws Exception {
    final MockMvc mvc = buildMvc();
    final String tokenD = actorToken(TENANT_D_UUID, ACTOR_D_REF, ACTOR_D_LOGIN);

    for (final UUID firm : List.of(TENANT_Y_UUID, UUID.randomUUID())) {
      final JsonNode error =
          searchCandidates(mvc, tokenD, firm.toString(), null)
              .andExpect(status().isBadRequest())
              .andReturn()
              .getResponse()
              .getContentAsString(StandardCharsets.UTF_8)
              .transform(ForeignParticipantAdmissionIT::readJson);
      assertThat(error.get("errorKey").asText()).isEqualTo("NOVA_VALIDATION_FAILED");
      assertThat(error.get("message").asText())
          .isEqualTo("Diese Firma kann nicht beteiligt werden.");
    }
  }

  @Test
  @DisplayName("kandidatensuche_mit_ungueltiger_uuid_400: firmId=abc -> 400 NOVA_TYPE_MISMATCH")
  void kandidatensuche_mit_ungueltiger_uuid_400() throws Exception {
    final MockMvc mvc = buildMvc();
    final String tokenD = actorToken(TENANT_D_UUID, ACTOR_D_REF, ACTOR_D_LOGIN);

    final JsonNode error =
        searchCandidates(mvc, tokenD, "abc", null)
            .andExpect(status().isBadRequest())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8)
            .transform(ForeignParticipantAdmissionIT::readJson);
    assertThat(error.get("errorKey").asText()).isEqualTo("NOVA_TYPE_MISMATCH");
    assertThat(error.get("message").asText()).contains("firmId");
  }

  @Test
  @DisplayName(
      "gefundener_kandidat_wird_mit_firmenangabe_aufgenommen: Suche firmId=X, dann POST"
          + " participants mit participantFirms -> 204")
  void gefundener_kandidat_wird_mit_firmenangabe_aufgenommen() throws Exception {
    final MockMvc mvc = buildMvc();
    final String tokenD = actorToken(TENANT_D_UUID, ACTOR_D_REF, ACTOR_D_LOGIN);
    final UUID taskId = createTask(mvc, tokenD, "Foreign-IT-Picker-X2");

    final JsonNode page =
        searchCandidates(mvc, tokenD, TENANT_X_UUID.toString(), USER_X2_LOGIN)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8)
            .transform(ForeignParticipantAdmissionIT::readJson);
    assertThat(page.get("items").size()).isEqualTo(1);
    final JsonNode candidate = page.get("items").get(0);
    final UUID userRef = UUID.fromString(candidate.get("userRef").asText());
    final UUID firm = UUID.fromString(candidate.get("firmId").asText());
    assertThat(userRef).isEqualTo(USER_X2_REF);

    addParticipants(mvc, tokenD, taskId, userRef, firm).andExpect(status().isNoContent());

    final List<Map<String, Object>> rows = participantRows(taskId, USER_X2_REF);
    assertThat(rows).hasSize(1);
    assertThat(((Number) rows.get(0).get("PARTICIPANT_TENANT_ID")).longValue())
        .isEqualTo(TENANT_X_ID);
  }

  // ---- Hilfsmethoden -------------------------------------------------------------------------

  private MockMvc buildMvc() {
    return MockMvcBuilders.webAppContextSetup(webApplicationContext)
        .apply(SecurityMockMvcConfigurers.springSecurity())
        .build();
  }

  private static String actorToken(final UUID tenantUuid, final UUID userRef, final String login) {
    return buildJwtWithAuthority(
        tenantUuid, userRef, login, "task-management:TASK_WRITE", "task-management:TASK_READ");
  }

  /** Legt eine Aufgabe per REST an und liefert ihre externe ID. */
  private static UUID createTask(final MockMvc mvc, final String token, final String title)
      throws Exception {
    final ObjectMapper om = new ObjectMapper();
    final String response =
        mvc.perform(
                post("/api/v1/tasks")
                    .header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(om.writeValueAsString(Map.of("title", title))))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    final UUID taskId = UUID.fromString(om.readValue(response, JsonNode.class).get("id").asText());
    assertThat(taskId).isNotNull();
    return taskId;
  }

  /** POST /participants mit Firmenfeld fuer genau einen Nutzer. */
  private static ResultActions addParticipants(
      final MockMvc mvc, final String token, final UUID taskId, final UUID userRef, final UUID firm)
      throws Exception {
    final ObjectMapper om = new ObjectMapper();
    final Map<String, Object> body = new HashMap<>();
    body.put("participantIds", List.of(userRef.toString()));
    body.put("participantFirms", Map.of(userRef.toString(), firm.toString()));
    return mvc.perform(
        post("/api/v1/tasks/" + taskId + "/participants")
            .header("Authorization", "Bearer " + token)
            .contentType(MediaType.APPLICATION_JSON)
            .content(om.writeValueAsString(body)));
  }

  /** GET /participants mit optionalem firmId und q (Rohwerte, auch ungueltige). */
  private static ResultActions searchCandidates(
      final MockMvc mvc, final String token, final String firmId, final String q)
      throws Exception {
    final MockHttpServletRequestBuilder request =
        get("/api/v1/tasks/participants").header("Authorization", "Bearer " + token);
    if (firmId != null) {
      request.param("firmId", firmId);
    }
    if (q != null) {
      request.param("q", q);
    }
    return mvc.perform(request);
  }

  /** Liest einen JSON-Antwortrumpf. */
  private static JsonNode readJson(final String body) {
    try {
      return new ObjectMapper().readTree(body);
    } catch (final IOException e) {
      throw new IllegalStateException("Antwort ist kein JSON: " + body, e);
    }
  }

  /** Interne TASK.ID zur externen UUID. */
  private long taskDbId(final UUID taskExternalId) {
    return jdbcTemplate.queryForObject(
        "SELECT ID FROM [dbo].[TASK] WHERE EXTERNALID = ?", Long.class, taskExternalId);
  }

  /** Alle TASK_PARTICIPANT-Zeilen eines Nutzers an einer Aufgabe, mandantenunabhaengig. */
  private List<Map<String, Object>> participantRows(final UUID taskId, final UUID userRef) {
    return jdbcTemplate.queryForList(
        "SELECT p.TENANT_ID, p.PARTICIPANT_TENANT_ID, p.PARTICIPANT_KIND, p.ASSIGNEE_FLAG,"
            + " p.EXIT_KIND FROM [dbo].[TASK_PARTICIPANT] p"
            + " JOIN [dbo].[TASK] t ON p.TASK_ID = t.ID"
            + " WHERE t.EXTERNALID = ? AND p.PARTICIPANT_REF = ? AND p.ENTITY_STATUS = 'ACTIVE'",
        taskId,
        userRef);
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
   * Laufender Dienstleister-Zeitraum (seit gestern, ohne Ende) in der Projektion {@code
   * TASK_FIRMA_DIENSTLEISTER}; uebrige Basisspalten per Default.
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
            + "VALUES (?, ?, ?, ?, DATEADD(day, -1, GETDATE()), NULL)",
        id,
        id,
        firmTenantId,
        firmRef,
        providerRef);
  }

  private static String toPem(final byte[] der) {
    final String base64 =
        java.util.Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(der);
    return "-----BEGIN PUBLIC KEY-----\n" + base64 + "\n-----END PUBLIC KEY-----";
  }
}
