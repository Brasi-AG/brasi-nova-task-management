package de.brasi.nova.taskmanagement.firmrelation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import de.brasi.nova.taskmanagement.repository.FirmRelationResyncTenantRow;
import de.brasi.nova.taskmanagement.repository.TaskEventReceiptQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskFirmRelationQueryRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

/**
 * Prueft {@link FirmRelationResyncJob} (Intake #153, Thema 2) mit Mockito: Gesamtabruf je Mandant,
 * der bei einem Fehler eines Mandanten mit dem naechsten weiterlaeuft, und die Aufbewahrung der
 * Quittungen des Firmenbeziehungs-Abgleichs mit dem Stichtag aus Uhr und {@code receipt-retention}.
 */
class FirmRelationResyncJobTest {

  private static final ZoneId PERSISTENCE_ZONE = ZoneId.of("Europe/Berlin");
  private static final UUID TEN_A = UUID.fromString("00000153-0000-0153-0000-000000000531");
  private static final UUID TEN_B = UUID.fromString("00000153-0000-0153-0000-000000000532");

  private final TaskFirmRelationQueryRepository relationRepository =
      mock(TaskFirmRelationQueryRepository.class);
  private final TaskEventReceiptQueryRepository receiptRepository =
      mock(TaskEventReceiptQueryRepository.class);
  private final FirmRelationSignalProcessor processor = mock(FirmRelationSignalProcessor.class);

  @Test
  @DisplayName("Resync laeuft nach dem Fehler eines Mandanten mit dem naechsten weiter")
  void i153_resync_continues_after_failing_tenant() {
    when(relationRepository.findTenantsForResync())
        .thenReturn(
            List.of(
                new FirmRelationResyncTenantRow(531L, TEN_A),
                new FirmRelationResyncTenantRow(532L, TEN_B)));
    when(processor.resyncTenant(531L, TEN_A))
        .thenThrow(new FirmRelationFetchException("Gesamtabruf fehlgeschlagen: HTTP 503"));
    when(processor.resyncTenant(532L, TEN_B)).thenReturn(7);

    final int resynced = job(clockAt(2026, 12, 4, 3, 45)).resyncAll();

    assertThat(resynced).isEqualTo(1);
    final InOrder order = inOrder(processor);
    order.verify(processor).resyncTenant(531L, TEN_A);
    order.verify(processor).resyncTenant(532L, TEN_B);
  }

  @Test
  @DisplayName("Aufbewahrung: 2026-11-20 mit P30D ergibt 2026-10-21, nur Firmen-Quittungen")
  void i153_purge_uses_retention_and_spares_division_receipts() {
    when(receiptRepository.deleteFirmRelationReceiptsOlderThan(any())).thenReturn(3);

    final int purged = job(clockAt(2026, 11, 20, 12, 0)).purgeReceipts();

    assertThat(purged).isEqualTo(3);
    final ArgumentCaptor<LocalDateTime> cutoff = ArgumentCaptor.forClass(LocalDateTime.class);
    verify(receiptRepository).deleteFirmRelationReceiptsOlderThan(cutoff.capture());
    // Nur das Datum: ueber das Ende der Sommerzeit (25.10.) darf die Uhrzeit um eine Stunde
    // abweichen, je nachdem ob in Wanduhr- oder Instant-Zeit gerechnet wird.
    assertThat(cutoff.getValue().toLocalDate()).isEqualTo(LocalDate.of(2026, 10, 21));
    verify(receiptRepository, never()).deleteOlderThan(any());
  }

  @Test
  @DisplayName("Geplanter Lauf: erst Resync aller Mandanten, dann Aufbewahrung")
  void i153_run_resyncs_before_purge() {
    when(relationRepository.findTenantsForResync())
        .thenReturn(List.of(new FirmRelationResyncTenantRow(531L, TEN_A)));
    when(processor.resyncTenant(531L, TEN_A)).thenReturn(2);

    job(clockAt(2026, 12, 4, 3, 45)).run();

    final InOrder order = inOrder(processor, receiptRepository);
    order.verify(processor).resyncTenant(531L, TEN_A);
    order.verify(receiptRepository).deleteFirmRelationReceiptsOlderThan(any());
  }

  @Test
  @DisplayName("Aufbewahrung ohne positive receipt-retention: nichts geloescht")
  void i153_purge_skipped_without_positive_retention() {
    final FirmRelationResyncJob job =
        new FirmRelationResyncJob(
            relationRepository,
            receiptRepository,
            processor,
            properties(Duration.ZERO),
            clockAt(2026, 12, 4, 3, 45));

    assertThat(job.purgeReceipts()).isZero();
    verifyNoInteractions(receiptRepository);
  }

  // ---- Hilfsmethoden --------------------------------------------------------------------------

  private FirmRelationResyncJob job(final Clock clock) {
    return new FirmRelationResyncJob(
        relationRepository, receiptRepository, processor, properties(Duration.ofDays(30)), clock);
  }

  private static Clock clockAt(
      final int year, final int month, final int day, final int hour, final int minute) {
    return Clock.fixed(
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, PERSISTENCE_ZONE).toInstant(),
        PERSISTENCE_ZONE);
  }

  private static FirmRelationSyncProperties properties(final Duration retention) {
    return new FirmRelationSyncProperties(
        true,
        "jms.topic.brasi-nova.tm-test.firm-relations.FirmProviderChanged",
        "task-management.firm-provider.tm-test",
        "jms.topic.brasi-nova.tm-test.firm-relations.CorporateGroupEdgeChanged",
        "task-management.corporate-group-edge.tm-test",
        5,
        new FirmRelationSyncProperties.Resync("0 45 3 * * *", 500),
        retention);
  }
}
