package de.brasi.nova.taskmanagement.participant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import de.brasi.nova.taskmanagement.participant.model.ParticipantFirmSummary;
import de.brasi.nova.taskmanagement.refentity.Firm;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * Unit-Tests fuer {@link ParticipantFirmService} (Intake #153, Thema {@code
 * tm-foreign-participant-picker}; gemockt, kein DB-Zugriff): Sortierung nach Name und UUID, Firmen
 * ohne Stammsatz und der Eigentuemer-Mandant fallen weg, Gruende in Enum-Reihenfolge.
 */
class ParticipantFirmServiceTest {

  private static final long OWNER_ID = 1530L;
  private static final UUID OWNER_UUID = UUID.fromString("00000153-0000-0000-0000-000000000d00");
  private static final UUID ALPHA_1 = UUID.fromString("00000153-0000-0000-0000-000000000a01");
  private static final UUID ALPHA_2 = UUID.fromString("00000153-0000-0000-0000-000000000a02");
  private static final UUID BETA = UUID.fromString("00000153-0000-0000-0000-000000000b01");
  private static final UUID NAMELESS = UUID.fromString("00000153-0000-0000-0000-000000000c01");
  private static final UUID NO_MASTER = UUID.fromString("00000153-0000-0000-0000-000000000e01");

  private final ForeignParticipantPolicy policy = mock(ForeignParticipantPolicy.class);
  private final FirmReadRepository firms = mock(FirmReadRepository.class);
  private final ParticipantFirmService service = new ParticipantFirmService(policy, firms);

  @Test
  @DisplayName("Sortierung nach Name (ohne Gross-/Kleinschreibung, leer zuletzt), dann UUID")
  void sortsByNameThenUuid() {
    final Map<UUID, Set<AdmissionReason>> admitted = new TreeMap<>();
    admitted.put(BETA, EnumSet.of(AdmissionReason.PROVIDER));
    admitted.put(NAMELESS, EnumSet.of(AdmissionReason.GROUP));
    admitted.put(ALPHA_2, EnumSet.of(AdmissionReason.GROUP, AdmissionReason.PROVIDER));
    admitted.put(ALPHA_1, EnumSet.of(AdmissionReason.GROUP));
    when(policy.admittedFirms(OWNER_ID)).thenReturn(admitted);
    when(firms.findActiveFirmsByUuids(anyCollection()))
        .thenReturn(
            List.of(
                firm(2L, BETA, "beta"),
                firm(3L, NAMELESS, null),
                firm(4L, ALPHA_2, "alpha"),
                firm(5L, ALPHA_1, "Alpha")));

    final List<ParticipantFirmSummary> list = service.list(OWNER_ID);

    assertThat(list)
        .extracting(ParticipantFirmSummary::firmId)
        .containsExactly(ALPHA_1, ALPHA_2, BETA, NAMELESS);
    assertThat(list.get(1).name()).isEqualTo("alpha");
    assertThat(list.get(1).reasons())
        .containsExactly(AdmissionReason.PROVIDER, AdmissionReason.GROUP);
    assertThat(list.get(3).name()).isNull();
  }

  @Test
  @DisplayName("Firma ohne aktiven Stammsatz und der Eigentuemer-Mandant fallen weg")
  void dropsFirmsWithoutMasterDataAndOwner() {
    final Map<UUID, Set<AdmissionReason>> admitted = new TreeMap<>();
    admitted.put(BETA, EnumSet.of(AdmissionReason.PROVIDER));
    admitted.put(NO_MASTER, EnumSet.of(AdmissionReason.PROVIDER));
    admitted.put(OWNER_UUID, EnumSet.of(AdmissionReason.GROUP));
    when(policy.admittedFirms(OWNER_ID)).thenReturn(admitted);
    when(firms.findActiveFirmsByUuids(anyCollection()))
        .thenReturn(List.of(firm(2L, BETA, "Beta"), firm(OWNER_ID, OWNER_UUID, "Eigen")));

    assertThat(service.list(OWNER_ID))
        .containsExactly(
            new ParticipantFirmSummary(BETA, "Beta", List.of(AdmissionReason.PROVIDER)));
  }

  @Test
  @DisplayName("ohne zulaessige Firma: leere Liste ohne Firmen-Abfrage")
  void emptyWithoutAdmittedFirms() {
    when(policy.admittedFirms(OWNER_ID)).thenReturn(Map.of());

    assertThat(service.list(OWNER_ID)).isEmpty();
    verifyNoInteractions(firms);
  }

  @Test
  @DisplayName("mehr als 1000 Firmen: Abfrage in Bloecken zu hoechstens 1000")
  @SuppressWarnings("unchecked")
  void loadsInChunksOfThousand() {
    final Map<UUID, Set<AdmissionReason>> admitted = new TreeMap<>();
    for (int i = 0; i < 1001; i++) {
      admitted.put(new UUID(153L, i), EnumSet.of(AdmissionReason.GROUP));
    }
    when(policy.admittedFirms(OWNER_ID)).thenReturn(admitted);
    when(firms.findActiveFirmsByUuids(anyCollection())).thenReturn(List.of());

    assertThat(service.list(OWNER_ID)).isEmpty();

    final ArgumentCaptor<Collection<UUID>> chunks = ArgumentCaptor.forClass(Collection.class);
    verify(firms, times(2)).findActiveFirmsByUuids(chunks.capture());
    final List<Integer> sizes = new ArrayList<>();
    for (final Collection<UUID> chunk : chunks.getAllValues()) {
      sizes.add(chunk.size());
    }
    assertThat(sizes).containsExactly(1000, 1);
  }

  private static Firm firm(final long id, final UUID uuid, final String name) {
    final Firm firm = new Firm();
    firm.setId(id);
    firm.setUuid(uuid);
    firm.setName(name);
    return firm;
  }
}
