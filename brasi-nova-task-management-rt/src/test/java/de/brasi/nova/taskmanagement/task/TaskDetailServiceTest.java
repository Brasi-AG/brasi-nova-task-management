package de.brasi.nova.taskmanagement.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import de.brasi.nova.taskmanagement.attachment.AttachmentQueryService;
import de.brasi.nova.taskmanagement.entity.Task;
import de.brasi.nova.taskmanagement.entity.TaskParticipant;
import de.brasi.nova.taskmanagement.entity.TaskUserState;
import de.brasi.nova.taskmanagement.entity.enums.ExitKind;
import de.brasi.nova.taskmanagement.entity.enums.ParticipantKind;
import de.brasi.nova.taskmanagement.inbox.InboxEnrichmentAssembler;
import de.brasi.nova.taskmanagement.participant.AdmissionReason;
import de.brasi.nova.taskmanagement.participant.ForeignParticipation;
import de.brasi.nova.taskmanagement.participant.ForeignParticipationStatus;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import de.brasi.nova.taskmanagement.repository.BaseTaskRepository;
import de.brasi.nova.taskmanagement.repository.GroupTagAssignmentRow;
import de.brasi.nova.taskmanagement.repository.HandoverTargetRow;
import de.brasi.nova.taskmanagement.repository.TaskHandoverQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskHistoryEntryQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskParticipantQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskTagAssignmentQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskTagRefRow;
import de.brasi.nova.taskmanagement.repository.TaskUserStateQueryRepository;
import de.brasi.nova.taskmanagement.resolver.DictionaryCodeResolver;
import de.brasi.nova.taskmanagement.security.ForeignTaskAccess;
import de.brasi.nova.taskmanagement.security.TaskMembershipGuard;
import de.brasi.nova.taskmanagement.tag.TagVisibilityPolicy;
import de.brasi.nova.taskmanagement.task.model.TagRefModel;
import de.brasi.nova.taskmanagement.task.model.TaskDetailModel;
import de.brasi.nova.taskmanagement.time.AuditTimeConverter;
import io.keel.framework.api.exception.EntityNotFoundException;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Unit-Tests fuer {@link TaskDetailService} (gemockt, kein DB-Zugriff).
 *
 * <p>Fokus P2 (per-Task-Read-Contract): GET /tasks/{id} liefert die aktuellen Assignee- und
 * Tag-GUID-Sets (stabil sortiert, non-null), damit ein Client vor PUT /assignees bzw. PATCH tagIds
 * read-modify-write fahren kann. Die Tag-GUIDs kommen faithful aus einer JOIN-Projektion ({@code
 * findActiveTagUuidsByTaskId}) - unabhaengig von Katalog-Status/Visibility.
 */
class TaskDetailServiceTest {

  private static final long TENANT_ID = 500L;
  private static final UUID TENANT_UUID = UUID.randomUUID();
  private static final UUID USER_REF = UUID.fromString("00000000-0000-0000-0000-0000000000a0");
  private static final LocalDateTime PAST = LocalDateTime.of(2020, 1, 1, 0, 0);

  private BaseTaskRepository taskRepository;
  private TaskHistoryEntryQueryRepository historyRepository;
  private TaskParticipantQueryRepository participantQueryRepository;
  private TaskTagAssignmentQueryRepository tagAssignmentQueryRepository;
  private TaskUserStateQueryRepository userStateQueryRepository;
  private TaskHandoverQueryRepository handoverQueryRepository;
  private DictionaryCodeResolver resolver;
  private TaskMembershipGuard membershipGuard;
  private TaskSourceRegistry sourceRegistry;
  private TagVisibilityPolicy tagVisibilityPolicy;
  private TaskDetailService service;

  @BeforeEach
  void setUp() {
    taskRepository = mock(BaseTaskRepository.class);
    historyRepository = mock(TaskHistoryEntryQueryRepository.class);
    participantQueryRepository = mock(TaskParticipantQueryRepository.class);
    tagAssignmentQueryRepository = mock(TaskTagAssignmentQueryRepository.class);
    userStateQueryRepository = mock(TaskUserStateQueryRepository.class);
    handoverQueryRepository = mock(TaskHandoverQueryRepository.class);
    resolver = mock(DictionaryCodeResolver.class);
    membershipGuard = mock(TaskMembershipGuard.class);
    sourceRegistry = mock(TaskSourceRegistry.class);
    tagVisibilityPolicy = mock(TagVisibilityPolicy.class);
    when(tagVisibilityPolicy.scoped()).thenReturn(tagVisibilityPolicy);

    service =
        new TaskDetailService(
            taskRepository,
            historyRepository,
            participantQueryRepository,
            tagAssignmentQueryRepository,
            userStateQueryRepository,
            handoverQueryRepository,
            new InboxEnrichmentAssembler(),
            resolver,
            new AuditTimeConverter("Europe/Berlin"),
            membershipGuard,
            sourceRegistry,
            mock(AttachmentQueryService.class),
            tagVisibilityPolicy,
            new TaskMembershipAssembler(mock(FirmReadRepository.class)));

    when(resolver.resolveTaskStatusCode(any())).thenReturn("OPEN");
    when(resolver.resolveTaskPriorityCode(any())).thenReturn("NORMAL");
    when(resolver.resolveTaskDirectionCode(any())).thenReturn("CUSTOMER_INTERNAL");
    when(historyRepository.findByTaskIdOrderByCreatedAtDesc(anyLong())).thenReturn(List.of());
    // Default: BE-3-Anreicherungs-Batch-Querys liefern leer (EMPTY-Anreicherung).
    when(participantQueryRepository.findActiveByTaskIds(any())).thenReturn(List.of());
    when(userStateQueryRepository.findByTaskIdsAndUserRef(any(), any())).thenReturn(List.of());
    // BE-7: Default kein sichtbares Handover-Ereignis.
    when(handoverQueryRepository.findVisibleHandoverTargets(any(), any(), any()))
        .thenReturn(List.of());
  }

  @Test
  void detailReturnsStoredSourceAndOnlyRegistryBuiltHref() {
    final long taskId = 1009L;
    final UUID taskUuid = UUID.randomUUID();
    final UUID sourceRef = UUID.randomUUID();
    final Task task = task(taskId, taskUuid);
    task.setSourceModule("application");
    task.setSourceEntityType("customer");
    task.setSourceEntityRef(sourceRef);
    when(taskRepository.findByUuid(taskUuid.toString())).thenReturn(Optional.of(task));
    when(participantQueryRepository.findActiveAssigneesByTaskId(taskId)).thenReturn(List.of());
    when(tagAssignmentQueryRepository.findActiveTagUuidsByTaskId(taskId)).thenReturn(List.of());
    when(sourceRegistry.href("application", "customer", sourceRef, TENANT_UUID)).thenReturn(null);

    final TaskDetailModel detail = service.loadDetail(taskUuid, TENANT_ID, TENANT_UUID, USER_REF);

    assertThat(detail.source().module()).isEqualTo("application");
    assertThat(detail.source().entityType()).isEqualTo("customer");
    assertThat(detail.source().entityRef()).isEqualTo(sourceRef);
    assertThat(detail.source().href()).isNull();
    org.mockito.Mockito.verify(sourceRegistry)
        .href("application", "customer", sourceRef, TENANT_UUID);
  }

  @Test
  void legacySourceOutsideCreateInputGrammarDoesNotBlockAuthorizedDetail() {
    final long taskId = 1010L;
    final UUID taskUuid = UUID.randomUUID();
    final UUID sourceRef = UUID.randomUUID();
    final Task task = task(taskId, taskUuid);
    task.setSourceModule("Application");
    task.setSourceEntityType("legacy_customer");
    task.setSourceEntityRef(sourceRef);
    when(taskRepository.findByUuid(taskUuid.toString())).thenReturn(Optional.of(task));
    when(participantQueryRepository.findActiveAssigneesByTaskId(taskId)).thenReturn(List.of());
    when(tagAssignmentQueryRepository.findActiveTagUuidsByTaskId(taskId)).thenReturn(List.of());

    final TaskDetailModel detail = service.loadDetail(taskUuid, TENANT_ID, TENANT_UUID, USER_REF);

    assertThat(detail.source().module()).isEqualTo("Application");
    assertThat(detail.source().entityType()).isEqualTo("legacy_customer");
    assertThat(detail.source().entityRef()).isEqualTo(sourceRef);
    assertThat(detail.source().href()).isNull();
  }

  @Test
  @DisplayName("detail_liefert_assignees_und_tagIds_stabil_sortiert")
  void detail_liefert_assignees_und_tagIds_sortiert() {
    final long taskId = 1000L;
    final UUID taskUuid = UUID.randomUUID();
    when(taskRepository.findByUuid(taskUuid.toString()))
        .thenReturn(Optional.of(task(taskId, taskUuid)));

    // Zwei Assignees in unsortierter Reihenfolge
    final UUID assigneeHi = UUID.fromString("ffffffff-0000-0000-0000-000000000001");
    final UUID assigneeLo = UUID.fromString("00000000-0000-0000-0000-000000000002");
    when(participantQueryRepository.findActiveAssigneesByTaskId(taskId))
        .thenReturn(List.of(participant(assigneeHi), participant(assigneeLo)));

    // Zwei aktiv zugeordnete Tags (EXTERNALID-Strings, unsortiert) aus der JOIN-Projektion
    final UUID tagHi = UUID.fromString("ffffffff-0000-0000-0000-0000000000aa");
    final UUID tagLo = UUID.fromString("00000000-0000-0000-0000-0000000000bb");
    when(tagAssignmentQueryRepository.findActiveTagUuidsByTaskId(taskId))
        .thenReturn(List.of(tagHi.toString(), tagLo.toString()));

    final TaskDetailModel detail = service.loadDetail(taskUuid, TENANT_ID, TENANT_UUID, USER_REF);

    assertThat(detail.assignees()).containsExactly(assigneeLo, assigneeHi); // stabil sortiert
    assertThat(detail.tagIds()).containsExactly(tagLo, tagHi); // stabil sortiert
  }

  @Test
  @DisplayName(
      "detail_tags_mit_name_farbe_status_agnostisch_sortiert:"
          + " tags-Feld traegt je zugeordnetem Tag id/name/color (auch retire-ter DEACTIVE-Tag),"
          + " stabil nach id sortiert (Intake #138 Slice 138-1)")
  void detail_tags_mit_name_farbe_status_agnostisch_sortiert() {
    final long taskId = 1050L;
    final UUID taskUuid = UUID.randomUUID();
    when(taskRepository.findByUuid(taskUuid.toString()))
        .thenReturn(Optional.of(task(taskId, taskUuid)));
    when(participantQueryRepository.findActiveAssigneesByTaskId(taskId)).thenReturn(List.of());
    // tagIds-Projektion (faithful) liefert beide UUIDs ...
    final UUID tagHi = UUID.fromString("ffffffff-0000-0000-0000-0000000000aa");
    final UUID tagLo = UUID.fromString("00000000-0000-0000-0000-0000000000bb");
    when(tagAssignmentQueryRepository.findActiveTagUuidsByTaskId(taskId))
        .thenReturn(List.of(tagHi.toString(), tagLo.toString()));
    // ... und die neue tags-Anreicherung liefert je Zuordnung (uuid, name, color) - unsortiert, mit
    // einem retire-ten Tag ohne Farbe (color null) und einem aktiven Tag mit Farbe.
    when(tagAssignmentQueryRepository.findActiveTagRefsByTaskId(taskId))
        .thenReturn(
            List.of(
                new TaskTagRefRow(tagHi, "Retired-Tag", null, TENANT_ID),
                new TaskTagRefRow(tagLo, "Aktiv-Tag", "#F87171", null)));

    final TaskDetailModel detail = service.loadDetail(taskUuid, TENANT_ID, TENANT_UUID, USER_REF);

    // stabil nach id sortiert (lexikografisch), deckungsgleich mit tagIds; eigener Pfad: selbst
    // gesetzt und Altbestand (setzende Firma null) sind entfernbar
    assertThat(detail.tags()).extracting(TagRefModel::id).containsExactly(tagLo, tagHi);
    assertThat(detail.tags())
        .containsExactly(
            new TagRefModel(tagLo, "Aktiv-Tag", "#F87171", true),
            new TagRefModel(tagHi, "Retired-Tag", null, true));
  }

  @Test
  @DisplayName("Verbund-Tags: sichtbare und deaktivierte bleiben, unsichtbare ausgeblendet")
  void detail_blendet_unsichtbare_verbund_tags_aus() {
    final long taskId = 1001L;
    final long owner = 7L;
    final long otherFirm = 99L;
    final UUID taskUuid = UUID.randomUUID();
    when(taskRepository.findByUuid(taskUuid.toString()))
        .thenReturn(Optional.of(task(taskId, taskUuid)));
    when(participantQueryRepository.findActiveAssigneesByTaskId(taskId)).thenReturn(List.of());
    final UUID global = UUID.fromString("00000000-0000-0000-0000-000000000001");
    final UUID visibleGroup = UUID.fromString("00000000-0000-0000-0000-000000000002");
    final UUID deactivatedGroup = UUID.fromString("00000000-0000-0000-0000-000000000003");
    final UUID hiddenGroup = UUID.fromString("00000000-0000-0000-0000-000000000004");
    when(tagAssignmentQueryRepository.findActiveTagUuidsByTaskId(taskId))
        .thenReturn(
            List.of(
                global.toString(),
                visibleGroup.toString(),
                deactivatedGroup.toString(),
                hiddenGroup.toString()));
    when(tagAssignmentQueryRepository.findActiveTagRefsByTaskId(taskId))
        .thenReturn(
            List.of(
                new TaskTagRefRow(global, "Global", null, TENANT_ID),
                new TaskTagRefRow(visibleGroup, "Verbund", "#F87171", TENANT_ID),
                new TaskTagRefRow(deactivatedGroup, "Verbund-alt", null, TENANT_ID),
                new TaskTagRefRow(hiddenGroup, "Fremd", null, otherFirm)));
    // Der Status des Tags kommt in der Zeile nicht vor: deaktiviert zaehlt wie aktiv.
    when(tagAssignmentQueryRepository.findGroupTagRowsByTaskIds(List.of(taskId)))
        .thenReturn(
            List.of(
                new GroupTagAssignmentRow(taskId, 2L, visibleGroup, owner, TENANT_ID),
                new GroupTagAssignmentRow(taskId, 3L, deactivatedGroup, owner, TENANT_ID),
                new GroupTagAssignmentRow(taskId, 4L, hiddenGroup, owner, otherFirm)));
    when(tagVisibilityPolicy.isAssignmentVisible(owner, TENANT_ID, TENANT_ID, TENANT_ID))
        .thenReturn(true);
    when(tagVisibilityPolicy.isAssignmentVisible(owner, otherFirm, TENANT_ID, TENANT_ID))
        .thenReturn(false);

    final TaskDetailModel detail = service.loadDetail(taskUuid, TENANT_ID, TENANT_UUID, USER_REF);

    assertThat(detail.tagIds()).containsExactly(global, visibleGroup, deactivatedGroup);
    assertThat(detail.tags())
        .extracting(TagRefModel::id)
        .containsExactly(global, visibleGroup, deactivatedGroup);
  }

  @Test
  @DisplayName("detail_leere_sets")
  void detail_leere_sets() {
    final long taskId = 1001L;
    final UUID taskUuid = UUID.randomUUID();
    when(taskRepository.findByUuid(taskUuid.toString()))
        .thenReturn(Optional.of(task(taskId, taskUuid)));
    when(participantQueryRepository.findActiveAssigneesByTaskId(taskId)).thenReturn(List.of());
    when(tagAssignmentQueryRepository.findActiveTagUuidsByTaskId(taskId)).thenReturn(List.of());

    final TaskDetailModel detail = service.loadDetail(taskUuid, TENANT_ID, TENANT_UUID, USER_REF);

    assertThat(detail.assignees()).isEmpty();
    assertThat(detail.tagIds()).isEmpty();
    // EMPTY-Anreicherung (keine Participant-/UserState-Rows gestubbt)
    assertThat(detail.createdById()).isNull();
    assertThat(detail.participantIds()).isEmpty();
    assertThat(detail.isPinned()).isFalse();
    assertThat(detail.exit()).isNull();
  }

  // ---- BE-3: Actor-/Personen-Anreicherung ----------------------------------------------------

  @Test
  @DisplayName("detail_reichert_actor_felder_an: createdById/participantIds/Marker/exit (handover)")
  void detail_reichert_actor_felder_an() {
    final long taskId = 1002L;
    final UUID taskUuid = UUID.randomUUID();
    final UUID creator = UUID.fromString("00000000-0000-0000-0000-0000000000c0");
    final UUID participantP = UUID.fromString("00000000-0000-0000-0000-0000000000d0");
    when(taskRepository.findByUuid(taskUuid.toString()))
        .thenReturn(Optional.of(task(taskId, taskUuid)));
    when(participantQueryRepository.findActiveAssigneesByTaskId(taskId)).thenReturn(List.of());
    when(tagAssignmentQueryRepository.findActiveTagUuidsByTaskId(taskId)).thenReturn(List.of());
    when(participantQueryRepository.findActiveByTaskIds(List.of(taskId)))
        .thenReturn(
            List.of(
                participantRow(taskId, creator, true, false, false, null),
                participantRow(taskId, participantP, false, false, true, null),
                // Actor ist Teilnehmer, aber ausgetreten (HANDOVER) -> aus participantIds raus,
                // exit gesetzt
                participantRow(taskId, USER_REF, false, false, true, ExitKind.HANDOVER)));
    when(userStateQueryRepository.findByTaskIdsAndUserRef(List.of(taskId), USER_REF))
        .thenReturn(List.of(userState(taskId, USER_REF, true, false, true)));
    // BE-7: sichtbares Austritts-Handover-Ereignis mit zwei Zielen (LIVE, asOf=now).
    final UUID targetHi = UUID.fromString("ffffffff-0000-0000-0000-00000000aaaa");
    final UUID targetLo = UUID.fromString("00000000-0000-0000-0000-00000000bbbb");
    when(handoverQueryRepository.findVisibleHandoverTargets(
            org.mockito.ArgumentMatchers.eq(List.of(taskId)),
            org.mockito.ArgumentMatchers.eq(USER_REF),
            any()))
        .thenReturn(
            List.of(
                new HandoverTargetRow(taskId, targetHi), new HandoverTargetRow(taskId, targetLo)));

    final TaskDetailModel detail = service.loadDetail(taskUuid, TENANT_ID, TENANT_UUID, USER_REF);

    assertThat(detail.createdById()).isEqualTo(creator);
    assertThat(detail.participantIds()).containsExactly(participantP);
    assertThat(detail.isPinned()).isTrue();
    assertThat(detail.isFlagged()).isFalse();
    assertThat(detail.isMuted()).isTrue();
    assertThat(detail.exit()).isNotNull();
    assertThat(detail.exit().kind()).isEqualTo("handover");
    // BE-7: Ziele stabil sortiert (BY_STRING): Lo vor Hi.
    assertThat(detail.exit().handedOverToIds()).containsExactly(targetLo, targetHi);
  }

  @Test
  @DisplayName(
      "#150 detail_exit_exited_at_und_last_seen_at: exit.exitedAt aus EXIT_AT (UTC),"
          + " lastSeenAt aus SEEN_AT (UTC)")
  void detail_exit_exited_at_und_last_seen_at() {
    final long taskId = 1011L;
    final UUID taskUuid = UUID.randomUUID();
    when(taskRepository.findByUuid(taskUuid.toString()))
        .thenReturn(Optional.of(task(taskId, taskUuid)));
    when(participantQueryRepository.findActiveAssigneesByTaskId(taskId)).thenReturn(List.of());
    when(tagAssignmentQueryRepository.findActiveTagUuidsByTaskId(taskId)).thenReturn(List.of());
    final TaskParticipant exited =
        participantRow(taskId, USER_REF, false, false, true, ExitKind.UNSUBSCRIBED);
    // Berlin im Winter: UTC+1.
    exited.setExitAt(LocalDateTime.of(2026, 1, 10, 9, 30, 0));
    when(participantQueryRepository.findActiveByTaskIds(List.of(taskId)))
        .thenReturn(List.of(exited));
    final TaskUserState state = userState(taskId, USER_REF, false, false, false);
    state.setSeenAt(LocalDateTime.of(2026, 1, 11, 8, 0, 0));
    when(userStateQueryRepository.findByTaskIdsAndUserRef(List.of(taskId), USER_REF))
        .thenReturn(List.of(state));

    final TaskDetailModel detail = service.loadDetail(taskUuid, TENANT_ID, TENANT_UUID, USER_REF);

    assertThat(detail.exit()).isNotNull();
    assertThat(detail.exit().kind()).isEqualTo("unsubscribed");
    assertThat(detail.exit().exitedAt()).isEqualTo(java.time.Instant.parse("2026-01-10T08:30:00Z"));
    assertThat(detail.lastSeenAt()).isEqualTo(java.time.Instant.parse("2026-01-11T07:00:00Z"));
  }

  @Test
  @DisplayName(
      "#150 detail_ohne_marker_last_seen_at_null: State ohne SEEN_AT und ohne State -> null")
  void detail_ohne_marker_last_seen_at_null() {
    final long taskId = 1012L;
    final UUID taskUuid = UUID.randomUUID();
    when(taskRepository.findByUuid(taskUuid.toString()))
        .thenReturn(Optional.of(task(taskId, taskUuid)));
    when(participantQueryRepository.findActiveAssigneesByTaskId(taskId)).thenReturn(List.of());
    when(tagAssignmentQueryRepository.findActiveTagUuidsByTaskId(taskId)).thenReturn(List.of());
    when(userStateQueryRepository.findByTaskIdsAndUserRef(List.of(taskId), USER_REF))
        .thenReturn(List.of(userState(taskId, USER_REF, false, false, false)));

    assertThat(service.loadDetail(taskUuid, TENANT_ID, TENANT_UUID, USER_REF).lastSeenAt())
        .isNull();

    when(userStateQueryRepository.findByTaskIdsAndUserRef(List.of(taskId), USER_REF))
        .thenReturn(List.of());
    assertThat(service.loadDetail(taskUuid, TENANT_ID, TENANT_UUID, USER_REF).lastSeenAt())
        .isNull();
    // Der Detail-Read schreibt keinen State (SEEN_AT bleibt unberuehrt).
    org.mockito.Mockito.verify(userStateQueryRepository, org.mockito.Mockito.never()).save(any());
  }

  @Test
  @DisplayName("BE-7: detail handover ohne Ziele -> exit.handedOverToIds leer")
  void detail_handover_ohne_ziele_leere_targets() {
    final long taskId = 1004L;
    final UUID taskUuid = UUID.randomUUID();
    when(taskRepository.findByUuid(taskUuid.toString()))
        .thenReturn(Optional.of(task(taskId, taskUuid)));
    when(participantQueryRepository.findActiveAssigneesByTaskId(taskId)).thenReturn(List.of());
    when(tagAssignmentQueryRepository.findActiveTagUuidsByTaskId(taskId)).thenReturn(List.of());
    when(participantQueryRepository.findActiveByTaskIds(List.of(taskId)))
        .thenReturn(
            List.of(participantRow(taskId, USER_REF, false, false, true, ExitKind.HANDOVER)));
    when(userStateQueryRepository.findByTaskIdsAndUserRef(List.of(taskId), USER_REF))
        .thenReturn(List.of(userState(taskId, USER_REF, false, false, false)));
    // LEFT-JOIN-Zeile ohne Ziel (Selbst-Handover ohne Ziele): toRef=null.
    when(handoverQueryRepository.findVisibleHandoverTargets(
            org.mockito.ArgumentMatchers.eq(List.of(taskId)),
            org.mockito.ArgumentMatchers.eq(USER_REF),
            any()))
        .thenReturn(List.of(new HandoverTargetRow(taskId, null)));

    final TaskDetailModel detail = service.loadDetail(taskUuid, TENANT_ID, TENANT_UUID, USER_REF);

    assertThat(detail.exit()).isNotNull();
    assertThat(detail.exit().kind()).isEqualTo("handover");
    assertThat(detail.exit().handedOverToIds()).isNotNull().isEmpty();
  }

  @Test
  @DisplayName(
      "detail_nicht_teilnehmer_actor: createdById/participantIds gesetzt, Marker false, exit null")
  void detail_nicht_teilnehmer_actor() {
    final long taskId = 1003L;
    final UUID taskUuid = UUID.randomUUID();
    final UUID creator = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    final UUID participantP = UUID.fromString("00000000-0000-0000-0000-0000000000d1");
    when(taskRepository.findByUuid(taskUuid.toString()))
        .thenReturn(Optional.of(task(taskId, taskUuid)));
    when(participantQueryRepository.findActiveAssigneesByTaskId(taskId)).thenReturn(List.of());
    when(tagAssignmentQueryRepository.findActiveTagUuidsByTaskId(taskId)).thenReturn(List.of());
    when(participantQueryRepository.findActiveByTaskIds(List.of(taskId)))
        .thenReturn(
            List.of(
                participantRow(taskId, creator, true, false, false, null),
                participantRow(taskId, participantP, false, false, true, null)));
    // Actor hat KEINE UserState-Row (kein Teilnehmer)
    when(userStateQueryRepository.findByTaskIdsAndUserRef(List.of(taskId), USER_REF))
        .thenReturn(List.of());

    final TaskDetailModel detail = service.loadDetail(taskUuid, TENANT_ID, TENANT_UUID, USER_REF);

    assertThat(detail.createdById()).isEqualTo(creator);
    assertThat(detail.participantIds()).containsExactly(participantP);
    assertThat(detail.isPinned()).isFalse();
    assertThat(detail.isFlagged()).isFalse();
    assertThat(detail.isMuted()).isFalse();
    assertThat(detail.exit()).isNull();
  }

  // ---- 404-Maske (fehlend / fremder Mandant / DEACTIVE) --------------------------------------

  @Test
  @DisplayName(
      "loadDetail_404_je_getrennt: fehlende / fremde / DEACTIVE Aufgabe -> EntityNotFoundException")
  void loadDetail_404_je_getrennt() {
    final UUID missing = UUID.randomUUID();
    when(taskRepository.findByUuid(missing.toString())).thenReturn(Optional.empty());
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> service.loadDetail(missing, TENANT_ID, TENANT_UUID, USER_REF))
        .isInstanceOf(io.keel.framework.api.exception.EntityNotFoundException.class);

    final UUID foreign = UUID.randomUUID();
    final Task foreignTask = task(2000L, foreign);
    foreignTask.setTenantId(999L); // fremder Mandant
    when(taskRepository.findByUuid(foreign.toString())).thenReturn(Optional.of(foreignTask));
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> service.loadDetail(foreign, TENANT_ID, TENANT_UUID, USER_REF))
        .isInstanceOf(io.keel.framework.api.exception.EntityNotFoundException.class);

    final UUID deactive = UUID.randomUUID();
    final Task deactiveTask = task(2001L, deactive);
    deactiveTask.setEntityState(io.keel.framework.api.model.EntityState.DEACTIVE);
    when(taskRepository.findByUuid(deactive.toString())).thenReturn(Optional.of(deactiveTask));
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> service.loadDetail(deactive, TENANT_ID, TENANT_UUID, USER_REF))
        .isInstanceOf(io.keel.framework.api.exception.EntityNotFoundException.class);
  }

  // ---- Slice 2: READ-Member-Guard -------------------------------------------------------------

  @Test
  @DisplayName(
      "loadDetail_non_member_404: Guard wirft 404 fuer Non-Member VOR der Anreicherung"
          + " (kein History-/Assignee-Read)")
  void loadDetail_non_member_404() {
    final long taskId = 3000L;
    final UUID taskUuid = UUID.randomUUID();
    when(taskRepository.findByUuid(taskUuid.toString()))
        .thenReturn(Optional.of(task(taskId, taskUuid)));

    org.mockito.Mockito.doThrow(
            new io.keel.framework.api.exception.EntityNotFoundException("Aufgabe nicht gefunden."))
        .when(membershipGuard)
        .requireReadMember(taskId, USER_REF, TENANT_ID);

    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> service.loadDetail(taskUuid, TENANT_ID, TENANT_UUID, USER_REF))
        .isInstanceOf(io.keel.framework.api.exception.EntityNotFoundException.class)
        .hasMessage("Aufgabe nicht gefunden.");

    // Guard greift VOR der Anreicherung: kein History-Read.
    org.mockito.Mockito.verify(historyRepository, org.mockito.Mockito.never())
        .findByTaskIdOrderByCreatedAtDesc(anyLong());
  }

  @Test
  @DisplayName(
      "markReadForUser_non_member_kein_read_at: Guard wirft 404 (best-effort) -> userStateService"
          + " .markRead NICHT aufgerufen")
  void markReadForUser_non_member_kein_read_at() {
    final long taskId = 3001L;
    final UUID taskUuid = UUID.randomUUID();
    when(taskRepository.findByUuid(taskUuid.toString()))
        .thenReturn(Optional.of(task(taskId, taskUuid)));

    final de.brasi.nova.taskmanagement.participant.UserStateService userStateService =
        mock(de.brasi.nova.taskmanagement.participant.UserStateService.class);

    org.mockito.Mockito.doThrow(
            new io.keel.framework.api.exception.EntityNotFoundException("Aufgabe nicht gefunden."))
        .when(membershipGuard)
        .requireReadMember(taskId, USER_REF, TENANT_ID);

    // Best-effort: kein Fehler nach aussen, aber auch kein READ_AT-Write fuer Non-Member.
    service.markReadForUser(taskUuid, TENANT_ID, USER_REF, userStateService);

    org.mockito.Mockito.verify(userStateService, org.mockito.Mockito.never())
        .markRead(anyLong(), any());
  }

  @Test
  @DisplayName(
      "markReadForUser_member_setzt_read_at: Guard passt (READ-Member) -> userStateService.markRead"
          + " aufgerufen")
  void markReadForUser_member_setzt_read_at() {
    final long taskId = 3002L;
    final UUID taskUuid = UUID.randomUUID();
    when(taskRepository.findByUuid(taskUuid.toString()))
        .thenReturn(Optional.of(task(taskId, taskUuid)));

    final de.brasi.nova.taskmanagement.participant.UserStateService userStateService =
        mock(de.brasi.nova.taskmanagement.participant.UserStateService.class);
    // requireReadMember wirft nicht (Default-Mock) -> READ-Member.

    service.markReadForUser(taskUuid, TENANT_ID, USER_REF, userStateService);

    org.mockito.Mockito.verify(userStateService).markRead(taskId, USER_REF);
  }

  // ---- Hilfsmethoden ---------------------------------------------------------------------------

  private static TaskParticipant participantRow(
      final long taskId,
      final UUID ref,
      final boolean creator,
      final boolean assignee,
      final boolean participant,
      final ExitKind exitKind) {
    final TaskParticipant p = new TaskParticipant();
    p.setTaskId(taskId);
    p.setParticipantRef(ref);
    p.setParticipantKind(ParticipantKind.PERSON);
    p.setCreatorFlag(creator);
    p.setAssigneeFlag(assignee);
    p.setParticipantFlag(participant);
    p.setExitKind(exitKind);
    p.setCreatedAt(PAST);
    return p;
  }

  private static TaskUserState userState(
      final long taskId,
      final UUID userRef,
      final boolean pinned,
      final boolean flagged,
      final boolean muted) {
    final TaskUserState s = new TaskUserState();
    s.setTaskId(taskId);
    s.setUserRef(userRef);
    s.setPinned(pinned);
    s.setFlagged(flagged);
    s.setMuted(muted);
    s.setCreatedAt(PAST);
    return s;
  }

  private static Task task(final long id, final UUID uuid) {
    final Task t = new Task();
    t.setId(id);
    t.setUuid(uuid);
    t.setTenantId(TENANT_ID);
    t.setEntityState(io.keel.framework.api.model.EntityState.ACTIVE);
    t.setTitle("Detailtitel");
    t.setTaskStatusId(1L);
    t.setPriorityId(10L);
    t.setDirectionId(20L);
    t.setLastActivityAt(LocalDateTime.of(2026, 10, 18, 12, 0, 0));
    t.setCommentCount(0);
    return t;
  }

  private static TaskParticipant participant(final UUID ref) {
    final TaskParticipant p = new TaskParticipant();
    p.setParticipantRef(ref);
    return p;
  }

  // ---- Intake #153 Thema 5: fremde Teilnehmer ------------------------------------------------

  private static final long FOREIGN_TASK_TENANT_ID = 501L;
  private static final UUID FOREIGN_TASK_TENANT_UUID =
      UUID.fromString("00000000-0000-0000-0000-0000000001f5");

  @Test
  @DisplayName(
      "#153 fremd ACTIVE: Detail im Mandanten D, Tag von D sichtbar und nicht entfernbar, ohne"
          + " Quell-Verweis")
  void i153_foreign_active_detail_under_task_tenant_with_tags_and_without_source() {
    final long taskId = 1530L;
    final UUID taskUuid = UUID.randomUUID();
    final UUID tag = UUID.fromString("00000000-0000-0000-0000-0000000015a3");
    final Task task = foreignTask(taskId, taskUuid);
    task.setSourceModule("application");
    task.setSourceEntityType("customer");
    task.setSourceEntityRef(UUID.randomUUID());
    givenForeign(taskUuid, task, activeParticipation());
    final AtomicReference<Long> tenantInside = new AtomicReference<>();
    final AtomicReference<Boolean> scopeInside = new AtomicReference<>();
    when(tagAssignmentQueryRepository.findActiveTagUuidsByTaskId(taskId))
        .thenAnswer(
            inv -> {
              tenantInside.set(currentTenant());
              scopeInside.set(ForeignTaskAccess.foreignScopeActive());
              return List.of(tag.toString());
            });
    when(tagAssignmentQueryRepository.findActiveTagRefsByTaskId(taskId))
        .thenReturn(List.of(new TaskTagRefRow(tag, "D-Tag", "#F87171", FOREIGN_TASK_TENANT_ID)));

    TenantContextHolder.setTenant(new TenantInfo(TENANT_UUID, TENANT_ID));
    try {
      final TaskDetailModel detail = service.loadDetail(taskUuid, TENANT_ID, TENANT_UUID, USER_REF);

      assertThat(detail.tagIds()).containsExactly(tag);
      // Thema 6: X sieht den Tag von D, darf ihn aber nicht entfernen (setzende Firma D)
      assertThat(detail.tags()).containsExactly(new TagRefModel(tag, "D-Tag", "#F87171", false));
      assertThat(detail.source()).isNull();
      assertThat(detail.isPinned()).isFalse();
      assertThat(tenantInside.get()).isEqualTo(FOREIGN_TASK_TENANT_ID);
      assertThat(scopeInside.get()).isTrue();
      assertThat(currentTenant()).isEqualTo(TENANT_ID);
    } finally {
      TenantContextHolder.clear();
    }
    verify(sourceRegistry, never()).href(any(), any(), any(), any());
    verify(membershipGuard, never()).requireReadMember(any(), any(), anyLong());
    // Teil 2: die persoenliche Zeile wird genau einmal gelesen (in X, nicht zusaetzlich unter D).
    verify(userStateQueryRepository).findByTaskIdsAndUserRef(List.of(taskId), USER_REF);
  }

  @Test
  @DisplayName("#153 fremd ENDED: Detail bleibt lesbar")
  void i153_foreign_ended_detail_is_readable() {
    final long taskId = 1531L;
    final UUID taskUuid = UUID.randomUUID();
    givenForeign(taskUuid, foreignTask(taskId, taskUuid), endedParticipation());
    when(tagAssignmentQueryRepository.findActiveTagUuidsByTaskId(taskId)).thenReturn(List.of());

    TenantContextHolder.setTenant(new TenantInfo(TENANT_UUID, TENANT_ID));
    try {
      final TaskDetailModel detail = service.loadDetail(taskUuid, TENANT_ID, TENANT_UUID, USER_REF);

      assertThat(detail.id()).isEqualTo(taskUuid);
    } finally {
      TenantContextHolder.clear();
    }
  }

  @Test
  @DisplayName("#153 weder eigen noch fremd: neutrale 404, kein Lesen, kein READ_AT")
  void i153_no_foreign_access_is_404() {
    final UUID taskUuid = UUID.randomUUID();
    final de.brasi.nova.taskmanagement.participant.UserStateService userStateService =
        mock(de.brasi.nova.taskmanagement.participant.UserStateService.class);

    assertThatThrownBy(() -> service.loadDetail(taskUuid, TENANT_ID, TENANT_UUID, USER_REF))
        .isInstanceOf(EntityNotFoundException.class)
        .hasMessage("Aufgabe nicht gefunden.");
    service.markReadForUser(taskUuid, TENANT_ID, USER_REF, userStateService);

    // Teil 2: auch markReadForUser fragt den fremden Zugang (READ) ab -> je Aufruf einmal.
    verify(membershipGuard, org.mockito.Mockito.times(2))
        .resolveForeign(taskUuid, TENANT_ID, USER_REF, TaskMembershipGuard.Mode.READ);
    verify(historyRepository, never()).findByTaskIdOrderByCreatedAtDesc(anyLong());
    verify(userStateQueryRepository, never()).findByTaskIdsAndUserRef(any(), any());
    org.mockito.Mockito.verifyNoInteractions(userStateService);
  }

  // ---- Intake #153 Thema 5 Teil 2: persoenliche Daten des fremden Teilnehmers in X ----------
  // X = TENANT_ID (Kontext, Firma der Beteiligung), D = FOREIGN_TASK_TENANT_ID.

  @Test
  @DisplayName("#153 Teil 2 fremd ACTIVE: Marker und lastSeenAt aus der State-Zeile in X")
  void i153_foreign_active_detail_reads_markers_and_seen_in_person_tenant() {
    assertForeignDetailReadsPersonalStateInX(1534L, activeParticipation());
  }

  @Test
  @DisplayName("#153 Teil 2 fremd ENDED: Marker und lastSeenAt aus X (Lesen erlaubt), kein exit")
  void i153_foreign_ended_detail_reads_markers_and_seen_in_person_tenant() {
    assertForeignDetailReadsPersonalStateInX(1535L, endedParticipation());
  }

  @Test
  @DisplayName("#153 Teil 2 markReadForUser fremd ACTIVE: READ_AT in X")
  void i153_mark_read_foreign_active_writes_in_person_tenant() {
    assertForeignMarkReadWritesInX(1536L, activeParticipation());
  }

  @Test
  @DisplayName("#153 Teil 2 markReadForUser fremd ENDED: READ_AT in X (Lesen erlaubt)")
  void i153_mark_read_foreign_ended_writes_in_person_tenant() {
    assertForeignMarkReadWritesInX(1537L, endedParticipation());
  }

  @Test
  @DisplayName("#153 Teil 2 markReadForUser ohne eigenen und fremden Zugang: kein READ_AT")
  void i153_mark_read_without_foreign_access_writes_nothing() {
    final UUID taskUuid = UUID.randomUUID();
    final de.brasi.nova.taskmanagement.participant.UserStateService userStateService =
        mock(de.brasi.nova.taskmanagement.participant.UserStateService.class);

    service.markReadForUser(taskUuid, TENANT_ID, USER_REF, userStateService);

    verify(membershipGuard)
        .resolveForeign(taskUuid, TENANT_ID, USER_REF, TaskMembershipGuard.Mode.READ);
    org.mockito.Mockito.verifyNoInteractions(userStateService);
  }

  private void assertForeignDetailReadsPersonalStateInX(
      final long taskId, final ForeignParticipation participation) {
    final UUID taskUuid = UUID.randomUUID();
    givenForeign(taskUuid, foreignTask(taskId, taskUuid), participation);
    when(tagAssignmentQueryRepository.findActiveTagUuidsByTaskId(taskId)).thenReturn(List.of());
    final TaskUserState state = userState(taskId, USER_REF, true, true, true);
    // Berlin im Winter: UTC+1.
    state.setSeenAt(LocalDateTime.of(2026, 1, 11, 8, 0, 0));
    final AtomicReference<Long> tenantDuringRead = new AtomicReference<>();
    final AtomicReference<Boolean> scopeDuringRead = new AtomicReference<>();
    when(userStateQueryRepository.findByTaskIdsAndUserRef(List.of(taskId), USER_REF))
        .thenAnswer(
            inv -> {
              tenantDuringRead.set(currentTenant());
              scopeDuringRead.set(ForeignTaskAccess.foreignScopeActive());
              return List.of(state);
            });

    final TaskDetailModel detail = loadForeignDetail(taskUuid);

    assertThat(detail.isPinned()).isTrue();
    assertThat(detail.isFlagged()).isTrue();
    assertThat(detail.isMuted()).isTrue();
    assertThat(detail.lastSeenAt()).isEqualTo(java.time.Instant.parse("2026-01-11T07:00:00Z"));
    assertThat(detail.exit()).isNull();
    // Gelesen im Mandanten der Person (X), nicht im Rumpf unter D.
    assertThat(tenantDuringRead.get()).isEqualTo(TENANT_ID);
    assertThat(scopeDuringRead.get()).isFalse();
    verify(userStateQueryRepository).findByTaskIdsAndUserRef(List.of(taskId), USER_REF);
    verify(userStateQueryRepository, never()).save(any());
  }

  private void assertForeignMarkReadWritesInX(
      final long taskId, final ForeignParticipation participation) {
    final UUID taskUuid = UUID.randomUUID();
    givenForeign(taskUuid, foreignTask(taskId, taskUuid), participation);
    final de.brasi.nova.taskmanagement.participant.UserStateService userStateService =
        mock(de.brasi.nova.taskmanagement.participant.UserStateService.class);
    final AtomicReference<Long> tenantDuringWrite = new AtomicReference<>();
    org.mockito.Mockito.doAnswer(
            inv -> {
              tenantDuringWrite.set(currentTenant());
              return null;
            })
        .when(userStateService)
        .markRead(taskId, USER_REF);

    TenantContextHolder.setTenant(new TenantInfo(TENANT_UUID, TENANT_ID));
    try {
      service.markReadForUser(taskUuid, TENANT_ID, USER_REF, userStateService);
    } finally {
      TenantContextHolder.clear();
    }

    verify(userStateService).markRead(taskId, USER_REF);
    assertThat(tenantDuringWrite.get()).isEqualTo(TENANT_ID);
    verify(membershipGuard, never()).requireReadMember(any(), any(), anyLong());
  }

  @Test
  @DisplayName(
      "#153 Eigentuemer-Detail enthaelt fremde Assignees und Beteiligte (je UUID einmal), nicht"
          + " ausgetretene; fremde Zeile des Anfragers setzt kein exit")
  void i153_owner_detail_contains_foreign_assignees_and_participants() {
    final long taskId = 1532L;
    final UUID taskUuid = UUID.randomUUID();
    final UUID ownAssignee = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    final UUID ownParticipant = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    final UUID foreignAssignee = UUID.fromString("00000000-0000-0000-0000-0000000000f1");
    final UUID foreignParticipant = UUID.fromString("00000000-0000-0000-0000-0000000000f2");
    final UUID foreignExited = UUID.fromString("00000000-0000-0000-0000-0000000000f3");
    when(taskRepository.findByUuid(taskUuid.toString()))
        .thenReturn(Optional.of(task(taskId, taskUuid)));
    when(tagAssignmentQueryRepository.findActiveTagUuidsByTaskId(taskId)).thenReturn(List.of());
    when(participantQueryRepository.findActiveAssigneesByTaskId(taskId))
        .thenReturn(List.of(participant(ownAssignee)));
    when(participantQueryRepository.findActiveByTaskIds(List.of(taskId)))
        .thenReturn(
            List.of(
                participantRow(taskId, ownAssignee, false, true, false, null),
                participantRow(taskId, ownParticipant, false, false, true, null)));
    when(participantQueryRepository.findActiveForeignByTaskId(taskId))
        .thenReturn(
            List.of(
                // dieselbe UUID in zwei Firmen: im Detail nur einmal
                foreignRow(taskId, foreignAssignee, 700L, true, false, null),
                foreignRow(taskId, foreignAssignee, 701L, true, false, null),
                foreignRow(taskId, foreignParticipant, 700L, false, true, null),
                // ausgetreten: weder Assignee noch Beteiligter
                foreignRow(taskId, foreignExited, 700L, true, true, ExitKind.UNSUBSCRIBED),
                // fremde Zeile des Anfragers in einer anderen Firma: kein Austritt im eigenen Pfad
                foreignRow(taskId, USER_REF, 701L, false, true, ExitKind.UNSUBSCRIBED)));

    final TaskDetailModel detail = service.loadDetail(taskUuid, TENANT_ID, TENANT_UUID, USER_REF);

    assertThat(detail.assignees()).containsExactly(ownAssignee, foreignAssignee);
    assertThat(detail.participantIds()).containsExactly(ownParticipant, foreignParticipant);
    assertThat(detail.exit()).isNull();
  }

  @Test
  @DisplayName(
      "#153 Fremd-Detail nach Austritt: exit aus der fremden Zeile der eigenen Firma, Zeile in"
          + " anderer Firma zaehlt nicht; fremde Assignees sichtbar")
  void i153_foreign_detail_after_exit_shows_exit_of_own_foreign_row() {
    final long taskId = 1533L;
    final UUID taskUuid = UUID.randomUUID();
    final UUID otherForeignAssignee = UUID.fromString("00000000-0000-0000-0000-0000000000f4");
    givenForeign(
        taskUuid,
        foreignTask(taskId, taskUuid),
        new ForeignParticipation(
            ForeignParticipationStatus.ACTIVE, TENANT_ID, AdmissionReason.PROVIDER, true));
    when(tagAssignmentQueryRepository.findActiveTagUuidsByTaskId(taskId)).thenReturn(List.of());
    final TaskParticipant exited =
        foreignRow(taskId, USER_REF, TENANT_ID, false, true, ExitKind.UNSUBSCRIBED);
    // Berlin im Winter: UTC+1.
    exited.setExitAt(LocalDateTime.of(2026, 1, 10, 9, 30, 0));
    when(participantQueryRepository.findActiveForeignByTaskId(taskId))
        .thenReturn(
            List.of(
                exited,
                // gleiche UUID in anderer Firma, anderer Austritt (HANDOVER ginge vor): ignoriert
                foreignRow(taskId, USER_REF, 701L, false, true, ExitKind.HANDOVER),
                foreignRow(taskId, otherForeignAssignee, TENANT_ID, true, false, null)));

    TenantContextHolder.setTenant(new TenantInfo(TENANT_UUID, TENANT_ID));
    try {
      final TaskDetailModel detail = service.loadDetail(taskUuid, TENANT_ID, TENANT_UUID, USER_REF);

      assertThat(detail.exit()).isNotNull();
      assertThat(detail.exit().kind()).isEqualTo("unsubscribed");
      assertThat(detail.exit().exitedAt())
          .isEqualTo(java.time.Instant.parse("2026-01-10T08:30:00Z"));
      assertThat(detail.assignees()).containsExactly(otherForeignAssignee);
      assertThat(detail.participantIds()).isEmpty();
    } finally {
      TenantContextHolder.clear();
    }
  }

  // ---- Intake #153 Thema 6: Tags auf Dienstleister-Aufgaben ---------------------------------
  // X = TENANT_ID (Firma der Beteiligung, Kontext), D = FOREIGN_TASK_TENANT_ID (Mandant der
  // Aufgabe). Im Fremdpfad ist X der Betrachter, D der Mandant der Aufgabe.

  private static final long GROUP_OWNER = 7L;
  private static final long THIRD_FIRM = 99L;

  @Test
  @DisplayName(
      "#153 Thema 6: Fremd-Detail zeigt den Verbund-Tag des Dienstleisters, nicht entfernbar;"
          + " Altbestand ohne setzende Firma zaehlt als von D gesetzt")
  void i153_foreign_detail_shows_provider_group_tag() {
    final long taskId = 1540L;
    final UUID taskUuid = UUID.randomUUID();
    final UUID providerGroup = UUID.fromString("00000000-0000-0000-0000-000000001541");
    final UUID legacyGlobal = UUID.fromString("00000000-0000-0000-0000-000000001542");
    givenForeign(taskUuid, foreignTask(taskId, taskUuid), activeParticipation());
    givenTags(
        taskId,
        new TaskTagRefRow(providerGroup, "D-Verbund", "#F87171", FOREIGN_TASK_TENANT_ID),
        new TaskTagRefRow(legacyGlobal, "Alt-Global", null, null));
    when(tagAssignmentQueryRepository.findGroupTagRowsByTaskIds(List.of(taskId)))
        .thenReturn(
            List.of(
                new GroupTagAssignmentRow(
                    taskId, 1L, providerGroup, GROUP_OWNER, FOREIGN_TASK_TENANT_ID)));
    when(tagVisibilityPolicy.isAssignmentVisible(
            GROUP_OWNER, FOREIGN_TASK_TENANT_ID, TENANT_ID, FOREIGN_TASK_TENANT_ID))
        .thenReturn(true);

    final TaskDetailModel detail = loadForeignDetail(taskUuid);

    assertThat(detail.tagIds()).containsExactly(providerGroup, legacyGlobal);
    assertThat(detail.tags())
        .containsExactly(
            new TagRefModel(providerGroup, "D-Verbund", "#F87171", false),
            new TagRefModel(legacyGlobal, "Alt-Global", null, false));
  }

  @Test
  @DisplayName(
      "#153 Thema 6: Fremd-Detail blendet den Verbund-Tag einer dritten Firma aus (Betrachter ist"
          + " die Firma der Beteiligung)")
  void i153_foreign_detail_hides_other_firm_group_tag() {
    final long taskId = 1543L;
    final UUID taskUuid = UUID.randomUUID();
    final UUID thirdGroup = UUID.fromString("00000000-0000-0000-0000-000000001544");
    givenForeign(taskUuid, foreignTask(taskId, taskUuid), activeParticipation());
    givenTags(taskId, new TaskTagRefRow(thirdGroup, "Dritt-Verbund", null, FOREIGN_TASK_TENANT_ID));
    when(tagAssignmentQueryRepository.findGroupTagRowsByTaskIds(List.of(taskId)))
        .thenReturn(
            List.of(
                new GroupTagAssignmentRow(
                    taskId, 2L, thirdGroup, THIRD_FIRM, FOREIGN_TASK_TENANT_ID)));
    when(tagVisibilityPolicy.isAssignmentVisible(
            THIRD_FIRM, FOREIGN_TASK_TENANT_ID, TENANT_ID, FOREIGN_TASK_TENANT_ID))
        .thenReturn(false);

    final TaskDetailModel detail = loadForeignDetail(taskUuid);

    assertThat(detail.tagIds()).isEmpty();
    assertThat(detail.tags()).isEmpty();
    verify(tagVisibilityPolicy)
        .isAssignmentVisible(THIRD_FIRM, FOREIGN_TASK_TENANT_ID, TENANT_ID, FOREIGN_TASK_TENANT_ID);
  }

  @Test
  @DisplayName(
      "#153 Thema 6: Fremd-Detail zeigt den von der Firma der Beteiligung gesetzten Verbund-Tag,"
          + " entfernbar")
  void i153_foreign_detail_shows_own_group_tag_removable() {
    final long taskId = 1545L;
    final UUID taskUuid = UUID.randomUUID();
    final UUID ownGroup = UUID.fromString("00000000-0000-0000-0000-000000001546");
    givenForeign(taskUuid, foreignTask(taskId, taskUuid), activeParticipation());
    givenTags(taskId, new TaskTagRefRow(ownGroup, "X-Verbund", "#22C55E", TENANT_ID));
    when(tagAssignmentQueryRepository.findGroupTagRowsByTaskIds(List.of(taskId)))
        .thenReturn(
            List.of(new GroupTagAssignmentRow(taskId, 3L, ownGroup, GROUP_OWNER, TENANT_ID)));
    when(tagVisibilityPolicy.isAssignmentVisible(
            GROUP_OWNER, TENANT_ID, TENANT_ID, FOREIGN_TASK_TENANT_ID))
        .thenReturn(true);

    final TaskDetailModel detail = loadForeignDetail(taskUuid);

    assertThat(detail.tagIds()).containsExactly(ownGroup);
    assertThat(detail.tags())
        .containsExactly(new TagRefModel(ownGroup, "X-Verbund", "#22C55E", true));
  }

  @Test
  @DisplayName(
      "#153 Thema 6: eigenes Detail zeigt den globalen Tag der Dienstleisterfirma, nicht"
          + " entfernbar; eigener und Altbestand entfernbar")
  void i153_own_detail_foreign_global_tag_not_removable() {
    final long taskId = 1547L;
    final long providerFirm = 700L;
    final UUID taskUuid = UUID.randomUUID();
    final UUID providerGlobal = UUID.fromString("00000000-0000-0000-0000-000000001548");
    final UUID ownGlobal = UUID.fromString("00000000-0000-0000-0000-000000001549");
    final UUID legacyGlobal = UUID.fromString("00000000-0000-0000-0000-00000000154a");
    when(taskRepository.findByUuid(taskUuid.toString()))
        .thenReturn(Optional.of(task(taskId, taskUuid)));
    when(participantQueryRepository.findActiveAssigneesByTaskId(taskId)).thenReturn(List.of());
    givenTags(
        taskId,
        new TaskTagRefRow(providerGlobal, "X-Global", null, providerFirm),
        new TaskTagRefRow(ownGlobal, "D-Global", null, TENANT_ID),
        new TaskTagRefRow(legacyGlobal, "Alt-Global", null, null));

    final TaskDetailModel detail = service.loadDetail(taskUuid, TENANT_ID, TENANT_UUID, USER_REF);

    assertThat(detail.tags())
        .containsExactly(
            new TagRefModel(providerGlobal, "X-Global", null, false),
            new TagRefModel(ownGlobal, "D-Global", null, true),
            new TagRefModel(legacyGlobal, "Alt-Global", null, true));
  }

  private void givenTags(final long taskId, final TaskTagRefRow... rows) {
    when(tagAssignmentQueryRepository.findActiveTagUuidsByTaskId(taskId))
        .thenReturn(java.util.Arrays.stream(rows).map(row -> row.uuid().toString()).toList());
    when(tagAssignmentQueryRepository.findActiveTagRefsByTaskId(taskId)).thenReturn(List.of(rows));
  }

  private TaskDetailModel loadForeignDetail(final UUID taskUuid) {
    TenantContextHolder.setTenant(new TenantInfo(TENANT_UUID, TENANT_ID));
    try {
      return service.loadDetail(taskUuid, TENANT_ID, TENANT_UUID, USER_REF);
    } finally {
      TenantContextHolder.clear();
    }
  }

  private static TaskParticipant foreignRow(
      final long taskId,
      final UUID ref,
      final long firmTenantId,
      final boolean assignee,
      final boolean participant,
      final ExitKind exitKind) {
    final TaskParticipant p = participantRow(taskId, ref, false, assignee, participant, exitKind);
    p.setParticipantTenantId(firmTenantId);
    return p;
  }

  private void givenForeign(
      final UUID taskUuid, final Task task, final ForeignParticipation participation) {
    when(membershipGuard.resolveForeign(
            taskUuid, TENANT_ID, USER_REF, TaskMembershipGuard.Mode.READ))
        .thenReturn(
            Optional.of(
                new ForeignTaskAccess(
                    task,
                    new TenantInfo(FOREIGN_TASK_TENANT_UUID, FOREIGN_TASK_TENANT_ID),
                    participation)));
  }

  private static Task foreignTask(final long id, final UUID uuid) {
    final Task t = task(id, uuid);
    t.setTenantId(FOREIGN_TASK_TENANT_ID);
    return t;
  }

  private static ForeignParticipation activeParticipation() {
    return new ForeignParticipation(
        ForeignParticipationStatus.ACTIVE, TENANT_ID, AdmissionReason.PROVIDER, false);
  }

  private static ForeignParticipation endedParticipation() {
    return new ForeignParticipation(ForeignParticipationStatus.ENDED, TENANT_ID, null, false);
  }

  private static Long currentTenant() {
    return TenantContextHolder.getTenant().map(TenantInfo::id).orElse(null);
  }
}
