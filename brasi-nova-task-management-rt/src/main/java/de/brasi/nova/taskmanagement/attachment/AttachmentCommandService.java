package de.brasi.nova.taskmanagement.attachment;

import de.brasi.nova.taskmanagement.attachment.model.AttachmentModel;
import de.brasi.nova.taskmanagement.entity.Task;
import de.brasi.nova.taskmanagement.entity.TaskAttachment;
import de.brasi.nova.taskmanagement.entity.TaskParticipant;
import de.brasi.nova.taskmanagement.entity.TaskUserState;
import de.brasi.nova.taskmanagement.inbox.InboxSignalService;
import de.brasi.nova.taskmanagement.notification.ForeignRecipientReader;
import de.brasi.nova.taskmanagement.participant.InboxGenerationService;
import de.brasi.nova.taskmanagement.participant.PersonalScope;
import de.brasi.nova.taskmanagement.repository.BaseTaskRepository;
import de.brasi.nova.taskmanagement.repository.TaskAttachmentQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskParticipantQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskUserStateQueryRepository;
import de.brasi.nova.taskmanagement.security.CurrentActor;
import de.brasi.nova.taskmanagement.task.TaskHistoryService;
import io.keel.framework.api.exception.EntityNotFoundException;
import io.keel.framework.api.model.EntityState;
import io.keel.framework.api.security.permission.PermissionDeniedException;
import io.keel.framework.api.security.user.UserAccessor;
import io.keel.framework.api.validation.EntityValidationException;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transaktionale Kommando-Operationen der Anhaenge an einer Aufgabe (Intake #152).
 *
 * <p>Jede Mutation laeuft in einer eigenen Transaktion und folgt der Sperrfolge der Karte {@code
 * participants-actions}: alle Reads (Aufgabe, Mitgliedschaft per {@code requireWriteMember}, Zahl
 * der Anhaenge, Leser) vor der ersten Schreibung. Danach schreibt die Mutation die Aufgabe fort
 * ({@code LAST_ACTIVITY_AT}, {@code VERSION} per TASK-save; ein Versionskonflikt ergibt 409 und
 * rollt alles zurueck), schreibt die Historie und bumpt die Inbox-Generation aller Leser und des
 * Akteurs (Karte {@code inbox-snapshot}); das Signal folgt nach dem Commit. Eine eigene
 * Benachrichtigung gibt es nicht.
 *
 * <p>Akteur und Mandant kommen ausschliesslich aus dem Security-Context ({@link UserAccessor}), nie
 * aus Client-Eingaben.
 */
@Service
public class AttachmentCommandService {

  private static final Logger log = LoggerFactory.getLogger(AttachmentCommandService.class);

  /** Historientext je hochgeladener Datei (Detail = Dateiname). */
  static final String HISTORY_ATTACHED = "Datei angehaengt";

  /** Historientext je entferntem Anhang (Detail = Dateiname). */
  static final String HISTORY_REMOVED = "Datei entfernt";

  /** Meldung der 404, wenn der Anhang nicht (mehr) an der Aufgabe haengt. */
  private static final String ATTACHMENT_NOT_FOUND = "Anhang nicht gefunden.";

  /**
   * Meldung der 403, wenn der Akteur den Anhang weder hochgeladen hat noch Ersteller der Aufgabe
   * ist (auch OpenAPI-Beispiel).
   */
  static final String REMOVE_ROLE_MESSAGE =
      "Entfernen dürfen nur die Person, die die Datei hochgeladen hat, und die Person, die die"
          + " Aufgabe erstellt hat.";

  /** Benennung der verlangten Rolle in der {@link PermissionDeniedException} beim Entfernen. */
  private static final String REMOVE_REQUIRED_ROLE =
      "Hochladende Person des Anhangs oder Ersteller der Aufgabe";

  private final UserAccessor userAccessor;
  private final AttachmentTaskAccess taskAccess;
  private final TaskAttachmentQueryRepository attachmentRepository;
  private final TaskUserStateQueryRepository userStateQueryRepository;
  private final TaskParticipantQueryRepository participantQueryRepository;
  private final AttachmentWriter writer;
  private final BaseTaskRepository taskRepository;
  private final TaskHistoryService historyService;
  private final InboxGenerationService inboxGenerationService;
  private final InboxSignalService inboxSignalService;
  private final AttachmentModelMapper modelMapper;
  private final AttachmentProperties properties;
  private final PersonalScope personalScope;
  private final ForeignRecipientReader foreignRecipientReader;

  /**
   * Konstruktor-Injektion aller Abhaengigkeiten. Oeffentlich, weil Test-Unterklassen den Seam
   * {@link #onAfterAttachmentsStoredForTest(Long)} ueberschreiben.
   *
   * @param userAccessor liefert den angemeldeten Benutzer
   * @param taskAccess laedt die Aufgabe und prueft die Mitgliedschaft
   * @param attachmentRepository Lese-Abfragen der Anhaenge
   * @param userStateQueryRepository aktive persoenliche Zustaende (Leser)
   * @param participantQueryRepository Archiv-Leser (ausgetretene Mitglieder)
   * @param writer legt Zeilen an und schreibt Dateien
   * @param taskRepository Repository der Aufgaben (versionierter save)
   * @param historyService Historie der Aufgabe
   * @param inboxGenerationService Inbox-Generation der Leser
   * @param inboxSignalService Signal {@code snapshot-invalidated} nach dem Commit
   * @param modelMapper Abbildung auf das API-Modell
   * @param properties Anhang-Konfiguration (hoechste Zahl aktiver Anhaenge)
   */
  public AttachmentCommandService(
      final UserAccessor userAccessor,
      final AttachmentTaskAccess taskAccess,
      final TaskAttachmentQueryRepository attachmentRepository,
      final TaskUserStateQueryRepository userStateQueryRepository,
      final TaskParticipantQueryRepository participantQueryRepository,
      final AttachmentWriter writer,
      final BaseTaskRepository taskRepository,
      final TaskHistoryService historyService,
      final InboxGenerationService inboxGenerationService,
      final InboxSignalService inboxSignalService,
      final AttachmentModelMapper modelMapper,
      final AttachmentProperties properties,
      final PersonalScope personalScope,
      final ForeignRecipientReader foreignRecipientReader) {
    this.userAccessor = userAccessor;
    this.taskAccess = taskAccess;
    this.attachmentRepository = attachmentRepository;
    this.userStateQueryRepository = userStateQueryRepository;
    this.participantQueryRepository = participantQueryRepository;
    this.writer = writer;
    this.taskRepository = taskRepository;
    this.historyService = historyService;
    this.inboxGenerationService = inboxGenerationService;
    this.inboxSignalService = inboxSignalService;
    this.modelMapper = modelMapper;
    this.properties = properties;
    this.personalScope = personalScope;
    this.foreignRecipientReader = foreignRecipientReader;
  }

  /**
   * Speichert vorbereitete Dateien als Anhaenge direkt an der Aufgabe (alles oder nichts).
   *
   * <p>Ablauf:
   *
   * <ol>
   *   <li>Akteur aus dem Security-Context.
   *   <li>Aufgabe laden und WRITE-Mitgliedschaft pruefen ({@link
   *       AttachmentTaskAccess#requireWriteMember}; sonst neutrale 404).
   *   <li>Zahl der aktiven Aufgaben-Anhaenge erneut in der Transaktion pruefen (die Pruefung vor
   *       der Transaktion kann ein paralleler Upload ueberholt haben); mehr als die Hoechstzahl:
   *       400.
   *   <li>Leser lesen (aktive Zustaende und Archiv-Leser) – der letzte Read vor der ersten
   *       Schreibung.
   *   <li>Erste Schreibung: Zeilen und Dateien ({@link AttachmentWriter#store}); bei Rollback
   *       raeumt der Writer die geschriebenen Dateien weg.
   *   <li>Aufgabe fortschreiben ({@code ANHANG_ANZAHL} um die Zahl der Dateien, {@code
   *       LAST_ACTIVITY_AT}, versionierter TASK-save; Konflikt: 409).
   *   <li>Historie je Datei, dann genau ein sortierter Bump und ein Signal fuer Leser und Akteur.
   * </ol>
   *
   * @param taskExternalId externe UUID der Aufgabe
   * @param prepared gepruefte Dateien (nur innerhalb des Requests lesbar)
   * @return die neuen Anhaenge in Upload-Reihenfolge; die hochladende Person darf sie entfernen
   * @throws io.keel.framework.api.exception.EntityNotFoundException wenn die Aufgabe nicht sichtbar
   *     oder der Akteur kein aktives Mitglied ist (HTTP 404)
   * @throws EntityValidationException wenn die Aufgabe danach mehr aktive Anhaenge als erlaubt
   *     haette (HTTP 400)
   * @throws io.keel.framework.api.exception.BusinessRuleException bei einem Versionskonflikt der
   *     Aufgabe (HTTP 409)
   */
  @Transactional
  public List<AttachmentModel> storeTaskAttachments(
      final UUID taskExternalId, final List<PreparedAttachment> prepared) {
    // Akteurdaten VOR einem moeglichen Kontextwechsel lesen (Fremdpfad, Intake #153 Thema 5).
    final CurrentActor actor = CurrentActor.require(userAccessor);
    final long contextTenantId = actor.tenant().id();
    final UUID actorRef = actor.user().id();
    return taskAccess.withWriteMember(
        taskExternalId,
        actor,
        (task, foreign) ->
            doStoreTaskAttachments(
                taskExternalId, task, actorRef, prepared, foreign ? contextTenantId : null));
  }

  /**
   * Rumpf von {@link #storeTaskAttachments} nach Laden und Mitgliedschaftspruefung; laeuft beim
   * fremden Teilnehmer unter dem Mandanten der Aufgabe (D); sein Bump und Signal laufen in seiner
   * Firma X (Intake #153, Thema 5 Teil 2).
   */
  private List<AttachmentModel> doStoreTaskAttachments(
      final UUID taskExternalId,
      final Task task,
      final UUID actorRef,
      final List<PreparedAttachment> prepared,
      final Long foreignActorFirm) {
    final long tenantId = task.getTenantId();
    final Long taskId = task.getId();

    final long activeCount = attachmentRepository.countActiveTaskAttachments(taskId);
    requireRoomFor(activeCount, prepared.size());

    // Leser VOR der ersten Schreibung materialisieren (Sperrfolge, Karte participants-actions).
    final Map<Long, Set<UUID>> readerRefs = readerRefs(taskId, tenantId);

    final List<TaskAttachment> stored = writer.store(task, null, actorRef, prepared);

    onAfterAttachmentsStoredForTest(taskId);

    // Versionierter TASK-save: ein paralleler VERSION-Bump laesst diesen Upload mit 409 scheitern;
    // die ganze Transaktion rollt zurueck, der Writer entfernt die geschriebenen Dateien.
    // Intake #194: der Anhang-Zaehler waechst am selben save um die Zahl der neuen Dateien.
    task.setAttachmentCount(task.getAttachmentCount() + stored.size());
    task.setLastActivityAt(LocalDateTime.now());
    taskRepository.save(task);

    for (final TaskAttachment attachment : stored) {
      historyService.record(taskId, tenantId, actorRef, HISTORY_ATTACHED, attachment.getFileName());
    }

    bumpReadersAndActor(tenantId, readerRefs, actorRef, foreignActorFirm);

    log.info(
        "AttachmentCommandService.storeTaskAttachments: {} Anhang/Anhaenge an Aufgabe {} (id={})"
            + " von Akteur {} in Mandant {} gespeichert.",
        stored.size(),
        taskExternalId,
        taskId,
        actorRef,
        tenantId);

    return stored.stream()
        .map(attachment -> modelMapper.toModel(attachment, taskExternalId, true))
        .toList();
  }

  /**
   * Entfernt einen Anhang, der direkt an der Aufgabe haengt: der Anhang wird deaktiviert, die Datei
   * bleibt im Speicher erhalten. Entfernen ist Aktivitaet an der Aufgabe.
   *
   * <p>Ablauf (Vertrag der Karte {@code participants-actions}: Guard 404, Rolle 403, Zustand; alle
   * Reads vor der ersten Schreibung):
   *
   * <ol>
   *   <li>Akteur aus dem Security-Context.
   *   <li>Aufgabe laden und WRITE-Mitgliedschaft pruefen ({@link
   *       AttachmentTaskAccess#requireWriteMember}; Nicht-Mitglieder und Ausgetretene erhalten die
   *       neutrale 404, bevor irgendein Anhang gelesen wird).
   *   <li>Aktiven Anhang der Aufgabe suchen; unbekannt, schon entfernt oder an einem Kommentar
   *       (unveraenderlich, {@code commentId} gesetzt): 404 {@code Anhang nicht gefunden.}
   *   <li>Rolle: die hochladende Person oder der Ersteller der Aufgabe (eigene Teilnehmerzeile mit
   *       {@code creatorFlag}); jedes andere aktive Mitglied erhaelt 403, nichts wird geaendert.
   *   <li>Leser lesen (aktive Zustaende und Archiv-Leser) - der letzte Read vor der ersten
   *       Schreibung.
   *   <li>Erste Schreibung: {@code ENTITY_STATUS} des Anhangs auf {@code DEACTIVE}; die Datei und
   *       ihr Vorschaubild bleiben auf der Platte.
   *   <li>Aufgabe fortschreiben ({@code ANHANG_ANZAHL} minus 1, nie unter 0, sonst WARN; {@code
   *       LAST_ACTIVITY_AT}, versionierter TASK-save; Konflikt: 409 mit vollem Rollback).
   *   <li>Historie {@code Datei entfernt} mit dem Dateinamen, dann genau ein sortierter Bump und
   *       ein Signal fuer Leser und Akteur.
   * </ol>
   *
   * @param taskExternalId externe UUID der Aufgabe
   * @param attachmentId externe UUID des Anhangs
   * @throws EntityNotFoundException wenn die Aufgabe nicht sichtbar oder der Akteur kein aktives
   *     Mitglied ist, oder wenn der Anhang nicht aktiv direkt an der Aufgabe haengt (HTTP 404)
   * @throws PermissionDeniedException wenn der Akteur weder die Datei hochgeladen hat noch
   *     Ersteller der Aufgabe ist (HTTP 403)
   * @throws io.keel.framework.api.exception.BusinessRuleException bei einem Versionskonflikt der
   *     Aufgabe (HTTP 409)
   */
  @Transactional
  public void remove(final UUID taskExternalId, final UUID attachmentId) {
    // Akteurdaten VOR einem moeglichen Kontextwechsel lesen (Fremdpfad, Intake #153 Thema 5).
    final CurrentActor actor = CurrentActor.require(userAccessor);
    final long contextTenantId = actor.tenant().id();
    final UUID actorRef = actor.user().id();
    taskAccess.withWriteMember(
        taskExternalId,
        actor,
        (task, foreign) -> {
          doRemove(taskExternalId, attachmentId, task, actorRef, contextTenantId, foreign);
          return null;
        });
  }

  /**
   * Rumpf von {@link #remove} nach Laden und Mitgliedschaftspruefung; laeuft beim fremden
   * Teilnehmer unter dem Mandanten der Aufgabe (D); Bump und Signal des fremden Akteurs laufen in
   * seiner Firma X, nie in D (Teil 2). Die Ersteller-Rolle prueft der Fremdpfad an der fremden
   * Teilnehmerzeile der Firma des Akteurs.
   */
  private void doRemove(
      final UUID taskExternalId,
      final UUID attachmentId,
      final Task task,
      final UUID actorRef,
      final long contextTenantId,
      final boolean foreign) {
    final long tenantId = task.getTenantId();
    final Long taskId = task.getId();

    // Kommentar-Anhaenge sind unveraenderlich und ueber die Aufgabe nicht entfernbar.
    final TaskAttachment attachment =
        attachmentRepository.findActiveByTaskIdAndUuid(taskId, attachmentId).stream()
            .filter(found -> found.getCommentId() == null)
            .findFirst()
            .orElseThrow(() -> new EntityNotFoundException(ATTACHMENT_NOT_FOUND));

    requireMayRemove(taskId, actorRef, attachment, foreign ? contextTenantId : null);

    // Leser VOR der ersten Schreibung materialisieren (Sperrfolge, Karte participants-actions).
    final Map<Long, Set<UUID>> readerRefs = readerRefs(taskId, tenantId);

    // Erste Schreibung: nur die Zeile wird deaktiviert, die Datei bleibt im Speicher.
    attachment.setEntityState(EntityState.DEACTIVE);
    attachmentRepository.save(attachment);

    // Versionierter TASK-save: ein paralleler VERSION-Bump laesst das Entfernen mit 409 scheitern.
    // Intake #194: der Anhang-Zaehler sinkt am selben save um 1, nie unter 0.
    decrementAttachmentCount(task, taskExternalId);
    task.setLastActivityAt(LocalDateTime.now());
    taskRepository.save(task);

    historyService.record(taskId, tenantId, actorRef, HISTORY_REMOVED, attachment.getFileName());

    bumpReadersAndActor(tenantId, readerRefs, actorRef, foreign ? contextTenantId : null);

    log.info(
        "AttachmentCommandService.remove: Anhang {} der Aufgabe {} (id={}) von Akteur {} in Mandant"
            + " {} entfernt.",
        attachmentId,
        taskExternalId,
        taskId,
        actorRef,
        tenantId);
  }

  /**
   * Test-Seam (Default No-Op): Haken GENAU NACH dem Speichern der Zeilen und Dateien und VOR dem
   * versionierten TASK-save in {@link #storeTaskAttachments}. Erlaubt Integrationstests, die
   * Transaktion an dieser Stelle abzubrechen und das Aufraeumen der Dateien nach dem Rollback zu
   * beweisen. Im Produktivbetrieb ein No-Op; nur Test-Unterklassen ueberschreiben ihn.
   *
   * @param taskId interne Aufgaben-ID
   */
  protected void onAfterAttachmentsStoredForTest(final Long taskId) {
    // No-Op im Produktivbetrieb.
  }

  /**
   * Rollenpruefung des Entfernens: die hochladende Person oder der Ersteller der Aufgabe. Der
   * Ersteller ist die eigene, nicht ausgetretene Teilnehmerzeile mit {@code creatorFlag}; den
   * Zugriff als aktives Mitglied hat der Guard schon bestaetigt. Hat der Akteur die Datei selbst
   * hochgeladen, ist keine Lesung der Teilnehmerzeile noetig.
   */
  private void requireMayRemove(
      final Long taskId,
      final UUID actorRef,
      final TaskAttachment attachment,
      final Long foreignFirmTenantId) {
    if (actorRef.equals(attachment.getUploadedByRef())) {
      return;
    }
    // Fremder Teilnehmer (Intake #153, Thema 5): die eigene Zeile ist die fremde Teilnehmerzeile
    // der Firma des Akteurs (Kontext-Mandant), nicht die Zeile aus D.
    final Optional<TaskParticipant> ownRow =
        foreignFirmTenantId == null
            ? participantQueryRepository.findByTaskIdAndParticipantRef(taskId, actorRef).stream()
                .findFirst()
            : participantQueryRepository
                .findForeignByTaskIdAndParticipantRef(taskId, actorRef)
                .stream()
                .filter(row -> Objects.equals(row.getParticipantTenantId(), foreignFirmTenantId))
                .findFirst();
    final boolean creator =
        ownRow.map(row -> row.getExitKind() == null && row.isCreatorFlag()).orElse(false);
    if (!creator) {
      throw new PermissionDeniedException(REMOVE_REQUIRED_ROLE, REMOVE_ROLE_MESSAGE);
    }
  }

  /**
   * Genau ein Bump-Aufruf und ein Signal fuer die Leser und den Akteur, ueber alle Mandanten
   * ({@link PersonalScope#bumpAndSignal}). Ein fremder Akteur (Intake #153, Thema 5 Teil 2) wird in
   * seiner Firma X gebumpt, nicht im Mandanten der Aufgabe.
   *
   * @param tenantId Mandant D der Aufgabe
   * @param readers Leser je Mandant (veraenderlich)
   * @param actorRef UUID des Akteurs
   * @param foreignActorFirm Firma X eines fremden Akteurs, {@code null} beim eigenen Akteur
   */
  private void bumpReadersAndActor(
      final long tenantId,
      final Map<Long, Set<UUID>> readers,
      final UUID actorRef,
      final Long foreignActorFirm) {
    if (foreignActorFirm != null) {
      readers.getOrDefault(tenantId, new HashSet<>()).remove(actorRef);
      readers.computeIfAbsent(foreignActorFirm, f -> new HashSet<>()).add(actorRef);
    } else {
      readers.computeIfAbsent(tenantId, t -> new HashSet<>()).add(actorRef);
    }
    personalScope.bumpAndSignal(readers);
  }

  /**
   * Senkt den Anhang-Zaehler der Aufgabe um 1 (Intake #194). Steht er schon auf 0, bleibt er dort,
   * und ein WARN macht die Abweichung vom Bestand sichtbar; nach dem Backfill in V17 kommt das
   * nicht vor. Die Datenbank sichert die Untergrenze zusaetzlich per CHECK.
   */
  private static void decrementAttachmentCount(final Task task, final UUID taskExternalId) {
    final int current = task.getAttachmentCount();
    if (current <= 0) {
      log.warn(
          "AttachmentCommandService.remove: Anhang-Zaehler der Aufgabe {} (id={}) steht beim"
              + " Entfernen auf {}; er bleibt auf 0 (Zaehler weicht von den Anhangzeilen ab).",
          taskExternalId,
          task.getId(),
          current);
      task.setAttachmentCount(0);
      return;
    }
    task.setAttachmentCount(current - 1);
  }

  /** Wirft 400, wenn das Ziel mit den neuen Dateien mehr aktive Anhaenge als erlaubt haette. */
  private void requireRoomFor(final long activeCount, final int newFiles) {
    if (activeCount + newFiles > properties.maxPerTarget()) {
      throw new EntityValidationException(properties.tooManyAttachmentsMessage());
    }
  }

  /**
   * Leser der Aufgabe je Mandant: im Mandanten der Aufgabe persoenliche Zustaende und Archiv-Leser,
   * dazu fremde Leser je Firma X mit laufender Beziehung (Intake #153, Thema 5 Teil 2).
   */
  private Map<Long, Set<UUID>> readerRefs(final Long taskId, final long tenantId) {
    final Map<Long, Set<UUID>> readers = new TreeMap<>();
    readers.put(tenantId, ownReaderRefs(taskId));
    foreignRecipientReader
        .readers(taskId, tenantId)
        .forEach((firm, refs) -> readers.computeIfAbsent(firm, f -> new HashSet<>()).addAll(refs));
    return readers;
  }

  /** Aktive Leser der Aufgabe (persoenliche Zustaende und Archiv-Leser), ohne Duplikate. */
  private Set<UUID> ownReaderRefs(final Long taskId) {
    final Set<UUID> readerRefs = new LinkedHashSet<>();
    userStateQueryRepository.findActiveUserRefsByTaskId(taskId).stream()
        .map(TaskUserState::getUserRef)
        .forEach(readerRefs::add);
    participantQueryRepository.findArchiveReadersByTaskId(taskId).stream()
        .map(TaskParticipant::getParticipantRef)
        .forEach(readerRefs::add);
    return readerRefs;
  }
}
