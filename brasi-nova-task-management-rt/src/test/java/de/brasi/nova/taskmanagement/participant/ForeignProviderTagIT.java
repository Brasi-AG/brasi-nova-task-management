package de.brasi.nova.taskmanagement.participant;

import static org.assertj.core.api.Assertions.assertThat;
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
import java.util.ArrayList;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.context.WebApplicationContext;

/**
 * Integration-Test fuer Tags auf Dienstleister-Aufgaben (Intake #153, Thema 6, Baustein B4) gegen
 * echtes MSSQL (Wegwerf-DB) ueber die REST-API.
 *
 * <p>Dienstleister D legt Aufgaben an und nimmt Nutzer seiner betreuten Firma X mit {@code
 * participantFirms} auf. Der Test beweist die Regel, die Entscheid 8b abloest: eine
 * Verbund-Zuordnung (Eigentuemer O, setzende Firma S) an einer Aufgabe des Mandanten T ist fuer den
 * Betrachter V sichtbar, wenn V den Tag waehlen darf oder S == T ist und T den Tag waehlen darf;
 * globale Tags sind immer sichtbar. Aendern und entfernen darf nur die setzende Firma.
 *
 * <ul>
 *   <li>Fall 1: Verbund-Tag von D ist fuer X sichtbar ({@code removable=false}), fehlt im Katalog
 *       von X; {@code tagIds: []} von X laesst ihn stehen
 *   <li>Fall 2: X setzt einen eigenen Verbund-Tag und einen globalen Tag (setzende Firma X, Mandant
 *       D); D sieht nur den globalen, kann ihn nicht entfernen und den Verbund-Tag von X nicht
 *       waehlen (400); Archivsuche und Verlauf von D kennen den Namen des Verbund-Tags nicht
 *   <li>Fall 3: ein Nutzer in D und X, mit Firma X aufgenommen, setzt im Kontext X mit Firma X
 *   <li>Fall 4: beendete Beziehung: PATCH mit {@code tagIds} 404, Zuordnungen unveraendert
 * </ul>
 *
 * <p>Context wie {@link ForeignParticipantAccessIT} (voller Autoconfig-Graph plus {@link
 * FirmRelationReadService}); die Dienstleister-Projektion ({@code TASK_FIRMA_DIENSTLEISTER}) wird
 * per JDBC befuellt. D und X bilden je einen eigenen Verbund ohne Kanten (oberste Mutter = die
 * Firma selbst), Verbund-Tags werden wie in {@code GroupTagAssignmentIT} per {@code POST
 * /api/v1/group-tags} angelegt. Die beendete Beziehung laeuft ueber eine eigene Firma W.
 *
 * <p>Uebersprungen, wenn kein MSSQL-Zugang konfiguriert ist ({@link RefSchemaItEnabled}).
 */
@SpringBootTest(
    classes = {ForeignProviderTagIT.ItConfig.class, FirmRelationReadService.class},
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
      "ksf.security.tenant.entity-class=de.brasi.nova.taskmanagement.refentity.Firm",
      "ksf.web-security.tenant.entity-class=de.brasi.nova.taskmanagement.refentity.Firm",
      "ksf.security.jwt.enabled=true",
      "ksf.module-registration.enabled=false",
      "ksf.web.dev.enabled=true",
    })
@RefSchemaItEnabled
@Execution(ExecutionMode.SAME_THREAD)
class ForeignProviderTagIT {

  private static final String TEST_KID = "foreign-provider-tag-it-key";

  private static final String TASKS = "/api/v1/tasks";
  private static final String TAGS = "/api/v1/tags";
  private static final String GROUP_TAGS = "/api/v1/group-tags";
  private static final String ARCHIVE_SEARCH = TASKS + "/archive/search";

  private static final String TASK_READ = "task-management:TASK_READ";
  private static final String TASK_WRITE = "task-management:TASK_WRITE";
  private static final String GROUP_TAG_ADMIN = "task-management:GROUP_TAG_ADMIN";
  private static final String TAG_ADMIN = "task-management:TAG_ADMIN";

  /** Dienstleister D: Eigentuemer der Aufgaben, betreut X und W, eigener Verbund. */
  private static final long TENANT_D_ID = 1760L;

  private static final UUID TENANT_D_UUID = UUID.randomUUID();

  /** Firma X: von D betreut (laufend), eigener Verbund. */
  private static final long TENANT_X_ID = 1761L;

  private static final UUID TENANT_X_UUID = UUID.randomUUID();

  /** Firma W: von D betreut; die Beziehung wird im Test beendet. */
  private static final long TENANT_W_ID = 1762L;

  private static final UUID TENANT_W_UUID = UUID.randomUUID();

  /** Projektionszeile D betreut W (wird im Test beendet). */
  private static final long PROVIDER_W_ROW_ID = 1781L;

  private static final UUID ACTOR_D_REF = UUID.randomUUID();
  private static final String ACTOR_D_LOGIN = "foreign-tag-actor-d@brasi.de";
  private static final long ACTOR_D_DB_ID = 1770L;

  private static final UUID USER_X_REF = UUID.randomUUID();
  private static final String USER_X_LOGIN = "foreign-tag-user-x@brasi.de";
  private static final long USER_X_DB_ID = 1771L;

  /** Nutzer U: Benutzer in D und in X (zwei Zeilen im Benutzerstamm, dieselbe UUID). */
  private static final UUID USER_U_REF = UUID.randomUUID();

  private static final String USER_U_LOGIN = "foreign-tag-user-u@brasi.de";
  private static final long USER_U_IN_D_DB_ID = 1772L;
  private static final long USER_U_IN_X_DB_ID = 1773L;

  private static final UUID USER_W_REF = UUID.randomUUID();
  private static final String USER_W_LOGIN = "foreign-tag-user-w@brasi.de";
  private static final long USER_W_DB_ID = 1774L;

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
      pemTempFile = Files.createTempFile("foreign-provider-tag-it-jwk-", ".pem");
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
    seedFirmaIfAbsent(jt, TENANT_D_ID, TENANT_D_UUID);
    seedFirmaIfAbsent(jt, TENANT_X_ID, TENANT_X_UUID);
    seedFirmaIfAbsent(jt, TENANT_W_ID, TENANT_W_UUID);
    // Dienstleister-Projektion: D betreut X und W (laufend seit vorgestern)
    seedProviderIfAbsent(jt, 1780L, TENANT_X_ID, TENANT_X_UUID, TENANT_D_UUID);
    seedProviderIfAbsent(jt, PROVIDER_W_ROW_ID, TENANT_W_ID, TENANT_W_UUID, TENANT_D_UUID);
    seedBenutzerIfAbsent(jt, ACTOR_D_DB_ID, ACTOR_D_REF, ACTOR_D_LOGIN, TENANT_D_ID);
    seedBenutzerIfAbsent(jt, USER_X_DB_ID, USER_X_REF, USER_X_LOGIN, TENANT_X_ID);
    seedBenutzerIfAbsent(jt, USER_U_IN_D_DB_ID, USER_U_REF, USER_U_LOGIN, TENANT_D_ID);
    de.brasi.nova.taskmanagement.personfirm.PersonFirmTestData.seedPair(
        jt, USER_U_IN_X_DB_ID, USER_U_REF, TENANT_X_ID);
    seedBenutzerIfAbsent(jt, USER_W_DB_ID, USER_W_REF, USER_W_LOGIN, TENANT_W_ID);
  }

  // ---- Fall 1: Verbund-Tag des Dienstleisters im Fremdpfad ---------------------------------

  @Test
  @DisplayName(
      "verbundTag_des_dienstleisters_fuer_x_sichtbar_nicht_entfernbar: D setzt Td -> Detail von X"
          + " zeigt Td mit removable=false, GET /tags von X ohne Td (Kontrolle: eigener Tc von X"
          + " enthalten), PATCH tagIds=[] von X -> 204 und Td bleibt")
  void verbundTag_des_dienstleisters_fuer_x_sichtbar_nicht_entfernbar() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID td = createGroupTag(mvc, groupAdminD(), "FPT-Td-Verbund-D");
    // Kontroll-Tag: eigener Verbund-Tag von X, muss im Katalog von X stehen
    final UUID tc = createGroupTag(mvc, groupAdminX(), "FPT-Tc-Kontrolle-X");
    final UUID task = createTask(mvc, tokenD(), "FPT-Fall1", List.of(td));
    addForeignParticipant(mvc, tokenD(), task, USER_X_REF, TENANT_X_UUID)
        .andExpect(status().isNoContent());
    final String tokenX = tokenX();

    final JsonNode tdForX = detailTag(mvc, tokenX, task, td);
    assertThat(tdForX).as("Td im Detail von X").isNotNull();
    assertThat(tdForX.path("removable").isBoolean()).as("removable. Tag=" + tdForX).isTrue();
    assertThat(tdForX.path("removable").asBoolean()).as("Td fuer X nicht entfernbar").isFalse();
    assertThat(detailTag(mvc, tokenD(), task, td).path("removable").asBoolean())
        .as("Td fuer D entfernbar")
        .isTrue();

    // Positive Kontrolle zuerst: ohne sie waere "Td fehlt" auch bei leerem Katalog erfuellt.
    final List<String> catalogX = catalogIds(mvc, tokenX);
    assertThat(catalogX)
        .as("Kontrolle: eigener Verbund-Tag Tc im Katalog von X")
        .contains(tc.toString());
    assertThat(catalogX).as("Td fehlt im Katalog von X").doesNotContain(td.toString());

    perform(mvc, patch(TASKS + "/" + task), tokenX, tagIdsBody(List.of()))
        .andExpect(status().isNoContent());
    assertThat(settingFirmIds(task, td))
        .as("Td bleibt, gesetzt von D")
        .containsExactly(TENANT_D_ID);
  }

  // ---- Fall 2: fremder Teilnehmer setzt Verbund-Tag und globalen Tag ------------------------

  @Test
  @DisplayName(
      "fremder_teilnehmer_setzt_tags_mit_firma_x: PATCH von X mit Tx und Gx -> 204, setzende"
          + " Firma X, Mandant D; X: beide removable; D: Tx fehlt, Gx removable=false; PATCH von"
          + " D ohne Gx laesst Gx, mit Tx 400; Archiv und Verlauf von D ohne den Namen von Tx")
  void fremder_teilnehmer_setzt_tags_mit_firma_x() throws Exception {
    final MockMvc mvc = buildMvc();
    final String txName = "FPT-Tx-Lavendel";
    final String gxName = "FPT-Gx-Ocker";
    final UUID tx = createGroupTag(mvc, groupAdminX(), txName);
    final UUID gx = createGlobalTag(mvc, tagAdminD(), gxName);
    final String tokenD = tokenD();
    final String tokenX = tokenX();
    final String title = "FPT-Fall2-Aufgabe";
    final UUID task = createTask(mvc, tokenD, title, List.of());
    addForeignParticipant(mvc, tokenD, task, USER_X_REF, TENANT_X_UUID)
        .andExpect(status().isNoContent());

    perform(mvc, patch(TASKS + "/" + task), tokenX, tagIdsBody(List.of(tx, gx)))
        .andExpect(status().isNoContent());

    assertThat(settingFirmIds(task, tx)).as("Tx gesetzt von X").containsExactly(TENANT_X_ID);
    assertThat(settingFirmIds(task, gx)).as("Gx gesetzt von X").containsExactly(TENANT_X_ID);
    assertThat(assignmentTenantIds(task))
        .as("Zuordnungen im Mandanten D")
        .containsOnly(TENANT_D_ID);

    // Detail von X: beide eigenen Zuordnungen entfernbar
    assertThat(detailTag(mvc, tokenX, task, tx).path("removable").asBoolean())
        .as("Tx fuer X entfernbar")
        .isTrue();
    assertThat(detailTag(mvc, tokenX, task, gx).path("removable").asBoolean())
        .as("Gx fuer X entfernbar")
        .isTrue();

    // Detail von D: Tx verborgen, Gx sichtbar und nicht entfernbar
    assertThat(detailTag(mvc, tokenD, task, tx)).as("Tx im Detail von D verborgen").isNull();
    final JsonNode gxForD = detailTag(mvc, tokenD, task, gx);
    assertThat(gxForD).as("Gx im Detail von D").isNotNull();
    assertThat(gxForD.path("removable").asBoolean()).as("Gx fuer D nicht entfernbar").isFalse();

    // PATCH von D mit seiner (leeren) Liste: Zuordnungen von X bleiben
    perform(mvc, patch(TASKS + "/" + task), tokenD, tagIdsBody(List.of()))
        .andExpect(status().isNoContent());
    assertThat(settingFirmIds(task, gx)).as("Gx bleibt").containsExactly(TENANT_X_ID);
    assertThat(settingFirmIds(task, tx)).as("Tx bleibt").containsExactly(TENANT_X_ID);

    // PATCH von D mit der UUID des fuer D verborgenen Tx: 400 wie eine unbekannte UUID
    perform(mvc, patch(TASKS + "/" + task), tokenD, tagIdsBody(List.of(tx)))
        .andExpect(status().isBadRequest());
    assertThat(settingFirmIds(task, tx))
        .as("Tx nach 400 unveraendert")
        .containsExactly(TENANT_X_ID);
    assertThat(settingFirmIds(task, gx))
        .as("Gx nach 400 unveraendert")
        .containsExactly(TENANT_X_ID);

    // Verlauf in D (Entscheid E1): kein Eintrag mit dem Namen von Tx, genau einer zu Gx
    final long taskDbId = taskDbId(task);
    assertThat(historyRows(taskDbId, txName)).as("kein Verlauf zu Tx").isZero();
    assertThat(historyRows(taskDbId, gxName)).as("ein Verlauf zu Gx").isEqualTo(1);

    // Archivsuche von D ueber Tag-Namen
    markDone(task);
    assertThat(archiveSearchIds(mvc, tokenD, title))
        .as("Vorbedingung: die erledigte Aufgabe ist ueber den Titel im Archiv von D")
        .containsExactly(task.toString());
    assertThat(archiveSearchIds(mvc, tokenD, txName)).as("Name von Tx kein Treffer").isEmpty();
    assertThat(archiveSearchIds(mvc, tokenD, gxName))
        .as("Name von Gx Treffer")
        .containsExactly(task.toString());
  }

  // ---- Fall 3: Nutzer in D und X, aufgenommen mit Firma X ----------------------------------

  @Test
  @DisplayName(
      "nutzer_in_d_und_x_setzt_im_kontext_x_mit_firma_x: U mit participantFirms X aufgenommen,"
          + " PATCH im Kontext X -> 204, SETZENDE_FIRMA_ID = X")
  void nutzer_in_d_und_x_setzt_im_kontext_x_mit_firma_x() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID gu = createGlobalTag(mvc, tagAdminD(), "FPT-Gu-Petrol");
    final String tokenD = tokenD();
    final UUID task = createTask(mvc, tokenD, "FPT-Fall3", List.of());
    addForeignParticipant(mvc, tokenD, task, USER_U_REF, TENANT_X_UUID)
        .andExpect(status().isNoContent());

    final String tokenUinX =
        buildJwtWithAuthority(TENANT_X_UUID, USER_U_REF, USER_U_LOGIN, TASK_WRITE, TASK_READ);
    perform(mvc, patch(TASKS + "/" + task), tokenUinX, tagIdsBody(List.of(gu)))
        .andExpect(status().isNoContent());

    assertThat(settingFirmIds(task, gu)).as("gesetzt mit Firma X").containsExactly(TENANT_X_ID);
    assertThat(assignmentTenantIds(task)).as("Zuordnung im Mandanten D").containsOnly(TENANT_D_ID);
  }

  // ---- Fall 4: beendete Beziehung ----------------------------------------------------------

  @Test
  @DisplayName(
      "beendete_beziehung_patch_tags_404: W setzt Gw, ENDE gestern -> PATCH tagIds von W 404,"
          + " Zuordnungen von D und W unveraendert")
  void beendete_beziehung_patch_tags_404() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID gd = createGlobalTag(mvc, tagAdminD(), "FPT-Gd-Sand");
    final UUID gw = createGlobalTag(mvc, tagAdminD(), "FPT-Gw-Moos");
    final String tokenD = tokenD();
    final UUID task = createTask(mvc, tokenD, "FPT-Fall4", List.of(gd));
    addForeignParticipant(mvc, tokenD, task, USER_W_REF, TENANT_W_UUID)
        .andExpect(status().isNoContent());
    final String tokenW =
        buildJwtWithAuthority(TENANT_W_UUID, USER_W_REF, USER_W_LOGIN, TASK_WRITE, TASK_READ);
    perform(mvc, patch(TASKS + "/" + task), tokenW, tagIdsBody(List.of(gw)))
        .andExpect(status().isNoContent());
    assertThat(settingFirmIds(task, gw)).as("Vorbedingung: Gw von W").containsExactly(TENANT_W_ID);

    final int ended =
        jdbcTemplate.update(
            "UPDATE [dbo].[TASK_FIRMA_DIENSTLEISTER] SET ENDE = DATEADD(day, -1, GETDATE())"
                + " WHERE ID = ?",
            PROVIDER_W_ROW_ID);
    assertThat(ended).as("Beziehung D-W beendet").isEqualTo(1);

    perform(mvc, patch(TASKS + "/" + task), tokenW, tagIdsBody(List.of()))
        .andExpect(status().isNotFound());
    perform(mvc, patch(TASKS + "/" + task), tokenW, tagIdsBody(List.of(gd)))
        .andExpect(status().isNotFound());

    assertThat(settingFirmIds(task, gd)).as("Gd von D unveraendert").containsExactly(TENANT_D_ID);
    assertThat(settingFirmIds(task, gw)).as("Gw von W unveraendert").containsExactly(TENANT_W_ID);
  }

  // ---- Fall 5: fremder Teilnehmer entfernt eigene Tags, nicht die des Dienstleisters --------

  @Test
  @DisplayName(
      "fremder_teilnehmer_entfernt_eigene_tags_nicht_die_von_d: X setzt Tx und Gx an D-Aufgabe mit"
          + " Gd von D; PATCH [Gx] von X -> 204, Tx inaktiv; PATCH [] von X -> 204, Gx inaktiv;"
          + " Gd von D bleibt jeweils aktiv; kein Verlauf zu Tx")
  void fremder_teilnehmer_entfernt_eigene_tags_nicht_die_von_d() throws Exception {
    final MockMvc mvc = buildMvc();
    final String txName = "FPT-Tx-Flieder-Entfernen";
    final UUID tx = createGroupTag(mvc, groupAdminX(), txName);
    final UUID gx = createGlobalTag(mvc, tagAdminD(), "FPT-Gx-Rost-Entfernen");
    final UUID gd = createGlobalTag(mvc, tagAdminD(), "FPT-Gd-Kiesel-Entfernen");
    final String tokenD = tokenD();
    final String tokenX = tokenX();
    final UUID task = createTask(mvc, tokenD, "FPT-Fall5", List.of(gd));
    addForeignParticipant(mvc, tokenD, task, USER_X_REF, TENANT_X_UUID)
        .andExpect(status().isNoContent());

    perform(mvc, patch(TASKS + "/" + task), tokenX, tagIdsBody(List.of(tx, gx)))
        .andExpect(status().isNoContent());
    assertThat(settingFirmIds(task, tx)).as("Vorbedingung: Tx von X").containsExactly(TENANT_X_ID);
    assertThat(settingFirmIds(task, gx)).as("Vorbedingung: Gx von X").containsExactly(TENANT_X_ID);
    assertThat(settingFirmIds(task, gd)).as("Vorbedingung: Gd von D").containsExactly(TENANT_D_ID);

    // Gegenprobe vorab: X sieht Gd von D, darf es aber nicht entfernen
    final JsonNode gdForX = detailTag(mvc, tokenX, task, gd);
    assertThat(gdForX).as("Gd im Detail von X").isNotNull();
    assertThat(gdForX.path("removable").asBoolean()).as("Gd fuer X nicht entfernbar").isFalse();

    // X entfernt den eigenen Verbund-Tag Tx, behaelt Gx (Wunschmenge der eigenen Zuordnungen)
    perform(mvc, patch(TASKS + "/" + task), tokenX, tagIdsBody(List.of(gx)))
        .andExpect(status().isNoContent());
    assertThat(settingFirmIds(task, tx)).as("Tx von X nicht mehr aktiv").isEmpty();
    assertThat(settingFirmIds(task, gx)).as("Gx von X bleibt").containsExactly(TENANT_X_ID);
    assertThat(settingFirmIds(task, gd)).as("Gd von D bleibt").containsExactly(TENANT_D_ID);
    assertThat(detailTag(mvc, tokenX, task, tx)).as("Tx nicht mehr im Detail von X").isNull();

    // X entfernt den eigenen globalen Tag Gx; Gd ist nicht in der Wunschmenge und bleibt trotzdem
    perform(mvc, patch(TASKS + "/" + task), tokenX, tagIdsBody(List.of()))
        .andExpect(status().isNoContent());
    assertThat(settingFirmIds(task, gx)).as("Gx von X nicht mehr aktiv").isEmpty();
    assertThat(settingFirmIds(task, tx)).as("Tx bleibt inaktiv").isEmpty();
    assertThat(settingFirmIds(task, gd))
        .as("Gd von D nach PATCH [] von X unveraendert aktiv")
        .containsExactly(TENANT_D_ID);
    assertThat(assignmentTenantIds(task))
        .as("einzige aktive Zuordnung: Gd im Mandanten D")
        .containsExactly(TENANT_D_ID);
    assertThat(detailTag(mvc, tokenX, task, gx)).as("Gx nicht mehr im Detail von X").isNull();
    assertThat(detailTag(mvc, tokenD, task, gd).path("removable").asBoolean())
        .as("Gd fuer D weiterhin entfernbar")
        .isTrue();

    // Entscheid E1: auch das Entfernen des fuer D verborgenen Tx hinterlaesst keinen Verlauf in D
    assertThat(historyRows(taskDbId(task), txName)).as("kein Verlauf zu Tx").isZero();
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

  private static String tokenD() {
    return buildJwtWithAuthority(TENANT_D_UUID, ACTOR_D_REF, ACTOR_D_LOGIN, TASK_WRITE, TASK_READ);
  }

  private static String tokenX() {
    return buildJwtWithAuthority(TENANT_X_UUID, USER_X_REF, USER_X_LOGIN, TASK_WRITE, TASK_READ);
  }

  private static String groupAdminD() {
    return buildJwtWithAuthority(
        TENANT_D_UUID, ACTOR_D_REF, ACTOR_D_LOGIN, TASK_READ, GROUP_TAG_ADMIN);
  }

  private static String groupAdminX() {
    return buildJwtWithAuthority(
        TENANT_X_UUID, USER_X_REF, USER_X_LOGIN, TASK_READ, GROUP_TAG_ADMIN);
  }

  private static String tagAdminD() {
    return buildJwtWithAuthority(TENANT_D_UUID, ACTOR_D_REF, ACTOR_D_LOGIN, TASK_READ, TAG_ADMIN);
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
  private static UUID createTask(
      final MockMvc mvc, final String token, final String title, final List<UUID> tagIds)
      throws Exception {
    final String response =
        perform(
                mvc,
                post(TASKS),
                token,
                OM.writeValueAsString(Map.of("title", title, "tagIds", tagIds)))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(OM.readTree(response).path("id").asText());
  }

  /** POST /participants mit Firmenfeld fuer genau einen Nutzer. */
  private static ResultActions addForeignParticipant(
      final MockMvc mvc, final String token, final UUID taskId, final UUID userRef, final UUID firm)
      throws Exception {
    final Map<String, Object> body = new HashMap<>();
    body.put("participantIds", List.of(userRef.toString()));
    body.put("participantFirms", Map.of(userRef.toString(), firm.toString()));
    return perform(
        mvc, post(TASKS + "/" + taskId + "/participants"), token, OM.writeValueAsString(body));
  }

  private static String tagIdsBody(final List<UUID> tagIds) throws Exception {
    return OM.writeValueAsString(Map.of("tagIds", tagIds));
  }

  /** Eintrag des Tags aus {@code tags} von GET /api/v1/tasks/{id} (200) oder {@code null}. */
  private static JsonNode detailTag(
      final MockMvc mvc, final String token, final UUID taskId, final UUID tagId) throws Exception {
    final String body =
        perform(mvc, get(TASKS + "/" + taskId), token, null)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    final JsonNode tags = OM.readTree(body).path("tags");
    assertThat(tags.isArray()).as("Detail traegt tags: " + body).isTrue();
    for (final JsonNode tag : tags) {
      if (tagId.toString().equals(tag.path("id").asText())) {
        return tag;
      }
    }
    return null;
  }

  /**
   * Tag-IDs aus GET /api/v1/tags: HAL ({@code _embedded.tags}), plain CollectionModel ({@code
   * content}) oder flaches Array. Jede andere Antwortform (auch HAL ohne {@code _embedded}) laesst
   * den Test scheitern, statt still eine leere Liste zu liefern; ebenso ein Eintrag ohne id.
   */
  private static List<String> catalogIds(final MockMvc mvc, final String token) throws Exception {
    final String body =
        perform(mvc, get(TAGS), token, null)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    final JsonNode root = OM.readTree(body);
    final JsonNode items;
    if (root.isArray()) {
      items = root;
    } else if (root.path("_embedded").path("tags").isArray()) {
      items = root.path("_embedded").path("tags");
    } else if (root.path("content").isArray()) {
      items = root.path("content");
    } else {
      throw new AssertionError("Unbekannte Antwortform von GET " + TAGS + ": " + body);
    }
    final List<String> ids = new ArrayList<>();
    for (final JsonNode item : items) {
      final String id = item.path("id").asText();
      assertThat(id).as("Katalogeintrag ohne id: " + item).isNotBlank();
      ids.add(id);
    }
    return ids;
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

  /** TENANT_ID aller aktiven Zuordnungen der Aufgabe (Speicherort = Mandant der Aufgabe). */
  private List<Long> assignmentTenantIds(final UUID taskId) {
    return jdbcTemplate.queryForList(
        "SELECT a.TENANT_ID FROM [dbo].[TASK_TAG_ASSIGNMENT] a"
            + " JOIN [dbo].[TASK] t ON a.TASK_ID = t.ID"
            + " WHERE t.EXTERNALID = ? AND a.ENTITY_STATUS = 'ACTIVE'",
        Long.class,
        taskId);
  }

  /** Anzahl der Verlaufseintraege der Aufgabe im Mandanten D mit dem Tag-Namen als Detail. */
  private int historyRows(final long taskDbId, final String tagName) {
    return jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM [dbo].[TASK_HISTORY_ENTRY]"
            + " WHERE TASK_ID = ? AND TENANT_ID = ? AND CHANGE_DETAIL = ?",
        Integer.class,
        taskDbId,
        TENANT_D_ID,
        tagName);
  }

  /** Interne TASK.ID zur externen UUID. */
  private long taskDbId(final UUID taskExternalId) {
    return jdbcTemplate.queryForObject(
        "SELECT ID FROM [dbo].[TASK] WHERE EXTERNALID = ?", Long.class, taskExternalId);
  }

  /** Setzt die Aufgabe direkt in der DB auf DONE (Archiv-Zweig "erledigt"). */
  private void markDone(final UUID taskId) {
    final int updated =
        jdbcTemplate.update(
            "UPDATE [dbo].[TASK] SET TASK_STATUS_ID = (SELECT ID FROM [dbo].[DIC_TASK_STATUS]"
                + " WHERE CODE = 'DONE') WHERE EXTERNALID = ?",
            taskId);
    assertThat(updated).as("Aufgabe auf DONE gesetzt: " + taskId).isEqualTo(1);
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

  private static String toPem(final byte[] der) {
    final String base64 =
        java.util.Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(der);
    return "-----BEGIN PUBLIC KEY-----\n" + base64 + "\n-----END PUBLIC KEY-----";
  }

  // ---- IT-Context: wie ForeignParticipantAccessIT (voller Autoconfig-Graph) -----------------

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
    io.keel.framework.api.security.AuditorProvider foreignProviderTagAuditorProvider() {
      return () -> "foreign-provider-tag-it";
    }
  }
}
