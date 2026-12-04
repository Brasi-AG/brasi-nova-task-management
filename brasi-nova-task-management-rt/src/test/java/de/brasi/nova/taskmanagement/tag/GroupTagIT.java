package de.brasi.nova.taskmanagement.tag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.context.WebApplicationContext;

/**
 * Integration-Test fuer Verbund-Tags (Intake #153, Thema 4, Ebene 2) gegen echtes MSSQL: Katalog
 * GET /api/v1/tags und Pflege unter /api/v1/group-tags mit echter Verbund-Projektion.
 *
 * <p>Verbuende: Konzern 1 (Mutter M1, Toechter T1 und T1X), Konzern 2 (M2 allein), Konzern 3 (M3
 * mit T3, spaeter neue Obermutter O) und eine Firma S ohne Kante. Die Kanten liegen per
 * JdbcTemplate in {@code TASK_KONZERN_KANTE}; {@link FirmRelationReadService} liest nur diese
 * Tabelle. Firmen-UUID der Projektion = {@code PROD_FIRMA.EXTERNALID}.
 *
 * <p>Context wie {@link TagAffordanceIT} (voller Enrichment-Graph, HAL-{@code _links}), zusaetzlich
 * {@link FirmRelationReadService}, weil das Paket {@code firmrelation} nicht gescannt wird.
 *
 * <p>Uebersprungen, wenn kein MSSQL-Zugang konfiguriert ist ({@link RefSchemaItEnabled}).
 */
@SpringBootTest(
    classes = GroupTagIT.ItConfig.class,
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
class GroupTagIT {

  private static final String TEST_KID = "group-tag-it-key";

  private static final String GROUP_TAGS = "/api/v1/group-tags";
  private static final String TAGS = "/api/v1/tags";

  private static final String TASK_READ = "task-management:TASK_READ";
  private static final String TASK_WRITE = "task-management:TASK_WRITE";
  private static final String TAG_ADMIN = "task-management:TAG_ADMIN";
  private static final String GROUP_TAG_ADMIN = "task-management:GROUP_TAG_ADMIN";

  /** Firma mit eigenem Nutzer (PROD_FIRMA.ID = TENANT_ID, UUID = EXTERNALID). */
  private record TestFirm(long id, UUID uuid, long userId, UUID userRef, String login) {

    static TestFirm of(final long id, final String code) {
      return new TestFirm(
          id, UUID.randomUUID(), id + 100L, UUID.randomUUID(), "gt-" + code + "@brasi.de");
    }
  }

  /** Konzern 1: Mutter. */
  private static final TestFirm M1 = TestFirm.of(640L, "m1");

  /** Konzern 1: Tochter. */
  private static final TestFirm T1 = TestFirm.of(641L, "t1");

  /** Konzern 1: Tochter, die den Konzern im Loesch-Test verlaesst. */
  private static final TestFirm T1X = TestFirm.of(642L, "t1x");

  /** Konzern 2: Mutter ohne Toechter. */
  private static final TestFirm M2 = TestFirm.of(643L, "m2");

  /** Konzern 3: Mutter, bekommt im Test eine neue Obermutter O. */
  private static final TestFirm M3 = TestFirm.of(644L, "m3");

  /** Konzern 3: Tochter. */
  private static final TestFirm T3 = TestFirm.of(645L, "t3");

  /** Neue Obermutter ueber M3. */
  private static final TestFirm O = TestFirm.of(646L, "o");

  /** Firma ohne Kante in der Projektion. */
  private static final TestFirm S = TestFirm.of(647L, "s");

  private static final AtomicLong EDGE_IDS = new AtomicLong(9_600L);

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
      pemTempFile = Files.createTempFile("group-tag-it-jwk-", ".pem");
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
    for (final TestFirm firm : List.of(M1, T1, T1X, M2, M3, T3, O, S)) {
      seedFirmaIfAbsent(jt, firm.id(), firm.uuid());
      seedBenutzerIfAbsent(jt, firm.userId(), firm.userRef(), firm.login(), firm.id());
    }
    seedEdge(jt, M1, T1);
    seedEdge(jt, M1, T1X);
    seedEdge(jt, M3, T3);
  }

  // ---- 1: globale Pflege ---------------------------------------------------------------------

  @Test
  @DisplayName(
      "tagAdmin_sieht_verbundTag_ohne_pflegeLinks_und_kann_ihn_global_nicht_pflegen:"
          + " TAG_ADMIN in T1 sieht den Verbund-Tag von M1 ohne update/deactivate/delete, globale"
          + " Pflege auf ihm -> 404; globaler Tag behaelt Links und Pflege")
  void tagAdmin_sieht_verbundTag_ohne_pflegeLinks_und_kann_ihn_global_nicht_pflegen()
      throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID groupTag = createGroupTag(mvc, groupAdmin(M1), "GT-Global-Pflege");
    final String tagAdmin = token(T1, T1, TASK_READ, TAG_ADMIN);
    final UUID globalTag = createGlobalTag(mvc, tagAdmin, "GT-Global-Normal");

    final JsonNode groupItem = catalogItem(mvc, tagAdmin, groupTag);
    assertThat(groupItem).as("Verbund-Tag von M1 im Katalog von T1").isNotNull();
    final JsonNode groupLinks = groupItem.path("_links");
    assertThat(groupLinks.has("update")).as("kein update am Verbund-Tag: " + groupItem).isFalse();
    assertThat(groupLinks.has("deactivate")).as("kein deactivate: " + groupItem).isFalse();
    assertThat(groupLinks.has("delete")).as("kein delete: " + groupItem).isFalse();

    final JsonNode globalItem = catalogItem(mvc, tagAdmin, globalTag);
    assertThat(globalItem).as("globaler Tag im Katalog").isNotNull();
    final JsonNode globalLinks = globalItem.path("_links");
    assertThat(globalLinks.path("update").path("href").isTextual())
        .as("globaler Tag behaelt update: " + globalItem)
        .isTrue();
    assertThat(globalLinks.path("deactivate").path("href").isTextual()).isTrue();
    assertThat(globalLinks.path("delete").path("href").isTextual()).isTrue();

    perform(mvc, put(TAGS + "/" + groupTag), tagAdmin, "{\"name\":\"GT-Uebernahme\"}")
        .andExpect(status().isNotFound());
    perform(mvc, post(TAGS + "/" + groupTag + "/deactivate"), tagAdmin, null)
        .andExpect(status().isNotFound());
    perform(mvc, delete(TAGS + "/" + groupTag), tagAdmin, null).andExpect(status().isNotFound());
    assertThat(tagState(groupTag)).isEqualTo("ACTIVE");
    assertThat(tagName(groupTag)).isEqualTo("GT-Global-Pflege");

    perform(mvc, put(TAGS + "/" + globalTag), tagAdmin, "{\"name\":\"GT-Global-Neu\"}")
        .andExpect(status().isNoContent());
    assertThat(tagName(globalTag)).isEqualTo("GT-Global-Neu");
  }

  // ---- 2: Sichtbarkeit im Katalog ------------------------------------------------------------

  @Test
  @DisplayName(
      "tochter_sieht_verbundTag_der_mutter_fremder_konzern_nicht:"
          + " GET /tags in T1 listet den Verbund-Tag von M1, in M2 nicht")
  void tochter_sieht_verbundTag_der_mutter_fremder_konzern_nicht() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID groupTag = createGroupTag(mvc, groupAdmin(M1), "GT-Sichtbar-K1");

    assertThat(catalogItem(mvc, reader(T1), groupTag)).as("T1 sieht Tag von M1").isNotNull();
    assertThat(catalogItem(mvc, reader(M1), groupTag)).as("M1 sieht eigenen Tag").isNotNull();
    assertThat(catalogItem(mvc, reader(M2), groupTag)).as("M2 sieht Tag von M1 nicht").isNull();
  }

  // ---- 3: Pflege mit Recht im Verbund --------------------------------------------------------

  @Test
  @DisplayName(
      "recht_in_tochter_pflegt_verbundTag_der_mutter_ohne_recht_403_fremd_404:"
          + " GROUP_TAG_ADMIN in T1 -> POST 201 (Eigentuemer M1), PUT/deactivate/activate 204;"
          + " ohne Recht 403; M2 mit Recht 404")
  void recht_in_tochter_pflegt_verbundTag_der_mutter_ohne_recht_403_fremd_404() throws Exception {
    final MockMvc mvc = buildMvc();
    final String adminT1 = groupAdmin(T1);
    final UUID ownTag = createGroupTag(mvc, adminT1, "GT-Anlage-T1");
    assertThat(tagTenantId(ownTag)).as("Eigentuemer ist die oberste Mutter M1").isEqualTo(M1.id());

    final UUID motherTag = createGroupTag(mvc, groupAdmin(M1), "GT-Pflege-M1");
    perform(mvc, put(GROUP_TAGS + "/" + motherTag), adminT1, "{\"name\":\"GT-Pflege-T1\"}")
        .andExpect(status().isNoContent());
    assertThat(tagName(motherTag)).isEqualTo("GT-Pflege-T1");
    assertThat(tagTenantId(motherTag)).as("Eigentuemer bleibt M1").isEqualTo(M1.id());
    perform(mvc, post(GROUP_TAGS + "/" + motherTag + "/deactivate"), adminT1, null)
        .andExpect(status().isNoContent());
    assertThat(tagState(motherTag)).isEqualTo("DEACTIVE");
    perform(mvc, post(GROUP_TAGS + "/" + motherTag + "/activate"), adminT1, null)
        .andExpect(status().isNoContent());
    assertThat(tagState(motherTag)).isEqualTo("ACTIVE");

    final String withoutRight = token(T1, T1, TASK_READ, TAG_ADMIN);
    perform(mvc, get(GROUP_TAGS), withoutRight, null).andExpect(status().isForbidden());
    perform(mvc, post(GROUP_TAGS), withoutRight, "{\"name\":\"GT-Verboten\"}")
        .andExpect(status().isForbidden());
    perform(mvc, put(GROUP_TAGS + "/" + motherTag), withoutRight, "{\"name\":\"GT-X\"}")
        .andExpect(status().isForbidden());
    perform(mvc, post(GROUP_TAGS + "/" + motherTag + "/deactivate"), withoutRight, null)
        .andExpect(status().isForbidden());
    perform(mvc, post(GROUP_TAGS + "/" + motherTag + "/activate"), withoutRight, null)
        .andExpect(status().isForbidden());
    perform(mvc, delete(GROUP_TAGS + "/" + motherTag), withoutRight, null)
        .andExpect(status().isForbidden());

    final String foreignAdmin = groupAdmin(M2);
    perform(mvc, put(GROUP_TAGS + "/" + motherTag), foreignAdmin, "{\"name\":\"GT-Fremd\"}")
        .andExpect(status().isNotFound());
    perform(mvc, post(GROUP_TAGS + "/" + motherTag + "/deactivate"), foreignAdmin, null)
        .andExpect(status().isNotFound());
    perform(mvc, post(GROUP_TAGS + "/" + motherTag + "/activate"), foreignAdmin, null)
        .andExpect(status().isNotFound());
    perform(mvc, delete(GROUP_TAGS + "/" + motherTag), foreignAdmin, null)
        .andExpect(status().isNotFound());
    assertThat(groupTagItem(mvc, foreignAdmin, motherTag)).as("nicht in Liste von M2").isNull();

    assertThat(tagName(motherTag)).isEqualTo("GT-Pflege-T1");
    assertThat(tagState(motherTag)).isEqualTo("ACTIVE");
  }

  // ---- 4: Nutzer in zwei Konzernen -----------------------------------------------------------

  @Test
  @DisplayName(
      "nutzer_in_zwei_konzernen_sieht_je_aktivem_mandanten_nur_dessen_verbundTags:"
          + " derselbe Nutzer aktiv in T1 sieht nur Konzern 1, aktiv in M2 nur Konzern 2")
  void nutzer_in_zwei_konzernen_sieht_je_aktivem_mandanten_nur_dessen_verbundTags()
      throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID tagK1 = createGroupTag(mvc, groupAdmin(M1), "GT-Zwei-K1");
    final UUID tagK2 = createGroupTag(mvc, groupAdmin(M2), "GT-Zwei-K2");
    assertThat(tagTenantId(tagK2)).isEqualTo(M2.id());

    final TestFirm user = T1;
    final String activeT1 = token(T1, user, TASK_READ, GROUP_TAG_ADMIN);
    final String activeM2 = token(M2, user, TASK_READ, GROUP_TAG_ADMIN);

    assertThat(catalogItem(mvc, activeT1, tagK1)).as("aktiv T1: Konzern 1").isNotNull();
    assertThat(catalogItem(mvc, activeT1, tagK2)).as("aktiv T1: nicht Konzern 2").isNull();
    assertThat(catalogItem(mvc, activeM2, tagK2)).as("aktiv M2: Konzern 2").isNotNull();
    assertThat(catalogItem(mvc, activeM2, tagK1)).as("aktiv M2: nicht Konzern 1").isNull();

    assertThat(groupTagItem(mvc, activeT1, tagK1)).isNotNull();
    assertThat(groupTagItem(mvc, activeT1, tagK2)).isNull();
    assertThat(groupTagItem(mvc, activeM2, tagK2)).isNotNull();
    assertThat(groupTagItem(mvc, activeM2, tagK1)).isNull();
  }

  // ---- 5: neue Obermutter --------------------------------------------------------------------

  @Test
  @DisplayName(
      "neue_obermutter_alter_verbundTag_bleibt_sichtbar:"
          + " Kante O -> M3 nachtraeglich; Tag mit Eigentuemer M3 bleibt fuer M3, T3 und O"
          + " sichtbar")
  void neue_obermutter_alter_verbundTag_bleibt_sichtbar() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID tag = createGroupTag(mvc, groupAdmin(M3), "GT-Obermutter");
    assertThat(tagTenantId(tag)).isEqualTo(M3.id());
    assertThat(catalogItem(mvc, reader(O), tag)).as("vor der Kante: O sieht nichts").isNull();

    seedEdge(jdbcTemplate, O, M3);

    assertThat(catalogItem(mvc, reader(M3), tag)).as("M3 sieht ihn weiter").isNotNull();
    assertThat(catalogItem(mvc, reader(T3), tag)).as("T3 sieht ihn weiter").isNotNull();
    assertThat(catalogItem(mvc, reader(O), tag)).as("Obermutter O sieht ihn").isNotNull();
    assertThat(groupTagItem(mvc, groupAdmin(O), tag)).as("O pflegt ihn").isNotNull();
    assertThat(tagTenantId(tag)).as("Eigentuemer unveraendert M3").isEqualTo(M3.id());
  }

  // ---- 6: Loeschen ---------------------------------------------------------------------------

  @Test
  @DisplayName(
      "loeschen_mit_unsichtbarer_zuordnung_409_ohne_zuordnung_204_danach_404:"
          + " Zuordnung in T1X, die den Konzern verlassen hat -> 409; ohne Zuordnung -> 204, dann"
          + " 404")
  void loeschen_mit_unsichtbarer_zuordnung_409_ohne_zuordnung_204_danach_404() throws Exception {
    final MockMvc mvc = buildMvc();
    final String adminM1 = groupAdmin(M1);
    final UUID referenced = createGroupTag(mvc, adminM1, "GT-Loeschen-Zuordnung");

    // T1X ordnet den Tag zu, solange sie im Konzern ist.
    final String writerT1x = token(T1X, T1X, TASK_READ, TASK_WRITE);
    final UUID task = createTask(mvc, writerT1x, "GT-Loeschen-Aufgabe");
    perform(
            mvc,
            patch("/api/v1/tasks/" + task),
            writerT1x,
            OM.writeValueAsString(Map.of("tagIds", List.of(referenced))))
        .andExpect(status().isNoContent());
    assertThat(activeAssignments(referenced)).as("Zuordnung in T1X angelegt").isEqualTo(1);

    // T1X verlaesst den Konzern: Kante endet vorgestern.
    jdbcTemplate.update(
        "UPDATE [dbo].[TASK_KONZERN_KANTE] SET GUELTIG_BIS = DATEADD(day, -2, CAST(GETDATE() AS"
            + " DATE)) WHERE MUTTER_REF = ? AND TOCHTER_REF = ?",
        M1.uuid(),
        T1X.uuid());
    assertThat(catalogItem(mvc, reader(T1X), referenced)).as("T1X ist draussen").isNull();

    perform(mvc, delete(GROUP_TAGS + "/" + referenced), adminM1, null)
        .andExpect(status().isConflict());
    assertThat(tagState(referenced)).as("Tag bleibt ACTIVE").isEqualTo("ACTIVE");

    final UUID free = createGroupTag(mvc, adminM1, "GT-Loeschen-Frei");
    perform(mvc, delete(GROUP_TAGS + "/" + free), adminM1, null).andExpect(status().isNoContent());
    assertThat(tagState(free)).isEqualTo("LOGICALDELETED");
    perform(mvc, delete(GROUP_TAGS + "/" + free), adminM1, null).andExpect(status().isNotFound());
    perform(mvc, put(GROUP_TAGS + "/" + free), adminM1, "{\"name\":\"GT-Zurueck\"}")
        .andExpect(status().isNotFound());
    perform(mvc, post(GROUP_TAGS + "/" + free + "/activate"), adminM1, null)
        .andExpect(status().isNotFound());
    assertThat(groupTagItem(mvc, adminM1, free)).as("geloescht: nicht in Pflegeliste").isNull();
    assertThat(catalogItem(mvc, reader(M1), free)).as("geloescht: nicht im Katalog").isNull();
  }

  // ---- 7: Deaktivieren -----------------------------------------------------------------------

  @Test
  @DisplayName(
      "deaktivierter_verbundTag_fehlt_im_katalog_bleibt_in_pflegeliste_activate_zurueck:"
          + " deactivate -> weg aus GET /tags, in GET /group-tags mit modelState DEACTIVE;"
          + " activate -> wieder in GET /tags")
  void deaktivierter_verbundTag_fehlt_im_katalog_bleibt_in_pflegeliste_activate_zurueck()
      throws Exception {
    final MockMvc mvc = buildMvc();
    final String adminM1 = groupAdmin(M1);
    final UUID tag = createGroupTag(mvc, adminM1, "GT-Deaktiv");
    assertThat(catalogItem(mvc, reader(T1), tag)).isNotNull();

    perform(mvc, post(GROUP_TAGS + "/" + tag + "/deactivate"), adminM1, null)
        .andExpect(status().isNoContent());
    assertThat(catalogItem(mvc, reader(T1), tag)).as("deaktiviert: nicht in T1").isNull();
    assertThat(catalogItem(mvc, reader(M1), tag)).as("deaktiviert: nicht in M1").isNull();

    final JsonNode listed = groupTagItem(mvc, adminM1, tag);
    assertThat(listed).as("deaktiviert: in der Pflegeliste").isNotNull();
    // Antwortform wie GroupTagApiExamples.LIST.
    assertThat(listed.path("name").asText()).isEqualTo("GT-Deaktiv");
    assertThat(listed.has("severityCode")).as("severityCode-Feld: " + listed).isTrue();
    assertThat(listed.has("color")).as("color-Feld: " + listed).isTrue();
    assertThat(listed.path("modelState").path("key").asText())
        .as("modelState: " + listed)
        .isEqualTo("DEACTIVE");

    perform(mvc, post(GROUP_TAGS + "/" + tag + "/activate"), adminM1, null)
        .andExpect(status().isNoContent());
    assertThat(catalogItem(mvc, reader(T1), tag)).as("aktiviert: wieder in T1").isNotNull();
    assertThat(groupTagItem(mvc, adminM1, tag).path("modelState").path("key").asText())
        .isEqualTo("ACTIVE");
  }

  // ---- 8: Firma ohne Kante -------------------------------------------------------------------

  @Test
  @DisplayName(
      "firma_ohne_kante_ist_eigene_oberste_mutter_anlage_201:"
          + " S ohne Eintrag in der Projektion legt einen Verbund-Tag mit Eigentuemer S an; nur S"
          + " sieht ihn")
  void firma_ohne_kante_ist_eigene_oberste_mutter_anlage_201() throws Exception {
    final MockMvc mvc = buildMvc();
    final UUID tag = createGroupTag(mvc, groupAdmin(S), "GT-Ohne-Kante");

    assertThat(tagTenantId(tag)).as("Eigentuemer ist S selbst").isEqualTo(S.id());
    assertThat(catalogItem(mvc, reader(S), tag)).as("S sieht ihn").isNotNull();
    assertThat(groupTagItem(mvc, groupAdmin(S), tag)).as("S pflegt ihn").isNotNull();
    assertThat(catalogItem(mvc, reader(T1), tag)).as("T1 sieht ihn nicht").isNull();
    assertThat(catalogItem(mvc, reader(M2), tag)).as("M2 sieht ihn nicht").isNull();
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

  /** POST /api/v1/group-tags, erwartet 201 mit Location, liefert die UUID aus {@code $.id}. */
  private static UUID createGroupTag(final MockMvc mvc, final String token, final String name)
      throws Exception {
    final MvcResult result =
        perform(mvc, post(GROUP_TAGS), token, OM.writeValueAsString(Map.of("name", name)))
            .andExpect(status().isCreated())
            .andReturn();
    final String response = result.getResponse().getContentAsString();
    final UUID id = UUID.fromString(OM.readTree(response).path("id").asText());
    assertThat(result.getResponse().getHeader("Location"))
        .as("Location der Anlage")
        .endsWith(GROUP_TAGS + "/" + id);
    return id;
  }

  /** POST /api/v1/tags (global), erwartet 201. */
  private static UUID createGlobalTag(final MockMvc mvc, final String token, final String name)
      throws Exception {
    final String response =
        perform(mvc, post(TAGS), token, OM.writeValueAsString(Map.of("name", name)))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(OM.readTree(response).path("id").asText());
  }

  /** POST /api/v1/tasks, erwartet 201, liefert die Task-UUID. */
  private static UUID createTask(final MockMvc mvc, final String token, final String title)
      throws Exception {
    final String response =
        perform(mvc, post("/api/v1/tasks"), token, OM.writeValueAsString(Map.of("title", title)))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(OM.readTree(response).path("id").asText());
  }

  /** Item des Tags aus GET /api/v1/tags oder {@code null}. */
  private static JsonNode catalogItem(final MockMvc mvc, final String token, final UUID tagId)
      throws Exception {
    final String body =
        perform(mvc, get(TAGS), token, null)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return findById(catalogItems(OM.readTree(body)), tagId);
  }

  /** Item des Tags aus GET /api/v1/group-tags (JSON-Array) oder {@code null}. */
  private static JsonNode groupTagItem(final MockMvc mvc, final String token, final UUID tagId)
      throws Exception {
    final String body =
        perform(mvc, get(GROUP_TAGS), token, null)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    final JsonNode root = OM.readTree(body);
    assertThat(root.isArray()).as("GET /group-tags ist ein JSON-Array: " + body).isTrue();
    return findById(root, tagId);
  }

  /** Tag-Items aus GET /api/v1/tags: HAL, plain CollectionModel oder flaches Array. */
  private static JsonNode catalogItems(final JsonNode root) {
    if (root.isArray()) {
      return root;
    }
    if (root.path("_embedded").path("tags").isArray()) {
      return root.path("_embedded").path("tags");
    }
    if (root.path("content").isArray()) {
      return root.path("content");
    }
    return OM.createArrayNode();
  }

  private static JsonNode findById(final JsonNode items, final UUID tagId) {
    for (final JsonNode node : items) {
      if (tagId.toString().equals(node.path("id").asText())) {
        return node;
      }
    }
    return null;
  }

  private String tagState(final UUID tagId) {
    return jdbcTemplate.queryForObject(
        "SELECT ENTITY_STATUS FROM [dbo].[TASK_TAG] WHERE EXTERNALID = ?", String.class, tagId);
  }

  private String tagName(final UUID tagId) {
    return jdbcTemplate.queryForObject(
        "SELECT BEZEICHNUNG FROM [dbo].[TASK_TAG] WHERE EXTERNALID = ?", String.class, tagId);
  }

  private Long tagTenantId(final UUID tagId) {
    return jdbcTemplate.queryForObject(
        "SELECT TENANT_ID FROM [dbo].[TASK_TAG] WHERE EXTERNALID = ?", Long.class, tagId);
  }

  private Integer activeAssignments(final UUID tagId) {
    return jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM [dbo].[TASK_TAG_ASSIGNMENT] a"
            + " JOIN [dbo].[TASK_TAG] tag ON a.TAG_ID = tag.ID"
            + " WHERE tag.EXTERNALID = ? AND a.ENTITY_STATUS = 'ACTIVE'",
        Integer.class,
        tagId);
  }

  private static String groupAdmin(final TestFirm firm) {
    return token(firm, firm, TASK_READ, GROUP_TAG_ADMIN);
  }

  private static String reader(final TestFirm firm) {
    return token(firm, firm, TASK_READ);
  }

  /**
   * JWT mit aktivem Mandanten {@code firm}, dem Nutzer der Firma {@code userHome} und flachen
   * {@code authorities}.
   */
  private static String token(
      final TestFirm firm, final TestFirm userHome, final String... authorities) {
    final String login = userHome.login();
    final String profileJson =
        "{\"userId\":\""
            + userHome.userRef()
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

  /** Wirksame Konzern-Kante Mutter -> Tochter, gueltig seit 2020, ohne Ende. */
  private static void seedEdge(final JdbcTemplate jt, final TestFirm mother, final TestFirm child) {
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

  // ---- IT-Context: wie TagAffordanceIT.ItConfig plus Verbund-Projektion ----------------------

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
    io.keel.framework.api.security.AuditorProvider groupTagItAuditorProvider() {
      return () -> "group-tag-it";
    }
  }
}
