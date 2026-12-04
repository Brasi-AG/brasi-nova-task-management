package de.brasi.nova.taskmanagement.firmrelation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isA;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import de.brasi.nova.taskmanagement.division.TaskEventReceiptStore;
import de.brasi.nova.taskmanagement.entity.TaskGroupEdge;
import de.brasi.nova.taskmanagement.firmrelation.model.FirmRelationPayloads.FirmRelationStatePayload;
import de.brasi.nova.taskmanagement.firmrelation.model.FirmRelationPayloads.FirmRelationsPagePayload;
import de.brasi.nova.taskmanagement.firmrelation.model.FirmRelationPayloads.TenantFirmRelationsPayload;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import de.brasi.nova.taskmanagement.repository.FirmTenantRow;
import de.brasi.nova.taskmanagement.repository.TaskFirmRelationQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskGroupEdgeQueryRepository;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

/**
 * Prueft {@link FirmRelationSignalProcessor} (Intake #153, Thema 2) mit Mockito und einer echten
 * {@code TransactionTemplate} ueber einen aufzeichnenden Fake-Transaktionsmanager: Duplikat,
 * unbekannter Mandant, Retry unter dem Limit, DEAD am Limit und das Kanten-Signal mit bekannter und
 * unbekannter Kante (Entscheid 1).
 */
class FirmRelationSignalProcessorTest {

  private static final UUID EVT = UUID.fromString("00000153-0000-0000-ffff-000000000001");
  private static final UUID TEN = UUID.fromString("00000153-0000-0000-0000-000000000561");
  private static final long TENANT_ID = 561L;
  private static final UUID TEN_2 = UUID.fromString("00000153-0000-0000-0000-000000000562");
  private static final long TENANT_ID_2 = 562L;
  private static final UUID FIRM_A = UUID.fromString("00000153-0000-0000-aaaa-000000000001");
  private static final UUID FIRM_B = UUID.fromString("00000153-0000-0000-aaaa-000000000002");
  private static final UUID EDGE = UUID.fromString("00000153-0000-0000-eeee-000000000001");

  private final FirmRelationClient client = mock(FirmRelationClient.class);
  private final FirmRelationProjectionService projection =
      mock(FirmRelationProjectionService.class);
  private final TaskEventReceiptStore store = mock(TaskEventReceiptStore.class);
  private final FirmReadRepository firmRepository = mock(FirmReadRepository.class);
  private final TaskFirmRelationQueryRepository relations =
      mock(TaskFirmRelationQueryRepository.class);
  private final TaskGroupEdgeQueryRepository edges = mock(TaskGroupEdgeQueryRepository.class);
  private final RecordingTransactionManager transactionManager = new RecordingTransactionManager();
  private final Clock clock =
      Clock.fixed(Instant.parse("2026-12-04T09:00:00Z"), ZoneId.of("Europe/Berlin"));

  private FirmRelationSignalProcessor processor;

  @BeforeEach
  void setUp() {
    when(firmRepository.findTenantIdByUuid(TEN)).thenReturn(Optional.of(TENANT_ID));
    when(store.executeOnceForFirm(eq(TEN), eq(EVT), any(), any()))
        .thenAnswer(
            invocation -> {
              invocation.<Runnable>getArgument(3).run();
              return true;
            });
    when(projection.apply(any(), any(), any())).thenReturn(FirmRelationApplyOutcome.UPDATED);
    when(client.fetchFirm(any(), any())).thenReturn(new FirmRelationFetchResult.NotFound());
    processor =
        new FirmRelationSignalProcessor(
            client,
            projection,
            store,
            firmRepository,
            relations,
            edges,
            transactionManager,
            5,
            500,
            clock);
  }

  @AfterEach
  void clearTenant() {
    TenantContextHolder.clear();
  }

  @Test
  @DisplayName("FirmProviderChanged: Abruf der Firma, Quittung mit FIRMA_REF und Projektion")
  void provider_signal_fetches_and_applies() {
    processor.process(providerSignal(1));

    verify(client).fetchFirm(TEN, FIRM_A);
    verify(store).executeOnceForFirm(eq(TEN), eq(EVT), eq(FIRM_A), any());
    verify(projection).apply(eq(FIRM_A), isA(FirmRelationFetchResult.NotFound.class), any());
    assertThat(transactionManager.commits).hasValue(1);
  }

  @Test
  @DisplayName("Duplikat: Quittung vorhanden, kein Abruf und keine Projektion")
  void duplicate_has_no_effect() {
    when(store.isProcessed(TEN, EVT)).thenReturn(true);

    processor.process(providerSignal(1));

    verifyNoInteractions(client, projection);
    verify(store, never()).executeOnceForFirm(any(), any(), any(), any());
  }

  @Test
  @DisplayName("unbekannter Mandant: verworfen ohne Abruf und ohne Quittung")
  void unknown_tenant_discarded() {
    when(firmRepository.findTenantIdByUuid(TEN)).thenReturn(Optional.empty());

    processor.process(providerSignal(1));

    verifyNoInteractions(client, projection, store);
  }

  @Test
  @DisplayName("Fehler unter dem Limit: erneut geworfen, keine DEAD-Quittung")
  void failure_below_limit_rethrown() {
    when(client.fetchFirm(TEN, FIRM_A)).thenThrow(new FirmRelationFetchException("HTTP 503"));

    assertThatThrownBy(() -> processor.process(providerSignal(4)))
        .isInstanceOf(FirmRelationFetchException.class);

    verify(store, never()).markDeadForFirm(any(), any(), any(), any());
  }

  @Test
  @DisplayName("Fehler am Limit: Quittung DEAD mit FIRMA_REF, kein Wurf")
  void failure_at_limit_marks_dead() {
    when(client.fetchFirm(TEN, FIRM_A)).thenThrow(new FirmRelationFetchException("HTTP 503"));

    processor.process(providerSignal(5));

    verify(store).markDeadForFirm(eq(TEN), eq(EVT), eq(FIRM_A), contains("HTTP 503"));
  }

  @Test
  @DisplayName("Kanten-Signal, Kante bekannt: beide Endpunkte in ihrem Mandanten einzeln abrufen")
  void edge_signal_known_edge_fetches_both_firms() {
    final TaskGroupEdge row = new TaskGroupEdge();
    row.setEdgeRef(EDGE);
    row.setParentRef(FIRM_A);
    row.setChildRef(FIRM_B);
    when(edges.findAllByEdgeRef(EDGE)).thenReturn(List.of(row));
    when(relations.findTenantsOfFirms(any()))
        .thenReturn(
            List.of(
                new FirmTenantRow(TENANT_ID, TEN, FIRM_A),
                new FirmTenantRow(TENANT_ID_2, TEN_2, FIRM_B)));

    processor.process(edgeSignal(1));

    verify(client).fetchFirm(TEN, FIRM_A);
    verify(client).fetchFirm(TEN_2, FIRM_B);
    verify(client, never()).fetchTenantPage(any(), anyInt(), anyInt());
    verify(projection).apply(eq(FIRM_A), any(), any());
    verify(projection).apply(eq(FIRM_B), any(), any());
    verify(store).executeOnceForFirm(eq(TEN), eq(EVT), isNull(), any());
  }

  @Test
  @DisplayName("Kanten-Signal, Kante unbekannt: Gesamtabruf des Kanten-Mandanten")
  void edge_signal_unknown_edge_resyncs_tenant() {
    when(edges.findAllByEdgeRef(EDGE)).thenReturn(List.of());
    final FirmRelationStatePayload state =
        new FirmRelationStatePayload(FIRM_A, 1, "ACTIVE", null, List.of(), List.of());
    when(client.fetchTenantPage(TEN, 0, 500))
        .thenReturn(
            new TenantFirmRelationsPayload(
                TEN, List.of(state), new FirmRelationsPagePayload(0, 500, 1, 1), null));
    when(relations.findActiveHeads()).thenReturn(List.of());

    processor.process(edgeSignal(1));

    verify(client).fetchTenantPage(TEN, 0, 500);
    verify(client, never()).fetchFirm(any(), any());
    verify(projection).apply(eq(FIRM_A), isA(FirmRelationFetchResult.Found.class), any());
    verify(store).executeOnceForFirm(eq(TEN), eq(EVT), isNull(), any());
  }

  @Test
  @DisplayName("Gesamtabruf: leere Seite vor dem Ende scheitert, nichts gilt als abgeglichen")
  void resync_empty_page_before_end_fails() {
    when(edges.findAllByEdgeRef(EDGE)).thenReturn(List.of());
    when(client.fetchTenantPage(TEN, 0, 500))
        .thenReturn(
            new TenantFirmRelationsPayload(
                TEN, List.of(), new FirmRelationsPagePayload(0, 500, 600, 2), null));

    assertThatThrownBy(() -> processor.resyncTenant(TENANT_ID, TEN))
        .isInstanceOf(FirmRelationFetchException.class)
        .hasMessageContaining("leer");

    verify(relations, never()).findActiveHeads();
    verify(projection, never()).apply(any(), any(), any());
  }

  @Test
  @DisplayName("Gesamtabruf: Seitenzahl oder Firmenzahl aendert sich zwischen Seiten, Fehler")
  void resync_changing_totals_fails() {
    final FirmRelationStatePayload state =
        new FirmRelationStatePayload(FIRM_A, 1, "ACTIVE", null, List.of(), List.of());
    when(client.fetchTenantPage(TEN, 0, 500))
        .thenReturn(
            new TenantFirmRelationsPayload(
                TEN, List.of(state), new FirmRelationsPagePayload(0, 500, 600, 2), null));
    when(client.fetchTenantPage(TEN, 1, 500))
        .thenReturn(
            new TenantFirmRelationsPayload(
                TEN, List.of(state), new FirmRelationsPagePayload(1, 500, 600, 3), null));

    assertThatThrownBy(() -> processor.resyncTenant(TENANT_ID, TEN))
        .isInstanceOf(FirmRelationFetchException.class)
        .hasMessageContaining("Seite 1");

    verify(relations, never()).findActiveHeads();
  }

  @Test
  @DisplayName(
      "Gesamtabruf: totalPages 0 bei positivem totalFirms scheitert, keine Firma wird einzeln"
          + " abgerufen oder deaktiviert")
  void resync_zero_pages_with_firms_fails_without_purge() {
    when(client.fetchTenantPage(TEN, 0, 500))
        .thenReturn(
            new TenantFirmRelationsPayload(
                TEN, List.of(), new FirmRelationsPagePayload(0, 500, 3, 0), null));

    assertThatThrownBy(() -> processor.resyncTenant(TENANT_ID, TEN))
        .isInstanceOf(FirmRelationFetchException.class)
        .hasMessageContaining("unvollstaendig")
        .hasMessageContaining("0 verschiedene Firmen gelesen, 3 angekuendigt");

    verify(relations, never()).findActiveHeads();
    verify(client, never()).fetchFirm(any(), any());
  }

  @Test
  @DisplayName(
      "Gesamtabruf: leere letzte Seite trotz positivem totalFirms, gelesene Firmen weniger als"
          + " angekuendigt, Fehler ohne Abschluss")
  void resync_empty_last_page_with_missing_firms_fails_without_purge() {
    final FirmRelationStatePayload state =
        new FirmRelationStatePayload(FIRM_A, 1, "ACTIVE", null, List.of(), List.of());
    when(client.fetchTenantPage(TEN, 0, 500))
        .thenReturn(
            new TenantFirmRelationsPayload(
                TEN, List.of(state), new FirmRelationsPagePayload(0, 500, 2, 2), null));
    when(client.fetchTenantPage(TEN, 1, 500))
        .thenReturn(
            new TenantFirmRelationsPayload(
                TEN, List.of(), new FirmRelationsPagePayload(1, 500, 2, 2), null));

    assertThatThrownBy(() -> processor.resyncTenant(TENANT_ID, TEN))
        .isInstanceOf(FirmRelationFetchException.class)
        .hasMessageContaining("1 verschiedene Firmen gelesen, 2 angekuendigt");

    verify(relations, never()).findActiveHeads();
    verify(client, never()).fetchFirm(any(), any());
  }

  @Test
  @DisplayName("Gesamtabruf: leerer Mandant (null Firmen, null Seiten) ist ein gueltiger Abschluss")
  void resync_empty_tenant_is_valid() {
    when(client.fetchTenantPage(TEN, 0, 500))
        .thenReturn(
            new TenantFirmRelationsPayload(
                TEN, List.of(), new FirmRelationsPagePayload(0, 500, 0, 0), null));
    when(relations.findActiveHeads()).thenReturn(List.of());

    assertThat(processor.resyncTenant(TENANT_ID, TEN)).isZero();

    verify(relations).findActiveHeads();
  }

  private static FirmRelationSignal providerSignal(final int attempt) {
    return new FirmRelationSignal(
        FirmRelationSignal.FIRM_PROVIDER_CHANGED,
        EVT,
        TEN,
        FIRM_A,
        FirmRelationSignal.FIRM_AGGREGATE,
        attempt);
  }

  private static FirmRelationSignal edgeSignal(final int attempt) {
    return new FirmRelationSignal(
        FirmRelationSignal.CORPORATE_GROUP_EDGE_CHANGED,
        EVT,
        TEN,
        EDGE,
        FirmRelationSignal.EDGE_AGGREGATE,
        attempt);
  }

  private static final class RecordingTransactionManager
      extends AbstractPlatformTransactionManager {

    private static final long serialVersionUID = 1L;

    private final AtomicInteger commits = new AtomicInteger();

    @Override
    protected Object doGetTransaction() {
      return new Object();
    }

    @Override
    protected void doBegin(final Object transaction, final TransactionDefinition definition) {
      // keine Ressource
    }

    @Override
    protected void doCommit(final DefaultTransactionStatus status) {
      commits.incrementAndGet();
    }

    @Override
    protected void doRollback(final DefaultTransactionStatus status) {
      // nichts aufzuzeichnen
    }
  }
}
