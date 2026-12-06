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
import java.util.concurrent.atomic.AtomicLong;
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
 * Integration-Test fuer Konzern-Teilnehmer (Intake #153, Thema {@code tm-group-participants})
 * gegen echtes MSSQL (Wegwerf-DB) ueber die REST-API.
 *
 * <p>Konzern: Mutter M mit den Toechtern D (Eigentuemer der Aufgaben), X, Y und W; P ohne Kante.
 * Zwei Konzernmuetter: A und B mit gemeinsamer Tochter C, A1 Tochter von A, B1 Tochter von B. Die
 * Kanten liegen per JDBC in {@code TASK_KONZERN_KANTE}. Der Test beweist:
 *
 * <ul>
 *   <li>D nimmt Nutzer der Schwester X als Teilnehmer und als Zustaendige auf (gleiche Regel)
 *   <li>Firma P ohne Konzernkante: 400 ohne Mutation
 *   <li>C ist fuer A1 und fuer B1 aufnehmbar, B1 fuer A1 nicht
 *   <li>X liest und kommentiert im eigenen Kontext, nimmt aber nicht auf (403); Y ohne
 *       Beteiligung sieht nichts (404)
 *   <li>ASSIGN, PARTICIPANT und MENTION landen im Mandanten X; eigene Handlung ohne Nachricht
 *   <li>Austritt von W: Detail lesbar ohne Schreib-Links, PATCH 404, nur Archiv, keine Nachricht
 *   <li>Tag von X an einer Aufgabe von D ist nur fuer X entfernbar
 * </ul>
 *
 * <p>Kontext wie {@link ForeignParticipantAccessIT}. Uebersprungen, wenn kein MSSQL-Zugang
 * konfiguriert ist ({@link RefSchemaItEnabled}).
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
class GroupParticipantIT {

  private static final String TEST_KID = "group-participant-it-key";
  private static final String TASKS = "/api/v1/tasks";
  private static final ObjectMapper OM = new ObjectMapper();
  private static final AtomicLong EDGE_IDS = new AtomicLong(2_340L);

  /** Firma: interne ID (zugleich Mandant) und externe UUID. */
  private record Firm(long id, UUID uuid) {}

  /** Nutzer einer Firma; das Token traegt die Firma als Kontext. */
  private record User(long id, UUID ref, String login, Firm firm) {
    String token() {
      return jwt(firm.uuid(), ref, login);
    }
  }

  private static final Firm M = firm(2_301L);
  private static final Firm D = firm(2_302L);
  private static final Firm X = firm(2_303L);
  private static final Firm Y = firm(2_304L);
  private static final Firm W = firm(2_305L);
  private static final Firm P = firm(2_306L);
  private static final Firm A = firm(2_307L);
  private static final Firm B = firm(2_308L);
  private static final Firm C = firm(2_309L);
  private static final Firm A1 = firm(2_310L);
  private static final Firm B1 = firm(2_311L);

  private static final User ACTOR_D = user(2_321L, "gp-actor-d", D);
  private static final User USER_X1 = user(2_322L, "gp-user-x1", X);
  private static final User USER_X2 = user(2_323L, "gp-user-x2", X);
  private static final User USER_Y = user(2_324L, "gp-user-y", Y);
  private static final User USER_W = user(2_325L, "gp-user-w", W);
  private static final User USER_P = user(2_326L, "gp-user-p", P);
  private static final User ACTOR_A1 = user(2_327L, "gp-actor-a1", A1);
  private static final User ACTOR_B1 = user(2_328L, "gp-actor-b1", B1);
  private static final User USER_C = user(2_329L, "gp-user-c", C);
  private static final User USER_B1 = user(2_330L, "gp-user-b1", B1);

  /** Globaler Katalog-Tag, den X an die Aufgabe von D haengt. */
  private static final long TAG_DB_ID = 2_360L;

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

  @Autowired private WebApplicationContext webApplicationContext;
  @Autowired private JdbcTemplate jdbcTemplate;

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
    try {
      pemTempFile = Files.createTempFile("group-participant-it-jwk-", ".pem");
      Files.writeString(
          pemTempFile, toPem(RSA_KEY_PAIR.getPublic().getEncoded()), StandardCharsets.UTF_8);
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
          // Aufraeumen best-effort
        }
      }
    }
  }

  @BeforeAll
  static void seedPrerequisites(@Autowired JdbcTemplate jt) {
    for (final Firm f : List.of(M, D, X, Y, W, P, A, B, C, A1, B1)) {
      seedFirmaIfAbsent(jt, f);
    }
    for (final User u : List.of(ACTOR_D, USER_X1, USER_X2, USER_Y, USER_W, USER_P)) {
      seedBenutzerIfAbsent(jt, u);
    }
    for (final User u : List.of(ACTOR_A1, ACTOR_B1, USER_C, USER_B1)) {
      seedBenutzerIfAbsent(jt, u);
    }
    for (final Firm daughter : List.of(D, X, Y, W)) {
      seedEdge(jt, M, daughter);
    }
    seedEdge(jt, A, C);
    seedEdge(jt, B, C);
    seedEdge(jt, A, A1);
    seedEdge(jt, B, B1);
    tagRef = seedGlobalTag(jt, TAG_DB_ID, "Group-Participant-IT-Tag");
  }

  // ---- Fall 1-3: Aufnahme -------------------------------------------------------------------

  @Test
  @DisplayName("sister_admitted_as_participant_and_assignee: POST 204, PUT assignees 2xx")
  void sister_admitted_as_participant_and_assignee() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID task = createTask(mvc, ACTOR_D, "GP-Aufnahme");
    addParticipant(mvc, ACTOR_D, task, USER_X1).andExpect(status().isNoContent());
    putAssignees(mvc, ACTOR_D, task, USER_X2).andExpect(status().is2xxSuccessful());
    assertForeignRow(task, D, USER_X1, false);
    assertForeignRow(task, D, USER_X2, true);
  }

  @Test
  @DisplayName("firm_without_group_edge_rejected: Teilnehmer und Zustaendige 400 ohne Mutation")
  void firm_without_group_edge_rejected() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID task = createTask(mvc, ACTOR_D, "GP-Ohne-Kante");
    addParticipant(mvc, ACTOR_D, task, USER_P).andExpect(status().isBadRequest());
    putAssignees(mvc, ACTOR_D, task, USER_P).andExpect(status().isBadRequest());
    assertThat(participantRows(task, USER_P)).as("keine Zeile fuer P").isEmpty();
  }

  @Test
  @DisplayName("two_top_parents: C fuer A1 und B1 aufnehmbar, B1 fuer A1 400")
  void two_top_parents_admit_shared_daughter_but_not_cross_group() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID taskA1 = createTask(mvc, ACTOR_A1, "GP-Zwei-Muetter-A1");
    addParticipant(mvc, ACTOR_A1, taskA1, USER_C).andExpect(status().isNoContent());
    assertForeignRow(taskA1, A1, USER_C, false);

    final UUID taskB1 = createTask(mvc, ACTOR_B1, "GP-Zwei-Muetter-B1");
    addParticipant(mvc, ACTOR_B1, taskB1, USER_C).andExpect(status().isNoContent());
    assertForeignRow(taskB1, B1, USER_C, false);

    addParticipant(mvc, ACTOR_A1, taskA1, USER_B1).andExpect(status().isBadRequest());
    assertThat(participantRows(taskA1, USER_B1)).as("B1 nicht im A-Verbund").isEmpty();
  }

  // ---- Fall 4: Zugriff ueber die Mandantengrenze ---------------------------------------------

  @Test
  @DisplayName("sister_reads_and_comments_in_own_context: 200/201, Aufnahme 403, Y 404")
  void sister_reads_and_comments_in_own_context() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID task = createTask(mvc, ACTOR_D, "GP-Zugriff");
    addParticipant(mvc, ACTOR_D, task, USER_X1).andExpect(status().isNoContent());

    final JsonNode links = getJson(mvc, USER_X1, TASKS + "/" + task).path("_links");
    assertThat(links.has("update")).as("update. Links=" + links).isTrue();
    assertThat(links.has("add-comment")).as("add-comment. Links=" + links).isTrue();
    postComment(mvc, USER_X1, task, "Kommentar von X", List.of()).andExpect(status().isCreated());
    addParticipant(mvc, USER_X1, task, USER_X2).andExpect(status().isForbidden());
    assertThat(participantRows(task, USER_X2)).isEmpty();

    perform(mvc, get(TASKS + "/" + task), USER_Y, null).andExpect(status().isNotFound());
    addParticipant(mvc, USER_Y, task, USER_Y).andExpect(status().isNotFound());
    assertThat(participantRows(task, USER_Y)).isEmpty();
  }

  // ---- Fall 5: Benachrichtigungen -------------------------------------------------------------

  @Test
  @DisplayName("notifications_land_in_sister_firm: PARTICIPANT/ASSIGN/MENTION in X, nichts in D")
  void notifications_land_in_sister_firm() throws Exception {
    final MockMvc mvc = buildMvc();
    final int participant0 = notificationCount(USER_X1, X, "PARTICIPANT");
    final int assign0 = notificationCount(USER_X2, X, "ASSIGN");
    final int mention0 = notificationCount(USER_X1, X, "MENTION");

    final UUID task = createTask(mvc, ACTOR_D, "GP-Benachrichtigung");
    addParticipant(mvc, ACTOR_D, task, USER_X1).andExpect(status().isNoContent());
    putAssignees(mvc, ACTOR_D, task, USER_X2).andExpect(status().is2xxSuccessful());
    postComment(mvc, ACTOR_D, task, "Hallo X1", List.of(USER_X1.ref()))
        .andExpect(status().isCreated());

    assertThat(notificationCount(USER_X1, X, "PARTICIPANT") - participant0).isEqualTo(1);
    assertThat(notificationCount(USER_X2, X, "ASSIGN") - assign0).isEqualTo(1);
    assertThat(notificationCount(USER_X1, X, "MENTION") - mention0).isEqualTo(1);
    assertThat(notificationRows(USER_X1, D)).as("X1 nichts in D").isZero();
    assertThat(notificationRows(USER_X2, D)).as("X2 nichts in D").isZero();

    // Eigene Handlung: der Kommentar von X1 erzeugt fuer X1 keine Benachrichtigung.
    final int ownBefore = notificationRows(USER_X1, X);
    postComment(mvc, USER_X1, task, "Antwort von X1", List.of()).andExpect(status().isCreated());
    assertThat(notificationRows(USER_X1, X))
        .as("keine Nachricht ueber eigene Handlung")
        .isEqualTo(ownBefore);
  }

  // ---- Fall 6: Austritt aus dem Konzern -------------------------------------------------------

  @Test
  @DisplayName("group_exit: Detail ohne Schreib-Links, PATCH 404, nur Archiv, keine Nachricht")
  void group_exit_leaves_task_readable_in_archive_only() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID task = createTask(mvc, ACTOR_D, "GP-Austritt");
    putAssignees(mvc, ACTOR_D, task, USER_W).andExpect(status().is2xxSuccessful());
    assertThat(containsTask(getJson(mvc, USER_W, TASKS), task)).as("vor Austritt aktiv").isTrue();

    // W verlaesst den Konzern: Kante endet vorgestern.
    jdbcTemplate.update(
        "UPDATE [dbo].[TASK_KONZERN_KANTE] SET GUELTIG_BIS = DATEADD(day, -2, CAST(GETDATE() AS"
            + " DATE)) WHERE MUTTER_REF = ? AND TOCHTER_REF = ?",
        M.uuid(),
        W.uuid());

    final JsonNode links = getJson(mvc, USER_W, TASKS + "/" + task).path("_links");
    assertThat(links.path("self").path("href").isTextual()).as("self. Links=" + links).isTrue();
    for (final String rel :
        List.of("update", "add-comment", "participants", "assignees", "pin", "flag", "mute")) {
      assertThat(links.has(rel)).as(rel + " darf fehlen. Links=" + links).isFalse();
    }
    perform(mvc, patch(TASKS + "/" + task), USER_W, Map.of("title", "Titel von W"))
        .andExpect(status().isNotFound());

    assertThat(containsTask(getJson(mvc, USER_W, TASKS), task)).as("nicht aktiv").isFalse();
    assertThat(containsTask(getJson(mvc, USER_W, TASKS + "/archive?filter=left"), task))
        .as("Archiv left")
        .isTrue();
    assertThat(containsTask(getJson(mvc, USER_W, TASKS + "/archive?filter=all"), task))
        .as("Archiv all")
        .isTrue();

    final int before = notificationRows(USER_W, W);
    postComment(mvc, ACTOR_D, task, "Kommentar nach Austritt", List.of())
        .andExpect(status().isCreated());
    assertThat(notificationRows(USER_W, W)).as("keine Nachricht nach Austritt").isEqualTo(before);
  }

  // ---- Fall 7: Tag von X an einer Aufgabe von D ----------------------------------------------

  @Test
  @DisplayName("tag_set_by_sister_removable_only_for_her: X removable=true, D removable=false")
  void tag_set_by_sister_removable_only_for_her() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID task = createTask(mvc, ACTOR_D, "GP-Tag");
    addParticipant(mvc, ACTOR_D, task, USER_X1).andExpect(status().isNoContent());
    perform(mvc, patch(TASKS + "/" + task), USER_X1, Map.of("tagIds", List.of(tagRef.toString())))
        .andExpect(status().isNoContent());

    final JsonNode forX = tagOf(getJson(mvc, USER_X1, TASKS + "/" + task));
    assertThat(forX).as("Tag im Detail von X").isNotNull();
    assertThat(forX.path("removable").asBoolean()).as("fuer X entfernbar").isTrue();
    final JsonNode forD = tagOf(getJson(mvc, ACTOR_D, TASKS + "/" + task));
    assertThat(forD).as("Tag im Detail von D").isNotNull();
    assertThat(forD.path("removable").asBoolean()).as("fuer D nicht entfernbar").isFalse();
  }

  // ---- Hilfsmethoden -------------------------------------------------------------------------

  private static Firm firm(final long id) {
    return new Firm(id, UUID.randomUUID());
  }

  private static User user(final long id, final String name, final Firm firm) {
    return new User(id, UUID.randomUUID(), name + "@brasi.de", firm);
  }

  private MockMvc buildMvc() {
    return MockMvcBuilders.webAppContextSetup(webApplicationContext)
        .apply(SecurityMockMvcConfigurers.springSecurity())
        .build();
  }

  /** Request mit Token des Nutzers und optionalem JSON-Body. */
  private static ResultActions perform(
      final MockMvc mvc,
      final MockHttpServletRequestBuilder request,
      final User actor,
      final Object body)
      throws Exception {
    request.header("Authorization", "Bearer " + actor.token());
    if (body != null) {
      request.contentType(MediaType.APPLICATION_JSON).content(OM.writeValueAsString(body));
    }
    return mvc.perform(request);
  }

  /** POST /tasks im Kontext des Eigentuemers, 201, liefert die externe ID. */
  private static UUID createTask(final MockMvc mvc, final User owner, final String title)
      throws Exception {
    final String response =
        perform(mvc, post(TASKS), owner, Map.of("title", title))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(OM.readTree(response).get("id").asText());
  }

  /** POST /participants fuer genau einen Nutzer mit seiner Firma. */
  private static ResultActions addParticipant(
      final MockMvc mvc, final User actor, final UUID task, final User target) throws Exception {
    final Map<String, Object> body = new HashMap<>();
    body.put("participantIds", List.of(target.ref().toString()));
    body.put("participantFirms", Map.of(target.ref().toString(), target.firm().uuid().toString()));
    return perform(mvc, post(TASKS + "/" + task + "/participants"), actor, body);
  }

  /** PUT /assignees: Akteur und Zielnutzer, Zielnutzer mit seiner Firma. */
  private static ResultActions putAssignees(
      final MockMvc mvc, final User actor, final UUID task, final User target) throws Exception {
    final Map<String, Object> body = new HashMap<>();
    body.put("assignees", List.of(actor.ref().toString(), target.ref().toString()));
    body.put("assigneeFirms", Map.of(target.ref().toString(), target.firm().uuid().toString()));
    return perform(mvc, put(TASKS + "/" + task + "/assignees"), actor, body);
  }

  private static ResultActions postComment(
      final MockMvc mvc,
      final User actor,
      final UUID task,
      final String text,
      final List<UUID> mentions)
      throws Exception {
    final Map<String, Object> body = new HashMap<>();
    body.put("text", text);
    if (!mentions.isEmpty()) {
      body.put("mentions", mentions.stream().map(UUID::toString).toList());
    }
    return perform(mvc, post(TASKS + "/" + task + "/comments"), actor, body);
  }

  /** GET mit 200 und geparstem Body. */
  private static JsonNode getJson(final MockMvc mvc, final User actor, final String path)
      throws Exception {
    final String body =
        perform(mvc, get(path), actor, null)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return OM.readTree(body);
  }

  /** Ob die Seite ({@code _embedded.tasks}, {@code content} oder {@code items}) die Aufgabe hat. */
  private static boolean containsTask(final JsonNode page, final UUID task) {
    JsonNode items = page.path("_embedded").path("tasks");
    if (!items.isArray()) {
      items = page.path("content").isArray() ? page.path("content") : page.path("items");
    }
    for (final JsonNode item : items) {
      if (task.toString().equals(item.path("id").asText())) {
        return true;
      }
    }
    return false;
  }

  /** Der Katalog-Tag im Detail oder {@code null}. */
  private static JsonNode tagOf(final JsonNode detail) {
    for (final JsonNode tag : detail.path("tags")) {
      if (tagRef.toString().equals(tag.path("id").asText())) {
        return tag;
      }
    }
    return null;
  }

  /** Genau eine aktive fremde Zeile: Mandant der Aufgabe, Firma des Nutzers, Zustaendigkeit. */
  private void assertForeignRow(
      final UUID task, final Firm owner, final User user, final boolean assignee) {
    final List<Map<String, Object>> rows = participantRows(task, user);
    assertThat(rows).as("Zeilen von " + user.login()).hasSize(1);
    final Map<String, Object> row = rows.get(0);
    assertThat(((Number) row.get("TENANT_ID")).longValue()).isEqualTo(owner.id());
    assertThat(((Number) row.get("PARTICIPANT_TENANT_ID")).longValue()).isEqualTo(user.firm().id());
    assertThat(row.get("ASSIGNEE_FLAG")).as("ASSIGNEE_FLAG").isEqualTo(assignee);
  }

  /** Aktive TASK_PARTICIPANT-Zeilen eines Nutzers an einer Aufgabe, mandantenunabhaengig. */
  private List<Map<String, Object>> participantRows(final UUID task, final User user) {
    return jdbcTemplate.queryForList(
        "SELECT p.TENANT_ID, p.PARTICIPANT_TENANT_ID, p.ASSIGNEE_FLAG"
            + " FROM [dbo].[TASK_PARTICIPANT] p JOIN [dbo].[TASK] t ON p.TASK_ID = t.ID"
            + " WHERE t.EXTERNALID = ? AND p.PARTICIPANT_REF = ? AND p.ENTITY_STATUS = 'ACTIVE'",
        task,
        user.ref());
  }

  /** Benachrichtigungen eines Typ-CODEs fuer den Nutzer im Mandanten. */
  private int notificationCount(final User user, final Firm tenant, final String code) {
    return jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM [dbo].[TASK_NOTIFICATION] n"
            + " JOIN [dbo].[DIC_NOTIFICATION_TYPE] d ON n.TYPE_ID = d.ID"
            + " WHERE n.RECIPIENT_REF = ? AND n.TENANT_ID = ? AND d.CODE = ?",
        Integer.class,
        user.ref(),
        tenant.id(),
        code);
  }

  /** Alle Benachrichtigungen des Nutzers im Mandanten. */
  private int notificationRows(final User user, final Firm tenant) {
    return jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM [dbo].[TASK_NOTIFICATION] WHERE RECIPIENT_REF = ? AND TENANT_ID = ?",
        Integer.class,
        user.ref(),
        tenant.id());
  }

  private static String jwt(final UUID tenantUuid, final UUID userRef, final String login) {
    final String profileJson =
        "{\"userId\":\""
            + userRef
            + "\",\"username\":\""
            + login
            + "\",\"firstName\":\"IT\",\"lastName\":\"Test\","
            + "\"is2faEnabled\":false,\"is2faVerified\":true}";
    final Instant now = Instant.now();
    return Jwts.builder()
        .header()
        .keyId(TEST_KID)
        .and()
        .subject(login)
        .issuedAt(Date.from(now.minusSeconds(60)))
        .expiration(Date.from(now.plusSeconds(600)))
        .claim("lastActiveTenantId", tenantUuid.toString())
        .claim("profile", profileJson)
        .claim("authorities", List.of("task-management:TASK_WRITE", "task-management:TASK_READ"))
        .claim("global", List.of())
        .claim("byTenant", Map.of())
        .signWith(RSA_KEY_PAIR.getPrivate())
        .compact();
  }

  /** Wirksame Konzern-Kante Mutter -> Tochter, gueltig seit 2020, ohne Ende. */
  private static void seedEdge(final JdbcTemplate jt, final Firm mother, final Firm child) {
    jt.update(
        "INSERT INTO [dbo].[TASK_KONZERN_KANTE] (ID, ENTITY_STATUS, TENANT_ID, KANTE_REF,"
            + " MUTTER_REF, TOCHTER_REF, KANTEN_STATUS, GUELTIG_AB, GUELTIG_BIS, QUELL_VERSION,"
            + " ABGERUFEN_AM) VALUES (?, 'ACTIVE', ?, ?, ?, ?, 'ACTIVE', '2020-01-01', NULL, 1,"
            + " SYSDATETIME())",
        EDGE_IDS.incrementAndGet(),
        child.id(),
        UUID.randomUUID(),
        mother.uuid(),
        child.uuid());
  }

  private static void seedFirmaIfAbsent(final JdbcTemplate jt, final Firm firm) {
    jt.update(
        "IF NOT EXISTS (SELECT 1 FROM [dbo].[PROD_FIRMA] WHERE ID = ?) "
            + "INSERT INTO [dbo].[PROD_FIRMA] "
            + "(ID, ENTITY_STATUS, EXTERNALID, VERSION, TENANT_ID, GUELTIG_VON) "
            + "VALUES (?, 'ACTIVE', ?, 1, ?, CAST(GETDATE() AS DATE))",
        firm.id(),
        firm.id(),
        firm.uuid(),
        firm.id());
  }

  private static void seedBenutzerIfAbsent(final JdbcTemplate jt, final User user) {
    jt.update(
        "IF NOT EXISTS (SELECT 1 FROM [dbo].[PROD_BENUTZER] WHERE ID = ?) "
            + "INSERT INTO [dbo].[PROD_BENUTZER] "
            + "(ID, ENTITY_STATUS, EXTERNALID, VERSION, TENANT_ID, LOGIN_NAME, VOLLER_NAME) "
            + "VALUES (?, 'ACTIVE', ?, 1, ?, ?, 'IT Test User')",
        user.id(),
        user.id(),
        user.ref(),
        user.firm().id(),
        user.login());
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
}
