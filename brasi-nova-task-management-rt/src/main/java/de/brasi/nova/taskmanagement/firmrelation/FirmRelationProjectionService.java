package de.brasi.nova.taskmanagement.firmrelation;

import de.brasi.nova.taskmanagement.entity.TaskFirmProvider;
import de.brasi.nova.taskmanagement.entity.TaskFirmRelation;
import de.brasi.nova.taskmanagement.entity.TaskGroupEdge;
import de.brasi.nova.taskmanagement.firmrelation.CorporateGroupGraph.Edge;
import de.brasi.nova.taskmanagement.firmrelation.FirmRelationFetchResult.Found;
import de.brasi.nova.taskmanagement.firmrelation.model.FirmRelationPayloads.CorporateGroupEdgePayload;
import de.brasi.nova.taskmanagement.firmrelation.model.FirmRelationPayloads.FirmRelationStatePayload;
import de.brasi.nova.taskmanagement.repository.TaskFirmProviderQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskFirmRelationQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskGroupEdgeQueryRepository;
import io.keel.framework.api.model.EntityState;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Schreibt die read-only Verbund-Projektion ({@code TASK_VERBUND_FIRMA}, {@code
 * TASK_KONZERN_KANTE}, {@code TASK_FIRMA_DIENSTLEISTER}) aus dem Abruf einer Firma bei application
 * (Intake #153, Thema 2).
 *
 * <p>Schreiben ist nur im {@link FirmRelationSyncScope} erlaubt, also nur aus dem Abgleich. Alles
 * laeuft in der Transaktion und unter dem Mandanten des Aufrufers; der Firmenkopf wird gesperrt
 * gelesen und serialisiert die Abrufe derselben Firma.
 *
 * <p>Neuheitsregel: Ein Stand ist neuer als die gespeicherte Zeile bei hoeherer Quell-Version oder
 * bei gleicher Version und spaeterem Abrufstart. Der Kopf und jede Kante werden einzeln geprueft.
 * Ein deaktivierter Kopf (404 oder Grabstein) wird nur von einem spaeter gestarteten Abruf
 * ueberschrieben, da ein 404 keine Version traegt.
 */
@Service
public class FirmRelationProjectionService {

  private static final Logger log = LoggerFactory.getLogger(FirmRelationProjectionService.class);

  private final TaskFirmRelationQueryRepository firmRepository;
  private final TaskGroupEdgeQueryRepository edgeRepository;
  private final TaskFirmProviderQueryRepository providerRepository;
  private final CorporateGroupGraphLock graphLock;

  /**
   * Konstruktor-Injektion.
   *
   * @param firmRepository Repository der Firmenkoepfe
   * @param edgeRepository Repository der Konzern-Kanten
   * @param providerRepository Repository des Dienstleister-Verlaufs
   * @param graphLock Applock, der die Zykluspruefung des Konzern-Graphen serialisiert
   */
  public FirmRelationProjectionService(
      final TaskFirmRelationQueryRepository firmRepository,
      final TaskGroupEdgeQueryRepository edgeRepository,
      final TaskFirmProviderQueryRepository providerRepository,
      final CorporateGroupGraphLock graphLock) {
    this.firmRepository = firmRepository;
    this.edgeRepository = edgeRepository;
    this.providerRepository = providerRepository;
    this.graphLock = graphLock;
  }

  /**
   * Uebernimmt ein Abrufergebnis in die Projektion.
   *
   * <p>{@link Found}: Kanten mit neuerem Stand anlegen oder aktualisieren; ist der Kopf neuer,
   * zusaetzlich Kopf und Dienstleister schreiben und Kanten der Firma deaktivieren, die im Abruf
   * fehlen und zuletzt vor dessen Start gesehen wurden. Aendert sich der Graph an einer Kante
   * (die global wirksame Zeile, also die neueste ueber alle Mandanten, unterscheidet sich vor und
   * nach dem Schreiben in Wirksamkeit, Mutter, Tochter oder Gueltigkeit), nimmt die Methode den
   * Applock {@link CorporateGroupGraphLock} und prueft vor dem Schreiben im Speicher, ob die
   * wirksamen Kanten danach einen Konzern-Zyklus bilden; dann bleibt alles unveraendert ({@link
   * FirmRelationApplyOutcome#CYCLE_REJECTED}, WARN mit den Firmen-IDs). Bleibt die wirksame Zeile
   * inhaltlich gleich (reine Auffrischung ohne Wechsel der wirksamen Zeile), braucht es weder Lock
   * noch Graph.
   *
   * <p>{@link FirmRelationFetchResult.NotFound}: Kopf deaktivieren (fuer eine nie gesehene Firma
   * einen Grabstein anlegen), Dienstleister leeren, laufenden Zeitraum schliessen und die aktiven
   * Kanten der Firma deaktivieren.
   *
   * <p>Dienstleisterwechsel: der laufende Zeitraum endet und der neue beginnt beim Abrufstart.
   * Begann der laufende Zeitraum spaeter (aelterer Abrufstart mit hoeherer Version), gilt dessen
   * Beginn als Wechselzeitpunkt, damit kein Zeitraum vor seinem Beginn endet.
   *
   * @param firmRef UUID der Firma in application
   * @param result Ergebnis des Abrufs
   * @param fetchStartedAt Zeitpunkt vor dem HTTP-Aufruf
   * @return Ergebnis der Anwendung
   * @throws IllegalStateException ausserhalb des Sync-Scopes oder ohne Mandanten-Kontext
   * @throws IllegalArgumentException bei einer Antwort fuer eine andere Firma oder einer Kante, die
   *     die Firma nicht beruehrt
   * @throws IllegalStateException wenn der Applock der Zykluspruefung nicht erworben wurde
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public FirmRelationApplyOutcome apply(
      final UUID firmRef,
      final FirmRelationFetchResult result,
      final LocalDateTime fetchStartedAt) {
    if (!FirmRelationSyncScope.isActive()) {
      throw new IllegalStateException(
          "FirmRelationProjectionService: Schreiben nur im Sync-Scope des"
              + " Firmenbeziehungs-Abgleichs erlaubt.");
    }
    Objects.requireNonNull(firmRef, "firmRef");
    Objects.requireNonNull(result, "result");
    Objects.requireNonNull(fetchStartedAt, "fetchStartedAt");
    final FirmRelationStatePayload state =
        result instanceof Found found ? Objects.requireNonNull(found.state(), "state") : null;
    if (state != null) {
      validate(firmRef, state);
    }
    final long tenantId = contextTenant().id();

    final Optional<TaskFirmRelation> locked = firmRepository.findByRefForUpdate(firmRef);
    if (state == null) {
      return applyNotFound(firmRef, tenantId, locked, fetchStartedAt);
    }
    return applyFound(firmRef, tenantId, locked, state, fetchStartedAt);
  }

  private FirmRelationApplyOutcome applyFound(
      final UUID firmRef,
      final long tenantId,
      final Optional<TaskFirmRelation> locked,
      final FirmRelationStatePayload state,
      final LocalDateTime fetchStartedAt) {
    final boolean headNewer = locked.isEmpty() || isHeadNewer(locked.get(), state, fetchStartedAt);

    // Kanten in fester Reihenfolge sperren, damit parallele Abrufe nicht verklemmen.
    final Map<UUID, CorporateGroupEdgePayload> fetched = edgesOf(state);
    final List<EdgeWrite> writes = new ArrayList<>();
    for (final CorporateGroupEdgePayload payload : fetched.values()) {
      final Optional<TaskGroupEdge> stored = edgeRepository.findByEdgeRef(payload.edgeId());
      if (stored.isEmpty()
          || isNewer(
              payload.version(),
              fetchStartedAt,
              stored.get().getSourceVersion(),
              stored.get().getFetchedAt())) {
        writes.add(new EdgeWrite(stored.orElse(null), payload));
      }
    }

    final List<TaskGroupEdge> missing = new ArrayList<>();
    if (headNewer) {
      for (final TaskGroupEdge edge : edgeRepository.findTouchingFirm(firmRef)) {
        if (!fetched.containsKey(edge.getEdgeRef()) && isActiveBefore(edge, fetchStartedAt)) {
          missing.add(edge);
        }
      }
    }

    if (!headNewer && writes.isEmpty()) {
      log.debug(
          "Firma {}: gespeicherter Stand ist nicht aelter als Version {} vom Abruf {}.",
          firmRef,
          state.version(),
          fetchStartedAt);
      return FirmRelationApplyOutcome.STALE;
    }

    final Optional<List<UUID>> cycle = findCycle(writes, missing, fetchStartedAt);
    if (cycle.isPresent()) {
      log.warn(
          "Firma {}: Stand Version {} abgewiesen, er haette einen Konzern-Zyklus ueber die"
              + " Firmen {} erzeugt; der letzte gueltige Stand bleibt.",
          firmRef,
          state.version(),
          cycle.get());
      return FirmRelationApplyOutcome.CYCLE_REJECTED;
    }

    for (final EdgeWrite write : writes) {
      edgeRepository.save(write.toEntity(tenantId, fetchStartedAt));
    }
    for (final TaskGroupEdge edge : missing) {
      deactivate(edge, fetchStartedAt);
    }
    if (headNewer) {
      final TaskFirmRelation head = locked.orElseGet(() -> newHead(tenantId, firmRef));
      switchProvider(firmRef, tenantId, state.providerFirmId(), fetchStartedAt);
      head.setEntityState(EntityState.ACTIVE);
      head.setSourceVersion(state.version());
      head.setFirmStatus(state.status());
      head.setProviderRef(state.providerFirmId());
      head.setFetchedAt(fetchStartedAt);
      firmRepository.save(head);
    }
    log.debug(
        "Firma {}: Stand Version {} uebernommen (Kopf {}, {} Kanten geschrieben, {} deaktiviert).",
        firmRef,
        state.version(),
        headNewer ? "neu" : "unveraendert",
        writes.size(),
        missing.size());
    return FirmRelationApplyOutcome.UPDATED;
  }

  private FirmRelationApplyOutcome applyNotFound(
      final UUID firmRef,
      final long tenantId,
      final Optional<TaskFirmRelation> locked,
      final LocalDateTime fetchStartedAt) {
    if (locked.isPresent() && !isBefore(locked.get().getFetchedAt(), fetchStartedAt)) {
      log.debug(
          "Firma {}: gespeicherter Stand vom {} ist nicht aelter als der 404-Abruf vom {}.",
          firmRef,
          locked.get().getFetchedAt(),
          fetchStartedAt);
      return FirmRelationApplyOutcome.STALE;
    }
    // Grabstein: auch eine nie gesehene Firma behaelt das Abruf-Wasserzeichen des 404.
    final TaskFirmRelation head = locked.orElseGet(() -> newHead(tenantId, firmRef));
    switchProvider(firmRef, tenantId, null, fetchStartedAt);
    for (final TaskGroupEdge edge : edgeRepository.findTouchingFirm(firmRef)) {
      if (isActiveBefore(edge, fetchStartedAt)) {
        deactivate(edge, fetchStartedAt);
      }
    }
    head.setEntityState(EntityState.DEACTIVE);
    // Nach 404 gibt es keinen Firmenstatus mehr (siehe TaskFirmRelation.firmStatus).
    head.setFirmStatus(null);
    head.setProviderRef(null);
    head.setFetchedAt(fetchStartedAt);
    firmRepository.save(head);
    log.info(
        "Firma {}: bei application nicht gefunden, Verbund-Kopf deaktiviert{}.",
        firmRef,
        locked.isEmpty() ? " (Grabstein angelegt)" : "");
    return FirmRelationApplyOutcome.DEACTIVATED;
  }

  /**
   * Prueft im Speicher, ob die geplanten Schreibvorgaenge einen Zyklus erzeugen. Grundlage sind
   * alle Kanten aller Mandanten ({@code runAsSystem}), ueberlagert mit den geplanten Zeilen.
   */
  private Optional<List<UUID>> findCycle(
      final List<EdgeWrite> writes,
      final List<TaskGroupEdge> missing,
      final LocalDateTime fetchStartedAt) {
    final Set<UUID> liveWrites = new TreeSet<>();
    final List<Edge> planned = new ArrayList<>();
    for (final EdgeWrite write : writes) {
      // Massgeblich ist die global wirksame Zeile der Kante (neueste ueber alle Mandanten), nicht
      // die Zeile des Mandanten: eine Auffrischung kann die wirksame Zeile wechseln.
      final List<TaskGroupEdge> rowsOfEdge =
          TenantContextHolder.runAsSystem(
              () -> edgeRepository.findAllByEdgeRef(write.payload().edgeId()));
      if (!write.changesGraph(rowsOfEdge, fetchStartedAt)) {
        // Der Graph bleibt an dieser Kante gleich: weder Lock noch Zykluspruefung noetig.
        continue;
      }
      final Edge edge = write.toGraphEdge(fetchStartedAt);
      planned.add(edge);
      if (edge.isLive()) {
        liveWrites.add(edge.edgeRef());
      }
    }
    if (liveWrites.isEmpty()) {
      // Deaktivieren und Auffrischen kann keinen Zyklus erzeugen: kein Lock, kein Graph.
      return Optional.empty();
    }
    for (final TaskGroupEdge edge : missing) {
      final Edge stored = Edge.from(edge);
      planned.add(
          new Edge(
              stored.edgeRef(),
              stored.parentRef(),
              stored.childRef(),
              false,
              stored.edgeStatus(),
              stored.validFrom(),
              stored.validTo(),
              stored.sourceVersion(),
              fetchStartedAt));
    }
    // Lock vor dem Lesen: die zweite Transaktion sieht danach den committeten Stand der ersten.
    graphLock.acquireExclusive();
    final List<TaskGroupEdge> all =
        TenantContextHolder.runAsSystem(edgeRepository::findAllForGraph);
    final List<Edge> rows = new ArrayList<>(all.size() + planned.size());
    for (final TaskGroupEdge edge : all) {
      rows.add(Edge.from(edge));
    }
    rows.addAll(planned);
    return CorporateGroupGraph.of(rows).findCycleThrough(liveWrites);
  }

  /** Schliesst den laufenden Zeitraum und oeffnet bei gesetztem Dienstleister einen neuen. */
  private void switchProvider(
      final UUID firmRef,
      final long tenantId,
      final UUID newProvider,
      final LocalDateTime fetchStartedAt) {
    final Optional<TaskFirmProvider> open = providerRepository.findOpen(firmRef);
    final UUID currentProvider = open.map(TaskFirmProvider::getProviderRef).orElse(null);
    if (Objects.equals(currentProvider, newProvider)) {
      return;
    }
    LocalDateTime switchAt = fetchStartedAt;
    if (open.isPresent()) {
      final TaskFirmProvider period = open.get();
      if (period.getStartsAt() != null && period.getStartsAt().isAfter(switchAt)) {
        switchAt = period.getStartsAt();
      }
      period.setEndsAt(switchAt);
      providerRepository.save(period);
    }
    if (newProvider != null) {
      final TaskFirmProvider period = new TaskFirmProvider();
      period.setTenantId(tenantId);
      period.setFirmRef(firmRef);
      period.setProviderRef(newProvider);
      period.setStartsAt(switchAt);
      period.setEndsAt(null);
      providerRepository.save(period);
    }
    log.debug(
        "Firma {}: Dienstleister {} -> {} ab {}.", firmRef, currentProvider, newProvider, switchAt);
  }

  private void deactivate(final TaskGroupEdge edge, final LocalDateTime fetchStartedAt) {
    edge.setEntityState(EntityState.DEACTIVE);
    // Der spaetere Abruf macht die Deaktivierung zur neuesten Zeile der Kante im Graphen.
    edge.setFetchedAt(fetchStartedAt);
    edgeRepository.save(edge);
  }

  private static boolean isHeadNewer(
      final TaskFirmRelation head,
      final FirmRelationStatePayload state,
      final LocalDateTime fetchStartedAt) {
    if (head.getEntityState() != EntityState.ACTIVE) {
      return isBefore(head.getFetchedAt(), fetchStartedAt);
    }
    return isNewer(state.version(), fetchStartedAt, head.getSourceVersion(), head.getFetchedAt());
  }

  private static boolean isNewer(
      final int version,
      final LocalDateTime fetchStartedAt,
      final Integer storedVersion,
      final LocalDateTime storedFetchedAt) {
    final int stored = storedVersion == null ? 0 : storedVersion;
    if (version != stored) {
      return version > stored;
    }
    return isBefore(storedFetchedAt, fetchStartedAt);
  }

  private static boolean isActiveBefore(
      final TaskGroupEdge edge, final LocalDateTime fetchStartedAt) {
    return edge.getEntityState() == EntityState.ACTIVE
        && isBefore(edge.getFetchedAt(), fetchStartedAt);
  }

  /** {@code stored} liegt vor {@code fetchStartedAt}; ein fehlender Zeitpunkt gilt als aelter. */
  private static boolean isBefore(final LocalDateTime stored, final LocalDateTime fetchStartedAt) {
    return stored == null || stored.isBefore(fetchStartedAt);
  }

  private static Map<UUID, CorporateGroupEdgePayload> edgesOf(
      final FirmRelationStatePayload state) {
    final Map<UUID, CorporateGroupEdgePayload> byRef = new TreeMap<>();
    for (final List<CorporateGroupEdgePayload> list :
        List.of(nullToEmpty(state.asParent()), nullToEmpty(state.asChild()))) {
      for (final CorporateGroupEdgePayload edge : list) {
        byRef.putIfAbsent(edge.edgeId(), edge);
      }
    }
    return byRef;
  }

  private static void validate(final UUID firmRef, final FirmRelationStatePayload state) {
    if (!firmRef.equals(state.firmId())) {
      throw new IllegalArgumentException(
          "Antwort fuer Firma " + state.firmId() + " passt nicht zu Firma " + firmRef + ".");
    }
    Objects.requireNonNull(state.version(), "version");
    for (final List<CorporateGroupEdgePayload> list :
        List.of(nullToEmpty(state.asParent()), nullToEmpty(state.asChild()))) {
      for (final CorporateGroupEdgePayload edge : list) {
        Objects.requireNonNull(edge, "edge");
        Objects.requireNonNull(edge.edgeId(), "edgeId");
        Objects.requireNonNull(edge.version(), "edge.version");
        Objects.requireNonNull(edge.parentFirmId(), "parentFirmId");
        Objects.requireNonNull(edge.childFirmId(), "childFirmId");
        if (!firmRef.equals(edge.parentFirmId()) && !firmRef.equals(edge.childFirmId())) {
          throw new IllegalArgumentException(
              "Kante " + edge.edgeId() + " beruehrt Firma " + firmRef + " nicht.");
        }
      }
    }
  }

  private static <T> List<T> nullToEmpty(final List<T> list) {
    return list == null ? List.of() : list;
  }

  private static TaskFirmRelation newHead(final long tenantId, final UUID firmRef) {
    final TaskFirmRelation head = new TaskFirmRelation();
    head.setTenantId(tenantId);
    head.setFirmRef(firmRef);
    // QUELL_VERSION 0 = nie mit 200 gesehen.
    head.setSourceVersion(0);
    return head;
  }

  private static TenantInfo contextTenant() {
    return TenantContextHolder.getTenant()
        .orElseThrow(
            () ->
                new IllegalStateException(
                    "FirmRelationProjectionService: kein Mandanten-Kontext im aktuellen Thread."));
  }

  /** Geplantes Schreiben einer Kante: vorhandene Zeile (oder leer) und neuer Stand. */
  private record EdgeWrite(TaskGroupEdge stored, CorporateGroupEdgePayload payload) {

    /**
     * Ob das Schreiben den Graphen an dieser Kante veraendert: die global wirksame Zeile (neueste
     * ueber alle Mandanten) vor und nach dem Schreiben unterscheidet sich in Wirksamkeit, Mutter,
     * Tochter oder Gueltigkeit. Die Zeile des eigenen Mandanten allein genuegt nicht: eine
     * Auffrischung mit lokal gleichem Inhalt kann die wirksame Zeile wechseln, wenn ihre Version
     * die einer anderen Mandantenzeile uebersteigt.
     *
     * @param rowsOfEdge alle Zeilen der Kante in allen Mandanten, auch die gespeicherte des
     *     Kontext-Mandanten
     * @param fetchStartedAt Abrufstart der neuen Zeile
     */
    boolean changesGraph(final List<TaskGroupEdge> rowsOfEdge, final LocalDateTime fetchStartedAt) {
      final List<Edge> rows = new ArrayList<>(rowsOfEdge.size() + 1);
      for (final TaskGroupEdge row : rowsOfEdge) {
        rows.add(Edge.from(row));
      }
      final Edge before = CorporateGroupGraph.of(rows).effectiveRow(payload.edgeId()).orElse(null);
      // Die neue Zeile ist neuer als die gespeicherte des Mandanten und ersetzt sie.
      rows.add(toGraphEdge(fetchStartedAt));
      final Edge after = CorporateGroupGraph.of(rows).effectiveRow(payload.edgeId()).orElse(null);
      return !Edge.sameGraphEffect(before, after);
    }

    Edge toGraphEdge(final LocalDateTime fetchStartedAt) {
      return new Edge(
          payload.edgeId(),
          payload.parentFirmId(),
          payload.childFirmId(),
          true,
          payload.status(),
          payload.validFrom(),
          payload.validTo(),
          payload.version(),
          fetchStartedAt);
    }

    TaskGroupEdge toEntity(final long tenantId, final LocalDateTime fetchStartedAt) {
      final TaskGroupEdge edge;
      if (stored != null) {
        edge = stored;
      } else {
        edge = new TaskGroupEdge();
        edge.setTenantId(tenantId);
        edge.setEdgeRef(payload.edgeId());
      }
      edge.setEntityState(EntityState.ACTIVE);
      edge.setParentRef(payload.parentFirmId());
      edge.setChildRef(payload.childFirmId());
      edge.setAssociationTypeRef(payload.associationTypeId());
      edge.setEdgeStatus(payload.status());
      edge.setValidFrom(payload.validFrom());
      edge.setValidTo(payload.validTo());
      edge.setSourceVersion(payload.version());
      edge.setFetchedAt(fetchStartedAt);
      return edge;
    }
  }
}
