package de.brasi.nova.taskmanagement.firmrelation;

import de.brasi.nova.taskmanagement.entity.TaskGroupEdge;
import io.keel.framework.api.model.EntityState;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Lese-Graph der Konzern-Kanten (Intake #153, Thema 2), reine Klasse ohne Datenbankzugriff.
 *
 * <p>Dieselbe Kante kann in mehreren Mandanten projiziert sein. Je Kante gilt die Zeile mit der
 * hoechsten Quell-Version, bei Gleichstand die mit dem spaeteren Abruf. Eine Kante wirkt an einem
 * Stichtag, wenn ihre Zeile aktiv ist ({@code ENTITY_STATUS = ACTIVE}), ihr Status aus application
 * {@code ACTIVE} ist und der Stichtag in {@code [validFrom, validTo]} liegt (beide Grenzen
 * eingeschlossen, leer = offen). Die Gueltigkeit wird beim Lesen ausgewertet, ein Ablauf braucht
 * kein neues Ereignis.
 */
public final class CorporateGroupGraph {

  /** Status einer wirksamen Kante in application. */
  static final String ACTIVE_STATUS = "ACTIVE";

  private static final Comparator<Edge> NEWEST_FIRST =
      Comparator.comparingInt(Edge::sourceVersion)
          .thenComparing(
              Edge::fetchedAt, Comparator.nullsFirst(Comparator.<LocalDateTime>naturalOrder()))
          .reversed();

  /** Wirksame Zeile je Kante, nach Kanten-UUID sortiert (stabile Reihenfolge). */
  private final Map<UUID, Edge> effective;

  private CorporateGroupGraph(final Map<UUID, Edge> effective) {
    this.effective = effective;
  }

  /**
   * Baut den Graphen aus allen gespeicherten Zeilen (jeder Status, jeder Mandant).
   *
   * @param rows Kanten-Zeilen, auch mehrere je Kante
   * @return der Graph mit der neuesten Zeile je Kante
   */
  public static CorporateGroupGraph of(final Collection<Edge> rows) {
    Objects.requireNonNull(rows, "rows");
    final Map<UUID, Edge> newest = new TreeMap<>();
    for (final Edge row : rows) {
      Objects.requireNonNull(row, "row");
      newest.merge(row.edgeRef(), row, CorporateGroupGraph::newer);
    }
    return new CorporateGroupGraph(Collections.unmodifiableMap(newest));
  }

  /**
   * Die global wirksame Zeile einer Kante: die neueste Zeile ueber alle Mandanten, unabhaengig von
   * Status und Gueltigkeit.
   *
   * @param edgeRef UUID der Kante
   * @return die wirksame Zeile, leer ohne Zeile der Kante
   */
  Optional<Edge> effectiveRow(final UUID edgeRef) {
    return Optional.ofNullable(effective.get(Objects.requireNonNull(edgeRef, "edgeRef")));
  }

  /**
   * Oberste Muetter einer Firma am Stichtag: alle ueber wirksame Kanten erreichbaren Vorfahren ohne
   * eigene wirksame Mutter. Eine Firma ohne wirksame Mutter ist ihre eigene oberste Mutter. Zyklen
   * werden toleriert; liegt die Firma nur in einem Zyklus ohne Ausgang, gilt sie selbst.
   *
   * @param firmRef UUID der Firma
   * @param day Stichtag
   * @return die obersten Muetter, nie leer
   */
  public Set<UUID> topParents(final UUID firmRef, final LocalDate day) {
    Objects.requireNonNull(firmRef, "firmRef");
    Objects.requireNonNull(day, "day");
    final Map<UUID, List<UUID>> parentsByChild = new HashMap<>();
    for (final Edge edge : effectiveAt(day)) {
      parentsByChild
          .computeIfAbsent(edge.childRef(), key -> new ArrayList<>())
          .add(edge.parentRef());
    }
    final Set<UUID> tops = new TreeSet<>();
    final Set<UUID> visited = new HashSet<>();
    final Deque<UUID> pending = new ArrayDeque<>();
    pending.push(firmRef);
    visited.add(firmRef);
    while (!pending.isEmpty()) {
      final UUID current = pending.pop();
      final List<UUID> parents = parentsByChild.getOrDefault(current, List.of());
      if (parents.isEmpty()) {
        tops.add(current);
        continue;
      }
      for (final UUID parent : parents) {
        if (visited.add(parent)) {
          pending.push(parent);
        }
      }
    }
    if (tops.isEmpty()) {
      return Set.of(firmRef);
    }
    return Collections.unmodifiableSet(tops);
  }

  /**
   * Ob zwei Firmen am Stichtag mindestens eine oberste Mutter teilen.
   *
   * @param firmA erste Firma
   * @param firmB zweite Firma
   * @param day Stichtag
   * @return {@code true} bei gemeinsamer oberster Mutter
   */
  public boolean shareTopParent(final UUID firmA, final UUID firmB, final LocalDate day) {
    final Set<UUID> topsOfA = topParents(firmA, day);
    for (final UUID top : topParents(firmB, day)) {
      if (topsOfA.contains(top)) {
        return true;
      }
    }
    return false;
  }

  /**
   * Sucht einen Zyklus ueber eine der angegebenen Kanten. Geprueft wird an den Stichtagen {@link
   * LocalDate#MIN} und jedem Gueltig-ab-Datum einer wirksamen Kante: Nur dort kann eine neue
   * Ueberschneidung von Gueltigkeiten beginnen. Davon zaehlen nur Stichtage, an denen eine der
   * geprueften Kanten wirkt. Ein Zyklus liegt vor, wenn die Tochter einer der Kanten am Stichtag
   * ihre Mutter ueber wirksame Kanten erreicht.
   *
   * @param edgeRefs Kanten, deren Wirkung geprueft wird
   * @return der Weg von der Tochter zur Mutter (Firmen-UUIDs; die Kante schliesst den Kreis), leer
   *     ohne Zyklus
   */
  public Optional<List<UUID>> findCycleThrough(final Set<UUID> edgeRefs) {
    Objects.requireNonNull(edgeRefs, "edgeRefs");
    final List<UUID> checked = new ArrayList<>(new TreeSet<>(edgeRefs));
    final List<Edge> checkedEdges = new ArrayList<>(checked.size());
    for (final UUID edgeRef : checked) {
      final Edge edge = effective.get(edgeRef);
      if (edge != null && edge.isLive()) {
        checkedEdges.add(edge);
      }
    }
    final Set<LocalDate> days = new TreeSet<>();
    addIfAnyEffective(days, LocalDate.MIN, checkedEdges);
    for (final Edge edge : effective.values()) {
      if (edge.isLive() && edge.validFrom() != null) {
        addIfAnyEffective(days, edge.validFrom(), checkedEdges);
      }
    }
    for (final LocalDate day : days) {
      final List<Edge> live = effectiveAt(day);
      final Map<UUID, List<UUID>> childrenByParent = new LinkedHashMap<>();
      for (final Edge edge : live) {
        childrenByParent
            .computeIfAbsent(edge.parentRef(), key -> new ArrayList<>())
            .add(edge.childRef());
      }
      for (final UUID edgeRef : checked) {
        final Edge edge = effective.get(edgeRef);
        if (edge == null || !edge.isEffectiveAt(day)) {
          continue;
        }
        final Optional<List<UUID>> path =
            findPath(edge.childRef(), edge.parentRef(), childrenByParent);
        if (path.isPresent()) {
          return path;
        }
      }
    }
    return Optional.empty();
  }

  /**
   * Nimmt den Stichtag nur auf, wenn eine der geprueften Kanten an ihm wirkt: an allen anderen
   * Tagen liefert die Pruefung ohnehin nichts. So bleiben nur die Gueltig-ab-Daten, die in das
   * Gueltigkeitsfenster einer geprueften Kante fallen.
   */
  private static void addIfAnyEffective(
      final Set<LocalDate> days, final LocalDate day, final List<Edge> checkedEdges) {
    for (final Edge edge : checkedEdges) {
      if (edge.isEffectiveAt(day)) {
        days.add(day);
        return;
      }
    }
  }

  /** Die neuere von zwei Zeilen derselben Kante; bei vollem Gleichstand die bisherige. */
  private static Edge newer(final Edge current, final Edge candidate) {
    return NEWEST_FIRST.compare(candidate, current) < 0 ? candidate : current;
  }

  private List<Edge> effectiveAt(final LocalDate day) {
    final List<Edge> live = new ArrayList<>();
    for (final Edge edge : effective.values()) {
      if (edge.isEffectiveAt(day)) {
        live.add(edge);
      }
    }
    return live;
  }

  /** Breitensuche von {@code from} nach {@code to} entlang Mutter-zu-Tochter-Kanten. */
  private static Optional<List<UUID>> findPath(
      final UUID from, final UUID to, final Map<UUID, List<UUID>> childrenByParent) {
    final Map<UUID, UUID> predecessor = new HashMap<>();
    final Set<UUID> visited = new LinkedHashSet<>();
    final Deque<UUID> queue = new ArrayDeque<>();
    queue.add(from);
    visited.add(from);
    while (!queue.isEmpty()) {
      final UUID current = queue.poll();
      if (current.equals(to)) {
        final List<UUID> path = new ArrayList<>();
        for (UUID step = current; step != null; step = predecessor.get(step)) {
          path.add(step);
        }
        Collections.reverse(path);
        return Optional.of(List.copyOf(path));
      }
      for (final UUID child : childrenByParent.getOrDefault(current, List.of())) {
        if (visited.add(child)) {
          predecessor.put(child, current);
          queue.add(child);
        }
      }
    }
    return Optional.empty();
  }

  /**
   * Eine gespeicherte Zeile einer Konzern-Kante.
   *
   * @param edgeRef UUID der Kante in application
   * @param parentRef Mutter
   * @param childRef Tochter
   * @param active ob die Zeile aktiv ist ({@code ENTITY_STATUS = ACTIVE}; {@code false} = fehlte im
   *     letzten Abruf)
   * @param edgeStatus Status der Kante in application
   * @param validFrom Beginn der Gueltigkeit (einschliesslich), leer = offen
   * @param validTo Ende der Gueltigkeit (einschliesslich), leer = offen
   * @param sourceVersion Version der Kante in application
   * @param fetchedAt Abrufstart, mit dem die Zeile geschrieben wurde
   */
  public record Edge(
      UUID edgeRef,
      UUID parentRef,
      UUID childRef,
      boolean active,
      String edgeStatus,
      LocalDate validFrom,
      LocalDate validTo,
      int sourceVersion,
      LocalDateTime fetchedAt) {

    /** Prueft die Pflichtfelder. */
    public Edge {
      Objects.requireNonNull(edgeRef, "edgeRef");
      Objects.requireNonNull(parentRef, "parentRef");
      Objects.requireNonNull(childRef, "childRef");
    }

    /**
     * Zeile aus der Entity {@code TASK_KONZERN_KANTE}.
     *
     * @param row gespeicherte Kante
     * @return die Zeile fuer den Graphen
     */
    public static Edge from(final TaskGroupEdge row) {
      return new Edge(
          row.getEdgeRef(),
          row.getParentRef(),
          row.getChildRef(),
          row.getEntityState() == EntityState.ACTIVE,
          row.getEdgeStatus(),
          row.getValidFrom(),
          row.getValidTo(),
          row.getSourceVersion() == null ? 0 : row.getSourceVersion(),
          row.getFetchedAt());
    }

    /**
     * Ob zwei wirksame Zeilen einer Kante im Graphen dasselbe bewirken: beide nicht wirksam (auch
     * fehlend), oder beide wirksam mit gleicher Mutter, Tochter und Gueltigkeit. Version und
     * Abrufzeit zaehlen nicht.
     *
     * @param before wirksame Zeile vorher, {@code null} = keine
     * @param after wirksame Zeile nachher, {@code null} = keine
     * @return {@code true}, wenn der Graph an dieser Kante unveraendert bleibt
     */
    static boolean sameGraphEffect(final Edge before, final Edge after) {
      final boolean beforeLive = before != null && before.isLive();
      final boolean afterLive = after != null && after.isLive();
      if (!beforeLive || !afterLive) {
        return beforeLive == afterLive;
      }
      return before.parentRef().equals(after.parentRef())
          && before.childRef().equals(after.childRef())
          && Objects.equals(before.validFrom(), after.validFrom())
          && Objects.equals(before.validTo(), after.validTo());
    }

    /** Aktive Zeile mit Status {@code ACTIVE}, ohne Blick auf die Gueltigkeit. */
    boolean isLive() {
      return active && ACTIVE_STATUS.equals(edgeStatus);
    }

    /** Wirksam am Stichtag, Grenzen eingeschlossen. */
    boolean isEffectiveAt(final LocalDate day) {
      return isLive()
          && (validFrom == null || !day.isBefore(validFrom))
          && (validTo == null || !day.isAfter(validTo));
    }
  }
}
