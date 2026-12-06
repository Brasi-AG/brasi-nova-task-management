package de.brasi.nova.taskmanagement.inbox;

import de.brasi.nova.taskmanagement.entity.Task;
import de.brasi.nova.taskmanagement.entity.TaskParticipant;
import de.brasi.nova.taskmanagement.entity.TaskUserState;
import de.brasi.nova.taskmanagement.entity.dictionary.code.TaskStatusCodes;
import de.brasi.nova.taskmanagement.inbox.model.ArchiveTotals;
import de.brasi.nova.taskmanagement.inbox.model.ExitModel;
import de.brasi.nova.taskmanagement.inbox.model.InboxSnapshotModel;
import de.brasi.nova.taskmanagement.inbox.model.TaskSummaryInfoModel;
import de.brasi.nova.taskmanagement.inbox.model.TaskSummaryModel;
import de.brasi.nova.taskmanagement.notification.NotificationQueryService;
import de.brasi.nova.taskmanagement.notification.model.NotificationPage;
import de.brasi.nova.taskmanagement.paging.CursorCollectionModel;
import de.brasi.nova.taskmanagement.paging.KeysetCursor;
import de.brasi.nova.taskmanagement.paging.KeysetPage;
import de.brasi.nova.taskmanagement.participant.InboxGenerationService;
import de.brasi.nova.taskmanagement.participant.model.ParticipantSummary;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import de.brasi.nova.taskmanagement.refentity.User;
import de.brasi.nova.taskmanagement.refentity.UserReadRepository;
import de.brasi.nova.taskmanagement.repository.HandoverTargetRow;
import de.brasi.nova.taskmanagement.repository.TaskHandoverQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskKeysetQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskParticipantQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskTagAssignmentQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskTagUuidRow;
import de.brasi.nova.taskmanagement.repository.TaskUserStateQueryRepository;
import de.brasi.nova.taskmanagement.resolver.DictionaryCodeResolver;
import de.brasi.nova.taskmanagement.tag.GroupTagAssignmentVisibility;
import de.brasi.nova.taskmanagement.tag.TagCatalogService;
import de.brasi.nova.taskmanagement.tag.TagVisibilityPolicy;
import de.brasi.nova.taskmanagement.tag.model.TagModel;
import de.brasi.nova.taskmanagement.time.AuditTimeConverter;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import io.keel.framework.api.validation.EntityValidationException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Lese-Service fuer den Inbox-Bootstrap-Snapshot sowie die aktive/Archiv-Fortsetzungs-Reads
 * (arch-v2 §2.1/§3, plan-v3 Task 14, BE-1 Read-Enrichment).
 *
 * <p>Alle Reads sind benutzer-scoped ({@code userRef} aus dem Security-Context, nie aus
 * Clientdaten) und laufen im Request-Mandanten-Kontext (vom KSF-Filter gesetzt). Es gibt EIN {@code
 * asOf}-Wasserzeichen je Scroll: der Snapshot erzeugt es, die Folge-Reads tragen es im Cursor
 * weiter ({@code LAST_ACTIVITY_AT <= :asOf}).
 *
 * <p><b>BE-1 Read-Enrichment (keyset-then-enrich):</b> Nach der geordneten Keyset-Seite wird die
 * Seite EINMALIG per Batch-Querys angereichert (Ersteller/Erstellzeit/Beschreibung,
 * Assignees/Teilnehmer/Tags pro Zeile, persoenliche Marker, {@code isDone}, Archiv-{@code exit}) -
 * Query-Zahl pro Seite = konstant x Zahl der Mandanten der Seite (eigener Mandant plus je fremdem
 * Mandanten D eine Gruppe, Intake #153 Thema 5 Teil 2), kein N+1. Die Anreicherung laeuft INNERHALB
 * des Generation-Brackets VOR dem abschliessenden Generation-Read, damit das asOf-gebundene {@code
 * exit}-Praedikat des Anfragers unter derselben Invariante wie die Seiten-Sichtbarkeit ermittelt
 * wird (SPEC O-1/O-2).
 *
 * <p><b>Snapshot-Rejection (Finding 2 / Option B):</b> Membership-Zustandsfelder ({@code
 * UNSUBSCRIBED_AT}/{@code EXIT_KIND}/{@code EXIT_AT}) werden destruktiv ueberschrieben und brechen
 * die asOf-Invariante. Jeder Cursor traegt zusaetzlich die {@code GENERATION} ({@link
 * InboxGenerationService}) des Anfragers, unter der sein Snapshot erzeugt wurde:
 *
 * <ul>
 *   <li><b>Folgeseite (Cursor):</b> Page-Query + Anreicherung ZUERST, Generation DANACH lesen;
 *       weicht sie ab -> {@link SnapshotExpiredException} (HTTP 410), der Client re-bootstrapt
 *       (check-AFTER).
 *   <li><b>First-Page/Bootstrap (kein Cursor):</b> Generation-Bracket mit Retry — Generation lesen,
 *       membership-abhaengige Assembly + Anreicherung mit frischem {@code asOf}, Generation erneut
 *       lesen; nur bei Stabilitaet ({@code g1 == g2}) wird die Generation in den Cursor gestempelt,
 *       sonst Retry. Nach {@code MAX_SNAPSHOT_ATTEMPTS} -> 410.
 * </ul>
 *
 * Die Generation-Invariante deckt NUR die requester-gescopten, asOf-gebundenen Querys (aktive Seite
 * + Archiv-Counts + Anreicherung). {@code participantSummaries} zeigen bewusst den
 * LIVE-Teilnehmerstand und werden ueber den Push-Invalidate-Kanal aktuell gehalten, nicht ueber
 * Cursor/Generation.
 *
 * <p><b>Cursor:</b> opaker 4-Token-{@link KeysetCursor} ({@code asOf, lastActivityAt, externalId,
 * generation}), ohne HMAC. Limit wird auf {@code [1,100]} geclampt (Default 50).
 */
@Service
public class InboxSnapshotService {

  /** Default-Seitengroesse (analog NotificationQueryService R9). */
  private static final int DEFAULT_LIMIT = 50;

  /** Maximale Seitengroesse. */
  private static final int MAX_LIMIT = 100;

  /** Minimale Seitengroesse. */
  private static final int MIN_LIMIT = 1;

  /**
   * Maximale Versuche fuer den First-Page/Bootstrap-Generation-Bracket. Ein Versuch scheitert nur,
   * wenn waehrend der Assembly ein Membership-Bump des Anfragers committet. Bei anhaltender
   * Aenderung (praktisch unerreichbarer Bump-Sturm) -> {@link SnapshotExpiredException} (410).
   */
  private static final int MAX_SNAPSHOT_ATTEMPTS = 3;

  private static final String FILTER_ALL = "all";
  private static final String FILTER_DONE = "done";
  private static final String FILTER_LEFT = "left";

  /** Sentinel fuer eine leere Paarliste {@code :taskTenantOwnerPairs}; trifft kein Paar. */
  static final List<String> NO_OWNER_PAIRS = List.of("-1:-1");

  /**
   * Sentinel-Obergrenze fuer die First-Page (kein Cursor): maximaler {@code uniqueidentifier}. Alle
   * Bytes {@code 0xff} -> Maximum sowohl in der MSSQL-{@code uniqueidentifier}-Ordnung als auch
   * lexikografisch/H2. Zusammen mit {@code asOf=jetzt} (strikt nach allen persistierten {@code
   * LAST_ACTIVITY_AT}) macht das den Keyset-Zweig {@code < :asOf} all-inklusiv.
   */
  private static final UUID MAX_UUID = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff");

  private final TaskKeysetQueryRepository taskQueryRepository;
  private final TaskParticipantQueryRepository participantQueryRepository;
  private final TaskTagAssignmentQueryRepository tagAssignmentQueryRepository;
  private final TaskUserStateQueryRepository userStateQueryRepository;
  private final TaskHandoverQueryRepository handoverQueryRepository;
  private final InboxEnrichmentAssembler enrichmentAssembler;
  private final NotificationQueryService notificationQueryService;
  private final TagCatalogService tagCatalogService;
  private final UserReadRepository userReadRepository;
  private final DictionaryCodeResolver resolver;
  private final AuditTimeConverter auditTimeConverter;
  private final InboxGenerationService inboxGenerationService;
  private final TagVisibilityPolicy tagVisibilityPolicy;
  private final ForeignInboxScope foreignInboxScope;
  private final FirmReadRepository firmReadRepository;

  /** Konstruktor-Injektion aller Abhaengigkeiten. */
  public InboxSnapshotService(
      final TaskKeysetQueryRepository taskQueryRepository,
      final TaskParticipantQueryRepository participantQueryRepository,
      final TaskTagAssignmentQueryRepository tagAssignmentQueryRepository,
      final TaskUserStateQueryRepository userStateQueryRepository,
      final TaskHandoverQueryRepository handoverQueryRepository,
      final InboxEnrichmentAssembler enrichmentAssembler,
      final NotificationQueryService notificationQueryService,
      final TagCatalogService tagCatalogService,
      final UserReadRepository userReadRepository,
      final DictionaryCodeResolver resolver,
      final AuditTimeConverter auditTimeConverter,
      final InboxGenerationService inboxGenerationService,
      final TagVisibilityPolicy tagVisibilityPolicy,
      final ForeignInboxScope foreignInboxScope,
      final FirmReadRepository firmReadRepository) {
    this.taskQueryRepository = taskQueryRepository;
    this.participantQueryRepository = participantQueryRepository;
    this.tagAssignmentQueryRepository = tagAssignmentQueryRepository;
    this.userStateQueryRepository = userStateQueryRepository;
    this.handoverQueryRepository = handoverQueryRepository;
    this.enrichmentAssembler = enrichmentAssembler;
    this.notificationQueryService = notificationQueryService;
    this.tagCatalogService = tagCatalogService;
    this.userReadRepository = userReadRepository;
    this.resolver = resolver;
    this.auditTimeConverter = auditTimeConverter;
    this.inboxGenerationService = inboxGenerationService;
    this.tagVisibilityPolicy = tagVisibilityPolicy;
    this.foreignInboxScope = foreignInboxScope;
    this.firmReadRepository = firmReadRepository;
  }

  /**
   * Erzeugt den Bootstrap-Snapshot der Inbox fuer den angegebenen Benutzer.
   *
   * <p>Ein frisches {@code asOf}-Wasserzeichen wird erzeugt und an die aktive Aufgabenseite UND die
   * Archiv-Zaehlungen durchgereicht, damit {@code snapshot.asOf == tasks.asOf} und die Zaehler
   * konsistent zum selben Zeitpunkt sind. Die requester-membership-abhaengigen Querys (aktive Seite
   * + Archiv-Counts + Anreicherung) laufen im Generation-Bracket mit Retry (siehe Klassen-Javadoc).
   * Notifications = erste Seite (all), Tags = globaler Katalog, participantSummaries = distinkte
   * (LIVE-)Teilnehmer der Aufgaben dieser aktiven Seite, {@code currentUserId} = Anfrager.
   *
   * @param userRef UUID des Benutzers (aus Security-Context)
   * @param tenantId interne Mandanten-ID (aus Security-Context)
   * @param notificationsVisible {@code true}, wenn der Aufrufer die Permission {@code
   *     task-management:NOTIFICATION_READ} besitzt (vom Controller als Autz-Grenze ausgewertet).
   *     Bei {@code false} wird die Notification-Seite NICHT geladen, sondern als leere Seite
   *     zurueckgegeben (fail-closed).
   * @return aufgebauter {@link InboxSnapshotModel}
   * @throws SnapshotExpiredException (HTTP 410) wenn unter anhaltender Membership-Aenderung kein
   *     konsistenter Snapshot erzeugt werden konnte
   */
  public InboxSnapshotModel loadSnapshot(
      final UUID userRef, final long tenantId, final boolean notificationsVisible) {
    final int effLimit = DEFAULT_LIMIT;
    final Long openStatusId = resolver.resolveTaskStatusOpen();
    final Long doneId = resolver.resolveTaskStatusDone();
    final Long cancelledId = resolver.resolveTaskStatusCancelled();
    // Fremder Zweig: Eigentuemer-Mandanten einmal je Aufruf, Beziehung zum Stand jetzt.
    final ForeignInboxScope.ForeignOwners owners = foreignInboxScope.resolve(userRef);
    final List<Long> foreignOwnerIds = owners.activeOwnerIds();
    final List<Long> endedOwnerIds = owners.endedOwnerIds();

    // Generation-Bracket um die requester-membership-abhaengigen Querys (aktive Seite + Counts +
    // Anreicherung). Die Anreicherung laeuft VOR dem abschliessenden Generation-Read (g2).
    BootstrapMembership membership = null;
    for (int attempt = 0; attempt < MAX_SNAPSHOT_ATTEMPTS; attempt++) {
      final long g1 = inboxGenerationService.currentGeneration(userRef);
      final LocalDateTime asOf = now();
      final List<Task> rawActive =
          taskQueryRepository.findActivePage(
              userRef, foreignOwnerIds, openStatusId, asOf, asOf, MAX_UUID, effLimit + 1);
      final ArchiveTotals archiveTotals =
          new ArchiveTotals(
              taskQueryRepository.countArchiveAll(
                  userRef, foreignOwnerIds, endedOwnerIds, doneId, cancelledId, asOf),
              taskQueryRepository.countArchiveDone(
                  userRef, foreignOwnerIds, doneId, cancelledId, asOf),
              taskQueryRepository.countArchiveLeft(userRef, foreignOwnerIds, endedOwnerIds, asOf));
      final boolean hasMore = rawActive.size() > effLimit;
      final List<Task> pageTasks = hasMore ? rawActive.subList(0, effLimit) : rawActive;
      final Map<Long, TaskEnrichment> enrichment = enrich(pageTasks, userRef, asOf);
      final long g2 = inboxGenerationService.currentGeneration(userRef);
      if (g1 == g2) {
        membership =
            new BootstrapMembership(asOf, pageTasks, hasMore, archiveTotals, g1, enrichment);
        break;
      }
    }
    if (membership == null) {
      throw new SnapshotExpiredException();
    }

    // Stabiler requester-Stand -> aktive Seite bauen (Generation stempeln).
    final Instant asOfInstant = auditTimeConverter.toInstant(membership.asOf());
    final KeysetPage<TaskSummaryInfoModel> tasks =
        new KeysetPage<>(
            snapshotSummaries(membership.pageTasks(), membership.enrichment()),
            membership.hasMore()
                ? encodeCursor(
                    membership.asOf(), membership.generation(), membership.pageTasks(), null)
                : null,
            membership.hasMore(),
            asOfInstant);

    // LIVE-Teile ausserhalb der Generation-Invariante (siehe Klassen-Javadoc):
    // Notifications nur mit NOTIFICATION_READ (fail-closed): ohne Recht wird die Quelle NICHT
    // angefragt, sondern eine leere Seite zurueckgegeben (kein DB-Leak, contract-stabiles
    // non-null-Feld).
    final NotificationPage notifications =
        notificationsVisible
            ? notificationQueryService.listFor(userRef, tenantId, FILTER_ALL, null, effLimit)
            : new NotificationPage(List.of(), null, false);
    final List<TagModel> tags = tagCatalogService.list();
    final List<ParticipantSummary> participantSummaries =
        participantSummariesFor(membership.pageTasks());

    return new InboxSnapshotModel(
        asOfInstant,
        userRef,
        tasks,
        notifications,
        tags,
        participantSummaries,
        membership.archiveTotals());
  }

  /**
   * Liefert eine Keyset-Seite aktiver (OPEN) Aufgaben fuer den Benutzer (Fortsetzung des Snapshots,
   * {@code GET /api/v1/tasks}).
   *
   * <p>Slice 4: Return-Typ ist {@link CursorCollectionModel} (HAL-Collection mit top-level
   * Cursor-Feldern), damit die KSF-Enrichment-Pipeline Item-rels ergaenzen kann.
   *
   * @param userRef UUID des Benutzers
   * @param cursor opaker 4-Token-Cursor (null/blank = erste Seite mit frischem asOf)
   * @param limit Seitengroesse (wird geclampt)
   * @return HAL-Collection aktiver Aufgaben
   * @throws SnapshotExpiredException (HTTP 410) wenn ein Folge-Read eine abgelaufene Generation
   *     traegt oder die First-Page unter Dauer-Mutation nicht konsistent erzeugbar war
   */
  public CursorCollectionModel<TaskSummaryModel> loadActivePage(
      final UUID userRef, final String cursor, final int limit) {
    final int effLimit = clampLimit(limit);
    final Long openStatusId = resolver.resolveTaskStatusOpen();
    final List<Long> foreignOwnerIds = foreignInboxScope.resolve(userRef).activeOwnerIds();
    return readPage(
        userRef,
        cursor,
        effLimit,
        (asOf, lastActivityAt, externalId) ->
            taskQueryRepository.findActivePage(
                userRef,
                foreignOwnerIds,
                openStatusId,
                asOf,
                lastActivityAt,
                externalId,
                effLimit + 1),
        null);
  }

  /**
   * Liefert eine Keyset-Seite archivierter Aufgaben je Filter ({@code all|done|left}) fuer den
   * Benutzer ({@code GET /api/v1/tasks/archive}).
   *
   * @param userRef UUID des Benutzers
   * @param filter {@code all} (Default/null) | {@code done} | {@code left}
   * @param cursor opaker 4-Token-Cursor (null/blank = erste Seite mit frischem asOf)
   * @param limit Seitengroesse (wird geclampt)
   * @return HAL-Collection archivierter Aufgaben
   * @throws EntityValidationException bei ungueltigem Filter (HTTP 400)
   * @throws SnapshotExpiredException (HTTP 410) wie {@link #loadActivePage}
   */
  public CursorCollectionModel<TaskSummaryModel> loadArchivePage(
      final UUID userRef, final String filter, final String cursor, final int limit) {
    final String resolvedFilter = resolveArchiveFilter(filter);
    final int effLimit = clampLimit(limit);
    final ForeignInboxScope.ForeignOwners owners = foreignInboxScope.resolve(userRef);
    final List<Long> foreignOwnerIds = owners.activeOwnerIds();
    final List<Long> endedOwnerIds = owners.endedOwnerIds();
    final PageFetch fetch =
        switch (resolvedFilter) {
          case FILTER_DONE -> {
            final Long doneId = resolver.resolveTaskStatusDone();
            final Long cancelledId = resolver.resolveTaskStatusCancelled();
            yield (asOf, lastActivityAt, externalId) ->
                taskQueryRepository.findArchiveDonePage(
                    userRef,
                    foreignOwnerIds,
                    doneId,
                    cancelledId,
                    asOf,
                    lastActivityAt,
                    externalId,
                    effLimit + 1);
          }
          case FILTER_LEFT ->
              (asOf, lastActivityAt, externalId) ->
                  taskQueryRepository.findArchiveLeftPage(
                      userRef,
                      foreignOwnerIds,
                      endedOwnerIds,
                      asOf,
                      lastActivityAt,
                      externalId,
                      effLimit + 1);
          default -> {
            final Long doneId = resolver.resolveTaskStatusDone();
            final Long cancelledId = resolver.resolveTaskStatusCancelled();
            yield (asOf, lastActivityAt, externalId) ->
                taskQueryRepository.findArchiveAllPage(
                    userRef,
                    foreignOwnerIds,
                    endedOwnerIds,
                    doneId,
                    cancelledId,
                    asOf,
                    lastActivityAt,
                    externalId,
                    effLimit + 1);
          }
        };
    return readPage(userRef, cursor, effLimit, fetch, null);
  }

  /**
   * Sucht im Archiv des Benutzers nach einem Stichwort ({@code GET /api/v1/tasks/archive/search},
   * Intake #149). Treffer ueber Titel, Beschreibung, Tag-Bezeichnung und Anzeigename der Teilnehmer
   * (case-insensitiver Teilstring, siehe {@link TaskKeysetQueryRepository#findArchiveSearchPage}).
   *
   * <p>Filter, Cursor, Limit, asOf/Generation und 410 verhalten sich wie bei {@link
   * #loadArchivePage}; Sichtbarkeit und Suche stecken in derselben Keyset-Query, damit die
   * Seitengrenzen vollstaendig bleiben. Der Suchbegriff wird vor jedem DB-Zugriff validiert.
   *
   * <p>Tag-Namen treffen nur bei globalen Tags und bei Verbund-Tags, deren Eigentuemer fuer den
   * aktiven Mandanten sichtbar ist (dieselbe Regel wie die Anzeige der Zuordnungen, {@link
   * GroupTagAssignmentVisibility#visibleOwnerIds}). Die Sichtbarkeit ist graphbasiert und wird je
   * Aufruf in Java ermittelt und als Parameter in die Query gegeben; ohne Mandanten-Kontext trifft
   * nur der globale Katalog (fail-closed). Im fremden Zweig gilt die Regel aus Thema 6 (Paritaet
   * mit {@code TagVisibilityPolicy#isAssignmentVisible(owner, settingFirm, viewer, taskTenant)}):
   * zusaetzlich treffen Tags, die der Aufgaben-Mandant D gesetzt hat und selbst sieht; dafuer gehen
   * je laufendem oder beendetem D die Paare {@code "D:Eigentuemer"} in die Query ({@link
   * #taskTenantOwnerPairs}). Eine Aenderung des Konzerngraphen zwischen zwei Seiten erhoeht keine
   * Generation und kann Treffer verschieben (wie die Umbenennung eines Tags).
   *
   * @param userRef UUID des Benutzers
   * @param query Suchbegriff (Pflicht; wird getrimmt, 1 bis 200 Zeichen)
   * @param filter {@code all} (Default/null) | {@code done} | {@code left}
   * @param cursor opaker 5-Token-Cursor (null/blank = erste Seite mit frischem asOf); der fuenfte
   *     Token bindet ihn an Suchbegriff und Filter ({@link ArchiveSearchTerm#cursorScope})
   * @param limit Seitengroesse (wird geclampt)
   * @return HAL-Collection der gefundenen archivierten Aufgaben
   * @throws EntityValidationException bei fehlendem/zu langem Suchbegriff, ungueltigem Filter oder
   *     Cursor, auch bei einem Cursor zu anderem Suchbegriff oder Filter (HTTP 400)
   * @throws SnapshotExpiredException (HTTP 410) wie {@link #loadActivePage}
   */
  public CursorCollectionModel<TaskSummaryModel> searchArchivePage(
      final UUID userRef,
      final String query,
      final String filter,
      final String cursor,
      final int limit) {
    final ArchiveSearchTerm term = ArchiveSearchTerm.of(query);
    final String resolvedFilter = resolveArchiveFilter(filter);
    final int effLimit = clampLimit(limit);
    final Long doneId = resolver.resolveTaskStatusDone();
    final Long cancelledId = resolver.resolveTaskStatusCancelled();
    final int includeDone = FILTER_LEFT.equals(resolvedFilter) ? 0 : 1;
    final int includeLeft = FILTER_DONE.equals(resolvedFilter) ? 0 : 1;
    final ForeignInboxScope.ForeignOwners owners = foreignInboxScope.resolve(userRef);
    final List<Long> foreignOwnerIds = owners.activeOwnerIds();
    final List<Long> endedOwnerIds = owners.endedOwnerIds();
    final List<Long> taskTenantIds = foreignTaskTenantIds(owners);
    final List<Long> foreignTagOwnerIds =
        taskTenantIds.isEmpty()
            ? List.of()
            : tagAssignmentQueryRepository.findGroupTagOwnerIdsOfForeignTasks(
                userRef, taskTenantIds);
    // Kandidaten des Kontext-Mandanten: eigene Zuordnungen und die an fremden Aufgaben (Tags des
    // eigenen Verbunds an einer D-Aufgabe); fuer den eigenen Zweig aendert das nichts.
    final Set<Long> viewerCandidates =
        new TreeSet<>(tagAssignmentQueryRepository.findGroupTagOwnerIds());
    viewerCandidates.addAll(foreignTagOwnerIds);
    final List<Long> visibleTagOwnerIds =
        GroupTagAssignmentVisibility.visibleOwnerIds(
            viewerCandidates,
            tagVisibilityPolicy,
            TenantContextHolder.getTenant().map(TenantInfo::id).orElse(null));
    final List<String> taskTenantOwnerPairs =
        taskTenantOwnerPairs(taskTenantIds, foreignTagOwnerIds, tagVisibilityPolicy);
    return readPage(
        userRef,
        cursor,
        effLimit,
        (asOf, lastActivityAt, externalId) ->
            taskQueryRepository.findArchiveSearchPage(
                userRef,
                foreignOwnerIds,
                endedOwnerIds,
                doneId,
                cancelledId,
                includeDone,
                includeLeft,
                term.likePattern(),
                visibleTagOwnerIds,
                taskTenantOwnerPairs,
                asOf,
                lastActivityAt,
                externalId,
                effLimit + 1),
        term.cursorScope(resolvedFilter));
  }

  /** Laufende und beendete Eigentuemer-Mandanten ohne Sentinel, aufsteigend und eindeutig. */
  private static List<Long> foreignTaskTenantIds(final ForeignInboxScope.ForeignOwners owners) {
    final Set<Long> ids = new TreeSet<>(owners.activeOwnerIds());
    ids.addAll(owners.endedOwnerIds());
    ids.removeAll(ForeignInboxScope.NONE);
    return List.copyOf(ids);
  }

  /**
   * Paare {@code "D:Eigentuemer"} fuer den fremden Zweig der Archivsuche: je Aufgaben-Mandant D die
   * Verbund-Eigentuemer, die D sieht ({@link GroupTagAssignmentVisibility#visibleOwnerIds} mit D
   * als Betrachter). Zusammen mit {@code COALESCE(SETZENDE_FIRMA_ID, D) = D} in SQL ist das der
   * Teil {@code settingFirm == taskTenant && isSelectable(owner, taskTenant)} von {@code
   * TagVisibilityPolicy#isAssignmentVisible}. Globale Tags (0) fehlen, sie trifft die Query schon
   * vorher. Leer wird der Sentinel {@link #NO_OWNER_PAIRS} uebergeben (MSSQL kennt kein {@code IN
   * ()}).
   *
   * @param taskTenantIds laufende und beendete Eigentuemer-Mandanten ohne Sentinel
   * @param ownerIds Eigentuemer der Verbund-Tags an den fremden Aufgaben des Nutzers
   * @param policy Sichtbarkeitsregel der Verbund-Tags
   * @return Paare, nie leer
   */
  static List<String> taskTenantOwnerPairs(
      final List<Long> taskTenantIds, final List<Long> ownerIds, final TagVisibilityPolicy policy) {
    final List<String> pairs = new ArrayList<>();
    for (final Long taskTenantId : taskTenantIds) {
      for (final Long ownerId :
          GroupTagAssignmentVisibility.visibleOwnerIds(ownerIds, policy, taskTenantId)) {
        if (ownerId.longValue() != TagVisibilityPolicy.GLOBAL_OWNER) {
          pairs.add(taskTenantId + ":" + ownerId);
        }
      }
    }
    return pairs.isEmpty() ? NO_OWNER_PAIRS : List.copyOf(pairs);
  }

  // ---- intern ---------------------------------------------------------------------------------

  /**
   * Loest den Archiv-Filter auf: null/blank -> {@code all}; sonst muss er {@code all}, {@code done}
   * oder {@code left} sein.
   *
   * @throws EntityValidationException bei unbekanntem Filter (HTTP 400)
   */
  private static String resolveArchiveFilter(final String filter) {
    final String resolvedFilter = (filter == null || filter.isBlank()) ? FILTER_ALL : filter;
    if (!FILTER_ALL.equals(resolvedFilter)
        && !FILTER_DONE.equals(resolvedFilter)
        && !FILTER_LEFT.equals(resolvedFilter)) {
      throw new EntityValidationException(
          "Ungueltiger filter-Wert: '" + filter + "'. Erlaubt: all, done, left.");
    }
    return resolvedFilter;
  }

  /** Abruf einer Rohseite ({@code limit+1}) fuer ein Keyset-Fenster (asOf, lastActivityAt, ext). */
  @FunctionalInterface
  private interface PageFetch {
    List<Task> fetch(LocalDateTime asOf, LocalDateTime lastActivityAt, UUID externalId);
  }

  /**
   * Keyset-Fenster: Wasserzeichen + Keyset-Position + Snapshot-Generation (+ optionaler
   * Scope-Token).
   */
  private record Window(
      LocalDateTime asOf, LocalDateTime lastActivityAt, UUID externalId, long generation) {}

  /** Stabiler requester-Membership-Stand aus dem Bootstrap-Bracket (inkl. Anreicherung). */
  private record BootstrapMembership(
      LocalDateTime asOf,
      List<Task> pageTasks,
      boolean hasMore,
      ArchiveTotals archiveTotals,
      long generation,
      Map<Long, TaskEnrichment> enrichment) {}

  /**
   * Einheitlicher Seiten-Read: First-Page (kein Cursor) via Generation-Bracket mit Retry;
   * Folgeseite (Cursor) via check-AFTER -> 410 bei Generation-Mismatch. Die Batch-Anreicherung der
   * Seite laeuft in beiden Pfaden VOR dem abschliessenden Generation-Read.
   *
   * <p>Slice 4: Liefert {@link CursorCollectionModel} statt {@link KeysetPage}.
   *
   * <p>{@code scope} (nur Archivsuche, sonst null) wird als fuenfter Token in den Cursor
   * geschrieben und beim Folgeaufruf verglichen: ein Cursor gilt nur fuer denselben Suchbegriff und
   * Filter, sonst 400. Ohne {@code scope} bleibt der Cursor bei 4 Token (Inbox, Archiv).
   */
  private CursorCollectionModel<TaskSummaryModel> readPage(
      final UUID userRef,
      final String cursor,
      final int effLimit,
      final PageFetch fetch,
      final String scope) {
    if (cursor == null || cursor.isBlank()) {
      // First-Page: Generation-Bracket. Seiten-Query + Anreicherung, dann Generation-Re-Read.
      for (int attempt = 0; attempt < MAX_SNAPSHOT_ATTEMPTS; attempt++) {
        final long g1 = inboxGenerationService.currentGeneration(userRef);
        final LocalDateTime asOf = now();
        final List<Task> raw = fetch.fetch(asOf, asOf, MAX_UUID);
        final boolean hasMore = raw.size() > effLimit;
        final List<Task> page = hasMore ? raw.subList(0, effLimit) : raw;
        final Map<Long, TaskEnrichment> enrichment = enrich(page, userRef, asOf);
        final long g2 = inboxGenerationService.currentGeneration(userRef);
        if (g1 == g2) {
          return assemblePage(page, hasMore, asOf, g1, enrichment, scope);
        }
      }
      throw new SnapshotExpiredException();
    }

    // Folgeseite: Page-Query + Anreicherung ZUERST, Generation DANACH (check-AFTER).
    final Window window = decodeWindow(cursor, scope);
    final List<Task> raw = fetch.fetch(window.asOf(), window.lastActivityAt(), window.externalId());
    final boolean hasMore = raw.size() > effLimit;
    final List<Task> page = hasMore ? raw.subList(0, effLimit) : raw;
    final Map<Long, TaskEnrichment> enrichment = enrich(page, userRef, window.asOf());
    final long current = inboxGenerationService.currentGeneration(userRef);
    if (current != window.generation()) {
      throw new SnapshotExpiredException();
    }
    return assemblePage(page, hasMore, window.asOf(), window.generation(), enrichment, scope);
  }

  /**
   * Fuehrt die Batch-Anreicherungs-Querys EINMALIG fuer die (fixe) Seite aus und delegiert an den
   * {@link InboxEnrichmentAssembler}. Leere Seite oder leere Mandanten-Gruppe -> KEINE Query
   * (schuetzt vor MSSQL {@code IN ()}-Syntaxfehler).
   *
   * <p>Fremde Teilnehmer (Intake #153, Thema 5 Teil 2): Die Seite wird nach {@code
   * Task.getTenantId()} gruppiert. Die eigene Gruppe liest im Kontext-Mandanten, Teilnehmer mit
   * eigenen und fremden Zeilen, damit der Eigentuemer D die Beteiligten aus X unter Assignees und
   * Beteiligten sieht ({@link #addForeignRows}: eine fremde Zeile mit der UUID des Anfragers zaehlt
   * hier nicht). Je fremdem Mandanten D laufen Teilnehmer (eigene und fremde Zeilen), Tags (Sicht
   * von X auf eine
   * Aufgabe in D, Thema 6) und Uebergabeziele unter {@code runWithTenant(D)}, denn diese Daten
   * gehoeren D. Der persoenliche State gehoert X und wird mit EINER Abfrage ueber alle Seiten-IDs
   * ausserhalb des D-Scopes gelesen. Query-Zahl je Seite = konstant x Zahl der Mandanten (kein N+1
   * je Aufgabe).
   */
  private Map<Long, TaskEnrichment> enrich(
      final List<Task> pageTasks, final UUID userRef, final LocalDateTime asOf) {
    if (pageTasks.isEmpty()) {
      return Map.of();
    }
    final List<Long> taskIds = pageTasks.stream().map(Task::getId).toList();
    final Long contextTenantId = contextTenantId();
    final PageRows rows = new PageRows();
    final List<Long> ownIds = ownTaskIds(pageTasks, contextTenantId);
    if (!ownIds.isEmpty()) {
      rows.participants().addAll(participantQueryRepository.findActiveByTaskIds(ownIds));
      addForeignRows(
          participantQueryRepository.findActiveForeignByTaskIds(ownIds),
          contextTenantId,
          userRef,
          rows.participants());
      rows.tags()
          .addAll(
              visibleTagRows(
                  tagAssignmentQueryRepository.findActiveTagUuidsByTaskIds(ownIds),
                  ownIds,
                  contextTenantId,
                  contextTenantId));
      // BE-7 (A6): Handover-Ziel-Batch INNERHALB des Generation-Brackets (Archiv, asOf-gebunden).
      rows.handovers()
          .addAll(handoverQueryRepository.findVisibleHandoverTargets(ownIds, userRef, asOf));
    }
    for (final Map.Entry<Long, List<Long>> group :
        foreignTaskIdsByTenant(pageTasks, contextTenantId).entrySet()) {
      readForeignGroup(group.getKey(), group.getValue(), contextTenantId, userRef, asOf, rows);
    }
    final List<TaskUserState> actorStateRows =
        userStateQueryRepository.findByTaskIdsAndUserRef(taskIds, userRef);
    return enrichmentAssembler.assemble(
        taskIds, rows.participants(), rows.tags(), actorStateRows, rows.handovers(), userRef, asOf);
  }

  /**
   * Liest die Anreicherung der Aufgaben EINES fremden Mandanten D unter {@code runWithTenant(D)}.
   * Fremde Zeilen des Anfragers zaehlen nur aus seiner Firma im Kontext (X), wie im Detail; seine
   * Zeilen in anderen Firmen bleiben aussen vor ({@link #addForeignRows}). Ist D nicht (mehr) als aktive Firma aufloesbar,
   * bleibt die Gruppe ohne Anreicherung (fail-closed, kein Fehler fuer die ganze Seite).
   */
  private void readForeignGroup(
      final long taskTenantId,
      final List<Long> ids,
      final Long viewerTenantId,
      final UUID userRef,
      final LocalDateTime asOf,
      final PageRows rows) {
    final Optional<TenantInfo> tenant = taskTenant(taskTenantId);
    if (tenant.isEmpty()) {
      return;
    }
    TenantContextHolder.runWithTenant(
        tenant.get(),
        () -> {
          rows.participants().addAll(participantQueryRepository.findActiveByTaskIds(ids));
          addForeignRows(
              participantQueryRepository.findActiveForeignByTaskIds(ids),
              viewerTenantId,
              userRef,
              rows.participants());
          rows.tags()
              .addAll(
                  visibleTagRows(
                      tagAssignmentQueryRepository.findActiveTagUuidsByTaskIds(ids),
                      ids,
                      viewerTenantId,
                      taskTenantId));
          rows.handovers()
              .addAll(handoverQueryRepository.findVisibleHandoverTargets(ids, userRef, asOf));
          return null;
        });
  }

  /**
   * Uebernimmt fremde Teilnehmerzeilen ({@code PARTICIPANT_TENANT_ID <> TENANT_ID}) in die
   * Anreicherung. Alle anderen Personen kommen zur Anzeige hinzu; eine Zeile des Anfragers zaehlt
   * nur, wenn sie zu seiner Firma im Kontext gehoert ({@code PARTICIPANT_TENANT_ID} = Kontext-
   * Mandant), wie im Aufgaben-Detail ({@code TaskDetailService}). Im eigenen Pfad faellt eine
   * fremde Zeile derselben UUID damit weg, sodass sein Austritt nie aus einer fremden Zeile
   * abgeleitet wird; im fremden Pfad bleibt nur seine Zeile aus der Firma im Kontext.
   *
   * @param foreignRows fremde Zeilen aus {@link
   *     TaskParticipantQueryRepository#findActiveForeignByTaskIds}
   * @param viewerTenantId Kontext-Mandant des Anfragers, {@code null} ohne Kontext (dann zaehlt
   *     keine fremde Zeile des Anfragers)
   * @param userRef UUID des Anfragers
   * @param target Zielliste der Teilnehmerzeilen der Seite
   */
  private static void addForeignRows(
      final List<TaskParticipant> foreignRows,
      final Long viewerTenantId,
      final UUID userRef,
      final List<TaskParticipant> target) {
    foreignRows.stream()
        .filter(
            p ->
                !userRef.equals(p.getParticipantRef())
                    || Objects.equals(viewerTenantId, p.getParticipantTenantId()))
        .forEach(target::add);
  }

  /** Gesammelte Batch-Zeilen aller Mandanten-Gruppen einer Seite. */
  private record PageRows(
      List<TaskParticipant> participants,
      List<TaskTagUuidRow> tags,
      List<HandoverTargetRow> handovers) {
    PageRows() {
      this(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
    }
  }

  /** Interne ID des Kontext-Mandanten, {@code null} ohne Mandanten-Kontext. */
  private static Long contextTenantId() {
    return TenantContextHolder.getTenant().map(TenantInfo::id).orElse(null);
  }

  /**
   * Ob die Aufgabe einem anderen Mandanten als dem Kontext gehoert. Ohne Kontext oder ohne
   * Mandanten an der Aufgabe zaehlt sie als eigen (bisheriges Verhalten).
   */
  private static boolean isForeign(final Task task, final Long contextTenantId) {
    return contextTenantId != null
        && task.getTenantId() != null
        && !contextTenantId.equals(task.getTenantId());
  }

  /** IDs der eigenen Aufgaben der Seite in Seitenreihenfolge. */
  private static List<Long> ownTaskIds(final List<Task> pageTasks, final Long contextTenantId) {
    return pageTasks.stream().filter(t -> !isForeign(t, contextTenantId)).map(Task::getId).toList();
  }

  /** IDs der fremden Aufgaben der Seite je Mandant D, Mandanten aufsteigend. */
  private static Map<Long, List<Long>> foreignTaskIdsByTenant(
      final List<Task> pageTasks, final Long contextTenantId) {
    final Map<Long, List<Long>> byTenant = new TreeMap<>();
    for (final Task task : pageTasks) {
      if (isForeign(task, contextTenantId)) {
        byTenant.computeIfAbsent(task.getTenantId(), id -> new ArrayList<>()).add(task.getId());
      }
    }
    return byTenant;
  }

  /**
   * Mandant D einer fremden Aufgabe mit UUID ({@link FirmReadRepository#findUuidByTenantId} unter
   * {@code runAsSystem}, wie {@code ForeignTaskAccess}); leer, wenn die Firma nicht aktiv ist.
   */
  private Optional<TenantInfo> taskTenant(final long taskTenantId) {
    return TenantContextHolder.runAsSystem(
            () -> firmReadRepository.findUuidByTenantId(taskTenantId))
        .map(uuid -> new TenantInfo(uuid, taskTenantId));
  }

  /**
   * Blendet Verbund-Tag-Zuordnungen aus, die fuer den Betrachter unsichtbar sind (Intake #153,
   * Thema 4/6, {@link TagVisibilityPolicy#isAssignmentVisible}). Globale und deaktivierte Tags
   * bleiben wie bisher sichtbar. Ohne Verbund-Zeilen bleibt die Liste unveraendert; ohne
   * Mandanten-Kontext werden alle Verbund-Zuordnungen ausgeblendet (fail-closed). Eigene Aufgaben:
   * Betrachter und Mandant der Aufgabe sind der Kontext-Mandant X; fremde Aufgaben: Betrachter X,
   * Mandant der Aufgabe D (Aufruf unter D).
   */
  private List<TaskTagUuidRow> visibleTagRows(
      final List<TaskTagUuidRow> tagRows,
      final List<Long> taskIds,
      final Long viewerTenantId,
      final Long taskTenantId) {
    final Map<Long, Set<UUID>> hidden =
        GroupTagAssignmentVisibility.hiddenTagUuidsByTask(
            tagAssignmentQueryRepository.findGroupTagRowsByTaskIds(taskIds),
            tagVisibilityPolicy,
            viewerTenantId,
            taskTenantId);
    if (hidden.isEmpty()) {
      return tagRows;
    }
    return tagRows.stream()
        .filter(row -> !hidden.getOrDefault(row.taskId(), Set.of()).contains(row.tagUuid()))
        .toList();
  }

  /**
   * Dekodiert den 4-Token-Cursor (asOf, lastActivityAt, externalId, generation), mit {@code scope}
   * den 5-Token-Cursor mit Scope-Token am Ende. Malformed (Tokenzahl, Datum, UUID, Zahl) oder ein
   * abweichender Scope-Token -> {@link EntityValidationException} (HTTP 400). Ein alter
   * 3-Token-Cursor oder ein Archiv-Cursor in der Suche scheitert bereits an der Tokenzahl.
   */
  private Window decodeWindow(final String cursor, final String scope) {
    final List<String> tokens = KeysetCursor.decode(cursor, scope == null ? 4 : 5);
    if (scope != null && !scope.equals(tokens.get(4))) {
      throw new EntityValidationException("Ungueltiger cursor.");
    }
    try {
      final LocalDateTime asOf = LocalDateTime.parse(tokens.get(0));
      final LocalDateTime lastActivityAt = LocalDateTime.parse(tokens.get(1));
      final UUID externalId = UUID.fromString(tokens.get(2));
      final long generation = Long.parseLong(tokens.get(3));
      return new Window(asOf, lastActivityAt, externalId, generation);
    } catch (DateTimeParseException | IllegalArgumentException e) {
      throw new EntityValidationException("Ungueltiger cursor.");
    }
  }

  /**
   * Baut die HAL-Collection (Mapping mit Anreicherung + hasMore + nextCursor + asOf) aus der FIXEN
   * Seite.
   *
   * <p>Slice 4: Liefert {@link CursorCollectionModel} (via {@code ofTasks}) statt {@link
   * KeysetPage}. Der Snapshot-Pfad ({@link #loadSnapshot}) baut seinen {@link KeysetPage}-Block
   * separat direkt inline.
   */
  private CursorCollectionModel<TaskSummaryModel> assemblePage(
      final List<Task> page,
      final boolean hasMore,
      final LocalDateTime asOf,
      final long generation,
      final Map<Long, TaskEnrichment> enrichment,
      final String scope) {
    final String nextCursor = hasMore ? encodeCursor(asOf, generation, page, scope) : null;
    return CursorCollectionModel.ofTasks(
        enrichedSummaries(page, enrichment),
        nextCursor,
        hasMore,
        auditTimeConverter.toInstant(asOf));
  }

  /** Mappt die Seiten-Aufgaben mit ihrer Anreicherung auf {@link TaskSummaryModel}. */
  private List<TaskSummaryModel> enrichedSummaries(
      final List<Task> page, final Map<Long, TaskEnrichment> enrichment) {
    return page.stream()
        .map(t -> toEnrichedSummary(t, enrichment.getOrDefault(t.getId(), TaskEnrichment.EMPTY)))
        .toList();
  }

  /**
   * Mappt die Seiten-Aufgaben mit ihrer Anreicherung auf {@link TaskSummaryInfoModel} fuer den
   * Snapshot. Liefert InfoModel-Items, die der SelfLinkEnricher mit einem {@code self}-Link
   * versieht (via {@code @SelfLinkTarget}). KEIN {@code setEntity}: InfoModel hat kein {@code
   * setEntity}; der self-Link benoetigt nur {@code id}.
   */
  private List<TaskSummaryInfoModel> snapshotSummaries(
      final List<Task> page, final Map<Long, TaskEnrichment> enrichment) {
    return page.stream()
        .map(t -> toSnapshotSummary(t, enrichment.getOrDefault(t.getId(), TaskEnrichment.EMPTY)))
        .toList();
  }

  /**
   * Mappt eine {@link Task} + ihre {@link TaskEnrichment} auf das {@link TaskSummaryInfoModel} fuer
   * den Snapshot. Setzt {@code setId(uuid)}, damit der SelfLinkEnricher den self-Link erzeugt. Kein
   * {@code setEntity}/{@code setModelState} (InfoModel-API hat beides nicht).
   */
  private TaskSummaryInfoModel toSnapshotSummary(final Task task, final TaskEnrichment e) {
    final String statusCode = resolver.resolveTaskStatusCode(task.getTaskStatusId());
    final ExitModel exit =
        e.exitKind() == null
            ? null
            : new ExitModel(
                e.exitKind(), e.handedOverToIds(), auditTimeConverter.toInstant(e.exitedAt()));
    return new TaskSummaryInfoModel(
        task.getUuid(),
        task.getTitle(),
        statusCode,
        resolver.resolveTaskPriorityCode(task.getPriorityId()),
        task.getDueDate(),
        auditTimeConverter.toInstant(task.getLastActivityAt()),
        task.getCommentCount(),
        task.getAttachmentCount(),
        e.createdById(),
        auditTimeConverter.toInstant(task.getCreatedAt()),
        task.getDescription(),
        e.assigneeIds(),
        e.participantIds(),
        e.tagIds(),
        e.isPinned(),
        e.isFlagged(),
        e.isMuted(),
        isDoneStatus(statusCode),
        exit);
  }

  /**
   * Enkodiert den 4-Token-Cursor aus dem letzten Element der Seite + der Snapshot-Generation; mit
   * {@code scope} zusaetzlich den Scope-Token als fuenften Token.
   */
  private String encodeCursor(
      final LocalDateTime asOf, final long generation, final List<Task> page, final String scope) {
    final Task last = page.get(page.size() - 1);
    final List<String> tokens =
        new java.util.ArrayList<>(
            List.of(
                asOf.toString(),
                last.getLastActivityAt().toString(),
                last.getUuid().toString(),
                Long.toString(generation)));
    if (scope != null) {
      tokens.add(scope);
    }
    return KeysetCursor.encode(tokens);
  }

  /**
   * Mappt eine {@link Task} + ihre {@link TaskEnrichment} auf das angereicherte {@link
   * TaskSummaryModel} (CODEs + Instant + Anreicherungsfelder).
   *
   * <p>Slice 4: {@code setEntity(task)} + {@code setModelState()} werden gesetzt, damit die
   * KSF-Enrichment-Pipeline (Item-rels via entityClass=Task) fuer die Listen-Items greift.
   */
  private TaskSummaryModel toEnrichedSummary(final Task task, final TaskEnrichment e) {
    final String statusCode = resolver.resolveTaskStatusCode(task.getTaskStatusId());
    final ExitModel exit =
        e.exitKind() == null
            ? null
            : new ExitModel(
                e.exitKind(), e.handedOverToIds(), auditTimeConverter.toInstant(e.exitedAt()));
    final TaskSummaryModel model =
        new TaskSummaryModel(
            task.getUuid(),
            task.getTitle(),
            statusCode,
            resolver.resolveTaskPriorityCode(task.getPriorityId()),
            task.getDueDate(),
            auditTimeConverter.toInstant(task.getLastActivityAt()),
            task.getCommentCount(),
            task.getAttachmentCount(),
            e.createdById(),
            auditTimeConverter.toInstant(task.getCreatedAt()),
            task.getDescription(),
            e.assigneeIds(),
            e.participantIds(),
            e.tagIds(),
            e.isPinned(),
            e.isFlagged(),
            e.isMuted(),
            isDoneStatus(statusCode),
            exit);
    model.setEntity(task);
    if (task.getEntityState() != null) {
      model.setModelState(
          io.keel.framework.api.service.model.ModelState.fromString(task.getEntityState().name()));
    }
    return model;
  }

  /** {@code isDone} = Status DONE ODER CANCELLED (abgeschlossen; SPEC O-5). */
  static boolean isDoneStatus(final String statusCode) {
    return TaskStatusCodes.DONE.equals(statusCode) || TaskStatusCodes.CANCELLED.equals(statusCode);
  }

  /**
   * Loest die distinkten (LIVE-)Teilnehmer der Seiten-Aufgaben auf. Leere Seite oder leere
   * Mandanten-Gruppe -> keine Query (schuetzt vor MSSQL {@code IN ()}-Syntaxfehler). Bewusst
   * ausserhalb der Generation-Invariante.
   *
   * <p>Fremde Teilnehmer (Intake #153, Thema 5 Teil 2): Jede Gruppe liefert die Personen ihres
   * Mandanten und die fremden Personen (aus dem Benutzerstamm ihrer Firma). Die eigene Gruppe liest
   * beides im Kontext-Mandanten, damit der Eigentuemer D in seiner Inbox die Beteiligten aus X mit
   * Namen sieht; je fremdem Mandanten D laufen beide Abfragen unter {@code runWithTenant(D)}. Jede
   * Person erscheint einmal (je UUID, {@code firmId} bleibt {@code null}), in der Reihenfolge
   * eigene Gruppe, dann D aufsteigend.
   */
  private List<ParticipantSummary> participantSummariesFor(final List<Task> pageTasks) {
    if (pageTasks.isEmpty()) {
      return List.of();
    }
    final Long contextTenantId = contextTenantId();
    final List<User> users = new ArrayList<>();
    final List<Long> ownIds = ownTaskIds(pageTasks, contextTenantId);
    if (!ownIds.isEmpty()) {
      users.addAll(userReadRepository.findActiveParticipantsForTasks(ownIds));
      users.addAll(userReadRepository.findActiveForeignParticipantsForTasks(ownIds));
    }
    for (final Map.Entry<Long, List<Long>> group :
        foreignTaskIdsByTenant(pageTasks, contextTenantId).entrySet()) {
      taskTenant(group.getKey())
          .ifPresent(
              tenant ->
                  TenantContextHolder.runWithTenant(
                      tenant,
                      () -> {
                        users.addAll(
                            userReadRepository.findActiveParticipantsForTasks(group.getValue()));
                        users.addAll(
                            userReadRepository.findActiveForeignParticipantsForTasks(
                                group.getValue()));
                        return null;
                      }));
    }
    final Map<UUID, ParticipantSummary> byRef = new LinkedHashMap<>();
    for (final User u : users) {
      byRef.putIfAbsent(
          u.getUuid(),
          new ParticipantSummary(u.getUuid(), u.getLoginName(), u.getFullName(), null));
    }
    return List.copyOf(byRef.values());
  }

  /** Aktuelles Wasserzeichen in der Persistenz-Zone (konsistent mit AuditTimeConverter). */
  private LocalDateTime now() {
    return LocalDateTime.now(auditTimeConverter.zone());
  }

  /** Clampt das Limit auf {@code [MIN_LIMIT, MAX_LIMIT]}. */
  private int clampLimit(final int limit) {
    return Math.max(MIN_LIMIT, Math.min(MAX_LIMIT, limit));
  }
}
