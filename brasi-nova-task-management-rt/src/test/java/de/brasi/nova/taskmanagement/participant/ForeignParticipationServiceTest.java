package de.brasi.nova.taskmanagement.participant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import de.brasi.nova.taskmanagement.entity.TaskParticipant;
import de.brasi.nova.taskmanagement.entity.enums.ExitKind;
import de.brasi.nova.taskmanagement.entity.enums.ParticipantKind;
import de.brasi.nova.taskmanagement.firmrelation.FirmRelationReadService;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import de.brasi.nova.taskmanagement.repository.TaskParticipantQueryRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.beans.factory.ObjectProvider;

/**
 * Unit-Tests fuer {@link ForeignParticipationService} (Intake #153, Thema 5; gemockt, kein
 * DB-Zugriff). Die Pruefung ist die Schnittstelle fuer Thema 6 ({@code tm-provider-task-tags}).
 *
 * <p>Beweist: ohne fremde Teilnehmerzeile {@code NONE}; laufende Beziehung {@code ACTIVE} mit der
 * Firma der Beteiligung; beendete Beziehung {@code ENDED} (Lesen ja, Bearbeiten nein, Schwerpunkt
 * 4) ohne neues Ereignis; eigener Austritt sperrt Bearbeiten; mandantengleiche Zeilen und Zeilen
 * eines anderen Aufgaben-Mandanten zaehlen nicht als fremd.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ForeignParticipationServiceTest {

  private static final long TASK_ID = 4711L;
  private static final long PROVIDER_ID = 77L;
  private static final long SERVED_ID = 20L;
  private static final long SECOND_SERVED_ID = 21L;
  private static final UUID USER = UUID.fromString("00000000-0000-0000-0000-0000000000aa");

  @Mock private TaskParticipantQueryRepository participants;
  @Mock private ForeignParticipantPolicy policy;

  private ForeignParticipationService service;

  @BeforeEach
  void setUp() {
    service = new ForeignParticipationService(participants, policy);
  }

  @Test
  @DisplayName("Keine fremde Teilnehmerzeile: NONE, ohne Beziehungsabfrage")
  void noForeignRowIsNone() {
    when(participants.findForeignPersonRows(TASK_ID, USER)).thenReturn(List.of());

    final ForeignParticipation result = service.check(TASK_ID, PROVIDER_ID, USER);

    assertThat(result.status()).isEqualTo(ForeignParticipationStatus.NONE);
    assertThat(result.firmTenantId()).isNull();
    assertThat(result.isForeign()).isFalse();
    assertThat(result.mayRead()).isFalse();
    assertThat(result.mayWrite()).isFalse();
    verify(policy, never()).currentReason(anyLong(), anyLong());
  }

  @Test
  @DisplayName("Regression gleicher Mandant: mandantengleiche Zeile ist kein fremder Teilnehmer")
  void sameTenantRowIsNone() {
    when(participants.findForeignPersonRows(TASK_ID, USER))
        .thenReturn(List.of(row(PROVIDER_ID, PROVIDER_ID, null)));

    assertThat(service.check(TASK_ID, PROVIDER_ID, USER).status())
        .isEqualTo(ForeignParticipationStatus.NONE);
  }

  @Test
  @DisplayName("Laufende Beziehung: ACTIVE mit Firma der Beteiligung, Lesen und Bearbeiten")
  void activeRelationIsActive() {
    when(participants.findForeignPersonRows(TASK_ID, USER))
        .thenReturn(List.of(row(PROVIDER_ID, SERVED_ID, null)));
    when(policy.currentReason(PROVIDER_ID, SERVED_ID))
        .thenReturn(Optional.of(AdmissionReason.PROVIDER));

    final ForeignParticipation result = service.check(TASK_ID, PROVIDER_ID, USER);

    assertThat(result.status()).isEqualTo(ForeignParticipationStatus.ACTIVE);
    assertThat(result.reason()).isEqualTo(AdmissionReason.PROVIDER);
    assertThat(result.firmTenantId()).isEqualTo(SERVED_ID);
    assertThat(result.exited()).isFalse();
    assertThat(result.isForeign()).isTrue();
    assertThat(result.mayRead()).isTrue();
    assertThat(result.mayWrite()).isTrue();
  }

  @Test
  @DisplayName("Nach Ende der Beziehung: ENDED, Lesen ja, Bearbeiten nein (ohne neues Ereignis)")
  void endedRelationIsEnded() {
    when(participants.findForeignPersonRows(TASK_ID, USER))
        .thenReturn(List.of(row(PROVIDER_ID, SERVED_ID, null)));
    when(policy.currentReason(PROVIDER_ID, SERVED_ID)).thenReturn(Optional.empty());

    final ForeignParticipation result = service.check(TASK_ID, PROVIDER_ID, USER);

    assertThat(result.status()).isEqualTo(ForeignParticipationStatus.ENDED);
    assertThat(result.reason()).isNull();
    assertThat(result.firmTenantId()).isEqualTo(SERVED_ID);
    assertThat(result.mayRead()).isTrue();
    assertThat(result.mayWrite()).isFalse();
  }

  @Test
  @DisplayName("Ausgetretener X-Teilnehmer bei laufender Beziehung: Lesen ja, Bearbeiten nein")
  void exitedForeignParticipantMayOnlyRead() {
    when(participants.findForeignPersonRows(TASK_ID, USER))
        .thenReturn(List.of(row(PROVIDER_ID, SERVED_ID, ExitKind.HANDOVER)));
    when(policy.currentReason(PROVIDER_ID, SERVED_ID))
        .thenReturn(Optional.of(AdmissionReason.PROVIDER));

    final ForeignParticipation result = service.check(TASK_ID, PROVIDER_ID, USER);

    assertThat(result.status()).isEqualTo(ForeignParticipationStatus.ACTIVE);
    assertThat(result.exited()).isTrue();
    assertThat(result.mayRead()).isTrue();
    assertThat(result.mayWrite()).isFalse();
  }

  @Test
  @DisplayName("Zwei fremde Beteiligungen: die laufende Beziehung gewinnt vor der beendeten")
  void activeWinsOverEnded() {
    when(participants.findForeignPersonRows(TASK_ID, USER))
        .thenReturn(
            List.of(row(PROVIDER_ID, SERVED_ID, null), row(PROVIDER_ID, SECOND_SERVED_ID, null)));
    when(policy.currentReason(PROVIDER_ID, SERVED_ID)).thenReturn(Optional.empty());
    when(policy.currentReason(PROVIDER_ID, SECOND_SERVED_ID))
        .thenReturn(Optional.of(AdmissionReason.PROVIDER));

    final ForeignParticipation result = service.check(TASK_ID, PROVIDER_ID, USER);

    assertThat(result.status()).isEqualTo(ForeignParticipationStatus.ACTIVE);
    assertThat(result.firmTenantId()).isEqualTo(SECOND_SERVED_ID);
  }

  @Test
  @DisplayName("Zeile eines anderen Aufgaben-Mandanten zaehlt nicht (Defense-in-Depth)")
  void rowOfOtherTaskTenantIsIgnored() {
    when(participants.findForeignPersonRows(TASK_ID, USER))
        .thenReturn(List.of(row(SECOND_SERVED_ID, SERVED_ID, null)));
    when(policy.currentReason(anyLong(), anyLong()))
        .thenReturn(Optional.of(AdmissionReason.PROVIDER));

    assertThat(service.check(TASK_ID, PROVIDER_ID, USER).status())
        .isEqualTo(ForeignParticipationStatus.NONE);
  }

  @Test
  @DisplayName("Zeilen in X (laufend) und Y (beendet): je Firma wird nur die eigene Zeile gewaehlt")
  void firmVariantConsidersOnlyRowsOfThatFirm() {
    when(participants.findForeignPersonRows(TASK_ID, USER))
        .thenReturn(
            List.of(row(PROVIDER_ID, SERVED_ID, null), row(PROVIDER_ID, SECOND_SERVED_ID, null)));
    when(policy.currentReason(PROVIDER_ID, SERVED_ID))
        .thenReturn(Optional.of(AdmissionReason.PROVIDER));
    when(policy.currentReason(PROVIDER_ID, SECOND_SERVED_ID)).thenReturn(Optional.empty());

    final ForeignParticipation x = service.check(TASK_ID, PROVIDER_ID, USER, SERVED_ID);
    final ForeignParticipation y = service.check(TASK_ID, PROVIDER_ID, USER, SECOND_SERVED_ID);
    final ForeignParticipation strongest = service.check(TASK_ID, PROVIDER_ID, USER);

    assertThat(x.status()).isEqualTo(ForeignParticipationStatus.ACTIVE);
    assertThat(x.firmTenantId()).isEqualTo(SERVED_ID);
    assertThat(y.status()).isEqualTo(ForeignParticipationStatus.ENDED);
    assertThat(y.firmTenantId()).isEqualTo(SECOND_SERVED_ID);
    assertThat(strongest.firmTenantId())
        .as("ohne Firma gewinnt die staerkste")
        .isEqualTo(SERVED_ID);
  }

  @Test
  @DisplayName("Firmenvariante: staerkere Zeile in Y verdraengt die Zeile in X nicht")
  void firmVariantIsNotDisplacedByStrongerRowOfOtherFirm() {
    when(participants.findForeignPersonRows(TASK_ID, USER))
        .thenReturn(
            List.of(
                row(PROVIDER_ID, SERVED_ID, ExitKind.HANDOVER),
                row(PROVIDER_ID, SECOND_SERVED_ID, null)));
    when(policy.currentReason(anyLong(), anyLong()))
        .thenReturn(Optional.of(AdmissionReason.PROVIDER));

    final ForeignParticipation x = service.check(TASK_ID, PROVIDER_ID, USER, SERVED_ID);

    assertThat(service.check(TASK_ID, PROVIDER_ID, USER).firmTenantId())
        .as("ueber alle Firmen gewinnt Y (bearbeitbar)")
        .isEqualTo(SECOND_SERVED_ID);
    assertThat(x.firmTenantId()).isEqualTo(SERVED_ID);
    assertThat(x.exited()).isTrue();
  }

  @Test
  @DisplayName("Firmenvariante ohne Zeile der Firma: NONE")
  void firmVariantWithoutRowOfFirmIsNone() {
    when(participants.findForeignPersonRows(TASK_ID, USER))
        .thenReturn(List.of(row(PROVIDER_ID, SECOND_SERVED_ID, null)));
    when(policy.currentReason(anyLong(), anyLong()))
        .thenReturn(Optional.of(AdmissionReason.PROVIDER));

    final ForeignParticipation result = service.check(TASK_ID, PROVIDER_ID, USER, SERVED_ID);

    assertThat(result.status()).isEqualTo(ForeignParticipationStatus.NONE);
    assertThat(result.isForeign()).isFalse();
  }

  @Test
  @DisplayName(
      "writableFirms: alle bearbeitbaren Firmen aufsteigend, ohne beendete, ausgetretene, D-Zeilen")
  void writableFirmsListsAllWritableFirmsSorted() {
    final long endedFirm = 22L;
    final long exitedFirm = 23L;
    when(participants.findForeignPersonRows(TASK_ID, USER))
        .thenReturn(
            List.of(
                row(PROVIDER_ID, SECOND_SERVED_ID, null),
                row(PROVIDER_ID, PROVIDER_ID, null),
                row(PROVIDER_ID, endedFirm, null),
                row(PROVIDER_ID, exitedFirm, ExitKind.HANDOVER),
                row(SECOND_SERVED_ID, 30L, null),
                row(PROVIDER_ID, SERVED_ID, null)));
    when(policy.currentReason(anyLong(), anyLong()))
        .thenReturn(Optional.of(AdmissionReason.PROVIDER));
    when(policy.currentReason(PROVIDER_ID, endedFirm)).thenReturn(Optional.empty());

    assertThat(service.writableFirms(TASK_ID, PROVIDER_ID, USER))
        .containsExactly(SERVED_ID, SECOND_SERVED_ID);
  }

  @Test
  @DisplayName("writableFirms ohne fremde Zeile: leer, ohne Beziehungsabfrage")
  void writableFirmsWithoutForeignRowIsEmpty() {
    when(participants.findForeignPersonRows(TASK_ID, USER)).thenReturn(List.of());

    assertThat(service.writableFirms(TASK_ID, PROVIDER_ID, USER)).isEmpty();
    verify(policy, never()).currentReason(anyLong(), anyLong());
  }

  // ---- Thema tm-group-participants: echte Policy mit Konzernregel ---------------------------

  private static final LocalDate GROUP_DAY = LocalDate.of(2026, 12, 6);
  private static final Clock GROUP_CLOCK =
      Clock.fixed(Instant.parse("2026-12-06T10:00:00Z"), ZoneId.of("Europe/Berlin"));
  private static final UUID PROVIDER_UUID = new UUID(0L, PROVIDER_ID);
  private static final UUID SERVED_UUID = new UUID(0L, SERVED_ID);

  @Mock private FirmRelationReadService readService;
  @Mock private FirmReadRepository firms;
  @Mock private ObjectProvider<FirmRelationReadService> readServiceProvider;

  /**
   * Dienst mit echter Policy aus Dienstleister- und Konzernregel; D ist nie Dienstleister von X,
   * die Konzern-Projektion beantwortet {@code shareTopParent} je nach Stub.
   */
  private ForeignParticipationService groupService() {
    when(readServiceProvider.getIfAvailable()).thenReturn(readService);
    when(firms.findUuidByTenantId(PROVIDER_ID)).thenReturn(Optional.of(PROVIDER_UUID));
    when(firms.findUuidByTenantId(SERVED_ID)).thenReturn(Optional.of(SERVED_UUID));
    when(readService.isCurrentProvider(any(UUID.class), any(UUID.class))).thenReturn(false);
    when(participants.findForeignPersonRows(TASK_ID, USER))
        .thenReturn(List.of(row(PROVIDER_ID, SERVED_ID, null)));
    return new ForeignParticipationService(
        participants,
        new ForeignParticipantPolicy(
            List.of(
                new ProviderAdmissionRule(readServiceProvider, firms),
                new GroupAdmissionRule(readServiceProvider, firms, GROUP_CLOCK))));
  }

  @Test
  @DisplayName("Konzernschwester als Teilnehmer: ACTIVE mit Grund GROUP, Lesen und Bearbeiten")
  void groupSisterIsActiveWithReasonGroup() {
    final ForeignParticipationService groupAware = groupService();
    when(readService.shareTopParent(PROVIDER_UUID, SERVED_UUID, GROUP_DAY)).thenReturn(true);

    final ForeignParticipation result = groupAware.check(TASK_ID, PROVIDER_ID, USER);

    assertThat(result.status()).isEqualTo(ForeignParticipationStatus.ACTIVE);
    assertThat(result.reason()).isEqualTo(AdmissionReason.GROUP);
    assertThat(result.firmTenantId()).isEqualTo(SERVED_ID);
    assertThat(result.mayRead()).isTrue();
    assertThat(result.mayWrite()).isTrue();
  }

  @Test
  @DisplayName("Konzernaustritt: danach ENDED, Lesen ja, Bearbeiten nein (ohne neues Ereignis)")
  void groupExitTurnsParticipationEnded() {
    final ForeignParticipationService groupAware = groupService();
    when(readService.shareTopParent(PROVIDER_UUID, SERVED_UUID, GROUP_DAY)).thenReturn(true);
    assertThat(groupAware.check(TASK_ID, PROVIDER_ID, USER).status())
        .as("vor dem Austritt")
        .isEqualTo(ForeignParticipationStatus.ACTIVE);

    // Austritt: keine wirksame Kante mehr, keine gemeinsame oberste Mutter.
    when(readService.shareTopParent(any(UUID.class), any(UUID.class), eq(GROUP_DAY)))
        .thenReturn(false);

    final ForeignParticipation result = groupAware.check(TASK_ID, PROVIDER_ID, USER);

    assertThat(result.status()).isEqualTo(ForeignParticipationStatus.ENDED);
    assertThat(result.reason()).isNull();
    assertThat(result.firmTenantId()).isEqualTo(SERVED_ID);
    assertThat(result.mayRead()).isTrue();
    assertThat(result.mayWrite()).isFalse();
  }

  private static TaskParticipant row(
      final long taskTenantId, final long participantTenantId, final ExitKind exitKind) {
    final TaskParticipant p = new TaskParticipant();
    p.setTenantId(taskTenantId);
    p.setTaskId(TASK_ID);
    p.setParticipantRef(USER);
    p.setParticipantKind(ParticipantKind.PERSON);
    p.setParticipantTenantId(participantTenantId);
    p.setParticipantFlag(true);
    p.setExitKind(exitKind);
    return p;
  }
}
