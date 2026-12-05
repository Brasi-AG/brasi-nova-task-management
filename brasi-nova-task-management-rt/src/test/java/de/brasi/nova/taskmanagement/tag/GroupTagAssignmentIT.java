package de.brasi.nova.taskmanagement.tag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Date;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.context.WebApplicationContext;

/**
 * Integration-Test fuer die Zuordnung und Anzeige von Verbund-Tags an Aufgaben (Intake #153, Thema
 * 4, Ebene 2) gegen echtes MSSQL: Anlage und PATCH-Set ueber /api/v1/tasks, Anzeige im Detail GET
 * /api/v1/tasks/{id} und im Inbox-Snapshot GET /api/v1/tasks ({@code _embedded.tasks[].tagIds}).
 * Dazu die Archivsuche {@code GET /api/v1/tasks/archive/search} ueber Tag-Namen: sie trifft globale
 * Tags und Verbund-Tags des eigenen Konzerns, nicht die eines fremden; Austritt und Rueckkehr
 * wirken wie bei der Anzeige. Erledigt wird per JdbcTemplate gesetzt (Status {@code DONE}).
 *
 * <p>Verbuende: Konzern A (Mutter M mit den Toechtern T, T2 und TL, die im Test austritt und
 * zurueckkehrt) und Konzern B (M2 allein). Die Kanten liegen per JdbcTemplate in {@code
 * TASK_KONZERN_KANTE}. Betrachter der Anzeige ist der aktive Mandant aus dem JWT ({@code
 * lastActiveTenantId}).
 *
 * <p>Context wie {@link GroupTagIT}; eigene, nicht ueberlappende IDs (Firmen 660-664, Kanten ab
 * 9701, Zuordnungen per JdbcTemplate ab 9790001). Uebersprungen, wenn kein MSSQL-Zugang
 * konfiguriert ist ({@link RefSchemaItEnabled}).
 */
@SpringBootTest(
    classes = GroupTagAssignmentIT.ItConfig.class,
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
class GroupTagAssignmentIT {

  private static final String TEST_KID = "group-tag-assignment-it-key";

  private static final String GROUP_TAGS = "/api/v1/group-tags";
  private static final String TAGS = "/api/v1/tags";
  private static final String TASKS = "/api/v1/tasks";
  private static final String ARCHIVE_SEARCH = TASKS + "/archive/search";

  private static final String TASK_READ = "task-management:TASK_READ";
  private static final String TASK_WRITE = "task-management:TASK_WRITE";
  private static final String GROUP_TAG_ADMIN = "task-management:GROUP_TAG_ADMIN";
  private static final String TAG_ADMIN = "task-management:TAG_ADMIN";

  /** Firma mit eigenem Nutzer (PROD_FIRMA.ID = TENANT_ID, UUID = EXTERNALID). */
  private record TestFirm(long id, UUID uuid, long userId, UUID userRef, String login) {

    static TestFirm of(final long id, final String code) {
      return new TestFirm(
          id, UUID.randomUUID(), id + 100L, UUID.randomUUID(), "gta-" + code + "@brasi.de");
    }
  }

  /** Konzern A: Mutter, Eigentuemerin der Verbund-Tags. */
  private static final TestFirm M = TestFirm.of(660L, "m");

  /** Konzern A: Tochter, setzt die Verbund-Tags an ihren Aufgaben. */
  private static final TestFirm T = TestFirm.of(661L, "t");

  /** Konzern A: Schwester von T, setzende Firma fremder Zuordnungen. */
  private static final TestFirm T2 = TestFirm.of(662L, "t2");

  /** Konzern A: Tochter, die den Konzern verlaesst und zurueckkehrt. */
  private static final TestFirm TL = TestFirm.of(663L, "tl");

  /** Konzern B: Mutter ohne Toechter. */
  private static final TestFirm M2 = TestFirm.of(664L, "m2");

  private static final AtomicLong EDGE_IDS = new AtomicLong(9_700L);

  private static final AtomicLong ASSIGNMENT_IDS = new AtomicLong(9_790_000L);

  private static final ObjectMapper OM = new ObjectMapper();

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
      pemTempFile = Files.createTempFile("group-tag-assignment-it-jwk-", ".pem");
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
          // Aufraeumen nach bestem Vermoegen
        }
      }
    }
  }

  @Autowired private WebApplicationContext webApplicationContext;
  @Autowired private JdbcTemplate jdbcTemplate;

  @BeforeAll
  static void seedPrerequisites(@Autowired final JdbcTemplate jt) {
    for (final TestFirm firm : List.of(M, T, T2, TL, M2)) {
      seedFirmaIfAbsent(jt, firm.id(), firm.uuid());
      seedBenutzerIfAbsent(jt, firm.userId(), firm.userRef(), firm.login(), firm.id());
    }
    final LocalDate since = LocalDate.of(2020, 1, 1);
    seedEdge(jt, M, T, since);
    seedEdge(jt, M, T2, since);
    seedEdge(jt, M, TL, since);
  }

  // ---- 1: Tochter setzt Verbund-Tag der Mutter -----------------------------------------------

  @Test
  @DisplayName(
      "tochter_legt_aufgabe_mit_verbundTag_der_mutter_an_201_setzende_firma_t:"
          + " POST /tasks mit tagIds -> 201, SETZENDE_FIRMA_ID = T; Detail und Inbox zeigen den"
          + " Tag")
  void tochter_legt_aufgabe_mit_verbundTag_der_mutter_an_201_setzende_firma_t() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID tag = createGroupTag(mvc, groupAdmin(M), "GTA-Mutter");
    final String writerT = writer(T);

    final UUID task = createTaskWithTags(mvc, writerT, "GTA-Anlage", List.of(tag));

    assertThat(settingFirmIds(task, tag))
        .as("eine aktive Zuordnung, gesetzt von T")
        .containsExactly(T.id());
    assertThat(detailTagIds(mvc, writerT, task)).as("Detail").contains(tag.toString());
    assertThat(inboxTagIds(mvc, writerT, task)).as("Inbox").contains(tag.toString());
  }

  // ---- 2: fremder Konzern --------------------------------------------------------------------

  @Test
  @DisplayName(
      "verbundTag_fremder_konzern_bei_anlage_und_patch_400:"
          + " T setzt den Verbund-Tag von M2 -> 400 bei POST und PATCH, keine Zuordnung")
  void verbundTag_fremder_konzern_bei_anlage_und_patch_400() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID foreign = createGroupTag(mvc, groupAdmin(M2), "GTA-Fremd");
    final String writerT = writer(T);

    perform(mvc, post(TASKS), writerT, taskBody("GTA-Fremd-Anlage", List.of(foreign)))
        .andExpect(status().isBadRequest());

    final UUID task = createTaskWithTags(mvc, writerT, "GTA-Fremd-Patch", List.of());
    perform(mvc, patch(TASKS + "/" + task), writerT, tagIdsBody(List.of(foreign)))
        .andExpect(status().isBadRequest());

    assertThat(activeAssignments(foreign)).as("keine Zuordnung des fremden Tags").isZero();
  }

  // ---- 3: Austritt und Rueckkehr -------------------------------------------------------------

  @Test
  @DisplayName(
      "austritt_blendet_zuordnung_aus_rueckkehr_zeigt_sie_wieder:"
          + " TL verlaesst Konzern A -> Zuordnung bleibt in der DB, Detail und Inbox ohne Tag,"
          + " PATCH mit der Tag-UUID -> 400; neue Kante -> wieder sichtbar")
  void austritt_blendet_zuordnung_aus_rueckkehr_zeigt_sie_wieder() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID tag = createGroupTag(mvc, groupAdmin(M), "GTA-Austritt");
    final String writerTl = writer(TL);
    final UUID task = createTaskWithTags(mvc, writerTl, "GTA-Austritt-Aufgabe", List.of(tag));
    assertThat(detailTagIds(mvc, writerTl, task)).as("vor Austritt").contains(tag.toString());

    // TL verlaesst den Konzern: Kante endet vorgestern.
    jdbcTemplate.update(
        "UPDATE [dbo].[TASK_KONZERN_KANTE] SET GUELTIG_BIS = DATEADD(day, -2, CAST(GETDATE() AS"
            + " DATE)) WHERE MUTTER_REF = ? AND TOCHTER_REF = ?",
        M.uuid(),
        TL.uuid());

    assertThat(settingFirmIds(task, tag)).as("Zuordnung bleibt in der DB").containsExactly(TL.id());
    assertThat(detailTagIds(mvc, writerTl, task)).as("Detail nach Austritt").isEmpty();
    assertThat(inboxTagIds(mvc, writerTl, task)).as("Inbox nach Austritt").isEmpty();

    // Die verborgene Zuordnung ist ueber PATCH nicht erkennbar: dieselbe UUID in der Wunschmenge
    // ergibt denselben 400 wie bei einem nicht waehlbaren Tag ohne Zuordnung; die Zuordnung bleibt.
    perform(mvc, patch(TASKS + "/" + task), writerTl, tagIdsBody(List.of(tag)))
        .andExpect(status().isBadRequest());
    assertThat(settingFirmIds(task, tag)).as("Zuordnung unveraendert").containsExactly(TL.id());

    // Rueckkehr: neue Kante, gueltig seit gestern (alte bleibt beendet).
    seedEdge(jdbcTemplate, M, TL, LocalDate.now().minusDays(1));

    assertThat(settingFirmIds(task, tag)).as("nichts geloescht").containsExactly(TL.id());
    assertThat(detailTagIds(mvc, writerTl, task))
        .as("Detail nach Rueckkehr")
        .contains(tag.toString());
    assertThat(inboxTagIds(mvc, writerTl, task))
        .as("Inbox nach Rueckkehr")
        .contains(tag.toString());
  }

  // ---- 4: deaktivierter Verbund-Tag ----------------------------------------------------------

  @Test
  @DisplayName(
      "deaktivierter_verbundTag_bleibt_angezeigt_neu_setzen_400_unveraendert_senden_ok:"
          + " Detail und Inbox zeigen ihn weiter; an andere Aufgabe -> 400; PATCH mit"
          + " unveraenderter Menge -> 204, bleibt zugeordnet")
  void deaktivierter_verbundTag_bleibt_angezeigt_neu_setzen_400_unveraendert_senden_ok()
      throws Exception {
    final MockMvc mvc = buildMvc();
    final String adminM = groupAdmin(M);
    final UUID tag = createGroupTag(mvc, adminM, "GTA-Deaktiv");
    final String writerT = writer(T);
    final UUID task = createTaskWithTags(mvc, writerT, "GTA-Deaktiv-Aufgabe", List.of(tag));

    perform(mvc, post(GROUP_TAGS + "/" + tag + "/deactivate"), adminM, null)
        .andExpect(status().isNoContent());

    assertThat(detailTagIds(mvc, writerT, task)).as("Detail").contains(tag.toString());
    assertThat(inboxTagIds(mvc, writerT, task)).as("Inbox").contains(tag.toString());

    final UUID other = createTaskWithTags(mvc, writerT, "GTA-Deaktiv-Andere", List.of());
    perform(mvc, patch(TASKS + "/" + other), writerT, tagIdsBody(List.of(tag)))
        .andExpect(status().isBadRequest());
    perform(mvc, post(TASKS), writerT, taskBody("GTA-Deaktiv-Neu", List.of(tag)))
        .andExpect(status().isBadRequest());
    assertThat(settingFirmIds(other, tag)).as("nicht an der anderen Aufgabe").isEmpty();

    perform(mvc, patch(TASKS + "/" + task), writerT, tagIdsBody(List.of(tag)))
        .andExpect(status().isNoContent());
    assertThat(settingFirmIds(task, tag)).as("bleibt zugeordnet").containsExactly(T.id());
    assertThat(detailTagIds(mvc, writerT, task)).contains(tag.toString());
  }

  // ---- 5: nur die setzende Firma entfernt ----------------------------------------------------

  @Test
  @DisplayName(
      "patch_set_entfernt_nur_eigene_zuordnung_fremd_gesetzte_bleibt:"
          + " Zuordnung von T2 an Aufgabe von T bleibt beim PATCH tagIds=[] von T; die eigene"
          + " Zuordnung von T wird entfernt")
  void patch_set_entfernt_nur_eigene_zuordnung_fremd_gesetzte_bleibt() throws Exception {
    final MockMvc mvc = buildMvc();
    final String adminM = groupAdmin(M);
    final UUID foreignSet = createGroupTag(mvc, adminM, "GTA-Von-T2");
    final UUID own = createGroupTag(mvc, adminM, "GTA-Von-T");
    final String writerT = writer(T);
    final UUID task = createTaskWithTags(mvc, writerT, "GTA-Setzende-Firma", List.of(own));
    insertAssignment(task, foreignSet, T.id(), T2.id());

    perform(mvc, patch(TASKS + "/" + task), writerT, tagIdsBody(List.of()))
        .andExpect(status().isNoContent());

    assertThat(settingFirmIds(task, foreignSet))
        .as("Zuordnung von T2 bleibt aktiv")
        .containsExactly(T2.id());
    assertThat(settingFirmIds(task, own)).as("eigene Zuordnung von T entfernt").isEmpty();
  }

  // ---- 6: Loeschen mit Zuordnung -------------------------------------------------------------

  @Test
  @DisplayName(
      "loeschen_des_verbundTags_mit_fremd_gesetzter_zuordnung_409:"
          + " DELETE /group-tags/{id} mit aktiver Zuordnung (gesetzt von T2 an Aufgabe von T) ->"
          + " 409, Tag und Zuordnung bleiben")
  void loeschen_des_verbundTags_mit_fremd_gesetzter_zuordnung_409() throws Exception {
    final MockMvc mvc = buildMvc();
    final String adminM = groupAdmin(M);
    final UUID tag = createGroupTag(mvc, adminM, "GTA-Loeschen");
    final UUID task = createTaskWithTags(mvc, writer(T), "GTA-Loeschen-Aufgabe", List.of());
    insertAssignment(task, tag, T.id(), T2.id());

    perform(mvc, delete(GROUP_TAGS + "/" + tag), adminM, null).andExpect(status().isConflict());

    assertThat(tagState(tag)).as("Tag bleibt ACTIVE").isEqualTo("ACTIVE");
    assertThat(settingFirmIds(task, tag)).as("Zuordnung bleibt").containsExactly(T2.id());
  }

  // ---- 7: Archivsuche ueber Tag-Namen --------------------------------------------------------

  @Test
  @DisplayName(
      "archivsuche_trifft_verbundTag_der_mutter_und_globalen_tag_nicht_den_fremden_konzern:"
          + " erledigte Aufgaben von T; GET /tasks/archive/search?query=Tag-Name -> Treffer fuer"
          + " Verbund-Tag von M und fuer globalen Tag, keiner fuer Verbund-Tag von M2")
  void archivsuche_trifft_verbundTag_der_mutter_und_globalen_tag_nicht_den_fremden_konzern()
      throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID visible = createGroupTag(mvc, groupAdmin(M), "Saphirblau");
    final UUID foreign = createGroupTag(mvc, groupAdmin(M2), "Rubinrot");
    final UUID global = createGlobalTag(mvc, tagAdmin(T), "Smaragdgruen");
    final String writerT = writer(T);
    final UUID taskVisible =
        createTaskWithTags(mvc, writerT, "GTA-Archiv-Sichtbar", List.of(visible));
    final UUID taskGlobal = createTaskWithTags(mvc, writerT, "GTA-Archiv-Global", List.of(global));
    final UUID taskForeign = createTaskWithTags(mvc, writerT, "GTA-Archiv-Fremd", List.of());
    // Die API lehnt den Verbund-Tag eines fremden Konzerns mit 400 ab: direkt in der DB zuordnen.
    insertAssignment(taskForeign, foreign, T.id(), T.id());
    markDone(taskVisible, taskGlobal, taskForeign);

    assertThat(archiveSearchIds(mvc, writerT, "GTA-Archiv-Fremd"))
        .as("Vorbedingung: die erledigte Aufgabe mit fremdem Tag ist im Archiv auffindbar")
        .containsExactly(taskForeign.toString());
    assertThat(archiveSearchIds(mvc, writerT, "Saphirblau"))
        .as("Verbund-Tag von M (Konzern von T)")
        .containsExactly(taskVisible.toString());
    assertThat(archiveSearchIds(mvc, writerT, "Smaragdgruen"))
        .as("globaler Tag")
        .containsExactly(taskGlobal.toString());
    assertThat(archiveSearchIds(mvc, writerT, "Rubinrot"))
        .as("Verbund-Tag von M2 (fremder Konzern)")
        .isEmpty();
  }

  @Test
  @DisplayName(
      "archivsuche_verbundTag_austritt_blendet_treffer_aus_rueckkehr_zeigt_ihn_wieder:"
          + " TL verlaesst Konzern A -> Tag-Name trifft nicht mehr, der Titel weiter; neue Kante ->"
          + " Tag-Name trifft wieder")
  void archivsuche_verbundTag_austritt_blendet_treffer_aus_rueckkehr_zeigt_ihn_wieder()
      throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID tag = createGroupTag(mvc, groupAdmin(M), "Bernsteingelb");
    final String writerTl = writer(TL);
    final UUID task = createTaskWithTags(mvc, writerTl, "GTA-Archiv-Austritt", List.of(tag));
    markDone(task);
    assertThat(archiveSearchIds(mvc, writerTl, "Bernsteingelb"))
        .as("vor Austritt")
        .containsExactly(task.toString());

    endOpenEdge(M, TL);

    assertThat(archiveSearchIds(mvc, writerTl, "GTA-Archiv-Austritt"))
        .as("Vorbedingung: die Aufgabe ist nach Austritt ueber den Titel weiter im Archiv")
        .containsExactly(task.toString());
    assertThat(archiveSearchIds(mvc, writerTl, "Bernsteingelb")).as("nach Austritt").isEmpty();

    // Rueckkehr: neue Kante, gueltig seit gestern (alte bleibt beendet).
    seedEdge(jdbcTemplate, M, TL, LocalDate.now().minusDays(1));

    assertThat(archiveSearchIds(mvc, writerTl, "Bernsteingelb"))
        .as("nach Rueckkehr")
        .containsExactly(task.toString());
  }

  // ---- Hilfsmethoden -------------------------------------------------------------------------

  private MockMvc buildMvc() {
    return MockMvcBuilders.webAppContextSetup(webApplicationContext)
        .apply(SecurityMockMvcConfigurers.springSecurity())
        .build();
  }

  private static ResultActions perform(
      final MockMvc mvc,
      final MockHttpServletRequestBuilder request,
      final String token,
      final String jsonBody)
      throws Exception {
    request.header("Authorization", "Bearer " + token);
    if (jsonBody != null) {
      request.contentType(MediaType.APPLICATION_JSON).content(jsonBody);
    }
    return mvc.perform(request);
  }

  /** POST /api/v1/group-tags, erwartet 201, liefert die UUID aus {@code $.id}. */
  private static UUID createGroupTag(final MockMvc mvc, final String token, final String name)
      throws Exception {
    final String response =
        perform(mvc, post(GROUP_TAGS), token, OM.writeValueAsString(Map.of("name", name)))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(OM.readTree(response).path("id").asText());
  }

  /** POST /api/v1/tags (globaler Katalog), erwartet 201, liefert die UUID aus {@code $.id}. */
  private static UUID createGlobalTag(final MockMvc mvc, final String token, final String name)
      throws Exception {
    final String body = OM.writeValueAsString(Map.of("name", name, "severityCode", "DANGER"));
    final String response =
        perform(mvc, post(TAGS), token, body)
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(OM.readTree(response).path("id").asText());
  }

  /** POST /api/v1/tasks mit initialen tagIds, erwartet 201, liefert die Task-UUID. */
  private static UUID createTaskWithTags(
      final MockMvc mvc, final String token, final String title, final List<UUID> tagIds)
      throws Exception {
    final String response =
        perform(mvc, post(TASKS), token, taskBody(title, tagIds))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(OM.readTree(response).path("id").asText());
  }

  private static String taskBody(final String title, final List<UUID> tagIds) throws Exception {
    return OM.writeValueAsString(Map.of("title", title, "tagIds", tagIds));
  }

  private static String tagIdsBody(final List<UUID> tagIds) throws Exception {
    return OM.writeValueAsString(Map.of("tagIds", tagIds));
  }

  /** {@code tagIds} aus GET /api/v1/tasks/{id}. */
  private static List<String> detailTagIds(final MockMvc mvc, final String token, final UUID taskId)
      throws Exception {
    final String body =
        perform(mvc, get(TASKS + "/" + taskId), token, null)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    final JsonNode tagIds = OM.readTree(body).path("tagIds");
    assertThat(tagIds.isArray()).as("Detail traegt tagIds: " + body).isTrue();
    return texts(tagIds);
  }

  /** {@code tagIds} des Items der Aufgabe aus dem Inbox-Snapshot GET /api/v1/tasks. */
  private static List<String> inboxTagIds(final MockMvc mvc, final String token, final UUID taskId)
      throws Exception {
    final String body =
        perform(mvc, get(TASKS), token, null)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    JsonNode item = null;
    for (final JsonNode node : OM.readTree(body).path("_embedded").path("tasks")) {
      if (taskId.toString().equals(node.path("id").asText())) {
        item = node;
      }
    }
    assertThat(item).as("Aufgabe im Inbox-Snapshot: " + body).isNotNull();
    assertThat(item.path("tagIds").isArray()).as("Inbox-Item traegt tagIds: " + item).isTrue();
    return texts(item.path("tagIds"));
  }

  /** Task-IDs der Treffer von GET /api/v1/tasks/archive/search?query=... (Filter {@code all}). */
  private static List<String> archiveSearchIds(
      final MockMvc mvc, final String token, final String query) throws Exception {
    final String body =
        perform(mvc, get(ARCHIVE_SEARCH).queryParam("query", query), token, null)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    final List<String> ids = new ArrayList<>();
    OM.readTree(body).path("_embedded").path("tasks").forEach(n -> ids.add(n.path("id").asText()));
    return ids;
  }

  private static List<String> texts(final JsonNode array) {
    final List<String> values = new ArrayList<>();
    array.forEach(node -> values.add(node.asText()));
    return values;
  }

  /** SETZENDE_FIRMA_ID aller aktiven Zuordnungen des Tags an der Aufgabe (DB-Beweis). */
  private List<Long> settingFirmIds(final UUID taskId, final UUID tagId) {
    return jdbcTemplate.queryForList(
        "SELECT a.SETZENDE_FIRMA_ID FROM [dbo].[TASK_TAG_ASSIGNMENT] a"
            + " JOIN [dbo].[TASK_TAG] tag ON a.TAG_ID = tag.ID"
            + " JOIN [dbo].[TASK] t ON a.TASK_ID = t.ID"
            + " WHERE t.EXTERNALID = ? AND tag.EXTERNALID = ? AND a.ENTITY_STATUS = 'ACTIVE'",
        Long.class,
        taskId,
        tagId);
  }

  private Integer activeAssignments(final UUID tagId) {
    return jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM [dbo].[TASK_TAG_ASSIGNMENT] a"
            + " JOIN [dbo].[TASK_TAG] tag ON a.TAG_ID = tag.ID"
            + " WHERE tag.EXTERNALID = ? AND a.ENTITY_STATUS = 'ACTIVE'",
        Integer.class,
        tagId);
  }

  private String tagState(final UUID tagId) {
    return jdbcTemplate.queryForObject(
        "SELECT ENTITY_STATUS FROM [dbo].[TASK_TAG] WHERE EXTERNALID = ?", String.class, tagId);
  }

  /** Aktive Zuordnung direkt in der DB, mit frei gewaehlter setzender Firma. */
  private void insertAssignment(
      final UUID taskId, final UUID tagId, final long tenantId, final long settingFirmId) {
    jdbcTemplate.update(
        "INSERT INTO [dbo].[TASK_TAG_ASSIGNMENT] (ID, ENTITY_STATUS, EXTERNALID, VERSION,"
            + " TENANT_ID, TASK_ID, TAG_ID, SETZENDE_FIRMA_ID, ANGELEGT_VON, ANGELEGT_AM)"
            + " SELECT ?, 'ACTIVE', NEWID(), 1, ?, t.ID, tag.ID, ?, 'it-seed', SYSDATETIME()"
            + " FROM [dbo].[TASK] t, [dbo].[TASK_TAG] tag"
            + " WHERE t.EXTERNALID = ? AND tag.EXTERNALID = ?",
        ASSIGNMENT_IDS.incrementAndGet(),
        tenantId,
        settingFirmId,
        taskId,
        tagId);
    assertThat(settingFirmIds(taskId, tagId)).as("Seed-Zuordnung").containsExactly(settingFirmId);
  }

  /** Setzt die Aufgaben direkt in der DB auf DONE (Archiv-Zweig "erledigt"). */
  private void markDone(final UUID... taskIds) {
    for (final UUID taskId : taskIds) {
      final int updated =
          jdbcTemplate.update(
              "UPDATE [dbo].[TASK] SET TASK_STATUS_ID = (SELECT ID FROM [dbo].[DIC_TASK_STATUS]"
                  + " WHERE CODE = 'DONE') WHERE EXTERNALID = ?",
              taskId);
      assertThat(updated).as("Aufgabe auf DONE gesetzt: " + taskId).isEqualTo(1);
    }
  }

  /** Beendet die offene Kante Mutter -> Tochter (Austritt: gueltig bis vorgestern). */
  private void endOpenEdge(final TestFirm mother, final TestFirm child) {
    final int updated =
        jdbcTemplate.update(
            "UPDATE [dbo].[TASK_KONZERN_KANTE] SET GUELTIG_BIS = DATEADD(day, -2, CAST(GETDATE() AS"
                + " DATE)) WHERE MUTTER_REF = ? AND TOCHTER_REF = ? AND GUELTIG_BIS IS NULL",
            mother.uuid(),
            child.uuid());
    assertThat(updated).as("genau eine offene Kante beendet").isEqualTo(1);
  }

  private static String groupAdmin(final TestFirm firm) {
    return token(firm, TASK_READ, GROUP_TAG_ADMIN);
  }

  private static String tagAdmin(final TestFirm firm) {
    return token(firm, TASK_READ, TAG_ADMIN);
  }

  private static String writer(final TestFirm firm) {
    return token(firm, TASK_READ, TASK_WRITE);
  }

  /** JWT mit aktivem Mandanten und Nutzer {@code firm} und flachen {@code authorities}. */
  private static String token(final TestFirm firm, final String... authorities) {
    final String login = firm.login();
    final String profileJson =
        "{\"userId\":\""
            + firm.userRef()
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
        .claim("lastActiveTenantId", firm.uuid().toString())
        .claim("profile", profileJson)
        .claim("authorities", List.of(authorities))
        .claim("global", List.of())
        .claim("byTenant", Map.of())
        .signWith(RSA_KEY_PAIR.getPrivate())
        .compact();
  }

  /** Wirksame Konzern-Kante Mutter -> Tochter ab {@code from}, ohne Ende. */
  private static void seedEdge(
      final JdbcTemplate jt, final TestFirm mother, final TestFirm child, final LocalDate from) {
    jt.update(
        "INSERT INTO [dbo].[TASK_KONZERN_KANTE] (ID, ENTITY_STATUS, TENANT_ID, KANTE_REF,"
            + " MUTTER_REF, TOCHTER_REF, KANTEN_STATUS, GUELTIG_AB, GUELTIG_BIS, QUELL_VERSION,"
            + " ABGERUFEN_AM) VALUES (?, 'ACTIVE', ?, ?, ?, ?, 'ACTIVE', ?, NULL, 1,"
            + " SYSDATETIME())",
        EDGE_IDS.incrementAndGet(),
        child.id(),
        UUID.randomUUID(),
        mother.uuid(),
        child.uuid(),
        java.sql.Date.valueOf(from));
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

  private static String toPem(final byte[] der) {
    final String base64 =
        java.util.Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(der);
    return "-----BEGIN PUBLIC KEY-----\n" + base64 + "\n-----END PUBLIC KEY-----";
  }

  // ---- IT-Context: wie GroupTagIT.ItConfig ---------------------------------------------------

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
        "de.brasi.nova.taskmanagement.attachment",
        "de.brasi.nova.taskmanagement.task",
        "de.brasi.nova.taskmanagement.participant",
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
    de.brasi.nova.taskmanagement.comment.MentionRecipientService.class,
    de.brasi.nova.taskmanagement.division.DivisionMentionItWiring.class,
    // Verbund-Projektion: Paket firmrelation wird nicht gescannt.
    FirmRelationReadService.class,
  })
  static class ItConfig {

    @Bean
    io.keel.framework.api.security.AuditorProvider groupTagAssignmentItAuditorProvider() {
      return () -> "group-tag-assignment-it";
    }
  }
}
