package de.brasi.nova.taskmanagement.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import de.brasi.nova.taskmanagement.entity.TaskParticipant;
import de.brasi.nova.taskmanagement.entity.TaskUserState;
import de.brasi.nova.taskmanagement.entity.enums.ExitKind;
import de.brasi.nova.taskmanagement.entity.enums.ParticipantKind;
import de.brasi.nova.taskmanagement.participant.AdmissionReason;
import de.brasi.nova.taskmanagement.participant.ForeignParticipantPolicy;
import de.brasi.nova.taskmanagement.participant.PersonalScope;
import de.brasi.nova.taskmanagement.repository.TaskParticipantQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskUserStateQueryRepository;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Unit-Tests fuer {@link ForeignRecipientReader} (Intake #153, Thema 5 Teil 2): fremde Empfaenger
 * je Firma aus {@code TASK_PARTICIPANT} in D, Beziehung jetzt ueber {@link
 * ForeignParticipantPolicy}, Abmeldung und Mute aus genau einer State-Lesung je Firma in X.
 */
class ForeignRecipientReaderTest {

  private static final long TASK_ID = 42L;
  private static final long D = 1L;
  private static final long X = 7L;
  private static final long Y = 9L;
  private static final long ENDED = 11L;

  private static final UUID X_ASSIGNEE = UUID.fromString("00000000-0000-0000-0000-000000000001");
  private static final UUID X_MEMBER = UUID.fromString("00000000-0000-0000-0000-000000000002");
  private static final UUID X_EXITED = UUID.fromString("00000000-0000-0000-0000-000000000003");
  private static final UUID X_UNSUBSCRIBED =
      UUID.fromString("00000000-0000-0000-0000-000000000004");
  private static final UUID Y_ASSIGNEE = UUID.fromString("00000000-0000-0000-0000-000000000005");
  private static final UUID ENDED_ASSIGNEE =
      UUID.fromString("00000000-0000-0000-0000-000000000006");

  private final TaskParticipantQueryRepository participantRepository =
      mock(TaskParticipantQueryRepository.class);
  private final TaskUserStateQueryRepository userStateRepository =
      mock(TaskUserStateQueryRepository.class);
  private final ForeignParticipantPolicy policy = mock(ForeignParticipantPolicy.class);
  private final PersonalScope personalScope = mock(PersonalScope.class);
  private final ForeignRecipientReader reader =
      new ForeignRecipientReader(participantRepository, userStateRepository, policy, personalScope);

  /** Mandant, unter dem der PersonalScope-Mock gerade einen Rumpf ausfuehrt (null = Kontext D). */
  private Long scopeTenant;

  /** Mandant je State-Lesung, wie ihn der PersonalScope-Mock beim Aufruf gesetzt hatte. */
  private final List<Long> stateReadTenants = new ArrayList<>();

  private final Map<Long, List<TaskUserState>> statesByTenant = new HashMap<>();

  @BeforeEach
  @SuppressWarnings("unchecked")
  void setUp() {
    when(participantRepository.findActiveForeignByTaskId(TASK_ID))
        .thenReturn(
            List.of(
                row(X, X_ASSIGNEE, true, null),
                row(X, X_MEMBER, false, null),
                row(X, X_EXITED, true, ExitKind.UNSUBSCRIBED),
                row(X, X_UNSUBSCRIBED, true, null),
                row(Y, Y_ASSIGNEE, true, null),
                row(ENDED, ENDED_ASSIGNEE, true, null)));
    when(policy.currentReason(eq(D), anyLong())).thenReturn(Optional.of(AdmissionReason.PROVIDER));
    when(policy.currentReason(D, ENDED)).thenReturn(Optional.empty());

    when(personalScope.inTenantOf(anyLong(), any(Supplier.class)))
        .thenAnswer(
            invocation -> {
              scopeTenant = invocation.getArgument(0);
              try {
                return ((Supplier<?>) invocation.getArgument(1)).get();
              } finally {
                scopeTenant = null;
              }
            });
    statesByTenant.put(
        X,
        List.of(
            state(X_ASSIGNEE, true, null),
            state(X_UNSUBSCRIBED, false, LocalDateTime.of(2026, 12, 1, 8, 0))));
    statesByTenant.put(Y, List.of(state(Y_ASSIGNEE, false, null)));
    when(userStateRepository.findByTaskId(TASK_ID))
        .thenAnswer(
            invocation -> {
              stateReadTenants.add(scopeTenant);
              return statesByTenant.getOrDefault(scopeTenant, List.of());
            });
  }

  @Test
  @DisplayName("readers: alle fremden Zeilen je Firma, auch ausgetretene, ohne State-Lesung")
  void readers_gruppiert_nach_firma_mit_ausgetretenen() {
    final Map<Long, List<UUID>> readers = reader.readers(TASK_ID, D);

    assertThat(readers).containsOnlyKeys(X, Y);
    assertThat(readers.get(X)).containsExactly(X_ASSIGNEE, X_MEMBER, X_EXITED, X_UNSUBSCRIBED);
    assertThat(readers.get(Y)).containsExactly(Y_ASSIGNEE);
    assertThat(readers.keySet()).containsExactly(X, Y);
    verify(userStateRepository, never()).findByTaskId(anyLong());
  }

  @Test
  @DisplayName("Firma ohne Policy-Grund (Beziehung beendet) faellt aus allen Listen heraus")
  void firma_ohne_grund_faellt_heraus() {
    assertThat(reader.readers(TASK_ID, D)).doesNotContainKey(ENDED);
    assertThat(reader.members(TASK_ID, D)).doesNotContainKey(ENDED);
    assertThat(reader.assignees(TASK_ID, D)).doesNotContainKey(ENDED);
    assertThat(stateReadTenants).doesNotContain(ENDED);
  }

  @Test
  @DisplayName("Policy wird je Firma genau einmal befragt, nicht je Zeile")
  void policy_je_firma_einmal() {
    reader.readers(TASK_ID, D);

    verify(policy, times(1)).currentReason(D, X);
    verify(policy, times(1)).currentReason(D, Y);
    verify(policy, times(1)).currentReason(D, ENDED);
  }

  @Test
  @DisplayName("members: ohne Austritt und ohne Abmeldung im State in X")
  void members_ohne_ausgetretene_und_abgemeldete() {
    final Map<Long, List<UUID>> members = reader.members(TASK_ID, D);

    assertThat(members).containsOnlyKeys(X, Y);
    assertThat(members.get(X)).containsExactly(X_ASSIGNEE, X_MEMBER);
    assertThat(members.get(Y)).containsExactly(Y_ASSIGNEE);
  }

  @Test
  @DisplayName("assignees: nur Assignees ohne Austritt und ohne Abmeldung in X")
  void assignees_nur_aktive_zugewiesene() {
    final Map<Long, List<UUID>> assignees = reader.assignees(TASK_ID, D);

    assertThat(assignees).containsOnlyKeys(X, Y);
    assertThat(assignees.get(X)).containsExactly(X_ASSIGNEE);
    assertThat(assignees.get(Y)).containsExactly(Y_ASSIGNEE);
  }

  @Test
  @DisplayName("State wird je Firma genau einmal gelesen, und zwar unter dem Mandanten X")
  @SuppressWarnings("unchecked")
  void state_je_firma_einmal_unter_x() {
    reader.memberRecipients(TASK_ID, D);

    assertThat(stateReadTenants).containsExactlyInAnyOrder(X, Y);
    verify(personalScope, times(1)).inTenantOf(eq(X), any(Supplier.class));
    verify(personalScope, times(1)).inTenantOf(eq(Y), any(Supplier.class));
    verify(userStateRepository, times(2)).findByTaskId(TASK_ID);
  }

  @Test
  @DisplayName("Mute-Ergebnis kommt aus derselben Lesung mit, je Firma")
  void mute_ergebnis_aus_derselben_lesung() {
    final ForeignRecipients recipients = reader.assigneeRecipients(TASK_ID, D);

    assertThat(recipients.recipientsByTenant().get(X)).containsExactly(X_ASSIGNEE);
    assertThat(recipients.mutedRefsByTenant().get(X)).containsExactly(X_ASSIGNEE);
    assertThat(recipients.mutedRefsByTenant().getOrDefault(Y, Set.of())).isEmpty();
    assertThat(stateReadTenants).containsExactlyInAnyOrder(X, Y);
  }

  @Test
  @DisplayName("ohne fremde Zeilen: leere Listen, keine Policy- und keine State-Lesung")
  @SuppressWarnings("unchecked")
  void ohne_fremde_zeilen_nichts() {
    when(participantRepository.findActiveForeignByTaskId(TASK_ID)).thenReturn(List.of());

    assertThat(reader.readers(TASK_ID, D)).isEmpty();
    final ForeignRecipients recipients = reader.memberRecipients(TASK_ID, D);
    assertThat(recipients.recipientsByTenant()).isEmpty();
    assertThat(recipients.mutedRefsByTenant()).isEmpty();
    verify(policy, never()).currentReason(anyLong(), anyLong());
    verify(personalScope, never()).inTenantOf(anyLong(), any(Supplier.class));
  }

  @Test
  @DisplayName("Firma nur mit Ausgetretenen: keine State-Lesung fuer members")
  void firma_nur_mit_ausgetretenen_ohne_state_lesung() {
    when(participantRepository.findActiveForeignByTaskId(TASK_ID))
        .thenReturn(List.of(row(X, X_EXITED, true, ExitKind.HANDOVER)));

    assertThat(reader.members(TASK_ID, D)).isEmpty();
    assertThat(reader.readers(TASK_ID, D)).containsOnlyKeys(X);
    assertThat(stateReadTenants).isEmpty();
  }

  private static TaskParticipant row(
      final long tenantId, final UUID ref, final boolean assignee, final ExitKind exitKind) {
    final TaskParticipant row = new TaskParticipant();
    row.setTaskId(TASK_ID);
    row.setParticipantRef(ref);
    row.setParticipantKind(ParticipantKind.PERSON);
    row.setParticipantTenantId(tenantId);
    row.setAssigneeFlag(assignee);
    row.setParticipantFlag(!assignee);
    row.setExitKind(exitKind);
    return row;
  }

  private static TaskUserState state(
      final UUID ref, final boolean muted, final LocalDateTime unsubscribedAt) {
    final TaskUserState state = new TaskUserState();
    state.setTaskId(TASK_ID);
    state.setUserRef(ref);
    state.setMuted(muted);
    state.setUnsubscribedAt(unsubscribedAt);
    return state;
  }
}
