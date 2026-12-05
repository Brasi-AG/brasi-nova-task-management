package de.brasi.nova.taskmanagement.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import de.brasi.nova.taskmanagement.entity.Task;
import de.brasi.nova.taskmanagement.participant.AdmissionReason;
import de.brasi.nova.taskmanagement.participant.ForeignParticipation;
import de.brasi.nova.taskmanagement.participant.ForeignParticipationService;
import de.brasi.nova.taskmanagement.participant.ForeignParticipationStatus;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import de.brasi.nova.taskmanagement.repository.BaseTaskRepository;
import de.brasi.nova.taskmanagement.repository.TaskParticipantQueryRepository;
import de.brasi.nova.taskmanagement.security.TaskMembershipGuard.Mode;
import io.keel.framework.api.exception.EntityNotFoundException;
import io.keel.framework.api.model.EntityState;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Unit-Tests fuer {@link TaskMembershipGuard} (gemocktes Repository, kein DB, kein Web). Deckt die
 * reine Praedikatlogik des objekt-level Membership-Guards ab: aktiver WRITE-Member ist Read- und
 * Write-member; ausgetretener READ-Member darf lesen, aber nicht schreiben; Non-Member wird auf
 * beiden Pfaden mit {@link EntityNotFoundException} (HTTP 404, neutral) abgewiesen. Zusaetzlich der
 * fail-closed Tenant-Vertrag: weicht der uebergebene {@code tenant} vom gebundenen {@link
 * TenantContextHolder}-Mandanten ab, darf die Membership NICHT ausgewertet werden (404 bzw. {@code
 * false}), und das Repository wird nicht angefragt. Die konkrete {@code @NovaQuery}-SQL- Semantik
 * (PERSON, beide Tenant-Spalten, EXIT_KIND) wird separat per real-MSSQL-IT verifiziert; hier nur
 * die Guard-Service-Logik.
 */
class TaskMembershipGuardTest {

  private static final long TENANT_ID = 590L;
  private static final long OTHER_TENANT_ID = 591L;
  private static final Long TASK_ID = 4242L;
  private static final UUID ACTOR = UUID.fromString("00000059-000a-0059-0000-00000000059a");
  private static final UUID TENANT_UUID = UUID.fromString("00000000-0000-0000-0000-0000000000f0");

  private TaskParticipantQueryRepository participantQueryRepository;
  private TaskMembershipGuard guard;

  @BeforeEach
  void setUp() {
    participantQueryRepository = mock(TaskParticipantQueryRepository.class);
    guard = new TaskMembershipGuard(participantQueryRepository);
    // Kontext-Mandant == der in den Happy-Path-Tests uebergebene TENANT_ID.
    TenantContextHolder.setTenant(new TenantInfo(TENANT_UUID, TENANT_ID));
  }

  @AfterEach
  void tearDown() {
    TenantContextHolder.clear();
    RequestContextHolder.resetRequestAttributes();
  }

  @Test
  @DisplayName("aktiver WRITE-Member: requireWriteMember + requireReadMember passieren ohne Fehler")
  void aktiver_write_member_ok() {
    when(participantQueryRepository.existsWriteMember(TASK_ID, ACTOR)).thenReturn(true);
    when(participantQueryRepository.existsReadMember(TASK_ID, ACTOR)).thenReturn(true);

    assertThatCode(() -> guard.requireWriteMember(TASK_ID, ACTOR, TENANT_ID))
        .doesNotThrowAnyException();
    assertThatCode(() -> guard.requireReadMember(TASK_ID, ACTOR, TENANT_ID))
        .doesNotThrowAnyException();
  }

  @Test
  @DisplayName("ausgetretener READ-Member: requireReadMember ok, requireWriteMember -> 404")
  void ausgetretener_read_member_read_ok_write_404() {
    // Ex-Member: Zeile bleibt ACTIVE, nur EXIT_KIND gesetzt -> READ-Member true, WRITE-Member
    // false.
    when(participantQueryRepository.existsReadMember(TASK_ID, ACTOR)).thenReturn(true);
    when(participantQueryRepository.existsWriteMember(TASK_ID, ACTOR)).thenReturn(false);

    assertThatCode(() -> guard.requireReadMember(TASK_ID, ACTOR, TENANT_ID))
        .doesNotThrowAnyException();
    assertThatThrownBy(() -> guard.requireWriteMember(TASK_ID, ACTOR, TENANT_ID))
        .isInstanceOf(EntityNotFoundException.class);
  }

  @Test
  @DisplayName("Non-Member: requireReadMember UND requireWriteMember -> 404 (neutral)")
  void non_member_beide_404() {
    when(participantQueryRepository.existsReadMember(TASK_ID, ACTOR)).thenReturn(false);
    when(participantQueryRepository.existsWriteMember(TASK_ID, ACTOR)).thenReturn(false);

    assertThatThrownBy(() -> guard.requireReadMember(TASK_ID, ACTOR, TENANT_ID))
        .isInstanceOf(EntityNotFoundException.class);
    assertThatThrownBy(() -> guard.requireWriteMember(TASK_ID, ACTOR, TENANT_ID))
        .isInstanceOf(EntityNotFoundException.class);
  }

  @Test
  @DisplayName("isWriteMember spiegelt das WRITE-Member-Repo-Praedikat (true/false)")
  void is_write_member_true_false() {
    when(participantQueryRepository.existsWriteMember(TASK_ID, ACTOR)).thenReturn(true);
    assertThat(guard.isWriteMember(TASK_ID, ACTOR, TENANT_ID)).isTrue();

    when(participantQueryRepository.existsWriteMember(TASK_ID, ACTOR)).thenReturn(false);
    assertThat(guard.isWriteMember(TASK_ID, ACTOR, TENANT_ID)).isFalse();
  }

  @Test
  @DisplayName("tenant != Kontext-Mandant: requireRead/WriteMember -> 404, Repo NICHT angefragt")
  void tenant_weicht_vom_kontext_ab_require_methoden_404_ohne_repo() {
    // Kontext = TENANT_ID (setUp); uebergeben wird der FREMDE OTHER_TENANT_ID.
    assertThatThrownBy(() -> guard.requireReadMember(TASK_ID, ACTOR, OTHER_TENANT_ID))
        .isInstanceOf(EntityNotFoundException.class);
    assertThatThrownBy(() -> guard.requireWriteMember(TASK_ID, ACTOR, OTHER_TENANT_ID))
        .isInstanceOf(EntityNotFoundException.class);

    // Fail-closed VOR der Query: kein Membership-Lookup bei abweichendem Tenant.
    verifyNoInteractions(participantQueryRepository);
  }

  @Test
  @DisplayName("tenant != Kontext-Mandant: isWriteMember -> false, Repo NICHT angefragt")
  void tenant_weicht_vom_kontext_ab_is_write_member_false_ohne_repo() {
    assertThat(guard.isWriteMember(TASK_ID, ACTOR, OTHER_TENANT_ID)).isFalse();

    verifyNoInteractions(participantQueryRepository);
  }

  @Test
  @DisplayName("kein Mandanten-Kontext gebunden: alle Methoden fail-closed (404/false), kein Repo")
  void kein_kontext_fail_closed() {
    TenantContextHolder.clear();

    assertThatThrownBy(() -> guard.requireReadMember(TASK_ID, ACTOR, TENANT_ID))
        .isInstanceOf(EntityNotFoundException.class);
    assertThatThrownBy(() -> guard.requireWriteMember(TASK_ID, ACTOR, TENANT_ID))
        .isInstanceOf(EntityNotFoundException.class);
    assertThat(guard.isWriteMember(TASK_ID, ACTOR, TENANT_ID)).isFalse();

    verifyNoInteractions(participantQueryRepository);
  }

  @Test
  @DisplayName("Sentinel: Guard bleibt ungecacht - Aufrufe MIT gebundenem Request -> je Repo-Call")
  void guard_ist_ungecacht_auch_mit_gebundenem_request() {
    RequestContextHolder.setRequestAttributes(
        new ServletRequestAttributes(new MockHttpServletRequest()));
    when(participantQueryRepository.existsWriteMember(TASK_ID, ACTOR)).thenReturn(true);

    assertThat(guard.isWriteMember(TASK_ID, ACTOR, TENANT_ID)).isTrue();
    assertThat(guard.isWriteMember(TASK_ID, ACTOR, TENANT_ID)).isTrue();
    assertThatCode(() -> guard.requireWriteMember(TASK_ID, ACTOR, TENANT_ID))
        .doesNotThrowAnyException();
    assertThatCode(() -> guard.requireWriteMember(TASK_ID, ACTOR, TENANT_ID))
        .doesNotThrowAnyException();

    verify(participantQueryRepository, times(4)).existsWriteMember(TASK_ID, ACTOR);
  }

  @Test
  @DisplayName("tenant == Kontext-Mandant: normaler Pfad fragt das Repo wie bisher an")
  void tenant_gleich_kontext_normaler_pfad_ruft_repo() {
    when(participantQueryRepository.existsReadMember(TASK_ID, ACTOR)).thenReturn(true);
    when(participantQueryRepository.existsWriteMember(TASK_ID, ACTOR)).thenReturn(true);

    assertThatCode(() -> guard.requireReadMember(TASK_ID, ACTOR, TENANT_ID))
        .doesNotThrowAnyException();
    assertThatCode(() -> guard.requireWriteMember(TASK_ID, ACTOR, TENANT_ID))
        .doesNotThrowAnyException();
    assertThat(guard.isWriteMember(TASK_ID, ACTOR, TENANT_ID)).isTrue();

    verify(participantQueryRepository).existsReadMember(TASK_ID, ACTOR);
    verify(participantQueryRepository, never()).existsReadMember(TASK_ID, UUID.randomUUID());
  }

  // ---------------------------------------------------------------------------------------------
  // Fremde Teilnehmer (Intake #153, Thema 5): resolveForeign / isForeignWriteMember.
  // Kontext-Mandant X = TENANT_ID (setUp), Aufgabe liegt im Mandanten D = FOREIGN_TASK_TENANT_ID.
  // ---------------------------------------------------------------------------------------------

  private static final long FOREIGN_TASK_TENANT_ID = 800L;
  private static final UUID FOREIGN_TASK_TENANT_UUID =
      UUID.fromString("00000000-0000-0000-0000-000000000800");
  private static final UUID TASK_UUID = UUID.fromString("00000153-0005-0000-0000-000000000001");

  private BaseTaskRepository taskRepository;
  private ForeignParticipationService foreignParticipationService;
  private FirmReadRepository firmReadRepository;

  private TaskMembershipGuard foreignGuard() {
    taskRepository = mock(BaseTaskRepository.class);
    foreignParticipationService = mock(ForeignParticipationService.class);
    firmReadRepository = mock(FirmReadRepository.class);
    when(firmReadRepository.findUuidByTenantId(FOREIGN_TASK_TENANT_ID))
        .thenReturn(Optional.of(FOREIGN_TASK_TENANT_UUID));
    return new TaskMembershipGuard(
        participantQueryRepository,
        taskRepository,
        foreignParticipationService,
        firmReadRepository);
  }

  private Task givenTask(final long tenantId, final EntityState state) {
    final Task task = new Task();
    task.setId(TASK_ID);
    task.setUuid(TASK_UUID);
    task.setTenantId(tenantId);
    task.setEntityState(state);
    when(taskRepository.findByUuid(TASK_UUID.toString())).thenReturn(Optional.of(task));
    return task;
  }

  private void givenParticipation(final ForeignParticipation participation) {
    when(foreignParticipationService.check(TASK_ID, FOREIGN_TASK_TENANT_ID, ACTOR, TENANT_ID))
        .thenReturn(participation);
  }

  private static ForeignParticipation active(final long firm, final boolean exited) {
    return new ForeignParticipation(
        ForeignParticipationStatus.ACTIVE, firm, AdmissionReason.PROVIDER, exited);
  }

  private static ForeignParticipation ended(final long firm) {
    return new ForeignParticipation(ForeignParticipationStatus.ENDED, firm, null, false);
  }

  @Test
  @DisplayName("fremd ACTIVE + WRITE: Zugang mit Aufgabe und Mandant D")
  void resolve_foreign_active_write_present() {
    final TaskMembershipGuard guard = foreignGuard();
    final Task task = givenTask(FOREIGN_TASK_TENANT_ID, EntityState.ACTIVE);
    givenParticipation(active(TENANT_ID, false));

    final Optional<ForeignTaskAccess> access =
        guard.resolveForeign(TASK_UUID, TENANT_ID, ACTOR, Mode.WRITE);

    assertThat(access).isPresent();
    assertThat(access.get().task()).isSameAs(task);
    assertThat(access.get().taskTenant().id()).isEqualTo(FOREIGN_TASK_TENANT_ID);
    assertThat(access.get().taskTenant().uuid()).isEqualTo(FOREIGN_TASK_TENANT_UUID);
    assertThat(access.get().taskTenantId()).isEqualTo(FOREIGN_TASK_TENANT_ID);
    assertThat(access.get().ended()).isFalse();
    // Kontext X bleibt nach der Aufloesung gebunden.
    assertThat(TenantContextHolder.getTenant().map(TenantInfo::id)).contains(TENANT_ID);
  }

  @Test
  @DisplayName("fremd ENDED: READ liefert Zugang (ended), WRITE leer")
  void resolve_foreign_ended_read_present_write_empty() {
    final TaskMembershipGuard guard = foreignGuard();
    givenTask(FOREIGN_TASK_TENANT_ID, EntityState.ACTIVE);
    givenParticipation(ended(TENANT_ID));

    final Optional<ForeignTaskAccess> read =
        guard.resolveForeign(TASK_UUID, TENANT_ID, ACTOR, Mode.READ);
    assertThat(read).isPresent();
    assertThat(read.get().ended()).isTrue();
    assertThat(guard.resolveForeign(TASK_UUID, TENANT_ID, ACTOR, Mode.WRITE)).isEmpty();
  }

  @Test
  @DisplayName("fremd ausgetreten: WRITE leer, READ liefert Zugang")
  void resolve_foreign_exited_write_empty_read_present() {
    final TaskMembershipGuard guard = foreignGuard();
    givenTask(FOREIGN_TASK_TENANT_ID, EntityState.ACTIVE);
    givenParticipation(active(TENANT_ID, true));

    assertThat(guard.resolveForeign(TASK_UUID, TENANT_ID, ACTOR, Mode.WRITE)).isEmpty();
    assertThat(guard.resolveForeign(TASK_UUID, TENANT_ID, ACTOR, Mode.READ)).isPresent();
  }

  @Test
  @DisplayName("Firma der Beteiligung != Kontext-Mandant: leer (kein Zugang aus Mandant Y)")
  void resolve_foreign_firm_differs_from_context_empty() {
    final TaskMembershipGuard guard = foreignGuard();
    givenTask(FOREIGN_TASK_TENANT_ID, EntityState.ACTIVE);
    givenParticipation(active(OTHER_TENANT_ID, false));

    assertThat(guard.resolveForeign(TASK_UUID, TENANT_ID, ACTOR, Mode.READ)).isEmpty();
    assertThat(guard.resolveForeign(TASK_UUID, TENANT_ID, ACTOR, Mode.WRITE)).isEmpty();
  }

  @Test
  @DisplayName("keine fremde Beteiligung (NONE): leer")
  void resolve_foreign_none_empty() {
    final TaskMembershipGuard guard = foreignGuard();
    givenTask(FOREIGN_TASK_TENANT_ID, EntityState.ACTIVE);
    givenParticipation(ForeignParticipation.none());

    assertThat(guard.resolveForeign(TASK_UUID, TENANT_ID, ACTOR, Mode.READ)).isEmpty();
  }

  @Test
  @DisplayName("deaktivierte Aufgabe: leer, check nicht aufgerufen")
  void resolve_foreign_deactivated_task_empty() {
    final TaskMembershipGuard guard = foreignGuard();
    givenTask(FOREIGN_TASK_TENANT_ID, EntityState.DEACTIVE);

    assertThat(guard.resolveForeign(TASK_UUID, TENANT_ID, ACTOR, Mode.READ)).isEmpty();
    verify(foreignParticipationService, never()).check(anyLong(), anyLong(), any(), anyLong());
  }

  @Test
  @DisplayName("Aufgabe im Kontext-Mandanten: leer, check nicht aufgerufen")
  void resolve_foreign_task_in_context_tenant_empty() {
    final TaskMembershipGuard guard = foreignGuard();
    givenTask(TENANT_ID, EntityState.ACTIVE);

    assertThat(guard.resolveForeign(TASK_UUID, TENANT_ID, ACTOR, Mode.READ)).isEmpty();
    verify(foreignParticipationService, never()).check(anyLong(), anyLong(), any(), anyLong());
  }

  @Test
  @DisplayName("Aufgabe nicht gefunden: leer")
  void resolve_foreign_task_missing_empty() {
    final TaskMembershipGuard guard = foreignGuard();
    when(taskRepository.findByUuid(TASK_UUID.toString())).thenReturn(Optional.empty());

    assertThat(guard.resolveForeign(TASK_UUID, TENANT_ID, ACTOR, Mode.READ)).isEmpty();
    verify(foreignParticipationService, never()).check(anyLong(), anyLong(), any(), anyLong());
  }

  @Test
  @DisplayName("UUID des Mandanten D fehlt: leer")
  void resolve_foreign_task_tenant_uuid_missing_empty() {
    final TaskMembershipGuard guard = foreignGuard();
    givenTask(FOREIGN_TASK_TENANT_ID, EntityState.ACTIVE);
    givenParticipation(active(TENANT_ID, false));
    when(firmReadRepository.findUuidByTenantId(FOREIGN_TASK_TENANT_ID))
        .thenReturn(Optional.empty());

    assertThat(guard.resolveForeign(TASK_UUID, TENANT_ID, ACTOR, Mode.WRITE)).isEmpty();
  }

  @Test
  @DisplayName("contextTenantId != gebundener Kontext-Mandant: leer, keine Abfrage")
  void resolve_foreign_context_tenant_mismatch_empty() {
    final TaskMembershipGuard guard = foreignGuard();

    assertThat(guard.resolveForeign(TASK_UUID, OTHER_TENANT_ID, ACTOR, Mode.READ)).isEmpty();
    verifyNoInteractions(taskRepository, foreignParticipationService);
  }

  @Test
  @DisplayName("alter Konstruktor ohne Fremd-Abhaengigkeiten: resolveForeign leer, isForeign false")
  void old_constructor_foreign_disabled() {
    assertThat(guard.resolveForeign(TASK_UUID, TENANT_ID, ACTOR, Mode.READ)).isEmpty();
    assertThat(guard.isForeignWriteMember(TASK_ID, FOREIGN_TASK_TENANT_ID, ACTOR)).isFalse();
    verifyNoInteractions(participantQueryRepository);
  }

  @Test
  @DisplayName("isForeignWriteMember: ACTIVE mit Firma == Kontext true; ENDED/ausgetreten false")
  void is_foreign_write_member_active_vs_ended() {
    final TaskMembershipGuard guard = foreignGuard();

    givenParticipation(active(TENANT_ID, false));
    assertThat(guard.isForeignWriteMember(TASK_ID, FOREIGN_TASK_TENANT_ID, ACTOR)).isTrue();

    givenParticipation(ended(TENANT_ID));
    assertThat(guard.isForeignWriteMember(TASK_ID, FOREIGN_TASK_TENANT_ID, ACTOR)).isFalse();

    givenParticipation(active(TENANT_ID, true));
    assertThat(guard.isForeignWriteMember(TASK_ID, FOREIGN_TASK_TENANT_ID, ACTOR)).isFalse();
  }

  @Test
  @DisplayName("isForeignWriteMember: Firma != Kontext false")
  void is_foreign_write_member_firm_differs_false() {
    final TaskMembershipGuard guard = foreignGuard();
    givenParticipation(active(OTHER_TENANT_ID, false));

    assertThat(guard.isForeignWriteMember(TASK_ID, FOREIGN_TASK_TENANT_ID, ACTOR)).isFalse();
  }

  @Test
  @DisplayName("isForeignWriteMember: Aufgabe im Kontext-Mandanten oder kein Kontext -> false")
  void is_foreign_write_member_same_tenant_or_no_context_false() {
    final TaskMembershipGuard guard = foreignGuard();

    assertThat(guard.isForeignWriteMember(TASK_ID, TENANT_ID, ACTOR)).isFalse();
    TenantContextHolder.clear();
    assertThat(guard.isForeignWriteMember(TASK_ID, FOREIGN_TASK_TENANT_ID, ACTOR)).isFalse();

    verifyNoInteractions(foreignParticipationService);
  }

  @Test
  @DisplayName(
      "Zeilen in X und Y: Kontext X fragt die Beteiligung der Firma X ab und ist praesent, Kontext Y"
          + " nur mit der Zeile der Firma Y")
  void resolve_foreign_asks_only_the_context_firm() {
    final TaskMembershipGuard guard = foreignGuard();
    givenTask(FOREIGN_TASK_TENANT_ID, EntityState.ACTIVE);
    // Ueber alle Firmen gewaehlt waere die staerkere Beteiligung in Y; die Firmenvariante liefert
    // je Firma die eigene Zeile.
    when(foreignParticipationService.check(TASK_ID, FOREIGN_TASK_TENANT_ID, ACTOR))
        .thenReturn(active(OTHER_TENANT_ID, false));
    givenParticipation(active(TENANT_ID, true));
    when(foreignParticipationService.check(
            TASK_ID, FOREIGN_TASK_TENANT_ID, ACTOR, OTHER_TENANT_ID))
        .thenReturn(active(OTHER_TENANT_ID, false));

    final Optional<ForeignTaskAccess> contextX =
        guard.resolveForeign(TASK_UUID, TENANT_ID, ACTOR, Mode.READ);
    assertThat(contextX).isPresent();
    assertThat(contextX.get().ended()).isFalse();
    assertThat(guard.resolveForeign(TASK_UUID, TENANT_ID, ACTOR, Mode.WRITE))
        .as("in X ausgetreten: Bearbeiten nicht, trotz staerkerer Zeile in Y")
        .isEmpty();
    verify(foreignParticipationService, times(2))
        .check(TASK_ID, FOREIGN_TASK_TENANT_ID, ACTOR, TENANT_ID);

    TenantContextHolder.setTenant(new TenantInfo(TENANT_UUID, OTHER_TENANT_ID));
    assertThat(guard.resolveForeign(TASK_UUID, OTHER_TENANT_ID, ACTOR, Mode.WRITE)).isPresent();
    verify(foreignParticipationService)
        .check(TASK_ID, FOREIGN_TASK_TENANT_ID, ACTOR, OTHER_TENANT_ID);
    verify(foreignParticipationService, never()).check(TASK_ID, FOREIGN_TASK_TENANT_ID, ACTOR);
  }

  @Test
  @DisplayName("isForeignWriteMember fragt die Beteiligung der Firma des Kontext-Mandanten ab")
  void is_foreign_write_member_asks_only_the_context_firm() {
    final TaskMembershipGuard guard = foreignGuard();
    when(foreignParticipationService.check(TASK_ID, FOREIGN_TASK_TENANT_ID, ACTOR))
        .thenReturn(active(OTHER_TENANT_ID, false));
    givenParticipation(active(TENANT_ID, false));

    final boolean member = guard.isForeignWriteMember(TASK_ID, FOREIGN_TASK_TENANT_ID, ACTOR);

    assertThat(member).isTrue();
    verify(foreignParticipationService, never()).check(TASK_ID, FOREIGN_TASK_TENANT_ID, ACTOR);
  }
}
