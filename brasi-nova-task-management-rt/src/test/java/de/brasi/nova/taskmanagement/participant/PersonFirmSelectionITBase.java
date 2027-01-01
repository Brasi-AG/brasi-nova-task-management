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
import de.brasi.nova.taskmanagement.comment.CommentAttachmentService;
import de.brasi.nova.taskmanagement.comment.CommentController;
import de.brasi.nova.taskmanagement.comment.CommentPartReader;
import de.brasi.nova.taskmanagement.comment.CommentQueryService;
import de.brasi.nova.taskmanagement.comment.CommentService;
import de.brasi.nova.taskmanagement.division.DivisionCandidateController;
import de.brasi.nova.taskmanagement.division.DivisionCandidateService;
import de.brasi.nova.taskmanagement.firmrelation.FirmRelationReadService;
import de.brasi.nova.taskmanagement.personfirm.PersonFirmTestData;
import de.brasi.nova.taskmanagement.refentity.UserReadRepository;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItDb;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItEnabled;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItEnv;
import io.jsonwebtoken.Jwts;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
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

/** REST- und SQL-Server-Vertrag fuer beide Schalterstellungen mit identischem Seed. */
@SpringBootTest(
    classes = {
      AssigneeControllerIT.ItConfig.class,
      FirmRelationReadService.class,
      DivisionCandidateController.class,
      DivisionCandidateService.class,
      CommentController.class,
      CommentService.class,
      CommentQueryService.class,
      CommentAttachmentService.class,
      CommentPartReader.class
    },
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
      "task-management.division-mentions.max-persons=3",
    })
@RefSchemaItEnabled
@Execution(ExecutionMode.SAME_THREAD)
abstract class PersonFirmSelectionITBase {
  private static final String TEST_KID = "person-firm-selection-it-key";
  private static final long TENANT_D_ID = 1901L;
  private static final long TENANT_X_ID = 1902L;
  private static final long TENANT_Y_ID = 1903L;
  private static final UUID TENANT_D_UUID = UUID.randomUUID();
  private static final UUID TENANT_X_UUID = UUID.randomUUID();
  private static final UUID TENANT_Y_UUID = UUID.randomUUID();
  private static final UUID ACTOR_REF = UUID.randomUUID();
  private static final String ACTOR_LOGIN = "person-firm-actor@example.test";
  private static final AtomicLong IDS = new AtomicLong(20_000L);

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
      pemTempFile = Files.createTempFile("person-firm-selection-it-jwk-", ".pem");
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

  @Autowired private WebApplicationContext context;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private UserReadRepository users;

  abstract boolean syncEnabled();

  @BeforeAll
  static void seed(@Autowired final JdbcTemplate jdbc) {
    for (final var entry :
        Map.of(TENANT_D_ID, TENANT_D_UUID, TENANT_X_ID, TENANT_X_UUID, TENANT_Y_ID, TENANT_Y_UUID)
            .entrySet()) {
      jdbc.update(
          "INSERT INTO PROD_FIRMA (ID, ENTITY_STATUS, EXTERNALID, TENANT_ID, GUELTIG_VON)"
              + " VALUES (?, 'ACTIVE', ?, ?, CAST(GETDATE() AS DATE))",
          entry.getKey(),
          entry.getValue().toString(),
          entry.getKey());
    }
    jdbc.update(
        "INSERT INTO PROD_BENUTZER (ID, ENTITY_STATUS, EXTERNALID, TENANT_ID, LOGIN_NAME, VOLLER_NAME)"
            + " VALUES (1904, 'ACTIVE', ?, ?, ?, 'IT Akteur')",
        ACTOR_REF.toString(),
        TENANT_X_ID,
        ACTOR_LOGIN);
    jdbc.update(
        "INSERT INTO TASK_FIRMA_DIENSTLEISTER (ID, TENANT_ID, FIRMA_REF, DIENSTLEISTER_REF, BEGINN)"
            + " VALUES (1905, ?, ?, ?, DATEADD(day, -1, GETDATE()))",
        TENANT_Y_ID,
        TENANT_Y_UUID.toString(),
        TENANT_X_UUID.toString());
  }

  @Test
  void selection_commands_handover_mentions_and_divisions_follow_switch_and_revocation()
      throws Exception {
    final MockMvc mvc = mvc();
    final UUID person = seedPerson();
    final UUID division = UUID.randomUUID();
    final long divisionId = IDS.incrementAndGet();
    jdbc.update(
        "INSERT INTO TASK_ABTEILUNG (ID, TENANT_ID, ABTEILUNG_REF, NAME, ABGERUFEN_AM)"
            + " VALUES (?, ?, ?, 'IT Abteilung', GETDATE())",
        divisionId,
        TENANT_X_ID,
        division.toString());
    jdbc.update(
        "INSERT INTO TASK_ABTEILUNG_MITGLIED (ID, TENANT_ID, ABTEILUNG_ID, MITARBEITER_REF, KERNMITGLIED)"
            + " VALUES (?, ?, ?, ?, 1)",
        IDS.incrementAndGet(),
        TENANT_X_ID,
        divisionId,
        person.toString());
    for (final boolean revoked : List.of(false, true)) {
      final boolean eligible = syncEnabled() && !revoked;
      if (revoked)
        jdbc.update(
            "UPDATE TASK_PERSON_FIRMA SET ENTITY_STATUS = 'DEACTIVE' WHERE PERSON_REF = ?",
            person.toString());
      final JsonNode found =
          read(mvc, get("/api/v1/tasks/participants").param("q", person.toString()));
      assertThat(found.path("items").size()).isEqualTo(eligible ? 1 : 0);
      if (eligible)
        assertThat(found.path("items").get(0).path("firmId").asText())
            .isEqualTo(TENANT_X_UUID.toString());
      final JsonNode preview =
          read(mvc, get("/api/v1/tasks/divisions").param("ids", division.toString()));
      assertThat(preview.path("items").get(0).path("memberCount").asInt())
          .isEqualTo(eligible ? 1 : 0);

      mvc.perform(
              auth(post("/api/v1/tasks"))
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(json(Map.of("title", "IT Anlegen", "assignees", List.of(person)))))
          .andExpect(eligible ? status().isCreated() : status().isBadRequest());
      final UUID assigned = create(mvc);
      mvc.perform(
              auth(put("/api/v1/tasks/" + assigned + "/assignees"))
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(json(Map.of("assignees", List.of(person)))))
          .andExpect(eligible ? status().isNoContent() : status().isBadRequest());
      final UUID added = create(mvc);
      mvc.perform(
              auth(post("/api/v1/tasks/" + added + "/participants"))
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(json(Map.of("participantIds", List.of(person)))))
          .andExpect(eligible ? status().isNoContent() : status().isBadRequest());
      final UUID foreign = create(mvc);
      mvc.perform(
              auth(post("/api/v1/tasks/" + foreign + "/participants"))
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(
                      json(
                          Map.of(
                              "participantIds",
                              List.of(person),
                              "participantFirms",
                              Map.of(person.toString(), TENANT_Y_UUID.toString())))))
          .andExpect(eligible ? status().isNoContent() : status().isBadRequest());
      final UUID handedOver = create(mvc);
      mvc.perform(
              auth(post("/api/v1/tasks/" + handedOver + "/exit"))
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(
                      json(
                          Map.of(
                              "exitKind",
                              "HANDOVER",
                              "handedOverToIds",
                              List.of(person),
                              "shouldStay",
                              true))))
          .andExpect(eligible ? status().isNoContent() : status().isBadRequest());
      for (final boolean byDivision : List.of(false, true)) {
        final UUID mentioned = create(mvc);
        mvc.perform(
                auth(patch("/api/v1/tasks/" + mentioned))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        json(
                            Map.of(
                                "description",
                                "IT Erwaehnung",
                                byDivision ? "divisionMentions" : "mentions",
                                List.of(byDivision ? division : person)))))
            .andExpect(status().isNoContent());
        assertThat(participantCount(mentioned, person)).isEqualTo(eligible ? 1 : 0);
      }
    }
  }

  @Test
  void division_limit_keeps_raw_members_when_disabled_and_filters_before_limit_when_enabled()
      throws Exception {
    final MockMvc mvc = mvc();
    final UUID additional = seedPerson();
    final UUID inactive = seedPerson();
    jdbc.update(
        "UPDATE PROD_BENUTZER SET ENTITY_STATUS = 'DEACTIVE' WHERE EXTERNALID = ?",
        inactive.toString());
    final UUID local = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO PROD_BENUTZER (ID, ENTITY_STATUS, EXTERNALID, TENANT_ID, LOGIN_NAME, VOLLER_NAME)"
            + " VALUES (?, 'ACTIVE', ?, ?, ?, 'IT Stammziel')",
        IDS.incrementAndGet(),
        local.toString(),
        TENANT_X_ID,
        local.toString());
    final UUID division = UUID.randomUUID();
    final long divisionId = IDS.incrementAndGet();
    jdbc.update(
        "INSERT INTO TASK_ABTEILUNG (ID, TENANT_ID, ABTEILUNG_REF, NAME, ABGERUFEN_AM)"
            + " VALUES (?, ?, ?, 'IT Grenzprobe', GETDATE())",
        divisionId,
        TENANT_X_ID,
        division.toString());
    for (final UUID member : List.of(local, additional, inactive, UUID.randomUUID())) {
      jdbc.update(
          "INSERT INTO TASK_ABTEILUNG_MITGLIED"
              + " (ID, TENANT_ID, ABTEILUNG_ID, MITARBEITER_REF, KERNMITGLIED) VALUES (?, ?, ?, ?, 1)",
          IDS.incrementAndGet(),
          TENANT_X_ID,
          divisionId,
          member.toString());
    }
    for (final boolean revoked : List.of(false, true)) {
      if (revoked) {
        jdbc.update(
            "UPDATE TASK_PERSON_FIRMA SET ENTITY_STATUS = 'DEACTIVE' WHERE PERSON_REF = ?",
            additional.toString());
      }
      final int selectable = syncEnabled() && !revoked ? 2 : 1;
      final JsonNode preview =
          read(mvc, get("/api/v1/tasks/divisions").param("ids", division.toString()));
      assertThat(preview.path("items").get(0).path("memberCount").asInt()).isEqualTo(selectable);
      final UUID task = create(mvc);
      mvc.perform(
              auth(patch("/api/v1/tasks/" + task))
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(
                      json(
                          Map.of(
                              "description",
                              "IT Grenzprobe",
                              "divisionMentions",
                              List.of(division)))))
          .andExpect(syncEnabled() ? status().isNoContent() : status().isBadRequest());
      assertThat(participantCount(task, local)).isEqualTo(syncEnabled() ? 1 : 0);
      assertThat(participantCount(task, additional)).isEqualTo(syncEnabled() && !revoked ? 1 : 0);
      assertThat(participantCount(task, inactive)).isZero();
    }
  }

  @Test
  void existing_additional_firm_assignee_keeps_notifications_and_inbox_after_revocation()
      throws Exception {
    final MockMvc mvc = mvc();
    final UUID person = seedPerson();
    final UUID task = create(mvc);
    final long taskId =
        jdbc.queryForObject(
            "SELECT ID FROM TASK WHERE EXTERNALID = ?", Long.class, task.toString());
    final LocalDateTime createdAt = LocalDateTime.now().minusMinutes(1);
    // Bestehende Beteiligung in X, unabhaengig vom Schalter fuer neue Auswahlziele.
    jdbc.update(
        "INSERT INTO TASK_PARTICIPANT (ID, TENANT_ID, TASK_ID, PARTICIPANT_REF, PARTICIPANT_KIND,"
            + " PARTICIPANT_TENANT_ID, CREATOR_FLAG, ASSIGNEE_FLAG, PARTICIPANT_FLAG, ANGELEGT_AM)"
            + " VALUES (?, ?, ?, ?, 'PERSON', ?, 0, 1, 1, ?)",
        IDS.incrementAndGet(),
        TENANT_X_ID,
        taskId,
        person.toString(),
        TENANT_X_ID,
        createdAt);
    jdbc.update(
        "INSERT INTO TASK_USER_STATE (ID, TENANT_ID, TASK_ID, USER_REF, USER_TENANT_ID,"
            + " IS_PINNED, IS_FLAGGED, IS_MUTED, ANGELEGT_AM) VALUES (?, ?, ?, ?, ?, 0, 0, 0, ?)",
        IDS.incrementAndGet(),
        TENANT_X_ID,
        taskId,
        person.toString(),
        TENANT_X_ID,
        createdAt);
    final String authorization = "Bearer " + token(person, TENANT_X_UUID, true);
    final JsonNode before =
        new ObjectMapper()
            .readTree(
                mvc.perform(get("/api/v1/tasks/snapshot").header("Authorization", authorization))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsString());
    assertThat(before.path("tasks").path("items").findValuesAsText("id")).contains(task.toString());
    jdbc.update(
        "UPDATE TASK_PERSON_FIRMA SET ENTITY_STATUS = 'DEACTIVE' WHERE PERSON_REF = ?",
        person.toString());
    TenantContextHolder.runWithTenant(
        new TenantInfo(TENANT_X_UUID, TENANT_X_ID),
        () -> {
          assertThat(users.findActiveByUuids(List.of(person))).isEmpty();
          return null;
        });
    final int notificationsBefore = notificationCount(taskId, person);
    mvc.perform(
            auth(post("/api/v1/tasks/" + task + "/comments"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of("text", "IT Kommentar nach Entzug"))))
        .andExpect(status().isCreated());
    assertThat(notificationCount(taskId, person)).isEqualTo(notificationsBefore + 1);
    final JsonNode after =
        new ObjectMapper()
            .readTree(
                mvc.perform(get("/api/v1/tasks/snapshot").header("Authorization", authorization))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsString());
    assertThat(after.path("tasks").path("items").findValuesAsText("id")).contains(task.toString());
    assertThat(participantCount(task, person)).isEqualTo(1);
  }

  private int notificationCount(final long taskId, final UUID person) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM TASK_NOTIFICATION WHERE TASK_ID = ? AND TENANT_ID = ?"
            + " AND RECIPIENT_REF = ?",
        Integer.class,
        taskId,
        TENANT_X_ID,
        person.toString());
  }

  @Test
  void existing_participation_keeps_name_and_token_access_after_revocation_and_deactivation()
      throws Exception {
    final MockMvc mvc = mvc();
    final UUID person = seedPerson();
    final UUID task = create(mvc);
    final long taskId =
        jdbc.queryForObject(
            "SELECT ID FROM TASK WHERE EXTERNALID = ?", Long.class, task.toString());
    jdbc.update(
        "INSERT INTO TASK_PARTICIPANT (ID, TENANT_ID, TASK_ID, PARTICIPANT_REF, PARTICIPANT_KIND,"
            + " PARTICIPANT_TENANT_ID, CREATOR_FLAG, ASSIGNEE_FLAG, PARTICIPANT_FLAG) VALUES (?, ?, ?, ?, 'PERSON', ?, 0, 0, 1)",
        IDS.incrementAndGet(),
        TENANT_X_ID,
        taskId,
        person.toString(),
        TENANT_X_ID);
    jdbc.update(
        "INSERT INTO TASK_PARTICIPANT (ID, TENANT_ID, TASK_ID, PARTICIPANT_REF, PARTICIPANT_KIND,"
            + " PARTICIPANT_TENANT_ID, CREATOR_FLAG, ASSIGNEE_FLAG, PARTICIPANT_FLAG) VALUES (?, ?, ?, ?, 'PERSON', ?, 0, 0, 1)",
        IDS.incrementAndGet(),
        TENANT_X_ID,
        taskId,
        person.toString(),
        TENANT_Y_ID);
    jdbc.update(
        "UPDATE TASK_PERSON_FIRMA SET ENTITY_STATUS = 'DEACTIVE' WHERE PERSON_REF = ?",
        person.toString());
    jdbc.update(
        "UPDATE PROD_BENUTZER SET ENTITY_STATUS = 'DEACTIVE' WHERE EXTERNALID = ?",
        person.toString());
    TenantContextHolder.runWithTenant(
        new TenantInfo(TENANT_X_UUID, TENANT_X_ID),
        () -> {
          assertThat(users.findActiveByUuids(List.of(person))).isEmpty();
          assertThat(users.findByUuidsAnyStatus(List.of(person)))
              .singleElement()
              .satisfies(user -> assertThat(user.getFullName()).isEqualTo("IT Ziel"));
          assertThat(users.findActiveParticipantsForTasks(List.of(taskId)))
              .extracting(user -> user.getUuid())
              .contains(person);
          assertThat(users.findActiveForeignParticipantsForTasks(List.of(taskId)))
              .extracting(user -> user.getUuid())
              .contains(person);
          return null;
        });
    final String detail =
        mvc.perform(
                get("/api/v1/tasks/" + task)
                    .header("Authorization", "Bearer " + token(person, TENANT_X_UUID, true)))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    final JsonNode detailJson = new ObjectMapper().readTree(detail);
    assertThat(detailJson.path("id").asText()).isEqualTo(task.toString());
    assertThat(
            StreamSupport.stream(detailJson.path("memberships").spliterator(), false)
                .filter(membership -> person.toString().equals(membership.path("userRef").asText()))
                .map(membership -> membership.path("firmId").asText())
                .toList())
        .containsExactlyInAnyOrder(TENANT_X_UUID.toString(), TENANT_Y_UUID.toString());

    final JsonNode snapshot = read(mvc, get("/api/v1/tasks/snapshot"));
    assertThat(
            StreamSupport.stream(snapshot.path("tasks").path("items").spliterator(), false)
                .map(item -> item.path("id").asText())
                .toList())
        .contains(task.toString());
    assertThat(
            StreamSupport.stream(snapshot.path("participantSummaries").spliterator(), false)
                .filter(summary -> person.toString().equals(summary.path("userRef").asText()))
                .toList())
        .singleElement()
        .satisfies(
            summary -> {
              assertThat(summary.path("fullName").asText()).isEqualTo("IT Ziel");
              assertThat(summary.path("loginName").asText()).isEqualTo(person.toString());
            });
    mvc.perform(
            get("/api/v1/tasks/" + task)
                .header("Authorization", "Bearer " + token(person, TENANT_D_UUID, true)))
        .andExpect(status().isNotFound());
    mvc.perform(
            get("/api/v1/tasks/participants")
                .header("Authorization", "Bearer " + token(person, TENANT_X_UUID, false)))
        .andExpect(status().isForbidden());
  }

  private UUID seedPerson() {
    final UUID person = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO PROD_BENUTZER (ID, ENTITY_STATUS, EXTERNALID, TENANT_ID, LOGIN_NAME, VOLLER_NAME)"
            + " VALUES (?, 'ACTIVE', ?, ?, ?, 'IT Ziel')",
        IDS.incrementAndGet(),
        person.toString(),
        TENANT_D_ID,
        person.toString());
    PersonFirmTestData.seedPair(jdbc, IDS.incrementAndGet(), person, TENANT_X_ID);
    PersonFirmTestData.seedPair(jdbc, IDS.incrementAndGet(), person, TENANT_Y_ID);
    return person;
  }

  private int participantCount(final UUID task, final UUID person) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM TASK_PARTICIPANT p JOIN TASK t ON t.ID = p.TASK_ID"
            + " WHERE t.EXTERNALID = ? AND p.PARTICIPANT_REF = ? AND p.ENTITY_STATUS = 'ACTIVE' AND p.EXIT_KIND IS NULL",
        Integer.class,
        task.toString(),
        person.toString());
  }

  private MockMvc mvc() {
    return MockMvcBuilders.webAppContextSetup(context)
        .apply(SecurityMockMvcConfigurers.springSecurity())
        .build();
  }

  private static MockHttpServletRequestBuilder auth(final MockHttpServletRequestBuilder request) {
    return request.header("Authorization", "Bearer " + token(ACTOR_REF, TENANT_X_UUID, true));
  }

  private static JsonNode read(final MockMvc mvc, final MockHttpServletRequestBuilder request)
      throws Exception {
    return new ObjectMapper()
        .readTree(
            mvc.perform(auth(request))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());
  }

  private static UUID create(final MockMvc mvc) throws Exception {
    final String result =
        mvc.perform(
                auth(post("/api/v1/tasks"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json(Map.of("title", "IT Aufgabe"))))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(new ObjectMapper().readTree(result).path("id").asText());
  }

  private static String json(final Object value) throws Exception {
    return new ObjectMapper().writeValueAsString(value);
  }

  private static String token(final UUID person, final UUID tenant, final boolean canRead) {
    final Instant now = Instant.now();
    final String login = person.equals(ACTOR_REF) ? ACTOR_LOGIN : person.toString();
    final String profile =
        "{\"userId\":\""
            + person
            + "\",\"username\":\""
            + login
            + "\",\"firstName\":\"IT\",\"lastName\":\"Test\",\"is2faEnabled\":false,\"is2faVerified\":true}";
    return Jwts.builder()
        .header()
        .keyId(TEST_KID)
        .and()
        .subject(login)
        .issuedAt(Date.from(now.minusSeconds(60)))
        .expiration(Date.from(now.plusSeconds(600)))
        .claim("lastActiveTenantId", tenant.toString())
        .claim("profile", profile)
        .claim(
            "authorities",
            canRead
                ? List.of("task-management:TASK_READ", "task-management:TASK_WRITE")
                : List.of())
        .claim("global", List.of())
        .claim("byTenant", Map.of())
        .signWith(RSA_KEY_PAIR.getPrivate())
        .compact();
  }
}
