package de.brasi.nova.taskmanagement.firmrelation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.zaxxer.hikari.HikariDataSource;
import de.brasi.nova.taskmanagement.division.TaskEventReceiptStore;
import de.brasi.nova.taskmanagement.entity.TaskFirmProvider;
import de.brasi.nova.taskmanagement.entity.TaskGroupEdge;
import de.brasi.nova.taskmanagement.firmrelation.FirmRelationFetchResult.Found;
import de.brasi.nova.taskmanagement.firmrelation.model.FirmRelationPayloads.CorporateGroupEdgePayload;
import de.brasi.nova.taskmanagement.firmrelation.model.FirmRelationPayloads.FirmRelationStatePayload;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import de.brasi.nova.taskmanagement.repository.FirmRelationResyncTenantRow;
import de.brasi.nova.taskmanagement.repository.TaskEventReceiptQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskFirmProviderQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskFirmRelationQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskGroupEdgeQueryRepository;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItDb;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItEnabled;
import de.brasi.nova.taskmanagement.security.it.RefSchemaItEnv;
import io.keel.framework.api.model.EntityState;
import io.keel.framework.api.security.AuditorProvider;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import io.keel.framework.integration.autoconfigure.KsfIntegrationAutoConfiguration;
import io.keel.framework.persistence.autoconfigure.KsfPersistenceAutoConfiguration;
import io.keel.framework.persistence.factory.EnableNovaRepositories;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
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
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Real-MSSQL-IT der read-only Verbund-Projektion (Intake #153, Thema 2): {@link
 * FirmRelationProjectionService} schreibt {@code TASK_VERBUND_FIRMA}, {@code TASK_KONZERN_KANTE}
 * und {@code TASK_FIRMA_DIENSTLEISTER}; {@link FirmRelationReadService} liest oberste Mutter und
 * Dienstleister mandantenuebergreifend.
 *
 * <p>Belegt: Konzern ueber drei Ebenen, zwei Muetter und Firma ohne Mutter; Gueltigkeitsende beim
 * Lesen; Abweisen eines Zyklus; Dienstleisterwechsel mit Zeitraeumen; Neuheitsregel und
 * Wiederholung ohne neue Zeilen; Kanten-Signal ueber zwei Mandanten mit Wiederherstellung des
 * aeusseren Mandanten; Mandanten fuer den Nachtlauf und Aufbewahrung der Quittungen; Schreibschutz
 * ausserhalb des Sync-Scopes; Graph-Lock bei gegenlaeufigen Kanten zweier paralleler Transaktionen.
 *
 * <p>Zwei-Thread-Faelle zum Graph-Lock (Fixrunde 3): Jede Kantenschreibung nimmt den Lock vor der
 * Bewertung der wirksamen Zeile, in beiden Reihenfolgen zweier Mandanten (Mandant B haelt zuerst,
 * Mandant A haelt zuerst mit lokal unveraendertem Stand), und bewertet danach neu.
 *
 * <p>Jeder Aufruf von {@code apply} laeuft wie im Abgleich im {@link FirmRelationSyncScope}, in
 * einem eigenen {@link TransactionTemplate} und unter dem Mandantenkontext. Abrufstart-Zeiten sind
 * feste Werte (t1 &lt; t2 &lt; t3), die Uhr des Lese-Dienstes und des Processors steht auf t3.
 * Jeder Test nutzt eigene zufaellige Firmen- und Kanten-UUIDs und filtert seine Abfragen darauf,
 * keine Annahme ueber die Sortierung von UUIDs.
 *
 * <p>Kontext wie {@code DivisionProjectionIT} (Pakete {@code entity}, {@code repository}, {@code
 * refentity} plus gezielt importierte Dienste). Uebersprungen, wenn kein MSSQL-Zugang konfiguriert
 * ist ({@link RefSchemaItEnabled}).
 */
@SpringBootTest(
    classes = FirmRelationProjectionIT.ItConfig.class,
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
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
    })
@RefSchemaItEnabled
@Execution(ExecutionMode.SAME_THREAD)
class FirmRelationProjectionIT {

  private static final long TENANT_A_ID = 571L;
  private static final UUID TENANT_A_UUID = UUID.fromString("00000057-0000-0057-0000-000000000571");
  private static final long TENANT_B_ID = 572L;
  private static final UUID TENANT_B_UUID = UUID.fromString("00000057-0000-0057-0000-000000000572");
  private static final long TENANT_OUTER_ID = 573L;
  private static final UUID TENANT_OUTER_UUID =
      UUID.fromString("00000057-0000-0057-0000-000000000573");
  private static final long TENANT_HEAD_ID = 574L;
  private static final UUID TENANT_HEAD_UUID =
      UUID.fromString("00000057-0000-0057-0000-000000000574");
  private static final long TENANT_DEAD_FIRM_ID = 575L;
  private static final UUID TENANT_DEAD_FIRM_UUID =
      UUID.fromString("00000057-0000-0057-0000-000000000575");
  private static final long TENANT_DEAD_DIVISION_ID = 576L;
  private static final UUID TENANT_DEAD_DIVISION_UUID =
      UUID.fromString("00000057-0000-0057-0000-000000000576");

  private static final ZoneId ZONE = ZoneId.of("Europe/Berlin");
  private static final LocalDateTime T1 = LocalDateTime.of(2026, 11, 20, 10, 0, 0);
  private static final LocalDateTime T2 = T1.plusMinutes(5);
  private static final LocalDateTime T3 = T2.plusMinutes(5);
  private static final Clock CLOCK = Clock.fixed(T3.atZone(ZONE).toInstant(), ZONE);
  private static final LocalDate DAY = T1.toLocalDate();

  private static HikariDataSource master;
  private static String dbName;

  @Autowired private FirmRelationProjectionService projectionService;
  @Autowired private TaskEventReceiptStore receiptStore;
  @Autowired private TaskFirmRelationQueryRepository relationRepository;
  @Autowired private TaskGroupEdgeQueryRepository edgeRepository;
  @Autowired private TaskFirmProviderQueryRepository providerRepository;
  @Autowired private TaskEventReceiptQueryRepository receiptRepository;
  @Autowired private FirmReadRepository firmReadRepository;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private PlatformTransactionManager transactionManager;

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
    }
  }

  @BeforeAll
  static void seedTenants(@Autowired JdbcTemplate jt) {
    seedTenant(jt, TENANT_A_ID, TENANT_A_UUID);
    seedTenant(jt, TENANT_B_ID, TENANT_B_UUID);
    seedTenant(jt, TENANT_OUTER_ID, TENANT_OUTER_UUID);
    seedTenant(jt, TENANT_HEAD_ID, TENANT_HEAD_UUID);
    seedTenant(jt, TENANT_DEAD_FIRM_ID, TENANT_DEAD_FIRM_UUID);
    seedTenant(jt, TENANT_DEAD_DIVISION_ID, TENANT_DEAD_DIVISION_UUID);
  }

  private static void seedTenant(final JdbcTemplate jt, final long id, final UUID uuid) {
    jt.update(
        "IF NOT EXISTS (SELECT 1 FROM [dbo].[PROD_FIRMA] WHERE ID = ?) "
            + "INSERT INTO [dbo].[PROD_FIRMA] "
            + "(ID, ENTITY_STATUS, EXTERNALID, VERSION, TENANT_ID, GUELTIG_VON) "
            + "VALUES (?, 'ACTIVE', ?, 1, ?, CAST(GETDATE() AS DATE))",
        id,
        id,
        uuid.toString(),
        id);
  }

  @Test
  @DisplayName(
      "Konzern: Enkelin liefert die oberste Mutter, zwei Muetter liefern beide, Firma ohne Mutter"
          + " sich selbst; findAllForGraph liefert jede Kante einmal als Entity")
  void group_three_levels_two_parents_and_standalone() {
    final UUID top = UUID.randomUUID();
    final UUID mid = UUID.randomUUID();
    final UUID leaf = UUID.randomUUID();
    final UUID twoParents = UUID.randomUUID();
    final UUID parent1 = UUID.randomUUID();
    final UUID parent2 = UUID.randomUUID();
    final UUID standalone = UUID.randomUUID();
    final CorporateGroupEdgePayload topMid = edge(UUID.randomUUID(), top, mid, 1, null, null);
    final CorporateGroupEdgePayload midLeaf = edge(UUID.randomUUID(), mid, leaf, 1, null, null);
    final CorporateGroupEdgePayload p1Child =
        edge(UUID.randomUUID(), parent1, twoParents, 1, null, null);
    final CorporateGroupEdgePayload p2Child =
        edge(UUID.randomUUID(), parent2, twoParents, 1, null, null);

    assertThat(applyA(leaf, found(leaf, 1, null, List.of(), List.of(midLeaf)), T1))
        .isEqualTo(FirmRelationApplyOutcome.UPDATED);
    assertThat(applyA(mid, found(mid, 1, null, List.of(midLeaf), List.of(topMid)), T1))
        .isEqualTo(FirmRelationApplyOutcome.UPDATED);
    assertThat(applyA(top, found(top, 1, null, List.of(topMid), List.of()), T1))
        .isEqualTo(FirmRelationApplyOutcome.UPDATED);
    final FirmRelationFetchResult twoParentsState =
        found(twoParents, 1, null, List.of(), List.of(p1Child, p2Child));
    assertThat(applyA(twoParents, twoParentsState, T1)).isEqualTo(FirmRelationApplyOutcome.UPDATED);
    assertThat(applyA(standalone, found(standalone, 1, null, List.of(), List.of()), T1))
        .isEqualTo(FirmRelationApplyOutcome.UPDATED);

    final FirmRelationReadService read = readService();
    assertThat(read.topParents(leaf, DAY)).containsExactly(top);
    assertThat(read.topParents(mid, DAY)).containsExactly(top);
    assertThat(read.topParents(top, DAY)).containsExactly(top);
    assertThat(read.topParents(twoParents, DAY)).containsExactlyInAnyOrder(parent1, parent2);
    assertThat(read.topParents(standalone, DAY)).containsExactly(standalone);
    assertThat(read.shareTopParent(leaf, mid, DAY)).isTrue();
    assertThat(read.shareTopParent(leaf, twoParents, DAY)).isFalse();

    final Set<UUID> mine =
        Set.of(topMid.edgeId(), midLeaf.edgeId(), p1Child.edgeId(), p2Child.edgeId());
    final List<TaskGroupEdge> rows =
        TenantContextHolder.runAsSystem(edgeRepository::findAllForGraph).stream()
            .filter(row -> mine.contains(row.getEdgeRef()))
            .toList();
    assertThat(rows)
        .extracting(TaskGroupEdge::getEdgeRef)
        .as("jede Kante genau eine Zeile")
        .containsExactlyInAnyOrderElementsOf(mine);
    final TaskGroupEdge midLeafRow =
        rows.stream().filter(row -> row.getEdgeRef().equals(midLeaf.edgeId())).findFirst().get();
    assertThat(midLeafRow.getParentRef()).isEqualTo(mid);
    assertThat(midLeafRow.getChildRef()).isEqualTo(leaf);
    assertThat(midLeafRow.getEdgeStatus()).isEqualTo("ACTIVE");
    assertThat(midLeafRow.getEntityState()).isEqualTo(EntityState.ACTIVE);
    assertThat(midLeafRow.getSourceVersion()).isEqualTo(1);
    assertThat(midLeafRow.getValidFrom()).isNull();
    assertThat(midLeafRow.getValidTo()).isNull();
    assertThat(midLeafRow.getFetchedAt()).isEqualTo(T1);
    assertThat(midLeafRow.getTenantId()).isEqualTo(TENANT_A_ID);
  }

  @Test
  @DisplayName("Kante mit GUELTIG_BIS in der Vergangenheit zaehlt ohne neues apply nicht mehr")
  void edge_with_past_valid_to_no_longer_counts() {
    final UUID parent = UUID.randomUUID();
    final UUID child = UUID.randomUUID();
    final LocalDate today = LocalDate.now(ZONE);
    final LocalDate validTo = today.minusDays(1);
    final LocalDate validFrom = validTo.minusMonths(6);
    final CorporateGroupEdgePayload edge =
        edge(UUID.randomUUID(), parent, child, 1, validFrom, validTo);
    assertThat(applyA(child, found(child, 1, null, List.of(), List.of(edge)), T1))
        .isEqualTo(FirmRelationApplyOutcome.UPDATED);

    final FirmRelationReadService read = readService();
    assertThat(read.topParents(child, today)).as("nach dem Ende").containsExactly(child);
    assertThat(read.topParents(child, validTo)).as("Ende eingeschlossen").containsExactly(parent);
    assertThat(read.topParents(child, validFrom))
        .as("Beginn eingeschlossen")
        .containsExactly(parent);
    assertThat(read.topParents(child, validFrom.minusDays(1)))
        .as("vor dem Beginn")
        .containsExactly(child);

    final List<TaskGroupEdge> rows = edgeRows(edge.edgeId());
    assertThat(rows).hasSize(1);
    assertThat(rows.get(0).getEntityState()).as("Zeile bleibt aktiv").isEqualTo(EntityState.ACTIVE);
    assertThat(rows.get(0).getValidFrom()).isEqualTo(validFrom);
    assertThat(rows.get(0).getValidTo()).isEqualTo(validTo);
  }

  @Test
  @DisplayName(
      "zyklusbildende Kante: CYCLE_REJECTED, nichts geschrieben, alter Stand bleibt lesbar")
  void cycle_is_rejected_and_previous_state_stays() {
    final UUID a = UUID.randomUUID();
    final UUID b = UUID.randomUUID();
    final UUID c = UUID.randomUUID();
    final CorporateGroupEdgePayload ab = edge(UUID.randomUUID(), a, b, 1, null, null);
    final CorporateGroupEdgePayload bc = edge(UUID.randomUUID(), b, c, 1, null, null);
    final CorporateGroupEdgePayload ca = edge(UUID.randomUUID(), c, a, 1, null, null);
    applyA(b, found(b, 1, null, List.of(), List.of(ab)), T1);
    applyA(c, found(c, 1, null, List.of(), List.of(bc)), T1);
    assertThat(readService().topParents(c, DAY)).containsExactly(a);

    final FirmRelationApplyOutcome outcome =
        applyA(c, found(c, 2, null, List.of(ca), List.of(bc)), T2);

    assertThat(outcome).isEqualTo(FirmRelationApplyOutcome.CYCLE_REJECTED);
    assertThat(edgeRows(ca.edgeId())).as("zyklusbildende Kante nicht gespeichert").isEmpty();
    final List<TaskGroupEdge> bcRows = edgeRows(bc.edgeId());
    assertThat(bcRows).hasSize(1);
    assertThat(bcRows.get(0).getFetchedAt()).as("Kante b-c unveraendert").isEqualTo(T1);
    final Map<String, Object> head = singleHead(c);
    assertThat(((Number) head.get("QUELL_VERSION")).intValue()).isEqualTo(1);
    assertThat(fetchedAt(head)).isEqualTo(T1);
    final FirmRelationReadService read = readService();
    assertThat(read.topParents(c, DAY)).containsExactly(a);
    assertThat(read.topParents(a, DAY)).containsExactly(a);
  }

  @Test
  @DisplayName(
      "Dienstleisterwechsel: alter Zeitraum endet, neuer beginnt beim Abrufstart;"
          + " providerAt und isCurrentProvider passen")
  void provider_change_closes_old_and_opens_new_period() {
    final UUID firm = UUID.randomUUID();
    final UUID oldProvider = UUID.randomUUID();
    final UUID newProvider = UUID.randomUUID();
    assertThat(applyA(firm, found(firm, 1, oldProvider, List.of(), List.of()), T1))
        .isEqualTo(FirmRelationApplyOutcome.UPDATED);
    assertThat(applyA(firm, found(firm, 2, newProvider, List.of(), List.of()), T2))
        .isEqualTo(FirmRelationApplyOutcome.UPDATED);

    final List<TaskFirmProvider> periods =
        TenantContextHolder.runAsSystem(() -> providerRepository.findPeriodsOfFirm(firm));
    assertThat(periods).hasSize(2);
    final TaskFirmProvider oldPeriod = periodOf(periods, oldProvider);
    final TaskFirmProvider newPeriod = periodOf(periods, newProvider);
    assertThat(oldPeriod.getStartsAt()).isEqualTo(T1);
    assertThat(oldPeriod.getEndsAt()).isEqualTo(T2);
    assertThat(newPeriod.getStartsAt()).isEqualTo(T2);
    assertThat(newPeriod.getEndsAt()).isNull();
    assertThat(singleHead(firm).get("DIENSTLEISTER_REF_TEXT"))
        .isEqualTo(newProvider.toString().toUpperCase());

    final FirmRelationReadService read = readService();
    assertThat(read.providerAt(firm, T1.minusSeconds(1))).isEmpty();
    assertThat(read.providerAt(firm, T1)).contains(oldProvider);
    assertThat(read.providerAt(firm, T2.minusSeconds(1))).contains(oldProvider);
    assertThat(read.providerAt(firm, T2)).as("Ende ausschliesslich").contains(newProvider);
    assertThat(read.isCurrentProvider(newProvider, firm)).isTrue();
    assertThat(read.isCurrentProvider(oldProvider, firm)).isFalse();
  }

  @Test
  @DisplayName(
      "aelterer Stand nach neuerem ist STALE; derselbe Stand erneut legt keine zusaetzlichen"
          + " Zeilen an")
  void older_state_is_stale_and_repeat_adds_no_rows() {
    final UUID firm = UUID.randomUUID();
    final UUID parent = UUID.randomUUID();
    final UUID oldProvider = UUID.randomUUID();
    final UUID provider = UUID.randomUUID();
    final UUID edgeRef = UUID.randomUUID();
    final FirmRelationFetchResult newer =
        found(firm, 2, provider, List.of(), List.of(edge(edgeRef, parent, firm, 2, null, null)));
    final FirmRelationFetchResult older =
        found(
            firm,
            1,
            oldProvider,
            List.of(),
            List.of(edge(edgeRef, parent, firm, 1, null, DAY.minusDays(1))));
    assertThat(applyA(firm, newer, T2)).isEqualTo(FirmRelationApplyOutcome.UPDATED);

    assertThat(applyA(firm, older, T1)).isEqualTo(FirmRelationApplyOutcome.STALE);
    final Map<String, Object> head = singleHead(firm);
    assertThat(((Number) head.get("QUELL_VERSION")).intValue()).isEqualTo(2);
    assertThat(head.get("DIENSTLEISTER_REF_TEXT")).isEqualTo(provider.toString().toUpperCase());
    final List<TaskGroupEdge> edges = edgeRows(edgeRef);
    assertThat(edges).hasSize(1);
    assertThat(edges.get(0).getSourceVersion()).isEqualTo(2);
    assertThat(edges.get(0).getValidTo()).isNull();
    assertThat(readService().providerAt(firm, T3)).contains(provider);

    assertThat(applyA(firm, newer, T2))
        .as("gleicher Stand, gleicher Abrufstart")
        .isEqualTo(FirmRelationApplyOutcome.STALE);
    assertThat(applyA(firm, newer, T3))
        .as("gleicher Stand, spaeterer Abrufstart")
        .isEqualTo(FirmRelationApplyOutcome.UPDATED);
    assertThat(countRows("TASK_VERBUND_FIRMA", "FIRMA_REF", firm)).isEqualTo(1);
    assertThat(countRows("TASK_KONZERN_KANTE", "KANTE_REF", edgeRef)).isEqualTo(1);
    assertThat(countRows("TASK_FIRMA_DIENSTLEISTER", "FIRMA_REF", firm)).isEqualTo(1);
  }

  @Test
  @DisplayName(
      "Kanten-Signal ueber zwei Mandanten: beide Endpunkte unter ihrem Mandanten aktualisiert,"
          + " aeusserer Mandant danach wiederhergestellt")
  void edge_signal_across_tenants_restores_outer_tenant() {
    final UUID parent = UUID.randomUUID();
    final UUID child = UUID.randomUUID();
    final UUID edgeRef = UUID.randomUUID();
    final CorporateGroupEdgePayload v1 = edge(edgeRef, parent, child, 1, null, null);
    final LocalDate newValidTo = DAY.plusYears(1);
    final CorporateGroupEdgePayload v2 = edge(edgeRef, parent, child, 2, null, newValidTo);
    apply(TENANT_A_ID, TENANT_A_UUID, parent, found(parent, 1, null, List.of(v1), List.of()), T1);
    apply(TENANT_B_ID, TENANT_B_UUID, child, found(child, 1, null, List.of(), List.of(v1)), T1);
    assertThat(edgeRows(edgeRef))
        .extracting(TaskGroupEdge::getTenantId)
        .containsExactlyInAnyOrder(TENANT_A_ID, TENANT_B_ID);

    final FirmRelationClient client = mock(FirmRelationClient.class);
    when(client.fetchFirm(TENANT_A_UUID, parent))
        .thenReturn(found(parent, 2, null, List.of(v2), List.of()));
    when(client.fetchFirm(TENANT_B_UUID, child))
        .thenReturn(found(child, 2, null, List.of(), List.of(v2)));
    final FirmRelationSignalProcessor processor =
        new FirmRelationSignalProcessor(
            client,
            projectionService,
            receiptStore,
            firmReadRepository,
            relationRepository,
            edgeRepository,
            transactionManager,
            5,
            500,
            CLOCK);
    final UUID eventId = UUID.randomUUID();
    final FirmRelationSignal signal =
        new FirmRelationSignal(
            FirmRelationSignal.CORPORATE_GROUP_EDGE_CHANGED,
            eventId,
            TENANT_A_UUID,
            edgeRef,
            FirmRelationSignal.EDGE_AGGREGATE,
            1);

    final Optional<TenantInfo> after;
    TenantContextHolder.setTenant(new TenantInfo(TENANT_OUTER_UUID, TENANT_OUTER_ID));
    try {
      processor.process(signal);
      after = TenantContextHolder.getTenant();
    } finally {
      TenantContextHolder.clear();
    }

    assertThat(after).as("aeusserer Mandant nach dem Lauf").isPresent();
    assertThat(after.get().uuid()).isEqualTo(TENANT_OUTER_UUID);
    assertThat(after.get().id()).isEqualTo(TENANT_OUTER_ID);
    verify(client).fetchFirm(TENANT_A_UUID, parent);
    verify(client).fetchFirm(TENANT_B_UUID, child);
    verifyNoMoreInteractions(client);

    final List<TaskGroupEdge> rows = edgeRows(edgeRef);
    assertThat(rows)
        .extracting(TaskGroupEdge::getTenantId)
        .containsExactlyInAnyOrder(TENANT_A_ID, TENANT_B_ID);
    for (final TaskGroupEdge row : rows) {
      assertThat(row.getParentRef()).isEqualTo(parent);
      assertThat(row.getChildRef()).isEqualTo(child);
      assertThat(row.getSourceVersion()).isEqualTo(2);
      assertThat(row.getValidTo()).isEqualTo(newValidTo);
      assertThat(row.getFetchedAt()).isEqualTo(T3);
    }
    assertThat(((Number) singleHead(parent).get("TENANT_ID")).longValue()).isEqualTo(TENANT_A_ID);
    assertThat(((Number) singleHead(parent).get("QUELL_VERSION")).intValue()).isEqualTo(2);
    assertThat(((Number) singleHead(child).get("TENANT_ID")).longValue()).isEqualTo(TENANT_B_ID);
    assertThat(((Number) singleHead(child).get("QUELL_VERSION")).intValue()).isEqualTo(2);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM [dbo].[TASK_EREIGNIS_QUITTUNG] WHERE EREIGNIS_ID = ?"
                    + " AND TENANT_ID = ? AND STATUS = 'PROCESSED' AND FIRMA_REF IS NULL"
                    + " AND ABTEILUNG_REF IS NULL",
                Integer.class,
                eventId.toString(),
                TENANT_A_ID))
        .as("Quittung des Kanten-Signals im Mandanten der Kante")
        .isEqualTo(1);
  }

  @Test
  @DisplayName(
      "findTenantsForResync liefert Mandanten aus Projektion und DEAD-Firmen-Quittungen;"
          + " Purge loescht alte Firmen-Quittungen, Abteilungs-Quittungen bleiben")
  void resync_tenants_and_receipt_purge() {
    final UUID headFirm = UUID.randomUUID();
    assertThat(
            apply(
                TENANT_HEAD_ID,
                TENANT_HEAD_UUID,
                headFirm,
                found(headFirm, 1, null, List.of(), List.of()),
                T1))
        .isEqualTo(FirmRelationApplyOutcome.UPDATED);
    inTenant(
        TENANT_DEAD_FIRM_ID,
        TENANT_DEAD_FIRM_UUID,
        () -> {
          receiptStore.markDeadForFirm(
              TENANT_DEAD_FIRM_UUID, UUID.randomUUID(), UUID.randomUUID(), "IT: Firmen-Signal");
          return null;
        });
    final UUID deadDivisionEvent = UUID.randomUUID();
    inTenant(
        TENANT_DEAD_DIVISION_ID,
        TENANT_DEAD_DIVISION_UUID,
        () -> {
          receiptStore.markDeadForFirm(
              TENANT_DEAD_DIVISION_UUID, deadDivisionEvent, null, "IT: Abteilungs-Signal");
          return null;
        });
    markAsDivisionReceipt(deadDivisionEvent);

    final List<FirmRelationResyncTenantRow> tenants =
        TenantContextHolder.runAsSystem(relationRepository::findTenantsForResync);
    assertThat(tenants)
        .contains(
            new FirmRelationResyncTenantRow(TENANT_HEAD_ID, TENANT_HEAD_UUID),
            new FirmRelationResyncTenantRow(TENANT_DEAD_FIRM_ID, TENANT_DEAD_FIRM_UUID));
    assertThat(tenants)
        .extracting(FirmRelationResyncTenantRow::tenantId)
        .doesNotContain(TENANT_DEAD_DIVISION_ID);
    assertThat(
            tenants.stream()
                .filter(
                    row ->
                        row.tenantId() == TENANT_HEAD_ID || row.tenantId() == TENANT_DEAD_FIRM_ID))
        .as("jeder Mandant einmal")
        .hasSize(2);

    final UUID oldFirm = processedReceipt(UUID.randomUUID());
    final UUID oldEdge = processedReceipt(null);
    final UUID oldDivision = processedReceipt(null);
    markAsDivisionReceipt(oldDivision);
    final UUID recentFirm = processedReceipt(UUID.randomUUID());
    final LocalDateTime longAgo = LocalDateTime.of(2000, 1, 1, 0, 0);
    for (final UUID eventId : List.of(oldFirm, oldEdge, oldDivision)) {
      jdbcTemplate.update(
          "UPDATE [dbo].[TASK_EREIGNIS_QUITTUNG] SET ANGELEGT_AM = ? WHERE EREIGNIS_ID = ?",
          Timestamp.valueOf(longAgo),
          eventId.toString());
    }

    final int deleted =
        TenantContextHolder.runAsSystem(
            () -> receiptRepository.deleteFirmRelationReceiptsOlderThan(longAgo.plusYears(1)));

    assertThat(deleted).isGreaterThanOrEqualTo(2);
    assertThat(receiptExists(oldFirm)).as("alte Firmen-Quittung").isFalse();
    assertThat(receiptExists(oldEdge)).as("alte Kanten-Quittung").isFalse();
    assertThat(receiptExists(oldDivision)).as("alte Abteilungs-Quittung").isTrue();
    assertThat(receiptExists(recentFirm)).as("junge Firmen-Quittung").isTrue();
  }

  @Test
  @DisplayName("apply ausserhalb des Sync-Scopes wird mit IllegalStateException abgelehnt")
  void apply_outside_sync_scope_is_rejected() {
    final UUID firm = UUID.randomUUID();
    final FirmRelationFetchResult result = found(firm, 1, UUID.randomUUID(), List.of(), List.of());

    assertThatThrownBy(
            () ->
                inTenantTx(
                    TENANT_A_ID, TENANT_A_UUID, () -> projectionService.apply(firm, result, T1)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Sync-Scope");
    assertThat(countRows("TASK_VERBUND_FIRMA", "FIRMA_REF", firm)).isZero();
    assertThat(countRows("TASK_FIRMA_DIENSTLEISTER", "FIRMA_REF", firm)).isZero();
  }

  /**
   * Zwei Transaktionen in zwei Threads, jede mit der gegenlaeufigen Kante (X ueber Y, Y ueber X).
   * Thread 1 haelt seine Transaktion nach {@code apply} offen: er besitzt den Graph-Applock und hat
   * seine Kante geschrieben, aber nicht committet. Thread 2 darf waehrenddessen nicht fertig
   * werden, sondern wartet am Lock; nach dem Commit von Thread 1 liest er dessen Kante und weist
   * seine eigene als Zyklus ab.
   *
   * <p>Der enge Wettlauf (beide lesen den Graphen, bevor einer schreibt) laesst sich ohne Haken im
   * Produktivcode nicht erzwingen. Der Test belegt deshalb den Lock-Rahmen: Der Applock ist bei
   * offener Transaktion von Thread 1 vergeben (Probe ohne Wartezeit), Thread 2 haengt, und genau
   * eine Kante bleibt gespeichert.
   */
  @Test
  @DisplayName(
      "gegenlaeufige Kanten in zwei parallelen Transaktionen: Graph-Lock serialisiert, genau eine"
          + " Kante wird gespeichert, die andere ist CYCLE_REJECTED")
  void opposing_edges_in_parallel_one_is_rejected() throws Exception {
    final UUID firmX = UUID.randomUUID();
    final UUID firmY = UUID.randomUUID();
    final CorporateGroupEdgePayload xOverY = edge(UUID.randomUUID(), firmX, firmY, 1, null, null);
    final CorporateGroupEdgePayload yOverX = edge(UUID.randomUUID(), firmY, firmX, 1, null, null);
    final FirmRelationFetchResult stateX = found(firmX, 1, null, List.of(xOverY), List.of());
    final FirmRelationFetchResult stateY = found(firmY, 1, null, List.of(yOverX), List.of());
    final CountDownLatch t1Applied = new CountDownLatch(1);
    final CountDownLatch release = new CountDownLatch(1);
    final CountDownLatch t2Applied = new CountDownLatch(1);
    final ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      final Future<FirmRelationApplyOutcome> first =
          executor.submit(
              () ->
                  applyAndHold(TENANT_A_ID, TENANT_A_UUID, firmX, stateX, T1, t1Applied, release));
      awaitApplied(t1Applied, first);

      final Future<FirmRelationApplyOutcome> second =
          executor.submit(
              () -> {
                final FirmRelationApplyOutcome outcome =
                    apply(TENANT_A_ID, TENANT_A_UUID, firmY, stateY, T1);
                t2Applied.countDown();
                return outcome;
              });
      final boolean t2Finished = t2Applied.await(1500, TimeUnit.MILLISECONDS);
      if (!t2Finished && second.isDone()) {
        // Thread 2 endete mit einer Ausnahme, nicht am Lock: Ursache weiterreichen.
        second.get();
      }
      assertThat(t2Finished).as("Thread 2 wartet auf Thread 1 (Graph-Lock)").isFalse();
      assertThat(probeGraphLock())
          .as("Applock bei offener Transaktion von Thread 1 vergeben")
          .isEqualTo(-1);

      release.countDown();
      final FirmRelationApplyOutcome outcome1 = first.get(30, TimeUnit.SECONDS);
      final FirmRelationApplyOutcome outcome2 = second.get(30, TimeUnit.SECONDS);

      assertThat(List.of(outcome1, outcome2))
          .containsExactlyInAnyOrder(
              FirmRelationApplyOutcome.UPDATED, FirmRelationApplyOutcome.CYCLE_REJECTED);
      assertThat(outcome1)
          .as("Thread 1 hielt den Lock zuerst")
          .isEqualTo(FirmRelationApplyOutcome.UPDATED);
      assertThat(outcome2)
          .as("Thread 2 sah nach dem Warten die Kante von Thread 1")
          .isEqualTo(FirmRelationApplyOutcome.CYCLE_REJECTED);
      final List<TaskGroupEdge> rows = new ArrayList<>(edgeRows(xOverY.edgeId()));
      rows.addAll(edgeRows(yOverX.edgeId()));
      assertThat(rows).as("nur eine der beiden Kanten gespeichert").hasSize(1);
      assertThat(rows.get(0).getEdgeRef()).isEqualTo(xOverY.edgeId());
      assertThat(rows.get(0).getEntityState()).isEqualTo(EntityState.ACTIVE);
      assertThat(countRows("TASK_VERBUND_FIRMA", "FIRMA_REF", firmX)).isEqualTo(1);
      assertThat(countRows("TASK_VERBUND_FIRMA", "FIRMA_REF", firmY))
          .as("abgewiesener Stand schreibt keinen Kopf")
          .isZero();
      assertThat(probeGraphLock()).as("Applock nach beiden Commits frei").isZero();
    } finally {
      release.countDown();
      executor.shutdown();
      if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
        executor.shutdownNow();
      }
    }
  }

  /**
   * Dieselbe Kante in zwei Mandanten mit verschiedener Version und verschiedenem Inhalt: Eine
   * Auffrischung von Mandant A mit lokal gleichem Inhalt, aber hoeherer Version, wuerde die global
   * wirksame Zeile wechseln und einen Zyklus mit einer dritten Kante bilden. Sie muss Lock und
   * Zykluspruefung durchlaufen und abgewiesen werden.
   */
  @Test
  @DisplayName(
      "Auffrischung mit lokal gleichem Inhalt wechselt die global wirksame Kantenzeile (zwei"
          + " Mandanten, andere Version): Zyklus wird abgewiesen")
  void refresh_flipping_effective_row_across_tenants_is_cycle_checked() {
    final UUID firmX = UUID.randomUUID();
    final UUID firmY = UUID.randomUUID();
    final UUID firmZ = UUID.randomUUID();
    final UUID shared = UUID.randomUUID();
    final CorporateGroupEdgePayload sharedXy = edge(shared, firmX, firmY, 1, null, null);
    final CorporateGroupEdgePayload sharedYz = edge(shared, firmY, firmZ, 2, null, null);
    final CorporateGroupEdgePayload sharedXyV3 = edge(shared, firmX, firmY, 3, null, null);
    final CorporateGroupEdgePayload yOverX = edge(UUID.randomUUID(), firmY, firmX, 1, null, null);
    assertThat(applyA(firmX, found(firmX, 1, null, List.of(sharedXy), List.of()), T1))
        .as("Mandant A: Kante X->Y in Version 1")
        .isEqualTo(FirmRelationApplyOutcome.UPDATED);
    assertThat(
            apply(
                TENANT_B_ID,
                TENANT_B_UUID,
                firmY,
                found(firmY, 1, null, List.of(sharedYz), List.of()),
                T1))
        .as("Mandant B: dieselbe Kante Y->Z in Version 2, wirksam")
        .isEqualTo(FirmRelationApplyOutcome.UPDATED);
    assertThat(applyA(firmX, found(firmX, 2, null, List.of(sharedXy), List.of(yOverX)), T2))
        .as("Gegenkante Y->X: mit der wirksamen Kante Y->Z kein Zyklus")
        .isEqualTo(FirmRelationApplyOutcome.UPDATED);
    assertThat(readService().topParents(firmX, DAY)).containsExactly(firmY);

    final FirmRelationApplyOutcome outcome =
        applyA(firmX, found(firmX, 3, null, List.of(sharedXyV3), List.of(yOverX)), T3);

    assertThat(outcome).isEqualTo(FirmRelationApplyOutcome.CYCLE_REJECTED);
    final List<TaskGroupEdge> sharedRows = edgeRows(shared);
    assertThat(sharedRows).hasSize(2);
    assertThat(sharedRows)
        .filteredOn(row -> row.getTenantId() == TENANT_A_ID)
        .singleElement()
        .satisfies(
            row -> assertThat(row.getSourceVersion()).as("Zeile A unveraendert").isEqualTo(1));
    assertThat(((Number) singleHead(firmX).get("QUELL_VERSION")).intValue())
        .as("abgewiesener Stand schreibt keinen Kopf")
        .isEqualTo(2);
    assertThat(readService().topParents(firmX, DAY))
        .as("kein Zyklus im Graphen")
        .containsExactly(firmY);
  }

  /**
   * Dieselbe Kante E (X ueber Y) liegt in Mandant A und B je in Version 1. Mandant B haelt die
   * Transaktion zuerst: Er stellt E auf X ueber Z um und fuegt die Gegenkante F (Y ueber X) hinzu
   * (t2). Mandant A frischt E danach mit Version 2 als X ueber Y auf (t3). Bei gleicher Version
   * gewinnt der spaetere Abruf: die Zeile von A waere wirksam und bildete mit F einen Zyklus. Damit
   * A ihn sieht, muss er am Graph-Lock auf B warten (Probe ohne Wartezeit = -1) und danach neu
   * bewerten.
   */
  @Test
  @DisplayName(
      "Graph-Lock vor der Kantenbewertung, Mandant B haelt zuerst: Mandant A wartet am Lock,"
          + " bewertet danach neu und weist den Zyklus ab")
  void tenant_b_holds_lock_first_tenant_a_reevaluates_and_is_rejected() throws Exception {
    final LockOrderScenario scenario = seedLockOrderScenario();
    final UUID firmX = scenario.firmX();
    final FirmRelationFetchResult stateB = scenario.stateB();
    final FirmRelationFetchResult refreshA = scenario.refreshA();
    final CountDownLatch held = new CountDownLatch(1);
    final CountDownLatch release = new CountDownLatch(1);
    final CountDownLatch waiterDone = new CountDownLatch(1);
    final ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      final Future<FirmRelationApplyOutcome> holder =
          executor.submit(
              () -> applyAndHold(TENANT_B_ID, TENANT_B_UUID, firmX, stateB, T2, held, release));
      awaitApplied(held, holder);

      final Future<FirmRelationApplyOutcome> waiter =
          executor.submit(
              () -> {
                final FirmRelationApplyOutcome outcome =
                    apply(TENANT_A_ID, TENANT_A_UUID, firmX, refreshA, T3);
                waiterDone.countDown();
                return outcome;
              });
      assertStillWaiting(waiterDone, waiter, "Mandant A wartet auf Mandant B am Graph-Lock");
      assertThat(probeGraphLock())
          .as("Applock bei offener Transaktion von Mandant B vergeben")
          .isEqualTo(-1);

      release.countDown();
      final FirmRelationApplyOutcome outcomeB = holder.get(30, TimeUnit.SECONDS);
      final FirmRelationApplyOutcome outcomeA = waiter.get(30, TimeUnit.SECONDS);

      assertThat(outcomeB)
          .as("Mandant B hielt den Lock zuerst")
          .isEqualTo(FirmRelationApplyOutcome.UPDATED);
      assertThat(outcomeA)
          .as("Mandant A sah nach dem Warten die Umstellung und die Gegenkante von Mandant B")
          .isEqualTo(FirmRelationApplyOutcome.CYCLE_REJECTED);
      final List<TaskGroupEdge> rowsOfE = edgeRows(scenario.edgeE());
      assertThat(rowsOfE).as("Kante E in beiden Mandanten").hasSize(2);
      assertEdgeRow(rowsOfE, TENANT_A_ID, 1, firmX, scenario.firmY(), T1);
      assertEdgeRow(rowsOfE, TENANT_B_ID, 2, firmX, scenario.firmZ(), T2);
      assertThat(edgeRows(scenario.edgeF()))
          .as("Gegenkante F nur von Mandant B")
          .extracting(TaskGroupEdge::getTenantId)
          .containsExactly(TENANT_B_ID);
      assertThat(headVersion(firmX, TENANT_A_ID))
          .as("abgewiesener Stand schreibt keinen Kopf")
          .isEqualTo(1);
      assertThat(headVersion(firmX, TENANT_B_ID)).as("Kopf von B aktualisiert").isEqualTo(2);
      assertThat(readService().topParents(scenario.firmZ(), DAY))
          .as("wirksamer Graph: Y ueber X ueber Z")
          .containsExactly(scenario.firmY());
      assertNoCycleThrough(scenario.edgeE(), scenario.edgeF());
      assertThat(probeGraphLock()).as("Applock nach beiden Commits frei").isZero();
    } finally {
      release.countDown();
      shutdown(executor);
    }
  }

  /**
   * Mandant A haelt zuerst: Seine Auffrischung von E laesst Mutter, Tochter und Gueltigkeit gleich,
   * nur Version 2 und der Abruf t3 sind neu. Auch ohne neue Wirkung nimmt sie den Graph-Lock (Probe
   * ohne Wartezeit = -1); das widerlegt das fruehere Verhalten, ohne Aenderung keinen Lock zu
   * nehmen. Mandant B (E als X ueber Z, Gegenkante F, Abruf t2) wartet am Lock. Nach dem Commit von
   * A gewinnt dessen Zeile (gleiche Version, spaeterer Abruf) und bildet mit F einen Zyklus: B wird
   * abgewiesen.
   */
  @Test
  @DisplayName(
      "Graph-Lock auch ohne neue Wirkung, Mandant A haelt zuerst: Mandant B wartet, bewertet neu"
          + " und wird als Zyklus abgewiesen")
  void tenant_a_holds_lock_without_effect_change_tenant_b_is_rejected() throws Exception {
    final LockOrderScenario scenario = seedLockOrderScenario();
    final UUID firmX = scenario.firmX();
    final FirmRelationFetchResult stateB = scenario.stateB();
    final FirmRelationFetchResult refreshA = scenario.refreshA();
    final CountDownLatch held = new CountDownLatch(1);
    final CountDownLatch release = new CountDownLatch(1);
    final CountDownLatch waiterDone = new CountDownLatch(1);
    final ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      final Future<FirmRelationApplyOutcome> holder =
          executor.submit(
              () -> applyAndHold(TENANT_A_ID, TENANT_A_UUID, firmX, refreshA, T3, held, release));
      awaitApplied(held, holder);
      assertThat(probeGraphLock())
          .as("Applock auch ohne Wirkungsaenderung vergeben (frueher: kein Lock ohne Aenderung)")
          .isEqualTo(-1);

      final Future<FirmRelationApplyOutcome> waiter =
          executor.submit(
              () -> {
                final FirmRelationApplyOutcome outcome =
                    apply(TENANT_B_ID, TENANT_B_UUID, firmX, stateB, T2);
                waiterDone.countDown();
                return outcome;
              });
      assertStillWaiting(waiterDone, waiter, "Mandant B wartet auf Mandant A am Graph-Lock");
      assertThat(probeGraphLock())
          .as("Applock bei offener Transaktion von Mandant A vergeben")
          .isEqualTo(-1);

      release.countDown();
      final FirmRelationApplyOutcome outcomeA = holder.get(30, TimeUnit.SECONDS);
      final FirmRelationApplyOutcome outcomeB = waiter.get(30, TimeUnit.SECONDS);

      assertThat(outcomeA)
          .as("Mandant A hielt den Lock zuerst")
          .isEqualTo(FirmRelationApplyOutcome.UPDATED);
      assertThat(outcomeB)
          .as("Mandant B sah nach dem Warten die wirksame Zeile von Mandant A")
          .isEqualTo(FirmRelationApplyOutcome.CYCLE_REJECTED);
      final List<TaskGroupEdge> rowsOfE = edgeRows(scenario.edgeE());
      assertThat(rowsOfE).as("Kante E in beiden Mandanten").hasSize(2);
      assertEdgeRow(rowsOfE, TENANT_A_ID, 2, firmX, scenario.firmY(), T3);
      assertEdgeRow(rowsOfE, TENANT_B_ID, 1, firmX, scenario.firmY(), T1);
      assertThat(edgeRows(scenario.edgeF()))
          .as("abgewiesene Gegenkante F nicht gespeichert")
          .isEmpty();
      assertThat(headVersion(firmX, TENANT_A_ID)).as("Kopf von A aktualisiert").isEqualTo(2);
      assertThat(headVersion(firmX, TENANT_B_ID)).as("Kopf von B unveraendert").isEqualTo(1);
      assertThat(readService().topParents(scenario.firmY(), DAY))
          .as("wirksamer Graph: X ueber Y")
          .containsExactly(firmX);
      assertNoCycleThrough(scenario.edgeE(), scenario.edgeF());
      assertThat(probeGraphLock()).as("Applock nach beiden Commits frei").isZero();
    } finally {
      release.countDown();
      shutdown(executor);
    }
  }

  // ---- Hilfsmethoden--------------------------------------------------------------------------

  /** Lese-Dienst mit fester Uhr auf t3. */
  private FirmRelationReadService readService() {
    return new FirmRelationReadService(edgeRepository, providerRepository, CLOCK);
  }

  private FirmRelationApplyOutcome applyA(
      final UUID firmRef, final FirmRelationFetchResult result, final LocalDateTime startedAt) {
    return apply(TENANT_A_ID, TENANT_A_UUID, firmRef, result, startedAt);
  }

  /** Wendet {@code result} wie der Abgleich an: Sync-Scope, eigene Transaktion, Mandant. */
  private FirmRelationApplyOutcome apply(
      final long tenantId,
      final UUID tenantUuid,
      final UUID firmRef,
      final FirmRelationFetchResult result,
      final LocalDateTime startedAt) {
    return FirmRelationSyncScope.call(
        () ->
            inTenantTx(
                tenantId, tenantUuid, () -> projectionService.apply(firmRef, result, startedAt)));
  }

  /**
   * Wie {@link #apply}, haelt aber die Transaktion nach {@code apply} offen: zaehlt {@code applied}
   * herunter und wartet vor dem Commit auf {@code release}. Sync-Scope und Mandantenkontext werden
   * im aufrufenden Thread selbst gesetzt (beide sind thread-gebunden).
   */
  private FirmRelationApplyOutcome applyAndHold(
      final long tenantId,
      final UUID tenantUuid,
      final UUID firmRef,
      final FirmRelationFetchResult result,
      final LocalDateTime startedAt,
      final CountDownLatch applied,
      final CountDownLatch release) {
    return FirmRelationSyncScope.call(
        () ->
            inTenantTx(
                tenantId,
                tenantUuid,
                () -> {
                  final FirmRelationApplyOutcome outcome =
                      projectionService.apply(firmRef, result, startedAt);
                  applied.countDown();
                  try {
                    if (!release.await(30, TimeUnit.SECONDS)) {
                      throw new IllegalStateException("IT: Freigabe vor dem Commit blieb aus.");
                    }
                  } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("IT: Warten auf die Freigabe unterbrochen.", e);
                  }
                  return outcome;
                }));
  }

  /**
   * Wartet, bis {@code applied} heruntergezaehlt ist. Endet der Thread vorher, wird seine Ausnahme
   * weitergereicht statt bis zum Timeout zu warten.
   */
  private static void awaitApplied(final CountDownLatch applied, final Future<?> thread)
      throws Exception {
    final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (!applied.await(100, TimeUnit.MILLISECONDS)) {
      if (thread.isDone()) {
        thread.get();
      }
      assertThat(System.nanoTime() - deadline).as("Thread 1 hat apply nicht beendet").isNegative();
    }
  }

  /**
   * Gemeinsame Ausgangslage der Zwei-Thread-Faelle zum Graph-Lock: Kante E (X ueber Y) liegt in
   * Mandant A und B je in Version 1 zu t1 (Kopf der Firma X in beiden Mandanten). Der Stand von B
   * (Abruf t2) stellt E in Version 2 auf X ueber Z um und bringt die Gegenkante F (Y ueber X). Der
   * Stand von A (Abruf t3) frischt E in Version 2 auf, Mutter und Tochter bleiben X ueber Y. Nach
   * {@code EFFECTIVE_ROW_ORDER} gewinnt bei gleicher Version der spaetere Abruf, also die Zeile von
   * A; mit Version 1 gewaenne die Zeile von B nach Version, und es gaebe keinen Zyklus.
   */
  private record LockOrderScenario(
      UUID firmX,
      UUID firmY,
      UUID firmZ,
      UUID edgeE,
      UUID edgeF,
      FirmRelationFetchResult stateB,
      FirmRelationFetchResult refreshA) {}

  /** Legt Kante E in Mandant A und B in Version 1 an und liefert die Staende beider Mandanten. */
  private LockOrderScenario seedLockOrderScenario() {
    final UUID firmX = UUID.randomUUID();
    final UUID firmY = UUID.randomUUID();
    final UUID firmZ = UUID.randomUUID();
    final UUID edgeE = UUID.randomUUID();
    final UUID edgeF = UUID.randomUUID();
    final FirmRelationFetchResult initial =
        found(firmX, 1, null, List.of(edge(edgeE, firmX, firmY, 1, null, null)), List.of());
    assertThat(applyA(firmX, initial, T1))
        .as("Mandant A: E als X ueber Y in Version 1")
        .isEqualTo(FirmRelationApplyOutcome.UPDATED);
    assertThat(apply(TENANT_B_ID, TENANT_B_UUID, firmX, initial, T1))
        .as("Mandant B: E als X ueber Y in Version 1")
        .isEqualTo(FirmRelationApplyOutcome.UPDATED);
    assertThat(edgeRows(edgeE))
        .extracting(TaskGroupEdge::getTenantId)
        .containsExactlyInAnyOrder(TENANT_A_ID, TENANT_B_ID);
    final FirmRelationFetchResult stateB =
        found(
            firmX,
            2,
            null,
            List.of(edge(edgeE, firmX, firmZ, 2, null, null)),
            List.of(edge(edgeF, firmY, firmX, 1, null, null)));
    final FirmRelationFetchResult refreshA =
        found(firmX, 2, null, List.of(edge(edgeE, firmX, firmY, 2, null, null)), List.of());
    return new LockOrderScenario(firmX, firmY, firmZ, edgeE, edgeF, stateB, refreshA);
  }

  /**
   * Belegt, dass {@code thread} nach 1,5 Sekunden nicht fertig ist, weil er am Lock wartet. Endete
   * er mit einer Ausnahme, wird sie weitergereicht statt als Wartezustand zu gelten.
   */
  private static void assertStillWaiting(
      final CountDownLatch finished, final Future<?> thread, final String description)
      throws Exception {
    final boolean done = finished.await(1500, TimeUnit.MILLISECONDS);
    if (!done && thread.isDone()) {
      thread.get();
    }
    assertThat(done).as(description).isFalse();
  }

  private static void shutdown(final ExecutorService executor) throws InterruptedException {
    executor.shutdown();
    if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
      executor.shutdownNow();
    }
  }

  /** Prueft die Zeile der Kante im Mandanten: Version, Mutter, Tochter und Abrufstart. */
  private static void assertEdgeRow(
      final List<TaskGroupEdge> rows,
      final long tenantId,
      final int version,
      final UUID parent,
      final UUID child,
      final LocalDateTime fetchedAt) {
    final List<TaskGroupEdge> own =
        rows.stream().filter(row -> row.getTenantId() == tenantId).toList();
    assertThat(own).as("genau eine Zeile in Mandant " + tenantId).hasSize(1);
    final TaskGroupEdge stored = own.get(0);
    assertThat(stored.getSourceVersion()).as("Version in Mandant " + tenantId).isEqualTo(version);
    assertThat(stored.getParentRef()).as("Mutter in Mandant " + tenantId).isEqualTo(parent);
    assertThat(stored.getChildRef()).as("Tochter in Mandant " + tenantId).isEqualTo(child);
    assertThat(stored.getFetchedAt()).as("Abrufstart in Mandant " + tenantId).isEqualTo(fetchedAt);
  }

  /** {@code QUELL_VERSION} des Kopfs der Firma im angegebenen Mandanten. */
  private int headVersion(final UUID firmRef, final long tenantId) {
    return jdbcTemplate.queryForObject(
        "SELECT QUELL_VERSION FROM [dbo].[TASK_VERBUND_FIRMA]"
            + " WHERE FIRMA_REF = ? AND TENANT_ID = ?",
        Integer.class,
        firmRef.toString(),
        tenantId);
  }

  /**
   * Prueft ueber alle gespeicherten Zeilen, dass die wirksamen Kanten durch die angegebenen Kanten
   * keinen Zyklus bilden.
   */
  private void assertNoCycleThrough(final UUID... edgeRefs) {
    final List<CorporateGroupGraph.Edge> rows =
        TenantContextHolder.runAsSystem(edgeRepository::findAllForGraph).stream()
            .map(CorporateGroupGraph.Edge::from)
            .toList();
    assertThat(CorporateGroupGraph.of(rows).findCycleThrough(Set.of(edgeRefs)))
        .as("kein Zyklus im wirksamen Graph")
        .isEmpty();
  }

  /**
   * Nimmt den Graph-Applock ohne Wartezeit in einer eigenen kurzen Transaktion: 0 = frei (und fuer
   * die Dauer der Probe genommen), -1 = von einer anderen Transaktion gehalten. Dasselbe SQL wie
   * der Produktivcode.
   */
  private Integer probeGraphLock() {
    return new TransactionTemplate(transactionManager)
        .execute(
            status ->
                jdbcTemplate.queryForObject(
                    CorporateGroupGraphLock.APPLOCK_SQL, Integer.class, 0L));
  }

  private <T> T inTenantTx(final long tenantId, final UUID tenantUuid, final Supplier<T> body) {
    return inTenant(
        tenantId,
        tenantUuid,
        () -> new TransactionTemplate(transactionManager).execute(status -> body.get()));
  }

  private static <T> T inTenant(
      final long tenantId, final UUID tenantUuid, final Supplier<T> body) {
    TenantContextHolder.setTenant(new TenantInfo(tenantUuid, tenantId));
    try {
      return body.get();
    } finally {
      TenantContextHolder.clear();
    }
  }

  /** Legt in Mandant A eine PROCESSED-Quittung an und liefert ihre Ereignis-ID. */
  private UUID processedReceipt(final UUID firmRef) {
    final UUID eventId = UUID.randomUUID();
    final Boolean claimed =
        inTenantTx(
            TENANT_A_ID,
            TENANT_A_UUID,
            () -> receiptStore.executeOnceForFirm(TENANT_A_UUID, eventId, firmRef, () -> {}));
    assertThat(claimed).isTrue();
    return eventId;
  }

  /** Macht eine Quittung zur Abteilungs-Quittung ({@code ABTEILUNG_REF} gesetzt). */
  private void markAsDivisionReceipt(final UUID eventId) {
    jdbcTemplate.update(
        "UPDATE [dbo].[TASK_EREIGNIS_QUITTUNG] SET ABTEILUNG_REF = ? WHERE EREIGNIS_ID = ?",
        UUID.randomUUID().toString(),
        eventId.toString());
  }

  private boolean receiptExists(final UUID eventId) {
    return jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM [dbo].[TASK_EREIGNIS_QUITTUNG] WHERE EREIGNIS_ID = ?",
            Integer.class,
            eventId.toString())
        > 0;
  }

  private static FirmRelationFetchResult found(
      final UUID firmRef,
      final int version,
      final UUID providerRef,
      final List<CorporateGroupEdgePayload> asParent,
      final List<CorporateGroupEdgePayload> asChild) {
    return new Found(
        new FirmRelationStatePayload(firmRef, version, "ACTIVE", providerRef, asParent, asChild));
  }

  private static CorporateGroupEdgePayload edge(
      final UUID edgeRef,
      final UUID parentRef,
      final UUID childRef,
      final int version,
      final LocalDate validFrom,
      final LocalDate validTo) {
    return new CorporateGroupEdgePayload(
        edgeRef, version, "ACTIVE", parentRef, childRef, null, validFrom, validTo);
  }

  /** Alle Zeilen einer Kante ueber alle Mandanten, gelesen wie im Kanten-Signal. */
  private List<TaskGroupEdge> edgeRows(final UUID edgeRef) {
    return TenantContextHolder.runAsSystem(() -> edgeRepository.findAllByEdgeRef(edgeRef));
  }

  private static TaskFirmProvider periodOf(
      final List<TaskFirmProvider> periods, final UUID providerRef) {
    final List<TaskFirmProvider> matches =
        periods.stream().filter(period -> providerRef.equals(period.getProviderRef())).toList();
    assertThat(matches).as("genau ein Zeitraum je Dienstleister").hasSize(1);
    return matches.get(0);
  }

  private Map<String, Object> singleHead(final UUID firmRef) {
    final List<Map<String, Object>> rows =
        jdbcTemplate.queryForList(
            "SELECT ID, TENANT_ID, ENTITY_STATUS, QUELL_VERSION, ABGERUFEN_AM,"
                + " UPPER(CAST(DIENSTLEISTER_REF AS nvarchar(36))) AS DIENSTLEISTER_REF_TEXT"
                + " FROM [dbo].[TASK_VERBUND_FIRMA] WHERE FIRMA_REF = ?",
            firmRef.toString());
    assertThat(rows).as("genau ein Kopf je Firma").hasSize(1);
    return rows.get(0);
  }

  private int countRows(final String table, final String column, final UUID ref) {
    return jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM [dbo].[" + table + "] WHERE " + column + " = ?",
        Integer.class,
        ref.toString());
  }

  private static LocalDateTime fetchedAt(final Map<String, Object> head) {
    final Object value = head.get("ABGERUFEN_AM");
    return value instanceof Timestamp ts ? ts.toLocalDateTime() : (LocalDateTime) value;
  }

  // ---- IT-Konfigurations-Context --------------------------------------------------------------

  @SpringBootConfiguration
  @AutoConfigurationPackage(
      basePackages = {
        "de.brasi.nova.taskmanagement.entity",
        "de.brasi.nova.taskmanagement.repository",
        "de.brasi.nova.taskmanagement.refentity",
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
    KsfIntegrationAutoConfiguration.class,
    AopAutoConfiguration.class,
  })
  @Import({
    FirmRelationProjectionService.class,
    CorporateGroupGraphLock.class,
    TaskEventReceiptStore.class
  })
  static class ItConfig {

    @Bean
    AuditorProvider testAuditorProvider() {
      return () -> "firm-relation-projection-it";
    }
  }
}
