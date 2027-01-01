package de.brasi.nova.taskmanagement.participant;

import de.brasi.nova.taskmanagement.entity.Task;
import de.brasi.nova.taskmanagement.entity.TaskHandover;
import de.brasi.nova.taskmanagement.entity.TaskHandoverTarget;
import de.brasi.nova.taskmanagement.entity.TaskParticipant;
import de.brasi.nova.taskmanagement.entity.TaskUserState;
import de.brasi.nova.taskmanagement.entity.dictionary.code.NotificationSeverityCodes;
import de.brasi.nova.taskmanagement.entity.dictionary.code.NotificationTypeCodes;
import de.brasi.nova.taskmanagement.entity.enums.ExitKind;
import de.brasi.nova.taskmanagement.entity.enums.ParticipantKind;
import de.brasi.nova.taskmanagement.inbox.InboxSignalService;
import de.brasi.nova.taskmanagement.notification.ForeignRecipientReader;
import de.brasi.nova.taskmanagement.notification.NotificationService;
import de.brasi.nova.taskmanagement.participant.model.AssigneeUpdateInput;
import de.brasi.nova.taskmanagement.participant.model.ExitInput;
import de.brasi.nova.taskmanagement.participant.model.MembershipTarget;
import de.brasi.nova.taskmanagement.participant.model.ParticipantAddInput;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import de.brasi.nova.taskmanagement.refentity.User;
import de.brasi.nova.taskmanagement.refentity.UserReadRepository;
import de.brasi.nova.taskmanagement.repository.BaseTaskHandoverTargetRepository;
import de.brasi.nova.taskmanagement.repository.BaseTaskRepository;
import de.brasi.nova.taskmanagement.repository.TaskHandoverQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskParticipantQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskUserStateQueryRepository;
import de.brasi.nova.taskmanagement.security.CurrentActor;
import de.brasi.nova.taskmanagement.security.ForeignTaskAccess;
import de.brasi.nova.taskmanagement.security.TaskManagementPermissions;
import de.brasi.nova.taskmanagement.security.TaskMembershipGuard;
import de.brasi.nova.taskmanagement.task.TaskHistoryService;
import io.keel.framework.api.exception.BusinessRuleException;
import io.keel.framework.api.exception.EntityNotFoundException;
import io.keel.framework.api.model.EntityState;
import io.keel.framework.api.security.PermissionEvaluator;
import io.keel.framework.api.security.permission.PermissionDeniedException;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.user.UserAccessor;
import io.keel.framework.api.validation.EntityValidationException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transaktionale Kommando-Operationen fuer Assignee-Verwaltung und Austritt.
 *
 * <p>Alle Mutationen laufen in einer eigenen {@code @Transactional}-Transaktion. Nach erfolgtem
 * Commit wird via {@link InboxSignalService} ein {@code snapshot-invalidated}-Signal an die
 * betroffenen Benutzer gesendet.
 *
 * <p>Actor-UUID kommt ausschliesslich aus dem Security-Context ({@link UserAccessor}), NIEMALS aus
 * Client-Eingabedaten.
 */
@Service
public class AssigneeService {

  private static final Logger log = LoggerFactory.getLogger(AssigneeService.class);

  /**
   * Meldung der 400 beim Versuch, sich selbst zu entfernen (Intake #145, auch OpenAPI-Beispiel).
   */
  static final String SELF_REMOVE_MESSAGE =
      "Sich selbst aus der Aufgabe zu entfernen ist nicht moeglich. Zum Verlassen der"
          + " Aufgabe POST /api/v1/tasks/{id}/exit verwenden.";

  /** Meldung der 403, wenn der Akteur weder Ersteller noch aktiver Assignee ist (Intake #145). */
  static final String REMOVE_ROLE_MESSAGE =
      "Beteiligte entfernen duerfen nur der Ersteller und aktive Assignees der Aufgabe.";

  /** Meldung der 409, wenn der Ersteller entfernt werden soll (Intake #145). */
  static final String REMOVE_CREATOR_MESSAGE =
      "Der Ersteller kann nicht aus der Aufgabe entfernt werden.";

  /**
   * Meldung der 403, wenn ein fremder Teilnehmer (Nutzer einer betreuten Firma) Beteiligte
   * aufnehmen, zuweisen oder entfernen will; das darf nur die Eigentuemerseite (Intake #153, Thema
   * 5).
   */
  static final String OWNER_ONLY_MESSAGE =
      "Beteiligte aufnehmen, zuweisen oder entfernen darf nur die Firma, der die Aufgabe gehoert.";

  /** Praefix der 400 fuer unbekannte oder nicht zugelassene Teilnehmer (vor der Ref-Liste). */
  static final String UNKNOWN_PARTICIPANTS_MESSAGE =
      "Unbekannte oder nicht zugelassene Teilnehmer-Benutzer: ";

  /** Praefix der 400 fuer unbekannte oder nicht zugelassene Assignees (vor der Ref-Liste). */
  static final String UNKNOWN_ASSIGNEES_MESSAGE =
      "Unbekannte oder nicht zugelassene Assignee-Benutzer: ";

  /** Verlaufstext je neu zugewiesener Person im {@code PUT /assignees} (Intake #180). */
  static final String HISTORY_ASSIGNED = "hat eine Person zugewiesen";

  /**
   * Verlaufstext je Person, deren Zuweisung im {@code PUT /assignees} entfaellt, auch beim
   * Ersteller, der nur de-assignt wird (Intake #180).
   */
  static final String HISTORY_UNASSIGNED = "hat eine Zuweisung entfernt";

  /**
   * Text der UNASSIGN-Benachrichtigung je Person, deren Zuweisung im {@code PUT /assignees}
   * entfaellt, auch beim Ersteller, der nur de-assignt wird (Intake #188, ein Text fuer beide
   * Faelle).
   */
  static final String UNASSIGN_NOTIFICATION_TEXT = "Deine Zuweisung zur Aufgabe wurde entfernt.";

  /** Verlaufstext je aufgenommener Person im {@code POST /participants} (Intake #180). */
  static final String HISTORY_PARTICIPANT_ADDED = "hat einen Beteiligten hinzugefuegt";

  /** Verlaufstext je per Erwaehnung im Kommentar aufgenommener Person (Intake #180). */
  static final String HISTORY_PARTICIPANT_MENTIONED =
      "hat einen Beteiligten per Erwaehnung hinzugefuegt";

  /** Hoechstlaenge des Verlaufsdetails (Spalte {@code CHANGE_DETAIL}, Intake #180). */
  private static final int HISTORY_DETAIL_MAX_LENGTH = 500;

  private final BaseTaskRepository taskRepository;
  private final TaskParticipantQueryRepository participantQueryRepository;
  private final TaskUserStateQueryRepository userStateQueryRepository;
  private final UserStateService userStateService;
  private final NotificationService notificationService;
  private final InboxSignalService inboxSignalService;
  private final UserReadRepository userReadRepository;
  private final UserAccessor userAccessor;
  private final InboxGenerationService inboxGenerationService;
  private final TaskHandoverQueryRepository handoverRepository;
  private final BaseTaskHandoverTargetRepository handoverTargetRepository;
  private final TaskHistoryService taskHistoryService;
  private final TaskMembershipGuard membershipGuard;
  private final PermissionEvaluator permissionEvaluator;
  private final ForeignParticipantPolicy foreignParticipantPolicy;
  private final ForeignParticipationService foreignParticipationService;
  private final FirmReadRepository firmReadRepository;
  private final PersonalScope personalScope;
  private final ForeignRecipientReader foreignRecipientReader;

  /** Konstruktor-Injektion aller Abhaengigkeiten. */
  public AssigneeService(
      final BaseTaskRepository taskRepository,
      final TaskParticipantQueryRepository participantQueryRepository,
      final TaskUserStateQueryRepository userStateQueryRepository,
      final UserStateService userStateService,
      final NotificationService notificationService,
      final InboxSignalService inboxSignalService,
      final UserReadRepository userReadRepository,
      final UserAccessor userAccessor,
      final InboxGenerationService inboxGenerationService,
      final TaskHandoverQueryRepository handoverRepository,
      final BaseTaskHandoverTargetRepository handoverTargetRepository,
      final TaskHistoryService taskHistoryService,
      final TaskMembershipGuard membershipGuard,
      final PermissionEvaluator permissionEvaluator,
      final ForeignParticipantPolicy foreignParticipantPolicy,
      final ForeignParticipationService foreignParticipationService,
      final FirmReadRepository firmReadRepository,
      final PersonalScope personalScope,
      final ForeignRecipientReader foreignRecipientReader) {
    this.taskRepository = taskRepository;
    this.participantQueryRepository = participantQueryRepository;
    this.userStateQueryRepository = userStateQueryRepository;
    this.userStateService = userStateService;
    this.notificationService = notificationService;
    this.inboxSignalService = inboxSignalService;
    this.userReadRepository = userReadRepository;
    this.userAccessor = userAccessor;
    this.inboxGenerationService = inboxGenerationService;
    this.handoverRepository = handoverRepository;
    this.handoverTargetRepository = handoverTargetRepository;
    this.taskHistoryService = taskHistoryService;
    this.membershipGuard = membershipGuard;
    this.permissionEvaluator = permissionEvaluator;
    this.foreignParticipantPolicy = foreignParticipantPolicy;
    this.foreignParticipationService = foreignParticipationService;
    this.firmReadRepository = firmReadRepository;
    this.personalScope = personalScope;
    this.foreignRecipientReader = foreignRecipientReader;
  }

  /**
   * Aktualisiert die Assignee-Menge einer Aufgabe (PUT-Semantik: Ziel-Menge ersetzt aktuellen
   * Stand).
   *
   * <p>Ablauf:
   *
   * <ol>
   *   <li>Aufgabe tenant-scoped laden ({@link #requireOwnerTask}: 404-Masking bei fremder/fehlender
   *       UUID, 403 fuer einen fremden Teilnehmer der Aufgabe - nur die Eigentuemerseite weist zu).
   *   <li>Aktuelle Assignees laden (mandantengleiche und fremde, Intake #153, Thema 5) und je
   *       (Nutzer-UUID, Firma) mit der Ziel-Menge vergleichen: steht die UUID nicht in {@code
   *       assignees}, werden ALLE ihre Assignee-Zeilen abgewaehlt (jede Firma). Steht sie dort mit
   *       Firmenangabe, ist das Ziel genau die Menge ihrer Firmen: die Vereinigung aus ihrem
   *       Eintrag in {@code assigneeFirms} und ihren Paaren in {@code assigneeMemberships} (Thema
   *       {@code tm-multi-firm-participation}). Zeilen anderer Firmen derselben UUID werden
   *       abgewaehlt, fehlende Zeilen der Zielfirmen zugewiesen. Ein Eintrag in {@code
   *       assigneeFirms} allein wechselt also die Firma (die alte Zeile wird abgewaehlt, die neue
   *       zugewiesen, im Verlauf je ein Eintrag); Paare, auch zusammen mit einem Eintrag, machen
   *       die Person ueber genau diese Firmen zustaendig. Steht sie ohne jede Firmenangabe dort,
   *       bleiben ihre bestehenden Zeilen (auch fremde) unveraendert; hat sie keine, gilt der
   *       Mandant der Aufgabe.
   *   <li>Fremde Assignees (Intake #153, Thema 5): eine neu zuzuweisende Person mit Firmenangabe
   *       einer anderen Firma muss eine bekannte Firma haben, die die Aufnahme-Regel ({@link
   *       ForeignParticipantPolicy#mayAdmit}, heute: Dienstleister oder gemeinsamer Konzern)
   *       zulaesst, und aktiver Benutzer dieser Firma sein, sonst 400 vor jeder Mutation (je Paar
   *       aus Person und Firma geprueft). Ihre Zeile je Firma liegt im Mandanten der Aufgabe mit
   *       {@code PARTICIPANT_TENANT_ID} = Firma. Fremde Assignees (hinzukommend oder abgewaehlt)
   *       bekommen Zeile und Verlauf in D; bei laufender Beziehung (Teil 2) liegen UserState,
   *       Benachrichtigung (ASSIGN/UNASSIGN), Generation-Bump und Signal in ihrer Firma X, nie in
   *       D. Bei beendeter Beziehung bleibt es bei der Zeile: keine persoenliche Schreibung, keine
   *       Benachrichtigung, kein Bump. Die Leser der Aufgabe (eigene und fremde) werden in einem
   *       Aufruf gebumpt.
   *   <li>Neu zugewiesene Assignees (in der Ziel-Menge, aber noch kein aktiver Assignee), nach UUID
   *       aufsteigend: die Zeile Unique-Key-exakt suchen ({@link #findPersonRowByUniqueKey}, findet
   *       auch ausgetretene und DEACTIVE-Zeilen, Intake #163) und voll als Assignee reaktivieren
   *       (ASSIGNEE_FLAG=PARTICIPANT_FLAG=1, Austritt geloescht, ENTITY_STATUS=ACTIVE) bzw. ohne
   *       Zeile neu anlegen (PARTICIPANT_KIND=PERSON); TEAM-Zeile oder fremdes Basis-TENANT_ID ->
   *       409 ohne Mutation. Danach {@link UserStateService#reactivateAsAssignee} (UserState
   *       sichern, UNSUBSCRIBED_AT zuruecksetzen und einen Mute dieser Aufgabe aufheben),
   *       ASSIGN-Notification emittieren. Unveraendert bleibende Assignees werden nicht angefasst,
   *       ihr Mute bleibt bestehen.
   *   <li>Abgewaehlte Assignees (vorher drin, jetzt nicht mehr): EXIT_KIND=UNSUBSCRIBED + EXIT_AT
   *       setzen und ASSIGNEE_FLAG=false (Intake #164, wie beim Entfernen); ein abgewaehlter
   *       Ersteller wird nur de-assignt (ASSIGNEE_FLAG=false, kein Austritt).
   *   <li>Verlauf (Intake #180): je neu zugewiesener Person ein Eintrag {@link #HISTORY_ASSIGNED},
   *       je Person, deren Zuweisung entfaellt (auch der Ersteller), ein Eintrag {@link
   *       #HISTORY_UNASSIGNED}; Akteur ist die handelnde Person, Detail der Name der betroffenen
   *       Person (Namen-Snapshot, hoechstens 500 Zeichen, sonst ihre UUID).
   *   <li>Benachrichtigung (Intake #188): je Person, deren Zuweisung entfaellt (auch der Ersteller,
   *       der nur de-assignt wird), eine UNASSIGN-Benachrichtigung ({@link
   *       #UNASSIGN_NOTIFICATION_TEXT}, Schwere INFO, Vorschau der Aufgabentitel), nie an den
   *       Akteur selbst (Selbst-Abwahl bleibt still). UNASSIGN ist von der Stummschaltung
   *       ausgenommen, daher keine Filter-Lesung. {@link #exit} und {@link #removeParticipant(UUID,
   *       UUID, UUID)} erzeugen kein UNASSIGN.
   *   <li>Lock-Reihenfolge (Intake #167): alle Reads (Zeilen und States der neuen und der
   *       abgewaehlten Personen, deren Namen, Leser fuer Bump und Signal) stehen VOR der ersten
   *       Schreibung, danach die Schreibungen aller Personen (Hinzukommende und Abgewaehlte) in
   *       EINER nach UUID sortierten Folge, die Verlaufseintraege und UNASSIGN-Benachrichtigungen
   *       in derselben Folge, der versionierte TASK-save, der sortierte Bump.
   *   <li>Bei echter Aenderung: Generation-Bump und nach Commit {@link
   *       InboxSignalService#invalidate} fuer die geaenderten Personen, alle aktiven Leser und alle
   *       ausgetretenen Archivleser (Intake #166, {@link #collectTaskReaders}).
   * </ol>
   *
   * @param taskExternalId externe UUID der Aufgabe
   * @param input Ziel-Assignee-Menge
   * @throws EntityNotFoundException wenn Aufgabe nicht gefunden oder fremdem Mandant zugehoerig
   * @throws EntityValidationException wenn Input ungueltig
   * @throws BusinessRuleException (409) nebenlaeufiger Versionskonflikt, Unique- oder
   *     Sequenzkonflikt beim Speichern einer neuen Teilnehmerzeile (gleichzeitiger Insert) oder
   *     vorhandene Teilnehmerzeile einer neu zuzuweisenden Person ist keine PERSON-Zeile des
   *     Task-Mandanten; in allen Faellen rollt die Transaktion alles bisher Geschriebene zurueck
   */
  @Transactional
  public void updateAssignees(final UUID taskExternalId, final AssigneeUpdateInput input) {
    final CurrentActor actor = CurrentActor.require(userAccessor);
    final long tenantId = actor.tenant().id();
    final UUID actorRef = actor.user().id();

    final Task task = requireOwnerTask(taskExternalId, tenantId, actorRef);
    final Long taskId = task.getId();

    // Privilege-Escalation-Schutz: WRITE-Member-Guard GANZ VORNE - direkt nach requireTask (Task-
    // Laden + Tenant/ENTITY_STATUS=ACTIVE), VOR jeder Eingabe-/Zielvalidierung und jeder Mutation
    // (analog exit(), Z. ~619). Ohne diesen Guard koennte ein Akteur mit breit gegrantetem
    // TASK_WRITE,
    // der KEIN Member der Aufgabe ist, sich selbst/andere als Assignee eintragen -> wuerde Member
    // ->
    // Vollzugriff. Fehlende/ausgetretene Membership -> einheitlich neutrale 404 (kein
    // Existenz-Leak).
    membershipGuard.requireWriteMember(taskId, actorRef, tenantId);

    // Aktuelle Assignees laden (Snapshot vor Mutationen). Intake #153, Thema 5: mandantengleiche
    // und fremde Assignees (Nutzer betreuter Firmen); der Abgleich laeuft ueber die Nutzer-UUID.
    final List<TaskParticipant> currentAssignees =
        participantQueryRepository.findActiveAssigneesByTaskId(taskId);
    // Je Nutzer-UUID alle aktiven Assignee-Zeilen mit ihrer Firma: die mandantengleiche Zeile
    // (Firma = Mandant der Aufgabe) und je fremde Firma eine Zeile (eigene zuerst, dann nach
    // Firma).
    final Map<UUID, List<AssigneeStep>> currentRows = new HashMap<>();
    for (final TaskParticipant own : currentAssignees) {
      currentRows
          .computeIfAbsent(own.getParticipantRef(), r -> new ArrayList<>())
          .add(new AssigneeStep(own.getParticipantRef(), tenantId, false, own));
    }
    final List<TaskParticipant> foreignCurrent =
        new ArrayList<>(participantQueryRepository.findActiveForeignAssigneesByTaskId(taskId));
    foreignCurrent.sort(Comparator.comparing(TaskParticipant::getParticipantTenantId));
    for (final TaskParticipant foreign : foreignCurrent) {
      currentRows
          .computeIfAbsent(foreign.getParticipantRef(), r -> new ArrayList<>())
          .add(
              new AssigneeStep(
                  foreign.getParticipantRef(), foreign.getParticipantTenantId(), false, foreign));
    }
    final Set<UUID> currentRefs = currentRows.keySet();

    final Set<UUID> desiredRefs = input.assignees();

    // Creator-UUIDs ermitteln (duerfen nie abgewaehlt werden)
    final Set<UUID> creatorRefs =
        currentAssignees.stream()
            .filter(TaskParticipant::isCreatorFlag)
            .map(TaskParticipant::getParticipantRef)
            .collect(Collectors.toSet());

    // Neue Assignee-Zeilen (je UUID hoechstens eine). Intake #156: nach UUID sortiert, weil
    // dieselben Teilnehmer-/State-Zeilen auch createComment (Aufnahme erwaehnter Personen),
    // addParticipants und die Uebergabe schreiben und alle Pfade mehrere Zeilen in GLEICHER
    // Reihenfolge sperren muessen; eine HashSet-Reihenfolge liesse zwei ausgetretene Personen, die
    // gleichzeitig erwaehnt und zugewiesen werden, ueberkreuz sperren (Deadlock).
    //
    // Intake #153, Thema 5: der Abgleich laeuft je (UUID, Firma). Zielfirma einer UUID mit Eintrag
    // in assigneeFirms ist die genannte Firma (eine Firma ausser dem Mandanten der Aufgabe ist
    // fremd, die Aufloesung steht in foreignAdd); ohne Eintrag bleiben bestehende Zeilen der UUID
    // unveraendert (auch fremde), nur eine UUID ohne jede Zeile wird im Mandanten der Aufgabe neu
    // zugewiesen.
    // Thema tm-multi-firm-participation: die Zielfirmen einer UUID sind die Vereinigung aus ihrem
    // Eintrag in assigneeFirms und ihren Paaren in assigneeMemberships; je fehlender Zielfirma
    // eine neue Zeile (Paar aus Firma und Person).
    final Map<UUID, Set<UUID>> requested =
        requestedFirms(input.assigneeFirms(), input.assigneeMemberships());
    final ForeignTargets foreignAdd = resolveForeignTargets(requested, tenantId);
    final List<Recipient> toAdd = new ArrayList<>();
    // Abgewaehlte Assignee-Zeilen: UUID nicht in desired (alle ihre Zeilen) oder Zeile einer
    // anderen Firma als der Zielfirma.
    // BE-7 (A3): Creator-Schutz ist nun MITGLIEDSCHAFTS-Schutz (nicht mehr "Creator nie aus
    // toRemove"): ein ausgelassener Creator wird DE-ASSIGNT (ASSIGNEE_FLAG=false), behaelt aber
    // CREATOR_FLAG + PARTICIPANT_FLAG + aktiven UserState + EXIT_KIND=null (KEIN Austritt). Ein
    // ausgelassener Nicht-Creator wird mit EXIT_KIND=UNSUBSCRIBED ausgetreten und verliert
    // ASSIGNEE_FLAG (Intake #164, wie beim Entfernen).
    final List<AssigneeStep> toRemove = new ArrayList<>();
    final Set<UUID> allRefs = new TreeSet<>(desiredRefs);
    allRefs.addAll(currentRefs);
    for (final UUID ref : allRefs) {
      final List<AssigneeStep> rows = currentRows.getOrDefault(ref, List.of());
      if (!desiredRefs.contains(ref)) {
        toRemove.addAll(rows);
      } else if (requested.containsKey(ref)) {
        final Set<Long> targetFirms = foreignAdd.firmsOf(ref);
        rows.stream().filter(row -> !targetFirms.contains(row.firm())).forEach(toRemove::add);
        for (final long targetFirm : targetFirms) {
          if (rows.stream().noneMatch(row -> row.firm() == targetFirm)) {
            toAdd.add(new Recipient(targetFirm, ref));
          }
        }
      } else if (rows.isEmpty()) {
        toAdd.add(new Recipient(tenantId, ref));
      }
    }
    // Neue Zeilen nach UUID, darin nach Firma sortiert (siehe oben, Intake #156).
    toAdd.sort(PAIR_ORDER);

    // Intake #180: Namen-Snapshot fuer den Verlauf der neu zuzuweisenden und der abgewaehlten
    // Personen vor der ersten Schreibung (Sperrfolge). Auswahl und reine Anzeige sind getrennt. Ein
    // No-Op-PUT liest nichts. Abgewaehlte Personen werden in jedem Benutzerstatus aufgeloest,
    // damit ihr Name auch nach dem Ausscheiden im Verlauf steht.
    //
    // Intake #153, Thema 5: neu zuzuweisende Personen mit Firmenfeld einer anderen Firma
    // sind fremde Assignees; ihre Firma muss bekannt und per Aufnahme-Regel zugelassen sein,
    // ihr Name kommt aus dem Benutzerstamm IHRER Firma. Abgewaehlte fremde Assignees bekommen
    // ihren Namen ebenso aus ihrer Firma.
    final Set<UUID> ownAddedRefs = new LinkedHashSet<>();
    toAdd.stream()
        .filter(pair -> pair.tenantId() == tenantId)
        .map(Recipient::ref)
        .forEach(ownAddedRefs::add);
    final Map<UUID, String> activeOwnNames =
        ownAddedRefs.isEmpty() ? Map.of() : resolveActiveDisplayNames(ownAddedRefs);
    final Set<UUID> ownRemovedRefs = new LinkedHashSet<>();
    toRemove.stream()
        .filter(step -> step.firm() == tenantId)
        .map(AssigneeStep::ref)
        .forEach(ownRemovedRefs::add);
    final Map<UUID, String> ownNames = new HashMap<>(activeOwnNames);
    if (!ownRemovedRefs.isEmpty()) {
      ownNames.putAll(resolveDisplayNames(ownRemovedRefs));
    }
    // Namen je Beteiligung (Firma, Person): dieselbe Person kann ueber mehrere Firmen beteiligt
    // sein und hat dann je Firma den Namen aus deren Benutzerstamm.
    final Map<Recipient, String> historyNames = new HashMap<>();
    ownNames.forEach((ref, name) -> historyNames.put(new Recipient(tenantId, ref), name));
    historyNames.putAll(foreignAdd.names());
    historyNames.putAll(
        resolveForeignRowNames(
            toRemove.stream()
                .filter(step -> step.firm() != tenantId)
                .map(AssigneeStep::row)
                .toList()));

    // Final-Review P1-2: neu zuzuweisende UUIDs muessen aktive Benutzer DES Mandanten sein.
    // Sonst entstuenden orphan-/cross-tenant-Participant/UserState/Notification. Unbekannt/fremd/
    // inaktiv -> 400 (EntityValidationException), bevor irgendetwas angelegt wird. Die aktiven
    // Benutzer sind genau die Schluessel von activeOwnNames (dieselbe Abfrage). Fremde Assignees
    // (Intake #153, Thema 5): aktive Benutzer ihrer zugelassenen Firma, je Paar geprueft.
    if (!toAdd.isEmpty()) {
      final Set<UUID> unknown =
          toAdd.stream()
              .filter(
                  pair ->
                      pair.tenantId() == tenantId
                          ? !activeOwnNames.containsKey(pair.ref())
                          : !foreignAdd.names().containsKey(pair))
              .map(Recipient::ref)
              .collect(Collectors.toSet());
      if (!unknown.isEmpty()) {
        throw new EntityValidationException(UNKNOWN_ASSIGNEES_MESSAGE + unknown);
      }
    }

    // Intake #167: alle Reads VOR der ersten Mitgliedschafts-Schreibung (Lock-Reihenfolge wie
    // removeParticipant): Zeilen und States der neu zuzuweisenden und der abgewaehlten Personen
    // sowie die Leser fuer Bump und Signal. Eine Lesung nach eigenen Schreibungen wartet unter
    // sperrendem READ COMMITTED auf die X-gesperrten Zeilen eines parallelen Aufrufs fuer andere
    // Personen derselben Aufgabe und verklemmt mit ihm (Deadlock 1205), bevor der
    // TASK-Versionskonflikt (409) greift.
    //
    // Neu zuzuweisende Personen: Zeile Unique-Key-exakt suchen (Intake #163, wie addParticipants
    // seit #156 und die Uebergabe): auch DEACTIVE- und ausgetretene PERSON-Zeilen (z.B.
    // Beobachter, Ersteller, Ex-Assignee). Der fruehere ACTIVE-Lookup uebersah DEACTIVE-Zeilen,
    // der Insert brach dann den V3-Unique-Key und der ganze PUT endete mit 409. TEAM-Zeile oder
    // fremdes Basis-TENANT_ID -> 409 ohne Mutation.
    final Map<Recipient, Optional<TaskParticipant>> addRows = new HashMap<>();
    // State je Person und Firma (Intake #153, Thema 5 Teil 2): der State einer fremden Person
    // liegt in ihrer Firma X und wird dort gelesen; Schluessel Firma+Person (Firmenwechsel).
    final Map<Recipient, List<TaskUserState>> statesByRef = new HashMap<>();
    for (final Recipient pair : toAdd) {
      // Intake #153, Thema 5: fremde Assignees ueber den Unique-Key ihrer Firma, je Paar.
      addRows.put(
          pair,
          findPersonRowByUniqueKey(
              taskId,
              pair.ref(),
              tenantId,
              pair.tenantId(),
              "Die Person kann nicht als Assignee gefuehrt werden: die vorhandene"
                  + " Teilnehmerzeile ist kein PERSON-Mitglied des Task-Mandanten."));
      statesByRef.put(pair, readStates(taskId, pair.ref(), tenantId, pair.tenantId()));
    }
    // Abgewaehlte Zeilen: Teilnehmerzeile und (bei Nicht-Erstellern, die austreten) State.
    // Abgewaehlte fremde Assignees (Intake #153, Thema 5): Zeile aus der Fremdliste; ihr State
    // wird in ihrer Firma X gelesen, nur bei laufender Beziehung (Teil 2). Bei beendeter
    // Beziehung bleibt es bei der Zeile: keine persoenliche Schreibung in X, keine
    // Benachrichtigung, kein Bump (fail-closed).
    final List<AssigneeStep> removeSteps = new ArrayList<>();
    for (final AssigneeStep step : toRemove) {
      if (step.firm() != tenantId) {
        removeSteps.add(step);
        if (relationActive(tenantId, step.firm())) {
          statesByRef.put(
              new Recipient(step.firm(), step.ref()),
              readStates(taskId, step.ref(), tenantId, step.firm()));
        }
        continue;
      }
      final List<TaskParticipant> existing =
          participantQueryRepository.findByTaskIdAndParticipantRef(taskId, step.ref());
      if (existing.isEmpty()) {
        continue;
      }
      removeSteps.add(new AssigneeStep(step.ref(), step.firm(), false, existing.get(0)));
      if (!creatorRefs.contains(step.ref())) {
        statesByRef.put(
            new Recipient(tenantId, step.ref()),
            userStateQueryRepository.findByTaskIdAndUserRef(taskId, step.ref()));
      }
    }
    // Leser fuer Bump und Signal (Intake #166): alle aktiven Leser und alle ausgetretenen
    // Archivleser, weil die Archivsuche Namen aktiver Teilnehmer trifft und sich mit jeder
    // Zuweisung oder Abwahl die Treffer jedes Lesers aendern koennen. Ein No-Op-PUT (keine neue,
    // keine abzuwaehlende Zeile) liest sie nicht.
    // Fremde Leser je Firma X mit laufender Beziehung kommen dazu (Teil 2).
    final Map<Long, Set<UUID>> readers =
        toAdd.isEmpty() && removeSteps.isEmpty()
            ? new TreeMap<>()
            : collectReadersByTenant(taskId, tenantId);

    // Test-Seam (Intake #167): nach den Vorab-Reads, vor der ersten Mitgliedschafts-Schreibung.
    // Produktiv No-Op.
    onBeforeMembershipWritesForTest(taskId);

    final List<AssigneeStep> affectedSteps = new ArrayList<>();
    // Intake #153, Thema 5 Teil 2: fremde Assignee-Zeilen (Firma X != Mandant der Aufgabe)
    // bekommen wie eigene State, Benachrichtigung, Bump und Signal, alles in ihrer Firma X. Ihre
    // Benachrichtigungen folgen nach den eigenen, sortiert nach (Mandant, Person).
    final List<ForeignEmit> foreignEmits = new ArrayList<>();

    // Codex-Review Runde 2 (#167): ALLE Personen-Schreibungen (Hinzukommende, Abgewaehlte,
    // De-Assign des Erstellers) laufen in EINER nach UUID sortierten Folge. Vorher schrieb der PUT
    // erst alle Hinzukommenden, dann alle Abgewaehlten; ein gleichzeitiger HANDOVER (Ziele, dann
    // Akteur) oder ein zweiter PUT mit gekreuzten Personen sperrte dieselben Zeilen in anderer
    // Reihenfolge (Deadlock 1205, MembershipConcurrencyIT PUT_HANDOVER). Je Person bleibt die
    // Logik gleich: Teilnehmerzeile, State, Benachrichtigung.
    // Je UUID zuerst die abgewaehlten, dann die neue Zeile (Firmenwechsel), danach nach Firma.
    final List<AssigneeStep> writeOrder = new ArrayList<>(removeSteps);
    toAdd.forEach(
        pair -> writeOrder.add(new AssigneeStep(pair.ref(), pair.tenantId(), true, null)));
    writeOrder.sort(
        Comparator.comparing(AssigneeStep::ref)
            .thenComparing(AssigneeStep::add)
            .thenComparingLong(AssigneeStep::firm));
    for (final AssigneeStep step : writeOrder) {
      final UUID personRef = step.ref();
      if (step.add()) {
        // Neue Assignees anlegen
        final UUID assigneeRef = personRef;
        // Test-Seam: Synchronisation der Nebenlaeufigkeits-ITs VOR der ersten Schreibung je Person
        // (Reihenfolge-Beweis gegen die Aufnahme per Erwaehnung). Produktiv No-Op.
        onBeforeAssigneeAddForTest(taskId, assigneeRef);

        final Optional<TaskParticipant> existing =
            addRows.get(new Recipient(step.firm(), assigneeRef));

        if (existing.isPresent()) {
          // Bestehende Zeile reaktivieren: Assignee und Teilnehmer, Austritt geloescht, ACTIVE.
          final TaskParticipant p = existing.get();
          activateAsAssignee(p);
          participantQueryRepository.save(p);
          log.debug(
              "AssigneeService.updateAssignees: Participant {} fuer Task {} reaktiviert als Assignee.",
              assigneeRef,
              taskExternalId);
        } else {
          // Neuen Participant-Eintrag anlegen
          participantQueryRepository.save(
              newPersonRow(taskId, assigneeRef, tenantId, step.firm(), true));
          log.debug(
              "AssigneeService.updateAssignees: Neuer Assignee-Participant {} fuer Task {} angelegt.",
              assigneeRef,
              taskExternalId);
        }

        // UserState reaktivieren: UNSUBSCRIBED_AT=null setzen (Reassign-Reaktivierung - MAJOR 3).
        // reactivateAsAssignee stellt sicher, dass ein Eintrag existiert UND UNSUBSCRIBED_AT
        // zurueckgesetzt wird. Damit erscheint der erneut zugewiesene Benutzer wieder in
        // findActivePage. Eine NEUE Zuweisung hebt zudem den Mute dieser Aufgabe auf (Folge von
        // #158); diese Schleife laeuft nur ueber toAdd, unveraenderte Assignees bleiben stumm. Der
        // State ist vorab gelesen (Intake #167). Fremde Assignees (Intake #153, Thema 5): kein
        // UserState und keine ASSIGN-Benachrichtigung (Folgethema tm-foreign-participants-inbox).
        if (step.firm() == tenantId) {
          userStateService.reactivateAsAssignee(
              taskId, assigneeRef, tenantId, statesByRef.get(new Recipient(tenantId, assigneeRef)));

          // ASSIGN-Notification emittieren
          notificationService.emit(
              assigneeRef,
              taskId,
              NotificationTypeCodes.ASSIGN,
              NotificationSeverityCodes.INFO,
              "Du wurdest der Aufgabe zugewiesen.",
              task.getTitle(),
              actorRef);
        } else {
          // Fremder Assignee (Teil 2): State in seiner Firma X reaktivieren (hebt den Mute auf
          // wie bei eigenen), ASSIGN in X nach den eigenen Benachrichtigungen.
          final long firm = step.firm();
          final List<TaskUserState> foreignStates =
              statesByRef.get(new Recipient(firm, assigneeRef));
          personalScope.inTenantOf(
              firm,
              () ->
                  userStateService.reactivateAsAssignee(taskId, assigneeRef, firm, foreignStates));
          foreignEmits.add(
              new ForeignEmit(
                  firm,
                  assigneeRef,
                  NotificationTypeCodes.ASSIGN,
                  "Du wurdest der Aufgabe zugewiesen."));
        }

        affectedSteps.add(step);
        // Finding 2 / Option B: Zuweisung reaktiviert destruktiv die Membership-Felder dieses Refs
        // (UNSUBSCRIBED_AT/EXIT_KIND -> null) -> Generation muss atomar in dieser Tx gebumpt
        // werden,
        // damit alte Inbox-Cursor dieses Benutzers beim naechsten Read abgelehnt werden (410). Ref
        // in
        // affectedRefs gesammelt; der eigentliche (sortierte) Bump erfolgt gebuendelt NACH dem
        // TASK-save
        // (einheitliche Save-dann-Bump- + Lock-Ordnung, Codex #6).
        log.info(
            "AssigneeService.updateAssignees: Assignee {} der Aufgabe {} (id={}) zugewiesen"
                + " von Akteur {} in Mandant {}.",
            assigneeRef,
            taskExternalId,
            taskId,
            actorRef,
            tenantId);
      } else {
        // Abgewaehlte Assignees abhandeln (A3: Creator = reiner Mitgliedschafts-Schutz).
        final UUID removedRef = personRef;
        final TaskParticipant p = step.row();
        final boolean isCreator = step.firm() == tenantId && creatorRefs.contains(removedRef);

        if (isCreator) {
          // Creator: NUR de-assignen (ASSIGNEE_FLAG=false). CREATOR_FLAG + PARTICIPANT_FLAG +
          // aktiver UserState + EXIT_KIND=null bleiben -> permanentes, immobiles Mitglied.
          p.setAssigneeFlag(false);
          participantQueryRepository.save(p);
          log.info(
              "AssigneeService.updateAssignees: Creator {} aus Aufgabe {} (id={}) de-assignt"
                  + " (ASSIGNEE_FLAG=false, kein Austritt) von Akteur {} in Mandant {}.",
              removedRef,
              taskExternalId,
              taskId,
              actorRef,
              tenantId);
        } else {
          // Nicht-Creator: EXIT_KIND=UNSUBSCRIBED + EXIT_AT (echter Austritt) samt UNSUBSCRIBED_AT
          // im UserState; gemeinsamer Kern mit removeParticipant (Intake #145), State vorab
          // gelesen. Intake #164: ASSIGNEE_FLAG wird wie beim Entfernen zurueckgesetzt, derselbe
          // einzelne save wie bisher (keine zusaetzliche Schreibung, Sperrfolge unveraendert).
          // Fremde Assignees (Intake #153, Thema 5 Teil 2): State in ihrer Firma X abmelden, nur
          // bei laufender Beziehung (dann vorab gelesen).
          p.setAssigneeFlag(false);
          saveUnsubscribedParticipant(p);
          if (step.firm() == tenantId) {
            unsubscribeState(statesByRef.get(new Recipient(tenantId, removedRef)));
          } else {
            unsubscribeStateIn(
                step.firm(), statesByRef.get(new Recipient(step.firm(), removedRef)));
          }
          log.info(
              "AssigneeService.updateAssignees: Assignee {} aus Aufgabe {} (id={}) abgewaehlt"
                  + " (EXIT_KIND=UNSUBSCRIBED) von Akteur {} in Mandant {}.",
              removedRef,
              taskExternalId,
              taskId,
              actorRef,
              tenantId);
        }

        affectedSteps.add(step);
        // Finding 2 / Option B: die Abwahl ueberschreibt destruktiv Membership-Felder dieses Refs
        // (ASSIGNEE_FLAG bzw. EXIT_KIND/EXIT_AT/UNSUBSCRIBED_AT) -> Generation muss atomar gebumpt
        // werden. Ref in affectedRefs gesammelt; der (sortierte) Bump erfolgt gebuendelt NACH dem
        // TASK-save (Codex #6).
      }
      // Test-Seam (Codex-Review Runde 2, #167): nach den Schreibungen je Person. Produktiv No-Op.
      onAfterPersonWriteForTest(taskId, personRef);
    }

    // Test-Seam (Intake #167): nach den eigenen Teilnehmer- und State-Schreibungen, vor Historie,
    // TASK-save und Bump. Produktiv No-Op.
    onAfterMembershipWritesForTest(taskId);

    // Intake #180: je geaenderter Person ein Verlaufseintrag (Akteur = handelnde Person, Detail =
    // Namen-Snapshot von oben), in derselben UUID-Folge wie die Schreibungen und vor dem
    // TASK-save. Neu zugewiesen: HISTORY_ASSIGNED; Zuweisung entfallen (Austritt oder De-Assign
    // des Erstellers): HISTORY_UNASSIGNED. Keine Lesung mehr nach der ersten Schreibung.
    for (final AssigneeStep step : affectedSteps) {
      final UUID ref = step.ref();
      final boolean assigned = step.add();
      taskHistoryService.record(
          taskId,
          tenantId,
          actorRef,
          assigned ? HISTORY_ASSIGNED : HISTORY_UNASSIGNED,
          pairDetail(new Recipient(step.firm(), ref), historyNames));
      // Intake #188: UNASSIGN an jede Person, deren Zuweisung entfaellt (Austritt oder De-Assign
      // des Erstellers), nie an den Akteur selbst. Der Emit steht wie der Verlauf NACH Sync 2
      // (onAfterMembershipWritesForTest) und vor dem TASK-save: jede Benachrichtigung vergibt eine
      // KSF-Sequenz (TaskNotification, optimistische Sperre); vor Sync 2 kollidierte in #180 die
      // Sequenz des Verlaufs bei verzahnten Aufrufen. Keine Lesung, der Titel liegt schon vor.
      // Fremde Assignees bekommen UNASSIGN in ihrer Firma X, nur bei laufender Beziehung (Teil 2),
      // gesammelt und nach den eigenen Benachrichtigungen erzeugt.
      // Eigene Handlung: Vergleich bewusst nur ueber die UUID, auch ueber Firmen hinweg (Entscheid
      // #153 Punkt 24).
      if (!assigned
          && !ref.equals(actorRef)
          && step.firm() != tenantId
          && statesByRef.containsKey(new Recipient(step.firm(), ref))) {
        foreignEmits.add(
            new ForeignEmit(
                step.firm(), ref, NotificationTypeCodes.UNASSIGN, UNASSIGN_NOTIFICATION_TEXT));
      }
      if (!assigned && !ref.equals(actorRef) && step.firm() == tenantId) {
        notificationService.emit(
            ref,
            taskId,
            NotificationTypeCodes.UNASSIGN,
            NotificationSeverityCodes.INFO,
            UNASSIGN_NOTIFICATION_TEXT,
            task.getTitle(),
            actorRef);
      }
    }

    // Fremde Benachrichtigungen nach den eigenen, nach (Mandant, Person) sortiert (Teil 2).
    emitForeign(foreignEmits, taskId, task.getTitle(), actorRef);

    // After-Commit: Invalidate NUR bei tatsaechlicher Aenderung (affectedRefs nicht leer).
    // Idempotente No-Op-PUTs (Ziel-Menge == aktueller Stand, inkl. Creator-Schutz-No-Ops) duerfen
    // weder Leser laden noch bumpen noch Invalidierungen senden - sonst vermeidbare DB-Last,
    // Push-Traffic und Client-Snapshot-Reloads (analog TaskCommandService.patch 'changed'-Guard).
    // Bei echter Aenderung (Intake #166): participantSummaries und die Treffer der Archivsuche
    // (Namen aktiver Teilnehmer) aendern sich fuer JEDEN Leser - deshalb Bump und Signal fuer die
    // Vereinigung aus geaenderten Refs (affectedRefs) und allen vorab gelesenen Lesern (aktive
    // States und ausgetretene Archivleser), dieselbe Menge wie beim Entfernen.
    // Das ist eine bewusste fachliche Entscheidung zu Intake #166, einheitlich mit Austritt,
    // Aendern und Entfernen. Mehrlast: je Aenderung ein Inbox-Neuladen fuer jeden Leser der
    // Aufgabe, auch bei offenen Aufgaben.
    if (!affectedSteps.isEmpty()) {
      // Whole-Branch-Re-Gate P2 #3: Nebenlaeufige PUT-Set-Ersetzungen serialisieren. Zwei parallele
      // Ersetzungen ab demselben Ist-Stand ({creator} -> {creator,A} bzw. {creator,B}) koennten
      // sonst
      // beide committen und die Ziel-Menge still zu {creator,A,B} mergen (PUT-Set-Semantik
      // verletzt).
      // Ein optimistischer Lock auf die Aufgabe (VERSION-Bump via save) laesst genau eine
      // Transaktion
      // gewinnen; die verlierende bricht mit BusinessRuleException (409) ab (0 betroffene Zeilen
      // beim
      // versionierten UPDATE) und der Client wiederholt den PUT gegen frischen Stand. Nur bei
      // tatsaechlicher Aenderung (affectedRefs nicht leer) - ein No-Op-PUT bumpt die Version nicht.
      //
      // Intake #156/#167: die Leser fuer Bump und Signal sind VOR der ersten Schreibung gelesen
      // (oben). Eine Lesung unter dem TASK-Lock wartete auf eine uncommittete State-Zeile, die
      // createComment beim Aufnehmen einer erwaehnten Person schreibt (Deadlock), eine Lesung nach
      // den eigenen Schreibungen auf die eines parallelen PUT, Austritts oder Hinzufuegens.
      // Fremde Assignees (Teil 2) werden in ihrer Firma X gebumpt und signalisiert, abgewaehlte
      // nur bei laufender Beziehung; Leser und geaenderte Personen in EINER Map je Mandant.
      for (final AssigneeStep step : affectedSteps) {
        if (step.firm() == tenantId
            || step.add()
            || statesByRef.containsKey(new Recipient(step.firm(), step.ref()))) {
          addReader(readers, step.firm(), step.ref());
        }
      }

      taskRepository.save(task);

      // Codex #6: Generation-Bump ERST NACH dem TASK-save - einheitliche Save-dann-Bump-Ordnung
      // ueber alle Pfade. Ueber den zentralen Helfer in SORTIERTER Reihenfolge (keine
      // ueberkreuzte Generation-Lock-Order). Bump und Signal fuer dieselbe Menge (Intake #166).
      // Genau ein Aufruf je Transaktion (Lock-Reihenfolge ueber Mandanten, PersonalScope).
      personalScope.bumpAndSignal(readers);
    }
  }

  /**
   * Entfernt eine Person aus einer Aufgabe (Intake #145, {@code DELETE
   * /api/v1/tasks/{id}/participants/{userId}}).
   *
   * <p>Ablauf (Reihenfolge ist Vertrag):
   *
   * <ol>
   *   <li>Aufgabe tenant-scoped laden ({@link #requireOwnerTask}), dann WRITE-Member-Guard des
   *       Akteurs: fremd, unbekannt oder kein aktives Mitglied ergibt die neutrale 404, vor jeder
   *       weiteren Pruefung. Ist der Akteur nur fremder Teilnehmer der Aufgabe eines anderen
   *       Mandanten, folgt 403 (nur die Eigentuemerseite entfernt, Intake #153, Thema 5).
   *   <li>Sich selbst entfernen ist 400 mit Hinweis auf {@code POST /api/v1/tasks/{id}/exit}; der
   *       eigene Austritt hat dort seine eigenen Regeln (Ersteller, Uebergabe).
   *   <li>Rechtegrenze: entfernen duerfen nur der Ersteller und aktive Assignees der Aufgabe. Ein
   *       anderes WRITE-Mitglied bekommt 403 ohne Mutation; das ist kein Existenz-Leck, weil der
   *       Akteur bestaetigtes Mitglied ist (Muster der Handover-Rechtegrenze in {@link #exit}). Das
   *       grobe Recht TASK_WRITE prueft der Controller.
   *   <li>Ziel lesen (aktive PERSON-Zeile des Task-Mandanten, Austritt beliebig): keine Zeile
   *       (unbekannte Person, nie beteiligt, deaktivierte Zeile) oder schon ausgetreten ergibt
   *       idempotent 204 ohne Aenderung, ohne Benachrichtigung und ohne Signal. Der Ersteller ist
   *       dauerhaftes Mitglied und nicht entfernbar (409).
   *   <li>Fremder Pfad (Intake #153, Thema 5): hat die Person keine mandantengleiche Zeile, aber
   *       fremde PERSON-Zeilen (Nutzer einer betreuten Firma), entfernt {@link
   *       #removeForeignParticipant} diese Zeilen: Zuweisung weg, Austritt UNSUBSCRIBED,
   *       Verlaufseintrag mit dem Namen aus ihrer Firma. Bei laufender Beziehung (Teil 2) wird ihr
   *       UserState in ihrer Firma X abgemeldet und sie dort benachrichtigt und gebumpt; bei
   *       beendeter Beziehung bleibt es bei Zeile und Verlauf (keine persoenliche Schreibung, kein
   *       Bump). Die folgenden Schritte gelten dann nicht.
   *   <li>Restliche Reads, alle VOR der ersten Schreibung (Review #145 Runde 2): State-Zeile der
   *       entfernten Person, Namen-Snapshot fuer die Historie und die Leser fuer Bump und Signal
   *       ({@link #collectRemovalReaders}: die entfernte Person, alle aktiven Leser und alle
   *       ausgetretenen Archivleser der Aufgabe). Nach der ersten Schreibung liest der Pfad keine
   *       Teilnehmer-, State- oder Benutzerzeile mehr; so kann eine parallele Entfernung einer
   *       anderen Person nicht ueberkreuz warten (Deadlock 1205 unter sperrendem READ COMMITTED).
   *   <li>Wirkung wie das Weglassen eines Nicht-Erstellers in {@link #updateAssignees} (seit Intake
   *       #164 identisch): ein entfernter Assignee verliert seine Zuweisung (ASSIGNEE_FLAG=false),
   *       dann derselbe Austrittskern ({@link #saveUnsubscribedParticipant}, {@link
   *       #unsubscribeState}: EXIT_KIND=UNSUBSCRIBED, EXIT_AT, UNSUBSCRIBED_AT im UserState), hier
   *       mit vorab gelesenem State. Die Zeile bleibt ACTIVE, damit der READ-Guard das
   *       Archiv-Detail weiter zulaesst. Keine neue Austrittsart.
   *   <li>Historieneintrag mit Namen-Snapshot der entfernten Person, dann REMOVED-Benachrichtigung
   *       an sie (nie an den Akteur; der Selbstfall ist oben schon 400). REMOVED ist von der
   *       Stummschaltung ausgenommen (Begruendung in {@code NotificationMuteFilter}), daher keine
   *       Filter-Lesung.
   *   <li>Versionierter TASK-save: der VERSION-Bump serialisiert gegen parallele PUT/exit/Entfernen
   *       (Verlierer 409, voller Rollback). Danach Generation-Bump (sortiert) und after-commit
   *       Signal fuer die vorab gelesene Menge. LAST_ACTIVITY_AT bleibt wie beim PUT unveraendert,
   *       die Keyset-Position der Aufgabe verschiebt sich nicht.
   * </ol>
   *
   * @param taskExternalId externe UUID der Aufgabe
   * @param participantRef UUID der zu entfernenden Person
   * @throws EntityNotFoundException Aufgabe unbekannt, fremd, deaktiviert oder Akteur kein aktives
   *     WRITE-Mitglied (404, neutral)
   * @throws EntityValidationException der Akteur will sich selbst entfernen (400)
   * @throws PermissionDeniedException der Akteur ist weder Ersteller noch aktiver Assignee, oder er
   *     ist nur fremder Teilnehmer der Aufgabe (403)
   * @throws BusinessRuleException Ziel ist der Ersteller, nebenlaeufiger Versionskonflikt oder
   *     Sequenzkonflikt beim Anlegen von Historieneintrag oder Benachrichtigung (409)
   */
  @Transactional
  public void removeParticipant(final UUID taskExternalId, final UUID participantRef) {
    removeParticipant(taskExternalId, participantRef, null);
  }

  /**
   * Entfernt eine Person aus einer Aufgabe, optional nur ihre Zeile einer Firma ({@code firmId},
   * Thema {@code tm-group-participants}). Ohne {@code firmId} genau wie {@link
   * #removeParticipant(UUID, UUID)}: zuerst die Zeile im Mandanten der Aufgabe, nur ohne sie alle
   * fremden Zeilen der Person.
   *
   * <p>Mit {@code firmId} gelten Guard, Selbst- und Rechtepruefung unveraendert; danach wird die
   * Firmen-UUID auf die interne Firmen-ID abgebildet ({@link
   * FirmReadRepository#findTenantIdByUuidAnyStatus} unter {@code runAsSystem}, auch fuer eine
   * deaktivierte Firma, die das Detail als {@code firmId} nennt):
   *
   * <ul>
   *   <li>Unbekannte Firma oder keine Zeile der Person aus dieser Firma: wie nicht beteiligt,
   *       idempotent 204 ohne Aenderung.
   *   <li>Firma ist der Mandant der Aufgabe: nur die eigene Zeile (Pfad wie ohne {@code firmId});
   *       fehlt sie, kein Ausweich auf fremde Zeilen.
   *   <li>Fremde Firma: nur deren Zeile ueber {@link #removeForeignParticipant}; Zeile des
   *       Eigentuemers und Zeilen anderer Firmen bleiben. State und REMOVED der Person nur in
   *       dieser Firma (bei laufender Beziehung). Gebumpt werden wie bei jeder
   *       Mitgliedschaftsaenderung alle Leser der Aufgabe (Intake #166), also auch die Person in
   *       ihren uebrigen Firmen und im Mandanten der Aufgabe.
   * </ul>
   *
   * <p>So ist eine Person mit Zeilen mehrerer Firmen (im Konzern haeufig) je Firma entfernbar, auch
   * wenn sie zusaetzlich eine Zeile im Mandanten der Aufgabe hat.
   *
   * @param taskExternalId externe UUID der Aufgabe
   * @param participantRef UUID der zu entfernenden Person
   * @param firmId externe UUID der Firma, deren Zeile entfernt wird; {@code null} = bisheriges
   *     Verhalten
   * @throws EntityNotFoundException Aufgabe unbekannt, fremd, deaktiviert oder Akteur kein aktives
   *     WRITE-Mitglied (404, neutral)
   * @throws EntityValidationException der Akteur will sich selbst entfernen (400)
   * @throws PermissionDeniedException der Akteur ist weder Ersteller noch aktiver Assignee, oder er
   *     ist nur fremder Teilnehmer der Aufgabe (403)
   * @throws BusinessRuleException Ziel ist der Ersteller, nebenlaeufiger Versionskonflikt oder
   *     Sequenzkonflikt beim Anlegen von Historieneintrag oder Benachrichtigung (409)
   */
  @Transactional
  public void removeParticipant(
      final UUID taskExternalId, final UUID participantRef, final UUID firmId) {
    final CurrentActor actor = CurrentActor.require(userAccessor);
    final long tenantId = actor.tenant().id();
    final UUID actorRef = actor.user().id();

    final Task task = requireOwnerTask(taskExternalId, tenantId, actorRef);
    final Long taskId = task.getId();

    // Guard GANZ VORNE (vor Selbst-, Rechte- und Zielpruefung): kein Existenz-Leck ueber
    // 400/403/409.
    membershipGuard.requireWriteMember(taskId, actorRef, tenantId);

    if (participantRef.equals(actorRef)) {
      throw new EntityValidationException(SELF_REMOVE_MESSAGE);
    }

    // Rechtegrenze: nur Ersteller und aktive Assignees. Der Guard hat die aktive, nicht
    // ausgetretene PERSON-Zeile des Akteurs bereits bestaetigt.
    final List<TaskParticipant> actorRows =
        participantQueryRepository.findByTaskIdAndParticipantRef(taskId, actorRef);
    final boolean mayRemove =
        !actorRows.isEmpty()
            && actorRows.get(0).getExitKind() == null
            && (actorRows.get(0).isCreatorFlag() || actorRows.get(0).isAssigneeFlag());
    if (!mayRemove) {
      throw new PermissionDeniedException(
          "Ersteller oder aktiver Assignee der Aufgabe", REMOVE_ROLE_MESSAGE);
    }

    // tm-group-participants: mit firmId nur die Zeile genau dieser Firma.
    final Long firmTenantId;
    if (firmId == null) {
      firmTenantId = null;
    } else {
      final Optional<Long> resolved =
          TenantContextHolder.runAsSystem(
              () -> firmReadRepository.findTenantIdByUuidAnyStatus(firmId));
      if (resolved.isEmpty()) {
        log.debug(
            "AssigneeService.removeParticipant: Firma {} ist unbekannt - Person {} bleibt an der"
                + " Aufgabe {} idempotent ohne Aenderung.",
            firmId,
            participantRef,
            taskExternalId);
        return;
      }
      firmTenantId = resolved.get();
    }
    if (firmTenantId != null && firmTenantId != tenantId) {
      // Fremde Firma: nur deren Zeile; die Zeile des Eigentuemers und andere Firmen bleiben.
      final List<TaskParticipant> firmRows =
          participantQueryRepository
              .findForeignByTaskIdAndParticipantRef(taskId, participantRef)
              .stream()
              .filter(p -> Objects.equals(p.getParticipantTenantId(), firmTenantId))
              .toList();
      if (firmRows.isEmpty()) {
        log.debug(
            "AssigneeService.removeParticipant: Person {} ist aus Firma {} nicht an der Aufgabe {}"
                + " beteiligt - idempotent ohne Aenderung.",
            participantRef,
            firmId,
            taskExternalId);
        return;
      }
      removeForeignParticipant(task, taskExternalId, participantRef, actorRef, tenantId, firmRows);
      return;
    }

    final List<TaskParticipant> rows =
        participantQueryRepository.findByTaskIdAndParticipantRef(taskId, participantRef);
    if (rows.isEmpty()) {
      // Intake #153, Thema 5: ohne mandantengleiche Zeile ggf. fremder Teilnehmer. Mit firmId des
      // Eigentuemers gibt es keinen Ausweich auf fremde Zeilen.
      final List<TaskParticipant> foreignRows =
          firmTenantId != null
              ? List.of()
              : participantQueryRepository.findForeignByTaskIdAndParticipantRef(
                  taskId, participantRef);
      if (!foreignRows.isEmpty()) {
        removeForeignParticipant(
            task, taskExternalId, participantRef, actorRef, tenantId, foreignRows);
        return;
      }
      log.debug(
          "AssigneeService.removeParticipant: Person {} ist kein Teilnehmer der Aufgabe {}"
              + " - idempotent ohne Aenderung.",
          participantRef,
          taskExternalId);
      return;
    }
    final TaskParticipant target = rows.get(0);
    if (target.isCreatorFlag()) {
      throw new BusinessRuleException(REMOVE_CREATOR_MESSAGE);
    }
    if (target.getExitKind() != null) {
      log.debug(
          "AssigneeService.removeParticipant: Person {} ist aus der Aufgabe {} bereits"
              + " ausgetreten - idempotent ohne Aenderung.",
          participantRef,
          taskExternalId);
      return;
    }

    // Review #145 Runde 2: ALLE Reads stehen vor der ersten Schreibung (Lock-Reihenfolge, Karte
    // participants-actions). Zwei gleichzeitige Entfernungen verschiedener Personen derselben
    // Aufgabe schreiben je ihre eigene Teilnehmer- und State-Zeile; laege eine Lesung ueber alle
    // States oder Teilnehmer der Aufgabe hinter der eigenen Schreibung, wartete unter sperrendem
    // READ COMMITTED jede auf die X-gesperrte Zeile der anderen (Deadlock 1205), bevor der
    // TASK-Versionskonflikt greift. So wartet hoechstens eine Lesung auf eine fremde Schreibung,
    // ohne selbst Schreibsperren zu halten.
    // (a) State-Zeile der entfernten Person (vorher erst nach dem Speichern der Teilnehmerzeile).
    final List<TaskUserState> targetStates =
        userStateQueryRepository.findByTaskIdAndUserRef(taskId, participantRef);
    // (b) Namen-Snapshot fuer die Historie (Benutzerstamm, keine Mitgliedschaftszeile).
    final Map<UUID, String> names = resolveNames(Set.of(participantRef), actorRef);
    // (c) Leser fuer Bump und Signal; die entfernte Person ist ausdruecklich in der Menge.
    final Map<Long, Set<UUID>> affected = collectRemovalReaders(taskId, tenantId, participantRef);

    // Test-Seam: Synchronisation der Nebenlaeufigkeits-ITs NACH allen Reads und VOR der ersten
    // Schreibung (zu diesem Zeitpunkt haelt die Transaktion keine Schreibsperren). Produktiv No-Op.
    onBeforeRemoveMutationForTest(taskId, participantRef);

    // Ab hier nur noch Schreibungen: Teilnehmer, State, Historie, Benachrichtigung, Aufgabe. Die
    // Benachrichtigung liest nur noch Katalog-Codes (Cache des DictionaryCodeResolver, sonst die
    // Katalogtabelle, die kein Pfad schreibt); die Sequenz-Vergabe laeuft in eigener Transaktion.
    final boolean wasAssignee = target.isAssigneeFlag();
    target.setAssigneeFlag(false);
    saveUnsubscribedParticipant(target);
    unsubscribeState(targetStates);

    taskHistoryService.record(
        taskId,
        tenantId,
        actorRef,
        "hat einen Beteiligten entfernt",
        names.getOrDefault(participantRef, participantRef.toString()));

    notificationService.emit(
        participantRef,
        taskId,
        NotificationTypeCodes.REMOVED,
        NotificationSeverityCodes.INFO,
        "Du wurdest aus der Aufgabe entfernt.",
        task.getTitle(),
        actorRef);

    // Versionierter TASK-save serialisiert gegen parallele PUT/exit/Entfernen (Verlierer 409,
    // voller
    // Rollback). Danach Bump und Signal fuer die oben gelesene Menge.
    taskRepository.save(task);

    personalScope.bumpAndSignal(affected);

    log.info(
        "AssigneeService.removeParticipant: Person {} aus Aufgabe {} (id={}) entfernt"
            + " (EXIT_KIND=UNSUBSCRIBED, vorher Assignee={}) von Akteur {} in Mandant {}.",
        participantRef,
        taskExternalId,
        taskId,
        wasAssignee,
        actorRef,
        tenantId);
  }

  /**
   * Entfernt einen fremden Teilnehmer (Nutzer einer betreuten Firma, Intake #153, Thema 5) aus
   * einer Aufgabe; Teil von {@link #removeParticipant(UUID, UUID, UUID)}, ohne {@code firmId} mit
   * allen fremden Zeilen, wenn die Person keine mandantengleiche Zeile hat, mit fremder {@code
   * firmId} nur mit der Zeile dieser Firma (Thema {@code tm-group-participants}).
   *
   * <p>Wirkung wie bei einer mandantengleichen Person: jede nicht ausgetretene fremde Zeile
   * verliert die Zuweisung ({@code ASSIGNEE_FLAG=false}) und tritt mit {@code
   * EXIT_KIND=UNSUBSCRIBED} aus ({@link #saveUnsubscribedParticipant}), dazu ein Verlaufseintrag
   * mit dem Namen aus dem Benutzerstamm der Firma. Teil 2: je Firma X mit laufender Beziehung wird
   * der State der Person in X abgemeldet, REMOVED in X erzeugt und die Person in X gebumpt und
   * signalisiert; bei beendeter Beziehung nichts davon. Die Leser der Aufgabe (eigene und fremde)
   * werden in einem Aufruf gebumpt. Sind alle Zeilen schon ausgetreten: idempotent ohne Aenderung.
   * Alle Reads stehen vor der ersten Schreibung.
   *
   * @param task die Aufgabe (Eigentuemerseite, schon geprueft)
   * @param taskExternalId externe UUID der Aufgabe
   * @param participantRef UUID der zu entfernenden Person
   * @param actorRef UUID des Akteurs
   * @param tenantId Mandant der Aufgabe
   * @param foreignRows die aktiven fremden PERSON-Zeilen der Person (nicht leer)
   * @throws BusinessRuleException eine Zeile traegt das Ersteller-Flag (409) oder nebenlaeufiger
   *     Versionskonflikt
   */
  private void removeForeignParticipant(
      final Task task,
      final UUID taskExternalId,
      final UUID participantRef,
      final UUID actorRef,
      final long tenantId,
      final List<TaskParticipant> foreignRows) {
    final Long taskId = task.getId();
    if (foreignRows.stream().anyMatch(TaskParticipant::isCreatorFlag)) {
      throw new BusinessRuleException(REMOVE_CREATOR_MESSAGE);
    }
    final List<TaskParticipant> targets =
        foreignRows.stream().filter(p -> p.getExitKind() == null).toList();
    if (targets.isEmpty()) {
      log.debug(
          "AssigneeService.removeParticipant: fremder Teilnehmer {} ist aus der Aufgabe {} bereits"
              + " ausgetreten - idempotent ohne Aenderung.",
          participantRef,
          taskExternalId);
      return;
    }

    // Reads vor der ersten Schreibung (Review #145 Runde 2): Name aus der Firma, Leser der Aufgabe.
    final Recipient namePair =
        new Recipient(targets.get(0).getParticipantTenantId(), participantRef);
    final Map<Recipient, String> names = resolveForeignRowNames(List.of(targets.get(0)));
    final Map<Long, Set<UUID>> readers = collectReadersByTenant(taskId, tenantId);
    // Teil 2: State der Person je Firma X, nur bei laufender Beziehung (sonst fail-closed nichts).
    final Map<Long, List<TaskUserState>> statesByFirm = new TreeMap<>();
    for (final TaskParticipant target : targets) {
      final long firm = target.getParticipantTenantId();
      if (firm != tenantId && relationActive(tenantId, firm)) {
        statesByFirm.put(firm, readStates(taskId, participantRef, tenantId, firm));
      }
    }

    onBeforeRemoveMutationForTest(taskId, participantRef);

    for (final TaskParticipant target : targets) {
      target.setAssigneeFlag(false);
      saveUnsubscribedParticipant(target);
      final long firm = target.getParticipantTenantId();
      if (statesByFirm.containsKey(firm)) {
        unsubscribeStateIn(firm, statesByFirm.get(firm));
      }
    }
    taskHistoryService.record(
        taskId, tenantId, actorRef, "hat einen Beteiligten entfernt", pairDetail(namePair, names));

    // REMOVED in jeder Firma X mit laufender Beziehung, Mandanten aufsteigend.
    for (final long firm : statesByFirm.keySet()) {
      personalScope.emit(
          firm,
          participantRef,
          taskId,
          NotificationTypeCodes.REMOVED,
          NotificationSeverityCodes.INFO,
          "Du wurdest aus der Aufgabe entfernt.",
          task.getTitle(),
          actorRef);
    }

    taskRepository.save(task);

    for (final long firm : statesByFirm.keySet()) {
      addReader(readers, firm, participantRef);
    }
    personalScope.bumpAndSignal(readers);

    log.info(
        "AssigneeService.removeParticipant: fremder Teilnehmer {} aus Aufgabe {} (id={}) entfernt"
            + " (EXIT_KIND=UNSUBSCRIBED, {} Zeile(n)) von Akteur {} in Mandant {}.",
        participantRef,
        taskExternalId,
        taskId,
        targets.size(),
        actorRef,
        tenantId);
  }

  /**
   * Ermittelt die Leser, deren Inbox-Sicht durch das Entfernen einer Person ({@link
   * #removeParticipant(UUID, UUID, UUID)}) veraltet: genau sie bekommen den Generation-Bump und das
   * Signal nach Commit.
   *
   * <p>Die Menge ist die Vereinigung aus
   *
   * <ul>
   *   <li><b>der entfernten Person</b>: die Aufgabe verlaesst ihre aktive Inbox und erscheint im
   *       Archiv "verlassen". Gelesen wird vor dem Austritt; ob sie dabei als aktiver Leser
   *       erscheint, haengt an ihrem State (fehlt er, fehlt sie). Sie wird deshalb immer
   *       ausdruecklich aufgenommen;
   *   <li><b>allen aktiven Lesern</b> ({@link
   *       TaskUserStateQueryRepository#findActiveUserRefsByTaskId}, States ohne {@code
   *       UNSUBSCRIBED_AT}): die Archivsuche trifft auch den Anzeigenamen aktiver PERSON-Teilnehmer
   *       ({@code TaskKeysetQueryRepository#findArchiveSearchPage}); mit dem Austritt faellt der
   *       Name der entfernten Person aus dem Treffer-Praedikat, und die Treffer jedes Lesers, der
   *       die Aufgabe im Archiv sieht (erledigte oder abgebrochene Aufgabe mit aktivem State),
   *       aendern sich. Ein alter Suchcursor lieferte sonst weiter 200 statt 410. Die
   *       Teilnehmer-Zusammenfassungen aendern sich fuer jeden aktiven Leser ohnehin. Bei einer
   *       offenen Aufgabe sieht ein aktiver Leser sie nicht im Archiv; der Bump kostet dort nur ein
   *       Neuladen und haelt die Menge einheitlich mit {@link #exit} und dem Patch;
   *   <li><b>allen ausgetretenen Archivlesern</b> ({@link
   *       TaskParticipantQueryRepository#findArchiveReadersByTaskId}, aktive PERSON-Zeile mit
   *       {@code EXIT_KIND} oder abgemeldetem State): sie sehen die Aufgabe im Archiv "verlassen"
   *       und in dessen Suche, ihre Treffer aendern sich aus demselben Grund. Sie fehlen in der
   *       State-Lesung (abgemeldet) und bekamen bisher weder Bump noch Signal. Die entfernte Person
   *       ist beim Lesen noch nicht ausgetreten und steht nur ueber die ausdrueckliche Aufnahme in
   *       der Menge.
   * </ul>
   *
   * <p>Nicht betroffen sind Personen ohne aktive PERSON-Zeile (kein READ-Mitglied) und aktive
   * Mitglieder ohne State: sie sehen die Aufgabe weder in der aktiven Inbox noch im Archiv.
   *
   * <p>Die Lesung steht VOR jeder Schreibung dieser Transaktion (Review #145 Runde 2). Da die
   * Transaktion nur die Zeilen der entfernten Person aendert und diese ausdruecklich aufgenommen
   * wird, ergibt die Lesung vor dem Austritt dieselbe Menge wie danach. Eine Lesung nach der
   * eigenen Schreibung wartete bei einer parallelen Entfernung einer anderen Person auf deren
   * X-gesperrte Zeile, waehrend diese auf die eigene wartet (Deadlock 1205). Den sortierten Bump
   * uebernimmt {@link InboxGenerationService#bumpSorted}.
   *
   * @param taskId interne Aufgaben-ID
   * @param tenantId Mandant der Aufgabe
   * @param removedRef UUID der entfernten Person
   * @return die zu bumpenden und zu signalisierenden Benutzer je Mandant (eigene und fremde Leser,
   *     {@link #collectReadersByTenant}); enthaelt {@code removedRef} im Mandanten der Aufgabe
   */
  private Map<Long, Set<UUID>> collectRemovalReaders(
      final Long taskId, final long tenantId, final UUID removedRef) {
    final Map<Long, Set<UUID>> readers = collectReadersByTenant(taskId, tenantId);
    addReader(readers, tenantId, removedRef);
    return readers;
  }

  /**
   * Alle Leser einer Aufgabe, deren Inbox- oder Archivsicht sich mit einer Mitgliedschafts-
   * aenderung aendert (Intake #145/#166): alle aktiven Leser ({@link
   * TaskUserStateQueryRepository#findActiveUserRefsByTaskId}) und alle ausgetretenen Archivleser
   * ({@link TaskParticipantQueryRepository#findArchiveReadersByTaskId}). Begruendung je Teilmenge
   * bei {@link #collectRemovalReaders}. Genutzt von {@link #updateAssignees}, {@link
   * #addParticipants}, {@link #exit} und {@link #removeParticipant(UUID, UUID, UUID)}; die Aufrufer
   * ergaenzen die geaenderten Personen selbst.
   *
   * <p>Dass jede Mitgliedschaftsaenderung ALLE diese Leser bumpt und signalisiert, ist eine
   * bewusste fachliche Entscheidung zu Intake #166, einheitlich mit Austritt, Aendern und
   * Entfernen. Mehrlast: je Aenderung ein Inbox-Neuladen fuer jeden Leser der Aufgabe, auch bei
   * offenen Aufgaben, die kein Leser im Archiv sieht.
   *
   * <p>Muss VOR der ersten Teilnehmer-, State-, Historien- oder Benachrichtigungs-Schreibung der
   * Transaktion laufen (Intake #167): danach wartete die Lesung unter sperrendem READ COMMITTED auf
   * die X-gesperrten Zeilen eines parallelen Aufrufs fuer eine andere Person derselben Aufgabe,
   * waehrend dieser auf die eigenen wartet (Deadlock 1205).
   *
   * @param taskId interne Aufgaben-ID
   * @return veraenderliche Menge der Leser (kann leer sein)
   */
  private Set<UUID> collectTaskReaders(final Long taskId) {
    final Set<UUID> readers = new HashSet<>();
    userStateQueryRepository.findActiveUserRefsByTaskId(taskId).stream()
        .map(TaskUserState::getUserRef)
        .forEach(readers::add);
    participantQueryRepository.findArchiveReadersByTaskId(taskId).stream()
        .map(TaskParticipant::getParticipantRef)
        .forEach(readers::add);
    return readers;
  }

  /**
   * Leser je Mandant (Intake #153, Thema 5 Teil 2): die Leser des Mandanten der Aufgabe ({@link
   * #collectTaskReaders}) und die fremden Leser je Firma X mit laufender Beziehung ({@link
   * ForeignRecipientReader#readers}; beendete Beziehungen fallen dort heraus). Gleiche Regel wie
   * {@link #collectTaskReaders}: Lesung vor der ersten Schreibung der Transaktion.
   *
   * @param taskId interne Aufgaben-ID
   * @param tenantId Mandant D der Aufgabe
   * @return veraenderliche Leser je Mandant, Mandanten aufsteigend (Eingabe fuer {@link
   *     PersonalScope#bumpAndSignal})
   */
  private Map<Long, Set<UUID>> collectReadersByTenant(final Long taskId, final long tenantId) {
    final Map<Long, Set<UUID>> readers = new TreeMap<>();
    readers.put(tenantId, collectTaskReaders(taskId));
    foreignRecipientReader
        .readers(taskId, tenantId)
        .forEach((firm, refs) -> readers.computeIfAbsent(firm, f -> new HashSet<>()).addAll(refs));
    return readers;
  }

  /**
   * Nimmt eine Person in die Leser-Map ihres Mandanten auf.
   *
   * @param readers Leser je Mandant
   * @param tenantId Mandant der Person
   * @param ref UUID der Person
   */
  private static void addReader(
      final Map<Long, Set<UUID>> readers, final long tenantId, final UUID ref) {
    readers.computeIfAbsent(tenantId, t -> new HashSet<>()).add(ref);
  }

  /**
   * Liest den State einer Person in ihrem Mandanten (Intake #153, Thema 5 Teil 2): im Mandanten der
   * Aufgabe direkt, in einer fremden Firma X unter {@link PersonalScope#inTenantOf}.
   *
   * @param taskId interne Aufgaben-ID
   * @param ref UUID der Person
   * @param tenantId Mandant D der Aufgabe
   * @param firmTenantId Mandant der Person (D oder X)
   * @return die State-Zeilen der Person (leer, wenn sie keinen State hat)
   */
  private List<TaskUserState> readStates(
      final Long taskId, final UUID ref, final long tenantId, final long firmTenantId) {
    if (firmTenantId == tenantId) {
      return userStateQueryRepository.findByTaskIdAndUserRef(taskId, ref);
    }
    return personalScope.inTenantOf(
        firmTenantId, () -> userStateQueryRepository.findByTaskIdAndUserRef(taskId, ref));
  }

  /**
   * Austrittskern Teil 2 ({@link #unsubscribeState}) in der Firma X einer fremden Person (Intake
   * #153, Thema 5 Teil 2). Ohne vorab gelesenen State (beendete Beziehung) geschieht nichts.
   *
   * @param firmTenantId Mandant X der Person
   * @param states vorab in X gelesene State-Zeilen oder {@code null}
   */
  private void unsubscribeStateIn(final long firmTenantId, final List<TaskUserState> states) {
    if (states == null || states.isEmpty()) {
      return;
    }
    personalScope.inTenantOf(firmTenantId, () -> unsubscribeState(states));
  }

  /**
   * Laeuft die Beziehung zwischen Aufgaben-Mandant und Firma jetzt (Intake #153, Thema 5 Teil 2)?
   * Einzige Quelle ist {@link ForeignParticipantPolicy#currentReason} (Stand jetzt, nicht zum
   * Zeitpunkt der Aufnahme). Beendet oder nie bestanden: keine persoenliche Schreibung in X, keine
   * Benachrichtigung, kein Bump (fail-closed).
   *
   * @param tenantId Mandant D der Aufgabe
   * @param firmTenantId Firma X der Person
   * @return {@code true} bei laufender Beziehung
   */
  private boolean relationActive(final long tenantId, final long firmTenantId) {
    return foreignParticipantPolicy.currentReason(tenantId, firmTenantId).isPresent();
  }

  /**
   * Geplante Benachrichtigung an eine fremde Person (Intake #153, Thema 5 Teil 2).
   *
   * @param tenantId Mandant X der Person
   * @param ref UUID der Person
   * @param typeCode Typ-CODE
   * @param text Anzeigetext
   */
  private record ForeignEmit(long tenantId, UUID ref, String typeCode, String text) {}

  /**
   * Erzeugt die gesammelten fremden Benachrichtigungen in der Firma des Empfaengers, sortiert nach
   * (Mandant, Person): eine feste Mandantenfolge nach den eigenen Benachrichtigungen haelt die
   * Sequenz-Vergabe frei von Zyklen D/X (Bauplan A4).
   *
   * @param emits gesammelte Benachrichtigungen
   * @param taskId interne Aufgaben-ID
   * @param preview Vorschau (Aufgabentitel)
   * @param actorRef UUID des Akteurs
   */
  private void emitForeign(
      final List<ForeignEmit> emits, final Long taskId, final String preview, final UUID actorRef) {
    emits.stream()
        .sorted(Comparator.comparingLong(ForeignEmit::tenantId).thenComparing(ForeignEmit::ref))
        .forEach(
            e ->
                personalScope.emit(
                    e.tenantId(),
                    e.ref(),
                    taskId,
                    e.typeCode(),
                    NotificationSeverityCodes.INFO,
                    e.text(),
                    preview,
                    actorRef));
  }

  /**
   * Austrittskern, Teil 1 (Intake #145): setzt {@code EXIT_KIND=UNSUBSCRIBED} und {@code EXIT_AT}
   * und speichert die Teilnehmerzeile. Dieser Kern fasst die Rollenflags und {@code ENTITY_STATUS}
   * nicht an; die Zeile bleibt ACTIVE (Archivzugriff). Ein austretender Assignee verliert {@code
   * ASSIGNEE_FLAG}: der Aufrufer setzt es VOR dem Aufruf auf {@code false} (Entfernen #145,
   * Weglassen im PUT #164), damit es bei dieser einen Schreibung bleibt. Liest nichts.
   *
   * @param participant die aktive, nicht ausgetretene Teilnehmerzeile eines Nicht-Erstellers
   */
  private void saveUnsubscribedParticipant(final TaskParticipant participant) {
    participant.setExitKind(ExitKind.UNSUBSCRIBED);
    participant.setExitAt(LocalDateTime.now());
    participantQueryRepository.save(participant);
  }

  /**
   * Austrittskern, Teil 2 (Intake #145): setzt im aktiven UserState der Person {@code
   * UNSUBSCRIBED_AT} und speichert ihn; fehlt er, bleibt es bei der Teilnehmerzeile. Liest nichts,
   * die State-Zeile kommt vom Aufrufer.
   *
   * @param states Ergebnis von {@link TaskUserStateQueryRepository#findByTaskIdAndUserRef} fuer die
   *     austretende Person (leer, wenn sie keinen State hat)
   */
  private void unsubscribeState(final List<TaskUserState> states) {
    if (!states.isEmpty()) {
      final TaskUserState state = states.get(0);
      state.setUnsubscribedAt(LocalDateTime.now());
      userStateQueryRepository.save(state);
    }
  }

  /**
   * Fuegt Benutzer additiv und idempotent als <b>Teilnehmer</b> (PARTICIPANT_FLAG) zu einer Aufgabe
   * hinzu. Verleiht NIE die Assignee-Rolle (BE-6).
   *
   * <p>Ablauf:
   *
   * <ol>
   *   <li>Aufgabe tenant-scoped laden ({@link #requireOwnerTask}: 404-Masking bei fremder/fehlender
   *       UUID, 403 fuer einen fremden Teilnehmer der Aufgabe - nur die Eigentuemerseite nimmt
   *       auf).
   *   <li>Eingabe deduplizieren; leere Menge -> No-Op (keine DB-Mutation, kein Signal).
   *   <li>Mehrere Firmen je Person (Thema {@code tm-multi-firm-participation}): die Firmen einer
   *       Person sind die Vereinigung aus ihrem Eintrag in {@code participantFirms} und ihren
   *       Paaren in {@code participantMemberships}; ohne jede Firmenangabe gilt der Mandant der
   *       Aufgabe. Je Paar (Firma, Person) wird eine Beteiligung aufgenommen, mit Verlauf,
   *       PARTICIPANT-Benachrichtigung und Bump je Paar, geschrieben nach UUID, darin nach Firma.
   *       Der POST fuegt nur hinzu und waehlt nie ab: bestehende Beteiligungen ueber andere Firmen
   *       bleiben.
   *   <li>All-or-Nothing: alle verbleibenden Refs muessen aktive Benutzer DES Mandanten sein
   *       ({@code findActiveByUuids}) - sonst 400 VOR jeder Mutation.
   *   <li>Fremde Teilnehmer (Intake #153, Thema 5): eine Person mit Firmenfeld ({@code
   *       participantFirms}) einer anderen Firma muss eine bekannte Firma haben, die die
   *       Aufnahme-Regel ({@link ForeignParticipantPolicy#mayAdmit}, heute: Dienstleister oder
   *       gemeinsamer Konzern) zulaesst, und aktiver Benutzer dieser Firma sein, sonst 400 vor
   *       jeder Mutation. Ihre Zeile liegt im Mandanten der Aufgabe mit {@code
   *       PARTICIPANT_TENANT_ID} = Firma. Bei laufender Beziehung (Teil 2) bekommt sie UserState,
   *       PARTICIPANT-Benachrichtigung, Generation-Bump und Signal in ihrer Firma X, nie in D; bei
   *       beendeter Beziehung nur die Zeile.
   *   <li>Je Ref ({@link #admitParticipants}, gemeinsamer Kern mit dem Kommentar, Intake #156):
   *       Unique-Key-exakter Lookup (findet auch DEACTIVE-Zeilen): aktive Zeile -> SKIP
   *       (idempotent); ausgetretene oder inaktive (DEACTIVE) PERSON-Zeile -> als REINER Teilnehmer
   *       reaktivieren (ASSIGNEE_FLAG=false, ENTITY_STATUS=ACTIVE); TEAM-Zeile oder fremdes
   *       Basis-TENANT_ID -> 409 ohne Mutation; keine Zeile -> neu anlegen (reiner Teilnehmer).
   *   <li>Verlauf (Intake #180): je angelegter oder reaktivierter Person ein Eintrag {@link
   *       #HISTORY_PARTICIPANT_ADDED} (Akteur = handelnde Person, Detail = Name der Person aus dem
   *       Namen-Snapshot des Kerns); schon aktive Personen und Race-Verlierer bekommen keinen. Die
   *       Eintraege folgen NACH dem Seam {@link #onAfterMembershipWritesForTest} (Sync 2), wie im
   *       PUT: jede Verlaufszeile vergibt eine KSF-Sequenz mit optimistischer Sperre, schreiben
   *       zwei verzahnte Aufnahmen schon vor Sync 2 Verlauf, kollidiert die Vergabe
   *       (Sequenzkonflikt, {@code MembershipConcurrencyIT} ADD_PAIRS).
   *   <li>Vor der ersten Schreibung (Intake #167): die Leser fuer Bump und Signal lesen ({@link
   *       #collectTaskReaders}: aktive Leser und ausgetretene Archivleser).
   *   <li>Nebenlaeufigkeit (D8, Pfad A): gleich-Ref-Race wird in {@link
   *       #saveParticipantHandlingRace} idempotent aufgeloest.
   *   <li>Bei keiner tatsaechlichen Aenderung (alle schon aktiv, Race-Verliererin): Ende ohne
   *       Benachrichtigung, TASK-save, Bump und Signal (204).
   *   <li>PARTICIPANT-Benachrichtigung (Intake #147) an die neu angelegten/reaktivierten Refs, nie
   *       an den Akteur, nie an schon aktive Mitglieder und nie an den Verlierer eines
   *       gleich-Ref-Race (den meldet der Gewinner). Der Typ ist vom Mute ausgenommen ({@code
   *       NotificationMuteFilter}); das Hinzufuegen hebt einen Mute NICHT auf. Der Push folgt nach
   *       Commit ({@link NotificationService#emit}).
   *   <li>Versionierter TASK-save (Intake #167, nur VERSION, LAST_ACTIVITY_AT unveraendert): zwei
   *       gleichzeitige Aufnahmen verschiedener Personen serialisieren wie PUT, Austritt und
   *       Entfernen; die Verliererin bekommt 409 mit vollem Rollback.
   *   <li>Generation-Bump (sortiert) und nach Commit {@link InboxSignalService#invalidate} fuer die
   *       geaenderten Refs und alle vorab gelesenen Leser (Intake #166).
   * </ol>
   *
   * @param taskExternalId externe UUID der Aufgabe
   * @param input hinzuzufuegende Teilnehmer-UUIDs, optional mit Firmenfeld je Person
   * @throws EntityNotFoundException wenn Aufgabe nicht gefunden oder fremdem Mandant zugehoerig
   * @throws PermissionDeniedException der Akteur ist nur fremder Teilnehmer der Aufgabe (403)
   * @throws EntityValidationException wenn ein Ref kein aktiver Benutzer des Mandanten ist, die
   *     Firma unbekannt oder nicht zugelassen ist oder die Person kein aktiver Benutzer ihrer Firma
   * @throws BusinessRuleException (409) nebenlaeufiger Versionskonflikt der Aufgabe, TEAM-Zeile
   *     oder fremdes Basis-TENANT_ID einer vorhandenen Zeile; die Transaktion rollt vollstaendig
   *     zurueck
   */
  @Transactional
  public void addParticipants(final UUID taskExternalId, final ParticipantAddInput input) {
    final CurrentActor actor = CurrentActor.require(userAccessor);
    final long tenantId = actor.tenant().id();
    final UUID actorRef = actor.user().id();

    final Task task = requireOwnerTask(taskExternalId, tenantId, actorRef);
    final Long taskId = task.getId();

    // Privilege-Escalation-Schutz: WRITE-Member-Guard GANZ VORNE - direkt nach requireTask (Task-
    // Laden + Tenant/ENTITY_STATUS=ACTIVE), VOR der Dedup-/Zielvalidierung und jeder Mutation
    // (analog
    // exit(), Z. ~619). Ohne diesen Guard koennte ein Akteur mit breit gegrantetem TASK_WRITE, der
    // KEIN Member der Aufgabe ist, sich selbst/andere als Teilnehmer eintragen -> wuerde Member ->
    // Vollzugriff. Fehlende/ausgetretene Membership -> einheitlich neutrale 404 (kein
    // Existenz-Leak).
    membershipGuard.requireWriteMember(taskId, actorRef, tenantId);

    // Deduplizieren und vor den Participant-/UserState-Writes sortieren, damit parallele
    // Mehrfach-Ref-Adds dieselben DB-Zeilen in gleicher Reihenfolge sperren.
    // Leere Menge -> No-Op: kein findActiveByUuids (MSSQL IN () waere ein Syntaxfehler).
    final List<UUID> refs = new ArrayList<>(new LinkedHashSet<>(input.participantIds()));
    refs.sort(UUID::compareTo);
    if (refs.isEmpty()) {
      return;
    }

    // D3 All-or-Nothing: alle Refs muessen aktive Benutzer DES Mandanten sein - sonst 400, bevor
    // irgendetwas angelegt wird (keine orphan-/cross-tenant-Teilnehmer/-UserStates).
    // Intake #153, Thema 5: Personen mit Firmenfeld einer anderen Firma sind fremde Teilnehmer;
    // ihre Firma muss bekannt und per Aufnahme-Regel zugelassen sein, sie selbst aktive Benutzer
    // dieser Firma (Abfrage unter deren Mandant, Namen fuer den Verlauf daraus).
    // Thema tm-multi-firm-participation: je Person ein Paar je Firma (Vereinigung aus Eintrag in
    // participantFirms und Paaren in participantMemberships), ohne Firmenangabe der Mandant der
    // Aufgabe. Geschrieben wird nach UUID, darin nach Firma (PAIR_ORDER).
    final ForeignTargets foreign =
        resolveForeignTargets(
            requestedFirms(input.participantFirms(), input.participantMemberships()), tenantId);
    final List<Recipient> pairs = new ArrayList<>();
    for (final UUID ref : refs) {
      final Set<Long> firms = foreign.firmsOf(ref);
      if (firms.isEmpty()) {
        pairs.add(new Recipient(tenantId, ref));
      } else {
        firms.forEach(firm -> pairs.add(new Recipient(firm, ref)));
      }
    }
    pairs.sort(PAIR_ORDER);
    final List<UUID> ownRefs =
        pairs.stream().filter(pair -> pair.tenantId() == tenantId).map(Recipient::ref).toList();
    final Set<UUID> activeUserRefs =
        ownRefs.isEmpty()
            ? Set.of()
            : userReadRepository.findActiveByUuids(ownRefs).stream()
                .map(User::getUuid)
                .collect(Collectors.toSet());
    final Set<UUID> unknown =
        pairs.stream()
            .filter(
                pair ->
                    pair.tenantId() == tenantId
                        ? !activeUserRefs.contains(pair.ref())
                        : !foreign.names().containsKey(pair))
            .map(Recipient::ref)
            .collect(Collectors.toSet());
    if (!unknown.isEmpty()) {
      throw new EntityValidationException(UNKNOWN_PARTICIPANTS_MESSAGE + unknown);
    }

    // Intake #166/#167: Leser fuer Bump und Signal (aktive Leser und ausgetretene Archivleser) VOR
    // der ersten Schreibung lesen. Hinter den eigenen Schreibungen wartete die Lesung auf die
    // X-gesperrten Zeilen eines parallelen Aufrufs fuer eine andere Person (Deadlock 1205). Ob das
    // Hinzufuegen etwas aendert, zeigt erst der Kern; die Lesung laeuft deshalb auch bei einem
    // spaeteren No-Op (eine Abfrage mehr, kein Bump, kein Signal).
    // Fremde Leser je Firma X mit laufender Beziehung kommen dazu (Teil 2).
    final Map<Long, Set<UUID>> readers = collectReadersByTenant(taskId, tenantId);

    // Gemeinsamer Aufnahme-Kern (auch von CommentService#createComment genutzt, Intake #156): legt
    // die Teilnehmer- und State-Zeilen an bzw. reaktiviert sie und liefert die tatsaechlich
    // aufgenommenen Refs samt Namen-Snapshot. Er schreibt keinen Verlauf; Verlauf,
    // Benachrichtigung, TASK-save, Bump und Signal bleiben hier beim Aufrufer.
    // Test-Seams (Intake #167) davor und danach: vor der ersten Mitgliedschafts-Schreibung und nach
    // der letzten, vor Verlauf, Benachrichtigung, TASK-save und Bump. Produktiv No-Op.
    onBeforeMembershipWritesForTest(taskId);
    final Admission admission = admitParticipants(taskId, tenantId, pairs, foreign.names());
    onAfterMembershipWritesForTest(taskId);
    final List<Recipient> affectedPairs = admission.admitted();

    // D7 changed-Guard: ein reiner No-Op (alle schon aktiv, auch als Verliererin eines
    // gleich-Ref-Race) schreibt keinen Verlauf, benachrichtigt nicht, speichert die Aufgabe nicht,
    // bumpt nicht und sendet kein Signal (analog updateAssignees / TaskCommandService.patch).
    if (affectedPairs.isEmpty()) {
      return;
    }

    // Intake #180: je aufgenommener Person ein Verlaufseintrag (Akteur = handelnde Person, Detail =
    // Name aus dem Snapshot des Kerns), in UUID-Reihenfolge NACH Sync 2 (wie im PUT) und vor
    // Benachrichtigung und TASK-save. Jede Verlaufszeile vergibt eine KSF-Sequenz mit
    // optimistischer Sperre: schrieben zwei verzahnte Aufnahmen schon vor Sync 2 Verlauf,
    // scheiterte die Vergabe an einem Sequenzkonflikt (MembershipConcurrencyIT ADD_PAIRS). Keine
    // Lesung mehr nach der ersten Schreibung.
    for (final Recipient pair : affectedPairs) {
      taskHistoryService.record(
          taskId,
          tenantId,
          actorRef,
          HISTORY_PARTICIPANT_ADDED,
          pairDetail(pair, admission.names()));
    }

    // Intake #147: PARTICIPANT-Benachrichtigung nur an tatsaechlich neu hinzugefuegte oder aus dem
    // Austritt reaktivierte Personen (affectedRefs: aktive Zeilen und Race-Verlierer sind schon
    // herausgefallen), nie an den Akteur. PARTICIPANT ist vom Mute ausgenommen -> kein
    // NotificationMuteFilter und damit keine zusaetzliche Lesung. Reihenfolge wie
    // removeParticipant: Mitgliedschafts-Writes, Benachrichtigung, TASK-save, Bump, Signal. Der
    // Push folgt erst nach Commit (NotificationService#emit).
    // Fremde Teilnehmer bekommen PARTICIPANT in ihrer Firma X, nach den eigenen (Intake #153,
    // Thema 5 Teil 2).
    final List<ForeignEmit> foreignEmits = new ArrayList<>();
    for (final Recipient pair : affectedPairs) {
      final UUID ref = pair.ref();
      // Eigene Handlung: Vergleich bewusst nur ueber die UUID, auch ueber Firmen hinweg (Entscheid
      // #153 Punkt 24).
      if (ref.equals(actorRef)) {
        continue;
      }
      if (pair.tenantId() != tenantId) {
        foreignEmits.add(
            new ForeignEmit(
                pair.tenantId(),
                ref,
                NotificationTypeCodes.PARTICIPANT,
                "Du wurdest als Beteiligter zur Aufgabe hinzugefuegt."));
        continue;
      }
      notificationService.emit(
          ref,
          taskId,
          NotificationTypeCodes.PARTICIPANT,
          NotificationSeverityCodes.INFO,
          "Du wurdest als Beteiligter zur Aufgabe hinzugefuegt.",
          task.getTitle(),
          actorRef);
    }
    emitForeign(foreignEmits, taskId, task.getTitle(), actorRef);

    // Intake #167 (Stefan, 2026-11-18): bei echter Aenderung die Aufgabe versioniert speichern (nur
    // VERSION, LAST_ACTIVITY_AT bleibt). Zwei gleichzeitige Aufnahmen verschiedener Personen
    // serialisieren so wie PUT, Austritt und Entfernen: die Verliererin bekommt 409 und rollt
    // vollstaendig zurueck. Die Verliererin eines gleich-Ref-Race aendert nichts (oben return) und
    // bleibt 204.
    taskRepository.save(task);

    // Intake #166: Bump und Signal fuer die geaenderten Personen und alle vorab gelesenen Leser
    // (dieselbe Menge wie beim Entfernen), sortiert ueber den zentralen Helfer NACH dem TASK-save
    // (Codex #6: einheitliche Save-dann-Bump-Ordnung). Das ist eine bewusste fachliche
    // Entscheidung zu Intake #166, einheitlich mit Austritt, Aendern und Entfernen. Mehrlast: je
    // Aenderung ein Inbox-Neuladen fuer jeden Leser der Aufgabe, auch bei offenen Aufgaben.
    // Fremde Teilnehmer werden in ihrer Firma X gebumpt und signalisiert (Intake #153, Thema 5
    // Teil 2); genau ein Aufruf je Transaktion.
    for (final Recipient pair : affectedPairs) {
      addReader(readers, pair.tenantId(), pair.ref());
    }
    personalScope.bumpAndSignal(readers);
  }

  /**
   * Aufnahme per Erwaehnung im Kommentar (Intake #156, {@code CommentService#createComment}):
   * Hinzufuegen als Beteiligter ueber den gemeinsamen Kern {@link #admitParticipants} (dieselbe
   * Aufnahme wie {@link #addParticipants}) mit anschliessendem Verlauf.
   *
   * <p>Nach der Aufnahme schreibt die Methode je tatsaechlich angelegter oder reaktivierter Person
   * einen Verlaufseintrag {@link #HISTORY_PARTICIPANT_MENTIONED} (Intake #180: Akteur = handelnde
   * Person aus dem Security-Kontext, Detail = Name der Person, hoechstens 500 Zeichen, sonst ihre
   * UUID), in UUID-Reihenfolge; schon aktive Mitglieder und Race-Verlierer bekommen keinen. Keine
   * Benachrichtigung, kein Generation-Bump, kein Signal, kein TASK-Save: das meldet {@code
   * CommentService#createComment} als MENTION in seiner Lock-Reihenfolge. Einen Test-Seam Sync 2
   * gibt es auf diesem Pfad nicht; der Verlauf folgt unmittelbar auf die Schreibungen. Muss in der
   * Transaktion des Aufrufers laufen.
   *
   * @param taskId interne Aufgaben-ID
   * @param tenantId interner Mandanten-Schluessel
   * @param refs aufzunehmende Benutzer-UUIDs (beliebige Reihenfolge, Duplikate erlaubt)
   * @return die tatsaechlich neu angelegten oder reaktivierten Refs in aufsteigender UUID-
   *     Reihenfolge; aktive Mitglieder und Race-Verlierer (den meldet der Gewinner) fehlen
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public List<UUID> addAsParticipants(
      final Long taskId, final long tenantId, final Collection<UUID> refs) {
    // Der Akteur kommt aus dem Security-Kontext (keine DB-Lesung); vorab gelesen, damit ein
    // fehlender Akteur vor jeder Schreibung scheitert.
    final UUID actorRef = CurrentActor.require(userAccessor).user().id();
    // Aufnahme per Erwaehnung: immer im Mandanten der Aufgabe (Paar Mandant, Person).
    final List<Recipient> pairs = refs.stream().map(ref -> new Recipient(tenantId, ref)).toList();
    final Admission admission = admitParticipants(taskId, tenantId, pairs, Map.of());
    // Intake #180: je aufgenommener Person ein Verlaufseintrag, in UUID-Reihenfolge nach allen
    // Personen-Schreibungen des Kerns. Keine Lesung mehr.
    for (final Recipient pair : admission.admitted()) {
      taskHistoryService.record(
          taskId,
          tenantId,
          actorRef,
          HISTORY_PARTICIPANT_MENTIONED,
          pairDetail(pair, admission.names()));
    }
    return admission.admitted().stream().map(Recipient::ref).toList();
  }

  /**
   * Schreibfolge der Beteiligungen (Thema {@code tm-multi-firm-participation}): nach UUID der
   * Person, darin nach Firma. Bewusst nicht die natuerliche Ordnung von {@link Recipient} (Mandant,
   * dann UUID): Teilnehmer- und State-Zeilen werden in allen Pfaden nach UUID gesperrt (Intake
   * #156/#167).
   */
  private static final Comparator<Recipient> PAIR_ORDER =
      Comparator.comparing(Recipient::ref).thenComparingLong(Recipient::tenantId);

  /**
   * Ergebnis des Aufnahme-Kerns {@link #admitParticipants} (Intake #180).
   *
   * @param admitted die tatsaechlich neu angelegten oder reaktivierten Beteiligungen (Firma,
   *     Person) in der Folge {@link #PAIR_ORDER}
   * @param names Namen-Snapshot der Kandidaten (keine oder keine aktive Zeile) je Beteiligung, vor
   *     der ersten Schreibung gelesen; leer, wenn es keine Kandidaten gab
   */
  private record Admission(List<Recipient> admitted, Map<Recipient, String> names) {}

  /**
   * Ziele einer Aufnahme oder Zuweisung mit Firmenangabe (Intake #153, Thema 5; mehrere Firmen je
   * Person seit Thema {@code tm-multi-firm-participation}).
   *
   * @param firms interne Firmen-IDs je Person mit Firmenangabe, auch der Mandant der Aufgabe und
   *     nicht zugelassene Firmen
   * @param names Anzeigename je zugelassener, aktiver fremder Beteiligung (Firma, Person) aus dem
   *     Benutzerstamm ihrer Firma; ein fremdes Paar, das hier fehlt, ist unbekannt oder nicht
   *     zugelassen (400)
   */
  private record ForeignTargets(Map<UUID, Set<Long>> firms, Map<Recipient, String> names) {
    /** Keine Firmenangaben (Eingaben ohne Firmenfeld und ohne Paare). */
    static final ForeignTargets NONE = new ForeignTargets(Map.of(), Map.of());

    /**
     * Firmen einer Person.
     *
     * @param ref UUID der Person
     * @return ihre internen Firmen-IDs aufsteigend; leer ohne Firmenangabe
     */
    TreeSet<Long> firmsOf(final UUID ref) {
      return new TreeSet<>(firms.getOrDefault(ref, Set.of()));
    }
  }

  /**
   * Eine Assignee-Zeile im PUT {@code /assignees} (Intake #153, Thema 5): der Abgleich laeuft je
   * (Nutzer-UUID, Firma), nicht je UUID.
   *
   * @param ref Nutzer-UUID
   * @param firm interne ID der Firma der Zeile ({@code PARTICIPANT_TENANT_ID}); gleich dem
   *     Mandanten der Aufgabe bei mandantengleichen Zeilen, sonst fremd
   * @param add {@code true} bei einer neu zuzuweisenden Zeile, {@code false} bei einer bestehenden
   *     (abzuwaehlenden) Zeile
   * @param row die bestehende Teilnehmerzeile; {@code null} bei einer neu zuzuweisenden Zeile
   */
  private record AssigneeStep(UUID ref, long firm, boolean add, TaskParticipant row) {}

  /**
   * Gemeinsamer Kern des Hinzufuegens als Beteiligter (Intake #156): legt je Ref einen reinen
   * Teilnehmer samt persoenlichem State an bzw. reaktiviert einen ausgetretenen als reinen
   * Teilnehmer (nie Assignee, ein Mute bleibt, {@link UserStateService#reactivate}) und behandelt
   * den gleich-Ref-Race idempotent ({@link #saveParticipantHandlingRace}).
   *
   * <p>Schreibt AUSSCHLIESSLICH die Zeilen {@code TASK_PARTICIPANT} und {@code TASK_USER_STATE}:
   * kein Verlauf, keine Benachrichtigung, kein Generation-Bump, kein Signal, kein TASK-Save. Das
   * ist Sache der Aufrufer, weil deren Lock-Reihenfolge die Stelle vorgibt: zuerst alle
   * Mitgliedschafts-Reads und -Writes (danach liegt Sync 2, {@link
   * #onAfterMembershipWritesForTest}), dann Verlauf, Benachrichtigung, das Speichern der Aufgabe
   * und der sortierte Bump (Karten {@code participants-actions} und {@code inbox-snapshot}). Der
   * Verlauf steht bewusst NACH den Mitgliedschafts-Schreibungen und nach Sync 2, wie im PUT: jede
   * Verlaufszeile vergibt eine KSF-Sequenz mit optimistischer Sperre, schrieben zwei verzahnte
   * Aufnahmen schon vorher Verlauf, scheiterte die Vergabe an einem Sequenzkonflikt (Intake #180,
   * {@code MembershipConcurrencyIT} ADD_PAIRS). Deshalb liefert der Kern den Namen-Snapshot mit;
   * die Aufrufer schreiben den Verlauf ({@link #addParticipants}: {@link
   * #HISTORY_PARTICIPANT_ADDED} und danach PARTICIPANT, {@link #addAsParticipants}: {@link
   * #HISTORY_PARTICIPANT_MENTIONED}; {@code CommentService#createComment} meldet die MENTION).
   *
   * <p>Die Refs muessen vom Aufrufer als aktive Benutzer DES Mandanten geprueft sein. Sie werden
   * dedupliziert und nach UUID sortiert verarbeitet, damit parallele Aufrufe mit mehreren Refs
   * dieselben Zeilen in gleicher Reihenfolge sperren. Muss in der Transaktion des Aufrufers laufen.
   *
   * <p>Lock-Reihenfolge (Intake #167, Fix-Runde 2): zuerst fuer ALLE Refs die Unique-Key-Zeile und,
   * wo angelegt oder reaktiviert wird, der State; erst danach die Schreibungen je Ref mit den vorab
   * gelesenen Zeilen ({@link UserStateService#reactivate(Long, UUID, Long, List)}, {@link
   * UserStateService#ensure(Long, UUID, Long, List)}). Zwischen zwei Schreibungen liest der Kern
   * nichts mehr; nur der Fehlerzweig eines gleich-Ref-Race liest die Zeile erneut. Die Namen der
   * Kandidaten fuer den Verlauf (Intake #180) liest der Kern ebenfalls vorab, in einer Abfrage und
   * nur, wenn es Kandidaten gibt.
   *
   * @param taskId interne Aufgaben-ID
   * @param tenantId interner Mandanten-Schluessel
   * @param pairs aufzunehmende Beteiligungen (Firma, Person) in beliebiger Reihenfolge, Duplikate
   *     erlaubt; Firma ungleich {@code tenantId} = fremde Beteiligung
   * @param foreignNames Anzeigenamen der zugelassenen fremden Beteiligungen (vom Aufrufer geprueft)
   * @return die tatsaechlich neu angelegten oder reaktivierten Beteiligungen in der Folge {@link
   *     #PAIR_ORDER} (aktive Mitglieder und Race-Verlierer, den meldet der Gewinner, fehlen) und
   *     der vorab gelesene Namen-Snapshot der Kandidaten
   */
  private Admission admitParticipants(
      final Long taskId,
      final long tenantId,
      final Collection<Recipient> pairs,
      final Map<Recipient, String> foreignNames) {
    final List<Recipient> sortedPairs = new ArrayList<>(new LinkedHashSet<>(pairs));
    sortedPairs.sort(PAIR_ORDER);
    // Intake #167, Fix-Runde 2: alle Reads VOR der ersten Schreibung. Frueher las der Kern je
    // Person Teilnehmerzeile und State erst nach der Schreibung der vorigen Person; zwei parallele
    // Aufnahmen mit je mehreren Personen verklemmten so (Deadlock 1205 in findByTaskIdAndUserRef,
    // das den Unique-Index nur ueber das Praefix TASK_ID trifft; MembershipConcurrencyIT
    // ADD_PAIRS). Eine TEAM-Zeile oder ein fremdes Basis-TENANT_ID ergibt die 409 jetzt vor jeder
    // Schreibung. Den State braucht nur, wer angelegt oder reaktiviert wird.
    final Map<Recipient, Optional<TaskParticipant>> rows = new HashMap<>();
    final Map<Recipient, List<TaskUserState>> states = new HashMap<>();
    final List<Recipient> candidates = new ArrayList<>();
    for (final Recipient pair : sortedPairs) {
      // Intake #153, Thema 5: fremde Teilnehmer ueber den Unique-Key ihrer Firma; ihr State liegt
      // in ihrer Firma X (Teil 2). Je Beteiligung (Firma, Person) eine Zeile.
      final Optional<TaskParticipant> row =
          findPersonRowByUniqueKey(
              taskId,
              pair.ref(),
              tenantId,
              pair.tenantId(),
              "Die Person kann nicht als Beteiligter gefuehrt werden: die vorhandene"
                  + " Teilnehmerzeile ist kein PERSON-Mitglied des Task-Mandanten.");
      rows.put(pair, row);
      final boolean admit = row.isEmpty() || !isActiveRow(row.get());
      // Selbstheilung (Thema tm-foreign-participants-inbox): auch eine aktive fremde Zeile braucht
      // ihren State in X; vor diesem Thema angelegte Zeilen haben ihn nicht. Er wird hier vorab
      // gelesen (Reads vor der ersten Schreibung) und in addSingleParticipant bei Bedarf angelegt.
      final boolean foreignActive = !admit && pair.tenantId() != tenantId;
      if (admit || foreignActive) {
        states.put(pair, readStates(taskId, pair.ref(), tenantId, pair.tenantId()));
      }
      if (admit) {
        candidates.add(pair);
      }
    }
    // Intake #180: Namen-Snapshot fuer den Verlauf der Aufrufer, nur fuer die Kandidaten (keine
    // oder keine aktive Zeile) und nur, wenn es welche gibt; vor der ersten Schreibung
    // (Sperrfolge). Namen fremder Teilnehmer liegen schon vor (Benutzerstamm ihrer Firma).
    final List<UUID> ownCandidates =
        candidates.stream()
            .filter(pair -> pair.tenantId() == tenantId)
            .map(Recipient::ref)
            .toList();
    final Map<Recipient, String> historyNames = new HashMap<>();
    if (!ownCandidates.isEmpty()) {
      resolveDisplayNames(ownCandidates)
          .forEach((ref, name) -> historyNames.put(new Recipient(tenantId, ref), name));
    }
    candidates.stream()
        .filter(foreignNames::containsKey)
        .forEach(pair -> historyNames.put(pair, foreignNames.get(pair)));
    final List<Recipient> admitted = new ArrayList<>();
    for (final Recipient pair : sortedPairs) {
      if (addSingleParticipant(
          taskId, pair.ref(), tenantId, pair.tenantId(), rows.get(pair), states.get(pair))) {
        admitted.add(pair);
      }
      // Test-Seam (Codex-Review #167): nach der Aufnahme je Beteiligung, vor der naechsten.
      // Produktiv No-Op.
      onAfterParticipantAddForTest(taskId, pair.ref());
    }
    return new Admission(admitted, historyNames);
  }

  /**
   * Darf der aktuelle Akteur Personen als Beteiligte hinzufuegen? Dieselbe Pruefung wie am Endpunkt
   * {@code POST /api/v1/tasks/{id}/participants} ({@code @RequiresPermission(TASK_WRITE)} am
   * Controller): die exakte Authority {@code task-management:TASK_WRITE}. Die Mitgliedschaft des
   * Akteurs prueft der Aufrufer selbst ({@link TaskMembershipGuard#requireWriteMember}).
   *
   * <p>Genutzt vom Kommentar mit Erwaehnung (Intake #156) und von der Uebergabe an Nicht-Mitglieder
   * ({@link #exit}), die effektiv ebenfalls jemanden hinzufuegt.
   *
   * <p>Im Fremd-Kontext ({@link ForeignTaskAccess#foreignScopeActive()}, Intake #153 Thema 5) nie:
   * ein fremder Teilnehmer nimmt weder ueber Erwaehnung noch ueber Uebergabe jemanden auf.
   *
   * @return {@code true}, wenn der Akteur die Berechtigung hat und nicht im Fremd-Kontext handelt
   */
  public boolean mayAddParticipants() {
    return permissionEvaluator.hasExactAuthority(TaskManagementPermissions.TASK_WRITE)
        && !ForeignTaskAccess.foreignScopeActive();
  }

  /**
   * Fuegt EINEN Teilnehmer-Ref hinzu bzw. reaktiviert ihn (reine Teilnehmer-Rolle).
   *
   * <p>Der Lookup ist Unique-Key-exakt wie in {@link #ensureAssignee} ({@link
   * TaskParticipantQueryRepository#findRowByUniqueKey}, ohne {@code ENTITY_STATUS}-/{@code
   * EXIT_KIND}-/{@code PARTICIPANT_KIND}-Filter). Der lose Lookup {@code
   * findByTaskIdAndParticipantRef} liest nur {@code ENTITY_STATUS='ACTIVE'}: eine vorhandene {@code
   * DEACTIVE}-PERSON-Zeile bliebe unsichtbar, der Insert braeche den V3-Unique-Key und der ganze
   * Aufruf (auch der Kommentar mit Erwaehnung) endete mit 409.
   *
   * @return {@code true}, wenn tatsaechlich angelegt/reaktiviert wurde (Generation-Bump faellig);
   *     {@code false} bei idempotentem SKIP (bereits aktiv - sequentiell ODER als Race-Verlierer)
   * @throws BusinessRuleException 409 fail-closed ohne Mutation, wenn die Unique-Key-Zeile eine
   *     TEAM-Zeile ist oder ein fremdes Basis-{@code TENANT_ID} traegt (wie {@link
   *     #ensureAssignee}); ein PERSON-Insert waere per Unique-Key unmoeglich
   */
  private boolean addSingleParticipant(
      final Long taskId,
      final UUID ref,
      final long tenantId,
      final long firmTenantId,
      final Optional<TaskParticipant> existing,
      final List<TaskUserState> state) {
    // Intake #153, Thema 5 Teil 2: der State eines fremden Teilnehmers (Firma X != Mandant der
    // Aufgabe) liegt in X und wird dort geschrieben.
    final boolean foreign = firmTenantId != tenantId;
    if (existing.isPresent()) {
      final TaskParticipant p = existing.get();
      if (isActiveRow(p)) {
        // (a) aktive Zeile (Creator / Assignee / Teilnehmer) -> idempotenter SKIP, keine Mutation
        // an der Zeile. Selbstheilung: fehlt einer aktiven fremden Zeile der State in X (vor dem
        // Thema angelegt), wird er jetzt dort angelegt, sonst bliebe die Aufgabe in der Inbox
        // unsichtbar. Keine Zeilenaenderung, daher kein Verlauf und kein Generation-Bump (false).
        if (foreign && state != null && state.isEmpty()) {
          personalScope.inTenantOf(
              firmTenantId,
              () -> {
                userStateService.ensure(taskId, ref, firmTenantId, state);
              });
          log.debug(
              "AssigneeService.addParticipants: fehlender State von {} fuer Task {} in Mandant {}"
                  + " nachgezogen.",
              ref,
              taskId,
              firmTenantId);
        }
        return false;
      }
      // (b) ausgetretene ODER inaktive (DEACTIVE) PERSON-Zeile -> als REINEN Teilnehmer
      // reaktivieren (wie die Uebergabe: ENTITY_STATUS wieder ACTIVE). ASSIGNEE_FLAG MUSS false
      // werden (D4-BLOCKER: eine Altdaten-Zeile eines Ex-Assignees traegt noch ASSIGNEE_FLAG=1 -
      // das Weglassen im PUT loescht es erst seit Intake #164 - und wuerde durch die Reaktivierung
      // faelschlich wieder aktiver Assignee; findActiveAssigneesByTaskId filtert ASSIGNEE_FLAG=1
      // AND EXIT_KIND IS NULL). Add-Participants verleiht NIE Assignee.
      p.setParticipantFlag(true);
      p.setAssigneeFlag(false);
      p.setExitKind(null);
      p.setExitAt(null);
      p.setEntityState(EntityState.ACTIVE);
      if (!saveParticipantHandlingRace(p, taskId, ref)) {
        return false; // Race-Verlierer: Gewinner-Zustand bereits aktiv -> idempotent.
      }
      // Reiner Teilnehmer, keine Zuweisung: bewusst reactivate (nicht reactivateAsAssignee), ein
      // vorhandener Mute dieser Aufgabe bleibt bestehen. Der State ist vorab gelesen (#167).
      if (!foreign) {
        userStateService.reactivate(taskId, ref, tenantId, state);
      } else {
        personalScope.inTenantOf(
            firmTenantId, () -> userStateService.reactivate(taskId, ref, firmTenantId, state));
      }
      // Codex #6: Generation-Bump NICHT hier (sofort/ungeordnet), sondern gebuendelt + SORTIERT im
      // Aufrufer (addParticipants) ueber affectedRefs - konsistente Generation-Lock-Ordnung. Der
      // true-Return meldet "Bump faellig"; der Ref wird dort gesammelt. Scope unveraendert.
      log.debug(
          "AssigneeService.addParticipants: Teilnehmer {} fuer Task {} reaktiviert.", ref, taskId);
      return true;
    }
    // (c) keine Zeile -> neuen reinen Teilnehmer anlegen (PERSON, PARTICIPANT_FLAG=1,
    // ASSIGNEE_FLAG=0, CREATOR_FLAG=0).
    final TaskParticipant p = newPersonRow(taskId, ref, tenantId, firmTenantId, false);
    if (!saveParticipantHandlingRace(p, taskId, ref)) {
      return false;
    }
    if (!foreign) {
      userStateService.ensure(taskId, ref, tenantId, state);
    } else {
      personalScope.inTenantOf(
          firmTenantId,
          () -> {
            userStateService.ensure(taskId, ref, firmTenantId, state);
          });
    }
    // Codex #6: Generation-Bump gebuendelt + SORTIERT im Aufrufer (addParticipants), nicht hier.
    log.debug(
        "AssigneeService.addParticipants: Neuer Teilnehmer {} fuer Task {} angelegt.", ref, taskId);
    return true;
  }

  /** Aktive, nicht ausgetretene Teilnehmerzeile: die Aufnahme ueberspringt sie (idempotent). */
  private static boolean isActiveRow(final TaskParticipant p) {
    return p.getExitKind() == null && p.getEntityState() == EntityState.ACTIVE;
  }

  /**
   * Speichert einen Teilnehmer und behandelt den gleich-Ref-Race idempotent (D8, Pfad A -
   * Re-Read-Translate IN der aeusseren Transaktion).
   *
   * <p>Bei {@link BusinessRuleException} aus {@code save} wird NUR bei passender Konfliktursache
   * erneut gelesen: KSF verpackt den UNIQUE-Insert als {@link DuplicateKeyException} und den
   * VERSION-Konflikt als {@link OptimisticLockingFailureException}. Eine unverwandte {@link
   * BusinessRuleException} (andere/fehlende Ursache) wird NIE als Erfolg geschluckt, auch nicht bei
   * zufaellig passendem Re-Read. Bestaetigt der Re-Read den vollen aktiven Gewinner-Zustand (aktive
   * Zeile, PARTICIPANT_FLAG=1, EXIT_KIND null), wird der Konflikt idempotent als SKIP behandelt;
   * sonst wird die urspruengliche Exception weitergeworfen.
   *
   * <p>Die aeussere Transaktion bleibt dabei committable: das KSF-{@code save()} hat fuer
   * Einzel-Entities KEINE wirksame eigene Transaktions-Klammer und markiert die aeussere Tx daher
   * NICHT rollback-only; eine MSSQL-UNIQUE-Verletzung ist statement-level. Dieses Verhalten wird im
   * IT real gegen MSSQL bewiesen (Committability-Sonde).
   *
   * @return {@code true} bei erfolgreichem Save; {@code false}, wenn der Ref bereits als aktiver
   *     Gewinner existiert (idempotenter SKIP)
   */
  private boolean saveParticipantHandlingRace(
      final TaskParticipant participant, final Long taskId, final UUID ref) {
    // Test-Seam: deterministische Synchronisation der Nebenlaeufigkeits-ITs ZWISCHEN Vorab-Read und
    // save (D8-Race-Beweis). Produktiv No-Op.
    onBeforeParticipantSaveForTest(taskId, ref);
    try {
      participantQueryRepository.save(participant);
      return true;
    } catch (final BusinessRuleException conflict) {
      final Throwable cause = conflict.getCause();
      final boolean recoverableCause =
          cause instanceof DuplicateKeyException
              || cause instanceof OptimisticLockingFailureException;
      if (!recoverableCause) {
        throw conflict;
      }
      // Test-Seam: Catch-Zweig-Zaehlung + Committability-Sonde (XACT_STATE / @@OPTIONS) auf
      // DERSELBEN
      // Tx-Verbindung VOR dem Re-Read (D8-Beweis-Auflagen 1+2). Produktiv No-Op.
      onParticipantConflictCaughtForTest(taskId, ref);
      // Intake #153, Thema 5: eine fremde Zeile (PARTICIPANT_TENANT_ID != TENANT_ID) wird ueber den
      // Unique-Key ihrer Firma erneut gelesen; die mandantengleiche Abfrage saehe sie nicht.
      final boolean foreign =
          participant.getParticipantTenantId() != null
              && !Objects.equals(participant.getTenantId(), participant.getParticipantTenantId());
      final List<TaskParticipant> recheck =
          foreign
              ? participantQueryRepository
                  .findForeignRowByUniqueKey(taskId, participant.getParticipantTenantId(), ref)
                  .stream()
                  .filter(row -> row.getEntityState() == EntityState.ACTIVE)
                  .toList()
              : participantQueryRepository.findByTaskIdAndParticipantRef(taskId, ref);
      if (recheck.isEmpty()) {
        throw conflict;
      }
      final TaskParticipant winner = recheck.get(0);
      if (winner.isParticipantFlag() && winner.getExitKind() == null) {
        log.debug(
            "AssigneeService.addParticipants: Nebenlaeufiger gleich-Ref-Konflikt fuer Task {}"
                + " Ref {} - idempotenter SKIP (Gewinner-Zeile aktiv).",
            taskId,
            ref);
        return false;
      }
      throw conflict;
    }
  }

  /**
   * Test-Seam (Default No-Op): Haken in {@link #updateAssignees} VOR dem ersten Zeilen-Zugriff je
   * neu zugewiesener Person. Ermoeglicht dem Nebenlaeufigkeits-IT (Intake #156), updateAssignees
   * und die Aufnahme per Erwaehnung vor ihrem ersten Write zu synchronisieren und so die gleiche
   * Sperr-Reihenfolge (UUID-aufsteigend) zu beweisen. Im Produktivbetrieb ein No-Op.
   *
   * @param taskId interne Aufgaben-ID
   * @param ref UUID der gleich zugewiesenen Person
   */
  protected void onBeforeAssigneeAddForTest(final Long taskId, final UUID ref) {
    // No-Op im Produktivbetrieb.
  }

  /**
   * Test-Seam (Default No-Op): Haken ZWISCHEN dem Vorab-Read und dem Participant-save in {@link
   * #addSingleParticipant}/{@link #saveParticipantHandlingRace}. Ermoeglicht deterministische
   * Nebenlaeufigkeits-ITs (D8): beide Threads werden nachweislich VOR dem ersten Write
   * synchronisiert, sodass der gleich-Ref-Race den Konfliktzweig garantiert erreicht. Im
   * Produktivbetrieb ein No-Op; nur Test-Subklassen ueberschreiben diesen Haken.
   *
   * @param taskId interne Aufgaben-ID
   * @param ref Teilnehmer-UUID
   */
  protected void onBeforeParticipantSaveForTest(final Long taskId, final UUID ref) {
    // No-Op im Produktivbetrieb.
  }

  /**
   * Test-Seam (Default No-Op): wird im Konfliktzweig von {@link #saveParticipantHandlingRace} NACH
   * der gefangenen (recoverable) {@link BusinessRuleException} und VOR dem Re-Read aufgerufen, auf
   * DERSELBEN Transaktionsverbindung. Ermoeglicht den Nebenlaeufigkeits-ITs die direkte
   * Catch-Zweig-Zaehlung (D8- Auflage 1) und die Committability-Sonde (XACT_STATE()/@@OPTIONS,
   * D8-Auflage 2). Produktiv ein No-Op.
   *
   * @param taskId interne Aufgaben-ID
   * @param ref Teilnehmer-UUID
   */
  protected void onParticipantConflictCaughtForTest(final Long taskId, final UUID ref) {
    // No-Op im Produktivbetrieb.
  }

  /**
   * Aktueller Akteur verlaesst die Aufgabe bzw. uebergibt sie (BE-7, SPEC v3 Abschnitt 4).
   *
   * <p>Zwei Austrittsarten (Input {@link ExitInput#exitKind()}):
   *
   * <ul>
   *   <li><b>UNSUBSCRIBED:</b> der Akteur meldet sich ab. {@code handedOverToIds} muss leer und
   *       {@code shouldStay} false sein (sonst 400). Nicht-Creator -> EXIT_KIND=UNSUBSCRIBED;
   *       Creator -> 409.
   *   <li><b>HANDOVER:</b> der Akteur uebergibt die Aufgabe an {@code handedOverToIds} (werden
   *       Assignees; der Mute dieser Aufgabe wird nur bei Zielen aufgehoben, die vorher kein
   *       aktiver Assignee waren, siehe {@link UserStateService#reactivateAsAssignee}). Optionaler
   *       Verbleib ({@code shouldStay}) laesst den Akteur reiner Teilnehmer. Der Akteur wird IMMER
   *       de-assignt (ASSIGNEE_FLAG=false). Nicht-Creator + !shouldStay -> EXIT_KIND=HANDOVER +
   *       Austritt; Creator -> nur shouldStay=true erlaubt (sonst 409), bleibt dann immobiler
   *       Teilnehmer (CREATOR+PARTICIPANT + aktiver UserState, ASSIGNEE_FLAG=false).
   * </ul>
   *
   * <p>Alles in EINER Transaktion: TASK_HANDOVER-Ereignis + Ziele + Rollenwechsel + History +
   * LAST_ACTIVITY_AT + {@code taskRepository.save} (VERSION-Guard) + Notification-Persistenz;
   * Signale (Push/Invalidate) strikt after-commit. Der VERSION-Guard macht die Aufgabe zum
   * gemeinsamen Serialisierungspunkt gegen nebenlaeufige Membership-Mutationen (PUT/exit); der
   * Verlierer bricht mit {@link BusinessRuleException} (409) ab und committet NICHTS.
   *
   * <p><b>Inbox-Generation-Bump (Finding 2 / Option B, Codex #6):</b> Die Generation wird fuer die
   * VOLLSTAENDIGE betroffene Menge ATOMAR in dieser Tx gebumpt: Akteur (nur bei tatsaechlichem
   * Austritt), alle Handover-Ziele UND ALLE nach dem Exit/Handover verbleibenden aktiven Teilnehmer
   * der Aufgabe - nicht nur Akteur + Ziele. Der LAST_ACTIVITY_AT-Bump verschiebt die aktive
   * Keyset-Position ({@code (asOf, LAST_ACTIVITY_AT, externalId)}) jedes verbleibenden Teilnehmers;
   * ohne Bump lieferte dessen alter aktiver Cursor stale 200 (Skip/Dupe) statt 410.
   *
   * @param taskExternalId externe UUID der Aufgabe
   * @param input Austritts-Eingabe (exitKind, handedOverToIds, shouldStay)
   * @throws EntityNotFoundException wenn Aufgabe nicht gefunden oder fremdem Mandant zugehoerig
   * @throws EntityValidationException (400) bei ungueltiger Eingabe oder wenn der Akteur kein
   *     aktiver Teilnehmer der Aufgabe ist
   * @throws BusinessRuleException (409) Creator-Austritt ohne Verbleib / nebenlaeufiger
   *     Versionskonflikt
   */
  @Transactional
  public void exit(final UUID taskExternalId, final ExitInput input) {
    // Akteurdaten VOR einem moeglichen Kontextwechsel lesen (CurrentActor liest den Mandanten aus
    // dem TenantContextHolder).
    final CurrentActor actor = CurrentActor.require(userAccessor);
    final long tenantId = actor.tenant().id();
    final UUID actorRef = actor.user().id();

    // Eigene Lesung unveraendert zuerst. Nur wenn die Aufgabe im Kontext-Mandanten fehlt, der
    // Fremdpfad (Intake #153, Thema 5): fremder Teilnehmer mit laufender Beziehung (WRITE), Rumpf
    // unter dem Mandanten der Aufgabe; sonst neutrale 404.
    final Optional<Task> own = taskRepository.findByUuid(taskExternalId.toString());
    if (own.isEmpty()) {
      final ForeignTaskAccess foreign =
          membershipGuard
              .resolveForeign(taskExternalId, tenantId, actorRef, TaskMembershipGuard.Mode.WRITE)
              .orElseThrow(() -> new EntityNotFoundException("Aufgabe nicht gefunden."));
      foreign.run(
          () ->
              doExit(
                  taskExternalId,
                  foreign.task(),
                  foreign.taskTenantId(),
                  actorRef,
                  tenantId,
                  input));
      return;
    }
    final Task task = requireVisibleTask(own.get(), tenantId);

    // Standard-Selfservice (Slice 4, Auflage 2): WRITE-Member-Guard GANZ VORNE - direkt nach dem
    // Task-Laden + Tenant/ENTITY_STATUS=ACTIVE-Check, VOR jeder Eingabe-/Zielvalidierung.
    membershipGuard.requireWriteMember(task.getId(), actorRef, tenantId);
    doExit(taskExternalId, task, tenantId, actorRef, null, input);
  }

  /**
   * Rumpf von {@link #exit} nach Laden und Mitgliedschaftspruefung.
   *
   * <p>Fremder Akteur ({@code foreignFirmTenantId != null}, Intake #153 Thema 5): laeuft unter dem
   * Mandanten der Aufgabe ({@code tenantId} = D). Die Zeile des Akteurs liegt in D mit {@code
   * PARTICIPANT_TENANT_ID} = Firma X und wird ueber {@link
   * TaskParticipantQueryRepository#findForeignByTaskIdAndParticipantRef} gelesen. Eine Uebergabe
   * geht nur an WRITE-Mitglieder aus D ({@link #mayAddParticipants()} ist im Fremd-Kontext falsch,
   * sonst 403). Teil 2: State, Selbstbestaetigung, Generation-Bump und Signal des fremden Akteurs
   * liegen in seiner Firma X; der Verlauf wird in D geschrieben.
   *
   * @param taskExternalId externe UUID der Aufgabe (fuer Logs)
   * @param task geladene, sichtbare Aufgabe
   * @param tenantId Mandant der Aufgabe
   * @param actorRef handelnde Person
   * @param foreignFirmTenantId Firma X des fremden Akteurs, {@code null} im eigenen Pfad
   * @param input Austritts-Eingabe
   */
  private void doExit(
      final UUID taskExternalId,
      final Task task,
      final long tenantId,
      final UUID actorRef,
      final Long foreignFirmTenantId,
      final ExitInput input) {
    final boolean foreign = foreignFirmTenantId != null;
    final Long taskId = task.getId();

    // Der WRITE-Member-Guard (eigener Pfad: requireWriteMember, Fremdpfad: resolveForeign WRITE)
    // lief schon im Aufrufer. Fehlende/ausgetretene Membership -> einheitlich neutrale 404 (nicht
    // 400, kein Ziel-Leak ueber die nachgelagerte findActiveByUuids-Zielvalidierung). Der
    // Service-interne Akteur-Check (unten) bleibt als Defense-in-Depth erhalten. Das Gate am
    // Controller ist entfernt (authenticated-only); anonym bleibt 401 ueber die KSF-Filter-Chain.

    // Test-Seam: deterministische Synchronisation der Versions-Verlierer-ITs (BE-7 IT7) GENAU NACH
    // dem Lesen der Aufgabe (VERSION erfasst) und VOR jeder Mutation - zu diesem Zeitpunkt haelt
    // der
    // Verlierer noch KEINE Schreibsperren, sodass ein nebenlaeufiger Gewinner (Exit/PUT/Handover)
    // blockierungsfrei committen kann; der Verlierer trifft dann beim versionierten TASK-save die
    // stale VERSION -> 409 + voller Rollback. Produktiv ein No-Op.
    onBeforeExitMutationForTest(taskId);

    final boolean handover = ExitKind.HANDOVER == input.exitKind();
    final boolean shouldStay = Boolean.TRUE.equals(input.shouldStay());
    final List<UUID> rawTargets = input.handedOverToIds();

    // (2) Eingabe-Konsistenz VOR jeder Mutation (SPEC F4/A5) - insbesondere VOR dem Creator-409.
    if (!handover) {
      // UNSUBSCRIBED: keine Ziele, kein Verbleib.
      if (!rawTargets.isEmpty() || shouldStay) {
        throw new EntityValidationException(
            "Bei exitKind=UNSUBSCRIBED sind handedOverToIds und shouldStay nicht zulaessig.");
      }
    } else {
      // HANDOVER: Selbstziel verboten; shouldStay=true verlangt >=1 Ziel (leer-stay -> 400, auch
      // fuer Creator VOR dem Creator-409).
      if (rawTargets.contains(actorRef)) {
        throw new EntityValidationException(
            "Der Akteur kann die Aufgabe nicht an sich selbst uebergeben.");
      }
      if (shouldStay && rawTargets.isEmpty()) {
        throw new EntityValidationException(
            "Bei shouldStay=true muss mindestens ein Uebergabeziel angegeben sein.");
      }
    }

    // Deduplizierte Zielmenge (stabile Reihenfolge).
    final Set<UUID> dedupedTargets = new LinkedHashSet<>(rawTargets);
    // (2b) Handover-Autz-Grenze (Standard-Selfservice, Slice 4, Auflage 2 - Eskalationsschutz):
    // HANDOVER fuehrt via ensureAssignee neue Assignees ein bzw. reaktiviert sie (= effektiv
    // "add participant"). Da addParticipants/updateAssignees TASK_WRITE-gated BLEIBEN, ist ein
    // grant-freier HANDOVER NUR dann zulaessig, wenn JEDES deduplizierte Ziel bereits VOLLER
    // WRITE-Member der Aufgabe ist (reiner Rollenwechsel innerhalb bestehender aktiver Mitglieder).
    // Fuehrt ODER reaktiviert der HANDOVER mindestens EIN Ziel, das KEIN WRITE-Member ist (neu,
    // ausgetreten, inaktiv, TEAM, fremder PARTICIPANT_TENANT_ID), erfordert er exakte TASK_WRITE-
    // Authority; fehlt sie dem (bestaetigten) Akteur -> 403, KEINE Mutation (All-or-Nothing ueber
    // die
    // GESAMTE deduplizierte Zielmenge). Dieser bedingte Grant-Check laeuft NACH dem
    // Akteur-WRITE-Guard
    // (oben, requireWriteMember) und VOR Zielnutzeraufloesung und jeder Mutation (403 statt 404 ist
    // korrekt: der Akteur ist bestaetigtes Mitglied, kein Existenz-Leak). UNSUBSCRIBED hat keine
    // Ziele
    // -> immer grant-frei.
    if (handover && !dedupedTargets.isEmpty()) {
      final boolean allTargetsAreWriteMembers =
          dedupedTargets.stream()
              .allMatch(targetRef -> membershipGuard.isWriteMember(taskId, targetRef, tenantId));
      if (!allTargetsAreWriteMembers && !mayAddParticipants()) {
        throw new PermissionDeniedException(
            TaskManagementPermissions.TASK_WRITE,
            "Die Uebergabe an ein noch nicht als WRITE-Mitglied gefuehrtes Ziel erfordert"
                + " TASK_WRITE.");
      }
    }

    // Alle Ziele muessen aktive Benutzer DES Mandanten sein (All-or-Nothing 400, keine Mutation bei
    // Verstoss). Erst nach der Autorisierung aufloesen, damit grant-freie Member keine Existenz von
    // Nicht-WRITE-Zielen ueber 400/403 unterscheiden koennen.
    if (!dedupedTargets.isEmpty()) {
      final Set<UUID> activeUserRefs =
          userReadRepository.findActiveByUuids(dedupedTargets).stream()
              .map(User::getUuid)
              .collect(Collectors.toSet());
      final Set<UUID> unknown =
          dedupedTargets.stream()
              .filter(ref -> !activeUserRefs.contains(ref))
              .collect(Collectors.toSet());
      if (!unknown.isEmpty()) {
        throw new EntityValidationException(
            "Unbekannte oder nicht zugelassene Uebergabeziele: " + unknown);
      }
    }

    // (3) Akteur-Participant laden; kein Eintrag / bereits ausgetreten -> 400. Fremder Akteur:
    // seine Zeile in D mit PARTICIPANT_TENANT_ID = Firma X.
    final List<TaskParticipant> existing = findActorRows(taskId, actorRef, foreignFirmTenantId);
    if (existing.isEmpty()) {
      throw new EntityValidationException(
          "Der aktuelle Benutzer ist kein aktiver Teilnehmer dieser Aufgabe.");
    }
    final TaskParticipant participant = existing.get(0);
    if (participant.getExitKind() != null) {
      throw new EntityValidationException(
          "Der aktuelle Benutzer ist kein aktiver Teilnehmer dieser Aufgabe.");
    }

    // (4) Creator-Zweig (A2): HANDOVER+shouldStay=true erlaubt; sonst 409 (NACH Eingabepruefung).
    final boolean isCreator = participant.isCreatorFlag();
    if (isCreator && !(handover && shouldStay)) {
      throw new BusinessRuleException("Der Ersteller kann die Aufgabe nicht verlassen.");
    }

    // Intake #167: alle Reads VOR der ersten Schreibung (Lock-Reihenfolge wie removeParticipant).
    // Eine Lesung nach den eigenen Schreibungen wartet unter sperrendem READ COMMITTED auf die
    // X-gesperrten Zeilen eines parallelen Austritts, PUT oder Hinzufuegens fuer eine andere
    // Person derselben Aufgabe und verklemmt mit ihm (Deadlock 1205), bevor der
    // TASK-Versionskonflikt (409) greift.
    // (a) Uebergabeziele: Zeile Unique-Key-exakt (TEAM-Zeile oder fremdes Basis-TENANT_ID -> 409
    // ohne Mutation) und State, nach UUID sortiert wie die Schreibungen.
    final List<UUID> sortedTargets = dedupedTargets.stream().sorted().toList();
    final Map<UUID, Optional<TaskParticipant>> targetRows = new HashMap<>();
    final Map<UUID, List<TaskUserState>> targetStates = new HashMap<>();
    for (final UUID targetRef : sortedTargets) {
      targetRows.put(
          targetRef,
          findPersonRowByUniqueKey(
              taskId,
              targetRef,
              tenantId,
              tenantId,
              "Das Uebergabeziel kann nicht als Assignee gefuehrt werden: die vorhandene"
                  + " Teilnehmerzeile ist kein PERSON-Mitglied des Task-Mandanten."));
      targetStates.put(
          targetRef, userStateQueryRepository.findByTaskIdAndUserRef(taskId, targetRef));
    }
    // (b) State des Akteurs, wenn er austritt (Nicht-Creator ohne Verbleib).
    final boolean actorExits = !isCreator && !shouldStay;
    // Fremder Akteur: sein State liegt in seiner Firma X (Intake #153, Thema 5 Teil 2).
    final List<TaskUserState> actorStates =
        actorExits
            ? readStates(taskId, actorRef, tenantId, foreign ? foreignFirmTenantId : tenantId)
            : List.of();
    // (c) Leser fuer Bump und Signal: alle aktiven Leser und alle ausgetretenen Archivleser
    // (Intake #145/#166). Vor dem Austritt gelesen ist der Akteur noch aktiver Leser und wird
    // unten bei actorExits ohnehin aufgenommen; die Ziele ebenso. Die Menge ist dieselbe wie bei
    // einer Lesung nach den eigenen Schreibungen.
    final Map<Long, Set<UUID>> readerRefs = collectReadersByTenant(taskId, tenantId);
    // (d) Namen-Snapshot fuer die Historie (Benutzerstamm), wie beim Entfernen vor der ersten
    // Schreibung.
    // Fremder Akteur: sein Name kommt aus dem Benutzerstamm der Firma X.
    final Map<UUID, String> historyNames = new HashMap<>(resolveNames(dedupedTargets, actorRef));
    if (foreign) {
      resolveForeignRowNames(List.of(participant))
          .forEach((pair, name) -> historyNames.put(pair.ref(), name));
    }

    // Test-Seam (Intake #167): nach den Vorab-Reads, vor der ersten Schreibung (Handover-Ereignis
    // bzw. Teilnehmerzeile des Akteurs). Produktiv No-Op.
    onBeforeMembershipWritesForTest(taskId);

    final LocalDateTime now = LocalDateTime.now();
    final List<UUID> notifyTargets = new ArrayList<>();

    // (5) HANDOVER: das Ereignis (eigene Tabelle) steht vor allen Personen-Schreibungen.
    final Long handoverId;
    if (handover) {
      final TaskHandover event = new TaskHandover();
      event.setTenantId(tenantId);
      event.setTaskId(taskId);
      event.setFromRef(actorRef);
      event.setShouldStay(shouldStay);
      handoverId = handoverRepository.save(event).getId();
    } else {
      handoverId = null;
    }

    // (5)+(6) Ziele und Akteur in EINER nach UUID sortierten Folge (Intake #156 fuer die Ziele,
    // Codex-Review Runde 2 #167 fuer den Akteur): vorher schrieb der HANDOVER erst alle Ziele, dann
    // den Akteur; ein gleichzeitiger PUT mit denselben Personen in anderer Reihenfolge verklemmte
    // (Deadlock 1205, MembershipConcurrencyIT PUT_HANDOVER). dedupedTargets bleibt in
    // Eingabereihenfolge (Historie).
    final List<UUID> writeOrder = new ArrayList<>(sortedTargets);
    writeOrder.add(actorRef);
    writeOrder.sort(UUID::compareTo);
    for (final UUID personRef : writeOrder) {
      if (personRef.equals(actorRef)) {
        writeActorRoleChange(
            taskId, participant, handover, actorExits, now, actorStates, foreignFirmTenantId);
        // Test-Seam (Codex-Review Runde 2, #167): nach den Schreibungen je Person. Produktiv No-Op.
        onAfterPersonWriteForTest(taskId, actorRef);
        continue;
      }
      final UUID targetRef = personRef;
      final TaskHandoverTarget targetRow = new TaskHandoverTarget();
      targetRow.setTenantId(tenantId);
      targetRow.setHandoverId(handoverId);
      targetRow.setToRef(targetRef);
      handoverTargetRepository.save(targetRow);

      final boolean newlyAssigned =
          ensureAssignee(taskId, targetRef, tenantId, targetRows.get(targetRef));
      if (newlyAssigned) {
        // Das Ziel war kein aktiver Assignee und wird es jetzt: wie bei einer neuen Zuweisung per
        // PUT hebt das den Mute dieser Aufgabe fuer das Ziel auf (Folge von #158).
        userStateService.reactivateAsAssignee(
            taskId, targetRef, tenantId, targetStates.get(targetRef));
      } else {
        // Das Ziel war bereits aktiver Assignee: keine neue Zuweisung, der Mute bleibt bestehen.
        userStateService.reactivate(taskId, targetRef, tenantId, targetStates.get(targetRef));
      }
      notificationService.emit(
          targetRef,
          taskId,
          NotificationTypeCodes.HANDOVER,
          NotificationSeverityCodes.INFO,
          "Dir wurde die Aufgabe uebergeben.",
          task.getTitle(),
          actorRef);
      notifyTargets.add(targetRef);
      // Test-Seam (Codex-Review Runde 2, #167): nach den Schreibungen je Ziel. Produktiv No-Op.
      onAfterPersonWriteForTest(taskId, targetRef);
    }

    // Test-Seam (Intake #167): nach den eigenen Teilnehmer- und State-Schreibungen, vor Historie,
    // TASK-save und Bump. Produktiv No-Op.
    onAfterMembershipWritesForTest(taskId);

    // (7) History (Namen-Snapshot): "<AkteurName> -> <Ziel-Namen>".
    recordHandoverHistory(
        taskId, tenantId, actorRef, dedupedTargets, handover, shouldStay, historyNames);

    // (8)+(9) LAST_ACTIVITY_AT-Bump VOR dem versionierten TASK-save. Der TASK-VERSION-Bump
    // serialisiert bei JEDEM erfolgreichen Austritt/Handover gegen nebenlaeufiges PUT/exit; der
    // Verlierer bricht mit BusinessRuleException (409) ab und committet NICHTS.
    task.setLastActivityAt(now);
    taskRepository.save(task);

    // (10) Selbstbestaetigungs-Notify an den Akteur; fuer einen fremden Akteur in seiner Firma X
    // (Intake #153, Thema 5 Teil 2), nach den Benachrichtigungen an die Ziele aus D.
    if (handover) {
      final String confirmation =
          shouldStay
              ? "Du hast die Aufgabe uebergeben."
              : "Du hast die Aufgabe uebergeben und verlassen.";
      if (foreign) {
        personalScope.emit(
            foreignFirmTenantId,
            actorRef,
            taskId,
            NotificationTypeCodes.HANDOVER,
            NotificationSeverityCodes.INFO,
            confirmation,
            task.getTitle(),
            actorRef);
      } else {
        notificationService.emit(
            actorRef,
            taskId,
            NotificationTypeCodes.HANDOVER,
            NotificationSeverityCodes.INFO,
            confirmation,
            task.getTitle(),
            actorRef);
      }
    }

    // (11) Betroffene Menge bestimmen: Akteur (bei Austritt) + alle Handover-Ziele + ALLE nach dem
    // Exit/Handover verbleibenden aktiven Teilnehmer der Aufgabe. Diese Menge dient GEMEINSAM dem
    // Generation-Bump (atomar in dieser Tx) UND dem after-commit Invalidate - dieselbe Menge, ein
    // einziger Bump je Benutzer (HashSet dedupliziert Ziele/Akteur, die sonst mehrfach gebumpt
    // wuerden).
    final Map<Long, Set<UUID>> affected = readerRefs;
    // Fremder Akteur (Intake #153, Thema 5 Teil 2): als (Firma X, UUID) gefuehrt, nicht als (D,
    // UUID); ein Leser in D mit gleicher UUID behaelt Bump und Signal.
    if (actorExits) {
      PersonalScope.addActorReader(
          affected, tenantId, foreign ? foreignFirmTenantId : null, actorRef);
    }
    notifyTargets.forEach(ref -> addReader(affected, tenantId, ref));

    // Finding 2 / Option B / Codex #6: Generation JEDES betroffenen aktiven Teilnehmers ATOMAR in
    // dieser Tx bumpen - nicht nur Akteur + Ziele. Der TASK-LAST_ACTIVITY_AT-Bump (oben, now())
    // verschiebt die aktive Keyset-Position (asOf, LAST_ACTIVITY_AT, externalId) fuer JEDEN
    // verbleibenden aktiven Teilnehmer; zusaetzlich aendert der Rollenwechsel die
    // participantSummaries. Ein alter aktiver Cursor eines verbleibenden Teilnehmers lieferte sonst
    // stale 200 (Skip/Dupe) statt 410. Der Akteur wird nur bei tatsaechlichem Austritt (actorExits)
    // gebumpt - bei shouldStay/Creator-Verbleib bleibt er aktiver Teilnehmer und ist bereits ueber
    // die findActiveUserRefsByTaskId-Menge erfasst.
    // Deadlock-Robustheit (Codex #6): die (ungeordnete HashSet-)Menge ueber den zentralen Helfer in
    // DETERMINISTISCH SORTIERTER Ref-Reihenfolge bumpen - NACH dem TASK-save (oben, taskRepository.
    // save), sodass ueberall zuerst die TASK-Zeile und dann die TASK_INBOX_GENERATION-Zeilen
    // gesperrt
    // werden und parallele Membership-Mutationen mit ueberlappenden Teilnehmern die
    // Generation-Zeilen
    // in gleicher Reihenfolge sperren (keine ueberkreuzte Lock-Order).
    // Genau ein Aufruf je Transaktion ueber alle Mandanten (PersonalScope); das Signal folgt
    // strikt after-commit fuer dieselbe Menge.
    personalScope.bumpAndSignal(affected);

    log.info(
        "AssigneeService.exit: Akteur {} hat Aufgabe {} (id={}) {} (EXIT_KIND={}, shouldStay={},"
            + " Ziele={}) in Mandant {}.",
        actorRef,
        taskExternalId,
        taskId,
        handover ? "uebergeben" : "verlassen",
        actorExits ? input.exitKind() : null,
        shouldStay,
        dedupedTargets.size(),
        tenantId);
  }

  /**
   * Schreibt den Rollenwechsel des Akteurs in {@link #exit} (Schritt 6): {@code
   * ASSIGNEE_FLAG=false} immer (auch Creator); bei echtem Austritt (Nicht-Creator ohne Verbleib)
   * zusaetzlich {@code EXIT_KIND}, {@code EXIT_AT} und {@code UNSUBSCRIBED_AT} im vorab gelesenen
   * State. Laeuft in der gemeinsamen UUID-Folge mit den Uebergabezielen (Codex-Review Runde 2,
   * #167).
   *
   * <p>VERSION-Guard auf der Teilnehmerzeile: der Verlierer eines Wettlaufs bekommt 409, bei
   * tatsaechlichem Doppel-Austritt neutral 400 (Invariante: keine zweite Erfolgsantwort). Nur
   * dieser Fehlerzweig liest die Zeile erneut.
   *
   * @param taskId interne Aufgaben-ID
   * @param participant die vorab gelesene, aktive Teilnehmerzeile des Akteurs
   * @param handover {@code true} bei HANDOVER
   * @param actorExits {@code true}, wenn der Akteur austritt
   * @param now Zeitpunkt des Austritts
   * @param actorStates vorab gelesener State des Akteurs (leer, wenn er keinen hat oder nicht
   *     austritt)
   * @param foreignFirmTenantId Firma X eines fremden Akteurs, {@code null} im eigenen Pfad
   */
  private void writeActorRoleChange(
      final Long taskId,
      final TaskParticipant participant,
      final boolean handover,
      final boolean actorExits,
      final LocalDateTime now,
      final List<TaskUserState> actorStates,
      final Long foreignFirmTenantId) {
    participant.setAssigneeFlag(false);
    if (actorExits) {
      participant.setExitKind(handover ? ExitKind.HANDOVER : ExitKind.UNSUBSCRIBED);
      participant.setExitAt(now);
    }
    try {
      participantQueryRepository.save(participant);
    } catch (final BusinessRuleException concurrentConflict) {
      final List<TaskParticipant> recheck =
          findActorRows(taskId, participant.getParticipantRef(), foreignFirmTenantId);
      if (recheck.isEmpty() || recheck.get(0).getExitKind() != null) {
        throw new EntityValidationException(
            "Der aktuelle Benutzer ist kein aktiver Teilnehmer dieser Aufgabe.");
      }
      throw concurrentConflict;
    }
    if (actorExits && !actorStates.isEmpty()) {
      final TaskUserState state = actorStates.get(0);
      state.setUnsubscribedAt(now);
      if (foreignFirmTenantId == null) {
        userStateQueryRepository.save(state);
      } else {
        // Fremder Akteur (Teil 2): Abmeldung in seiner Firma X.
        personalScope.inTenantOf(foreignFirmTenantId, () -> userStateQueryRepository.save(state));
      }
    }
  }

  /**
   * Stellt sicher, dass {@code targetRef} aktiver Assignee der Aufgabe ist (BE-7, SPEC F3 +
   * Standard-Selfservice Slice 4 ensureAssignee-Auswahlvertrag, Auflage 2/8).
   *
   * <p><b>Unique-Key-exakte Auswahl (NICHT lose {@code findByTaskIdAndParticipantRef}+{@code
   * get(0)}):</b> der Aufrufer liest vorab ueber {@link
   * TaskParticipantQueryRepository#findRowByUniqueKey} auf den V3-Unique-Key {@code (TASK_ID,
   * PARTICIPANT_TENANT_ID=task-tenant, PARTICIPANT_REF)} - per Index genau {@code <=1} Zeile - OHNE
   * {@code ENTITY_STATUS}-/{@code EXIT_KIND}-/{@code PARTICIPANT_KIND}-Filter (sonst wuerde eine zu
   * reaktivierende inaktive/ausgetretene Zeile verfehlt). Die {@code <=1} Zeile wird dann
   * klassifiziert:
   *
   * <ul>
   *   <li><b>vorhanden, {@code PARTICIPANT_KIND='PERSON'} UND Basis-{@code
   *       TENANT_ID}=task-tenant</b> (Status/Exit egal: aktiv/exited/inaktiv) -> VOLL reaktivieren:
   *       {@code ASSIGNEE_FLAG= PARTICIPANT_FLAG=1}, {@code EXIT_KIND/EXIT_AT=null}, {@code
   *       ENTITY_STATUS='ACTIVE'} (auch eine inaktive/exited PERSON wird voll auf aktiv gehoben -
   *       kein 204 ohne aktiven Assignee).
   *   <li><b>vorhanden, aber {@code PARTICIPANT_KIND='TEAM'} ODER Basis-{@code TENANT_ID} !=
   *       task-tenant</b> -> <b>409, KEINE Mutation</b> ({@link BusinessRuleException},
   *       fail-closed; ein PERSON-Insert waere per Unique-Key unmoeglich, stilles Flippen wuerde
   *       ungueltige Membership hinterlassen).
   *   <li><b>keine Zeile</b> (Unique-Key frei) -> NEUE PERSON-Zeile mit {@code TENANT_ID =
   *       PARTICIPANT_TENANT_ID = task-tenant}, {@code ENTITY_STATUS='ACTIVE'}, Assignee INSERT.
   * </ul>
   *
   * <p><b>Konflikt-Recheck (volle Invariante):</b> bei gleich-Ref-Race ({@link
   * BusinessRuleException} aus {@code save}) ist ein idempotenter SKIP nur dann zulaessig, wenn der
   * Re-Read die VOLLE Membership-Invariante bestaetigt ({@code PARTICIPANT_KIND='PERSON' AND
   * TENANT_ID=task-tenant AND PARTICIPANT_TENANT_ID=task-tenant AND ASSIGNEE_FLAG=1 AND EXIT_KIND
   * IS NULL AND ENTITY_STATUS='ACTIVE'}); sonst Konflikt weiterwerfen -> voller Rollback (kein 204
   * ohne gueltigen aktiven Assignee).
   *
   * @param taskId interne Aufgaben-ID
   * @param targetRef UUID des Uebergabeziels
   * @param tenantId Task-Mandant (= PARTICIPANT_TENANT_ID der zu haltenden/neu anzulegenden Zeile)
   * @param existing vom Aufrufer vor der ersten Schreibung gelesene Zeile ({@link
   *     #findPersonRowByUniqueKey}, leer bei freiem Unique-Key; Intake #167)
   * @return {@code true}, wenn das Ziel vorher KEIN aktiver Assignee war und es durch diesen Aufruf
   *     (neu angelegt oder reaktiviert) wird, also eine neue Zuweisung vorliegt; {@code false},
   *     wenn es bereits aktiver Assignee war (aktiv = {@code ASSIGNEE_FLAG=1}, {@code EXIT_KIND}
   *     null, {@code ENTITY_STATUS='ACTIVE'}, wie {@code findActiveAssigneesByTaskId})
   * @throws BusinessRuleException 409 fail-closed, wenn die Unique-Key-Zeile TEAM ist oder ein
   *     fremdes Basis-{@code TENANT_ID} traegt (Laufzeit-Vertrag, keine Mutation); ODER bei einem
   *     nebenlaeufigen Konflikt, dessen Re-Read die volle Invariante NICHT bestaetigt
   */
  private boolean ensureAssignee(
      final Long taskId,
      final UUID targetRef,
      final long tenantId,
      final Optional<TaskParticipant> existing) {
    // Die Zeile hat der Aufrufer VORAB Unique-Key-exakt gelesen ({@link #findPersonRowByUniqueKey},
    // ohne Status/EXIT/KIND-Filter, Intake #167: vor der ersten Schreibung): <=1 Zeile unabhaengig
    // vom Basis-TENANT_ID; TEAM-Zeile ODER fremdes Basis-TENANT_ID ist dort schon 409 ohne
    // Mutation (ensureAssignee-Auswahlvertrag). Die Klassifikation (reaktivieren vs. INSERT)
    // erfolgt hier.
    final TaskParticipant p;
    // War das Ziel vor diesem Aufruf schon aktiver Assignee? (Zustand VOR der Mutation)
    boolean wasActiveAssignee = false;
    if (existing.isPresent()) {
      final TaskParticipant row = existing.get();
      // PERSON + Basis-TENANT_ID=task-tenant (aktiv/exited/inaktiv egal): VOLL reaktivieren.
      wasActiveAssignee =
          row.isAssigneeFlag()
              && row.getExitKind() == null
              && row.getEntityState() == EntityState.ACTIVE;
      p = row;
      activateAsAssignee(p);
    } else {
      // Unique-Key frei -> neue PERSON-Assignee-Zeile (TENANT_ID = PARTICIPANT_TENANT_ID =
      // task-tenant).
      p = newPersonRow(taskId, targetRef, tenantId, tenantId, true);
    }
    // Test-Seam: deterministische Synchronisation der Ziel-Race-ITs ZWISCHEN Vorab-Read und save.
    onBeforeHandoverAssigneeSaveForTest(taskId, targetRef);
    try {
      participantQueryRepository.save(p);
    } catch (final BusinessRuleException conflict) {
      final List<TaskParticipant> recheck =
          participantQueryRepository.findRowByUniqueKey(taskId, targetRef);
      if (recheck.isEmpty()) {
        throw conflict;
      }
      final TaskParticipant winner = recheck.get(0);
      // Volle Membership-Invariante als akzeptabler SKIP (nicht nur Flag/EXIT_KIND): PERSON,
      // task-tenant (Basis + PARTICIPANT_TENANT_ID), ASSIGNEE_FLAG=1, EXIT_KIND null, ENTITY_STATUS
      // ACTIVE. Ein nebenlaeufiger Gewinner, der nur Flag/EXIT_KIND erfuellt, aber falschen
      // PARTICIPANT_TENANT_ID/KIND/Basis-Tenant hat, ist KEIN akzeptabler SKIP.
      if (winner.getParticipantKind() == ParticipantKind.PERSON
          && Objects.equals(tenantId, winner.getTenantId())
          && Objects.equals(tenantId, winner.getParticipantTenantId())
          && winner.isAssigneeFlag()
          && winner.getExitKind() == null
          && winner.getEntityState() == EntityState.ACTIVE) {
        log.debug(
            "AssigneeService.ensureAssignee: nebenlaeufiger Ziel-Konflikt fuer Task {} Ref {} -"
                + " idempotenter SKIP (Gewinner erfuellt volle Assignee-Invariante).",
            taskId,
            targetRef);
        return !wasActiveAssignee;
      }
      // z.B. paralleles reines-Teilnehmer-Add (ASSIGNEE_FLAG=false) oder Anomalie-Zeile -> KEIN
      // akzeptabler Zustand fuer ein Handover-Ziel: Konflikt weiterwerfen -> voller Rollback.
      throw conflict;
    }
    return !wasActiveAssignee;
  }

  /**
   * Gemeinsamer Zeilen-Lookup aller Pfade, die eine Person zur Aufgabe aufnehmen oder ihr die
   * Assignee-Rolle geben ({@link #updateAssignees}, {@link #addSingleParticipant} und {@link
   * #ensureAssignee}; Intake #156 und #163).
   *
   * <p>Sucht Unique-Key-exakt ueber {@link TaskParticipantQueryRepository#findRowByUniqueKey}
   * ({@code TASK_ID, PARTICIPANT_TENANT_ID = Task-Mandant, PARTICIPANT_REF}, ohne {@code
   * ENTITY_STATUS}-, {@code EXIT_KIND}- und {@code PARTICIPANT_KIND}-Filter), damit auch eine
   * ausgetretene oder {@code DEACTIVE}-Zeile gefunden wird. Der lose Lookup {@code
   * findByTaskIdAndParticipantRef} liest nur {@code ENTITY_STATUS='ACTIVE'}; mit ihm bliebe eine
   * {@code DEACTIVE}-Zeile unsichtbar, der folgende Insert braeche den V3-Unique-Key und der ganze
   * Aufruf endete mit 409.
   *
   * <p>Eine gefundene Zeile, die keine PERSON-Zeile des Task-Mandanten ist (TEAM-Zeile oder fremdes
   * Basis-{@code TENANT_ID}), wird nicht angefasst: der Aufruf scheitert fail-closed mit 409, denn
   * ein PERSON-Insert waere per Unique-Key unmoeglich und ein stilles Umschreiben hinterliesse eine
   * ungueltige Mitgliedschaft. Die Klassifikation der gueltigen Zeile (aktiv, ausgetreten, inaktiv)
   * und die Folgen bleiben beim Aufrufer.
   *
   * @param taskId interne Aufgaben-ID
   * @param ref UUID der Person
   *     <p>Fremde Teilnehmer (Intake #153, Thema 5, {@code firmTenantId != tenantId}) werden ueber
   *     {@link TaskParticipantQueryRepository#findForeignRowByUniqueKey} mit ihrer Firma als {@code
   *     PARTICIPANT_TENANT_ID} gesucht; dieselbe Pruefung (PERSON, Basis-{@code TENANT_ID} =
   *     Task-Mandant).
   * @param taskId interne Aufgaben-ID
   * @param ref UUID der Person
   * @param tenantId Task-Mandant
   * @param firmTenantId Firma der Person ({@code PARTICIPANT_TENANT_ID}); gleich {@code tenantId}
   *     fuer mandantengleiche Personen
   * @param rejectionMessage Meldung der 409, wenn die vorhandene Zeile keine PERSON-Zeile des
   *     Task-Mandanten ist
   * @return die vorhandene PERSON-Zeile des Task-Mandanten (Status und Austritt beliebig) oder
   *     leer, wenn der Unique-Key frei ist
   * @throws BusinessRuleException 409 ohne Mutation bei TEAM-Zeile oder fremdem Basis-{@code
   *     TENANT_ID}
   */
  private Optional<TaskParticipant> findPersonRowByUniqueKey(
      final Long taskId,
      final UUID ref,
      final long tenantId,
      final long firmTenantId,
      final String rejectionMessage) {
    final List<TaskParticipant> rows =
        firmTenantId == tenantId
            ? participantQueryRepository.findRowByUniqueKey(taskId, ref)
            : participantQueryRepository.findForeignRowByUniqueKey(taskId, firmTenantId, ref);
    if (rows.isEmpty()) {
      return Optional.empty();
    }
    final TaskParticipant row = rows.get(0);
    if (row.getParticipantKind() != ParticipantKind.PERSON
        || !Objects.equals(tenantId, row.getTenantId())) {
      throw new BusinessRuleException(rejectionMessage);
    }
    return Optional.of(row);
  }

  /**
   * Hebt eine vorhandene PERSON-Zeile voll auf aktiven Assignee: {@code ASSIGNEE_FLAG} und {@code
   * PARTICIPANT_FLAG} gesetzt, Austritt geloescht, {@code ENTITY_STATUS='ACTIVE'}. Speichert nicht;
   * genutzt von {@link #updateAssignees} und {@link #ensureAssignee}.
   *
   * @param p die zu reaktivierende Teilnehmerzeile
   */
  private static void activateAsAssignee(final TaskParticipant p) {
    p.setAssigneeFlag(true);
    p.setParticipantFlag(true);
    p.setExitKind(null);
    p.setExitAt(null);
    p.setEntityState(EntityState.ACTIVE);
  }

  /**
   * Neue PERSON-Teilnehmerzeile im Task-Mandanten ({@code TENANT_ID} = Task-Mandant, {@code
   * PARTICIPANT_TENANT_ID} = Firma der Person; bei mandantengleichen Personen gleich, bei fremden
   * Teilnehmern die betreute Firma, Intake #153, Thema 5), nie Ersteller, immer Teilnehmer;
   * Assignee nach {@code assignee}. Speichert nicht.
   *
   * @param taskId interne Aufgaben-ID
   * @param ref UUID der Person
   * @param tenantId Task-Mandant
   * @param firmTenantId Firma der Person ({@code PARTICIPANT_TENANT_ID})
   * @param assignee {@code true} fuer eine Zuweisung, {@code false} fuer einen reinen Teilnehmer
   * @return die neue, ungespeicherte Zeile
   */
  private static TaskParticipant newPersonRow(
      final Long taskId,
      final UUID ref,
      final long tenantId,
      final long firmTenantId,
      final boolean assignee) {
    final TaskParticipant p = new TaskParticipant();
    p.setTenantId(tenantId);
    p.setTaskId(taskId);
    p.setParticipantRef(ref);
    p.setParticipantKind(ParticipantKind.PERSON);
    p.setParticipantTenantId(firmTenantId);
    p.setCreatorFlag(false);
    p.setAssigneeFlag(assignee);
    p.setParticipantFlag(true);
    return p;
  }

  /**
   * Test-Seam (Default No-Op): Haken ZWISCHEN Vorab-Read und save in {@link #ensureAssignee}.
   * Ermoeglicht deterministische Ziel-Race-ITs (BE-7 IT6). Produktiv ein No-Op.
   *
   * @param taskId interne Aufgaben-ID
   * @param targetRef UUID des Uebergabeziels
   */
  protected void onBeforeHandoverAssigneeSaveForTest(final Long taskId, final UUID targetRef) {
    // No-Op im Produktivbetrieb.
  }

  /**
   * Test-Seam (Default No-Op): Haken am ANFANG von {@link #exit} - direkt nach dem Laden der
   * Aufgabe (VERSION erfasst) und VOR jeder Mutation. Ermoeglicht deterministische
   * Versions-Verlierer-ITs (BE-7 IT7): ein nebenlaeufiger Gewinner (Exit/PUT/Handover) committet,
   * waehrend der Verlierer hier pausiert und noch KEINE Schreibsperren haelt (der {@code
   * requireTask}-SELECT gibt seine Shared-Locks statement-weise frei) - so entsteht KEIN
   * Wartezyklus/Deadlock. Nach der Fortsetzung trifft der Verlierer beim versionierten {@code
   * taskRepository.save} die stale VERSION -> 409 + voller Rollback. Produktiv ein No-Op.
   *
   * @param taskId interne Aufgaben-ID
   */
  protected void onBeforeExitMutationForTest(final Long taskId) {
    // No-Op im Produktivbetrieb.
  }

  /**
   * Test-Seam (Default No-Op): Haken in {@link #removeParticipant(UUID, UUID, UUID)} NACH allen
   * Reads (Akteur, Ziel, State der entfernten Person, Namen, Leser fuer Bump und Signal) und VOR
   * der ersten Schreibung. Die Transaktion haelt hier keine Schreibsperren. Ermoeglicht dem
   * Nebenlaeufigkeits-IT (Review #145 Runde 2), zwei Entfernungen verschiedener Personen derselben
   * Aufgabe an diesem Punkt zu synchronisieren und so zu belegen, dass nach der ersten Schreibung
   * keine Lesung mehr auf die Zeilen der anderen wartet. Im Produktivbetrieb ein No-Op.
   *
   * @param taskId interne Aufgaben-ID
   * @param participantRef UUID der zu entfernenden Person
   */
  protected void onBeforeRemoveMutationForTest(final Long taskId, final UUID participantRef) {
    // No-Op im Produktivbetrieb.
  }

  /**
   * Test-Seam (Default No-Op, Intake #167): Haken in {@link #updateAssignees}, {@link
   * #addParticipants} und {@link #exit} NACH den Vorab-Reads und VOR der ersten Schreibung
   * (Teilnehmer, State, Handover-Ereignis). Nach der Lock-Reihenfolge der Karte {@code
   * participants-actions} stehen hier alle Reads hinter dem Akteur, auch die Leser fuer Bump und
   * Signal; die Transaktion haelt noch keine Schreibsperren. Der Nebenlaeufigkeits-IT ({@code
   * MembershipConcurrencyIT}) synchronisiert zwei Aufrufe fuer verschiedene Personen derselben
   * Aufgabe an diesem Punkt (Sync 1). Im Produktivbetrieb ein No-Op.
   *
   * @param taskId interne Aufgaben-ID
   */
  protected void onBeforeMembershipWritesForTest(final Long taskId) {
    // No-Op im Produktivbetrieb.
  }

  /**
   * Test-Seam (Default No-Op, Intake #167): Haken in {@link #updateAssignees}, {@link
   * #addParticipants} und {@link #exit} NACH den eigenen Teilnehmer- und State-Schreibungen und VOR
   * Historie, Benachrichtigung, TASK-save und Generation-Bump. Das gilt auch in {@link
   * #addParticipants}: der Aufnahme-Kern {@link #admitParticipants} schreibt keinen Verlauf, die
   * Verlaufseintraege folgen erst nach diesem Seam (Intake #180, wie im PUT), weil jede
   * Verlaufszeile eine KSF-Sequenz mit optimistischer Sperre vergibt; schrieben zwei verzahnte
   * Aufnahmen schon vor Sync 2 Verlauf, scheiterte die Vergabe an einem Sequenzkonflikt. Die
   * Transaktion haelt hier ihre X-Sperren auf den eigenen Mitgliedschafts-Zeilen. Der
   * Nebenlaeufigkeits-IT ({@code MembershipConcurrencyIT}) laesst an diesem Punkt (Sync 2) beide
   * Transaktionen ihre Sperren gleichzeitig halten; danach darf keine Lesung mehr auf die Zeilen
   * der anderen warten, sonst verklemmen beide (Deadlock 1205). Im Produktivbetrieb ein No-Op.
   *
   * @param taskId interne Aufgaben-ID
   */
  protected void onAfterMembershipWritesForTest(final Long taskId) {
    // No-Op im Produktivbetrieb.
  }

  /**
   * Test-Seam (Default No-Op, Codex-Review #167): Haken im Aufnahme-Kern {@link #admitParticipants}
   * NACH der Aufnahme einer Person und VOR den Reads der naechsten (auch nach der letzten). Die
   * Transaktion haelt hier die X-Sperren der bisher aufgenommenen Personen. Der
   * Nebenlaeufigkeits-IT ({@code MembershipConcurrencyIT}) verzahnt daran zwei Aufnahmen mit je
   * zwei Personen: beide haben ihre erste Person geschrieben, bevor eine die Zeilen ihrer zweiten
   * liest. Gilt auch fuer die Aufnahme per Erwaehnung ({@link #addAsParticipants}, {@code
   * CommentService#createComment}). Im Produktivbetrieb ein No-Op.
   *
   * @param taskId interne Aufgaben-ID
   * @param ref UUID der gerade verarbeiteten Person
   */
  protected void onAfterParticipantAddForTest(final Long taskId, final UUID ref) {
    // No-Op im Produktivbetrieb.
  }

  /**
   * Test-Seam (Default No-Op, Codex-Review Runde 2 #167): Haken in {@link #updateAssignees} und
   * {@link #exit} NACH den Schreibungen einer Person (Teilnehmerzeile, State, Benachrichtigung) und
   * VOR der naechsten Person: im PUT nach jeder hinzukommenden und jeder abgewaehlten Person, beim
   * HANDOVER nach jedem Ziel. Die Transaktion haelt hier die X-Sperren der bisher geschriebenen
   * Personen. Der Nebenlaeufigkeits-IT ({@code MembershipConcurrencyIT}, PUT gegen HANDOVER)
   * verzahnt daran zwei Pfade, die dieselben Personen in verschiedener Reihenfolge schreiben. Im
   * Produktivbetrieb ein No-Op.
   *
   * @param taskId interne Aufgaben-ID
   * @param ref UUID der gerade geschriebenen Person
   */
  protected void onAfterPersonWriteForTest(final Long taskId, final UUID ref) {
    // No-Op im Produktivbetrieb.
  }

  /**
   * Schreibt den Handover-/Austritts-Historieneintrag mit Namen-Snapshot (SPEC v3 Schritt 7). Refs
   * bleiben im Ereignis; die Namen hat der Aufrufer vor der ersten Schreibung aufgeloest ({@link
   * #resolveNames}, Intake #167). Faellt ein Name aus, wird die Ref als Fallback verwendet.
   */
  private void recordHandoverHistory(
      final Long taskId,
      final long tenantId,
      final UUID actorRef,
      final Set<UUID> targets,
      final boolean handover,
      final boolean shouldStay,
      final Map<UUID, String> names) {
    final String text =
        shouldStay ? "hat die Aufgabe uebergeben" : "hat die Aufgabe uebergeben und verlassen";
    final String unsubscribeText = "hat die Aufgabe verlassen";

    final String actorName = names.getOrDefault(actorRef, actorRef.toString());

    final String detail;
    if (handover) {
      final String targetNames =
          targets.isEmpty()
              ? "(keine Ziele)"
              : targets.stream()
                  .map(ref -> names.getOrDefault(ref, ref.toString()))
                  .collect(Collectors.joining(", "));
      detail = actorName + " -> " + targetNames;
    } else {
      detail = actorName;
    }
    taskHistoryService.record(
        taskId, tenantId, actorRef, handover ? text : unsubscribeText, detail);
  }

  /** Loest die Anzeigenamen fuer Akteur + Ziele in EINER Abfrage auf (Namen-Snapshot). */
  private Map<UUID, String> resolveNames(final Set<UUID> targets, final UUID actorRef) {
    final Set<UUID> all = new LinkedHashSet<>(targets);
    all.add(actorRef);
    return resolveDisplayNames(all);
  }

  /**
   * Loest die Anzeigenamen der Personen in EINER Abfrage des Benutzerstamms auf (Namen-Snapshot).
   * Benutzer werden in jedem Status gelesen; ohne Namen (auch leer) steht die UUID als Name.
   *
   * @param refs die Personen (nicht leer, sonst entstuende ein leeres {@code IN ()})
   * @return Anzeigename je bekannter Person des Mandanten
   */
  private Map<UUID, String> resolveDisplayNames(final Collection<UUID> refs) {
    return displayNames(userReadRepository.findByUuidsAnyStatus(refs));
  }

  /**
   * Aktive Ziele fuer Aufnahme und Zuweisung; der Namen-Snapshot dient zugleich der Validierung.
   */
  private Map<UUID, String> resolveActiveDisplayNames(final Collection<UUID> refs) {
    return displayNames(userReadRepository.findActiveByUuids(refs));
  }

  private static Map<UUID, String> displayNames(final List<User> users) {
    return users.stream()
        .filter(u -> u.getUuid() != null)
        .collect(
            Collectors.toMap(
                User::getUuid,
                u -> {
                  final String fullName = u.getFullName();
                  return fullName == null || fullName.isBlank() ? u.getUuid().toString() : fullName;
                },
                (a, b) -> a));
  }

  /**
   * Vereinigt die Firmenangaben einer Eingabe je Person (Thema {@code
   * tm-multi-firm-participation}): den Eintrag im Firmenfeld (Nutzer-UUID auf Firmen-UUID) und alle
   * Paare (Person, Firma). Personen ohne jede Firmenangabe fehlen.
   *
   * @param firmByRef Firmenfeld der Eingabe (geprueft, nie null)
   * @param memberships Paare der Eingabe (geprueft, nie null)
   * @return Firmen-UUIDs je Person, Personen und Firmen aufsteigend sortiert
   */
  static TreeMap<UUID, Set<UUID>> requestedFirms(
      final Map<UUID, UUID> firmByRef, final List<MembershipTarget> memberships) {
    final TreeMap<UUID, Set<UUID>> requested = new TreeMap<>();
    firmByRef.forEach(
        (ref, firm) -> requested.computeIfAbsent(ref, r -> new TreeSet<>()).add(firm));
    for (final MembershipTarget membership : memberships) {
      requested
          .computeIfAbsent(membership.userRef(), r -> new TreeSet<>())
          .add(membership.firmId());
    }
    return requested;
  }

  /**
   * Ermittelt die Ziele einer Aufnahme oder Zuweisung mit Firmenangabe (Intake #153, Thema 5;
   * mehrere Firmen je Person seit Thema {@code tm-multi-firm-participation}).
   *
   * <p>Je genannter Firma: Firmen-UUID per {@link FirmReadRepository#findTenantIdByUuid} unter
   * {@code runAsSystem} aufloesen (unbekannt: 400). Die interne Firmen-ID steht in {@link
   * ForeignTargets#firms()}, auch wenn sie der Mandant der Aufgabe ist. Jede andere Firma ist
   * fremd; {@link ForeignParticipantPolicy#mayAdmit} wird einmal je Firma gefragt. Die Personen
   * einer zugelassenen Firma werden in EINER Abfrage unter dem Mandanten der Firma ({@link
   * FirmTenantScope}) im Benutzerstamm gesucht ({@code findActiveByUuids}), der Anzeigename kommt
   * von dort. Nicht zugelassene oder nicht gefundene Paare fehlen in {@link
   * ForeignTargets#names()}; der Aufrufer meldet sie mit 400. Alle Reads stehen vor der ersten
   * Schreibung des Aufrufers.
   *
   * @param requested Firmen-UUIDs je Person ({@link #requestedFirms}), nie null
   * @param tenantId Mandant der Aufgabe
   * @return die Ziele; {@link ForeignTargets#NONE} ohne Firmenangabe
   * @throws EntityValidationException eine Firmen-UUID ist unbekannt (400)
   */
  private ForeignTargets resolveForeignTargets(
      final Map<UUID, Set<UUID>> requested, final long tenantId) {
    if (requested.isEmpty()) {
      return ForeignTargets.NONE;
    }
    final Map<UUID, Long> firmIds = new HashMap<>();
    final Map<Long, Boolean> admittedFirms = new HashMap<>();
    final Map<UUID, Set<Long>> firms = new HashMap<>();
    final Map<Long, UUID> firmUuids = new TreeMap<>();
    final Map<Long, List<UUID>> admittedRefs = new TreeMap<>();
    for (final Map.Entry<UUID, Set<UUID>> request : requested.entrySet()) {
      final UUID ref = request.getKey();
      for (final UUID firmUuid : request.getValue()) {
        Long firmId = firmIds.get(firmUuid);
        if (firmId == null) {
          firmId =
              TenantContextHolder.runAsSystem(() -> firmReadRepository.findTenantIdByUuid(firmUuid))
                  .orElseThrow(
                      () -> new EntityValidationException("Unbekannte Firma: " + firmUuid));
          firmIds.put(firmUuid, firmId);
        }
        final long firm = firmId;
        firms.computeIfAbsent(ref, r -> new TreeSet<>()).add(firm);
        if (firm == tenantId) {
          continue;
        }
        if (admittedFirms.computeIfAbsent(
            firm, f -> foreignParticipantPolicy.mayAdmit(tenantId, f))) {
          firmUuids.put(firm, firmUuid);
          admittedRefs.computeIfAbsent(firm, f -> new ArrayList<>()).add(ref);
        }
      }
    }
    final Map<Recipient, String> names = new HashMap<>();
    for (final Map.Entry<Long, List<UUID>> entry : admittedRefs.entrySet()) {
      final long firm = entry.getKey();
      FirmTenantScope.call(
              firmUuids.get(firm), firm, () -> resolveActiveDisplayNames(entry.getValue()))
          .forEach((ref, name) -> names.put(new Recipient(firm, ref), name));
    }
    return new ForeignTargets(firms, names);
  }

  /**
   * Anzeigenamen fremder Teilnehmer aus dem Benutzerstamm ihrer Firma (Intake #153, Thema 5): je
   * Firma ({@code PARTICIPANT_TENANT_ID} der Zeilen) die Firmen-UUID per {@link
   * FirmReadRepository#findUuidByTenantIdAnyStatus} unter {@code runAsSystem}, dann {@code
   * findByUuidsAnyStatus} unter dem Mandanten der Firma. Auch bei inaktiver Firma und
   * ausgeschiedener Person bleibt der Name im Verlauf erhalten. Ohne Zeilen keine Lesung.
   *
   * @param rows fremde Teilnehmerzeilen
   * @return Anzeigename je gefundenem Paar (Firma der Zeile, Person)
   */
  private Map<Recipient, String> resolveForeignRowNames(final Collection<TaskParticipant> rows) {
    if (rows.isEmpty()) {
      return Map.of();
    }
    final Map<Long, List<UUID>> refsByFirm = new TreeMap<>();
    for (final TaskParticipant row : rows) {
      refsByFirm
          .computeIfAbsent(row.getParticipantTenantId(), f -> new ArrayList<>())
          .add(row.getParticipantRef());
    }
    final Map<Recipient, String> names = new HashMap<>();
    for (final Map.Entry<Long, List<UUID>> entry : refsByFirm.entrySet()) {
      final long firm = entry.getKey();
      final Optional<UUID> firmUuid =
          TenantContextHolder.runAsSystem(
              () -> firmReadRepository.findUuidByTenantIdAnyStatus(firm));
      if (firmUuid.isEmpty()) {
        continue;
      }
      FirmTenantScope.call(firmUuid.get(), firm, () -> resolveDisplayNames(entry.getValue()))
          .forEach((ref, name) -> names.put(new Recipient(firm, ref), name));
    }
    return names;
  }

  /**
   * Detail eines Verlaufseintrags zu einer Beteiligung (Intake #180; je Firma seit Thema {@code
   * tm-multi-firm-participation}): der Name der Person aus dem Namen-Snapshot ihrer Firma. Fehlt er
   * dort (die Person ist in dieser Firma unbekannt), gilt ihr Name aus einer anderen Firma, wie vor
   * der Umstellung auf Paare, als der Snapshot je UUID galt (kleinste Firma zuerst, damit der
   * Verlauf stabil bleibt). Ohne jeden Namen steht ihre UUID da. Gekuerzt auf die Spaltenbreite von
   * {@code CHANGE_DETAIL}.
   *
   * @param pair Beteiligung (Firma, Person)
   * @param names Namen-Snapshot je Beteiligung
   * @return Detail des Verlaufseintrags
   */
  private static String pairDetail(final Recipient pair, final Map<Recipient, String> names) {
    final String own = names.get(pair);
    if (own != null) {
      return truncateDetail(own);
    }
    return truncateDetail(
        names.entrySet().stream()
            .filter(entry -> entry.getKey().ref().equals(pair.ref()))
            .min(Map.Entry.comparingByKey())
            .map(Map.Entry::getValue)
            .orElse(pair.ref().toString()));
  }

  /**
   * Kuerzt ein Verlaufsdetail auf {@link #HISTORY_DETAIL_MAX_LENGTH} Zeichen inklusive Ellipse
   * ("..."), ohne ein Surrogatpaar zu trennen; wie {@code TaskCommandService#truncate}.
   */
  private static String truncateDetail(final String s) {
    if (s.length() <= HISTORY_DETAIL_MAX_LENGTH) {
      return s;
    }
    int end = HISTORY_DETAIL_MAX_LENGTH - 3;
    if (Character.isHighSurrogate(s.charAt(end - 1))) {
      // Das letzte Zeichen waere ein High-Surrogate ohne sein Low-Surrogate: ebenfalls weglassen.
      end--;
    }
    return s.substring(0, end) + "...";
  }

  /**
   * Laedt eine Aufgabe anhand ihrer externen UUID und prueft die Mandantenzugehoerigkeit.
   *
   * <p>Beide Fehlerfaelle (nicht gefunden / fremder Mandant) liefern eine identische, neutrale
   * {@link EntityNotFoundException} (HTTP 404), um keine Existenz-Information preiszugeben (arch-v2
   * §8 / Cross-Tenant-Disclosure-Schutz).
   *
   * @param taskExternalId externe UUID der Aufgabe
   * @param tenantId erwarteter Mandanten-Schluessel
   * @return die gefundene Aufgabe
   * @throws EntityNotFoundException wenn nicht gefunden oder fremdem Tenant zugehoerig (HTTP 404)
   */
  private Task requireTask(final UUID taskExternalId, final long tenantId) {
    final Optional<Task> opt = taskRepository.findByUuid(taskExternalId.toString());
    if (opt.isEmpty()) {
      throw new EntityNotFoundException("Aufgabe nicht gefunden.");
    }
    return requireVisibleTask(opt.get(), tenantId);
  }

  /**
   * Teilnehmerzeilen des Akteurs an einer Aufgabe: im eigenen Pfad die mandantengleiche Zeile, im
   * Fremdpfad (Intake #153, Thema 5) die fremde Zeile der Firma X im Mandanten der Aufgabe.
   *
   * @param taskId interne Aufgaben-ID
   * @param actorRef handelnde Person
   * @param foreignFirmTenantId Firma X eines fremden Akteurs, {@code null} im eigenen Pfad
   * @return die Zeilen (eigener Pfad hoechstens eine, Fremdpfad nur die der Firma X)
   */
  private List<TaskParticipant> findActorRows(
      final Long taskId, final UUID actorRef, final Long foreignFirmTenantId) {
    if (foreignFirmTenantId == null) {
      return participantQueryRepository.findByTaskIdAndParticipantRef(taskId, actorRef);
    }
    return participantQueryRepository
        .findForeignByTaskIdAndParticipantRef(taskId, actorRef)
        .stream()
        .filter(row -> Objects.equals(row.getParticipantTenantId(), foreignFirmTenantId))
        .toList();
  }

  /**
   * Prueft eine im Kontext-Mandanten gelesene Aufgabe wie {@link #requireTask}: fremder Mandant
   * oder deaktiviert ergeben eine neutrale 404.
   *
   * @param task gelesene Aufgabe
   * @param tenantId erwarteter Mandanten-Schluessel
   * @return die Aufgabe
   * @throws EntityNotFoundException wenn fremdem Tenant zugehoerig oder deaktiviert (HTTP 404)
   */
  private Task requireVisibleTask(final Task task, final long tenantId) {
    if (!Objects.equals(tenantId, task.getTenantId())) {
      throw new EntityNotFoundException("Aufgabe nicht gefunden.");
    }
    // Final-Review P1-1: logisch deaktivierte Aufgaben neutral wie fremder Tenant maskieren (404).
    if (task.getEntityState() != io.keel.framework.api.model.EntityState.ACTIVE) {
      throw new EntityNotFoundException("Aufgabe nicht gefunden.");
    }
    return task;
  }

  /**
   * Laedt eine Aufgabe fuer Aufnehmen, Zuweisen und Entfernen: nur die Eigentuemerseite darf das
   * (Intake #153, Thema 5).
   *
   * <p>Eine aktive Aufgabe des eigenen Mandanten wird wie bei {@link #requireTask} geliefert. Sonst
   * wird sie mandantenuebergreifend ({@code runAsSystem}) gesucht: unbekannt oder deaktiviert
   * ergibt die neutrale 404. Gehoert sie einem anderen Mandanten und ist der Akteur dort fremder
   * Teilnehmer ({@link ForeignParticipationService#check}, aktiv oder beendet), folgt 403 - der
   * Akteur kennt die Aufgabe ohnehin, ein Existenz-Leck entsteht nicht. Es zaehlt nur die
   * Beteiligung der Firma des Akteurs (Kontext-Mandant); eine Beteiligung derselben Person nur in
   * einer anderen Firma bleibt bei der neutralen 404. Ohne fremde Beteiligung bleibt es ebenfalls
   * bei der 404. Die Beteiligung wird nur bei abweichendem Mandanten geprueft.
   *
   * @param taskExternalId externe UUID der Aufgabe
   * @param tenantId Mandant des Akteurs
   * @param actorRef UUID des Akteurs (aus dem Security-Kontext)
   * @return die Aufgabe des eigenen Mandanten
   * @throws EntityNotFoundException Aufgabe unbekannt, deaktiviert oder fremd ohne Beteiligung
   *     (404)
   * @throws PermissionDeniedException der Akteur ist fremder Teilnehmer der Aufgabe (403)
   */
  private Task requireOwnerTask(
      final UUID taskExternalId, final long tenantId, final UUID actorRef) {
    final Optional<Task> own = taskRepository.findByUuid(taskExternalId.toString());
    if (own.isPresent() && Objects.equals(tenantId, own.get().getTenantId())) {
      // Eigener Pfad wie requireTask: deaktiviert neutral 404 (Final-Review P1-1).
      if (own.get().getEntityState() != EntityState.ACTIVE) {
        throw new EntityNotFoundException("Aufgabe nicht gefunden.");
      }
      return own.get();
    }
    final Optional<Task> any =
        own.isPresent()
            ? own
            : TenantContextHolder.runAsSystem(
                () -> taskRepository.findByUuid(taskExternalId.toString()));
    if (any.isEmpty() || any.get().getEntityState() != EntityState.ACTIVE) {
      throw new EntityNotFoundException("Aufgabe nicht gefunden.");
    }
    final Task task = any.get();
    if (!Objects.equals(tenantId, task.getTenantId())
        && foreignParticipationService
            .check(task.getId(), task.getTenantId(), actorRef, tenantId)
            .isForeign()) {
      log.info(
          "AssigneeService: fremder Teilnehmer {} wollte die Beteiligten der Aufgabe {} aendern"
              + " - abgelehnt (403).",
          actorRef,
          taskExternalId);
      throw new PermissionDeniedException("Eigentuemerseite der Aufgabe", OWNER_ONLY_MESSAGE);
    }
    throw new EntityNotFoundException("Aufgabe nicht gefunden.");
  }
}
