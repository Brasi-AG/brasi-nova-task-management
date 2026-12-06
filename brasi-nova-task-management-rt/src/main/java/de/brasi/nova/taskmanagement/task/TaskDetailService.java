package de.brasi.nova.taskmanagement.task;

import de.brasi.nova.taskmanagement.attachment.AttachmentQueryService;
import de.brasi.nova.taskmanagement.entity.Task;
import de.brasi.nova.taskmanagement.entity.TaskHistoryEntry;
import de.brasi.nova.taskmanagement.entity.TaskParticipant;
import de.brasi.nova.taskmanagement.entity.TaskUserState;
import de.brasi.nova.taskmanagement.inbox.InboxEnrichmentAssembler;
import de.brasi.nova.taskmanagement.inbox.TaskEnrichment;
import de.brasi.nova.taskmanagement.inbox.model.ExitModel;
import de.brasi.nova.taskmanagement.participant.UserStateService;
import de.brasi.nova.taskmanagement.repository.BaseTaskRepository;
import de.brasi.nova.taskmanagement.repository.HandoverTargetRow;
import de.brasi.nova.taskmanagement.repository.TaskHandoverQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskHistoryEntryQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskParticipantQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskTagAssignmentQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskUserStateQueryRepository;
import de.brasi.nova.taskmanagement.resolver.DictionaryCodeResolver;
import de.brasi.nova.taskmanagement.security.ForeignTaskAccess;
import de.brasi.nova.taskmanagement.security.TaskMembershipGuard;
import de.brasi.nova.taskmanagement.tag.GroupTagAssignmentVisibility;
import de.brasi.nova.taskmanagement.tag.TagVisibilityPolicy;
import de.brasi.nova.taskmanagement.task.model.HistoryModel;
import de.brasi.nova.taskmanagement.task.model.TagRefModel;
import de.brasi.nova.taskmanagement.task.model.TaskDetailModel;
import de.brasi.nova.taskmanagement.task.model.TaskSourceModel;
import de.brasi.nova.taskmanagement.time.AuditTimeConverter;
import io.keel.framework.api.exception.EntityNotFoundException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;

/**
 * Laedt und montiert das {@link TaskDetailModel} fuer den GET-Endpunkt.
 *
 * <p>Alle Reads laufen ohne eigene Transaktion (KSF-Default: REQUIRED) in der des Aufrufers. Der
 * Aufrufer (Controller) traegt die Verantwortung fuer den Mandanten-Kontext.
 */
@Service
public class TaskDetailService {

  private final BaseTaskRepository taskRepository;
  private final TaskHistoryEntryQueryRepository historyRepository;
  private final TaskParticipantQueryRepository participantQueryRepository;
  private final TaskTagAssignmentQueryRepository tagAssignmentQueryRepository;
  private final TaskUserStateQueryRepository userStateQueryRepository;
  private final TaskHandoverQueryRepository handoverQueryRepository;
  private final InboxEnrichmentAssembler enrichmentAssembler;
  private final DictionaryCodeResolver resolver;
  private final AuditTimeConverter auditTimeConverter;
  private final TaskMembershipGuard membershipGuard;
  private final TaskSourceRegistry sourceRegistry;
  private final AttachmentQueryService attachmentQueryService;
  private final TagVisibilityPolicy tagVisibilityPolicy;
  private final TaskMembershipAssembler membershipAssembler;

  /** Konstruktor-Injektion. */
  public TaskDetailService(
      final BaseTaskRepository taskRepository,
      final TaskHistoryEntryQueryRepository historyRepository,
      final TaskParticipantQueryRepository participantQueryRepository,
      final TaskTagAssignmentQueryRepository tagAssignmentQueryRepository,
      final TaskUserStateQueryRepository userStateQueryRepository,
      final TaskHandoverQueryRepository handoverQueryRepository,
      final InboxEnrichmentAssembler enrichmentAssembler,
      final DictionaryCodeResolver resolver,
      final AuditTimeConverter auditTimeConverter,
      final TaskMembershipGuard membershipGuard,
      final TaskSourceRegistry sourceRegistry,
      final AttachmentQueryService attachmentQueryService,
      final TagVisibilityPolicy tagVisibilityPolicy,
      final TaskMembershipAssembler membershipAssembler) {
    this.taskRepository = taskRepository;
    this.historyRepository = historyRepository;
    this.participantQueryRepository = participantQueryRepository;
    this.tagAssignmentQueryRepository = tagAssignmentQueryRepository;
    this.userStateQueryRepository = userStateQueryRepository;
    this.handoverQueryRepository = handoverQueryRepository;
    this.enrichmentAssembler = enrichmentAssembler;
    this.resolver = resolver;
    this.auditTimeConverter = auditTimeConverter;
    this.membershipGuard = membershipGuard;
    this.sourceRegistry = sourceRegistry;
    this.attachmentQueryService = attachmentQueryService;
    this.tagVisibilityPolicy = tagVisibilityPolicy;
    this.membershipAssembler = membershipAssembler;
  }

  /**
   * Laedt das Detail einer Aufgabe anhand ihrer externen UUID.
   *
   * <p>Nicht gefunden UND fremder Mandant werden mit identischer, neutraler {@link
   * EntityNotFoundException} (HTTP 404) beantwortet, um keine Existenz-Information preiszugeben
   * (arch-v2 §8; konsistent zu {@code TaskCommandService.requireTask}). Die Meldung enthaelt
   * bewusst KEINE UUID und unterscheidet die beiden Faelle NICHT.
   *
   * <p>Fremder Teilnehmer (Intake #153, Thema 5): fehlt die Aufgabe im Kontext-Mandanten, loest
   * {@link TaskMembershipGuard#resolveForeign} (Lesen: laufende oder beendete Beziehung) den Zugang
   * auf; das Detail wird dann im Mandanten der Aufgabe gebaut ({@link ForeignTaskAccess#call}).
   * Ohne passende fremde Beteiligung bleibt es bei derselben neutralen 404.
   *
   * @param taskExternalId externe UUID der Aufgabe
   * @param tenantId aktueller Mandanten-Schluessel (Plausibilitaetspruefung)
   * @param userRef UUID des Anfragers (Actor) fuer persoenliche Marker + Austritt
   * @return aufgebautes {@link TaskDetailModel}
   * @throws EntityNotFoundException wenn nicht gefunden oder fremdem Mandanten zugehoerig (HTTP
   *     404)
   */
  public TaskDetailModel loadDetail(
      final UUID taskExternalId, final long tenantId, final UUID tenantUuid, final UUID userRef) {
    final Optional<Task> opt = taskRepository.findByUuid(taskExternalId.toString());
    if (opt.isEmpty()) {
      // Fremder Teilnehmer: eigene Lesung leer -> Fremdpfad; Akteurdaten kommen als Parameter aus
      // dem Kontext X, der Rumpf laeuft im Mandanten der Aufgabe (D).
      final ForeignTaskAccess foreign =
          membershipGuard
              .resolveForeign(taskExternalId, tenantId, userRef, TaskMembershipGuard.Mode.READ)
              .orElseThrow(() -> new EntityNotFoundException("Aufgabe nicht gefunden."));
      // Persoenliche Zeile des Anfragers (Marker, Gesehen) liegt in X (Intake #153, Thema 5
      // Teil 2): VOR dem Wechsel nach D im Kontext X lesen, laufend wie beendet (Lesen erlaubt).
      final long foreignTaskId = foreign.task().getId();
      final List<TaskUserState> personalStateRows =
          userStateQueryRepository.findByTaskIdsAndUserRef(List.of(foreignTaskId), userRef);
      return foreign.call(
          () ->
              buildDetail(
                  foreign.task(),
                  foreign.taskTenantId(),
                  foreign.taskTenant().uuid(),
                  userRef,
                  foreign,
                  personalStateRows));
    }
    final Task task = opt.get();
    if (!Objects.equals(tenantId, task.getTenantId())) {
      throw new EntityNotFoundException("Aufgabe nicht gefunden.");
    }
    // Final-Review P1-1: logisch deaktivierte Aufgaben neutral wie fremder Tenant maskieren (404).
    if (task.getEntityState() != io.keel.framework.api.model.EntityState.ACTIVE) {
      throw new EntityNotFoundException("Aufgabe nicht gefunden.");
    }

    // Standard-Selfservice (Slice 2): objekt-level Membership-Guard VOR jeder Anreicherung. READ-
    // Member (aktive PERSON-Zeile im Task-Mandanten; ausgetretene eingeschlossen) darf das Detail
    // (inkl. Archiv) lesen; Non-Member -> neutrale 404 (identisch zu fremd/nicht-gefunden). Der
    // Guard laeuft NACH Tenant-/ACTIVE-Check und VOR dem History-/Anreicherungs-Read.
    membershipGuard.requireReadMember(task.getId(), userRef, tenantId);

    return buildDetail(task, tenantId, tenantUuid, userRef, null, null);
  }

  /**
   * Baut das Detail einer bereits geprueften Aufgabe im aktuellen Kontext-Mandanten.
   *
   * <p>Fremder Teilnehmer ({@code foreign != null}, Rumpf von {@link ForeignTaskAccess#call}):
   * {@code tenantId}/{@code tenantUuid} sind der Mandant der Aufgabe (D). Betrachter der Tags ist
   * die Firma seiner Beteiligung (X, {@code foreign.participation().firmTenantId()}, ein Wert des
   * Zugangs, nicht aus dem Kontext gelesen, der im Rumpf D ist): eine Verbund-Zuordnung ist
   * sichtbar, wenn X den Tag waehlen darf oder D ihn gesetzt hat und selbst sieht (Intake #153,
   * Thema 6; X sieht genau, was D sieht, plus eigene Zuordnungen); globale Tags sind immer
   * sichtbar. Der Quell-Verweis entfaellt ({@code source = null}, Entscheid 8c); im Rumpf (unter D)
   * wird keine persoenliche Zeile gelesen: Marker und Gesehen-Zeitpunkt kommen aus {@code
   * personalStateRows}, die {@link #loadDetail} vorher im Kontext X gelesen hat (Thema 5 Teil 2,
   * laufende wie beendete Beziehung); {@code removable} der Anhaenge kommt aus seiner fremden
   * Teilnehmerzeile.
   *
   * <p>{@code removable} je Tag ist in beiden Pfaden wahr genau dann, wenn der Betrachter (eigener
   * Pfad: Mandant der Aufgabe, Fremdpfad: X) die setzende Firma der Zuordnung ist; Altbestand ohne
   * setzende Firma zaehlt als vom Mandanten der Aufgabe gesetzt.
   *
   * <p>In beiden Pfaden enthalten {@code assignees} und {@code participantIds} auch aktive fremde
   * Teilnehmer der Aufgabe (je UUID einmal). {@code exit} kommt im eigenen Pfad aus der
   * mandantengleichen, im Fremdpfad aus der fremden Zeile des Anfragers (Firma seiner Beteiligung).
   * {@code memberships} nennt jede aktive PERSON-Zeile je Person und Firma, mit Zustaendigen und
   * Ersteller und ohne die Sonderregel fuer fremde Zeilen des Anfragers; die Liste ist fuer alle
   * Betrachter gleich ({@link TaskMembershipAssembler}).
   *
   * @param task gepruefte Aufgabe
   * @param tenantId Mandant, in dem gelesen wird (eigener Pfad: Kontext; fremd: Mandant der
   *     Aufgabe)
   * @param tenantUuid UUID dieses Mandanten (Quell-Verweis)
   * @param userRef UUID des Anfragers
   * @param foreign fremder Zugang oder {@code null} im eigenen Pfad
   * @param personalStateRows State-Zeilen des Anfragers aus X im Fremdpfad; {@code null} im eigenen
   *     Pfad (dort liest der Rumpf sie im Mandanten der Aufgabe)
   * @return aufgebautes {@link TaskDetailModel}
   */
  private TaskDetailModel buildDetail(
      final Task task,
      final long tenantId,
      final UUID tenantUuid,
      final UUID userRef,
      final ForeignTaskAccess foreign,
      final List<TaskUserState> personalStateRows) {
    final boolean foreignActor = foreign != null;

    // Dictionary-IDs auf CODEs aufloesen
    final String statusCode = resolver.resolveTaskStatusCode(task.getTaskStatusId());
    final String priorityCode = resolver.resolveTaskPriorityCode(task.getPriorityId());
    final String directionCode = resolver.resolveTaskDirectionCode(task.getDirectionId());

    // Historieneintraege laden
    final List<TaskHistoryEntry> entries =
        historyRepository.findByTaskIdOrderByCreatedAtDesc(task.getId());
    final List<HistoryModel> history =
        entries.stream()
            .map(
                e ->
                    new HistoryModel(
                        e.getUuid(),
                        e.getActorRef(),
                        e.getText(),
                        e.getChangeDetail(),
                        auditTimeConverter.toInstant(e.getCreatedAt())))
            .toList();

    // Aktuelle Assignee-GUIDs (faithful: alle aktiven Assignee-Assignments, stabil sortiert) -
    // Read-before-edit fuer PUT /assignees. Resubmit bestehender Assignees ist clean (PUT validiert
    // nur toAdd), daher kein User-ACTIVE-Filter noetig.
    // Fremde Teilnehmer (Intake #153, Thema 5): auch aktive fremde Assignees (andere
    // PARTICIPANT_TENANT_ID im Mandanten der Aufgabe) gehoeren dazu, je UUID einmal - sonst
    // wuerde ein PUT auf Basis dieses Details sie nicht kennen. Eine Abfrage liefert alle fremden
    // Zeilen; Assignees, Beteiligte und der Austritt eines fremden Anfragers werden daraus
    // abgeleitet.
    final List<TaskParticipant> foreignRows =
        participantQueryRepository.findActiveForeignByTaskId(task.getId());
    final List<UUID> assignees =
        Stream.concat(
                participantQueryRepository.findActiveAssigneesByTaskId(task.getId()).stream(),
                foreignRows.stream().filter(p -> p.isAssigneeFlag() && p.getExitKind() == null))
            .map(TaskParticipant::getParticipantRef)
            .distinct()
            .sorted(Comparator.comparing(UUID::toString))
            .toList();

    // Aktuelle Tag-GUIDs (faithful): EINE JOIN-Projektion liefert die EXTERNALIDs ALLER aktiven
    // Tag-Zuordnungen - unabhaengig von Katalog-Status/Visibility des Tags -, damit kein
    // zugeordneter
    // Tag im Detail verloren geht (kein stiller Verlust beim Read-modify-write). Die
    // Konfliktpruefung
    // (inaktiv/abgelaufen) bleibt beim PATCH (findActiveByUuid -> 400). Nur EIN gebundener :taskId-
    // Parameter (plus auto-:tenantId) -> kein SQL-Parameterlimit-Risiko bei vielen Zuordnungen.
    // Verbund-Tags (Intake #153, Thema 4): Zuordnungen, die fuer den aktiven Mandanten unsichtbar
    // sind, werden ausgeblendet; globale und deaktivierte Tags bleiben wie bisher sichtbar.
    // Thema 6: Betrachter ist im eigenen Pfad der Mandant der Aufgabe, im Fremdpfad die Firma der
    // Beteiligung (aus dem Zugang, nicht aus dem Kontext, der im Rumpf D ist). Mandant der Aufgabe
    // ist in beiden Pfaden tenantId.
    final Long tagViewerFirmId =
        foreignActor ? foreign.participation().firmTenantId() : Long.valueOf(tenantId);
    final Set<UUID> hiddenTagUuids =
        GroupTagAssignmentVisibility.hiddenTagUuidsByTask(
                tagAssignmentQueryRepository.findGroupTagRowsByTaskIds(List.of(task.getId())),
                tagVisibilityPolicy,
                tagViewerFirmId,
                tenantId)
            .getOrDefault(task.getId(), Set.of());
    final List<UUID> tagIds =
        tagAssignmentQueryRepository.findActiveTagUuidsByTaskId(task.getId()).stream()
            .map(UUID::fromString)
            .filter(uuid -> !hiddenTagUuids.contains(uuid))
            .sorted(Comparator.comparing(UUID::toString))
            .toList();

    // Detail-Anreicherung (Intake #138, Slice 138-1): zu jeder aktiven Zuordnung Name + Farbe des
    // Katalog-Tags (status-agnostisch, auch retire-te DEACTIVE-Tags). EINE JOIN-Projektion
    // (kein N+1); die Assignment-Seite bleibt tenant-scoped (Request-Mandant, bindet :tenantId),
    // unsichtbare Verbund-Zuordnungen sind oben ausgeblendet -> kein runWithTenant noetig (analog
    // zu
    // findActiveTagUuidsByTaskId). Stabil nach id sortiert (deckungsgleich mit tagIds).
    // removable (Thema 6): wahr, wenn der Betrachter die Zuordnung gesetzt hat.
    final List<TagRefModel> tags =
        tagAssignmentQueryRepository.findActiveTagRefsByTaskId(task.getId()).stream()
            .filter(row -> !hiddenTagUuids.contains(row.uuid()))
            .map(
                row ->
                    new TagRefModel(
                        row.uuid(),
                        row.name(),
                        row.color(),
                        isTagRemovable(row.settingFirmId(), tenantId, tagViewerFirmId)))
            .sorted(Comparator.comparing(ref -> ref.id().toString()))
            .toList();

    // Actor-/Personen-Anreicherung (BE-3): der BE-1-Assembler wird fuer DIESE eine Aufgabe
    // wiederverwendet. Der Detail-Read ist LIVE (kein asOf-Wasserzeichen): asOf=now() liefert den
    // AKTUELLEN Actor-Austritt. Tags sind bereits oben (faithful) geladen -> leere Tag-Rows an den
    // Assembler. Nicht-Teilnehmer-Actor -> EMPTY-Anreicherung (Marker false, exit null), waehrend
    // createdById/participantIds den Ersteller/Teilnehmer der Aufgabe spiegeln.
    final List<Long> taskIds = List.of(task.getId());
    // Fremde Zeilen kommen zur Anzeige (Beteiligte) hinzu. Der Austritt gehoert dem Anfrager nur
    // aus seiner Zeile im Kontext: im eigenen Pfad die mandantengleiche, im Fremdpfad die fremde
    // Zeile der Firma seiner Beteiligung (Kontext-Mandant); fremde Zeilen desselben Nutzers in
    // anderen Firmen bleiben aussen vor.
    final Long actorFirmTenantId = foreignActor ? foreign.participation().firmTenantId() : null;
    final List<TaskParticipant> taskTenantRows =
        participantQueryRepository.findActiveByTaskIds(taskIds);
    final List<TaskParticipant> participantRows = new ArrayList<>(taskTenantRows);
    foreignRows.stream()
        .filter(
            p ->
                !userRef.equals(p.getParticipantRef())
                    || (actorFirmTenantId != null
                        && actorFirmTenantId.equals(p.getParticipantTenantId())))
        .forEach(participantRows::add);
    // Fremder Teilnehmer: keine persoenliche Zeile im Mandanten der Aufgabe; seine Zeile liegt in
    // X und wurde vor dem Wechsel nach D gelesen (Thema 5 Teil 2). Sie liefert Marker,
    // Gesehen-Zeitpunkt und den Rueckgriff des Austrittszeitpunkts wie im eigenen Pfad.
    final List<TaskUserState> actorStateRows =
        foreignActor
            ? Objects.requireNonNullElse(personalStateRows, List.of())
            : userStateQueryRepository.findByTaskIdsAndUserRef(taskIds, userRef);
    final LocalDateTime asOf = LocalDateTime.now(auditTimeConverter.zone());
    // BE-7: Uebergabeziele des sichtbaren Austritts-Handover-Ereignisses des Anfragers. LIVE-Read
    // (asOf=now, KEIN Generation-Bracket - PA7): das juengste SHOULD_STAY=false-Ereignis <=now.
    final List<HandoverTargetRow> handoverRows =
        handoverQueryRepository.findVisibleHandoverTargets(taskIds, userRef, asOf);
    final TaskEnrichment enrichment =
        enrichmentAssembler
            .assemble(
                taskIds, participantRows, List.of(), actorStateRows, handoverRows, userRef, asOf)
            .getOrDefault(task.getId(), TaskEnrichment.EMPTY);
    final ExitModel exit =
        enrichment.exitKind() == null
            ? null
            : new ExitModel(
                enrichment.exitKind(),
                enrichment.handedOverToIds(),
                auditTimeConverter.toInstant(enrichment.exitedAt()));

    // Entscheid 8c: fremder Teilnehmer sieht keinen Quell-Verweis (Ziel liegt im Mandanten D).
    final TaskSourceModel source;
    if (!foreignActor
        && task.getSourceModule() != null
        && task.getSourceEntityType() != null
        && task.getSourceEntityRef() != null) {
      source =
          new TaskSourceModel(
              task.getSourceModule(),
              task.getSourceEntityType(),
              task.getSourceEntityRef(),
              sourceRegistry.href(
                  task.getSourceModule(),
                  task.getSourceEntityType(),
                  task.getSourceEntityRef(),
                  tenantUuid));
    } else {
      source = null;
    }

    final TaskDetailModel model =
        new TaskDetailModel(
            task.getUuid(),
            task.getTitle(),
            task.getDescription(),
            statusCode,
            priorityCode,
            directionCode,
            task.getStartDate(),
            task.getDueDate(),
            auditTimeConverter.toInstant(task.getLastActivityAt()),
            task.getCommentCount(),
            history,
            assignees,
            tagIds,
            tags,
            enrichment.createdById(),
            enrichment.participantIds(),
            enrichment.isPinned(),
            enrichment.isFlagged(),
            enrichment.isMuted(),
            exit,
            source);

    // PLAN #141 Slice 1: die KSF-Enrichment-Pipeline braucht die geladene Entity am Model
    // (entityClass + refId werden daraus gesetzt) sowie einen expliziten modelState. Die daraus
    // erzeugten _links (self) sind rein additiv und veraendern den fachlichen Wire NICHT; die
    // objekt-level Enforcement (requireReadMember oben) bleibt die alleinige Autorisierung.
    // Intake #150: Gesehen-Zeitpunkt des Anfragers aus der bereits geladenen State-Zeile (kein
    // weiterer Read). Nur lesen: dieser Pfad setzt SEEN_AT nie (anders als READ_AT im Controller).
    model.lastSeenAt(
        actorStateRows.stream()
            .filter(s -> task.getId().equals(s.getTaskId()))
            .map(TaskUserState::getSeenAt)
            .filter(Objects::nonNull)
            .findFirst()
            .map(auditTimeConverter::toInstant)
            .orElse(null));

    // Intake #152: Aufgaben-Anhaenge (ohne Kommentar-Anhaenge), erst nach dem READ-Guard oben.
    // Ohne eigenen Guard und ohne isWriteMember: removable kommt aus der Teilnehmerzeile des
    // Anfragers, damit das Detail die Schreib-Mitgliedschaft nur einmal (Link-Bedingung) prueft.
    model.attachments(
        foreignActor
            ? attachmentQueryService.foreignTaskAttachmentsForDetail(foreign, userRef)
            : attachmentQueryService.taskAttachmentsForDetail(task, userRef, task.getTenantId()));

    // Thema tm-foreign-participant-picker, Teil B: Beteiligungen je Person und Firma aus denselben
    // Abfragen wie assignees/participantIds (keine weitere Teilnehmerabfrage), aber ohne die
    // Sonderregel fuer den Anfrager: jede aktive PERSON-Zeile, fuer alle Betrachter gleich. Die
    // Firmen liest der Assembler gesammelt unter runAsSystem.
    model.memberships(
        membershipAssembler.assemble(taskTenantRows, foreignRows, tenantId, tenantUuid));

    model.setEntity(task);
    model.setModelState(
        task.getEntityState() != null
            ? io.keel.framework.api.service.model.ModelState.fromString(
                task.getEntityState().name())
            : null);

    return model;
  }

  /**
   * Setzt READ_AT fuer den angegebenen Benutzer fuer die Aufgabe mit der externen UUID.
   *
   * <p>Wenn die Aufgabe nicht gefunden wird, wird der Aufruf ignoriert.
   *
   * <p>Standard-Selfservice (Slice 2): READ_AT wird nur fuer READ-Member gesetzt. Fuer einen
   * Non-Member wird KEIN READ_AT geschrieben (best-effort, kein Fehler): der Guard ist reiner
   * EXISTS-Read; schlaegt er fehl, wird der Aufruf still ignoriert (konsistent zum Not-Found-/
   * Fremd-Tenant-Pfad). Im reaelen Request-Fluss hat {@code loadDetail} fuer einen Non-Member
   * bereits 404 geworfen, sodass diese Methode dann gar nicht mehr erreicht wird
   * (Defense-in-Depth).
   *
   * <p>Fremder Teilnehmer (Intake #153, Thema 5 Teil 2): die Aufgabe liegt nicht im
   * Kontext-Mandanten und wird hier nicht gefunden. Loest {@link
   * TaskMembershipGuard#resolveForeign} (Lesen: laufende oder beendete Beziehung) den Zugang auf,
   * wird READ_AT in seiner persoenlichen Zeile in X gesetzt; der Aufruf laeuft dafuer bewusst im
   * Kontext-Mandanten (X), nicht in {@link ForeignTaskAccess#call}. In D entsteht keine
   * persoenliche Zeile. Ohne Zugang: nichts.
   *
   * @param taskExternalId externe UUID der Aufgabe
   * @param tenantId aktueller Mandant
   * @param userRef UUID des Benutzers
   * @param userStateService der {@link UserStateService}
   */
  public void markReadForUser(
      final UUID taskExternalId,
      final long tenantId,
      final UUID userRef,
      final UserStateService userStateService) {
    final Optional<Task> opt = taskRepository.findByUuid(taskExternalId.toString());
    if (opt.isEmpty()) {
      // Fremder Teilnehmer: Zugang (laufend oder beendet) -> READ_AT in X; Kontext ist hier X.
      membershipGuard
          .resolveForeign(taskExternalId, tenantId, userRef, TaskMembershipGuard.Mode.READ)
          .ifPresent(foreign -> userStateService.markRead(foreign.task().getId(), userRef));
      return;
    }
    final Task task = opt.get();
    if (!Objects.equals(tenantId, task.getTenantId())) {
      return;
    }
    // Kein READ_AT fuer Non-Member (best-effort): nur READ-Member erhalten einen READ_AT-Write. Der
    // Guard wirft bei Nicht-Member EntityNotFoundException (404); hier wird der Aufruf still
    // ignoriert (wie der Not-Found-/Fremd-Tenant-Pfad oben), nicht als Fehler propagiert.
    try {
      membershipGuard.requireReadMember(task.getId(), userRef, tenantId);
    } catch (final EntityNotFoundException ignored) {
      return;
    }
    userStateService.markRead(task.getId(), userRef);
  }

  /**
   * Ob der Betrachter eine Tag-Zuordnung entfernen darf (Intake #153, Thema 6): genau dann, wenn er
   * die setzende Firma ist. Altbestand ohne setzende Firma zaehlt als vom Mandanten der Aufgabe
   * gesetzt; fehlt der Betrachter, ist nichts entfernbar (fail-closed).
   *
   * @param settingFirmId setzende Firma der Zuordnung oder {@code null} (Altbestand)
   * @param taskTenantId Mandant der Aufgabe
   * @param viewerFirmId betrachtende Firma oder {@code null}, wenn unbekannt
   * @return {@code true}, wenn der Betrachter die Zuordnung gesetzt hat
   */
  private static boolean isTagRemovable(
      final Long settingFirmId, final long taskTenantId, final Long viewerFirmId) {
    if (viewerFirmId == null) {
      return false;
    }
    final long settingFirm = settingFirmId != null ? settingFirmId : taskTenantId;
    return settingFirm == viewerFirmId;
  }
}
