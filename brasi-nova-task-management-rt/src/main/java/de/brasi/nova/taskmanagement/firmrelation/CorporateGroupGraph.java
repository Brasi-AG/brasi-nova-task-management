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
 * <p>Dieselbe Kante kann in mehreren Mandanten projiziert sein. Je Kante gilt genau eine Zeile,
 * die wirksame Zeile nach {@link #EFFECTIVE_ROW_ORDER}. Eine Kante wirkt an einem Stichtag, wenn
 * ihre Zeile aktiv ist ({@code ENTITY_STATUS = ACTIVE}), ihr Status aus application {@code ACTIVE}
 * ist und der Stichtag in {@code [validFrom, validTo]} liegt (beide Grenzen eingeschlossen, leer =
 * offen). Die Gueltigkeit wird beim Lesen ausgewertet, ein Ablauf braucht kein neues Ereignis.
 */
public final class CorporateGroupGraph {

  /** Status einer wirksamen Kante in application. */
  static final String ACTIVE_STATUS = "ACTIVE";

  /**
   * Die einzige Regel fuer die wirksame Zeile einer Kante, die erste Zeile dieser Ordnung gilt:
   * Quell-Version absteigend, Abrufzeit absteigend, dann {@code TENANT_ID} aufsteigend, dann {@code
   * ID} aufsteigend. Version und Abrufzeit entsprechen der Neuheitsregel der Projektion; Mandant und
   * ID sind fachlich neutral und machen nur den Gleichstand eindeutig, damit Aenderungspruefung,
   * Graph-Aufbau und Abfragen dieselbe Zeile waehlen, unabhaengig von der Lesereihenfolge. Fehlende
   * Abrufzeit gilt als aelteste, fehlende ID (noch nicht gespeicherte Zeile) als groesste. Die
   * Abfragen in {@code TaskGroupEdgeQueryRepository} sortieren in derselben Reihenfolge.
   */
  static final Comparator<Edge> EFFECTIVE_ROW_ORDER =
      Comparator.comparingInt(Edge::sourceVersion)
          .reversed()
          .thenComparing(
              Edge::fetchedAt, Comparator.nullsLast(Comparator.<LocalDateTime>reverseOrder()))
          .thenComparing(Edge::tenantId, Comparator.nullsLast(Comparator.<Long>naturalOrder()))
          .thenComparing(Edge::rowId, Comparator.nullsLast(Comparator.<Long>naturalOrder()));

  /** Wirksame Zeile je Kante, nach Kanten-UUID sortiert (stabile Reihenfolge). */
  private final Map<UUID, Edge> effective;

  private CorporateGroupGraph(final Map<UUID, Edge> effective) {
    this.effective = effective;
  }

  /**
   * Baut den Graphen aus allen gespeicherten Zeilen (jeder Status, jeder Mandant).
   *
   * @param rows Kanten-Zeilen, auch mehrere je Kante
   * @return der Graph mit der wirksamen Zeile je Kante
   */
  public static CorporateGroupGraph of(final Collection<Edge> rows) {
    Objects.requireNonNull(rows, "rows");
    final Map<UUID, Edge> chosen = new TreeMap<>();
    for (final Edge row : rows) {
      Objects.requireNonNull(row, "row");
      chosen.merge(row.edgeRef(), row, CorporateGroupGraph::preferred);
    }
    return new CorporateGroupGraph(Collections.unmodifiableMap(chosen));
  }

  /**
   * Die wirksame Zeile unter den Zeilen einer Kante nach {@link #EFFECTIVE_ROW_ORDER}.
   *
   * @param rowsOfEdge Zeilen derselben Kante, gleich in welcher Reihenfolge
   * @return die wirksame Zeile, leer ohne Zeilen
   */
  static Optional<Edge> effectiveRowOf(final Collection<Edge> rowsOfEdge) {
    return rowsOfEdge.stream().min(EFFECTIVE_ROW_ORDER);
  }

  /**
   * Ueberlagert gespeicherte Zeilen mit geplanten: Eine geplante Zeile ersetzt die gespeicherte
   * Zeile desselben Mandanten und derselben Kante ({@code UNIQUE (TENANT_ID, KANTE_REF)}).
   *
   * @param stored gespeicherte Zeilen
   * @param planned geplante Zeilen
   * @return die Zeilen nach dem Schreiben
   */
  static List<Edge> overlay(final Collection<Edge> stored, final Collection<Edge> planned) {
    final Set<RowKey> replaced = new HashSet<>();
    for (final Edge row : planned) {
      replaced.add(RowKey.of(row));
    }
    final List<Edge> rows = new ArrayList<>(stored.size() + planned.size());
    for (final Edge row : stored) {
      if (!replaced.contains(RowKey.of(row))) {
        rows.add(row);
      }
    }
    rows.addAll(planned);
    return rows;
  }

  /**
   * Die global wirksame Zeile einer Kante, unabhaengig von Status und Gueltigkeit.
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
    for (final Edge edge : effective.values()) {
      if (edge.isEffectiveAt(day)) {
        parentsByChild
            .computeIfAbsent(edge.childRef(), key -> new ArrayList<>())
            .add(edge.parentRef());
      }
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
   * Sucht einen Zyklus ueber eine der angegebenen Kanten: Fuer eine wirksame Kante Mutter -> Tochter
   * liegt ein Zyklus vor, wenn die Tochter an einem Tag im Fenster der Kante ihre Mutter ueber
   * Kanten erreicht, die an genau diesem Tag alle wirken.
   *
   * <p>Inkrementell statt je Stichtag ueber den Gesamtgraphen: Die Nachbarschaft wird einmal je
   * Aufruf aufgebaut. Je gepruefter Kante werden zuerst die Firmen bestimmt, die von der Tochter
   * aus vorwaerts und von der Mutter aus rueckwaerts ueber Kanten erreichbar sind, deren Fenster
   * das Fenster der Kante schneidet. Erreicht die Tochter die Mutter so nicht, gibt es keinen
   * Zyklus (der haeufige Fall, linear in der Kantenzahl). Sonst werden nur die Kanten zwischen
   * beiden Mengen betrachtet und nur an ihren Grenzpunkten geprueft: Besteht ein Pfad an einem Tag
   * {@code d}, dann auch am spaetesten Gueltig-ab seiner Kanten und der gepruften Kante, denn bis
   * {@code d} endet keine davon. Dieser Tag ist der Beginn des Fensters der gepruften Kante oder
   * ein Gueltig-ab einer Kante dazwischen. Ein Zyklus, der nur in einem Teilfenster besteht, wird
   * so erkannt; Kanten, deren Fenster sich nicht gemeinsam ueberschneiden, bilden keinen.
   *
   * @param edgeRefs Kanten, deren Wirkung geprueft wird
   * @return der Weg von der Tochter zur Mutter (Firmen-UUIDs; die Kante schliesst den Kreis), leer
   *     ohne Zyklus
   */
  public Optional<List<UUID>> findCycleThrough(final Set<UUID> edgeRefs) {
    Objects.requireNonNull(edgeRefs, "edgeRefs");
    final Map<UUID, List<Edge>> outgoing = new HashMap<>();
    final Map<UUID, List<Edge>> incoming = new HashMap<>();
    for (final Edge edge : effective.values()) {
      if (edge.isLive()) {
        outgoing.computeIfAbsent(edge.parentRef(), key -> new ArrayList<>()).add(edge);
        incoming.computeIfAbsent(edge.childRef(), key -> new ArrayList<>()).add(edge);
      }
    }
    for (final UUID edgeRef : new TreeSet<>(edgeRefs)) {
      final Edge checked = effective.get(edgeRef);
      if (checked == null || !checked.isLive()) {
        continue;
      }
      final Optional<List<UUID>> path = cycleThrough(checked, outgoing, incoming);
      if (path.isPresent()) {
        return path;
      }
    }
    return Optional.empty();
  }

  private static Optional<List<UUID>> cycleThrough(
      final Edge checked,
      final Map<UUID, List<Edge>> outgoing,
      final Map<UUID, List<Edge>> incoming) {
    final Set<UUID> forward = reachable(checked.childRef(), checked, outgoing, true);
    if (!forward.contains(checked.parentRef())) {
      return Optional.empty();
    }
    final Set<UUID> backward = reachable(checked.parentRef(), checked, incoming, false);
    final Map<UUID, List<Edge>> between = new LinkedHashMap<>();
    final Set<LocalDate> days = new TreeSet<>();
    days.add(checked.validFrom() == null ? LocalDate.MIN : checked.validFrom());
    for (final UUID parent : forward) {
      if (!backward.contains(parent)) {
        continue;
      }
      for (final Edge edge : outgoing.getOrDefault(parent, List.of())) {
        if (backward.contains(edge.childRef()) && edge.overlaps(checked)) {
          between.computeIfAbsent(parent, key -> new ArrayList<>()).add(edge);
          if (edge.validFrom() != null && checked.isEffectiveAt(edge.validFrom())) {
            days.add(edge.validFrom());
          }
        }
      }
    }
    for (final LocalDate day : days) {
      final Optional<List<UUID>> path =
          findPath(checked.childRef(), checked.parentRef(), between, day);
      if (path.isPresent()) {
        return path;
      }
    }
    return Optional.empty();
  }

  /**
   * Firmen, die von {@code start} aus ueber lebende Kanten mit Fensterueberschneidung zur gepruften
   * Kante erreichbar sind; {@code forward} folgt Mutter -> Tochter, sonst Tochter -> Mutter.
   */
  private static Set<UUID> reachable(
      final UUID start,
      final Edge checked,
      final Map<UUID, List<Edge>> adjacency,
      final boolean forward) {
    final Set<UUID> visited = new HashSet<>();
    final Deque<UUID> queue = new ArrayDeque<>();
    visited.add(start);
    queue.add(start);
    while (!queue.isEmpty()) {
      final UUID current = queue.poll();
      for (final Edge edge : adjacency.getOrDefault(current, List.of())) {
        final UUID next = forward ? edge.childRef() : edge.parentRef();
        if (edge.overlaps(checked) && visited.add(next)) {
          queue.add(next);
        }
      }
    }
    return visited;
  }

  /** Die bevorzugte von zwei Zeilen derselben Kante nach {@link #EFFECTIVE_ROW_ORDER}. */
  private static Edge preferred(final Edge current, final Edge candidate) {
    return EFFECTIVE_ROW_ORDER.compare(candidate, current) < 0 ? candidate : current;
  }

  /** Breitensuche von {@code from} nach {@code to} ueber Kanten, die am Stichtag wirken. */
  private static Optional<List<UUID>> findPath(
      final UUID from,
      final UUID to,
      final Map<UUID, List<Edge>> outgoing,
      final LocalDate day) {
    final Map<UUID, UUID> predecessor = new HashMap<>();
    final Set<UUID> visited = new HashSet<>();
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
      for (final Edge edge : outgoing.getOrDefault(current, List.of())) {
        if (edge.isEffectiveAt(day) && visited.add(edge.childRef())) {
          predecessor.put(edge.childRef(), current);
          queue.add(edge.childRef());
        }
      }
    }
    return Optional.empty();
  }

  /** Schluessel einer Zeile: Mandant und Kante ({@code UNIQUE (TENANT_ID, KANTE_REF)}). */
  private record RowKey(Long tenantId, UUID edgeRef) {

    static RowKey of(final Edge row) {
      return new RowKey(row.tenantId(), row.edgeRef());
    }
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
   * @param tenantId Mandant der Zeile ({@code TENANT_ID})
   * @param rowId ID der Zeile, leer fuer eine noch nicht gespeicherte Zeile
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
      LocalDateTime fetchedAt,
      Long tenantId,
      Long rowId) {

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
          row.getFetchedAt(),
          row.getTenantId(),
          row.getId());
    }

    /**
     * Dieselbe Zeile, deaktiviert mit spaeterem Abruf.
     *
     * @param fetchedAt Abrufstart der Deaktivierung
     * @return die deaktivierte Zeile
     */
    Edge deactivatedAt(final LocalDateTime fetchedAt) {
      return new Edge(
          edgeRef,
          parentRef,
          childRef,
          false,
          edgeStatus,
          validFrom,
          validTo,
          sourceVersion,
          fetchedAt,
          tenantId,
          rowId);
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

    /** Ob sich die Gueltigkeitsfenster beider Zeilen in mindestens einem Tag ueberschneiden. */
    boolean overlaps(final Edge other) {
      return (validFrom == null || other.validTo == null || !validFrom.isAfter(other.validTo))
          && (validTo == null || other.validFrom == null || !validTo.isBefore(other.validFrom));
    }
  }
}
