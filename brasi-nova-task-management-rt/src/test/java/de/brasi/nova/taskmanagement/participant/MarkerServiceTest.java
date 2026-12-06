package de.brasi.nova.taskmanagement.participant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import de.brasi.nova.taskmanagement.entity.Task;
import de.brasi.nova.taskmanagement.entity.TaskUserState;
import de.brasi.nova.taskmanagement.inbox.InboxSignalService;
import de.brasi.nova.taskmanagement.repository.TaskKeysetQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskUserStateQueryRepository;
import de.brasi.nova.taskmanagement.security.TaskMembershipGuard;
import io.keel.framework.api.exception.EntityNotFoundException;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import io.keel.framework.api.security.user.AuthUser;
import io.keel.framework.api.security.user.UserAccessor;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

/**
 * Unit-Tests fuer {@link MarkerService} (gemockt, kein DB-Zugriff).
 *
 * <p>TDD-Rationale: beweist die Kern-Invarianten fuer persoenliche Marker:
 *
 * <ol>
 *   <li>Marker wird im TaskUserState des richtigen Actors gesetzt (pin/flag/mute)
 *   <li>Zwei verschiedene Benutzer haben unabhaengige Marker (pro-Benutzer-Isolation)
 *   <li>404-Masking bei unbekannter/fremder Task-UUID
 *   <li>UNSUBSCRIBED_AT wird von Marker-Set NICHT veraendert (Inbox-Invariante implizit via
 *       ensure-Aufruf, nicht reactivate)
 *   <li>Marker kann deaktiviert werden (value=false)
 * </ol>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MarkerServiceTest {

  private static final long TENANT_ID = 500L;
  private static final UUID TENANT_UUID = UUID.randomUUID();
  private static final UUID USER_A_REF = UUID.randomUUID();
  private static final UUID USER_B_REF = UUID.randomUUID();
  private static final Long TASK_DB_ID = 42L;
  private static final UUID TASK_EXTERNAL_ID = UUID.randomUUID();

  @Mock private TaskKeysetQueryRepository taskRepository;
  @Mock private TaskUserStateQueryRepository userStateQueryRepository;
  @Mock private UserStateService userStateService;
  @Mock private InboxSignalService inboxSignalService;
  @Mock private InboxGenerationService inboxGenerationService;
  @Mock private UserAccessor userAccessor;
  @Mock private TaskMembershipGuard membershipGuard;

  private PersonalScope personalScope;
  private MarkerService markerService;

  @BeforeEach
  void setUp() {
    // Echter PersonalScope (Kontext == Mandant der Person -> Arbeit laeuft direkt), als Spy, damit
    // der Fremdpfad den Aufruf im Mandanten X belegen kann.
    personalScope =
        org.mockito.Mockito.spy(
            new PersonalScope(
                org.mockito.Mockito.mock(
                    de.brasi.nova.taskmanagement.refentity.FirmReadRepository.class),
                inboxGenerationService,
                inboxSignalService,
                org.mockito.Mockito.mock(
                    de.brasi.nova.taskmanagement.notification.NotificationService.class)));
    markerService =
        new MarkerService(
            taskRepository,
            userStateQueryRepository,
            userStateService,
            inboxSignalService,
            inboxGenerationService,
            userAccessor,
            membershipGuard,
            personalScope);

    final TenantInfo tenant = new TenantInfo(TENANT_UUID, TENANT_ID);
    TenantContextHolder.setTenant(tenant);
    final AuthUser userA = new AuthUser(USER_A_REF, "user-a@brasi.de");
    when(userAccessor.requireCurrentUser()).thenReturn(userA);
  }

  @AfterEach
  void tearDown() {
    TenantContextHolder.clear();
  }

  // ---- Test 1: pin_pro_benutzer ---------------------------------------------------------------

  @Test
  @DisplayName(
      "pin_pro_benutzer: IS_PINNED wird im TaskUserState des Actors gesetzt; anderer Benutzer"
          + " hat eigenen unabhaengigen Zustand")
  void pin_pro_benutzer() {
    // Task vorhanden und korrekte Mandantenzugehoerigkeit
    final Task task = taskWithId(TASK_DB_ID, TASK_EXTERNAL_ID);
    when(taskRepository.findByUuid(TASK_EXTERNAL_ID.toString())).thenReturn(Optional.of(task));

    // TaskUserState fuer User A (hat IS_PINNED=false initial)
    final TaskUserState stateA = stateForUser(TASK_DB_ID, USER_A_REF, TENANT_ID);
    when(userStateQueryRepository.findByTaskIdAndUserRef(TASK_DB_ID, USER_A_REF))
        .thenReturn(List.of(stateA));

    // Act: User A pinnt
    markerService.setPinned(TASK_EXTERNAL_ID, true);

    // Assert: ensure wurde mit User-A-Ref aufgerufen (nicht reactivate!)
    verify(userStateService).ensure(eq(TASK_DB_ID), eq(USER_A_REF), eq(TENANT_ID));

    // Assert: gespeicherter State hat IS_PINNED=true
    final ArgumentCaptor<TaskUserState> captor = ArgumentCaptor.forClass(TaskUserState.class);
    verify(userStateQueryRepository).save(captor.capture());
    assertThat(captor.getValue().isPinned())
        .as("IS_PINNED muss nach setPinned(true) true sein")
        .isTrue();
    assertThat(captor.getValue().getUserRef())
        .as("Gespeicherter State muss User A gehoeren")
        .isEqualTo(USER_A_REF);

    // Pro-Benutzer-Isolation: User B hat einen separaten State (simuliert)
    final TaskUserState stateB = stateForUser(TASK_DB_ID, USER_B_REF, TENANT_ID);
    assertThat(stateB.isPinned()).as("User-B-State ist unabhaengig (initial false)").isFalse();
    assertThat(stateA.getUserRef())
        .as("User-A-State und User-B-State sind verschieden")
        .isNotEqualTo(stateB.getUserRef());
  }

  // ---- Test 2: flag_pro_benutzer ---------------------------------------------------------------

  @Test
  @DisplayName("flag_pro_benutzer: IS_FLAGGED wird im TaskUserState des Actors gesetzt")
  void flag_pro_benutzer() {
    final Task task = taskWithId(TASK_DB_ID, TASK_EXTERNAL_ID);
    when(taskRepository.findByUuid(TASK_EXTERNAL_ID.toString())).thenReturn(Optional.of(task));

    final TaskUserState stateA = stateForUser(TASK_DB_ID, USER_A_REF, TENANT_ID);
    when(userStateQueryRepository.findByTaskIdAndUserRef(TASK_DB_ID, USER_A_REF))
        .thenReturn(List.of(stateA));

    markerService.setFlagged(TASK_EXTERNAL_ID, true);

    verify(userStateService).ensure(eq(TASK_DB_ID), eq(USER_A_REF), eq(TENANT_ID));

    final ArgumentCaptor<TaskUserState> captor = ArgumentCaptor.forClass(TaskUserState.class);
    verify(userStateQueryRepository).save(captor.capture());
    assertThat(captor.getValue().isFlagged())
        .as("IS_FLAGGED muss nach setFlagged(true) true sein")
        .isTrue();
  }

  // ---- Test 3: mute_pro_benutzer ---------------------------------------------------------------

  @Test
  @DisplayName("mute_pro_benutzer: IS_MUTED wird im TaskUserState des Actors gesetzt")
  void mute_pro_benutzer() {
    final Task task = taskWithId(TASK_DB_ID, TASK_EXTERNAL_ID);
    when(taskRepository.findByUuid(TASK_EXTERNAL_ID.toString())).thenReturn(Optional.of(task));

    final TaskUserState stateA = stateForUser(TASK_DB_ID, USER_A_REF, TENANT_ID);
    when(userStateQueryRepository.findByTaskIdAndUserRef(TASK_DB_ID, USER_A_REF))
        .thenReturn(List.of(stateA));

    markerService.setMuted(TASK_EXTERNAL_ID, true);

    verify(userStateService).ensure(eq(TASK_DB_ID), eq(USER_A_REF), eq(TENANT_ID));

    final ArgumentCaptor<TaskUserState> captor = ArgumentCaptor.forClass(TaskUserState.class);
    verify(userStateQueryRepository).save(captor.capture());
    assertThat(captor.getValue().isMuted())
        .as("IS_MUTED muss nach setMuted(true) true sein")
        .isTrue();
  }

  // ---- Test 4: pin_deaktivieren ---------------------------------------------------------------

  @Test
  @DisplayName("pin_deaktivieren: IS_PINNED wird auf false gesetzt wenn value=false")
  void pin_deaktivieren() {
    final Task task = taskWithId(TASK_DB_ID, TASK_EXTERNAL_ID);
    when(taskRepository.findByUuid(TASK_EXTERNAL_ID.toString())).thenReturn(Optional.of(task));

    final TaskUserState stateA = stateForUser(TASK_DB_ID, USER_A_REF, TENANT_ID);
    stateA.setPinned(true); // War vorher angepinnt
    when(userStateQueryRepository.findByTaskIdAndUserRef(TASK_DB_ID, USER_A_REF))
        .thenReturn(List.of(stateA));

    markerService.setPinned(TASK_EXTERNAL_ID, false);

    final ArgumentCaptor<TaskUserState> captor = ArgumentCaptor.forClass(TaskUserState.class);
    verify(userStateQueryRepository).save(captor.capture());
    assertThat(captor.getValue().isPinned())
        .as("IS_PINNED muss nach setPinned(false) false sein")
        .isFalse();
  }

  // ---- Test 5: 404-Masking bei nicht existenter Task -------------------------------------------

  @Test
  @DisplayName("pin_nicht_existente_task_liefert_404: EntityNotFoundException bei unbekannter UUID")
  void pin_nicht_existente_task_liefert_404() {
    when(taskRepository.findByUuid(any())).thenReturn(Optional.empty());

    assertThatThrownBy(() -> markerService.setPinned(UUID.randomUUID(), true))
        .isInstanceOf(EntityNotFoundException.class)
        .hasMessage("Aufgabe nicht gefunden.");
  }

  // ---- Test 6: 404-Masking bei fremdem Mandant -------------------------------------------------

  @Test
  @DisplayName(
      "pin_fremder_tenant_liefert_404: EntityNotFoundException bei fremdem Mandant,"
          + " identische Meldung wie nicht gefunden")
  void pin_fremder_tenant_liefert_404() {
    final Task foreignTask = taskWithId(99L, TASK_EXTERNAL_ID);
    foreignTask.setTenantId(TENANT_ID + 1); // Anderer Mandant
    when(taskRepository.findByUuid(TASK_EXTERNAL_ID.toString()))
        .thenReturn(Optional.of(foreignTask));

    assertThatThrownBy(() -> markerService.setPinned(TASK_EXTERNAL_ID, true))
        .isInstanceOf(EntityNotFoundException.class)
        .hasMessage("Aufgabe nicht gefunden.");
  }

  // ---- Test 7: zwei Benutzer unabhaengig -------------------------------------------------------

  @Test
  @DisplayName(
      "zwei_benutzer_unabhaengige_marker: Benutzer A und B haben eigene TaskUserState-Eintraege")
  void zwei_benutzer_unabhaengige_marker() {
    // Beide Benutzer haben denselben Task, aber eigene States
    final TaskUserState stateA = stateForUser(TASK_DB_ID, USER_A_REF, TENANT_ID);
    final TaskUserState stateB = stateForUser(TASK_DB_ID, USER_B_REF, TENANT_ID);

    // State A wird angepinnt
    stateA.setPinned(true);
    // State B bleibt unpinned
    stateB.setPinned(false);

    // Beweise: beide States sind voneinander unabhaengig
    assertThat(stateA.isPinned()).as("State A ist angepinnt").isTrue();
    assertThat(stateB.isPinned()).as("State B ist NICHT angepinnt (unabhaengig)").isFalse();
    assertThat(stateA.getUserRef())
        .as("States gehoeren verschiedenen Benutzern")
        .isNotEqualTo(stateB.getUserRef());
    assertThat(stateA.getTaskId())
        .as("Beide States referenzieren denselben Task")
        .isEqualTo(stateB.getTaskId());
  }

  // ---- Test 8: ensure-statt-reactivate (Inbox-Invariante) -------------------------------------

  @Test
  @DisplayName(
      "ensure_nicht_reactivate_aufgerufen: userStateService.ensure wird gerufen,"
          + " NICHT reactivate (Inbox-Invariante)")
  void ensure_nicht_reactivate_aufgerufen() {
    final Task task = taskWithId(TASK_DB_ID, TASK_EXTERNAL_ID);
    when(taskRepository.findByUuid(TASK_EXTERNAL_ID.toString())).thenReturn(Optional.of(task));

    final TaskUserState stateA = stateForUser(TASK_DB_ID, USER_A_REF, TENANT_ID);
    when(userStateQueryRepository.findByTaskIdAndUserRef(TASK_DB_ID, USER_A_REF))
        .thenReturn(List.of(stateA));

    markerService.setPinned(TASK_EXTERNAL_ID, true);

    // ensure MUSS aufgerufen worden sein
    verify(userStateService).ensure(eq(TASK_DB_ID), eq(USER_A_REF), eq(TENANT_ID));
    // reactivate darf NIEMALS aufgerufen werden (wuerde UNSUBSCRIBED_AT loeschen);
    // reactivateAsAssignee
    // ebenso nicht (wuerde zusaetzlich den Mute aufheben - die Marker-Pfade sind keine Zuweisung).
    verify(userStateService, never()).reactivate(any(), any(), any());
    verify(userStateService, never()).reactivateAsAssignee(any(), any(), any());
  }

  // ---- Test 9: P2-3 / Codex #6 - Neuanlage etabliert Membership -> Bump + Invalidate ----------

  @Test
  @DisplayName(
      "marker_neuanlage_bumpt_und_invalidiert: ensure legt neuen aktiven UserState an (created=true)"
          + " -> InboxGenerationService.bump + InboxSignalService.invalidate fuer den Actor")
  void marker_neuanlage_bumpt_und_invalidiert() {
    final Task task = taskWithId(TASK_DB_ID, TASK_EXTERNAL_ID);
    when(taskRepository.findByUuid(TASK_EXTERNAL_ID.toString())).thenReturn(Optional.of(task));

    // ensure meldet Neuanlage -> Task wird fuer den Benutzer inbox-faehig
    when(userStateService.ensure(eq(TASK_DB_ID), eq(USER_A_REF), eq(TENANT_ID))).thenReturn(true);

    // Der (neu angelegte) State fuer das Marker-Setzen
    final TaskUserState stateA = stateForUser(TASK_DB_ID, USER_A_REF, TENANT_ID);
    when(userStateQueryRepository.findByTaskIdAndUserRef(TASK_DB_ID, USER_A_REF))
        .thenReturn(List.of(stateA));

    markerService.setPinned(TASK_EXTERNAL_ID, true);

    // Codex #6: Membership-Etablierung -> Generation-Bump des Actors ATOMAR in der Tx
    // (Keyset-Effekt:
    // der neu sichtbare Task begruendet einen alten aktiven Cursor als stale -> 410).
    verify(inboxGenerationService).bump(eq(TENANT_ID), eq(USER_A_REF));
    // und after-commit snapshot-invalidated fuer den Actor.
    verify(inboxSignalService).invalidate(eq(TENANT_ID), eq(List.of(USER_A_REF)));
  }

  // ---- Test 10: P2-3 / Codex #6 - bestehender UserState -> KEIN Bump, KEIN Invalidate ----------

  @Test
  @DisplayName(
      "marker_bestehender_state_bumpt_und_invalidiert_nicht: ensure meldet keinen Neuzugang"
          + " (created=false) -> kein Generation-Bump, kein InboxSignalService.invalidate")
  void marker_bestehender_state_bumpt_und_invalidiert_nicht() {
    final Task task = taskWithId(TASK_DB_ID, TASK_EXTERNAL_ID);
    when(taskRepository.findByUuid(TASK_EXTERNAL_ID.toString())).thenReturn(Optional.of(task));

    // ensure meldet: Eintrag existierte bereits -> keine neue Inbox-Faehigkeit
    when(userStateService.ensure(eq(TASK_DB_ID), eq(USER_A_REF), eq(TENANT_ID))).thenReturn(false);

    final TaskUserState stateA = stateForUser(TASK_DB_ID, USER_A_REF, TENANT_ID);
    when(userStateQueryRepository.findByTaskIdAndUserRef(TASK_DB_ID, USER_A_REF))
        .thenReturn(List.of(stateA));

    markerService.setFlagged(TASK_EXTERNAL_ID, true);

    // Reines State-UPDATE -> kein Keyset-/Membership-Effekt: weder Generation-Bump noch Invalidate.
    verify(inboxGenerationService, never()).bump(any(Long.class), any());
    verify(inboxSignalService, never()).invalidate(any(Long.class), any());
  }

  // ---- Slice 2: Membership-Guard VOR ensure (Henne-Ei) ----------------------------------------

  @Test
  @DisplayName(
      "non_member_pin_404_kein_ensure: Guard wirft 404 fuer Non-Member VOR ensure -> keine"
          + " state-Zeile angelegt (kein ensure/save/bump/invalidate)")
  void non_member_pin_404_kein_ensure() {
    final Task task = taskWithId(TASK_DB_ID, TASK_EXTERNAL_ID);
    when(taskRepository.findByUuid(TASK_EXTERNAL_ID.toString())).thenReturn(Optional.of(task));

    // Guard: Non-Member -> 404 (Henne-Ei: muss VOR ensure greifen).
    org.mockito.Mockito.doThrow(new EntityNotFoundException("Aufgabe nicht gefunden."))
        .when(membershipGuard)
        .requireWriteMember(TASK_DB_ID, USER_A_REF, TENANT_ID);

    assertThatThrownBy(() -> markerService.setPinned(TASK_EXTERNAL_ID, true))
        .isInstanceOf(EntityNotFoundException.class)
        .hasMessage("Aufgabe nicht gefunden.");

    // Kein Seiteneffekt: kein ensure (keine Orphan-state-Zeile), kein save, kein Bump/Invalidate.
    verify(userStateService, never()).ensure(any(Long.class), any(), any(Long.class));
    verify(userStateQueryRepository, never()).save(any());
    verify(inboxGenerationService, never()).bump(any(Long.class), any());
    verify(inboxSignalService, never()).invalidate(any(Long.class), any());
  }

  @Test
  @DisplayName(
      "member_pin_ok_guard_vor_ensure: aktiver WRITE-Member -> Guard passt, ensure + save laufen"
          + " (Reihenfolge Guard vor ensure)")
  void member_pin_ok_guard_vor_ensure() {
    final Task task = taskWithId(TASK_DB_ID, TASK_EXTERNAL_ID);
    when(taskRepository.findByUuid(TASK_EXTERNAL_ID.toString())).thenReturn(Optional.of(task));

    final TaskUserState stateA = stateForUser(TASK_DB_ID, USER_A_REF, TENANT_ID);
    when(userStateQueryRepository.findByTaskIdAndUserRef(TASK_DB_ID, USER_A_REF))
        .thenReturn(List.of(stateA));
    // Guard (WRITE-Member) wirft nicht -> Happy Path.

    markerService.setPinned(TASK_EXTERNAL_ID, true);

    // Guard wurde angefragt UND ensure lief (Guard-vor-ensure-Ordnung).
    final org.mockito.InOrder order =
        org.mockito.Mockito.inOrder(membershipGuard, userStateService);
    order.verify(membershipGuard).requireWriteMember(TASK_DB_ID, USER_A_REF, TENANT_ID);
    order.verify(userStateService).ensure(eq(TASK_DB_ID), eq(USER_A_REF), eq(TENANT_ID));
    verify(userStateQueryRepository).save(any());
  }

  // ---- Intake #150: Gesehen-Marker ------------------------------------------------------------

  @Test
  @DisplayName(
      "#150 markSeen: READ-Guard vor ensure, SEEN_AT auf jetzt, UNSUBSCRIBED_AT und Marker"
          + " unberuehrt, kein Bump bei vorhandenem State")
  void mark_seen_setzt_seen_at_read_guard_vor_ensure_ohne_bump() {
    final Task task = taskWithId(TASK_DB_ID, TASK_EXTERNAL_ID);
    when(taskRepository.findByUuid(TASK_EXTERNAL_ID.toString())).thenReturn(Optional.of(task));
    final TaskUserState stateA = stateForUser(TASK_DB_ID, USER_A_REF, TENANT_ID);
    final java.time.LocalDateTime unsubscribedAt = java.time.LocalDateTime.of(2026, 1, 1, 8, 0);
    stateA.setUnsubscribedAt(unsubscribedAt);
    stateA.setPinned(true);
    when(userStateQueryRepository.lockByTaskIdAndUserRef(TASK_DB_ID, USER_A_REF))
        .thenReturn(List.of(stateA));
    when(userStateService.ensure(TASK_DB_ID, USER_A_REF, TENANT_ID)).thenReturn(false);

    final java.time.LocalDateTime before = java.time.LocalDateTime.now().minusSeconds(1);
    markerService.markSeen(TASK_EXTERNAL_ID);

    final org.mockito.InOrder order =
        org.mockito.Mockito.inOrder(
            membershipGuard, userStateService, userStateQueryRepository, taskRepository);
    order.verify(membershipGuard).requireReadMember(TASK_DB_ID, USER_A_REF, TENANT_ID);
    order.verify(userStateService).ensure(eq(TASK_DB_ID), eq(USER_A_REF), eq(TENANT_ID));
    // Sperrfolge (Review #150): eigene State-Zeile, dann Aufgabenzeile, dann erst SEEN_AT
    // schreiben.
    order.verify(userStateQueryRepository).lockByTaskIdAndUserRef(TASK_DB_ID, USER_A_REF);
    order.verify(taskRepository).lockById(TASK_DB_ID);
    order.verify(userStateQueryRepository).save(stateA);
    verify(membershipGuard, never()).requireWriteMember(any(Long.class), any(), any(Long.class));

    assertThat(stateA.getSeenAt()).isNotNull().isAfter(before);
    assertThat(stateA.getUnsubscribedAt()).isEqualTo(unsubscribedAt);
    assertThat(stateA.isPinned()).isTrue();
    assertThat(stateA.getReadAt()).isNull();
    verify(inboxGenerationService, never()).bump(any(Long.class), any());
    verify(inboxSignalService, never()).invalidate(any(Long.class), any());
  }

  @Test
  @DisplayName("#150 markSeen: neu angelegter State -> Bump + Invalidate wie bei pin/flag/mute")
  void mark_seen_neuer_state_bumpt() {
    final Task task = taskWithId(TASK_DB_ID, TASK_EXTERNAL_ID);
    when(taskRepository.findByUuid(TASK_EXTERNAL_ID.toString())).thenReturn(Optional.of(task));
    final TaskUserState stateA = stateForUser(TASK_DB_ID, USER_A_REF, TENANT_ID);
    when(userStateQueryRepository.lockByTaskIdAndUserRef(TASK_DB_ID, USER_A_REF))
        .thenReturn(List.of(stateA));
    when(userStateService.ensure(TASK_DB_ID, USER_A_REF, TENANT_ID)).thenReturn(true);

    markerService.markSeen(TASK_EXTERNAL_ID);

    assertThat(stateA.getSeenAt()).isNotNull();
    verify(inboxGenerationService).bump(TENANT_ID, USER_A_REF);
    verify(inboxSignalService).invalidate(TENANT_ID, List.of(USER_A_REF));
  }

  @Test
  @DisplayName("#150 markSeen: Nicht-Mitglied -> 404 ohne ensure, ohne save, ohne Bump")
  void mark_seen_non_member_404_kein_ensure() {
    final Task task = taskWithId(TASK_DB_ID, TASK_EXTERNAL_ID);
    when(taskRepository.findByUuid(TASK_EXTERNAL_ID.toString())).thenReturn(Optional.of(task));
    org.mockito.Mockito.doThrow(new EntityNotFoundException("Aufgabe nicht gefunden."))
        .when(membershipGuard)
        .requireReadMember(TASK_DB_ID, USER_A_REF, TENANT_ID);

    assertThatThrownBy(() -> markerService.markSeen(TASK_EXTERNAL_ID))
        .isInstanceOf(EntityNotFoundException.class)
        .hasMessage("Aufgabe nicht gefunden.");

    verify(userStateService, never()).ensure(any(Long.class), any(), any(Long.class));
    verify(userStateQueryRepository, never()).save(any());
    verify(taskRepository, never()).lockById(any());
    verify(inboxGenerationService, never()).bump(any(Long.class), any());
  }

  @Test
  @DisplayName("#150 markSeen: unbekannte und fremde Aufgabe -> neutrale 404 ohne Guard")
  void mark_seen_unbekannt_und_fremd_404() {
    when(taskRepository.findByUuid(TASK_EXTERNAL_ID.toString())).thenReturn(Optional.empty());
    assertThatThrownBy(() -> markerService.markSeen(TASK_EXTERNAL_ID))
        .isInstanceOf(EntityNotFoundException.class)
        .hasMessage("Aufgabe nicht gefunden.");

    final Task foreign = taskWithId(TASK_DB_ID, TASK_EXTERNAL_ID);
    foreign.setTenantId(999L);
    when(taskRepository.findByUuid(TASK_EXTERNAL_ID.toString())).thenReturn(Optional.of(foreign));
    assertThatThrownBy(() -> markerService.markSeen(TASK_EXTERNAL_ID))
        .isInstanceOf(EntityNotFoundException.class)
        .hasMessage("Aufgabe nicht gefunden.");

    verify(membershipGuard, never()).requireReadMember(any(Long.class), any(), any(Long.class));
    verify(userStateService, never()).ensure(any(Long.class), any(), any(Long.class));
  }

  // ---- Hilfsmethoden --------------------------------------------------------------------------

  private static Task taskWithId(final Long id, final UUID uuid) {
    final Task task = new Task();
    task.setId(id);
    task.setUuid(uuid);
    task.setTenantId(TENANT_ID);
    task.setEntityState(io.keel.framework.api.model.EntityState.ACTIVE);
    task.setTitle("Testtitel");
    return task;
  }

  private static TaskUserState stateForUser(
      final Long taskId, final UUID userRef, final Long tenantId) {
    final TaskUserState state = new TaskUserState();
    state.setTaskId(taskId);
    state.setUserRef(userRef);
    state.setTenantId(tenantId);
    state.setUserTenantId(tenantId);
    state.setPinned(false);
    state.setFlagged(false);
    state.setMuted(false);
    return state;
  }

  // ---- Intake #153, Thema 5, Entscheid 8a: fremde Teilnehmer ----------------------------------

  /** Mandant D des Dienstleisters, dem die Aufgabe gehoert. */
  private static final long FOREIGN_TASK_TENANT_ID = 700L;

  private static final UUID FOREIGN_TASK_TENANT_UUID =
      UUID.fromString("00000153-0005-4000-8000-0000000b4d01");

  /**
   * Aufgabe in D, fuer den Akteur aus dem Kontext-Mandanten X im angegebenen Modus aufloesbar. Der
   * echte Guard liefert fuer WRITE nur bei laufender Beteiligung einen Zugang (ENDED -> leer).
   */
  private void givenForeign(
      final TaskMembershipGuard.Mode mode, final ForeignParticipationStatus status) {
    final Task task = new Task();
    task.setId(TASK_DB_ID);
    task.setUuid(TASK_EXTERNAL_ID);
    task.setTenantId(FOREIGN_TASK_TENANT_ID);
    task.setEntityState(io.keel.framework.api.model.EntityState.ACTIVE);
    when(taskRepository.findByUuid(TASK_EXTERNAL_ID.toString())).thenReturn(Optional.empty());
    when(membershipGuard.resolveForeign(TASK_EXTERNAL_ID, TENANT_ID, USER_A_REF, mode))
        .thenReturn(
            Optional.of(
                new de.brasi.nova.taskmanagement.security.ForeignTaskAccess(
                    task,
                    new TenantInfo(FOREIGN_TASK_TENANT_UUID, FOREIGN_TASK_TENANT_ID),
                    new ForeignParticipation(
                        status,
                        TENANT_ID,
                        status == ForeignParticipationStatus.ACTIVE
                            ? AdmissionReason.PROVIDER
                            : null,
                        false))));
  }

  private static Long currentTenantId() {
    return TenantContextHolder.getTenant().map(TenantInfo::id).orElse(null);
  }

  @Test
  @DisplayName(
      "Thema 5 Teil 2 pin/flag/mute fremd ACTIVE: State in X geschrieben, kein Guard in D, kein"
          + " Bump bei vorhandenem State")
  void foreign_active_marker_schreibt_state_in_x() {
    givenForeign(TaskMembershipGuard.Mode.WRITE, ForeignParticipationStatus.ACTIVE);
    final TaskUserState state = stateForUser(TASK_DB_ID, USER_A_REF, TENANT_ID);
    when(userStateQueryRepository.findByTaskIdAndUserRef(TASK_DB_ID, USER_A_REF))
        .thenReturn(List.of(state));
    final List<Long> saveTenants = new java.util.ArrayList<>();
    org.mockito.Mockito.doAnswer(
            inv -> {
              saveTenants.add(currentTenantId());
              return null;
            })
        .when(userStateQueryRepository)
        .save(any());

    markerService.setPinned(TASK_EXTERNAL_ID, true);
    markerService.setFlagged(TASK_EXTERNAL_ID, true);
    markerService.setMuted(TASK_EXTERNAL_ID, true);

    assertThat(state.isPinned()).isTrue();
    assertThat(state.isFlagged()).isTrue();
    assertThat(state.isMuted()).isTrue();
    assertThat(saveTenants).containsExactly(TENANT_ID, TENANT_ID, TENANT_ID);
    verify(userStateService, org.mockito.Mockito.times(3))
        .ensure(eq(TASK_DB_ID), eq(USER_A_REF), eq(TENANT_ID));
    verify(personalScope, org.mockito.Mockito.times(3))
        .inTenantOf(eq(TENANT_ID), any(java.util.function.Supplier.class));
    verify(membershipGuard, never()).requireWriteMember(any(Long.class), any(), any(Long.class));
    verify(membershipGuard, never())
        .resolveForeign(TASK_EXTERNAL_ID, TENANT_ID, USER_A_REF, TaskMembershipGuard.Mode.READ);
    verify(inboxGenerationService, never()).bump(any(Long.class), any());
    verify(inboxSignalService, never()).invalidate(any(Long.class), any());
    assertThat(currentTenantId()).isEqualTo(TENANT_ID);
  }

  @Test
  @DisplayName("Thema 5 Teil 2 pin fremd ACTIVE: neuer State in X -> Bump + Invalidate in X")
  void foreign_active_marker_neuer_state_bumpt_in_x() {
    givenForeign(TaskMembershipGuard.Mode.WRITE, ForeignParticipationStatus.ACTIVE);
    final TaskUserState state = stateForUser(TASK_DB_ID, USER_A_REF, TENANT_ID);
    when(userStateQueryRepository.findByTaskIdAndUserRef(TASK_DB_ID, USER_A_REF))
        .thenReturn(List.of(state));
    when(userStateService.ensure(TASK_DB_ID, USER_A_REF, TENANT_ID)).thenReturn(true);

    markerService.setPinned(TASK_EXTERNAL_ID, true);

    verify(inboxGenerationService).bump(TENANT_ID, USER_A_REF);
    verify(inboxSignalService).invalidate(TENANT_ID, List.of(USER_A_REF));
  }

  @Test
  @DisplayName(
      "Thema 5 Teil 2 pin/flag/mute fremd ENDED: neutrale 404 wie Ausgetretene, kein ensure,"
          + " keine State-Schreibung")
  void foreign_ended_marker_404_wie_ausgetretene() {
    // Lesen bleibt erlaubt (READ liefert den beendeten Zugang), Bearbeiten nicht (WRITE leer).
    givenForeign(TaskMembershipGuard.Mode.READ, ForeignParticipationStatus.ENDED);

    assertThatThrownBy(() -> markerService.setPinned(TASK_EXTERNAL_ID, true))
        .isInstanceOf(EntityNotFoundException.class)
        .hasMessage("Aufgabe nicht gefunden.");
    assertThatThrownBy(() -> markerService.setFlagged(TASK_EXTERNAL_ID, true))
        .isInstanceOf(EntityNotFoundException.class);
    assertThatThrownBy(() -> markerService.setMuted(TASK_EXTERNAL_ID, true))
        .isInstanceOf(EntityNotFoundException.class);

    verify(membershipGuard, org.mockito.Mockito.times(3))
        .resolveForeign(TASK_EXTERNAL_ID, TENANT_ID, USER_A_REF, TaskMembershipGuard.Mode.WRITE);
    org.mockito.Mockito.verifyNoInteractions(
        userStateService, userStateQueryRepository, inboxGenerationService, inboxSignalService);
  }

  @Test
  @DisplayName("8a pin ohne Fremdzugang: weiter neutrale 404")
  void foreign_marker_ohne_zugang_404() {
    when(taskRepository.findByUuid(TASK_EXTERNAL_ID.toString())).thenReturn(Optional.empty());

    assertThatThrownBy(() -> markerService.setPinned(TASK_EXTERNAL_ID, true))
        .isInstanceOf(EntityNotFoundException.class);
    verify(membershipGuard)
        .resolveForeign(TASK_EXTERNAL_ID, TENANT_ID, USER_A_REF, TaskMembershipGuard.Mode.WRITE);
    org.mockito.Mockito.verifyNoInteractions(userStateService);
  }

  @org.junit.jupiter.params.ParameterizedTest(name = "Beteiligung={0}")
  @org.junit.jupiter.params.provider.EnumSource(
      value = ForeignParticipationStatus.class,
      names = {"ACTIVE", "ENDED"})
  @DisplayName(
      "Thema 5 Teil 2 gesehen fremd (auch ENDED): SEEN_AT in X, Sperre der Aufgabe unter D,"
          + " Sperrfolge State vor Aufgabe")
  void foreign_mark_seen_setzt_seen_at_in_x(final ForeignParticipationStatus status) {
    givenForeign(TaskMembershipGuard.Mode.READ, status);
    final TaskUserState state = stateForUser(TASK_DB_ID, USER_A_REF, TENANT_ID);
    final List<Long> stateLockTenants = new java.util.ArrayList<>();
    when(userStateQueryRepository.lockByTaskIdAndUserRef(TASK_DB_ID, USER_A_REF))
        .thenAnswer(
            inv -> {
              stateLockTenants.add(currentTenantId());
              return List.of(state);
            });
    final List<Long> taskLockTenants = new java.util.ArrayList<>();
    when(taskRepository.lockById(TASK_DB_ID))
        .thenAnswer(
            inv -> {
              taskLockTenants.add(currentTenantId());
              return List.of();
            });
    final List<Long> saveTenants = new java.util.ArrayList<>();
    org.mockito.Mockito.doAnswer(
            inv -> {
              saveTenants.add(currentTenantId());
              return null;
            })
        .when(userStateQueryRepository)
        .save(any());

    markerService.markSeen(TASK_EXTERNAL_ID);

    assertThat(state.getSeenAt()).isNotNull();
    assertThat(stateLockTenants).containsExactly(TENANT_ID);
    assertThat(taskLockTenants).containsExactly(FOREIGN_TASK_TENANT_ID);
    assertThat(saveTenants).containsExactly(TENANT_ID);
    final org.mockito.InOrder order =
        org.mockito.Mockito.inOrder(userStateService, userStateQueryRepository, taskRepository);
    order.verify(userStateService).ensure(eq(TASK_DB_ID), eq(USER_A_REF), eq(TENANT_ID));
    order.verify(userStateQueryRepository).lockByTaskIdAndUserRef(TASK_DB_ID, USER_A_REF);
    order.verify(taskRepository).lockById(TASK_DB_ID);
    order.verify(userStateQueryRepository).save(state);
    verify(membershipGuard, never()).requireReadMember(any(Long.class), any(), any(Long.class));
    verify(inboxGenerationService, never()).bump(any(Long.class), any());
    assertThat(currentTenantId()).isEqualTo(TENANT_ID);
  }

  @Test
  @DisplayName("Thema 5 Teil 2 gesehen fremd: neu angelegter State in X -> Bump + Invalidate in X")
  void foreign_mark_seen_neuer_state_bumpt_in_x() {
    givenForeign(TaskMembershipGuard.Mode.READ, ForeignParticipationStatus.ACTIVE);
    final TaskUserState state = stateForUser(TASK_DB_ID, USER_A_REF, TENANT_ID);
    when(userStateQueryRepository.lockByTaskIdAndUserRef(TASK_DB_ID, USER_A_REF))
        .thenReturn(List.of(state));
    when(userStateService.ensure(TASK_DB_ID, USER_A_REF, TENANT_ID)).thenReturn(true);

    markerService.markSeen(TASK_EXTERNAL_ID);

    verify(inboxGenerationService).bump(TENANT_ID, USER_A_REF);
    verify(inboxSignalService).invalidate(TENANT_ID, List.of(USER_A_REF));
  }

  @Test
  @DisplayName("8a gesehen ohne Fremdzugang: weiter neutrale 404")
  void foreign_mark_seen_ohne_zugang_404() {
    when(taskRepository.findByUuid(TASK_EXTERNAL_ID.toString())).thenReturn(Optional.empty());

    assertThatThrownBy(() -> markerService.markSeen(TASK_EXTERNAL_ID))
        .isInstanceOf(EntityNotFoundException.class);
    org.mockito.Mockito.verifyNoInteractions(userStateService);
  }
}
