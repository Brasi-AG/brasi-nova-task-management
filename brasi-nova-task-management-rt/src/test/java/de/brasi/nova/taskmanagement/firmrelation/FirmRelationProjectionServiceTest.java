package de.brasi.nova.taskmanagement.firmrelation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import de.brasi.nova.taskmanagement.entity.TaskFirmProvider;
import de.brasi.nova.taskmanagement.entity.TaskFirmRelation;
import de.brasi.nova.taskmanagement.entity.TaskGroupEdge;
import de.brasi.nova.taskmanagement.firmrelation.model.FirmRelationPayloads.CorporateGroupEdgePayload;
import de.brasi.nova.taskmanagement.firmrelation.model.FirmRelationPayloads.FirmRelationStatePayload;
import de.brasi.nova.taskmanagement.repository.TaskFirmProviderQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskFirmRelationQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskGroupEdgeQueryRepository;
import io.keel.framework.api.model.EntityState;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.slf4j.LoggerFactory;

/**
 * Prueft {@link FirmRelationProjectionService} (Intake #153, Thema 2) mit Mockito: Zyklus-Abweisung
 * mit WARN, Dienstleisterwechsel, Versions-/Abrufzeitregel und den Schutz durch den Sync-Scope.
 */
class FirmRelationProjectionServiceTest {

  private static final UUID TEN = UUID.fromString("00000153-0000-0000-0000-000000000561");
  private static final long TENANT_ID = 561L;
  private static final long OTHER_TENANT_ID = 562L;
  private static final UUID FIRM_A = UUID.fromString("00000153-0000-0000-aaaa-000000000001");
  private static final UUID FIRM_B = UUID.fromString("00000153-0000-0000-aaaa-000000000002");
  private static final UUID FIRM_C = UUID.fromString("00000153-0000-0000-aaaa-000000000003");
  private static final UUID PROV_1 = UUID.fromString("00000153-0000-0000-bbbb-000000000001");
  private static final UUID PROV_2 = UUID.fromString("00000153-0000-0000-bbbb-000000000002");
  private static final UUID EDGE_AB = UUID.fromString("00000153-0000-0000-eeee-000000000001");
  private static final UUID EDGE_BA = UUID.fromString("00000153-0000-0000-eeee-000000000002");

  private static final LocalDateTime T1 = LocalDateTime.of(2026, 12, 1, 8, 0);
  private static final LocalDateTime T2 = LocalDateTime.of(2026, 12, 2, 8, 0);
  private static final LocalDateTime T3 = LocalDateTime.of(2026, 12, 3, 8, 0);

  private final TaskFirmRelationQueryRepository firms = mock(TaskFirmRelationQueryRepository.class);
  private final TaskGroupEdgeQueryRepository edges = mock(TaskGroupEdgeQueryRepository.class);
  private final TaskFirmProviderQueryRepository providers =
      mock(TaskFirmProviderQueryRepository.class);
  private final CorporateGroupGraphLock graphLock = mock(CorporateGroupGraphLock.class);
  private final FirmRelationProjectionService service =
      new FirmRelationProjectionService(firms, edges, providers, graphLock);

  @AfterEach
  void clearTenant() {
    TenantContextHolder.clear();
  }

  @Test
  @DisplayName("apply ausserhalb des Sync-Scopes wird abgelehnt")
  void apply_outside_scope_rejected() {
    assertThatThrownBy(() -> service.apply(FIRM_A, new FirmRelationFetchResult.NotFound(), T1))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Sync-Scope");
    verifyNoInteractions(firms, edges, providers);
  }

  @Test
  @DisplayName("Zyklus: nichts geschrieben, letzter gueltiger Stand bleibt, WARN mit Firmen-IDs")
  void cycle_rejected_keeps_state_and_logs() {
    when(firms.findByRefForUpdate(FIRM_A)).thenReturn(Optional.of(head(FIRM_A, 3, null, T1)));
    final TaskGroupEdge stored = storedEdge(EDGE_AB, FIRM_A, FIRM_B, 1, T1);
    when(edges.findAllForGraph()).thenReturn(List.of(stored));
    when(edges.findTouchingFirm(FIRM_A)).thenReturn(List.of(stored));
    when(edges.findByEdgeRef(EDGE_AB)).thenReturn(Optional.of(stored));
    final FirmRelationStatePayload state =
        new FirmRelationStatePayload(
            FIRM_A,
            3,
            "ACTIVE",
            null,
            List.of(edgePayload(EDGE_AB, FIRM_A, FIRM_B, 1)),
            List.of(edgePayload(EDGE_BA, FIRM_B, FIRM_A, 1)));

    final Logger logger = (Logger) LoggerFactory.getLogger(FirmRelationProjectionService.class);
    final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    final FirmRelationApplyOutcome outcome;
    try {
      outcome = applyInScope(FIRM_A, new FirmRelationFetchResult.Found(state), T2);
    } finally {
      logger.detachAppender(appender);
    }

    assertThat(outcome).isEqualTo(FirmRelationApplyOutcome.CYCLE_REJECTED);
    verify(firms, never()).save(any());
    verify(edges, never()).save(any());
    verify(providers, never()).save(any());
    assertThat(appender.list)
        .anySatisfy(
            event -> {
              assertThat(event.getLevel()).isEqualTo(Level.WARN);
              assertThat(event.getFormattedMessage())
                  .contains(FIRM_A.toString(), FIRM_B.toString());
            });
  }

  @Test
  @DisplayName("neue Kante: Graph-Lock wird vor dem Lesen des Graphen angefordert")
  void new_edge_takes_lock_before_reading_graph() {
    when(firms.findByRefForUpdate(FIRM_A)).thenReturn(Optional.empty());
    when(edges.findAllForGraph()).thenReturn(List.of());
    when(edges.findTouchingFirm(FIRM_A)).thenReturn(List.of());
    when(edges.findByEdgeRef(EDGE_AB)).thenReturn(Optional.empty());
    final FirmRelationStatePayload state =
        new FirmRelationStatePayload(
            FIRM_A, 1, "ACTIVE", null, List.of(edgePayload(EDGE_AB, FIRM_A, FIRM_B, 1)), List.of());

    final FirmRelationApplyOutcome outcome =
        applyInScope(FIRM_A, new FirmRelationFetchResult.Found(state), T1);

    assertThat(outcome).isEqualTo(FirmRelationApplyOutcome.UPDATED);
    final InOrder order = inOrder(graphLock, edges);
    order.verify(graphLock).acquireExclusive();
    order.verify(edges).findAllByEdgeRef(EDGE_AB);
    order.verify(edges).findAllForGraph();
    order.verify(edges).save(any());
  }

  @Test
  @DisplayName("geaenderte Gueltigkeit einer bekannten Kante: Lock und Graph")
  void changed_validity_takes_lock() {
    when(firms.findByRefForUpdate(FIRM_A)).thenReturn(Optional.of(head(FIRM_A, 3, null, T1)));
    final TaskGroupEdge stored = storedEdge(EDGE_AB, FIRM_A, FIRM_B, 1, T1);
    when(edges.findAllForGraph()).thenReturn(List.of(stored));
    when(edges.findTouchingFirm(FIRM_A)).thenReturn(List.of(stored));
    when(edges.findByEdgeRef(EDGE_AB)).thenReturn(Optional.of(stored));
    final CorporateGroupEdgePayload changed =
        new CorporateGroupEdgePayload(
            EDGE_AB, 2, "ACTIVE", FIRM_A, FIRM_B, null, T1.toLocalDate(), null);
    final FirmRelationStatePayload state =
        new FirmRelationStatePayload(FIRM_A, 3, "ACTIVE", null, List.of(changed), List.of());

    applyInScope(FIRM_A, new FirmRelationFetchResult.Found(state), T2);

    verify(graphLock).acquireExclusive();
    verify(edges).findAllForGraph();
  }

  @Test
  @DisplayName(
      "unveraenderter Inhalt: Auffrischung nimmt den Lock vor dem Neulesen, liest aber keinen"
          + " Graphen")
  void unchanged_content_takes_lock_but_reads_no_graph() {
    when(firms.findByRefForUpdate(FIRM_A)).thenReturn(Optional.of(head(FIRM_A, 3, null, T1)));
    final TaskGroupEdge stored = storedEdge(EDGE_AB, FIRM_A, FIRM_B, 1, T1);
    when(edges.findTouchingFirm(FIRM_A)).thenReturn(List.of(stored));
    when(edges.findByEdgeRef(EDGE_AB)).thenReturn(Optional.of(stored));
    when(edges.findAllByEdgeRef(EDGE_AB)).thenReturn(List.of(stored));
    final FirmRelationStatePayload state =
        new FirmRelationStatePayload(
            FIRM_A, 3, "ACTIVE", null, List.of(edgePayload(EDGE_AB, FIRM_A, FIRM_B, 1)), List.of());

    final FirmRelationApplyOutcome outcome =
        applyInScope(FIRM_A, new FirmRelationFetchResult.Found(state), T2);

    assertThat(outcome).isEqualTo(FirmRelationApplyOutcome.UPDATED);
    final InOrder order = inOrder(graphLock, edges);
    order.verify(graphLock).acquireExclusive();
    order.verify(edges).findAllByEdgeRef(EDGE_AB);
    order.verify(edges).save(stored);
    verify(edges, never()).findAllForGraph();
    assertThat(stored.getFetchedAt()).as("Abrufzeit aufgefrischt").isEqualTo(T2);
  }

  @Test
  @DisplayName(
      "Gleichstand in Version und Abrufzeit mit fremder Zeile: der kleinere Mandant wird wirksam,"
          + " gleich in welcher Reihenfolge gelesen; Zyklus wird abgewiesen")
  void tie_with_foreign_row_lower_tenant_wins_and_cycle_is_rejected() {
    when(firms.findByRefForUpdate(FIRM_A)).thenReturn(Optional.of(head(FIRM_A, 3, null, T1)));
    final TaskGroupEdge own = storedEdge(EDGE_AB, FIRM_A, FIRM_B, 1, T1);
    final TaskGroupEdge other = storedEdge(EDGE_AB, FIRM_A, FIRM_C, 2, T2);
    other.setTenantId(OTHER_TENANT_ID);
    final TaskGroupEdge opposite = storedEdge(EDGE_BA, FIRM_B, FIRM_A, 1, T1);
    when(edges.findByEdgeRef(EDGE_AB)).thenReturn(Optional.of(own));
    // Aenderungspruefung und Graph lesen in verschiedener Reihenfolge.
    when(edges.findAllByEdgeRef(EDGE_AB)).thenReturn(List.of(other, own));
    when(edges.findAllForGraph()).thenReturn(List.of(opposite, own, other));
    when(edges.findTouchingFirm(FIRM_A)).thenReturn(List.of(own));
    // Version 2 vom Abruf T2: Gleichstand mit Mandant 562, Mandant 561 gewinnt -> A->B wirksam.
    final FirmRelationStatePayload state =
        new FirmRelationStatePayload(
            FIRM_A, 3, "ACTIVE", null, List.of(edgePayload(EDGE_AB, FIRM_A, FIRM_B, 2)), List.of());

    final FirmRelationApplyOutcome outcome =
        applyInScope(FIRM_A, new FirmRelationFetchResult.Found(state), T2);

    assertThat(outcome).isEqualTo(FirmRelationApplyOutcome.CYCLE_REJECTED);
    verify(edges).findAllForGraph();
    verify(edges, never()).save(any());
  }

  @Test
  @DisplayName(
      "Gleichstand in Version und Abrufzeit mit fremder Zeile eines kleineren Mandanten: die"
          + " fremde Zeile bleibt wirksam, kein Graph")
  void tie_with_foreign_row_of_lower_tenant_keeps_foreign_row() {
    when(firms.findByRefForUpdate(FIRM_A)).thenReturn(Optional.of(head(FIRM_A, 3, null, T1)));
    final TaskGroupEdge own = storedEdge(EDGE_AB, FIRM_A, FIRM_B, 1, T1);
    final TaskGroupEdge other = storedEdge(EDGE_AB, FIRM_A, FIRM_C, 2, T2);
    other.setTenantId(TENANT_ID - 1);
    when(edges.findByEdgeRef(EDGE_AB)).thenReturn(Optional.of(own));
    when(edges.findAllByEdgeRef(EDGE_AB)).thenReturn(List.of(own, other));
    when(edges.findTouchingFirm(FIRM_A)).thenReturn(List.of(own));
    final FirmRelationStatePayload state =
        new FirmRelationStatePayload(
            FIRM_A, 3, "ACTIVE", null, List.of(edgePayload(EDGE_AB, FIRM_A, FIRM_B, 2)), List.of());

    final FirmRelationApplyOutcome outcome =
        applyInScope(FIRM_A, new FirmRelationFetchResult.Found(state), T2);

    assertThat(outcome).isEqualTo(FirmRelationApplyOutcome.UPDATED);
    verify(graphLock).acquireExclusive();
    verify(edges, never()).findAllForGraph();
    verify(edges).save(own);
  }

  @Test
  @DisplayName(
      "Auffrischung mit lokal gleichem Inhalt wechselt die global wirksame Zeile (hoehere"
          + " Version): Lock, Graph und Zyklus-Abweisung")
  void refresh_that_flips_effective_row_takes_lock_and_rejects_cycle() {
    when(firms.findByRefForUpdate(FIRM_A)).thenReturn(Optional.of(head(FIRM_A, 3, null, T1)));
    // Mandant 561: Kante A->B in Version 1; Mandant 562: dieselbe Kante A->C in Version 2
    // (wirksam).
    final TaskGroupEdge own = storedEdge(EDGE_AB, FIRM_A, FIRM_B, 1, T1);
    final TaskGroupEdge other = storedEdge(EDGE_AB, FIRM_A, FIRM_C, 2, T1);
    other.setTenantId(OTHER_TENANT_ID);
    // Gegenkante B->A (Mandant 561): mit der wirksamen Kante A->C kein Zyklus, mit A->B einer.
    final TaskGroupEdge opposite = storedEdge(EDGE_BA, FIRM_B, FIRM_A, 1, T1);
    when(edges.findByEdgeRef(EDGE_AB)).thenReturn(Optional.of(own));
    when(edges.findAllByEdgeRef(EDGE_AB)).thenReturn(List.of(own, other));
    when(edges.findAllForGraph()).thenReturn(List.of(own, other, opposite));
    when(edges.findTouchingFirm(FIRM_A)).thenReturn(List.of(own));
    // Version 3 mit lokal unveraendertem Inhalt A->B: die Zeile von Mandant 561 wuerde wirksam.
    final FirmRelationStatePayload state =
        new FirmRelationStatePayload(
            FIRM_A, 3, "ACTIVE", null, List.of(edgePayload(EDGE_AB, FIRM_A, FIRM_B, 3)), List.of());

    final FirmRelationApplyOutcome outcome =
        applyInScope(FIRM_A, new FirmRelationFetchResult.Found(state), T2);

    assertThat(outcome).isEqualTo(FirmRelationApplyOutcome.CYCLE_REJECTED);
    verify(graphLock).acquireExclusive();
    verify(edges).findAllForGraph();
    verify(edges, never()).save(any());
    assertThat(own.getSourceVersion()).as("Zeile unveraendert").isEqualTo(1);
  }

  @Test
  @DisplayName(
      "Auffrischung, die nicht die wirksame Zeile wird (andere Mandantenzeile hat hoehere"
          + " Version): Lock, aber kein Graph")
  void refresh_behind_newer_foreign_row_takes_lock_without_graph() {
    when(firms.findByRefForUpdate(FIRM_A)).thenReturn(Optional.of(head(FIRM_A, 3, null, T1)));
    final TaskGroupEdge own = storedEdge(EDGE_AB, FIRM_A, FIRM_B, 1, T1);
    final TaskGroupEdge other = storedEdge(EDGE_AB, FIRM_A, FIRM_C, 5, T1);
    other.setTenantId(OTHER_TENANT_ID);
    when(edges.findByEdgeRef(EDGE_AB)).thenReturn(Optional.of(own));
    when(edges.findAllByEdgeRef(EDGE_AB)).thenReturn(List.of(own, other));
    when(edges.findTouchingFirm(FIRM_A)).thenReturn(List.of(own));
    final FirmRelationStatePayload state =
        new FirmRelationStatePayload(
            FIRM_A, 3, "ACTIVE", null, List.of(edgePayload(EDGE_AB, FIRM_A, FIRM_B, 2)), List.of());

    final FirmRelationApplyOutcome outcome =
        applyInScope(FIRM_A, new FirmRelationFetchResult.Found(state), T2);

    assertThat(outcome).isEqualTo(FirmRelationApplyOutcome.UPDATED);
    verify(graphLock).acquireExclusive();
    verify(edges, never()).findAllForGraph();
    verify(edges).save(own);
  }

  @Test
  @DisplayName("Lock nicht erworben: Fehler, nichts geschrieben")
  void lock_failure_aborts_without_writing() {
    when(firms.findByRefForUpdate(FIRM_A)).thenReturn(Optional.empty());
    when(edges.findTouchingFirm(FIRM_A)).thenReturn(List.of());
    when(edges.findByEdgeRef(EDGE_AB)).thenReturn(Optional.empty());
    doThrow(new IllegalStateException("Applock nicht erworben")).when(graphLock).acquireExclusive();
    final FirmRelationStatePayload state =
        new FirmRelationStatePayload(
            FIRM_A, 1, "ACTIVE", null, List.of(edgePayload(EDGE_AB, FIRM_A, FIRM_B, 1)), List.of());

    assertThatThrownBy(() -> applyInScope(FIRM_A, new FirmRelationFetchResult.Found(state), T1))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Applock");

    verify(edges, never()).findAllByEdgeRef(any());
    verify(edges, never()).findAllForGraph();
    verify(edges, never()).save(any());
    verify(firms, never()).save(any());
  }

  @Test
  @DisplayName("Dienstleisterwechsel: Ende beim alten, Beginn beim neuen Zeitraum = Abrufstart")
  void provider_change_closes_old_and_opens_new() {
    final TaskFirmRelation head = head(FIRM_A, 3, PROV_1, T1);
    when(firms.findByRefForUpdate(FIRM_A)).thenReturn(Optional.of(head));
    final TaskFirmProvider open = new TaskFirmProvider();
    open.setFirmRef(FIRM_A);
    open.setProviderRef(PROV_1);
    open.setStartsAt(T1);
    when(providers.findOpen(FIRM_A)).thenReturn(Optional.of(open));
    when(edges.findAllForGraph()).thenReturn(List.of());
    when(edges.findTouchingFirm(FIRM_A)).thenReturn(List.of());
    final FirmRelationStatePayload state =
        new FirmRelationStatePayload(FIRM_A, 4, "ACTIVE", PROV_2, List.of(), List.of());

    final FirmRelationApplyOutcome outcome =
        applyInScope(FIRM_A, new FirmRelationFetchResult.Found(state), T2);

    assertThat(outcome).isEqualTo(FirmRelationApplyOutcome.UPDATED);
    final ArgumentCaptor<TaskFirmProvider> saved = ArgumentCaptor.forClass(TaskFirmProvider.class);
    verify(providers, times(2)).save(saved.capture());
    assertThat(saved.getAllValues().get(0)).isSameAs(open);
    assertThat(open.getEndsAt()).isEqualTo(T2);
    final TaskFirmProvider opened = saved.getAllValues().get(1);
    assertThat(opened.getProviderRef()).isEqualTo(PROV_2);
    assertThat(opened.getStartsAt()).isEqualTo(T2);
    assertThat(opened.getEndsAt()).isNull();
    assertThat(opened.getTenantId()).isEqualTo(TENANT_ID);
    assertThat(head.getProviderRef()).isEqualTo(PROV_2);
    assertThat(head.getSourceVersion()).isEqualTo(4);
    assertThat(head.getFetchedAt()).isEqualTo(T2);
  }

  @Test
  @DisplayName("aelterer Stand nach neuerem bleibt ohne Wirkung, auch mit spaeterem Abrufstart")
  void older_state_after_newer_has_no_effect() {
    final TaskFirmRelation head = head(FIRM_A, 5, PROV_1, T2);
    when(firms.findByRefForUpdate(FIRM_A)).thenReturn(Optional.of(head));
    final TaskGroupEdge stored = storedEdge(EDGE_AB, FIRM_A, FIRM_B, 4, T2);
    when(edges.findAllForGraph()).thenReturn(List.of(stored));
    when(edges.findTouchingFirm(FIRM_A)).thenReturn(List.of(stored));
    when(edges.findByEdgeRef(EDGE_AB)).thenReturn(Optional.of(stored));
    final FirmRelationStatePayload older =
        new FirmRelationStatePayload(
            FIRM_A,
            4,
            "ACTIVE",
            PROV_2,
            List.of(edgePayload(EDGE_AB, FIRM_A, FIRM_B, 3)),
            List.of());

    final FirmRelationApplyOutcome outcome =
        applyInScope(FIRM_A, new FirmRelationFetchResult.Found(older), T3);

    assertThat(outcome).isEqualTo(FirmRelationApplyOutcome.STALE);
    verify(firms, never()).save(any());
    verify(edges, never()).save(any());
    verify(providers, never()).save(any());
    assertThat(head.getProviderRef()).isEqualTo(PROV_1);
    assertThat(stored.getSourceVersion()).isEqualTo(4);
  }

  @Test
  @DisplayName("404: Kopf deaktiviert, Zeitraum geschlossen, Kanten der Firma deaktiviert")
  void not_found_deactivates_head_provider_and_edges() {
    final TaskFirmRelation head = head(FIRM_A, 3, PROV_1, T1);
    when(firms.findByRefForUpdate(FIRM_A)).thenReturn(Optional.of(head));
    final TaskFirmProvider open = new TaskFirmProvider();
    open.setProviderRef(PROV_1);
    open.setStartsAt(T1);
    when(providers.findOpen(FIRM_A)).thenReturn(Optional.of(open));
    final TaskGroupEdge stored = storedEdge(EDGE_AB, FIRM_A, FIRM_B, 1, T1);
    when(edges.findTouchingFirm(FIRM_A)).thenReturn(List.of(stored));

    final FirmRelationApplyOutcome outcome =
        applyInScope(FIRM_A, new FirmRelationFetchResult.NotFound(), T2);

    assertThat(outcome).isEqualTo(FirmRelationApplyOutcome.DEACTIVATED);
    assertThat(head.getEntityState()).isEqualTo(EntityState.DEACTIVE);
    assertThat(head.getFirmStatus()).as("FIRMA_STATUS nach 404 leer").isNull();
    assertThat(head.getProviderRef()).isNull();
    assertThat(head.getFetchedAt()).isEqualTo(T2);
    assertThat(open.getEndsAt()).isEqualTo(T2);
    assertThat(stored.getEntityState()).isEqualTo(EntityState.DEACTIVE);
    final InOrder order = inOrder(graphLock, edges);
    order.verify(graphLock).acquireExclusive();
    order.verify(edges).save(stored);
    verify(firms).save(head);
  }

  private FirmRelationApplyOutcome applyInScope(
      final UUID firmRef,
      final FirmRelationFetchResult result,
      final LocalDateTime fetchStartedAt) {
    return TenantContextHolder.runWithTenant(
        new TenantInfo(TEN, TENANT_ID),
        () -> FirmRelationSyncScope.call(() -> service.apply(firmRef, result, fetchStartedAt)));
  }

  private static TaskFirmRelation head(
      final UUID firmRef, final int version, final UUID provider, final LocalDateTime fetchedAt) {
    final TaskFirmRelation head = new TaskFirmRelation();
    head.setTenantId(TENANT_ID);
    head.setEntityState(EntityState.ACTIVE);
    head.setFirmRef(firmRef);
    head.setSourceVersion(version);
    head.setFirmStatus("ACTIVE");
    head.setProviderRef(provider);
    head.setFetchedAt(fetchedAt);
    return head;
  }

  private static TaskGroupEdge storedEdge(
      final UUID edgeRef,
      final UUID parent,
      final UUID child,
      final int version,
      final LocalDateTime fetchedAt) {
    final TaskGroupEdge edge = new TaskGroupEdge();
    edge.setTenantId(TENANT_ID);
    edge.setEntityState(EntityState.ACTIVE);
    edge.setEdgeRef(edgeRef);
    edge.setParentRef(parent);
    edge.setChildRef(child);
    edge.setEdgeStatus("ACTIVE");
    edge.setSourceVersion(version);
    edge.setFetchedAt(fetchedAt);
    return edge;
  }

  private static CorporateGroupEdgePayload edgePayload(
      final UUID edgeRef, final UUID parent, final UUID child, final int version) {
    return new CorporateGroupEdgePayload(
        edgeRef, version, "ACTIVE", parent, child, null, null, null);
  }
}
