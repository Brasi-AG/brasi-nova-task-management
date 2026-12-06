package de.brasi.nova.taskmanagement.firmrelation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import de.brasi.nova.taskmanagement.entity.TaskFirmProvider;
import de.brasi.nova.taskmanagement.repository.TaskFirmProviderQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskGroupEdgeQueryRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Unit-Tests fuer {@link FirmRelationReadService#currentlyServedFirms} (Intake #153, Thema {@code
 * tm-foreign-participant-picker}; gemockt, kein DB-Zugriff).
 *
 * <p>Die Aufzaehlung waehlt je Firma denselben Dienstleister wie {@link
 * FirmRelationReadService#providerAt}: Beginn einschliesslich, Ende ausschliesslich, bei
 * Ueberlappung der juengste Zeitraum.
 */
class FirmRelationReadServiceTest {

  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-06T10:00:00Z"), ZoneId.of("Europe/Berlin"));
  private static final LocalDateTime NOW = LocalDateTime.now(CLOCK);

  private static final UUID PROVIDER = UUID.fromString("00000153-0000-0000-0000-0000000000a1");
  private static final UUID OTHER = UUID.fromString("00000153-0000-0000-0000-0000000000a2");
  private static final UUID OPEN = UUID.fromString("00000153-0000-0000-0000-0000000000f1");
  private static final UUID ENDED = UUID.fromString("00000153-0000-0000-0000-0000000000f2");
  private static final UUID SWITCHED_AWAY = UUID.fromString("00000153-0000-0000-0000-0000000000f3");
  private static final UUID SWITCHED_TO = UUID.fromString("00000153-0000-0000-0000-0000000000f4");
  private static final UUID OVERLAP_LOST = UUID.fromString("00000153-0000-0000-0000-0000000000f5");
  private static final UUID OVERLAP_WON = UUID.fromString("00000153-0000-0000-0000-0000000000f6");
  private static final UUID FUTURE = UUID.fromString("00000153-0000-0000-0000-0000000000f7");

  private final TaskFirmProviderQueryRepository providers =
      mock(TaskFirmProviderQueryRepository.class);
  private final FirmRelationReadService service =
      new FirmRelationReadService(mock(TaskGroupEdgeQueryRepository.class), providers, CLOCK);

  @Test
  @DisplayName("laufend, beendet, Wechsel, Ueberlappung und Zukunft wie providerAt")
  void currently_served_firms_follow_provider_at() {
    final List<TaskFirmProvider> periods =
        List.of(
            period(OPEN, PROVIDER, NOW.minusDays(10), null),
            period(ENDED, PROVIDER, NOW.minusDays(10), NOW.minusDays(1)),
            period(SWITCHED_AWAY, PROVIDER, NOW.minusDays(10), NOW.minusDays(1)),
            period(SWITCHED_AWAY, OTHER, NOW.minusDays(1), null),
            period(SWITCHED_TO, OTHER, NOW.minusDays(10), NOW.minusDays(1)),
            period(SWITCHED_TO, PROVIDER, NOW.minusDays(1), null),
            period(OVERLAP_LOST, PROVIDER, NOW.minusDays(10), null),
            period(OVERLAP_LOST, OTHER, NOW.minusDays(5), null),
            period(OVERLAP_WON, OTHER, NOW.minusDays(10), null),
            period(OVERLAP_WON, PROVIDER, NOW.minusDays(5), null),
            period(FUTURE, PROVIDER, NOW.plusDays(1), null));
    when(providers.findPeriodsOfFirmsServedBy(PROVIDER)).thenReturn(periods);

    assertThat(service.currentlyServedFirms(PROVIDER))
        .containsExactlyInAnyOrder(OPEN, SWITCHED_TO, OVERLAP_WON);
  }

  @Test
  @DisplayName("Beginn genau jetzt zaehlt, Ende genau jetzt nicht mehr")
  void boundaries_start_inclusive_end_exclusive() {
    when(providers.findPeriodsOfFirmsServedBy(PROVIDER))
        .thenReturn(
            List.of(
                period(OPEN, PROVIDER, NOW, null),
                period(ENDED, PROVIDER, NOW.minusDays(3), NOW)));

    assertThat(service.currentlyServedFirms(PROVIDER)).containsExactly(OPEN);
  }

  @Test
  @DisplayName("ohne Zeitraeume: leere Menge")
  void no_periods_yield_empty_set() {
    when(providers.findPeriodsOfFirmsServedBy(PROVIDER)).thenReturn(List.of());

    assertThat(service.currentlyServedFirms(PROVIDER)).isEmpty();
  }

  @Test
  @DisplayName("Einzelpruefung und Aufzaehlung waehlen denselben Dienstleister")
  void single_check_matches_enumeration() {
    when(providers.findPeriodsOfFirm(OVERLAP_WON))
        .thenReturn(
            List.of(
                period(OVERLAP_WON, OTHER, NOW.minusDays(10), null),
                period(OVERLAP_WON, PROVIDER, NOW.minusDays(5), null)));

    assertThat(service.isCurrentProvider(PROVIDER, OVERLAP_WON)).isTrue();
    assertThat(service.isCurrentProvider(OTHER, OVERLAP_WON)).isFalse();
  }

  private static TaskFirmProvider period(
      final UUID firm, final UUID provider, final LocalDateTime start, final LocalDateTime end) {
    final TaskFirmProvider row = new TaskFirmProvider();
    row.setFirmRef(firm);
    row.setProviderRef(provider);
    row.setStartsAt(start);
    row.setEndsAt(end);
    return row;
  }
}
