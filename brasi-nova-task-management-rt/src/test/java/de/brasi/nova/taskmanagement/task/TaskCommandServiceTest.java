package de.brasi.nova.taskmanagement.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import de.brasi.nova.taskmanagement.comment.MentionRecipientService;
import de.brasi.nova.taskmanagement.comment.MentionRecipients;
import de.brasi.nova.taskmanagement.entity.Task;
import de.brasi.nova.taskmanagement.entity.TaskParticipant;
import de.brasi.nova.taskmanagement.entity.TaskTagAssignment;
import de.brasi.nova.taskmanagement.entity.TaskUserState;
import de.brasi.nova.taskmanagement.entity.dictionary.code.NotificationSeverityCodes;
import de.brasi.nova.taskmanagement.entity.dictionary.code.NotificationTypeCodes;
import de.brasi.nova.taskmanagement.entity.dictionary.code.TaskDirectionCodes;
import de.brasi.nova.taskmanagement.entity.dictionary.code.TaskPriorityCodes;
import de.brasi.nova.taskmanagement.entity.dictionary.code.TaskStatusCodes;
import de.brasi.nova.taskmanagement.entity.enums.ExitKind;
import de.brasi.nova.taskmanagement.inbox.InboxSignalService;
import de.brasi.nova.taskmanagement.notification.ForeignRecipients;
import de.brasi.nova.taskmanagement.notification.NotificationMuteFilter;
import de.brasi.nova.taskmanagement.notification.NotificationService;
import de.brasi.nova.taskmanagement.participant.InboxGenerationService;
import de.brasi.nova.taskmanagement.participant.UserStateService;
import de.brasi.nova.taskmanagement.refentity.User;
import de.brasi.nova.taskmanagement.refentity.UserReadRepository;
import de.brasi.nova.taskmanagement.repository.BaseTaskParticipantRepository;
import de.brasi.nova.taskmanagement.repository.BaseTaskRepository;
import de.brasi.nova.taskmanagement.repository.TaskParticipantQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskTagAssignmentQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskTagRepository;
import de.brasi.nova.taskmanagement.repository.TaskUserStateQueryRepository;
import de.brasi.nova.taskmanagement.resolver.DictionaryCodeResolver;
import de.brasi.nova.taskmanagement.resolver.DictionaryResolverException;
import de.brasi.nova.taskmanagement.security.CurrentActor;
import de.brasi.nova.taskmanagement.security.TaskMembershipGuard;
import de.brasi.nova.taskmanagement.tag.TagVisibilityPolicy;
import de.brasi.nova.taskmanagement.task.model.TaskCreateInput;
import de.brasi.nova.taskmanagement.task.model.TaskPatchInput;
import de.brasi.nova.taskmanagement.task.model.TaskSourceInput;
import io.keel.framework.api.exception.EntityNotFoundException;
import io.keel.framework.api.model.EntityState;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import io.keel.framework.api.security.user.AuthUser;
import io.keel.framework.api.security.user.UserAccessor;
import io.keel.framework.api.service.model.PatchValue;
import io.keel.framework.api.validation.EntityValidationException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

/**
 * Unit-Tests fuer {@link TaskCommandService} (gemockt, kein DB-Zugriff).
 *
 * <p>TDD-Rationale: beweist die drei Kern-Invarianten:
 *
 * <ol>
 *   <li>Anlage erzwingt CUSTOMER_INTERNAL als Direction (serverseitig)
 *   <li>Creator-Participant und UserState werden in DERSELBEN Tx angelegt
 *   <li>snapshot-invalidated Signal wird nach Commit via After-Commit-Seam registriert
 * </ol>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskCommandServiceTest {

  private static final long TENANT_ID = 500L;
  private static final UUID TENANT_UUID = UUID.randomUUID();
  private static final UUID USER_REF = UUID.randomUUID();

  private static final long DIRECTION_ID_CUSTOMER_INTERNAL = 301L;
  private static final long STATUS_ID_OPEN = 101L;
  private static final long STATUS_ID_DONE = 102L;
  private static final long STATUS_ID_CANCELLED = 103L;
  private static final long PRIORITY_ID_LOW = 201L;
  private static final long PRIORITY_ID_NORMAL = 202L;
  private static final long PRIORITY_ID_HIGH = 203L;
  private static final long PRIORITY_ID_URGENT = 204L;

  @Mock private BaseTaskRepository taskRepository;
  @Mock private BaseTaskParticipantRepository participantRepository;
  @Mock private TaskParticipantQueryRepository participantQueryRepository;
  @Mock private TaskUserStateQueryRepository userStateQueryRepository;
  @Mock private DictionaryCodeResolver resolver;
  @Mock private UserAccessor userAccessor;
  @Mock private UserStateService userStateService;
  @Mock private TaskHistoryService historyService;
  @Mock private InboxSignalService inboxSignalService;
  @Mock private TaskTagRepository tagRepository;
  @Mock private TaskTagAssignmentQueryRepository tagAssignmentQueryRepository;
  @Mock private UserReadRepository userReadRepository;
  @Mock private NotificationService notificationService;
  @Mock private InboxGenerationService inboxGenerationService;
  @Mock private TaskMembershipGuard membershipGuard;
  @Mock private TaskSourceRegistry sourceRegistry;
  @Mock private MentionRecipientService mentionRecipientService;
  @Mock private TagVisibilityPolicy tagVisibilityPolicy;

  private TaskCommandService service;

  @BeforeEach
  void setUp() {
    service =
        new TaskCommandService(
            taskRepository,
            participantRepository,
            participantQueryRepository,
            userStateQueryRepository,
            resolver,
            userAccessor,
            userStateService,
            historyService,
            inboxSignalService,
            tagRepository,
            tagAssignmentQueryRepository,
            userReadRepository,
            notificationService,
            inboxGenerationService,
            membershipGuard,
            sourceRegistry,
            new NotificationMuteFilter(userStateQueryRepository),
            mentionRecipientService,
            tagVisibilityPolicy,
            personalScopeForTest(),
            foreignRecipientReader);

    when(tagVisibilityPolicy.scoped()).thenReturn(tagVisibilityPolicy);
    // Verbund-Tags (Intake #153, Thema 4): globale Tags sind wie in der echten Policy immer
    // waehlbar und sichtbar; Verbund-Eigentuemer stubbt der jeweilige Test.
    when(tagVisibilityPolicy.isSelectable(eq(TagVisibilityPolicy.GLOBAL_OWNER), anyLong()))
        .thenReturn(true);
    when(tagVisibilityPolicy.isAssignmentVisible(
            eq(TagVisibilityPolicy.GLOBAL_OWNER), anyLong(), anyLong(), anyLong()))
        .thenReturn(true);

    // CurrentActor: Mandant + Benutzer
    final TenantInfo tenant = new TenantInfo(TENANT_UUID, TENANT_ID);
    final AuthUser user = new AuthUser(USER_REF, "test@brasi.de");
    when(userAccessor.requireCurrentUser()).thenReturn(user);

    // TenantContextHolder setzen fuer CurrentActor.require
    io.keel.framework.api.security.tenant.TenantContextHolder.setTenant(tenant);

    // Dictionary-Resolver: minimale Stubs
    when(resolver.resolveTaskDirection(TaskDirectionCodes.CUSTOMER_INTERNAL))
        .thenReturn(DIRECTION_ID_CUSTOMER_INTERNAL);
    when(resolver.resolveTaskStatus(TaskStatusCodes.OPEN)).thenReturn(STATUS_ID_OPEN);
    when(resolver.resolveTaskStatus(TaskStatusCodes.DONE)).thenReturn(STATUS_ID_DONE);
    when(resolver.resolveTaskStatus(TaskStatusCodes.CANCELLED)).thenReturn(STATUS_ID_CANCELLED);
    when(resolver.resolveTaskStatusDone()).thenReturn(STATUS_ID_DONE);
    when(resolver.resolveTaskStatusCancelled()).thenReturn(STATUS_ID_CANCELLED);
    when(resolver.resolveTaskPriority(TaskPriorityCodes.NORMAL)).thenReturn(PRIORITY_ID_NORMAL);

    // Codex #6: Der Service bumpt Multi-Ref-Mengen jetzt ueber den zentralen Helfer bumpSorted;
    // dieser
    // delegiert produktiv je Ref (sortiert) an bump. Der gemockte Helfer an denselben Mock
    // delegieren,
    // damit die bestehenden je-Ref bump(..)-Verifikationen (WELCHE Refs, times/never) unveraendert
    // gueltig bleiben - sie pruefen die fachliche Ref-Menge, nicht die Aufruf-Form.
    org.mockito.Mockito.doAnswer(
            inv -> {
              final long t = inv.getArgument(0);
              final java.util.Collection<UUID> c = inv.getArgument(1);
              if (c != null) {
                c.stream().sorted().forEach(r -> inboxGenerationService.bump(t, r));
              }
              return null;
            })
        .when(inboxGenerationService)
        .bumpSorted(anyLong(), any());
  }

  @org.junit.jupiter.api.AfterEach
  void tearDown() {
    io.keel.framework.api.security.tenant.TenantContextHolder.clear();
    // TransactionSynchronization-Registry aufraeuemen
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.clearSynchronization();
    }
  }

  // ---- Test 1: Direction=CUSTOMER_INTERNAL erzwingen -------------------------------------------

  @Test
  void sourceIsVerifiedBeforeAnyMutationAndPersistedWithTask() {
    final UUID sourceRef = UUID.randomUUID();
    final TaskSourceInput source = new TaskSourceInput("application", "customer", sourceRef);
    when(taskRepository.save(any(Task.class)))
        .thenAnswer(
            inv -> {
              final Task task = inv.getArgument(0);
              task.setId(42L);
              task.setUuid(UUID.randomUUID());
              return task;
            });

    service.create(
        new TaskCreateInput("Titel", null, null, null, null, null, null, null, null, source));

    final org.mockito.InOrder order = org.mockito.Mockito.inOrder(sourceRegistry, taskRepository);
    order.verify(sourceRegistry).requireReadable(eq(source), any(CurrentActor.class));
    order.verify(taskRepository).save(any(Task.class));
    final ArgumentCaptor<Task> captor = ArgumentCaptor.forClass(Task.class);
    verify(taskRepository).save(captor.capture());
    assertThat(captor.getValue().getSourceModule()).isEqualTo("application");
    assertThat(captor.getValue().getSourceEntityType()).isEqualTo("customer");
    assertThat(captor.getValue().getSourceEntityRef()).isEqualTo(sourceRef);
  }

  @Test
  void deniedSourceNeverCreatesTaskParticipantOrState() {
    final TaskSourceInput source =
        new TaskSourceInput("application", "customer", UUID.randomUUID());
    org.mockito.Mockito.doThrow(new EntityNotFoundException("Quelle nicht gefunden."))
        .when(sourceRegistry)
        .requireReadable(eq(source), any(CurrentActor.class));

    assertThatThrownBy(
            () ->
                service.create(
                    new TaskCreateInput(
                        "Titel", null, null, null, null, null, null, null, null, source)))
        .isInstanceOf(EntityNotFoundException.class);

    verify(taskRepository, never()).save(any(Task.class));
    verify(participantRepository, never()).save(any(TaskParticipant.class));
    verify(userStateService, never()).ensure(anyLong(), any(), anyLong());
  }

  @Test
  void unavailableSourceNeverCreatesTaskParticipantOrState() {
    final TaskSourceInput source = new TaskSourceInput("fixture", "item", UUID.randomUUID());
    org.mockito.Mockito.doThrow(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE))
        .when(sourceRegistry)
        .requireReadable(eq(source), any(CurrentActor.class));

    assertThatThrownBy(
            () ->
                service.create(
                    new TaskCreateInput(
                        "Titel", null, null, null, null, null, null, null, null, source)))
        .isInstanceOf(ResponseStatusException.class);

    verify(taskRepository, never()).save(any(Task.class));
    verify(participantRepository, never()).save(any(TaskParticipant.class));
    verify(userStateService, never()).ensure(anyLong(), any(), anyLong());
  }

  @Test
  @DisplayName("anlage_erzwingt_customer_internal: Direction-ID wird auf CUSTOMER_INTERNAL gesetzt")
  void anlage_erzwingt_customer_internal() {
    // Arrange: save gibt eine Task mit ID zurueck
    final Task savedTask = taskWithId(42L, UUID.randomUUID());
    when(taskRepository.save(any(Task.class))).thenReturn(savedTask);

    // Act
    service.create(
        new TaskCreateInput("Testtitel", null, null, null, null, null, null, null, null));

    // Assert: gespeicherte Task hat DIRECTION_ID = CUSTOMER_INTERNAL
    final ArgumentCaptor<Task> captor = ArgumentCaptor.forClass(Task.class);
    verify(taskRepository).save(captor.capture());
    assertThat(captor.getValue().getDirectionId())
        .as("DIRECTION_ID muss CUSTOMER_INTERNAL (%d) sein", DIRECTION_ID_CUSTOMER_INTERNAL)
        .isEqualTo(DIRECTION_ID_CUSTOMER_INTERNAL);

    // Auch: resolver.resolveTaskDirection wurde mit CUSTOMER_INTERNAL aufgerufen
    verify(resolver).resolveTaskDirection(TaskDirectionCodes.CUSTOMER_INTERNAL);
  }

  // ---- Test 2: Creator-Participant + UserState in DERSELBEN Tx anlegen -------------------------

  @Test
  @DisplayName(
      "anlage_legt_creator_participant_und_userstate: TaskParticipant(CREATOR+ASSIGNEE)"
          + " + UserStateService.ensure in gleicher Tx")
  void anlage_legt_creator_participant_und_userstate() {
    final Long taskId = 77L;
    final UUID taskUuid = UUID.randomUUID();
    when(taskRepository.save(any(Task.class))).thenReturn(taskWithId(taskId, taskUuid));

    service.create(
        new TaskCreateInput("Testtitel", null, null, null, null, null, null, null, null));

    // TaskParticipant: CREATOR_FLAG=1, ASSIGNEE_FLAG=1, PARTICIPANT_REF=USER_REF
    final ArgumentCaptor<TaskParticipant> pCaptor = ArgumentCaptor.forClass(TaskParticipant.class);
    verify(participantRepository).save(pCaptor.capture());
    final TaskParticipant p = pCaptor.getValue();
    assertThat(p.isCreatorFlag()).as("CREATOR_FLAG muss true sein").isTrue();
    assertThat(p.isAssigneeFlag()).as("ASSIGNEE_FLAG muss true sein").isTrue();
    assertThat(p.getParticipantRef()).as("PARTICIPANT_REF muss USER_REF sein").isEqualTo(USER_REF);
    assertThat(p.getTaskId()).as("TASK_ID muss die gespeicherte Task-ID sein").isEqualTo(taskId);

    // UserStateService.ensure wird in DERSELBEN Tx (vor Commit) aufgerufen
    verify(userStateService).ensure(eq(taskId), eq(USER_REF), eq(TENANT_ID));
  }

  // ---- Test 3: snapshot-invalidated nach Commit (After-Commit-Seam) ----------------------------

  @Test
  @DisplayName(
      "mutation_ruft_snapshot_invalidate_after_commit: InboxSignalService.invalidate"
          + " wird nach Commit-Hook registriert")
  void mutation_ruft_snapshot_invalidate_after_commit() {
    // Transaktions-Synchronisation aktivieren (simuliert aktive Tx)
    TransactionSynchronizationManager.initSynchronization();

    try {
      final Task savedTask = taskWithId(10L, UUID.randomUUID());
      when(taskRepository.save(any(Task.class))).thenReturn(savedTask);

      service.create(
          new TaskCreateInput(
              "Invalidierungstest", null, null, null, null, null, null, null, null));

      // InboxSignalService.invalidate wurde mit tenantId + [USER_REF] aufgerufen
      @SuppressWarnings("unchecked")
      final ArgumentCaptor<Collection<UUID>> refsCaptor = ArgumentCaptor.forClass(Collection.class);
      verify(inboxSignalService).invalidate(eq(TENANT_ID), refsCaptor.capture());

      assertThat(refsCaptor.getValue())
          .as("invalidate muss USER_REF des Creators enthalten")
          .contains(USER_REF);

      // InboxSignalService selbst registriert den After-Commit-Hook intern via
      // TransactionSynchronizationManager.registerSynchronization; kein weiterer Beweis noetig,
      // da InboxSignalService bereits in InboxSignalServiceTest getestet wird.
    } finally {
      TransactionSynchronizationManager.clearSynchronization();
    }
  }

  // ---- BE-4: Create-Enrichment (assignees/tagIds/marker, All-or-Nothing) -----------------------

  @Test
  @DisplayName(
      "create_mit_assignee_legt_participant_ensure_notify_bump_an: Nicht-Creator-Assignee ->"
          + " Participant(ASSIGNEE)+ensure+ASSIGN-Notify+Bump; Creator+Assignee invalidiert")
  void create_mit_assignee_legt_participant_ensure_notify_bump_an() {
    final Long taskId = 70L;
    final UUID assigneeRef = UUID.randomUUID();
    when(taskRepository.save(any(Task.class))).thenReturn(taskWithId(taskId, UUID.randomUUID()));

    final User activeAssignee = org.mockito.Mockito.mock(User.class);
    when(activeAssignee.getUuid()).thenReturn(assigneeRef);
    when(userReadRepository.findActiveByUuids(Set.of(assigneeRef)))
        .thenReturn(List.of(activeAssignee));

    service.create(
        new TaskCreateInput(
            "Titel", null, null, null, null, List.of(assigneeRef), null, null, null));

    // Zwei Participant-Rows: Creator (CREATOR_FLAG) + Assignee (ASSIGNEE_FLAG, nicht Creator)
    final ArgumentCaptor<TaskParticipant> pc = ArgumentCaptor.forClass(TaskParticipant.class);
    verify(participantRepository, org.mockito.Mockito.times(2)).save(pc.capture());
    final List<TaskParticipant> saved = pc.getAllValues();
    assertThat(saved)
        .as("Creator-Participant vorhanden")
        .anySatisfy(
            p -> {
              assertThat(p.isCreatorFlag()).isTrue();
              assertThat(p.getParticipantRef()).isEqualTo(USER_REF);
            });
    assertThat(saved)
        .as("Assignee-Participant (ASSIGNEE_FLAG, nicht Creator) fuer A2")
        .anySatisfy(
            p -> {
              assertThat(p.isCreatorFlag()).isFalse();
              assertThat(p.isAssigneeFlag()).isTrue();
              assertThat(p.isParticipantFlag()).isTrue();
              assertThat(p.getParticipantRef()).isEqualTo(assigneeRef);
              assertThat(p.getTaskId()).isEqualTo(taskId);
            });

    // ensure fuer Creator UND Assignee (inbox-sichtbar)
    verify(userStateService).ensure(taskId, USER_REF, TENANT_ID);
    verify(userStateService).ensure(taskId, assigneeRef, TENANT_ID);

    // ASSIGN-Notification fuer Assignee, Akteur = Creator (kein Self-Notify)
    verify(notificationService)
        .emit(
            eq(assigneeRef),
            eq(taskId),
            eq(NotificationTypeCodes.ASSIGN),
            any(),
            any(),
            any(),
            eq(USER_REF));

    // Generation-Bump fuer Creator (D3b) UND Assignee (D3)
    verify(inboxGenerationService).bump(TENANT_ID, USER_REF);
    verify(inboxGenerationService).bump(TENANT_ID, assigneeRef);

    // invalidate Creator + Assignee
    @SuppressWarnings("unchecked")
    final ArgumentCaptor<Collection<UUID>> refs = ArgumentCaptor.forClass(Collection.class);
    verify(inboxSignalService).invalidate(eq(TENANT_ID), refs.capture());
    assertThat(refs.getValue()).containsExactlyInAnyOrder(USER_REF, assigneeRef);
  }

  @Test
  @DisplayName(
      "create_ohne_zusatz_nur_creator_und_creator_bump: title-only -> nur Creator,"
          + " kein Notify, findActiveByUuids nicht aufgerufen, genau 1 Creator-Bump (D3b)")
  void create_ohne_zusatz_nur_creator_und_creator_bump() {
    final Long taskId = 71L;
    when(taskRepository.save(any(Task.class))).thenReturn(taskWithId(taskId, UUID.randomUUID()));

    service.create(new TaskCreateInput("Titel", null, null, null, null, null, null, null, null));

    verify(participantRepository, org.mockito.Mockito.times(1)).save(any(TaskParticipant.class));
    verify(userStateService).ensure(taskId, USER_REF, TENANT_ID);
    verify(notificationService, never()).emit(any(), any(), any(), any(), any(), any(), any());
    verify(userReadRepository, never()).findActiveByUuids(any());
    verify(inboxGenerationService).bump(TENANT_ID, USER_REF);
    verify(inboxGenerationService, org.mockito.Mockito.times(1)).bump(anyLong(), any());
  }

  @Test
  @DisplayName(
      "create_creator_in_assignees_wird_uebersprungen (D2): kein zweiter Participant,"
          + " kein Self-Notify, findActiveByUuids nicht aufgerufen (leere Rest-Menge)")
  void create_creator_in_assignees_wird_uebersprungen() {
    final Long taskId = 72L;
    when(taskRepository.save(any(Task.class))).thenReturn(taskWithId(taskId, UUID.randomUUID()));

    service.create(
        new TaskCreateInput("Titel", null, null, null, null, List.of(USER_REF), null, null, null));

    verify(participantRepository, org.mockito.Mockito.times(1)).save(any(TaskParticipant.class));
    verify(notificationService, never()).emit(any(), any(), any(), any(), any(), any(), any());
    verify(userReadRepository, never()).findActiveByUuids(any());
    verify(inboxGenerationService).bump(TENANT_ID, USER_REF);
    verify(inboxGenerationService, org.mockito.Mockito.times(1)).bump(anyLong(), any());
  }

  @Test
  @DisplayName(
      "create_unbekannter_assignee_liefert_400_keine_anlage (D1): 400 VOR jeder Mutation"
          + " (kein Task, kein Participant, kein Notify, kein Bump)")
  void create_unbekannter_assignee_liefert_400_keine_anlage() {
    final UUID unknown = UUID.randomUUID();
    when(userReadRepository.findActiveByUuids(Set.of(unknown))).thenReturn(List.of());

    assertThatThrownBy(
            () ->
                service.create(
                    new TaskCreateInput(
                        "Titel", null, null, null, null, List.of(unknown), null, null, null)))
        .isInstanceOf(EntityValidationException.class);

    verify(taskRepository, never()).save(any(Task.class));
    verify(participantRepository, never()).save(any(TaskParticipant.class));
    verify(notificationService, never()).emit(any(), any(), any(), any(), any(), any(), any());
    verify(inboxGenerationService, never()).bump(anyLong(), any());
  }

  @Test
  @DisplayName(
      "create_unbekannter_tag_mit_gueltigem_assignee_liefert_400_keine_anlage (D1): auch mit"
          + " gueltigem Assignee -> 400, KEINE Task-/Participant-/Notify-/Bump-Anlage")
  void create_unbekannter_tag_mit_gueltigem_assignee_liefert_400_keine_anlage() {
    final UUID assigneeRef = UUID.randomUUID();
    final UUID unknownTag = UUID.randomUUID();
    final User activeAssignee = org.mockito.Mockito.mock(User.class);
    when(activeAssignee.getUuid()).thenReturn(assigneeRef);
    when(userReadRepository.findActiveByUuids(Set.of(assigneeRef)))
        .thenReturn(List.of(activeAssignee));
    when(tagRepository.findActiveByUuid(unknownTag.toString())).thenReturn(Optional.empty());

    assertThatThrownBy(
            () ->
                service.create(
                    new TaskCreateInput(
                        "Titel",
                        null,
                        null,
                        null,
                        null,
                        List.of(assigneeRef),
                        List.of(unknownTag),
                        null,
                        null)))
        .isInstanceOf(EntityValidationException.class);

    verify(taskRepository, never()).save(any(Task.class));
    verify(participantRepository, never()).save(any(TaskParticipant.class));
    verify(notificationService, never()).emit(any(), any(), any(), any(), any(), any(), any());
    verify(inboxGenerationService, never()).bump(anyLong(), any());
  }

  @Test
  @DisplayName(
      "create_setzt_marker_auf_creator_userstate (D5): isPinned/isFlagged werden auf die"
          + " Creator-UserState gesetzt und gespeichert")
  void create_setzt_marker_auf_creator_userstate() {
    final Long taskId = 73L;
    when(taskRepository.save(any(Task.class))).thenReturn(taskWithId(taskId, UUID.randomUUID()));

    final TaskUserState creatorState = new TaskUserState();
    creatorState.setTaskId(taskId);
    creatorState.setUserRef(USER_REF);
    creatorState.setTenantId(TENANT_ID);
    when(userStateQueryRepository.findByTaskIdAndUserRef(taskId, USER_REF))
        .thenReturn(List.of(creatorState));

    service.create(
        new TaskCreateInput(
            "Titel", null, null, null, null, null, null, Boolean.TRUE, Boolean.TRUE));

    assertThat(creatorState.isPinned()).as("IS_PINNED auf Creator-State").isTrue();
    assertThat(creatorState.isFlagged()).as("IS_FLAGGED auf Creator-State").isTrue();
    verify(userStateQueryRepository).save(creatorState);
  }

  // ---- MAJOR 1: patch auf unbekannte UUID -> 404 -----------------------------------------------

  @Test
  @DisplayName(
      "patch_nicht_gefundene_uuid_liefert_404: EntityNotFoundException bei unbekannter UUID")
  void patch_nicht_gefundene_uuid_liefert_404() {
    when(taskRepository.findByUuid(any())).thenReturn(Optional.empty());

    assertThatThrownBy(
            () ->
                service.patch(
                    UUID.randomUUID(),
                    new TaskPatchInput(
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        List.of(),
                        List.of())))
        .isInstanceOf(EntityNotFoundException.class)
        .hasMessage("Aufgabe nicht gefunden.");
  }

  @Test
  @DisplayName(
      "patch_fremder_tenant_liefert_404: EntityNotFoundException bei fremdem Mandant,"
          + " identische Meldung wie nicht gefunden")
  void patch_fremder_tenant_liefert_404() {
    // Task gehoert Mandant TENANT_ID+1 (anderer Tenant als der aktuelle Benutzer)
    final Task foreignTask = taskWithId(99L, UUID.randomUUID());
    foreignTask.setTenantId(TENANT_ID + 1);
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(foreignTask));

    assertThatThrownBy(
            () ->
                service.patch(
                    foreignTask.getUuid(),
                    new TaskPatchInput(
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        List.of(),
                        List.of())))
        .isInstanceOf(EntityNotFoundException.class)
        .hasMessage("Aufgabe nicht gefunden.");
  }

  // ---- Slice 2: patch WRITE-Member-Guard -------------------------------------------------------

  @Test
  @DisplayName(
      "patch_non_member_404_keine_mutation: Guard wirft 404 fuer Non-/Ex-Member VOR der Mutation"
          + " -> keine History, kein Save, kein Bump/Invalidate")
  void patch_non_member_404_keine_mutation() {
    final Long taskId = 56L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));

    org.mockito.Mockito.doThrow(new EntityNotFoundException("Aufgabe nicht gefunden."))
        .when(membershipGuard)
        .requireWriteMember(taskId, USER_REF, TENANT_ID);

    assertThatThrownBy(
            () ->
                service.patch(
                    task.getUuid(),
                    new TaskPatchInput(
                        PatchValue.of("Neuer Titel"),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        List.of(),
                        List.of())))
        .isInstanceOf(EntityNotFoundException.class)
        .hasMessage("Aufgabe nicht gefunden.");

    // Keine Mutation / kein Fan-out.
    verify(historyService, never()).record(anyLong(), anyLong(), any(), any(), any());
    verify(taskRepository, never()).save(any(Task.class));
    verify(inboxGenerationService, never()).bump(anyLong(), any());
    verify(inboxSignalService, never()).invalidate(anyLong(), any());
  }

  // ---- MAJOR 2: patch invalidiert alle aktiven Teilnehmer
  // ----------------------------------------

  @Test
  @DisplayName(
      "patch_invalidiert_alle_aktiven_teilnehmer: A und B werden invalidiert wenn B patcht")
  void patch_invalidiert_alle_aktiven_teilnehmer() {
    final UUID creatorRef = UUID.randomUUID();
    final UUID patcherRef = USER_REF; // aktueller Benutzer (aus setUp)

    final Long taskId = 55L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    when(taskRepository.save(any(Task.class))).thenReturn(task);

    // Zwei aktive Teilnehmer: Creator + Patcher
    final TaskUserState stateCreator = new TaskUserState();
    stateCreator.setUserRef(creatorRef);
    stateCreator.setTaskId(taskId);
    stateCreator.setTenantId(TENANT_ID);
    final TaskUserState statePatcher = new TaskUserState();
    statePatcher.setUserRef(patcherRef);
    statePatcher.setTaskId(taskId);
    statePatcher.setTenantId(TENANT_ID);

    when(userStateQueryRepository.findActiveUserRefsByTaskId(taskId))
        .thenReturn(List.of(stateCreator, statePatcher));
    final UUID archivedRef = UUID.randomUUID();
    final TaskParticipant archivedReader = new TaskParticipant();
    archivedReader.setParticipantRef(archivedRef);
    final TaskParticipant overlappingReader = new TaskParticipant();
    overlappingReader.setParticipantRef(creatorRef);
    when(participantQueryRepository.findArchiveReadersByTaskId(taskId))
        .thenReturn(List.of(archivedReader, overlappingReader));

    when(resolver.resolveTaskStatus(TaskStatusCodes.OPEN)).thenReturn(STATUS_ID_OPEN);

    service.patch(
        task.getUuid(),
        new TaskPatchInput(
            PatchValue.of("Neuer Titel"),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            List.of(),
            List.of()));

    @SuppressWarnings("unchecked")
    final ArgumentCaptor<Collection<UUID>> refsCaptor = ArgumentCaptor.forClass(Collection.class);
    verify(inboxSignalService).invalidate(eq(TENANT_ID), refsCaptor.capture());

    assertThat(refsCaptor.getValue())
        .as("aktive und historische Leser einmalig invalidieren")
        .containsExactlyInAnyOrder(creatorRef, patcherRef, archivedRef);
    @SuppressWarnings("unchecked")
    final ArgumentCaptor<Collection<UUID>> bumpCaptor = ArgumentCaptor.forClass(Collection.class);
    verify(inboxGenerationService).bumpSorted(eq(TENANT_ID), bumpCaptor.capture());
    assertThat(bumpCaptor.getValue()).containsExactlyInAnyOrderElementsOf(refsCaptor.getValue());
    verify(inboxGenerationService).bump(TENANT_ID, creatorRef);
    verify(inboxGenerationService).bump(TENANT_ID, patcherRef);
    verify(inboxGenerationService).bump(TENANT_ID, archivedRef);
  }

  // ---- MAJOR 3: unbekannte Client-Codes -> 400 -------------------------------------------------

  @Test
  @DisplayName(
      "create_ungültiger_priorityCode_liefert_400: EntityValidationException bei unbekanntem Code")
  void create_ungultiger_priority_code_liefert_400() {
    when(resolver.resolveTaskPriority("UNBEKANNT_CODE"))
        .thenThrow(new DictionaryResolverException("CODE 'UNBEKANNT_CODE' nicht gefunden."));

    assertThatThrownBy(
            () ->
                service.create(
                    new TaskCreateInput(
                        "Titel", null, "UNBEKANNT_CODE", null, null, null, null, null, null)))
        .isInstanceOf(EntityValidationException.class)
        .hasMessageContaining("UNBEKANNT_CODE");
  }

  @Test
  @DisplayName(
      "patch_ungültiger_statusCode_liefert_400: EntityValidationException bei unbekanntem statusCode")
  void patch_ungultiger_status_code_liefert_400() {
    final Task task = taskWithId(77L, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));

    when(resolver.resolveTaskStatus("UNGUELTIG_STATUS"))
        .thenThrow(new DictionaryResolverException("CODE 'UNGUELTIG_STATUS' nicht gefunden."));

    assertThatThrownBy(
            () ->
                service.patch(
                    task.getUuid(),
                    new TaskPatchInput(
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.of("UNGUELTIG_STATUS"),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        List.of(),
                        List.of())))
        .isInstanceOf(EntityValidationException.class)
        .hasMessageContaining("UNGUELTIG_STATUS");
  }

  @Test
  @DisplayName(
      "patch_leerer_statusCode_liefert_400: EntityValidationException bei leerem statusCode")
  void patch_leerer_status_code_liefert_400() {
    final Task task = taskWithId(78L, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));

    assertThatThrownBy(
            () ->
                service.patch(
                    task.getUuid(),
                    new TaskPatchInput(
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.of(""),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        List.of(),
                        List.of())))
        .isInstanceOf(EntityValidationException.class);
  }

  // ---- F-P1: inaktive Tag-UUID -> 400 (findByUuid durch findActiveByUuid ersetzen) --------------

  @Test
  @DisplayName("patch_inaktive_tag_uuid_liefert_400: findActiveByUuid liefert empty -> 400 (F-P1)")
  void patch_inaktive_tag_uuid_liefert_400() {
    final Task task = taskWithId(80L, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));

    final UUID inactiveTagUuid = UUID.randomUUID();
    // findActiveByUuid liefert empty (Tag inaktiv oder abgelaufen)
    when(tagRepository.findActiveByUuid(inactiveTagUuid.toString()))
        .thenReturn(java.util.Optional.empty());
    when(tagAssignmentQueryRepository.findActiveByTaskId(task.getId())).thenReturn(List.of());

    assertThatThrownBy(
            () ->
                service.patch(
                    task.getUuid(),
                    new TaskPatchInput(
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.of(java.util.Set.of(inactiveTagUuid)),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        List.of(),
                        List.of())))
        .isInstanceOf(EntityValidationException.class)
        .hasMessageContaining(inactiveTagUuid.toString());
  }

  // ---- Intake #138 Slice 138-1: Bestandsschutz-Toleranz fuer zugeordnete, retire-te Tags --------

  @Test
  @DisplayName(
      "patch_bereits_zugeordneter_inaktiver_tag_kept_kein_400:"
          + " Resubmit einer aktiv zugeordneten, inzwischen DEACTIVE Tag-UUID -> status-agnostischer"
          + " Resolve (findByUuid), KEIN 400, kein Add/Remove (Intake #138)")
  void patch_bereits_zugeordneter_inaktiver_tag_kept_kein_400() {
    final Long taskId = 170L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));

    final UUID tagUuid = UUID.randomUUID();
    final long tagId = 7100L;
    // Der Tag ist BEREITS aktiv zugeordnet (Assignment + Projektion), aber im Katalog DEACTIVE:
    // findActiveByUuid liefert empty, findByUuid (status-agnostisch) liefert ihn.
    when(tagAssignmentQueryRepository.findActiveByTaskId(taskId))
        .thenReturn(List.of(assignment(910L, taskId, tagId)));
    when(tagAssignmentQueryRepository.findActiveTagUuidsByTaskId(taskId))
        .thenReturn(List.of(tagUuid.toString()));
    when(tagRepository.findActiveByUuid(tagUuid.toString())).thenReturn(Optional.empty());
    when(tagRepository.findByUuid(tagUuid.toString()))
        .thenReturn(Optional.of(tagWithId(tagId, tagUuid, "Retired-Tag")));

    // Resubmit derselben (jetzt inaktiven) zugeordneten UUID -> kein Throw (toleriert).
    service.patch(
        task.getUuid(),
        new TaskPatchInput(
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.of(Set.of(tagUuid)),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            List.of(),
            List.of()));

    // Kein-Add/Kein-Remove: keine neue/reaktivierte Zuordnung, keine Deaktivierung, keine
    // Tag-History (die Menge ist unveraendert -> changed bleibt fuer den Tag-Block aus).
    verify(tagAssignmentQueryRepository, never()).save(any());
    verify(tagAssignmentQueryRepository, never()).deactivateAllByIds(any());
    verify(historyService, never())
        .record(anyLong(), anyLong(), any(), eq("Tag hinzugefuegt"), any());
    verify(historyService, never()).record(anyLong(), anyLong(), any(), eq("Tag entfernt"), any());
    // findActiveByUuid wurde fuer die bereits zugeordnete UUID NICHT verwendet (Toleranz-Pfad).
    verify(tagRepository).findByUuid(tagUuid.toString());
  }

  @Test
  @DisplayName(
      "patch_neuer_inaktiver_tag_400_keine_toleranz:"
          + " NEU-Hinzufuegen eines DEACTIVE (nicht zugeordneten) Tags -> findActiveByUuid empty ->"
          + " 400 (Toleranz gilt nur fuer bereits zugeordnete Tags, Intake #138)")
  void patch_neuer_inaktiver_tag_400_keine_toleranz() {
    final Long taskId = 171L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));

    final UUID newInactiveTag = UUID.randomUUID();
    // Keine Zuordnung vorhanden -> der Tag ist NEU; findActiveByUuid empty -> 400, findByUuid wird
    // fuer einen NEUEN Tag NICHT konsultiert.
    when(tagAssignmentQueryRepository.findActiveByTaskId(taskId)).thenReturn(List.of());
    when(tagAssignmentQueryRepository.findActiveTagUuidsByTaskId(taskId)).thenReturn(List.of());
    when(tagRepository.findActiveByUuid(newInactiveTag.toString())).thenReturn(Optional.empty());

    assertThatThrownBy(
            () ->
                service.patch(
                    task.getUuid(),
                    new TaskPatchInput(
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.of(Set.of(newInactiveTag)),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        List.of(),
                        List.of())))
        .isInstanceOf(EntityValidationException.class)
        .hasMessageContaining(newInactiveTag.toString());
    verify(tagRepository, never()).findByUuid(newInactiveTag.toString());
  }

  // ---- F-P2b: null-Element in tagIds -> 400 ----------------------------------------------------

  @Test
  @DisplayName(
      "patch_null_element_in_tag_ids_liefert_400: Set mit null-Element -> 400 statt NPE (F-P2b)")
  void patch_null_element_in_tag_ids_liefert_400() {
    final Task task = taskWithId(81L, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));

    // Set mit null-Element (deserialisiert aus {"tagIds":[null]})
    final java.util.Set<UUID> tagIdsWithNull = new java.util.HashSet<>();
    tagIdsWithNull.add(null);

    assertThatThrownBy(
            () ->
                service.patch(
                    task.getUuid(),
                    new TaskPatchInput(
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.of(tagIdsWithNull),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        List.of(),
                        List.of())))
        .isInstanceOf(EntityValidationException.class);
  }

  // ---- Intake #134: Tag-PATCH schreibt Verlauf (hinzugefuegt/entfernt) --------------------------

  @Test
  @DisplayName(
      "U1 patch_tag_hinzufuegen_schreibt_history: neuer Tag -> record('Tag hinzugefuegt', Name<=500)")
  void u1_patch_tag_hinzufuegen_schreibt_history() {
    final Long taskId = 160L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    when(taskRepository.save(any(Task.class))).thenReturn(task);
    when(userStateQueryRepository.findActiveUserRefsByTaskId(taskId)).thenReturn(List.of());

    final UUID tagUuid = UUID.randomUUID();
    final long tagId = 7001L;
    when(tagRepository.findActiveByUuid(tagUuid.toString()))
        .thenReturn(Optional.of(tagWithId(tagId, tagUuid, "Dringend")));
    // Kein aktives Assignment vorhanden -> der Tag wird neu hinzugefuegt.
    when(tagAssignmentQueryRepository.findActiveByTaskId(taskId)).thenReturn(List.of());
    when(tagAssignmentQueryRepository.findByTaskIdAndTagId(taskId, tagId))
        .thenReturn(Optional.empty());

    service.patch(
        task.getUuid(),
        new TaskPatchInput(
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.of(Set.of(tagUuid)),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            List.of(),
            List.of()));

    final ArgumentCaptor<String> detailCaptor = ArgumentCaptor.forClass(String.class);
    verify(historyService)
        .record(
            eq(taskId),
            eq(TENANT_ID),
            eq(USER_REF),
            eq("Tag hinzugefuegt"),
            detailCaptor.capture());
    assertThat(detailCaptor.getValue()).isEqualTo("Dringend");
    assertThat(detailCaptor.getValue().length()).isLessThanOrEqualTo(500);
  }

  @Test
  @DisplayName(
      "U1b patch_tag_hinzufuegen_ohne_name_nutzt_uuid: neuer Tag mit leerem entryValue ->"
          + " Fallback-Kette entryValue -> UUID (nicht direkt tagId)")
  void u1b_patch_tag_hinzufuegen_ohne_name_nutzt_uuid() {
    final Long taskId = 161L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    when(taskRepository.save(any(Task.class))).thenReturn(task);
    when(userStateQueryRepository.findActiveUserRefsByTaskId(taskId)).thenReturn(List.of());

    final UUID tagUuid = UUID.randomUUID();
    final long tagId = 7002L;
    // Aktiver Tag, aber entryValue (BEZEICHNUNG) leer -> Fallback auf UUID, NICHT tagId.
    when(tagRepository.findActiveByUuid(tagUuid.toString()))
        .thenReturn(Optional.of(tagWithId(tagId, tagUuid, "")));
    when(tagAssignmentQueryRepository.findActiveByTaskId(taskId)).thenReturn(List.of());
    when(tagAssignmentQueryRepository.findByTaskIdAndTagId(taskId, tagId))
        .thenReturn(Optional.empty());

    service.patch(
        task.getUuid(),
        new TaskPatchInput(
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.of(Set.of(tagUuid)),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            List.of(),
            List.of()));

    verify(historyService)
        .record(
            eq(taskId),
            eq(TENANT_ID),
            eq(USER_REF),
            eq("Tag hinzugefuegt"),
            eq(tagUuid.toString()));
  }

  @Test
  @DisplayName(
      "U2 patch_tag_entfernen_schreibt_history: entfernter Tag -> record('Tag entfernt', Name)")
  void u2_patch_tag_entfernen_schreibt_history() {
    final Long taskId = 161L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    when(taskRepository.save(any(Task.class))).thenReturn(task);
    when(userStateQueryRepository.findActiveUserRefsByTaskId(taskId)).thenReturn(List.of());

    final long tagId = 7002L;
    final UUID tagUuid = UUID.randomUUID();
    final TaskTagAssignment current = assignment(900L, taskId, tagId);
    when(tagAssignmentQueryRepository.findActiveByTaskId(taskId)).thenReturn(List.of(current));
    // Ziel-Menge leer -> der aktive Tag wird entfernt. Namensaufloesung ueber findById
    // (status-agnostisch).
    when(tagRepository.findById(tagId))
        .thenReturn(Optional.of(tagWithId(tagId, tagUuid, "Niedrig")));

    service.patch(
        task.getUuid(),
        new TaskPatchInput(
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.of(Set.of()),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            List.of(),
            List.of()));

    verify(historyService)
        .record(eq(taskId), eq(TENANT_ID), eq(USER_REF), eq("Tag entfernt"), eq("Niedrig"));
  }

  @Test
  @DisplayName(
      "U3 patch_tag_replace_schreibt_je_einen_eintrag: Tag1->Tag2 -> 1x hinzugefuegt(Tag2) +"
          + " 1x entfernt(Tag1)")
  void u3_patch_tag_replace_schreibt_je_einen_eintrag() {
    final Long taskId = 162L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    when(taskRepository.save(any(Task.class))).thenReturn(task);
    when(userStateQueryRepository.findActiveUserRefsByTaskId(taskId)).thenReturn(List.of());

    final long tagId1 = 7003L;
    final long tagId2 = 7004L;
    final UUID tagUuid1 = UUID.randomUUID();
    final UUID tagUuid2 = UUID.randomUUID();

    // Ist: Tag1 aktiv; Ziel: nur Tag2 -> Tag1 entfernt, Tag2 hinzugefuegt.
    when(tagAssignmentQueryRepository.findActiveByTaskId(taskId))
        .thenReturn(List.of(assignment(901L, taskId, tagId1)));
    when(tagRepository.findActiveByUuid(tagUuid2.toString()))
        .thenReturn(Optional.of(tagWithId(tagId2, tagUuid2, "Tag-Zwei")));
    when(tagAssignmentQueryRepository.findByTaskIdAndTagId(taskId, tagId2))
        .thenReturn(Optional.empty());
    when(tagRepository.findById(tagId1))
        .thenReturn(Optional.of(tagWithId(tagId1, tagUuid1, "Tag-Eins")));

    service.patch(
        task.getUuid(),
        new TaskPatchInput(
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.of(Set.of(tagUuid2)),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            List.of(),
            List.of()));

    verify(historyService)
        .record(eq(taskId), eq(TENANT_ID), eq(USER_REF), eq("Tag hinzugefuegt"), eq("Tag-Zwei"));
    verify(historyService)
        .record(eq(taskId), eq(TENANT_ID), eq(USER_REF), eq("Tag entfernt"), eq("Tag-Eins"));
  }

  @Test
  @DisplayName(
      "U4 patch_tag_repatch_identische_menge_keine_history: unveraenderte Tag-Menge ->"
          + " kein Tag-History-Eintrag")
  void u4_patch_tag_repatch_identische_menge_keine_history() {
    final Long taskId = 163L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    when(userStateQueryRepository.findActiveUserRefsByTaskId(taskId)).thenReturn(List.of());

    final long tagId = 7005L;
    final UUID tagUuid = UUID.randomUUID();
    // Ist == Ziel (Tag bereits aktiv zugeordnet) -> toAdd/toRemove leer -> kein Tag-History.
    when(tagAssignmentQueryRepository.findActiveByTaskId(taskId))
        .thenReturn(List.of(assignment(902L, taskId, tagId)));
    when(tagRepository.findActiveByUuid(tagUuid.toString()))
        .thenReturn(Optional.of(tagWithId(tagId, tagUuid, "Stabil")));

    service.patch(
        task.getUuid(),
        new TaskPatchInput(
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.of(Set.of(tagUuid)),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            List.of(),
            List.of()));

    verify(historyService, never())
        .record(anyLong(), anyLong(), any(), eq("Tag hinzugefuegt"), any());
    verify(historyService, never()).record(anyLong(), anyLong(), any(), eq("Tag entfernt"), any());
  }

  @Test
  @DisplayName(
      "U5 patch_mehrere_tags_hinzufuegen_je_ein_eintrag: 2 neue Tags -> 2x 'Tag hinzugefuegt'")
  void u5_patch_mehrere_tags_hinzufuegen_je_ein_eintrag() {
    final Long taskId = 164L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    when(taskRepository.save(any(Task.class))).thenReturn(task);
    when(userStateQueryRepository.findActiveUserRefsByTaskId(taskId)).thenReturn(List.of());

    final long tagIdA = 7006L;
    final long tagIdB = 7007L;
    final UUID tagUuidA = UUID.randomUUID();
    final UUID tagUuidB = UUID.randomUUID();
    when(tagAssignmentQueryRepository.findActiveByTaskId(taskId)).thenReturn(List.of());
    when(tagRepository.findActiveByUuid(tagUuidA.toString()))
        .thenReturn(Optional.of(tagWithId(tagIdA, tagUuidA, "Alpha")));
    when(tagRepository.findActiveByUuid(tagUuidB.toString()))
        .thenReturn(Optional.of(tagWithId(tagIdB, tagUuidB, "Beta")));
    when(tagAssignmentQueryRepository.findByTaskIdAndTagId(taskId, tagIdA))
        .thenReturn(Optional.empty());
    when(tagAssignmentQueryRepository.findByTaskIdAndTagId(taskId, tagIdB))
        .thenReturn(Optional.empty());

    service.patch(
        task.getUuid(),
        new TaskPatchInput(
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.of(Set.of(tagUuidA, tagUuidB)),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            List.of(),
            List.of()));

    verify(historyService)
        .record(eq(taskId), eq(TENANT_ID), eq(USER_REF), eq("Tag hinzugefuegt"), eq("Alpha"));
    verify(historyService)
        .record(eq(taskId), eq(TENANT_ID), eq(USER_REF), eq("Tag hinzugefuegt"), eq("Beta"));
  }

  @Test
  @DisplayName(
      "U6 patch_tag_entfernen_name_nicht_aufloesbar_fallback: findById leer -> Eintrag mit"
          + " tagId-Fallback statt Fehler")
  void u6_patch_tag_entfernen_name_nicht_aufloesbar_fallback() {
    final Long taskId = 165L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    when(taskRepository.save(any(Task.class))).thenReturn(task);
    when(userStateQueryRepository.findActiveUserRefsByTaskId(taskId)).thenReturn(List.of());

    final long tagId = 7008L;
    when(tagAssignmentQueryRepository.findActiveByTaskId(taskId))
        .thenReturn(List.of(assignment(903L, taskId, tagId)));
    // findById leer -> Name nicht aufloesbar -> Fallback auf die numerische tagId (kein Fehler).
    when(tagRepository.findById(tagId)).thenReturn(Optional.empty());

    service.patch(
        task.getUuid(),
        new TaskPatchInput(
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.of(Set.of()),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            List.of(),
            List.of()));

    verify(historyService)
        .record(
            eq(taskId), eq(TENANT_ID), eq(USER_REF), eq("Tag entfernt"), eq(String.valueOf(tagId)));
  }

  // ---- P2-D: Title-History-Detail bounded 500 Zeichen -----------------------------------------

  @Test
  @DisplayName(
      "patch_langer_titel_trunciert_change_detail: changeDetail ueberschreitet nicht 500 Zeichen")
  void patch_langer_titel_trunciert_change_detail() {
    final String longTitle = "A".repeat(500);
    final Task task = taskWithId(90L, UUID.randomUUID());
    task.setTitle(longTitle);
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    when(taskRepository.save(any(Task.class))).thenReturn(task);

    final String newLongTitle = "B".repeat(500);
    final List<TaskUserState> noStates = List.of();
    when(userStateQueryRepository.findActiveUserRefsByTaskId(task.getId())).thenReturn(noStates);

    service.patch(
        task.getUuid(),
        new TaskPatchInput(
            PatchValue.of(newLongTitle),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            List.of(),
            List.of()));

    final ArgumentCaptor<String> detailCaptor = ArgumentCaptor.forClass(String.class);
    verify(historyService).record(any(), any(), any(), any(), detailCaptor.capture());
    assertThat(detailCaptor.getValue().length())
        .as("changeDetail darf 500 Zeichen nicht ueberschreiten")
        .isLessThanOrEqualTo(500);
  }

  // ---- P2-C: Blank-Titel ablehnen (create + patch) --------------------------------------------

  @Test
  @DisplayName(
      "create_leerer_titel_liefert_400: Whitespace-only Titel -> EntityValidationException")
  void create_leerer_titel_liefert_400() {
    assertThatThrownBy(
            () ->
                service.create(
                    new TaskCreateInput("   ", null, null, null, null, null, null, null, null)))
        .isInstanceOf(EntityValidationException.class);
  }

  @Test
  @DisplayName(
      "patch_leerer_titel_liefert_400: Whitespace-only Titel beim Patch -> EntityValidationException")
  void patch_leerer_titel_liefert_400() {
    final Task task = taskWithId(82L, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));

    assertThatThrownBy(
            () ->
                service.patch(
                    task.getUuid(),
                    new TaskPatchInput(
                        PatchValue.of("   "),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        List.of(),
                        List.of())))
        .isInstanceOf(EntityValidationException.class);
  }

  // ---- BE-5: PATCH startDate (PatchValue<LocalDate>) -------------------------------------------

  @Test
  @DisplayName(
      "patch_startdate_setzen: present(date) -> setStartDate + History 'Startdatum geaendert' + save")
  void patch_startdate_setzen() {
    final Long taskId = 85L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    task.setStartDate(null);
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    when(taskRepository.save(any(Task.class))).thenReturn(task);
    when(userStateQueryRepository.findActiveUserRefsByTaskId(taskId)).thenReturn(List.of());

    final LocalDate neu = LocalDate.of(2026, 11, 1);
    service.patch(
        task.getUuid(),
        new TaskPatchInput(
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.of(neu),
            PatchValue.absent(),
            PatchValue.absent(),
            List.of(),
            List.of()));

    assertThat(task.getStartDate()).as("startDate gesetzt").isEqualTo(neu);
    verify(historyService)
        .record(eq(taskId), eq(TENANT_ID), eq(USER_REF), eq("Startdatum geaendert"), any());
    verify(taskRepository).save(task);
  }

  @Test
  @DisplayName("patch_startdate_loeschen: present(null) -> setStartDate(null) + History + save")
  void patch_startdate_loeschen() {
    final Long taskId = 86L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    task.setStartDate(LocalDate.of(2026, 1, 15));
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    when(taskRepository.save(any(Task.class))).thenReturn(task);
    when(userStateQueryRepository.findActiveUserRefsByTaskId(taskId)).thenReturn(List.of());

    service.patch(
        task.getUuid(),
        new TaskPatchInput(
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.ofNull(),
            PatchValue.absent(),
            PatchValue.absent(),
            List.of(),
            List.of()));

    assertThat(task.getStartDate()).as("startDate geloescht (null)").isNull();
    verify(historyService)
        .record(eq(taskId), eq(TENANT_ID), eq(USER_REF), eq("Startdatum geaendert"), any());
    verify(taskRepository).save(task);
  }

  @Test
  @DisplayName(
      "patch_beschreibung_setzen: present(text) -> setDescription + History 'Beschreibung"
          + " geaendert' + save (#143)")
  void patch_beschreibung_setzen() {
    final Long taskId = 88L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    task.setDescription("Alter Text");
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    when(taskRepository.save(any(Task.class))).thenReturn(task);
    when(userStateQueryRepository.findActiveUserRefsByTaskId(taskId)).thenReturn(List.of());

    service.patch(
        task.getUuid(),
        new TaskPatchInput(
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.of("Neuer Text"),
            PatchValue.absent(),
            List.of(),
            List.of()));

    assertThat(task.getDescription()).as("Beschreibung gesetzt").isEqualTo("Neuer Text");
    verify(historyService)
        .record(
            eq(taskId),
            eq(TENANT_ID),
            eq(USER_REF),
            eq("Beschreibung geaendert"),
            eq("10 -> 10 Zeichen"));
    verify(taskRepository).save(task);
  }

  @Test
  @DisplayName(
      "patch_beschreibung_loeschen: present(null) -> setDescription(null) + History + save (#143)")
  void patch_beschreibung_loeschen() {
    final Long taskId = 89L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    task.setDescription("Alter Text");
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    when(taskRepository.save(any(Task.class))).thenReturn(task);
    when(userStateQueryRepository.findActiveUserRefsByTaskId(taskId)).thenReturn(List.of());

    service.patch(
        task.getUuid(),
        new TaskPatchInput(
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.ofNull(),
            PatchValue.absent(),
            List.of(),
            List.of()));

    assertThat(task.getDescription()).as("Beschreibung geloescht (null)").isNull();
    verify(historyService)
        .record(
            eq(taskId),
            eq(TENANT_ID),
            eq(USER_REF),
            eq("Beschreibung geaendert"),
            eq("10 -> 0 Zeichen"));
    verify(taskRepository).save(task);
  }

  @Test
  @DisplayName(
      "patch_nur_startdate_absent_ist_noop: alle Felder absent -> kein setStartDate, keine History,"
          + " KEIN save, KEIN invalidate (changed-Guard)")
  void patch_nur_startdate_absent_ist_noop() {
    final Long taskId = 87L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    final LocalDate vorher = LocalDate.of(2026, 3, 20);
    task.setStartDate(vorher);
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));

    service.patch(task.getUuid(), TaskPatchInput.empty());

    assertThat(task.getStartDate()).as("startDate unveraendert").isEqualTo(vorher);
    verify(historyService, never()).record(any(), any(), any(), eq("Startdatum geaendert"), any());
    verify(taskRepository, never()).save(any(Task.class));
    verify(inboxSignalService, never()).invalidate(anyLong(), any());
  }

  // ---- Intake #183: PATCH priorityCode (PatchValue<String>) -------------------------------------

  @Test
  @DisplayName(
      "patch_prioritaet_high_setzen: present(HIGH) -> priorityId gesetzt, genau ein Verlaufseintrag"
          + " 'Prioritaet geaendert' mit 'NORMAL -> HIGH', save + Bump/Invalidate, keine"
          + " Benachrichtigung (#183)")
  void patch_prioritaet_high_setzen() {
    final Long taskId = 183L;
    final Task task = taskWithPriority(taskId, STATUS_ID_OPEN, PRIORITY_ID_NORMAL);
    stubCreatorAndActor();
    stubPriorities();
    stubActiveReader(taskId);

    service.patch(task.getUuid(), priorityPatch(PatchValue.of(TaskPriorityCodes.HIGH)));

    assertThat(task.getPriorityId()).as("Prioritaet auf HIGH gesetzt").isEqualTo(PRIORITY_ID_HIGH);
    verifyPriorityHistory(taskId, "NORMAL -> HIGH");
    verify(historyService, times(1)).record(anyLong(), anyLong(), any(), any(), any());
    verify(taskRepository).save(task);
    verify(inboxGenerationService).bumpSorted(eq(TENANT_ID), any());
    verify(inboxSignalService).invalidate(eq(TENANT_ID), any());
    verify(notificationService, never()).emit(any(), any(), any(), any(), any(), any(), any());
  }

  @Test
  @DisplayName(
      "patch_prioritaet_urgent_setzen: present(URGENT) -> priorityId 204, genau ein Verlaufseintrag"
          + " 'Prioritaet geaendert' mit 'NORMAL -> URGENT', save, keine Benachrichtigung (#183)")
  void patch_prioritaet_urgent_setzen() {
    final Long taskId = 194L;
    final Task task = taskWithPriority(taskId, STATUS_ID_OPEN, PRIORITY_ID_NORMAL);
    stubCreatorAndActor();
    stubPriorities();
    stubActiveReader(taskId);

    service.patch(task.getUuid(), priorityPatch(PatchValue.of(TaskPriorityCodes.URGENT)));

    assertThat(task.getPriorityId())
        .as("Prioritaet auf URGENT gesetzt")
        .isEqualTo(PRIORITY_ID_URGENT);
    verifyPriorityHistory(taskId, "NORMAL -> URGENT");
    verify(historyService, times(1)).record(anyLong(), anyLong(), any(), any(), any());
    verify(taskRepository).save(task);
    verify(notificationService, never()).emit(any(), any(), any(), any(), any(), any(), any());
  }

  @Test
  @DisplayName(
      "patch_prioritaet_null_bei_high_setzt_auf_normal_zurueck: present(null) -> NORMAL, Verlauf"
          + " 'HIGH -> NORMAL' + save (#183)")
  void patch_prioritaet_null_bei_high_setzt_auf_normal_zurueck() {
    final Long taskId = 184L;
    final Task task = taskWithPriority(taskId, STATUS_ID_OPEN, PRIORITY_ID_HIGH);
    stubPriorities();
    stubActiveReader(taskId);

    service.patch(task.getUuid(), priorityPatch(PatchValue.ofNull()));

    assertThat(task.getPriorityId())
        .as("Prioritaet auf NORMAL zurueckgesetzt")
        .isEqualTo(PRIORITY_ID_NORMAL);
    verifyPriorityHistory(taskId, "HIGH -> NORMAL");
    verify(historyService, times(1)).record(anyLong(), anyLong(), any(), any(), any());
    verify(taskRepository).save(task);
    verify(inboxSignalService).invalidate(eq(TENANT_ID), any());
  }

  @Test
  @DisplayName(
      "patch_prioritaet_null_bei_normal_ist_noop: present(null) bei bereits NORMAL -> keine"
          + " History, KEIN save, KEIN Bump/Invalidate (#183)")
  void patch_prioritaet_null_bei_normal_ist_noop() {
    final Long taskId = 185L;
    final Task task = taskWithPriority(taskId, STATUS_ID_OPEN, PRIORITY_ID_NORMAL);
    stubPriorities();
    stubActiveReader(taskId);

    service.patch(task.getUuid(), priorityPatch(PatchValue.ofNull()));

    assertThat(task.getPriorityId())
        .as("Prioritaet unveraendert NORMAL")
        .isEqualTo(PRIORITY_ID_NORMAL);
    verifyNoPriorityMutation();
  }

  @Test
  @DisplayName(
      "patch_prioritaet_gleicher_code_ist_noop: present(HIGH) bei bereits HIGH -> keine History,"
          + " KEIN save, KEIN Bump/Invalidate (#183)")
  void patch_prioritaet_gleicher_code_ist_noop() {
    final Long taskId = 186L;
    final Task task = taskWithPriority(taskId, STATUS_ID_OPEN, PRIORITY_ID_HIGH);
    stubPriorities();
    stubActiveReader(taskId);

    service.patch(task.getUuid(), priorityPatch(PatchValue.of(TaskPriorityCodes.HIGH)));

    assertThat(task.getPriorityId()).as("Prioritaet unveraendert HIGH").isEqualTo(PRIORITY_ID_HIGH);
    verifyNoPriorityMutation();
  }

  @Test
  @DisplayName(
      "patch_prioritaet_verlauf_nutzt_kanonischen_code: abweichende Schreibweise des Clients"
          + " ('high') -> Verlauf mit dem Dictionary-Code 'NORMAL -> HIGH' (#183)")
  void patch_prioritaet_verlauf_nutzt_kanonischen_code() {
    final Long taskId = 187L;
    final Task task = taskWithPriority(taskId, STATUS_ID_OPEN, PRIORITY_ID_NORMAL);
    stubPriorities();
    // Die Aufloesung ist (je nach DB-Collation) nicht case-sensitiv: gleiche ID wie HIGH.
    when(resolver.resolveTaskPriority("high")).thenReturn(PRIORITY_ID_HIGH);

    service.patch(task.getUuid(), priorityPatch(PatchValue.of("high")));

    assertThat(task.getPriorityId()).isEqualTo(PRIORITY_ID_HIGH);
    verifyPriorityHistory(taskId, "NORMAL -> HIGH");
  }

  @Test
  @DisplayName(
      "patch_ungueltiger_priority_code_liefert_400: unbekannter oder inaktiver Code -> Resolver"
          + " wirft -> EntityValidationException mit exakter Meldung, keine Mutation (#183)")
  void patch_ungueltiger_priority_code_liefert_400() {
    final Long taskId = 188L;
    final Task task = taskWithPriority(taskId, STATUS_ID_OPEN, PRIORITY_ID_NORMAL);
    stubPriorities();
    when(resolver.resolveTaskPriority("GIBTS_NICHT"))
        .thenThrow(new DictionaryResolverException("CODE 'GIBTS_NICHT' nicht gefunden."));

    assertThatThrownBy(
            () -> service.patch(task.getUuid(), priorityPatch(PatchValue.of("GIBTS_NICHT"))))
        .isInstanceOf(EntityValidationException.class)
        .hasMessage("Ungueltiger priorityCode: 'GIBTS_NICHT'.");

    assertThat(task.getPriorityId())
        .as("Prioritaet nach abgelehntem PATCH unveraendert")
        .isEqualTo(PRIORITY_ID_NORMAL);
    verifyNoPriorityMutation();
  }

  @Test
  @DisplayName(
      "patch_leerer_priority_code_liefert_400: leerer oder blanker Code ->"
          + " EntityValidationException mit exakter Meldung, keine Mutation (#183)")
  void patch_leerer_priority_code_liefert_400() {
    final Long taskId = 189L;
    final Task task = taskWithPriority(taskId, STATUS_ID_OPEN, PRIORITY_ID_NORMAL);
    stubPriorities();
    for (final String blank : List.of("", "   ")) {
      // Der echte Resolver findet fuer einen leeren Code keinen Eintrag und wirft.
      when(resolver.resolveTaskPriority(blank))
          .thenThrow(new DictionaryResolverException("CODE '" + blank + "' nicht gefunden."));

      assertThatThrownBy(() -> service.patch(task.getUuid(), priorityPatch(PatchValue.of(blank))))
          .isInstanceOf(EntityValidationException.class)
          .hasMessage("Ungueltiger priorityCode: '" + blank + "'.");
    }

    assertThat(task.getPriorityId())
        .as("Prioritaet nach abgelehntem PATCH unveraendert")
        .isEqualTo(PRIORITY_ID_NORMAL);
    verifyNoPriorityMutation();
  }

  @Test
  @DisplayName(
      "patch_ungueltiger_priority_code_mit_titel_mutiert_nichts: ungueltiger Code wird VOR jeder"
          + " Mutation geprueft -> Titel bleibt, kein Verlaufseintrag, kein save (#183)")
  void patch_ungueltiger_priority_code_mit_titel_mutiert_nichts() {
    final Long taskId = 190L;
    final Task task = taskWithPriority(taskId, STATUS_ID_OPEN, PRIORITY_ID_NORMAL);
    stubPriorities();
    when(resolver.resolveTaskPriority("GIBTS_NICHT"))
        .thenThrow(new DictionaryResolverException("CODE 'GIBTS_NICHT' nicht gefunden."));

    assertThatThrownBy(
            () ->
                service.patch(
                    task.getUuid(),
                    new TaskPatchInput(
                        PatchValue.of("Neuer Titel"),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.of("GIBTS_NICHT"),
                        List.of(),
                        List.of())))
        .isInstanceOf(EntityValidationException.class)
        .hasMessage("Ungueltiger priorityCode: 'GIBTS_NICHT'.");

    assertThat(task.getTitle()).as("Titel unveraendert").isEqualTo("Jahresabschluss");
    assertThat(task.getPriorityId()).isEqualTo(PRIORITY_ID_NORMAL);
    verifyNoPriorityMutation();
  }

  @Test
  @DisplayName(
      "patch_prioritaet_und_titel_kombiniert: beide Felder -> beide Verlaufseintraege, genau ein"
          + " save (#183)")
  void patch_prioritaet_und_titel_kombiniert() {
    final Long taskId = 191L;
    final Task task = taskWithPriority(taskId, STATUS_ID_OPEN, PRIORITY_ID_NORMAL);
    stubPriorities();
    stubActiveReader(taskId);

    service.patch(
        task.getUuid(),
        new TaskPatchInput(
            PatchValue.of("Neuer Titel"),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.of(TaskPriorityCodes.LOW),
            List.of(),
            List.of()));

    assertThat(task.getTitle()).isEqualTo("Neuer Titel");
    assertThat(task.getPriorityId()).isEqualTo(PRIORITY_ID_LOW);
    verify(historyService, times(1))
        .record(eq(taskId), eq(TENANT_ID), eq(USER_REF), eq("Titel geaendert"), any());
    verifyPriorityHistory(taskId, "NORMAL -> LOW");
    verify(historyService, times(2)).record(anyLong(), anyLong(), any(), any(), any());
    verify(taskRepository, times(1)).save(task);
  }

  @Test
  @DisplayName(
      "patch_prioritaet_bei_erledigter_aufgabe_bleibt_moeglich: DONE-Aufgabe ist weiter patchbar,"
          + " Status unveraendert, keine Benachrichtigung (#183)")
  void patch_prioritaet_bei_erledigter_aufgabe_bleibt_moeglich() {
    final Long taskId = 192L;
    final Task task = taskWithPriority(taskId, STATUS_ID_DONE, PRIORITY_ID_NORMAL);
    stubCreatorAndActor();
    stubPriorities();
    stubActiveReader(taskId);

    service.patch(task.getUuid(), priorityPatch(PatchValue.of(TaskPriorityCodes.LOW)));

    assertThat(task.getPriorityId()).as("Prioritaet auf LOW gesetzt").isEqualTo(PRIORITY_ID_LOW);
    assertThat(task.getTaskStatusId()).as("Status bleibt DONE").isEqualTo(STATUS_ID_DONE);
    verifyPriorityHistory(taskId, "NORMAL -> LOW");
    verify(taskRepository).save(task);
    verify(notificationService, never()).emit(any(), any(), any(), any(), any(), any(), any());
  }

  @Test
  @DisplayName(
      "patch_prioritaet_non_member_404_keine_mutation: Guard wirft 404 VOR der Mutation -> keine"
          + " History, kein Save, kein Bump/Invalidate, Prioritaet unveraendert (#183)")
  void patch_prioritaet_non_member_404_keine_mutation() {
    final Long taskId = 193L;
    final Task task = taskWithPriority(taskId, STATUS_ID_OPEN, PRIORITY_ID_NORMAL);
    stubPriorities();
    org.mockito.Mockito.doThrow(new EntityNotFoundException("Aufgabe nicht gefunden."))
        .when(membershipGuard)
        .requireWriteMember(taskId, USER_REF, TENANT_ID);

    final TaskPatchInput highPatch = priorityPatch(PatchValue.of(TaskPriorityCodes.HIGH));

    assertThatThrownBy(() -> service.patch(task.getUuid(), highPatch))
        .isInstanceOf(EntityNotFoundException.class)
        .hasMessage("Aufgabe nicht gefunden.");

    assertThat(task.getPriorityId()).isEqualTo(PRIORITY_ID_NORMAL);
    verifyNoPriorityMutation();
  }

  // ---- Intake #151: DONE-Benachrichtigung beim Schliessen einer Aufgabe -------------------------

  @Test
  @DisplayName(
      "patch_status_nach_done_benachrichtigt_jeden_aktiven_beteiligten_ausser_akteur: Ersteller,"
          + " Zugewiesene und Beteiligte erhalten genau eine DONE-Benachrichtigung, der Akteur"
          + " keine")
  void patch_status_nach_done_benachrichtigt_jeden_aktiven_beteiligten_ausser_akteur() {
    final Long taskId = 151L;
    final Task task = taskWithStatus(taskId, STATUS_ID_OPEN);
    final UUID creatorRef = UUID.randomUUID();
    final UUID assigneeRef = UUID.randomUUID();
    final UUID participantRef = UUID.randomUUID();
    when(participantQueryRepository.findActiveByTaskIds(any()))
        .thenReturn(
            List.of(
                participantRow(creatorRef, true, false, true, null),
                participantRow(USER_REF, false, true, true, null),
                participantRow(assigneeRef, false, true, true, null),
                participantRow(participantRef, false, false, true, null)));

    service.patch(task.getUuid(), statusPatch(TaskStatusCodes.DONE));

    assertThat(task.getTaskStatusId()).as("Status auf DONE gesetzt").isEqualTo(STATUS_ID_DONE);
    for (final UUID recipientRef : List.of(creatorRef, assigneeRef, participantRef)) {
      verify(notificationService, times(1))
          .emit(
              eq(recipientRef),
              eq(taskId),
              eq(NotificationTypeCodes.DONE),
              eq(NotificationSeverityCodes.INFO),
              eq("Die Aufgabe wurde erledigt."),
              eq("Jahresabschluss"),
              eq(USER_REF));
    }
    verify(notificationService, never())
        .emit(eq(USER_REF), any(), any(), any(), any(), any(), any());
    verify(notificationService, times(3)).emit(any(), any(), any(), any(), any(), any(), any());
  }

  @Test
  @DisplayName(
      "patch_status_nach_done_benachrichtigt_ausgetretene_person_nicht: EXIT_KIND gesetzt"
          + " (Austritt/Abmeldung) -> keine DONE-Benachrichtigung")
  void patch_status_nach_done_benachrichtigt_ausgetretene_person_nicht() {
    final Long taskId = 152L;
    final Task task = taskWithStatus(taskId, STATUS_ID_OPEN);
    final UUID creatorRef = UUID.randomUUID();
    final UUID unsubscribedRef = UUID.randomUUID();
    final UUID handedOverRef = UUID.randomUUID();
    when(participantQueryRepository.findActiveByTaskIds(any()))
        .thenReturn(
            List.of(
                participantRow(creatorRef, true, false, true, null),
                participantRow(USER_REF, false, true, true, null),
                participantRow(unsubscribedRef, false, false, true, ExitKind.UNSUBSCRIBED),
                participantRow(handedOverRef, false, false, true, ExitKind.HANDOVER)));

    service.patch(task.getUuid(), statusPatch(TaskStatusCodes.DONE));

    verify(notificationService, times(1))
        .emit(
            eq(creatorRef),
            eq(taskId),
            eq(NotificationTypeCodes.DONE),
            any(),
            any(),
            any(),
            eq(USER_REF));
    verify(notificationService, never())
        .emit(eq(unsubscribedRef), any(), any(), any(), any(), any(), any());
    verify(notificationService, never())
        .emit(eq(handedOverRef), any(), any(), any(), any(), any(), any());
    verify(notificationService, times(1)).emit(any(), any(), any(), any(), any(), any(), any());
  }

  @Test
  @DisplayName(
      "patch_status_nach_done_benachrichtigt_abgemeldete_person_nicht: UNSUBSCRIBED_AT im"
          + " UserState (Archiv-Leser) -> keine DONE-Benachrichtigung")
  void patch_status_nach_done_benachrichtigt_abgemeldete_person_nicht() {
    final Long taskId = 153L;
    final Task task = taskWithStatus(taskId, STATUS_ID_OPEN);
    final UUID creatorRef = UUID.randomUUID();
    final UUID leftRef = UUID.randomUUID();
    final TaskParticipant leftRow = participantRow(leftRef, false, true, true, null);
    when(participantQueryRepository.findActiveByTaskIds(any()))
        .thenReturn(
            List.of(
                participantRow(creatorRef, true, false, true, null),
                participantRow(USER_REF, false, true, true, null),
                leftRow));
    // Der Archiv-Leser-Pfad liefert Personen, die laut Code als "verlassen" gelten (EXIT_KIND
    // gesetzt ODER UNSUBSCRIBED_AT im UserState).
    when(participantQueryRepository.findArchiveReadersByTaskId(taskId))
        .thenReturn(List.of(leftRow));

    service.patch(task.getUuid(), statusPatch(TaskStatusCodes.DONE));

    verify(notificationService, times(1))
        .emit(
            eq(creatorRef),
            eq(taskId),
            eq(NotificationTypeCodes.DONE),
            any(),
            any(),
            any(),
            eq(USER_REF));
    verify(notificationService, never())
        .emit(eq(leftRef), any(), any(), any(), any(), any(), any());
    verify(notificationService, times(1)).emit(any(), any(), any(), any(), any(), any(), any());
  }

  @Test
  @DisplayName(
      "patch_status_nach_done_benachrichtigt_person_mit_mehreren_rollen_genau_einmal: Ersteller +"
          + " Zugewiesener + Beteiligter in einer Person -> genau eine DONE-Benachrichtigung")
  void patch_status_nach_done_benachrichtigt_person_mit_mehreren_rollen_genau_einmal() {
    final Long taskId = 154L;
    final Task task = taskWithStatus(taskId, STATUS_ID_OPEN);
    final UUID multiRoleRef = UUID.randomUUID();
    // Zusaetzlich defensiv: dieselbe Person doppelt geliefert -> trotzdem nur eine
    // Benachrichtigung.
    when(participantQueryRepository.findActiveByTaskIds(any()))
        .thenReturn(
            List.of(
                participantRow(USER_REF, false, true, true, null),
                participantRow(multiRoleRef, true, true, true, null),
                participantRow(multiRoleRef, true, true, true, null)));

    service.patch(task.getUuid(), statusPatch(TaskStatusCodes.DONE));

    verify(notificationService, times(1))
        .emit(
            eq(multiRoleRef),
            eq(taskId),
            eq(NotificationTypeCodes.DONE),
            any(),
            any(),
            any(),
            eq(USER_REF));
    verify(notificationService, times(1)).emit(any(), any(), any(), any(), any(), any(), any());
  }

  @Test
  @DisplayName(
      "patch_status_nach_done_liest_beteiligte_vor_task_save_und_emittiert_danach: Lock-Reihenfolge"
          + " (Membership-Read vor TASK-save) bleibt gewahrt")
  void patch_status_nach_done_liest_beteiligte_vor_task_save_und_emittiert_danach() {
    final Long taskId = 155L;
    final Task task = taskWithStatus(taskId, STATUS_ID_OPEN);
    final UUID creatorRef = UUID.randomUUID();
    when(participantQueryRepository.findActiveByTaskIds(any()))
        .thenReturn(
            List.of(
                participantRow(creatorRef, true, false, true, null),
                participantRow(USER_REF, false, true, true, null)));

    service.patch(task.getUuid(), statusPatch(TaskStatusCodes.DONE));

    final org.mockito.InOrder order =
        inOrder(participantQueryRepository, taskRepository, notificationService);
    order.verify(participantQueryRepository).findActiveByTaskIds(any());
    order.verify(taskRepository).save(task);
    order
        .verify(notificationService)
        .emit(
            eq(creatorRef), eq(taskId), eq(NotificationTypeCodes.DONE), any(), any(), any(), any());
  }

  @Test
  @DisplayName(
      "patch_ohne_statuswechsel_loest_keine_done_benachrichtigung_aus: nur Titel -> keine"
          + " Benachrichtigung")
  void patch_ohne_statuswechsel_loest_keine_done_benachrichtigung_aus() {
    final Long taskId = 156L;
    final Task task = taskWithStatus(taskId, STATUS_ID_OPEN);
    stubCreatorAndActor();

    service.patch(
        task.getUuid(),
        new TaskPatchInput(
            PatchValue.of("Neuer Titel"),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            List.of(),
            List.of()));

    verify(taskRepository).save(task);
    verify(notificationService, never()).emit(any(), any(), any(), any(), any(), any(), any());
  }

  @Test
  @DisplayName(
      "patch_status_done_bei_bereits_erledigter_aufgabe_loest_keine_benachrichtigung_aus:"
          + " DONE -> DONE ist kein Uebergang")
  void patch_status_done_bei_bereits_erledigter_aufgabe_loest_keine_benachrichtigung_aus() {
    final Long taskId = 157L;
    final Task task = taskWithStatus(taskId, STATUS_ID_DONE);
    stubCreatorAndActor();

    service.patch(task.getUuid(), statusPatch(TaskStatusCodes.DONE));

    assertThat(task.getTaskStatusId()).isEqualTo(STATUS_ID_DONE);
    verify(notificationService, never()).emit(any(), any(), any(), any(), any(), any(), any());
  }

  @Test
  @DisplayName(
      "patch_status_nach_abgebrochen_loest_keine_done_benachrichtigung_aus: OPEN -> CANCELLED"
          + " (Intake #157: stattdessen CANCELLED, nie DONE)")
  void patch_status_nach_abgebrochen_loest_keine_done_benachrichtigung_aus() {
    final Long taskId = 158L;
    final Task task = taskWithStatus(taskId, STATUS_ID_OPEN);
    stubCreatorAndActor();

    service.patch(task.getUuid(), statusPatch(TaskStatusCodes.CANCELLED));

    assertThat(task.getTaskStatusId()).isEqualTo(STATUS_ID_CANCELLED);
    verify(notificationService, never())
        .emit(any(), any(), eq(NotificationTypeCodes.DONE), any(), any(), any(), any());
  }

  @Test
  @DisplayName(
      "patch_status_wiederoeffnen_loest_keine_done_benachrichtigung_aus: DONE -> OPEN (Reopen)")
  void patch_status_wiederoeffnen_loest_keine_done_benachrichtigung_aus() {
    final Long taskId = 159L;
    final Task task = taskWithStatus(taskId, STATUS_ID_DONE);
    stubCreatorAndActor();

    service.patch(task.getUuid(), statusPatch(TaskStatusCodes.OPEN));

    assertThat(task.getTaskStatusId()).isEqualTo(STATUS_ID_OPEN);
    verify(notificationService, never()).emit(any(), any(), any(), any(), any(), any(), any());
  }

  // ---- Intake #157: CANCELLED-Benachrichtigung beim Abbrechen einer Aufgabe ---------------------

  @Test
  @DisplayName(
      "patch_status_nach_cancelled_benachrichtigt_jeden_aktiven_beteiligten_ausser_akteur:"
          + " Ersteller, Zugewiesene und Beteiligte erhalten genau eine CANCELLED-Benachrichtigung,"
          + " der Akteur keine")
  void patch_status_nach_cancelled_benachrichtigt_jeden_aktiven_beteiligten_ausser_akteur() {
    final Long taskId = 171L;
    final Task task = taskWithStatus(taskId, STATUS_ID_OPEN);
    final UUID creatorRef = UUID.randomUUID();
    final UUID assigneeRef = UUID.randomUUID();
    final UUID participantRef = UUID.randomUUID();
    when(participantQueryRepository.findActiveByTaskIds(any()))
        .thenReturn(
            List.of(
                participantRow(creatorRef, true, false, true, null),
                participantRow(USER_REF, false, true, true, null),
                participantRow(assigneeRef, false, true, true, null),
                participantRow(participantRef, false, false, true, null)));

    service.patch(task.getUuid(), statusPatch(TaskStatusCodes.CANCELLED));

    assertThat(task.getTaskStatusId()).isEqualTo(STATUS_ID_CANCELLED);
    for (final UUID recipientRef : List.of(creatorRef, assigneeRef, participantRef)) {
      verify(notificationService, times(1))
          .emit(
              eq(recipientRef),
              eq(taskId),
              eq(NotificationTypeCodes.CANCELLED),
              eq(NotificationSeverityCodes.INFO),
              eq("Die Aufgabe wurde abgebrochen."),
              eq("Jahresabschluss"),
              eq(USER_REF));
    }
    verify(notificationService, never())
        .emit(eq(USER_REF), any(), any(), any(), any(), any(), any());
    verify(notificationService, times(3)).emit(any(), any(), any(), any(), any(), any(), any());
  }

  @Test
  @DisplayName(
      "patch_status_nach_cancelled_benachrichtigt_ausgetretene_und_abgemeldete_nicht: EXIT_KIND"
          + " gesetzt oder UNSUBSCRIBED_AT (Archiv-Leser) -> keine CANCELLED-Benachrichtigung"
          + " (gemeinsame Empfaengerermittlung mit DONE)")
  void patch_status_nach_cancelled_benachrichtigt_ausgetretene_und_abgemeldete_nicht() {
    final Long taskId = 172L;
    final Task task = taskWithStatus(taskId, STATUS_ID_OPEN);
    final UUID creatorRef = UUID.randomUUID();
    final UUID unsubscribedRef = UUID.randomUUID();
    final UUID handedOverRef = UUID.randomUUID();
    final UUID leftRef = UUID.randomUUID();
    final TaskParticipant leftRow = participantRow(leftRef, false, true, true, null);
    when(participantQueryRepository.findActiveByTaskIds(any()))
        .thenReturn(
            List.of(
                participantRow(creatorRef, true, false, true, null),
                participantRow(USER_REF, false, true, true, null),
                participantRow(unsubscribedRef, false, false, true, ExitKind.UNSUBSCRIBED),
                participantRow(handedOverRef, false, false, true, ExitKind.HANDOVER),
                leftRow));
    when(participantQueryRepository.findArchiveReadersByTaskId(taskId))
        .thenReturn(List.of(leftRow));

    service.patch(task.getUuid(), statusPatch(TaskStatusCodes.CANCELLED));

    verify(notificationService, times(1))
        .emit(
            eq(creatorRef),
            eq(taskId),
            eq(NotificationTypeCodes.CANCELLED),
            any(),
            any(),
            any(),
            eq(USER_REF));
    verify(notificationService, times(1)).emit(any(), any(), any(), any(), any(), any(), any());
  }

  @Test
  @DisplayName(
      "patch_status_nach_cancelled_liest_beteiligte_vor_task_save_und_emittiert_danach:"
          + " Lock-Reihenfolge (Membership-Read vor TASK-save) bleibt gewahrt")
  void patch_status_nach_cancelled_liest_beteiligte_vor_task_save_und_emittiert_danach() {
    final Long taskId = 173L;
    final Task task = taskWithStatus(taskId, STATUS_ID_OPEN);
    final UUID creatorRef = UUID.randomUUID();
    when(participantQueryRepository.findActiveByTaskIds(any()))
        .thenReturn(
            List.of(
                participantRow(creatorRef, true, false, true, null),
                participantRow(USER_REF, false, true, true, null)));

    service.patch(task.getUuid(), statusPatch(TaskStatusCodes.CANCELLED));

    final org.mockito.InOrder order =
        inOrder(participantQueryRepository, taskRepository, notificationService);
    order.verify(participantQueryRepository).findActiveByTaskIds(any());
    order.verify(taskRepository).save(task);
    order
        .verify(notificationService)
        .emit(
            eq(creatorRef),
            eq(taskId),
            eq(NotificationTypeCodes.CANCELLED),
            any(),
            any(),
            any(),
            any());
  }

  @Test
  @DisplayName(
      "patch_status_cancelled_bei_bereits_abgebrochener_aufgabe_loest_keine_benachrichtigung_aus:"
          + " CANCELLED -> CANCELLED ist kein Uebergang")
  void patch_status_cancelled_bei_bereits_abgebrochener_aufgabe_loest_keine_benachrichtigung_aus() {
    final Long taskId = 174L;
    final Task task = taskWithStatus(taskId, STATUS_ID_CANCELLED);
    stubCreatorAndActor();

    service.patch(task.getUuid(), statusPatch(TaskStatusCodes.CANCELLED));

    assertThat(task.getTaskStatusId()).isEqualTo(STATUS_ID_CANCELLED);
    verify(notificationService, never()).emit(any(), any(), any(), any(), any(), any(), any());
  }

  @Test
  @DisplayName(
      "patch_status_von_done_nach_cancelled_loest_cancelled_benachrichtigung_aus: jeder Uebergang"
          + " in CANCELLED zaehlt (wie bei DONE), genau eine CANCELLED, keine DONE")
  void patch_status_von_done_nach_cancelled_loest_cancelled_benachrichtigung_aus() {
    final Long taskId = 175L;
    final Task task = taskWithStatus(taskId, STATUS_ID_DONE);
    final UUID creatorRef = UUID.randomUUID();
    when(participantQueryRepository.findActiveByTaskIds(any()))
        .thenReturn(
            List.of(
                participantRow(creatorRef, true, false, true, null),
                participantRow(USER_REF, false, true, true, null)));

    service.patch(task.getUuid(), statusPatch(TaskStatusCodes.CANCELLED));

    verify(notificationService, times(1))
        .emit(
            eq(creatorRef),
            eq(taskId),
            eq(NotificationTypeCodes.CANCELLED),
            eq(NotificationSeverityCodes.INFO),
            eq("Die Aufgabe wurde abgebrochen."),
            any(),
            eq(USER_REF));
    verify(notificationService, times(1)).emit(any(), any(), any(), any(), any(), any(), any());
  }

  @Test
  @DisplayName(
      "patch_status_von_cancelled_nach_done_loest_done_benachrichtigung_aus: bestehende"
          + " DONE-Logik (jeder Uebergang in DONE) bleibt unveraendert, keine CANCELLED")
  void patch_status_von_cancelled_nach_done_loest_done_benachrichtigung_aus() {
    final Long taskId = 176L;
    final Task task = taskWithStatus(taskId, STATUS_ID_CANCELLED);
    final UUID creatorRef = UUID.randomUUID();
    when(participantQueryRepository.findActiveByTaskIds(any()))
        .thenReturn(
            List.of(
                participantRow(creatorRef, true, false, true, null),
                participantRow(USER_REF, false, true, true, null)));

    service.patch(task.getUuid(), statusPatch(TaskStatusCodes.DONE));

    verify(notificationService, times(1))
        .emit(
            eq(creatorRef),
            eq(taskId),
            eq(NotificationTypeCodes.DONE),
            any(),
            any(),
            any(),
            eq(USER_REF));
    verify(notificationService, times(1)).emit(any(), any(), any(), any(), any(), any(), any());
  }

  @Test
  @DisplayName(
      "patch_status_wiederoeffnen_aus_cancelled_loest_keine_benachrichtigung_aus: CANCELLED ->"
          + " OPEN (Reopen)")
  void patch_status_wiederoeffnen_aus_cancelled_loest_keine_benachrichtigung_aus() {
    final Long taskId = 177L;
    final Task task = taskWithStatus(taskId, STATUS_ID_CANCELLED);
    stubCreatorAndActor();

    service.patch(task.getUuid(), statusPatch(TaskStatusCodes.OPEN));

    assertThat(task.getTaskStatusId()).isEqualTo(STATUS_ID_OPEN);
    verify(notificationService, never()).emit(any(), any(), any(), any(), any(), any(), any());
  }

  // ---- Intake #158: Stummgeschaltete Aufgabe unterdrueckt DONE und CANCELLED -------------------

  @Test
  @DisplayName(
      "patch_status_done_benachrichtigt_stumme_beteiligte_nicht: wer die Aufgabe stummgeschaltet"
          + " hat, erhaelt kein DONE; Mute-Lesung gebuendelt (1 Query) VOR dem TASK-save")
  void patch_status_done_benachrichtigt_stumme_beteiligte_nicht() {
    final Long taskId = 178L;
    final Task task = taskWithStatus(taskId, STATUS_ID_OPEN);
    final UUID creatorRef = UUID.randomUUID();
    final UUID mutedRef = UUID.randomUUID();
    when(participantQueryRepository.findActiveByTaskIds(any()))
        .thenReturn(
            List.of(
                participantRow(creatorRef, true, false, true, null),
                participantRow(USER_REF, false, true, true, null),
                participantRow(mutedRef, false, true, true, null)));
    when(userStateQueryRepository.findMutedByTaskId(eq(taskId)))
        .thenReturn(List.of(mutedState(mutedRef, taskId)));

    service.patch(task.getUuid(), statusPatch(TaskStatusCodes.DONE));

    verify(notificationService, times(1))
        .emit(
            eq(creatorRef),
            eq(taskId),
            eq(NotificationTypeCodes.DONE),
            any(),
            any(),
            any(),
            eq(USER_REF));
    verify(notificationService, never())
        .emit(eq(mutedRef), any(), any(), any(), any(), any(), any());
    final org.mockito.InOrder order = inOrder(userStateQueryRepository, taskRepository);
    order.verify(userStateQueryRepository, times(1)).findMutedByTaskId(eq(taskId));
    order.verify(taskRepository).save(task);
  }

  @Test
  @DisplayName(
      "patch_status_cancelled_benachrichtigt_stumme_beteiligte_nicht: gemeinsame"
          + " Empfaengerermittlung mit DONE filtert stumme Personen auch beim Abbrechen")
  void patch_status_cancelled_benachrichtigt_stumme_beteiligte_nicht() {
    final Long taskId = 179L;
    final Task task = taskWithStatus(taskId, STATUS_ID_OPEN);
    final UUID creatorRef = UUID.randomUUID();
    when(participantQueryRepository.findActiveByTaskIds(any()))
        .thenReturn(
            List.of(
                participantRow(creatorRef, true, false, true, null),
                participantRow(USER_REF, false, true, true, null)));
    when(userStateQueryRepository.findMutedByTaskId(eq(taskId)))
        .thenReturn(List.of(mutedState(creatorRef, taskId)));

    service.patch(task.getUuid(), statusPatch(TaskStatusCodes.CANCELLED));

    assertThat(task.getTaskStatusId()).isEqualTo(STATUS_ID_CANCELLED);
    verify(notificationService, never()).emit(any(), any(), any(), any(), any(), any(), any());
  }

  @Test
  @DisplayName(
      "patch_ohne_statuswechsel_liest_keinen_mute_zustand: ohne Statusbenachrichtigung keine"
          + " zusaetzliche Query")
  void patch_ohne_statuswechsel_liest_keinen_mute_zustand() {
    final Long taskId = 180L;
    final Task task = taskWithStatus(taskId, STATUS_ID_OPEN);
    stubCreatorAndActor();

    service.patch(
        task.getUuid(),
        new TaskPatchInput(
            PatchValue.of("Neuer Titel"),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            List.of(),
            List.of()));

    verify(userStateQueryRepository, never()).findMutedByTaskId(any());
  }

  /** Aktiver, stummgeschalteter UserState (Intake #158). */
  private static TaskUserState mutedState(final UUID userRef, final Long taskId) {
    final TaskUserState state = new TaskUserState();
    state.setTaskId(taskId);
    state.setUserRef(userRef);
    state.setMuted(true);
    return state;
  }

  // ---- Intake #153, Thema 5 Teil 2: DONE/CANCELLED an fremde Mitglieder in ihrer Firma X ------

  private static final long FIRM_X = 888L;
  private static final UUID X_MEMBER = UUID.fromString("00000059-0000-0059-0000-0000000005d1");
  private static final UUID X_LOUD = UUID.fromString("00000059-0000-0059-0000-0000000005d2");

  @Test
  @DisplayName("#153 DONE an fremdes Mitglied landet in seiner Firma X, Bump und Signal dort")
  void i153_done_to_foreign_member_lands_in_firm_x() {
    verifyStatusLandsInFirmX(
        5301L, TaskStatusCodes.DONE, NotificationTypeCodes.DONE, "Die Aufgabe wurde erledigt.");
  }

  @Test
  @DisplayName("#153 CANCELLED an fremdes Mitglied landet in seiner Firma X, Bump und Signal dort")
  void i153_cancelled_to_foreign_member_lands_in_firm_x() {
    verifyStatusLandsInFirmX(
        5302L,
        TaskStatusCodes.CANCELLED,
        NotificationTypeCodes.CANCELLED,
        "Die Aufgabe wurde abgebrochen.");
  }

  @Test
  @DisplayName("#153 DONE: fremd stummes Mitglied bekommt nichts, bleibt aber in Bump und Signal")
  void i153_done_muted_foreign_member_is_suppressed_but_signalled() {
    verifyMutedForeignMemberSuppressed(5303L, TaskStatusCodes.DONE, NotificationTypeCodes.DONE);
  }

  @Test
  @DisplayName(
      "#153 CANCELLED: fremd stummes Mitglied bekommt nichts, bleibt aber in Bump und Signal")
  void i153_cancelled_muted_foreign_member_is_suppressed_but_signalled() {
    verifyMutedForeignMemberSuppressed(
        5304L, TaskStatusCodes.CANCELLED, NotificationTypeCodes.CANCELLED);
  }

  @Test
  @DisplayName("#153 DONE: steht der Akteur in der fremden Liste, bekommt er in X nichts")
  void i153_done_does_not_notify_actor_listed_among_foreign_members() {
    final Long taskId = 5305L;
    final Task task = taskWithStatus(taskId, STATUS_ID_OPEN);
    final List<String> emitted = captureEmitTenants();
    when(foreignRecipientReader.memberRecipients(taskId, TENANT_ID))
        .thenReturn(new ForeignRecipients(Map.of(FIRM_X, List.of(USER_REF, X_MEMBER)), Map.of()));
    when(foreignRecipientReader.readers(taskId, TENANT_ID))
        .thenReturn(Map.of(FIRM_X, List.of(USER_REF, X_MEMBER)));

    service.patch(task.getUuid(), statusPatch(TaskStatusCodes.DONE));

    assertThat(emitted).containsExactly(FIRM_X + "/" + X_MEMBER + "/" + NotificationTypeCodes.DONE);
    verify(notificationService, never())
        .emit(eq(USER_REF), any(), any(), any(), any(), any(), any());
  }

  @Test
  @DisplayName(
      "#153 B2 Entscheid Punkt 24: DONE durch fremden Akteur (X, u) -> weder (D, u) noch (Y, u)"
          + " werden benachrichtigt (eigene Handlung, Vergleich nur ueber die UUID)")
  void i153_done_by_foreign_actor_notifies_same_uuid_in_no_tenant() {
    final Task task = givenForeignWrite();
    task.setTitle("Jahresabschluss");
    task.setTaskStatusId(STATUS_ID_OPEN);
    when(participantQueryRepository.findActiveByTaskIds(any()))
        .thenReturn(List.of(participantRow(USER_REF, false, true, true, null)));
    when(foreignRecipientReader.memberRecipients(FOREIGN_TASK_ID, FOREIGN_TASK_TENANT_ID))
        .thenReturn(
            new ForeignRecipients(
                Map.of(TENANT_ID, List.of(USER_REF), 889L, List.of(USER_REF)), Map.of()));

    service.patch(FOREIGN_TASK_UUID, statusPatch(TaskStatusCodes.DONE));

    assertThat(task.getTaskStatusId()).isEqualTo(STATUS_ID_DONE);
    verify(notificationService, never()).emit(any(), any(), any(), any(), any(), any(), any());
  }

  @Test
  @DisplayName("#153 PATCH ohne Statuswechsel (nur Titel) liest keine fremden Mitglieder")
  void i153_patch_without_status_change_does_not_read_foreign_members() {
    final Long taskId = 5306L;
    final Task task = taskWithStatus(taskId, STATUS_ID_OPEN);
    stubCreatorAndActor();

    service.patch(task.getUuid(), titlePatch("Neuer Titel"));

    verify(taskRepository).save(task);
    verify(foreignRecipientReader, never()).memberRecipients(anyLong(), anyLong());
    verify(notificationService, never()).emit(any(), any(), any(), any(), any(), any(), any());
  }

  @Test
  @DisplayName("#153 DONE -> DONE ist kein Uebergang: keine fremden Mitglieder gelesen")
  void i153_done_to_done_does_not_read_foreign_members() {
    final Long taskId = 5307L;
    final Task task = taskWithStatus(taskId, STATUS_ID_DONE);
    stubCreatorAndActor();

    service.patch(task.getUuid(), statusPatch(TaskStatusCodes.DONE));

    verify(foreignRecipientReader, never()).memberRecipients(anyLong(), anyLong());
    verify(notificationService, never()).emit(any(), any(), any(), any(), any(), any(), any());
  }

  /**
   * Ein fremdes Mitglied in Firma X: Benachrichtigung unter Mandant X (Akteur = aktueller
   * Benutzer), Bump und Signal in X, nichts davon im Mandanten der Aufgabe.
   */
  private void verifyStatusLandsInFirmX(
      final Long taskId, final String statusCode, final String typeCode, final String text) {
    final Task task = taskWithStatus(taskId, STATUS_ID_OPEN);
    final List<String> emitted = captureEmitTenants();
    when(foreignRecipientReader.memberRecipients(taskId, TENANT_ID))
        .thenReturn(new ForeignRecipients(Map.of(FIRM_X, List.of(X_MEMBER)), Map.of()));
    when(foreignRecipientReader.readers(taskId, TENANT_ID))
        .thenReturn(Map.of(FIRM_X, List.of(X_MEMBER)));

    service.patch(task.getUuid(), statusPatch(statusCode));

    assertThat(emitted).containsExactly(FIRM_X + "/" + X_MEMBER + "/" + typeCode);
    verify(notificationService, times(1))
        .emit(
            eq(X_MEMBER),
            eq(taskId),
            eq(typeCode),
            eq(NotificationSeverityCodes.INFO),
            eq(text),
            eq("Jahresabschluss"),
            eq(USER_REF));
    verify(inboxGenerationService).bumpSorted(eq(FIRM_X), argThat(c -> c.contains(X_MEMBER)));
    verify(inboxSignalService).invalidate(eq(FIRM_X), argThat(c -> c.contains(X_MEMBER)));
    verify(inboxGenerationService, never()).bumpSorted(eq(TENANT_ID), any());
    verify(inboxSignalService, never()).invalidate(eq(TENANT_ID), any());
  }

  /**
   * Zwei fremde Mitglieder in X, eines stumm: nur das laute bekommt die Benachrichtigung, beide
   * bleiben in Bump und Signal.
   */
  private void verifyMutedForeignMemberSuppressed(
      final Long taskId, final String statusCode, final String typeCode) {
    final Task task = taskWithStatus(taskId, STATUS_ID_OPEN);
    final List<String> emitted = captureEmitTenants();
    when(foreignRecipientReader.memberRecipients(taskId, TENANT_ID))
        .thenReturn(
            new ForeignRecipients(
                Map.of(FIRM_X, List.of(X_MEMBER, X_LOUD)), Map.of(FIRM_X, Set.of(X_MEMBER))));
    when(foreignRecipientReader.readers(taskId, TENANT_ID))
        .thenReturn(Map.of(FIRM_X, List.of(X_MEMBER, X_LOUD)));

    service.patch(task.getUuid(), statusPatch(statusCode));

    assertThat(emitted).containsExactly(FIRM_X + "/" + X_LOUD + "/" + typeCode);
    verify(notificationService, never())
        .emit(eq(X_MEMBER), any(), any(), any(), any(), any(), any());
    verify(inboxGenerationService)
        .bumpSorted(eq(FIRM_X), argThat(c -> c.contains(X_MEMBER) && c.contains(X_LOUD)));
    verify(inboxSignalService)
        .invalidate(eq(FIRM_X), argThat(c -> c.contains(X_MEMBER) && c.contains(X_LOUD)));
  }

  /** Haelt je Benachrichtigung "Mandant/Empfaenger/Typ" fest (Mandant = Kontext beim Emit). */
  private List<String> captureEmitTenants() {
    final List<String> seen = new ArrayList<>();
    when(notificationService.emit(any(), any(), any(), any(), any(), any(), any()))
        .thenAnswer(
            inv -> {
              final Long tenant = TenantContextHolder.getTenant().map(TenantInfo::id).orElse(null);
              seen.add(tenant + "/" + inv.getArgument(0) + "/" + inv.getArgument(2));
              return UUID.randomUUID();
            });
    return seen;
  }

  // ---- Surrogat-sichere Truncation (Codex Re-Gate 93781f4, Finding #1) --------------------

  @Test
  @DisplayName(
      "truncate_zerschneidet_kein_surrogatpaar_vor_ellipse: "
          + "Emoji am Kappungsrand -> kein ungepaartes High-Surrogate vor der Ellipse")
  void truncate_zerschneidet_kein_surrogatpaar_vor_ellipse() {
    // max=500 -> Inhalt wird bei max-3=497 gekappt (plus "..."). Das Emoji (U+1F600 = D83D DE00)
    // sitzt so, dass sein High-Surrogate das letzte eingeschlossene Zeichen (Index 496) waere und
    // das Low-Surrogate (497) abgeschnitten wuerde -> ungepaartes Surrogat vor der Ellipse.
    final String emoji = "😀";
    final String value = "a".repeat(496) + emoji + "b".repeat(50);

    final String result = TaskCommandService.truncate(value, 500);

    assertThat(result).endsWith("...");
    final String body = result.substring(0, result.length() - 3);
    assertThat(Character.isHighSurrogate(body.charAt(body.length() - 1)))
        .as("kein ungepaartes High-Surrogate vor der Ellipse")
        .isFalse();
    assertThat(result.codePoints().anyMatch(cp -> cp == 0xD83D || cp == 0xDE00))
        .as("kein halbes Surrogat im Ergebnis")
        .isFalse();
  }

  @Test
  @DisplayName("truncate_null_kurz_und_vollstaendiges_paar_bleiben_intakt")
  void truncate_null_kurz_und_vollstaendiges_paar_bleiben_intakt() {
    assertThat(TaskCommandService.truncate(null, 500)).isNull();
    assertThat(TaskCommandService.truncate("kurz", 500)).isEqualTo("kurz");
    // Emoji endet VOR der Kappungsgrenze -> vollstaendiges Paar bleibt erhalten, Ellipse
    // angehaengt.
    final String value = "a".repeat(400) + "😀" + "b".repeat(200);
    final String result = TaskCommandService.truncate(value, 500);
    assertThat(result).endsWith("...");
    assertThat(result.codePoints().filter(cp -> cp == 0x1F600).count()).isEqualTo(1L);
  }

  // ---- Intake #190 (Task 10): Erwaehnungen in der Beschreibung --------------------------------

  /** Text der MENTION aus der Beschreibung (gleicher Typ wie im Kommentar, eigener Text). */
  private static final String DESCRIPTION_MENTION_TEXT =
      "Du wurdest in der Aufgabenbeschreibung erwaehnt.";

  /**
   * Opake Kandidaten aus {@code resolve}: nur im Dienst erzeugbar (privater Konstruktor), hier ein
   * Mock, den der PATCH unveraendert an {@code admit} reicht.
   */
  private final MentionRecipientService.Candidates mentionCandidates =
      org.mockito.Mockito.mock(MentionRecipientService.Candidates.class);

  @Test
  @DisplayName(
      "i190_description_mentions_resolve_before_mutation_admit_before_save: PATCH Titel und"
          + " description mit mentions und divisionMentions -> resolve (Akteur, excludedRecipient"
          + " null) vor dem ersten Verlaufseintrag, admit nach den Mutationen und vor dem"
          + " TASK-save, danach je Ziel eine MENTION mit dem Beschreibungstext; Bump und Signal"
          + " auch fuer Aufgenommene")
  void i190_description_mentions_resolve_before_mutation_admit_before_save() {
    final Long taskId = 590L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    task.setDescription("Alt");
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    when(taskRepository.save(any(Task.class))).thenReturn(task);
    stubActiveReader(taskId);
    final UUID memberRef = UUID.randomUUID();
    final UUID admittedRef = UUID.randomUUID();
    final UUID divisionRef = UUID.randomUUID();
    stubMentions(new MentionRecipients(Set.of(memberRef, admittedRef), Set.of(admittedRef)));

    service.patch(
        task.getUuid(),
        new TaskPatchInput(
            PatchValue.of("Neuer Titel"),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.of("Neu"),
            PatchValue.absent(),
            List.of(memberRef),
            List.of(divisionRef)));

    verify(mentionRecipientService)
        .resolve(
            eq(taskId),
            eq(TENANT_ID),
            eq(USER_REF),
            org.mockito.ArgumentMatchers.isNull(),
            eq(List.of(memberRef)),
            eq(List.of(divisionRef)));
    verify(mentionRecipientService).admit(mentionCandidates);
    assertThat(task.getDescription()).isEqualTo("Neu");

    final org.mockito.InOrder order =
        inOrder(mentionRecipientService, historyService, taskRepository, notificationService);
    order.verify(mentionRecipientService).resolve(any(), anyLong(), any(), any(), any(), any());
    order
        .verify(historyService)
        .record(eq(taskId), eq(TENANT_ID), eq(USER_REF), eq("Titel geaendert"), any());
    order
        .verify(historyService)
        .record(
            eq(taskId),
            eq(TENANT_ID),
            eq(USER_REF),
            eq("Beschreibung geaendert"),
            eq("3 -> 3 Zeichen"));
    order.verify(mentionRecipientService).admit(mentionCandidates);
    order.verify(taskRepository).save(task);
    order
        .verify(notificationService, times(2))
        .emit(
            any(),
            eq(taskId),
            eq(NotificationTypeCodes.MENTION),
            any(),
            any(),
            any(),
            eq(USER_REF));

    verifyDescriptionMention(memberRef, taskId, task.getTitle());
    verifyDescriptionMention(admittedRef, taskId, task.getTitle());
    verify(notificationService, never())
        .emit(eq(USER_REF), any(), any(), any(), any(), any(), any());

    @SuppressWarnings("unchecked")
    final ArgumentCaptor<Collection<UUID>> bumped = ArgumentCaptor.forClass(Collection.class);
    verify(inboxGenerationService).bumpSorted(eq(TENANT_ID), bumped.capture());
    assertThat(bumped.getValue())
        .as("Leser und die per Erwaehnung Aufgenommenen")
        .contains(USER_REF, admittedRef);
    @SuppressWarnings("unchecked")
    final ArgumentCaptor<Collection<UUID>> signalled = ArgumentCaptor.forClass(Collection.class);
    verify(inboxSignalService).invalidate(eq(TENANT_ID), signalled.capture());
    assertThat(signalled.getValue()).contains(USER_REF, admittedRef);
  }

  @Test
  @DisplayName(
      "i190_description_cleared_with_mentions_still_notifies: description null (Beschreibung"
          + " leeren) mit mentions ist erlaubt und benachrichtigt die Ziele")
  void i190_description_cleared_with_mentions_still_notifies() {
    final Long taskId = 591L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    task.setDescription("Alt");
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    when(taskRepository.save(any(Task.class))).thenReturn(task);
    final UUID memberRef = UUID.randomUUID();
    stubMentions(new MentionRecipients(Set.of(memberRef), Set.of()));

    service.patch(task.getUuid(), descriptionPatch(PatchValue.ofNull(), List.of(memberRef), null));

    assertThat(task.getDescription()).isNull();
    verifyDescriptionMention(memberRef, taskId, task.getTitle());
  }

  @Test
  @DisplayName(
      "#153 B3: Erwaehnung in der Beschreibung erreicht dieselbe Person in Firma X und in Firma Y"
          + " (je (Mandant, UUID) eine MENTION in der jeweiligen Firma)")
  void i153_description_mention_reaches_same_person_in_two_firms() {
    final Long taskId = 594L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    task.setDescription("Alt");
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    when(taskRepository.save(any(Task.class))).thenReturn(task);
    final UUID foreignRef = UUID.randomUUID();
    stubMentions(
        new MentionRecipients(
            Set.of(),
            Set.of(),
            Set.of(
                new de.brasi.nova.taskmanagement.participant.Recipient(889L, foreignRef),
                new de.brasi.nova.taskmanagement.participant.Recipient(FIRM_X, foreignRef))));
    final List<String> emitted = captureEmitTenants();

    service.patch(
        task.getUuid(), descriptionPatch(PatchValue.of("Neu"), List.of(foreignRef), null));

    assertThat(emitted)
        .containsExactly(
            FIRM_X + "/" + foreignRef + "/" + NotificationTypeCodes.MENTION,
            889L + "/" + foreignRef + "/" + NotificationTypeCodes.MENTION);
  }

  @Test
  @DisplayName(
      "i190_patch_without_mentions_does_not_resolve: PATCH description ohne Erwaehnungen -> weder"
          + " resolve noch admit, keine MENTION (Verhalten wie bisher)")
  void i190_patch_without_mentions_does_not_resolve() {
    final Long taskId = 592L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    when(taskRepository.save(any(Task.class))).thenReturn(task);
    stubActiveReader(taskId);

    service.patch(task.getUuid(), descriptionPatch(PatchValue.of("Nur Text"), List.of(), null));

    verify(mentionRecipientService, never()).resolve(any(), anyLong(), any(), any(), any(), any());
    verify(mentionRecipientService, never()).admit(any());
    verify(notificationService, never()).emit(any(), any(), any(), any(), any(), any(), any());
    verify(taskRepository).save(task);
  }

  @Test
  @DisplayName(
      "i190_resolve_400_before_any_write: wirft resolve 400 (unbekannte Abteilung), ist vor jeder"
          + " Schreibung Schluss: kein Verlauf, keine Tag-Aenderung, keine Aufnahme, kein"
          + " TASK-save, keine Benachrichtigung, kein Bump, kein Signal; die Aufgabe bleibt"
          + " unveraendert")
  void i190_resolve_400_before_any_write() {
    final Long taskId = 593L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    task.setDescription("Alt");
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    when(taskRepository.save(any(Task.class))).thenReturn(task);
    stubActiveReader(taskId);
    when(mentionRecipientService.resolve(any(), anyLong(), any(), any(), any(), any()))
        .thenThrow(new EntityValidationException("Unbekannte oder nicht aktive Abteilung."));

    assertThatThrownBy(
            () ->
                service.patch(
                    task.getUuid(),
                    new TaskPatchInput(
                        PatchValue.of("Neuer Titel"),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.of(Set.of(UUID.randomUUID())),
                        PatchValue.absent(),
                        PatchValue.of("Neu"),
                        PatchValue.absent(),
                        null,
                        List.of(UUID.randomUUID()))))
        .isInstanceOf(EntityValidationException.class)
        .hasMessage("Unbekannte oder nicht aktive Abteilung.");

    // Keine save- und keine Verlaufs-Aufrufe, kein Bump, kein Signal, keine Benachrichtigung.
    verifyNoPriorityMutation();
    org.mockito.Mockito.verifyNoInteractions(tagAssignmentQueryRepository, tagRepository);
    verify(mentionRecipientService, never()).admit(any());
    assertThat(task.getTitle()).as("Titel nicht gesetzt").isEqualTo("Testtitel");
    assertThat(task.getDescription()).as("Beschreibung nicht gesetzt").isEqualTo("Alt");
  }

  @Test
  @DisplayName(
      "i190_invalid_priority_rejected_before_resolve: ungueltiger priorityCode zusammen mit"
          + " description und mentions -> 400 der Prioritaet, resolve und admit werden nie"
          + " gerufen")
  void i190_invalid_priority_rejected_before_resolve() {
    final Long taskId = 594L;
    final Task task = taskWithPriority(taskId, STATUS_ID_OPEN, PRIORITY_ID_NORMAL);
    stubPriorities();
    when(resolver.resolveTaskPriority("GIBTS_NICHT"))
        .thenThrow(new DictionaryResolverException("CODE 'GIBTS_NICHT' nicht gefunden."));

    assertThatThrownBy(
            () ->
                service.patch(
                    task.getUuid(),
                    new TaskPatchInput(
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.absent(),
                        PatchValue.of("Neu"),
                        PatchValue.of("GIBTS_NICHT"),
                        List.of(UUID.randomUUID()),
                        List.of())))
        .isInstanceOf(EntityValidationException.class)
        .hasMessage("Ungueltiger priorityCode: 'GIBTS_NICHT'.");

    verify(mentionRecipientService, never()).resolve(any(), anyLong(), any(), any(), any(), any());
    verify(mentionRecipientService, never()).admit(any());
    verifyNoPriorityMutation();
  }

  @Test
  @DisplayName(
      "i190_description_mention_ignores_mute: das MENTION-emit laeuft ohne Mute-Filter (die"
          + " Mute-Zustaende werden nicht gelesen), ein stummgeschaltetes Ziel bekommt die"
          + " MENTION trotzdem. Nachweis mit echter Datenbank:"
          + " i190_description_mention_reaches_muted_member im TaskFacadeControllerIT")
  void i190_description_mention_ignores_mute() {
    final Long taskId = 595L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    when(taskRepository.save(any(Task.class))).thenReturn(task);
    final UUID mutedRef = UUID.randomUUID();
    when(userStateQueryRepository.findMutedByTaskId(eq(taskId)))
        .thenReturn(List.of(mutedState(mutedRef, taskId)));
    stubMentions(new MentionRecipients(Set.of(mutedRef), Set.of()));

    service.patch(task.getUuid(), descriptionPatch(PatchValue.of("Neu"), List.of(mutedRef), null));

    verifyDescriptionMention(mutedRef, taskId, task.getTitle());
    verify(userStateQueryRepository, never()).findMutedByTaskId(any());
  }

  @Test
  @DisplayName(
      "i190_status_done_and_mention_same_person_both_notified: PATCH statusCode DONE mit"
          + " description und mentions -> wer DONE bekommt und erwaehnt wird, erhaelt beide"
          + " Benachrichtigungen unabhaengig voneinander (keine Deduplizierung ueber die Typen);"
          + " DONE laeuft mit Mute-Filter, MENTION ohne")
  void i190_status_done_and_mention_same_person_both_notified() {
    final Long taskId = 596L;
    final Task task = taskWithStatus(taskId, STATUS_ID_OPEN);
    final UUID creatorRef = UUID.randomUUID();
    final UUID personRef = UUID.randomUUID();
    final UUID mutedRef = UUID.randomUUID();
    when(participantQueryRepository.findActiveByTaskIds(any()))
        .thenReturn(
            List.of(
                participantRow(creatorRef, true, false, true, null),
                participantRow(USER_REF, false, true, true, null),
                participantRow(personRef, false, false, true, null),
                participantRow(mutedRef, false, false, true, null)));
    when(userStateQueryRepository.findMutedByTaskId(eq(taskId)))
        .thenReturn(List.of(mutedState(mutedRef, taskId)));
    stubMentions(new MentionRecipients(Set.of(personRef, mutedRef), Set.of()));

    service.patch(
        task.getUuid(),
        new TaskPatchInput(
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.of(TaskStatusCodes.DONE),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.of("Neu"),
            PatchValue.absent(),
            List.of(personRef, mutedRef),
            List.of()));

    assertThat(task.getTaskStatusId()).as("Status auf DONE gesetzt").isEqualTo(STATUS_ID_DONE);
    // personRef: DONE und MENTION, je genau einmal und unabhaengig voneinander.
    verifyStatusDone(creatorRef, taskId);
    verifyStatusDone(personRef, taskId);
    verifyDescriptionMention(personRef, taskId, task.getTitle());
    // mutedRef: DONE faellt durch den Mute-Filter weg, die MENTION kommt trotzdem.
    verify(notificationService, never())
        .emit(eq(mutedRef), any(), eq(NotificationTypeCodes.DONE), any(), any(), any(), any());
    verifyDescriptionMention(mutedRef, taskId, task.getTitle());
    // creatorRef wird nicht erwaehnt: nur DONE, keine MENTION.
    verify(notificationService, never())
        .emit(eq(creatorRef), any(), eq(NotificationTypeCodes.MENTION), any(), any(), any(), any());
    verify(notificationService, times(4)).emit(any(), any(), any(), any(), any(), any(), any());
  }

  @Test
  @DisplayName(
      "i190_status_done_with_admitted_mention_only_mention_for_new_participant: PATCH statusCode"
          + " DONE mit description und der Erwaehnung eines Nicht-Mitglieds, das mit TASK_WRITE"
          + " aufgenommen wird -> die Aufgenommene erhaelt genau eine MENTION und kein DONE (die"
          + " Empfaenger stehen vor der Aufnahme fest), die vorher aktiven Beteiligten erhalten"
          + " DONE wie bisher, der Akteur nichts")
  void i190_status_done_with_admitted_mention_only_mention_for_new_participant() {
    final Long taskId = 597L;
    final Task task = taskWithStatus(taskId, STATUS_ID_OPEN);
    final UUID creatorRef = UUID.randomUUID();
    final UUID memberRef = UUID.randomUUID();
    final UUID admittedRef = UUID.randomUUID();
    // Zustandsbehaftete Teilnehmerliste: erst NACH der Aufnahme steht die neue Person darin. Wuerde
    // der Dienst die Empfaenger nach der Aufnahme ermitteln, bekaeme sie hier auch DONE.
    final AtomicBoolean admitDone = new AtomicBoolean(false);
    when(participantQueryRepository.findActiveByTaskIds(any()))
        .thenAnswer(
            invocation -> {
              final List<TaskParticipant> rows = new ArrayList<>();
              rows.add(participantRow(creatorRef, true, false, true, null));
              rows.add(participantRow(USER_REF, false, true, true, null));
              rows.add(participantRow(memberRef, false, false, true, null));
              if (admitDone.get()) {
                rows.add(participantRow(admittedRef, false, false, true, null));
              }
              return rows;
            });
    when(mentionRecipientService.resolve(any(), anyLong(), any(), any(), any(), any()))
        .thenReturn(mentionCandidates);
    when(mentionRecipientService.admit(mentionCandidates))
        .thenAnswer(
            invocation -> {
              admitDone.set(true);
              return new MentionRecipients(Set.of(admittedRef), Set.of(admittedRef));
            });

    service.patch(
        task.getUuid(),
        new TaskPatchInput(
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.of(TaskStatusCodes.DONE),
            PatchValue.absent(),
            PatchValue.absent(),
            PatchValue.of("Neu"),
            PatchValue.absent(),
            List.of(admittedRef),
            List.of()));

    assertThat(task.getTaskStatusId()).as("Status auf DONE gesetzt").isEqualTo(STATUS_ID_DONE);
    assertThat(admitDone).as("die Aufnahme lief im PATCH").isTrue();
    // Die vorher aktiven Beteiligten (ohne Akteur): DONE wie bisher, keine MENTION.
    verifyStatusDone(creatorRef, taskId);
    verifyStatusDone(memberRef, taskId);
    verify(notificationService, never())
        .emit(eq(creatorRef), any(), eq(NotificationTypeCodes.MENTION), any(), any(), any(), any());
    verify(notificationService, never())
        .emit(eq(memberRef), any(), eq(NotificationTypeCodes.MENTION), any(), any(), any(), any());
    // Die Aufgenommene: genau eine MENTION, kein DONE.
    verifyDescriptionMention(admittedRef, taskId, task.getTitle());
    verify(notificationService, never())
        .emit(eq(admittedRef), any(), eq(NotificationTypeCodes.DONE), any(), any(), any(), any());
    // Der Akteur bekommt nichts, insgesamt zwei DONE und eine MENTION.
    verify(notificationService, never())
        .emit(eq(USER_REF), any(), any(), any(), any(), any(), any());
    verify(notificationService, times(3)).emit(any(), any(), any(), any(), any(), any(), any());
    // Die Aufgenommene kommt trotzdem in Bump und Signal.
    @SuppressWarnings("unchecked")
    final ArgumentCaptor<Collection<UUID>> bumped = ArgumentCaptor.forClass(Collection.class);
    verify(inboxGenerationService).bumpSorted(eq(TENANT_ID), bumped.capture());
    assertThat(bumped.getValue()).contains(admittedRef);
  }

  /** Prueft genau eine DONE-Benachrichtigung an {@code recipientRef}. */
  private void verifyStatusDone(final UUID recipientRef, final Long taskId) {
    verify(notificationService, times(1))
        .emit(
            eq(recipientRef),
            eq(taskId),
            eq(NotificationTypeCodes.DONE),
            eq(NotificationSeverityCodes.INFO),
            eq("Die Aufgabe wurde erledigt."),
            eq("Jahresabschluss"),
            eq(USER_REF));
  }

  /**
   * Stellt {@code resolve} (liefert die opaken Kandidaten) und {@code admit} (liefert die
   * Empfaenger) des gemockten Dienstes ein.
   */
  private void stubMentions(final MentionRecipients recipients) {
    when(mentionRecipientService.resolve(any(), anyLong(), any(), any(), any(), any()))
        .thenReturn(mentionCandidates);
    when(mentionRecipientService.admit(mentionCandidates)).thenReturn(recipients);
  }

  /** Prueft genau eine MENTION mit dem Beschreibungstext an {@code recipientRef}. */
  private void verifyDescriptionMention(
      final UUID recipientRef, final Long taskId, final String preview) {
    verify(notificationService, times(1))
        .emit(
            eq(recipientRef),
            eq(taskId),
            eq(NotificationTypeCodes.MENTION),
            eq(NotificationSeverityCodes.INFO),
            eq(DESCRIPTION_MENTION_TEXT),
            eq(preview),
            eq(USER_REF));
  }

  /** Patch-Eingabe nur mit Beschreibung und Erwaehnungen (Intake #190). */
  private static TaskPatchInput descriptionPatch(
      final PatchValue<String> description,
      final List<UUID> mentions,
      final List<UUID> divisionMentions) {
    return new TaskPatchInput(
        PatchValue.absent(),
        PatchValue.absent(),
        PatchValue.absent(),
        PatchValue.absent(),
        PatchValue.absent(),
        description,
        PatchValue.absent(),
        mentions,
        divisionMentions);
  }

  // ---- Hilfsmethode ---------------------------------------------------------------------------

  private static Task taskWithId(final Long id, final UUID uuid) {
    final Task task = new Task();
    task.setId(id);
    task.setUuid(uuid);
    task.setTenantId(TENANT_ID);
    task.setEntityState(io.keel.framework.api.model.EntityState.ACTIVE);
    task.setTitle("Testtitel");
    task.setLastActivityAt(java.time.LocalDateTime.now());
    task.setCommentCount(0);
    return task;
  }

  /**
   * Baut eine Aufgabe mit Titel und Status und registriert sie als Treffer von {@code
   * findByUuid}/{@code save}.
   */
  private Task taskWithStatus(final Long taskId, final long statusId) {
    final Task task = taskWithId(taskId, UUID.randomUUID());
    task.setTitle("Jahresabschluss");
    task.setTaskStatusId(statusId);
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    when(taskRepository.save(any(Task.class))).thenReturn(task);
    return task;
  }

  /** Baut eine PERSON-Teilnehmerzeile mit Rollen-Flags und optionalem Austritt. */
  private static TaskParticipant participantRow(
      final UUID ref,
      final boolean creator,
      final boolean assignee,
      final boolean participant,
      final ExitKind exitKind) {
    final TaskParticipant row = new TaskParticipant();
    row.setParticipantRef(ref);
    row.setCreatorFlag(creator);
    row.setAssigneeFlag(assignee);
    row.setParticipantFlag(participant);
    row.setExitKind(exitKind);
    return row;
  }

  /** Baut ein Patch-Input, das ausschliesslich den statusCode setzt. */
  private static TaskPatchInput statusPatch(final String statusCode) {
    return new TaskPatchInput(
        PatchValue.absent(),
        PatchValue.absent(),
        PatchValue.of(statusCode),
        PatchValue.absent(),
        PatchValue.absent(),
        PatchValue.absent(),
        PatchValue.absent(),
        List.of(),
        List.of());
  }

  /** Baut ein Patch-Input, das ausschliesslich den priorityCode setzt (Intake #183). */
  private static TaskPatchInput priorityPatch(final PatchValue<String> priorityCode) {
    return new TaskPatchInput(
        PatchValue.absent(),
        PatchValue.absent(),
        PatchValue.absent(),
        PatchValue.absent(),
        PatchValue.absent(),
        PatchValue.absent(),
        priorityCode,
        List.of(),
        List.of());
  }

  /** Baut eine Aufgabe mit Status und Prioritaet (siehe {@link #taskWithStatus}). */
  private Task taskWithPriority(final Long taskId, final long statusId, final long priorityId) {
    final Task task = taskWithStatus(taskId, statusId);
    task.setPriorityId(priorityId);
    return task;
  }

  /** Stellt die Dictionary-Aufloesung der Prioritaeten (Code und ID) wie im Seed bereit. */
  private void stubPriorities() {
    when(resolver.resolveTaskPriority(TaskPriorityCodes.LOW)).thenReturn(PRIORITY_ID_LOW);
    when(resolver.resolveTaskPriority(TaskPriorityCodes.HIGH)).thenReturn(PRIORITY_ID_HIGH);
    when(resolver.resolveTaskPriority(TaskPriorityCodes.URGENT)).thenReturn(PRIORITY_ID_URGENT);
    when(resolver.resolveTaskPriorityCode(PRIORITY_ID_LOW)).thenReturn(TaskPriorityCodes.LOW);
    when(resolver.resolveTaskPriorityCode(PRIORITY_ID_NORMAL)).thenReturn(TaskPriorityCodes.NORMAL);
    when(resolver.resolveTaskPriorityCode(PRIORITY_ID_HIGH)).thenReturn(TaskPriorityCodes.HIGH);
    when(resolver.resolveTaskPriorityCode(PRIORITY_ID_URGENT)).thenReturn(TaskPriorityCodes.URGENT);
  }

  /**
   * Stellt den Akteur als aktiven Leser der Aufgabe bereit - so wird ein faelschlicher oder
   * erwarteter Bump/Invalidate beobachtbar.
   */
  private void stubActiveReader(final Long taskId) {
    final TaskUserState state = new TaskUserState();
    state.setUserRef(USER_REF);
    state.setTaskId(taskId);
    state.setTenantId(TENANT_ID);
    when(userStateQueryRepository.findActiveUserRefsByTaskId(taskId)).thenReturn(List.of(state));
  }

  /** Prueft genau einen Verlaufseintrag 'Prioritaet geaendert' mit dem erwarteten Detail. */
  private void verifyPriorityHistory(final Long taskId, final String changeDetail) {
    verify(historyService, times(1))
        .record(
            eq(taskId), eq(TENANT_ID), eq(USER_REF), eq("Prioritaet geaendert"), eq(changeDetail));
  }

  /**
   * Prueft, dass der Patch nichts geschrieben hat: keine History, kein save, kein Bump/Invalidate,
   * keine Benachrichtigung.
   */
  private void verifyNoPriorityMutation() {
    verify(historyService, never()).record(any(), any(), any(), any(), any());
    verify(taskRepository, never()).save(any(Task.class));
    verify(inboxGenerationService, never()).bumpSorted(anyLong(), any());
    verify(inboxGenerationService, never()).bump(anyLong(), any());
    verify(inboxSignalService, never()).invalidate(anyLong(), any());
    verify(notificationService, never()).emit(any(), any(), any(), any(), any(), any(), any());
  }

  /**
   * Stellt Ersteller und Akteur als aktive Beteiligte bereit - so wuerde ein faelschlich
   * ausgeloester Fan-out sichtbar (der Ersteller waere Empfaenger).
   */
  private void stubCreatorAndActor() {
    when(participantQueryRepository.findActiveByTaskIds(any()))
        .thenReturn(
            List.of(
                participantRow(UUID.randomUUID(), true, false, true, null),
                participantRow(USER_REF, false, true, true, null)));
  }

  // ---- Verbund-Tags: Zuordnung (Intake #153, Thema 4, Bauabschnitt B1) -------------------------

  /** Eigentuemer der Verbund-Tags in den folgenden Tests (oberste Mutter, PROD_FIRMA.ID). */
  private static final long GROUP_OWNER = 77L;

  /** Fremde setzende Firma (nicht der aktive Mandant). */
  private static final long OTHER_FIRM = 999L;

  @Test
  @DisplayName(
      "create_verbund_tag_sichtbar_wird_zugeordnet: globale Aufloesung leer, Verbund-Fallback"
          + " waehlbar -> Zuordnung mit SETZENDE_FIRMA_ID = aktiver Mandant")
  void create_verbund_tag_sichtbar_wird_zugeordnet() {
    final Long taskId = 4100L;
    when(taskRepository.save(any(Task.class))).thenReturn(taskWithId(taskId, UUID.randomUUID()));
    final UUID tagUuid = UUID.randomUUID();
    when(tagRepository.findActiveByUuid(tagUuid.toString())).thenReturn(Optional.empty());
    when(tagRepository.findActiveByUuidAcrossOwners(tagUuid.toString()))
        .thenReturn(Optional.of(groupTag(4101L, tagUuid, "Verbund", GROUP_OWNER)));
    when(tagVisibilityPolicy.isSelectable(GROUP_OWNER, TENANT_ID)).thenReturn(true);
    stubLockedGroupTag(4101L, tagUuid, EntityState.ACTIVE);

    service.create(
        new TaskCreateInput("Titel", null, null, null, null, null, List.of(tagUuid), null, null));

    final ArgumentCaptor<TaskTagAssignment> captor =
        ArgumentCaptor.forClass(TaskTagAssignment.class);
    verify(tagAssignmentQueryRepository).save(captor.capture());
    assertThat(captor.getValue().getTagId()).isEqualTo(4101L);
    assertThat(captor.getValue().getSettingFirmId()).isEqualTo(TENANT_ID);
  }

  @Test
  @DisplayName(
      "create_verbund_tag_unsichtbar_liefert_400: Verbund-Tag nicht waehlbar -> wie unbekannte"
          + " UUID (400), keine Anlage")
  void create_verbund_tag_unsichtbar_liefert_400() {
    final UUID tagUuid = UUID.randomUUID();
    when(tagRepository.findActiveByUuid(tagUuid.toString())).thenReturn(Optional.empty());
    when(tagRepository.findActiveByUuidAcrossOwners(tagUuid.toString()))
        .thenReturn(Optional.of(groupTag(4102L, tagUuid, "Fremd", GROUP_OWNER)));
    when(tagVisibilityPolicy.isSelectable(GROUP_OWNER, TENANT_ID)).thenReturn(false);

    assertThatThrownBy(
            () ->
                service.create(
                    new TaskCreateInput(
                        "Titel", null, null, null, null, null, List.of(tagUuid), null, null)))
        .isInstanceOf(EntityValidationException.class)
        .hasMessageContaining(tagUuid.toString());
    verify(taskRepository, never()).save(any(Task.class));
  }

  @Test
  @DisplayName(
      "patch_verbund_tag_sichtbar_wird_neu_zugeordnet: Verbund-Fallback waehlbar -> neue"
          + " Zuordnung mit SETZENDE_FIRMA_ID = aktiver Mandant")
  void patch_verbund_tag_sichtbar_wird_neu_zugeordnet() {
    final Long taskId = 4200L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    final UUID tagUuid = UUID.randomUUID();
    when(tagAssignmentQueryRepository.findActiveByTaskId(taskId)).thenReturn(List.of());
    when(tagRepository.findActiveByUuid(tagUuid.toString())).thenReturn(Optional.empty());
    when(tagRepository.findActiveByUuidAcrossOwners(tagUuid.toString()))
        .thenReturn(Optional.of(groupTag(4201L, tagUuid, "Verbund", GROUP_OWNER)));
    when(tagVisibilityPolicy.isSelectable(GROUP_OWNER, TENANT_ID)).thenReturn(true);
    stubLockedGroupTag(4201L, tagUuid, EntityState.ACTIVE);

    service.patch(task.getUuid(), tagPatch(Set.of(tagUuid)));

    final ArgumentCaptor<TaskTagAssignment> captor =
        ArgumentCaptor.forClass(TaskTagAssignment.class);
    verify(tagAssignmentQueryRepository).save(captor.capture());
    assertThat(captor.getValue().getTagId()).isEqualTo(4201L);
    assertThat(captor.getValue().getSettingFirmId()).isEqualTo(TENANT_ID);
    verify(historyService)
        .record(eq(taskId), eq(TENANT_ID), any(), eq("Tag hinzugefuegt"), eq("Verbund"));
  }

  @Test
  @DisplayName(
      "patch_verbund_tag_unsichtbar_liefert_400: nicht waehlbarer Verbund-Tag -> gleicher Fehler"
          + " wie unbekannte UUID, keine Mutation")
  void patch_verbund_tag_unsichtbar_liefert_400() {
    final Long taskId = 4210L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    final UUID tagUuid = UUID.randomUUID();
    when(tagAssignmentQueryRepository.findActiveByTaskId(taskId)).thenReturn(List.of());
    when(tagRepository.findActiveByUuid(tagUuid.toString())).thenReturn(Optional.empty());
    when(tagRepository.findActiveByUuidAcrossOwners(tagUuid.toString()))
        .thenReturn(Optional.of(groupTag(4211L, tagUuid, "Fremd", GROUP_OWNER)));
    when(tagVisibilityPolicy.isSelectable(GROUP_OWNER, TENANT_ID)).thenReturn(false);

    assertThatThrownBy(() -> service.patch(task.getUuid(), tagPatch(Set.of(tagUuid))))
        .isInstanceOf(EntityValidationException.class)
        .hasMessageContaining(tagUuid.toString());
    verify(tagAssignmentQueryRepository, never()).save(any());
    verify(tagAssignmentQueryRepository, never()).deactivateAllByIds(any());
  }

  @Test
  @DisplayName(
      "patch_deaktivierter_verbund_tag_neu_liefert_400: Verbund-Tag nicht aktiv und noch nicht"
          + " zugeordnet -> 400")
  void patch_deaktivierter_verbund_tag_neu_liefert_400() {
    final Long taskId = 4220L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    final UUID tagUuid = UUID.randomUUID();
    when(tagAssignmentQueryRepository.findActiveByTaskId(taskId)).thenReturn(List.of());
    when(tagRepository.findActiveByUuid(tagUuid.toString())).thenReturn(Optional.empty());
    when(tagRepository.findActiveByUuidAcrossOwners(tagUuid.toString()))
        .thenReturn(Optional.empty());
    when(tagRepository.findAnyByUuidAcrossOwners(tagUuid.toString()))
        .thenReturn(Optional.of(groupTag(4221L, tagUuid, "Alt", GROUP_OWNER)));
    when(tagVisibilityPolicy.isSelectable(GROUP_OWNER, TENANT_ID)).thenReturn(true);

    assertThatThrownBy(() -> service.patch(task.getUuid(), tagPatch(Set.of(tagUuid))))
        .isInstanceOf(EntityValidationException.class)
        .hasMessageContaining(tagUuid.toString());
    verify(tagAssignmentQueryRepository, never()).save(any());
  }

  @Test
  @DisplayName(
      "patch_deaktivierter_verbund_tag_bestehend_bleibt: bereits eigene, sichtbare Zuordnung eines"
          + " inzwischen deaktivierten Verbund-Tags erneut senden -> kein 400, keine Aenderung")
  void patch_deaktivierter_verbund_tag_bestehend_bleibt() {
    final Long taskId = 4230L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    final UUID tagUuid = UUID.randomUUID();
    final long tagId = 4231L;
    final de.brasi.nova.taskmanagement.entity.TaskTag tag =
        groupTag(tagId, tagUuid, "Alt", GROUP_OWNER);
    when(tagAssignmentQueryRepository.findActiveByTaskId(taskId))
        .thenReturn(List.of(assignment(4232L, taskId, tagId, TENANT_ID)));
    when(tagRepository.findAnyByIdAcrossOwners(tagId)).thenReturn(Optional.of(tag));
    when(tagVisibilityPolicy.isAssignmentVisible(GROUP_OWNER, TENANT_ID, TENANT_ID, TENANT_ID))
        .thenReturn(true);
    when(tagRepository.findActiveByUuid(tagUuid.toString())).thenReturn(Optional.empty());
    when(tagRepository.findActiveByUuidAcrossOwners(tagUuid.toString()))
        .thenReturn(Optional.empty());
    when(tagRepository.findAnyByUuidAcrossOwners(tagUuid.toString())).thenReturn(Optional.of(tag));

    service.patch(task.getUuid(), tagPatch(Set.of(tagUuid)));

    verify(tagAssignmentQueryRepository, never()).save(any());
    verify(tagAssignmentQueryRepository, never()).deactivateAllByIds(any());
    // Bestehende Zuordnung: nichts wird neu zugeordnet, also auch keine Tag-Sperre.
    verify(tagRepository, never()).lockByIdAcrossOwners(any());
  }

  @Test
  @DisplayName(
      "patch_reaktivierung_setzt_setzende_firma: inaktive Zuordnung einer anderen Firma wird"
          + " reaktiviert -> SETZENDE_FIRMA_ID = aktiver Mandant")
  void patch_reaktivierung_setzt_setzende_firma() {
    final Long taskId = 4240L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    final UUID tagUuid = UUID.randomUUID();
    final long tagId = 4241L;
    when(tagAssignmentQueryRepository.findActiveByTaskId(taskId)).thenReturn(List.of());
    when(tagRepository.findActiveByUuid(tagUuid.toString()))
        .thenReturn(Optional.of(tagWithId(tagId, tagUuid, "Global")));
    final TaskTagAssignment inactive = assignment(4242L, taskId, tagId, OTHER_FIRM);
    inactive.setEntityState(io.keel.framework.api.model.EntityState.DEACTIVE);
    when(tagAssignmentQueryRepository.findByTaskIdAndTagId(taskId, tagId))
        .thenReturn(Optional.of(inactive));

    service.patch(task.getUuid(), tagPatch(Set.of(tagUuid)));

    verify(tagAssignmentQueryRepository).save(inactive);
    assertThat(inactive.getEntityState()).isEqualTo(io.keel.framework.api.model.EntityState.ACTIVE);
    assertThat(inactive.getSettingFirmId()).isEqualTo(TENANT_ID);
  }

  @Test
  @DisplayName(
      "patch_put_set_entfernt_nur_eigene_zuordnungen: fremd gesetzte und unsichtbare Zuordnungen"
          + " bleiben stehen, nur die eigene sichtbare wird entfernt")
  void patch_put_set_entfernt_nur_eigene_zuordnungen() {
    final Long taskId = 4250L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    final TaskTagAssignment own = assignment(4251L, taskId, 4261L, TENANT_ID);
    final TaskTagAssignment foreign = assignment(4252L, taskId, 4262L, OTHER_FIRM);
    final TaskTagAssignment invisible = assignment(4253L, taskId, 4263L, TENANT_ID);
    when(tagAssignmentQueryRepository.findActiveByTaskId(taskId))
        .thenReturn(List.of(own, foreign, invisible));
    when(tagRepository.findAnyByIdAcrossOwners(4261L))
        .thenReturn(Optional.of(groupTag(4261L, UUID.randomUUID(), "Eigen", GROUP_OWNER)));
    when(tagRepository.findAnyByIdAcrossOwners(4263L))
        .thenReturn(Optional.of(groupTag(4263L, UUID.randomUUID(), "Unsichtbar", 88L)));
    when(tagVisibilityPolicy.isAssignmentVisible(GROUP_OWNER, TENANT_ID, TENANT_ID, TENANT_ID))
        .thenReturn(true);
    when(tagVisibilityPolicy.isAssignmentVisible(88L, TENANT_ID, TENANT_ID, TENANT_ID))
        .thenReturn(false);

    service.patch(task.getUuid(), tagPatch(Set.of()));

    verify(tagAssignmentQueryRepository).deactivateAllByIds(List.of(4251L));
    verify(historyService)
        .record(eq(taskId), eq(TENANT_ID), any(), eq("Tag entfernt"), eq("Eigen"));
    verify(historyService, times(1)).record(anyLong(), anyLong(), any(), eq("Tag entfernt"), any());
  }

  @Test
  @DisplayName(
      "patch_put_set_fremd_gesetzte_sichtbare_uuid_ist_noop: UUIDs fremd gesetzter, fuer den"
          + " Mandanten sichtbarer Zuordnungen (globaler und Verbund-Tag) in der Wunschmenge ->"
          + " kein 400, keine Aenderung")
  void patch_put_set_fremd_gesetzte_sichtbare_uuid_ist_noop() {
    final Long taskId = 4270L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    final UUID foreignUuid = UUID.randomUUID();
    final UUID foreignGroupUuid = UUID.randomUUID();
    final de.brasi.nova.taskmanagement.entity.TaskTag foreignTag =
        tagWithId(4281L, foreignUuid, "Fremd gesetzt");
    final de.brasi.nova.taskmanagement.entity.TaskTag foreignGroupTag =
        groupTag(4283L, foreignGroupUuid, "Verbund fremd gesetzt", GROUP_OWNER);
    when(tagAssignmentQueryRepository.findActiveByTaskId(taskId))
        .thenReturn(
            List.of(
                assignment(4271L, taskId, 4281L, OTHER_FIRM),
                assignment(4273L, taskId, 4283L, OTHER_FIRM)));
    when(tagAssignmentQueryRepository.findActiveTagUuidsByTaskId(taskId))
        .thenReturn(List.of(foreignUuid.toString(), foreignGroupUuid.toString()));
    when(tagRepository.findByUuid(foreignUuid.toString())).thenReturn(Optional.of(foreignTag));
    when(tagRepository.findByUuid(foreignGroupUuid.toString())).thenReturn(Optional.empty());
    when(tagRepository.findAnyByIdAcrossOwners(4283L)).thenReturn(Optional.of(foreignGroupTag));
    when(tagRepository.findActiveByUuidAcrossOwners(foreignGroupUuid.toString()))
        .thenReturn(Optional.of(foreignGroupTag));
    when(tagVisibilityPolicy.isSelectable(GROUP_OWNER, TENANT_ID)).thenReturn(true);
    when(tagVisibilityPolicy.isAssignmentVisible(GROUP_OWNER, OTHER_FIRM, TENANT_ID, TENANT_ID))
        .thenReturn(true);

    service.patch(task.getUuid(), tagPatch(Set.of(foreignUuid, foreignGroupUuid)));

    verify(tagAssignmentQueryRepository, never()).save(any());
    verify(tagAssignmentQueryRepository, never()).deactivateAllByIds(any());
    verify(historyService, never()).record(anyLong(), anyLong(), any(), any(), any());
    verify(tagRepository, never()).lockByIdAcrossOwners(any());
  }

  @Test
  @DisplayName(
      "patch_put_set_unsichtbare_zugeordnete_uuid_liefert_400_wie_unbekannt: UUID eines fuer den"
          + " Mandanten unsichtbaren Verbund-Tags mit (verborgener) Zuordnung -> derselbe 400 wie"
          + " ohne Zuordnung, die Zuordnung bleibt unangetastet")
  void patch_put_set_unsichtbare_zugeordnete_uuid_liefert_400_wie_unbekannt() {
    final Long taskId = 4290L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    final UUID hiddenAssignedUuid = UUID.randomUUID();
    final UUID hiddenFreeUuid = UUID.randomUUID();
    final UUID hiddenOtherFirmUuid = UUID.randomUUID();
    final de.brasi.nova.taskmanagement.entity.TaskTag hiddenAssigned =
        groupTag(4291L, hiddenAssignedUuid, "Verborgen zugeordnet", 88L);
    final de.brasi.nova.taskmanagement.entity.TaskTag hiddenFree =
        groupTag(4292L, hiddenFreeUuid, "Verborgen frei", 88L);
    final de.brasi.nova.taskmanagement.entity.TaskTag hiddenOtherFirm =
        groupTag(4293L, hiddenOtherFirmUuid, "Verborgen fremd gesetzt", 88L);
    // Eine eigene und eine von einer anderen Firma gesetzte Zuordnung, beide verborgen.
    when(tagAssignmentQueryRepository.findActiveByTaskId(taskId))
        .thenReturn(
            List.of(
                assignment(4294L, taskId, 4291L, TENANT_ID),
                assignment(4295L, taskId, 4293L, OTHER_FIRM)));
    when(tagAssignmentQueryRepository.findActiveTagUuidsByTaskId(taskId))
        .thenReturn(List.of(hiddenAssignedUuid.toString(), hiddenOtherFirmUuid.toString()));
    when(tagRepository.findAnyByIdAcrossOwners(4291L)).thenReturn(Optional.of(hiddenAssigned));
    // Seit Thema 6 wird auch die fremd gesetzte Zuordnung auf Sichtbarkeit geprueft (sichtbar
    // unberuehrbar = No-op, verborgen = 400); ohne Tag gaelte sie als global und damit sichtbar.
    when(tagRepository.findAnyByIdAcrossOwners(4293L)).thenReturn(Optional.of(hiddenOtherFirm));
    when(tagVisibilityPolicy.isAssignmentVisible(88L, OTHER_FIRM, TENANT_ID, TENANT_ID))
        .thenReturn(false);
    when(tagVisibilityPolicy.isAssignmentVisible(88L, TENANT_ID, TENANT_ID, TENANT_ID))
        .thenReturn(false);
    when(tagVisibilityPolicy.isSelectable(88L, TENANT_ID)).thenReturn(false);
    for (final de.brasi.nova.taskmanagement.entity.TaskTag hidden :
        List.of(hiddenAssigned, hiddenFree, hiddenOtherFirm)) {
      final String uuid = hidden.getUuid().toString();
      when(tagRepository.findByUuid(uuid)).thenReturn(Optional.empty());
      when(tagRepository.findActiveByUuid(uuid)).thenReturn(Optional.empty());
      when(tagRepository.findActiveByUuidAcrossOwners(uuid)).thenReturn(Optional.of(hidden));
      when(tagRepository.findAnyByUuidAcrossOwners(uuid)).thenReturn(Optional.of(hidden));
    }

    final Throwable assigned =
        org.assertj.core.api.Assertions.catchThrowable(
            () -> service.patch(task.getUuid(), tagPatch(Set.of(hiddenAssignedUuid))));
    final Throwable otherFirm =
        org.assertj.core.api.Assertions.catchThrowable(
            () -> service.patch(task.getUuid(), tagPatch(Set.of(hiddenOtherFirmUuid))));
    final Throwable free =
        org.assertj.core.api.Assertions.catchThrowable(
            () -> service.patch(task.getUuid(), tagPatch(Set.of(hiddenFreeUuid))));

    assertThat(assigned).isInstanceOf(EntityValidationException.class);
    assertThat(otherFirm).isInstanceOf(EntityValidationException.class);
    assertThat(free).isInstanceOf(EntityValidationException.class);
    // Gleiche Meldung, sobald die jeweilige UUID herausgerechnet ist: kein Unterschied erkennbar.
    final String expected = free.getMessage().replace(hiddenFreeUuid.toString(), "<uuid>");
    assertThat(assigned.getMessage().replace(hiddenAssignedUuid.toString(), "<uuid>"))
        .isEqualTo(expected);
    assertThat(otherFirm.getMessage().replace(hiddenOtherFirmUuid.toString(), "<uuid>"))
        .isEqualTo(expected);
    verify(tagAssignmentQueryRepository, never()).save(any());
    verify(tagAssignmentQueryRepository, never()).deactivateAllByIds(any());
    verify(historyService, never()).record(anyLong(), anyLong(), any(), any(), any());
  }

  @Test
  @DisplayName(
      "patch_put_set_ohne_unsichtbare_uuid_laesst_verborgene_zuordnung_unangetastet: Wunschmenge"
          + " ohne die UUID des unsichtbaren Tags -> 204-Pfad, verborgene Zuordnung bleibt")
  void patch_put_set_ohne_unsichtbare_uuid_laesst_verborgene_zuordnung_unangetastet() {
    final Long taskId = 4300L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    final de.brasi.nova.taskmanagement.entity.TaskTag hidden =
        groupTag(4301L, UUID.randomUUID(), "Verborgen", 88L);
    when(tagAssignmentQueryRepository.findActiveByTaskId(taskId))
        .thenReturn(List.of(assignment(4302L, taskId, 4301L, TENANT_ID)));
    when(tagRepository.findAnyByIdAcrossOwners(4301L)).thenReturn(Optional.of(hidden));
    when(tagVisibilityPolicy.isAssignmentVisible(88L, TENANT_ID, TENANT_ID, TENANT_ID))
        .thenReturn(false);

    service.patch(task.getUuid(), tagPatch(Set.of()));

    verify(tagAssignmentQueryRepository, never()).save(any());
    verify(tagAssignmentQueryRepository, never()).deactivateAllByIds(any());
    verify(historyService, never()).record(anyLong(), anyLong(), any(), any(), any());
  }

  // ---- Verbund-Tags: Sperre der Tag-Zeile vor der Zuordnung (Befund 2, UPDLOCK) ----------------

  /** Stubt die Aufloesung eines waehlbaren, aktiven Verbund-Tags (globaler Katalog leer). */
  private void stubSelectableGroupTag(final Long id, final UUID uuid) {
    when(tagRepository.findActiveByUuid(uuid.toString())).thenReturn(Optional.empty());
    when(tagRepository.findActiveByUuidAcrossOwners(uuid.toString()))
        .thenReturn(Optional.of(groupTag(id, uuid, "Verbund " + id, GROUP_OWNER)));
    when(tagVisibilityPolicy.isSelectable(GROUP_OWNER, TENANT_ID)).thenReturn(true);
  }

  /** Stubt die Tag-Sperre ({@code lockByIdAcrossOwners}) mit dem gesperrten Stand des Tags. */
  private void stubLockedGroupTag(final Long id, final UUID uuid, final EntityState state) {
    final de.brasi.nova.taskmanagement.entity.TaskTag locked =
        groupTag(id, uuid, "Verbund " + id, GROUP_OWNER);
    locked.setEntityState(state);
    when(tagRepository.lockByIdAcrossOwners(id)).thenReturn(Optional.of(locked));
  }

  private static TaskCreateInput createWithTags(final List<UUID> tagUuids) {
    return new TaskCreateInput("Titel", null, null, null, null, null, tagUuids, null, null);
  }

  @Test
  @DisplayName(
      "create_verbund_tag_sperrt_vor_task_save: Tag-Zeile gesperrt, dann Aufgabe und Zuordnung")
  void create_verbund_tag_sperrt_vor_task_save() {
    when(taskRepository.save(any(Task.class))).thenReturn(taskWithId(4110L, UUID.randomUUID()));
    final UUID tagUuid = UUID.randomUUID();
    stubSelectableGroupTag(4111L, tagUuid);
    stubLockedGroupTag(4111L, tagUuid, EntityState.ACTIVE);

    service.create(createWithTags(List.of(tagUuid)));

    final org.mockito.InOrder order =
        inOrder(tagRepository, taskRepository, tagAssignmentQueryRepository);
    order.verify(tagRepository).lockByIdAcrossOwners(4111L);
    order.verify(taskRepository).save(any(Task.class));
    order.verify(tagAssignmentQueryRepository).save(any(TaskTagAssignment.class));
  }

  @ParameterizedTest
  @EnumSource(
      value = EntityState.class,
      names = {"DEACTIVE", "LOGICALDELETED"})
  @DisplayName(
      "create_verbund_tag_gesperrt_nicht_aktiv_liefert_400: am gesperrten Stand deaktiviert oder"
          + " geloescht -> 400, keine Anlage")
  void create_verbund_tag_gesperrt_nicht_aktiv_liefert_400(final EntityState state) {
    final UUID tagUuid = UUID.randomUUID();
    stubSelectableGroupTag(4121L, tagUuid);
    stubLockedGroupTag(4121L, tagUuid, state);

    assertThatThrownBy(() -> service.create(createWithTags(List.of(tagUuid))))
        .isInstanceOf(EntityValidationException.class)
        .hasMessageContaining(tagUuid.toString());
    verify(taskRepository, never()).save(any(Task.class));
    verify(tagAssignmentQueryRepository, never()).save(any());
  }

  @Test
  @DisplayName(
      "create_verbund_tag_sperre_leer_liefert_400: Zeile beim Sperren nicht mehr da -> 400")
  void create_verbund_tag_sperre_leer_liefert_400() {
    final UUID tagUuid = UUID.randomUUID();
    stubSelectableGroupTag(4125L, tagUuid);
    when(tagRepository.lockByIdAcrossOwners(4125L)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.create(createWithTags(List.of(tagUuid))))
        .isInstanceOf(EntityValidationException.class)
        .hasMessageContaining(tagUuid.toString());
    verify(taskRepository, never()).save(any(Task.class));
  }

  @Test
  @DisplayName("create_globaler_tag_wird_nicht_gesperrt: nur Verbund-Tags nehmen die Sperre")
  void create_globaler_tag_wird_nicht_gesperrt() {
    when(taskRepository.save(any(Task.class))).thenReturn(taskWithId(4130L, UUID.randomUUID()));
    final UUID tagUuid = UUID.randomUUID();
    when(tagRepository.findActiveByUuid(tagUuid.toString()))
        .thenReturn(Optional.of(tagWithId(4131L, tagUuid, "Global")));

    service.create(createWithTags(List.of(tagUuid)));

    verify(tagRepository, never()).lockByIdAcrossOwners(any());
    verify(tagAssignmentQueryRepository).save(any(TaskTagAssignment.class));
  }

  @Test
  @DisplayName(
      "create_verbund_tags_sperren_aufsteigend_nach_id: Reihenfolge der Sperren unabhaengig von"
          + " der Eingabe")
  void create_verbund_tags_sperren_aufsteigend_nach_id() {
    when(taskRepository.save(any(Task.class))).thenReturn(taskWithId(4140L, UUID.randomUUID()));
    final UUID highUuid = UUID.randomUUID();
    final UUID lowUuid = UUID.randomUUID();
    stubSelectableGroupTag(4152L, highUuid);
    stubLockedGroupTag(4152L, highUuid, EntityState.ACTIVE);
    stubSelectableGroupTag(4151L, lowUuid);
    stubLockedGroupTag(4151L, lowUuid, EntityState.ACTIVE);

    service.create(createWithTags(List.of(highUuid, lowUuid)));

    final org.mockito.InOrder order = inOrder(tagRepository);
    order.verify(tagRepository).lockByIdAcrossOwners(4151L);
    order.verify(tagRepository).lockByIdAcrossOwners(4152L);
  }

  @Test
  @DisplayName(
      "patch_verbund_tag_sperrt_vor_der_zuordnung: Tag-Zeile gesperrt, dann Zuordnung geschrieben")
  void patch_verbund_tag_sperrt_vor_der_zuordnung() {
    final Long taskId = 4300L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    when(tagAssignmentQueryRepository.findActiveByTaskId(taskId)).thenReturn(List.of());
    final UUID tagUuid = UUID.randomUUID();
    stubSelectableGroupTag(4301L, tagUuid);
    stubLockedGroupTag(4301L, tagUuid, EntityState.ACTIVE);

    service.patch(task.getUuid(), tagPatch(Set.of(tagUuid)));

    final org.mockito.InOrder order = inOrder(tagRepository, tagAssignmentQueryRepository);
    order.verify(tagRepository).lockByIdAcrossOwners(4301L);
    order.verify(tagAssignmentQueryRepository).save(any(TaskTagAssignment.class));
  }

  @ParameterizedTest
  @EnumSource(
      value = EntityState.class,
      names = {"DEACTIVE", "LOGICALDELETED"})
  @DisplayName(
      "patch_verbund_tag_gesperrt_nicht_aktiv_liefert_400: am gesperrten Stand deaktiviert oder"
          + " geloescht -> 400, keine Zuordnung")
  void patch_verbund_tag_gesperrt_nicht_aktiv_liefert_400(final EntityState state) {
    final Long taskId = 4310L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    when(tagAssignmentQueryRepository.findActiveByTaskId(taskId)).thenReturn(List.of());
    final UUID tagUuid = UUID.randomUUID();
    stubSelectableGroupTag(4311L, tagUuid);
    stubLockedGroupTag(4311L, tagUuid, state);

    assertThatThrownBy(() -> service.patch(task.getUuid(), tagPatch(Set.of(tagUuid))))
        .isInstanceOf(EntityValidationException.class)
        .hasMessageContaining(tagUuid.toString());
    verify(tagAssignmentQueryRepository, never()).save(any());
    verify(tagAssignmentQueryRepository, never()).deactivateAllByIds(any());
  }

  @Test
  @DisplayName("patch_verbund_tag_sperre_leer_liefert_400: Zeile beim Sperren nicht mehr da -> 400")
  void patch_verbund_tag_sperre_leer_liefert_400() {
    final Long taskId = 4320L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    when(tagAssignmentQueryRepository.findActiveByTaskId(taskId)).thenReturn(List.of());
    final UUID tagUuid = UUID.randomUUID();
    stubSelectableGroupTag(4321L, tagUuid);
    when(tagRepository.lockByIdAcrossOwners(4321L)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.patch(task.getUuid(), tagPatch(Set.of(tagUuid))))
        .isInstanceOf(EntityValidationException.class)
        .hasMessageContaining(tagUuid.toString());
    verify(tagAssignmentQueryRepository, never()).save(any());
  }

  @Test
  @DisplayName(
      "patch_verbund_tags_sperren_aufsteigend_nach_id: Reihenfolge der Sperren unabhaengig von"
          + " der Eingabe")
  void patch_verbund_tags_sperren_aufsteigend_nach_id() {
    final Long taskId = 4330L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    when(tagAssignmentQueryRepository.findActiveByTaskId(taskId)).thenReturn(List.of());
    final UUID highUuid = UUID.randomUUID();
    final UUID lowUuid = UUID.randomUUID();
    stubSelectableGroupTag(4352L, highUuid);
    stubLockedGroupTag(4352L, highUuid, EntityState.ACTIVE);
    stubSelectableGroupTag(4351L, lowUuid);
    stubLockedGroupTag(4351L, lowUuid, EntityState.ACTIVE);

    service.patch(
        task.getUuid(), tagPatch(new java.util.LinkedHashSet<>(List.of(highUuid, lowUuid))));

    final org.mockito.InOrder order = inOrder(tagRepository);
    order.verify(tagRepository).lockByIdAcrossOwners(4351L);
    order.verify(tagRepository).lockByIdAcrossOwners(4352L);
  }

  /** Baut einen Patch, der nur die Tag-Wunschmenge setzt (PUT-Set). */
  private static TaskPatchInput tagPatch(final Set<UUID> tagUuids) {
    return new TaskPatchInput(
        PatchValue.absent(),
        PatchValue.absent(),
        PatchValue.absent(),
        PatchValue.of(tagUuids),
        PatchValue.absent(),
        PatchValue.absent(),
        PatchValue.absent(),
        List.of(),
        List.of());
  }

  /** Baut einen Verbund-Tag mit Eigentuemer ({@code TENANT_ID} des Tags). */
  private static de.brasi.nova.taskmanagement.entity.TaskTag groupTag(
      final Long id, final UUID uuid, final String entryValue, final long owner) {
    final de.brasi.nova.taskmanagement.entity.TaskTag tag = tagWithId(id, uuid, entryValue);
    tag.setTenantId(owner);
    return tag;
  }

  /** Baut ein aktives TaskTagAssignment mit setzender Firma. */
  private static TaskTagAssignment assignment(
      final Long id, final Long taskId, final Long tagId, final long settingFirmId) {
    final TaskTagAssignment a = assignment(id, taskId, tagId);
    a.setSettingFirmId(settingFirmId);
    return a;
  }

  /** Baut einen TaskTag mit interner Id, UUID und Bezeichnung ({@code entryValue}). */
  private static de.brasi.nova.taskmanagement.entity.TaskTag tagWithId(
      final Long id, final UUID uuid, final String entryValue) {
    final de.brasi.nova.taskmanagement.entity.TaskTag tag =
        new de.brasi.nova.taskmanagement.entity.TaskTag();
    tag.setId(id);
    tag.setUuid(uuid);
    tag.setEntryValue(entryValue);
    return tag;
  }

  /** Baut ein aktives TaskTagAssignment mit interner Id und Tag-Id. */
  private static de.brasi.nova.taskmanagement.entity.TaskTagAssignment assignment(
      final Long id, final Long taskId, final Long tagId) {
    final de.brasi.nova.taskmanagement.entity.TaskTagAssignment a =
        new de.brasi.nova.taskmanagement.entity.TaskTagAssignment();
    a.setId(id);
    a.setTaskId(taskId);
    a.setTagId(tagId);
    a.setTenantId(TENANT_ID);
    a.setEntityState(io.keel.framework.api.model.EntityState.ACTIVE);
    return a;
  }

  // ---- Intake #153 Thema 5: fremde Teilnehmer schreiben ---------------------------------------

  private static final long FOREIGN_TASK_TENANT_ID = 591L;
  private static final UUID FOREIGN_TASK_TENANT_UUID =
      UUID.fromString("00000059-0000-0059-0000-000000000591");
  private static final UUID FOREIGN_TASK_UUID =
      UUID.fromString("00000059-0000-0059-0000-0000000005a1");
  private static final Long FOREIGN_TASK_ID = 5910L;
  private static final UUID D_READER = UUID.fromString("00000059-0000-0059-0000-0000000005b1");

  @Test
  @DisplayName(
      "#153 fremd ACTIVE: Patch laeuft unter D mit Verlauf, Bump des Akteurs in seiner Firma X,"
          + " ohne UserState")
  void i153_foreign_active_patches_under_task_tenant() {
    final Task task = givenForeignWrite();
    final java.util.concurrent.atomic.AtomicReference<Long> tenantAtHistory =
        new java.util.concurrent.atomic.AtomicReference<>();
    final java.util.concurrent.atomic.AtomicReference<Boolean> scopeAtHistory =
        new java.util.concurrent.atomic.AtomicReference<>();
    org.mockito.Mockito.doAnswer(
            inv -> {
              tenantAtHistory.set(
                  io.keel.framework.api.security.tenant.TenantContextHolder.getTenant()
                      .map(TenantInfo::id)
                      .orElse(null));
              scopeAtHistory.set(
                  de.brasi.nova.taskmanagement.security.ForeignTaskAccess.foreignScopeActive());
              return null;
            })
        .when(historyService)
        .record(any(), anyLong(), any(), any(), any());
    when(userStateQueryRepository.findActiveUserRefsByTaskId(FOREIGN_TASK_ID))
        .thenReturn(List.of(mutedState(D_READER, FOREIGN_TASK_ID)));

    service.patch(FOREIGN_TASK_UUID, titlePatch("Neuer Titel"));

    verify(historyService)
        .record(
            eq(FOREIGN_TASK_ID),
            eq(FOREIGN_TASK_TENANT_ID),
            eq(USER_REF),
            eq("Titel geaendert"),
            any());
    assertThat(tenantAtHistory.get()).isEqualTo(FOREIGN_TASK_TENANT_ID);
    final Boolean scope = scopeAtHistory.get();
    assertThat(scope).isTrue();
    assertThat(task.getTitle()).isEqualTo("Neuer Titel");
    verify(taskRepository).save(task);
    verify(membershipGuard, never()).requireWriteMember(any(), any(), anyLong());
    // Teil 2: Leser aus D werden in D gebumpt, der fremde Akteur in seiner Firma X (nie in D).
    verify(inboxGenerationService)
        .bumpSorted(
            eq(FOREIGN_TASK_TENANT_ID),
            org.mockito.ArgumentMatchers.argThat(
                c -> c.contains(D_READER) && !c.contains(USER_REF)));
    verify(inboxGenerationService)
        .bumpSorted(eq(TENANT_ID), org.mockito.ArgumentMatchers.argThat(c -> c.contains(USER_REF)));
    verify(inboxSignalService)
        .invalidate(eq(TENANT_ID), org.mockito.ArgumentMatchers.argThat(c -> c.contains(USER_REF)));
    verify(inboxSignalService, never())
        .invalidate(
            eq(FOREIGN_TASK_TENANT_ID),
            org.mockito.ArgumentMatchers.argThat(c -> c.contains(USER_REF)));
    org.mockito.Mockito.verifyNoInteractions(userStateService);
    // Kontext nach dem Patch wieder X.
    assertThat(
            io.keel.framework.api.security.tenant.TenantContextHolder.getTenant()
                .map(TenantInfo::id))
        .contains(TENANT_ID);
  }

  @Test
  @DisplayName(
      "#153 fremd: hat dieselbe UUID in D einen eigenen State, behaelt (D, UUID) Bump und Signal;"
          + " der Akteur wird zusaetzlich als (X, UUID) gebumpt")
  void i153_foreign_actor_with_same_uuid_state_in_task_tenant_is_bumped_in_both_tenants() {
    givenForeignWrite();
    when(userStateQueryRepository.findActiveUserRefsByTaskId(FOREIGN_TASK_ID))
        .thenReturn(
            List.of(mutedState(D_READER, FOREIGN_TASK_ID), mutedState(USER_REF, FOREIGN_TASK_ID)));

    service.patch(FOREIGN_TASK_UUID, titlePatch("Neuer Titel"));

    verify(inboxGenerationService)
        .bumpSorted(
            eq(FOREIGN_TASK_TENANT_ID),
            org.mockito.ArgumentMatchers.argThat(
                c -> c.contains(D_READER) && c.contains(USER_REF)));
    verify(inboxSignalService)
        .invalidate(
            eq(FOREIGN_TASK_TENANT_ID),
            org.mockito.ArgumentMatchers.argThat(
                c -> c.contains(D_READER) && c.contains(USER_REF)));
    verify(inboxGenerationService)
        .bumpSorted(eq(TENANT_ID), org.mockito.ArgumentMatchers.argThat(c -> c.contains(USER_REF)));
    verify(inboxSignalService)
        .invalidate(eq(TENANT_ID), org.mockito.ArgumentMatchers.argThat(c -> c.contains(USER_REF)));
  }

  @Test
  @DisplayName("#153 fremd ohne WRITE-Zugang (z. B. ENDED): neutrale 404 ohne Schreibung")
  void i153_foreign_without_write_access_is_404() {
    when(taskRepository.findByUuid(FOREIGN_TASK_UUID.toString())).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.patch(FOREIGN_TASK_UUID, titlePatch("Neuer Titel")))
        .isInstanceOf(EntityNotFoundException.class)
        .hasMessage("Aufgabe nicht gefunden.");
    verify(membershipGuard)
        .resolveForeign(FOREIGN_TASK_UUID, TENANT_ID, USER_REF, TaskMembershipGuard.Mode.WRITE);
    verify(historyService, never()).record(any(), anyLong(), any(), any(), any());
    verify(taskRepository, never()).save(any(Task.class));
  }

  // ---- Intake #153 Thema 6: Tags auf Dienstleister-Aufgaben (PATCH als Firma der Beteiligung) --

  /** Verbund-Eigentuemer des Dienstleisters D: fuer D waehlbar, fuer X nicht. */
  private static final long PROVIDER_GROUP_OWNER = 66L;

  @Test
  @DisplayName(
      "#153 T6 fremd setzt Tags: neue Zuordnungen mit SETZENDE_FIRMA_ID = X, TENANT_ID = D")
  void i153_foreign_tags_set_with_participation_firm() {
    givenForeignWrite();
    final UUID globalUuid = UUID.randomUUID();
    final UUID groupUuid = UUID.randomUUID();
    when(tagAssignmentQueryRepository.findActiveByTaskId(FOREIGN_TASK_ID)).thenReturn(List.of());
    when(tagRepository.findActiveByUuid(globalUuid.toString()))
        .thenReturn(Optional.of(tagWithId(5911L, globalUuid, "Global")));
    stubSelectableGroupTag(5912L, groupUuid);
    stubLockedGroupTag(5912L, groupUuid, EntityState.ACTIVE);

    service.patch(FOREIGN_TASK_UUID, tagPatch(Set.of(globalUuid, groupUuid)));

    final org.mockito.ArgumentCaptor<TaskTagAssignment> saved =
        org.mockito.ArgumentCaptor.forClass(TaskTagAssignment.class);
    verify(tagAssignmentQueryRepository, times(2)).save(saved.capture());
    assertThat(saved.getAllValues())
        .extracting(TaskTagAssignment::getTagId)
        .containsExactlyInAnyOrder(5911L, 5912L);
    assertThat(saved.getAllValues())
        .allSatisfy(
            a -> {
              assertThat(a.getSettingFirmId()).isEqualTo(TENANT_ID);
              assertThat(a.getTenantId()).isEqualTo(FOREIGN_TASK_TENANT_ID);
              assertThat(a.getTaskId()).isEqualTo(FOREIGN_TASK_ID);
            });
  }

  @Test
  @DisplayName("#153 T6 fremd mit leerer Liste: Zuordnungen des Dienstleisters bleiben")
  void i153_foreign_empty_list_keeps_provider_assignments() {
    givenForeignWrite();
    final TaskTagAssignment legacy = foreignAssignment(5923L, 5933L, null);
    when(tagAssignmentQueryRepository.findActiveByTaskId(FOREIGN_TASK_ID))
        .thenReturn(
            List.of(
                foreignAssignment(5921L, 5931L, FOREIGN_TASK_TENANT_ID),
                foreignAssignment(5922L, 5932L, FOREIGN_TASK_TENANT_ID),
                legacy));
    when(tagRepository.findAnyByIdAcrossOwners(5931L))
        .thenReturn(Optional.of(tagWithId(5931L, UUID.randomUUID(), "Global D")));
    when(tagRepository.findAnyByIdAcrossOwners(5932L))
        .thenReturn(
            Optional.of(groupTag(5932L, UUID.randomUUID(), "Verbund D", PROVIDER_GROUP_OWNER)));
    when(tagVisibilityPolicy.isAssignmentVisible(
            PROVIDER_GROUP_OWNER, FOREIGN_TASK_TENANT_ID, TENANT_ID, FOREIGN_TASK_TENANT_ID))
        .thenReturn(true);

    service.patch(FOREIGN_TASK_UUID, tagPatch(Set.of()));

    verify(tagAssignmentQueryRepository, never()).save(any());
    verify(tagAssignmentQueryRepository, never()).deactivateAllByIds(any());
    verify(historyService, never()).record(any(), anyLong(), any(), any(), any());
    verify(taskRepository, never()).save(any(Task.class));
  }

  @Test
  @DisplayName("#153 T6 fremd schickt sichtbaren Verbund-Tag von D: No-op, kein 400")
  void i153_foreign_sends_provider_group_tag_is_noop() {
    givenForeignWrite();
    final UUID providerUuid = UUID.randomUUID();
    final de.brasi.nova.taskmanagement.entity.TaskTag providerTag =
        groupTag(5941L, providerUuid, "Verbund D", PROVIDER_GROUP_OWNER);
    when(tagAssignmentQueryRepository.findActiveByTaskId(FOREIGN_TASK_ID))
        .thenReturn(List.of(foreignAssignment(5942L, 5941L, FOREIGN_TASK_TENANT_ID)));
    when(tagAssignmentQueryRepository.findActiveTagUuidsByTaskId(FOREIGN_TASK_ID))
        .thenReturn(List.of(providerUuid.toString()));
    when(tagRepository.findByUuid(providerUuid.toString())).thenReturn(Optional.empty());
    when(tagRepository.findAnyByIdAcrossOwners(5941L)).thenReturn(Optional.of(providerTag));
    when(tagRepository.findActiveByUuidAcrossOwners(providerUuid.toString()))
        .thenReturn(Optional.of(providerTag));
    when(tagVisibilityPolicy.isAssignmentVisible(
            PROVIDER_GROUP_OWNER, FOREIGN_TASK_TENANT_ID, TENANT_ID, FOREIGN_TASK_TENANT_ID))
        .thenReturn(true);
    when(tagVisibilityPolicy.isSelectable(PROVIDER_GROUP_OWNER, TENANT_ID)).thenReturn(false);

    service.patch(FOREIGN_TASK_UUID, tagPatch(Set.of(providerUuid)));

    verify(tagAssignmentQueryRepository, never()).save(any());
    verify(tagAssignmentQueryRepository, never()).deactivateAllByIds(any());
    verify(historyService, never()).record(any(), anyLong(), any(), any(), any());
    verify(tagRepository, never()).lockByIdAcrossOwners(any());
  }

  @Test
  @DisplayName(
      "#153 T6 fremd schickt fremden oder verborgenen Verbund-Tag: derselbe 400 wie unbekannt")
  void i153_foreign_sends_other_group_tag_400() {
    givenForeignWrite();
    final UUID hiddenAssignedUuid = UUID.randomUUID();
    final UUID otherUuid = UUID.randomUUID();
    final de.brasi.nova.taskmanagement.entity.TaskTag hiddenAssigned =
        groupTag(5951L, hiddenAssignedUuid, "Verbund D verborgen", 88L);
    final de.brasi.nova.taskmanagement.entity.TaskTag other =
        groupTag(5952L, otherUuid, "Verbund fremd", 88L);
    when(tagAssignmentQueryRepository.findActiveByTaskId(FOREIGN_TASK_ID))
        .thenReturn(List.of(foreignAssignment(5953L, 5951L, FOREIGN_TASK_TENANT_ID)));
    when(tagAssignmentQueryRepository.findActiveTagUuidsByTaskId(FOREIGN_TASK_ID))
        .thenReturn(List.of(hiddenAssignedUuid.toString()));
    when(tagRepository.findAnyByIdAcrossOwners(5951L)).thenReturn(Optional.of(hiddenAssigned));
    when(tagVisibilityPolicy.isAssignmentVisible(
            88L, FOREIGN_TASK_TENANT_ID, TENANT_ID, FOREIGN_TASK_TENANT_ID))
        .thenReturn(false);
    when(tagVisibilityPolicy.isSelectable(88L, TENANT_ID)).thenReturn(false);
    for (final de.brasi.nova.taskmanagement.entity.TaskTag tag : List.of(hiddenAssigned, other)) {
      final String uuid = tag.getUuid().toString();
      when(tagRepository.findByUuid(uuid)).thenReturn(Optional.empty());
      when(tagRepository.findActiveByUuid(uuid)).thenReturn(Optional.empty());
      when(tagRepository.findActiveByUuidAcrossOwners(uuid)).thenReturn(Optional.of(tag));
      when(tagRepository.findAnyByUuidAcrossOwners(uuid)).thenReturn(Optional.of(tag));
    }

    final Throwable assigned =
        org.assertj.core.api.Assertions.catchThrowable(
            () -> service.patch(FOREIGN_TASK_UUID, tagPatch(Set.of(hiddenAssignedUuid))));
    final Throwable free =
        org.assertj.core.api.Assertions.catchThrowable(
            () -> service.patch(FOREIGN_TASK_UUID, tagPatch(Set.of(otherUuid))));

    assertThat(assigned).isInstanceOf(EntityValidationException.class);
    assertThat(free).isInstanceOf(EntityValidationException.class);
    assertThat(assigned.getMessage().replace(hiddenAssignedUuid.toString(), "<uuid>"))
        .isEqualTo(free.getMessage().replace(otherUuid.toString(), "<uuid>"));
    verify(tagAssignmentQueryRepository, never()).save(any());
    verify(tagAssignmentQueryRepository, never()).deactivateAllByIds(any());
    verify(historyService, never()).record(any(), anyLong(), any(), any(), any());
  }

  @Test
  @DisplayName("#153 T6 fremd entfernt eigene Zuordnung; die von D gesetzte bleibt")
  void i153_foreign_removes_own_assignment() {
    givenForeignWrite();
    when(tagAssignmentQueryRepository.findActiveByTaskId(FOREIGN_TASK_ID))
        .thenReturn(
            List.of(
                foreignAssignment(5961L, 5971L, TENANT_ID),
                foreignAssignment(5962L, 5972L, FOREIGN_TASK_TENANT_ID)));
    when(tagRepository.findAnyByIdAcrossOwners(5971L))
        .thenReturn(Optional.of(tagWithId(5971L, UUID.randomUUID(), "Global X")));
    when(tagRepository.findAnyByIdAcrossOwners(5972L))
        .thenReturn(Optional.of(tagWithId(5972L, UUID.randomUUID(), "Global D")));

    service.patch(FOREIGN_TASK_UUID, tagPatch(Set.of()));

    verify(tagAssignmentQueryRepository).deactivateAllByIds(List.of(5961L));
    verify(historyService)
        .record(
            eq(FOREIGN_TASK_ID),
            eq(FOREIGN_TASK_TENANT_ID),
            eq(USER_REF),
            eq("Tag entfernt"),
            eq("Global X"));
    verify(historyService, times(1)).record(any(), anyLong(), any(), eq("Tag entfernt"), any());
  }

  @Test
  @DisplayName("#153 T6 Dienstleister mit leerer Liste: Zuordnungen von X bleiben")
  void i153_provider_patch_keeps_foreign_assignments() {
    final Long taskId = 5980L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    when(tagAssignmentQueryRepository.findActiveByTaskId(taskId))
        .thenReturn(
            List.of(
                assignment(5981L, taskId, 5991L, TENANT_ID),
                assignment(5982L, taskId, 5992L, OTHER_FIRM),
                assignment(5983L, taskId, 5993L, OTHER_FIRM)));
    when(tagRepository.findAnyByIdAcrossOwners(5991L))
        .thenReturn(Optional.of(tagWithId(5991L, UUID.randomUUID(), "Global D")));
    when(tagRepository.findAnyByIdAcrossOwners(5992L))
        .thenReturn(Optional.of(tagWithId(5992L, UUID.randomUUID(), "Global X")));
    when(tagRepository.findAnyByIdAcrossOwners(5993L))
        .thenReturn(Optional.of(groupTag(5993L, UUID.randomUUID(), "Verbund X", 88L)));
    when(tagVisibilityPolicy.isAssignmentVisible(88L, OTHER_FIRM, TENANT_ID, TENANT_ID))
        .thenReturn(false);

    service.patch(task.getUuid(), tagPatch(Set.of()));

    verify(tagAssignmentQueryRepository).deactivateAllByIds(List.of(5981L));
    verify(historyService, times(1)).record(anyLong(), anyLong(), any(), eq("Tag entfernt"), any());
    verify(historyService)
        .record(eq(taskId), eq(TENANT_ID), any(), eq("Tag entfernt"), eq("Global D"));
  }

  @Test
  @DisplayName(
      "#153 T6 Dienstleister schickt verborgenen Verbund-Tag des fremden Teilnehmers: 400 wie"
          + " unbekannt, Zuordnung bleibt")
  void i153_provider_sends_hidden_foreign_group_tag_400() {
    final Long taskId = 6000L;
    final Task task = taskWithId(taskId, UUID.randomUUID());
    when(taskRepository.findByUuid(any())).thenReturn(Optional.of(task));
    final UUID hiddenUuid = UUID.randomUUID();
    final de.brasi.nova.taskmanagement.entity.TaskTag hidden =
        groupTag(6001L, hiddenUuid, "Verbund X", 88L);
    when(tagAssignmentQueryRepository.findActiveByTaskId(taskId))
        .thenReturn(List.of(assignment(6002L, taskId, 6001L, OTHER_FIRM)));
    when(tagAssignmentQueryRepository.findActiveTagUuidsByTaskId(taskId))
        .thenReturn(List.of(hiddenUuid.toString()));
    when(tagRepository.findAnyByIdAcrossOwners(6001L)).thenReturn(Optional.of(hidden));
    when(tagVisibilityPolicy.isAssignmentVisible(88L, OTHER_FIRM, TENANT_ID, TENANT_ID))
        .thenReturn(false);
    when(tagVisibilityPolicy.isSelectable(88L, TENANT_ID)).thenReturn(false);
    when(tagRepository.findByUuid(hiddenUuid.toString())).thenReturn(Optional.empty());
    when(tagRepository.findActiveByUuidAcrossOwners(hiddenUuid.toString()))
        .thenReturn(Optional.of(hidden));

    assertThatThrownBy(() -> service.patch(task.getUuid(), tagPatch(Set.of(hiddenUuid))))
        .isInstanceOf(EntityValidationException.class)
        .hasMessage("Unbekannte oder inaktive Tag-UUID: '" + hiddenUuid + "'.");
    verify(tagAssignmentQueryRepository, never()).save(any());
    verify(tagAssignmentQueryRepository, never()).deactivateAllByIds(any());
    verify(historyService, never()).record(anyLong(), anyLong(), any(), any(), any());
  }

  @Test
  @DisplayName("#153 T6 fremd reaktiviert Zuordnung von D: SETZENDE_FIRMA_ID = X, TENANT_ID = D")
  void i153_foreign_reactivation_sets_foreign_firm() {
    givenForeignWrite();
    final UUID tagUuid = UUID.randomUUID();
    when(tagAssignmentQueryRepository.findActiveByTaskId(FOREIGN_TASK_ID)).thenReturn(List.of());
    when(tagRepository.findActiveByUuid(tagUuid.toString()))
        .thenReturn(Optional.of(tagWithId(6011L, tagUuid, "Global")));
    final TaskTagAssignment inactive = foreignAssignment(6012L, 6011L, FOREIGN_TASK_TENANT_ID);
    inactive.setEntityState(EntityState.DEACTIVE);
    when(tagAssignmentQueryRepository.findByTaskIdAndTagId(FOREIGN_TASK_ID, 6011L))
        .thenReturn(Optional.of(inactive));

    service.patch(FOREIGN_TASK_UUID, tagPatch(Set.of(tagUuid)));

    verify(tagAssignmentQueryRepository).save(inactive);
    assertThat(inactive.getEntityState()).isEqualTo(EntityState.ACTIVE);
    assertThat(inactive.getSettingFirmId()).isEqualTo(TENANT_ID);
    assertThat(inactive.getTenantId()).isEqualTo(FOREIGN_TASK_TENANT_ID);
  }

  @Test
  @DisplayName(
      "#153 T6 fremd setzt und entfernt Verbund-Tags, die D nicht sieht: kein Verlaufseintrag (E1)")
  void i153_foreign_hidden_group_tag_writes_no_history() {
    givenForeignWrite();
    final UUID addUuid = UUID.randomUUID();
    when(tagAssignmentQueryRepository.findActiveByTaskId(FOREIGN_TASK_ID))
        .thenReturn(List.of(foreignAssignment(6021L, 6022L, TENANT_ID)));
    when(tagRepository.findAnyByIdAcrossOwners(6022L))
        .thenReturn(Optional.of(groupTag(6022L, UUID.randomUUID(), "Verbund X alt", GROUP_OWNER)));
    // Fuer X sichtbar (eigener Verbund), fuer D verborgen.
    when(tagVisibilityPolicy.isAssignmentVisible(
            GROUP_OWNER, TENANT_ID, TENANT_ID, FOREIGN_TASK_TENANT_ID))
        .thenReturn(true);
    when(tagVisibilityPolicy.isAssignmentVisible(
            GROUP_OWNER, TENANT_ID, FOREIGN_TASK_TENANT_ID, FOREIGN_TASK_TENANT_ID))
        .thenReturn(false);
    stubSelectableGroupTag(6023L, addUuid);
    stubLockedGroupTag(6023L, addUuid, EntityState.ACTIVE);

    service.patch(FOREIGN_TASK_UUID, tagPatch(Set.of(addUuid)));

    verify(tagAssignmentQueryRepository).save(any());
    verify(tagAssignmentQueryRepository).deactivateAllByIds(List.of(6021L));
    verify(historyService, never()).record(any(), anyLong(), any(), any(), any());
  }

  @Test
  @DisplayName("#153 T6 fremd setzt globalen Tag: Verlauf in D wie bisher")
  void i153_foreign_global_tag_writes_history() {
    givenForeignWrite();
    final UUID tagUuid = UUID.randomUUID();
    when(tagAssignmentQueryRepository.findActiveByTaskId(FOREIGN_TASK_ID)).thenReturn(List.of());
    when(tagRepository.findActiveByUuid(tagUuid.toString()))
        .thenReturn(Optional.of(tagWithId(6031L, tagUuid, "Global")));

    service.patch(FOREIGN_TASK_UUID, tagPatch(Set.of(tagUuid)));

    verify(historyService)
        .record(
            eq(FOREIGN_TASK_ID),
            eq(FOREIGN_TASK_TENANT_ID),
            eq(USER_REF),
            eq("Tag hinzugefuegt"),
            eq("Global"));
  }

  @Test
  @DisplayName(
      "#153 T6 fremd schickt globalen Tag, den D schon gesetzt hat: No-op, bleibt Zuordnung von D"
          + " (E5)")
  void i153_foreign_sends_provider_global_tag_is_noop() {
    givenForeignWrite();
    final UUID tagUuid = UUID.randomUUID();
    final de.brasi.nova.taskmanagement.entity.TaskTag global =
        tagWithId(6041L, tagUuid, "Global D");
    final TaskTagAssignment providerAssignment =
        foreignAssignment(6042L, 6041L, FOREIGN_TASK_TENANT_ID);
    when(tagAssignmentQueryRepository.findActiveByTaskId(FOREIGN_TASK_ID))
        .thenReturn(List.of(providerAssignment));
    when(tagAssignmentQueryRepository.findActiveTagUuidsByTaskId(FOREIGN_TASK_ID))
        .thenReturn(List.of(tagUuid.toString()));
    when(tagRepository.findAnyByIdAcrossOwners(6041L)).thenReturn(Optional.of(global));
    when(tagRepository.findByUuid(tagUuid.toString())).thenReturn(Optional.of(global));

    service.patch(FOREIGN_TASK_UUID, tagPatch(Set.of(tagUuid)));

    verify(tagAssignmentQueryRepository, never()).save(any());
    verify(tagAssignmentQueryRepository, never()).deactivateAllByIds(any());
    verify(historyService, never()).record(any(), anyLong(), any(), any(), any());
    assertThat(providerAssignment.getSettingFirmId()).isEqualTo(FOREIGN_TASK_TENANT_ID);
  }

  /** Aktive Zuordnung auf der fremden Aufgabe in D mit setzender Firma (null = Altbestand). */
  private static TaskTagAssignment foreignAssignment(
      final Long id, final Long tagId, final Long settingFirmId) {
    final TaskTagAssignment a = assignment(id, FOREIGN_TASK_ID, tagId);
    a.setTenantId(FOREIGN_TASK_TENANT_ID);
    a.setSettingFirmId(settingFirmId);
    return a;
  }

  /** Fremde Aufgabe in D, fuer den Akteur aus X per WRITE aufloesbar (laufende Beziehung). */
  private Task givenForeignWrite() {
    final Task task = taskWithId(FOREIGN_TASK_ID, FOREIGN_TASK_UUID);
    task.setTenantId(FOREIGN_TASK_TENANT_ID);
    when(taskRepository.findByUuid(FOREIGN_TASK_UUID.toString())).thenReturn(Optional.empty());
    when(taskRepository.save(any(Task.class))).thenReturn(task);
    when(membershipGuard.resolveForeign(
            FOREIGN_TASK_UUID, TENANT_ID, USER_REF, TaskMembershipGuard.Mode.WRITE))
        .thenReturn(
            Optional.of(
                new de.brasi.nova.taskmanagement.security.ForeignTaskAccess(
                    task,
                    new TenantInfo(FOREIGN_TASK_TENANT_UUID, FOREIGN_TASK_TENANT_ID),
                    new de.brasi.nova.taskmanagement.participant.ForeignParticipation(
                        de.brasi.nova.taskmanagement.participant.ForeignParticipationStatus.ACTIVE,
                        TENANT_ID,
                        de.brasi.nova.taskmanagement.participant.AdmissionReason.PROVIDER,
                        false))));
    return task;
  }

  /** Patch nur mit Titel. */
  private static TaskPatchInput titlePatch(final String title) {
    return new TaskPatchInput(
        PatchValue.of(title),
        PatchValue.absent(),
        PatchValue.absent(),
        PatchValue.absent(),
        PatchValue.absent(),
        PatchValue.absent(),
        PatchValue.absent(),
        List.of(),
        List.of());
  }

  // ---- Intake #153, Thema 5 Teil 2: Verdrahtung fremder Empfaenger (B4b) ----

  /** Fremde Empfaenger: standardmaessig keine (leere Lesungen, kein Mute). */
  private final de.brasi.nova.taskmanagement.notification.ForeignRecipientReader
      foreignRecipientReader = emptyForeignRecipientReader();

  private static de.brasi.nova.taskmanagement.notification.ForeignRecipientReader
      emptyForeignRecipientReader() {
    final de.brasi.nova.taskmanagement.notification.ForeignRecipientReader reader =
        org.mockito.Mockito.mock(
            de.brasi.nova.taskmanagement.notification.ForeignRecipientReader.class);
    org.mockito.Mockito.lenient()
        .when(
            reader.memberRecipients(
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyLong()))
        .thenReturn(de.brasi.nova.taskmanagement.notification.ForeignRecipients.empty());
    org.mockito.Mockito.lenient()
        .when(
            reader.assigneeRecipients(
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyLong()))
        .thenReturn(de.brasi.nova.taskmanagement.notification.ForeignRecipients.empty());
    return reader;
  }

  /**
   * Echter PersonalScope ueber den Test-Mocks (Bump, Signal, Emit verifizierbar); jede Firma
   * bekannt.
   */
  private de.brasi.nova.taskmanagement.participant.PersonalScope personalScopeForTest() {
    final de.brasi.nova.taskmanagement.refentity.FirmReadRepository firms =
        org.mockito.Mockito.mock(de.brasi.nova.taskmanagement.refentity.FirmReadRepository.class);
    org.mockito.Mockito.lenient()
        .when(firms.findUuidByTenantId(org.mockito.ArgumentMatchers.anyLong()))
        .thenReturn(java.util.Optional.of(java.util.UUID.randomUUID()));
    return new de.brasi.nova.taskmanagement.participant.PersonalScope(
        firms, inboxGenerationService, inboxSignalService, notificationService);
  }
}
