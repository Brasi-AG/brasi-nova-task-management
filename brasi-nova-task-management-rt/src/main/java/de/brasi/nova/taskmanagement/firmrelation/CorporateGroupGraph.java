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
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Lese-Graph der Konzern-Kanten (Intake #153, Thema 2), reine Klasse ohne Datenbankzugriff.
 *
 * <p>Dieselbe Kante kann in mehreren Mandanten projiziert sein. Je Kante gilt genau eine Zeile, die
 * wirksame Zeile nach {@link #EFFECTIVE_ROW_ORDER}. Eine Kante wirkt an einem Stichtag, wenn ihre
 * Zeile aktiv ist ({@code ENTITY_STATUS = ACTIVE}), ihr Status aus application {@code ACTIVE} ist
 * und der Stichtag in {@code [validFrom, validTo]} liegt (beide Grenzen eingeschlossen, leer =
 * offen). Die Gueltigkeit wird beim Lesen ausgewertet, ein Ablauf braucht kein neues Ereignis.
 */
public final class CorporateGroupGraph {

  /** Status einer wirksamen Kante in application. */
  static final String ACTIVE_STATUS = "ACTIVE";

  /**
   * Die einzige Regel fuer die wirksame Zeile einer Kante, die erste Zeile dieser Ordnung gilt:
   * Quell-Version absteigend, Abrufzeit absteigend, dann {@code TENANT_ID} aufsteigend, dann {@code
   * ID} aufsteigend. Version und Abrufzeit entsprechen der Neuheitsregel der Projektion; Mandant
   * und ID sind fachlich neutral und machen nur den Gleichstand eindeutig, damit
   * Aenderungspruefung, Graph-Aufbau und Abfragen dieselbe Zeile waehlen, unabhaengig von der
   * Lesereihenfolge. Fehlende Abrufzeit gilt als aelteste, fehlende ID (noch nicht gespeicherte
   * Zeile) als groesste. Die Abfragen in {@code TaskGroupEdgeQueryRepository} sortieren in
   * derselben Reihenfolge.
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
    return topParentIndex(day).topParents(firmRef);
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
    return topParentIndex(day).shareTopParent(firmA, firmB);
  }

  /**
   * Alle Firmen, die am Stichtag mindestens eine oberste Mutter mit {@code firmRef} teilen, ohne
   * die Firma selbst (Aufzaehlung zu {@link #shareTopParent}).
   *
   * @param firmRef UUID der Firma
   * @param day Stichtag
   * @return die Verbundfirmen, sortiert, leer ohne Verbund
   */
  public Set<UUID> firmsSharingTopParent(final UUID firmRef, final LocalDate day) {
    return topParentIndex(day).firmsSharingTopParentWith(firmRef);
  }

  /**
   * Baut die Zuordnung Tochter -> wirksame Muetter fuer einen Stichtag einmal auf. Aufrufer mit
   * vielen Pruefungen am selben Stichtag (Listen) fragen den Index wiederholt, statt die Kanten je
   * Pruefung neu zuzuordnen; die Regeln sind dieselben wie bei {@link #topParents} und {@link
   * #shareTopParent}.
   *
   * @param day Stichtag
   * @return der Index fuer den Stichtag
   */
  public TopParentIndex topParentIndex(final LocalDate day) {
    Objects.requireNonNull(day, "day");
    final Map<UUID, List<UUID>> parentsByChild = new HashMap<>();
    for (final Edge edge : effective.values()) {
      if (edge.isEffectiveAt(day)) {
        parentsByChild
            .computeIfAbsent(edge.childRef(), key -> new ArrayList<>())
            .add(edge.parentRef());
      }
    }
    return new TopParentIndex(parentsByChild);
  }

  /**
   * Oberste Muetter am festen Stichtag, mit einmal aufgebauter Kantenzuordnung. Die obersten
   * Muetter je Firma werden beim ersten Abruf berechnet und gemerkt; eine Liste kostet so {@code
   * O(Kanten + Pruefungen)} plus je verschiedener Firma einmal deren Vorfahrensuche. Nicht
   * thread-sicher, nur fuer einen Aufruf gedacht.
   */
  public static final class TopParentIndex {

    private final Map<UUID, List<UUID>> parentsByChild;
    private final Map<UUID, Set<UUID>> topsByFirm = new HashMap<>();

    private TopParentIndex(final Map<UUID, List<UUID>> parentsByChild) {
      this.parentsByChild = parentsByChild;
    }

    /**
     * Oberste Muetter einer Firma, siehe {@link CorporateGroupGraph#topParents}. Wiederholte Abrufe
     * derselben Firma liefern dieselbe Menge.
     *
     * @param firmRef UUID der Firma
     * @return die obersten Muetter, nie leer
     */
    public Set<UUID> topParents(final UUID firmRef) {
      Objects.requireNonNull(firmRef, "firmRef");
      return topsByFirm.computeIfAbsent(firmRef, this::searchTopParents);
    }

    /**
     * Ob zwei Firmen mindestens eine oberste Mutter teilen, siehe {@link
     * CorporateGroupGraph#shareTopParent}.
     *
     * @param firmA erste Firma
     * @param firmB zweite Firma
     * @return {@code true} bei gemeinsamer oberster Mutter
     */
    public boolean shareTopParent(final UUID firmA, final UUID firmB) {
      final Set<UUID> topsOfA = topParents(firmA);
      for (final UUID top : topParents(firmB)) {
        if (topsOfA.contains(top)) {
          return true;
        }
      }
      return false;
    }

    /**
     * Alle Firmen, die mit {@code firmRef} mindestens eine oberste Mutter teilen, ohne die Firma
     * selbst. Kandidaten sind die Firmen der wirksamen Kanten (Toechter und Muetter); eine Firma
     * ohne wirksame Kante ist nur ihre eigene oberste Mutter und teilt mit niemandem. Jeder
     * Kandidat wird mit {@link #shareTopParent} geprueft, also nach derselben Regel wie die
     * Einzelpruefung.
     *
     * @param firmRef UUID der Firma
     * @return die Verbundfirmen, sortiert, nie {@code null}
     */
    public Set<UUID> firmsSharingTopParentWith(final UUID firmRef) {
      Objects.requireNonNull(firmRef, "firmRef");
      final Set<UUID> candidates = new TreeSet<>(parentsByChild.keySet());
      for (final List<UUID> parents : parentsByChild.values()) {
        candidates.addAll(parents);
      }
      candidates.remove(firmRef);
      final Set<UUID> sharing = new TreeSet<>();
      for (final UUID candidate : candidates) {
        if (shareTopParent(firmRef, candidate)) {
          sharing.add(candidate);
        }
      }
      return Collections.unmodifiableSet(sharing);
    }

    private Set<UUID> searchTopParents(final UUID firmRef) {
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
  }

  /**
   * Sucht einen Zyklus ueber eine der angegebenen Kanten: Fuer eine wirksame Kante Mutter ->
   * Tochter mit Fenster {@code W} liegt ein Zyklus vor, wenn es einen Pfad Tochter -> ... -> Mutter
   * gibt, dessen Kantenfenster zusammen mit {@code W} mindestens einen gemeinsamen Tag haben. Ein
   * Zyklus, der nur in einem Teilfenster besteht, wird erkannt; Kanten ohne gemeinsamen Tag bilden
   * keinen.
   *
   * <p>Ansatz: eine einzige Suche ueber Zustaende (Firma, Schnittfenster) statt einer Breitensuche
   * je Stichtag. Das Schnittfenster ist der Schnitt der Fenster entlang des Pfads, beginnend mit
   * {@code W}; als Schnitt von Intervallen ist es wieder ein Intervall. Ein Zustand mit leerem
   * Fenster wird verworfen, ebenso ein Zustand, dessen Fenster in einem an derselben Firma bereits
   * angenommenen Fenster enthalten ist (Dominanz): Jede Fortsetzung des kleineren Fensters ist auch
   * mit dem groesseren moeglich. Die Zustaende werden nach Beginn aufsteigend, bei Gleichstand nach
   * Ende absteigend abgearbeitet; jede Fortsetzung ist in dieser Ordnung nicht kleiner als ihr
   * Vorgaenger. Darum haben alle frueher angenommenen Fenster einer Firma keinen spaeteren Beginn,
   * und die Dominanzpruefung braucht je Firma nur das groesste bisher angenommene Ende.
   *
   * <p>Die Annahme, der Graph sei je Tag ein Wald (hoechstens eine wirksame Mutter je Tochter und
   * Tag), wird nicht genutzt: Sie gilt nicht, eine Tochter darf mehrere wirksame Muetter haben
   * (siehe {@link #topParents}).
   *
   * <p>Komplexitaet je gepruefter Kante, mit {@code m} lebenden Kanten: Die an einer Firma
   * angenommenen Fenster haben streng steigenden Beginn und streng steigendes Ende, je Firma also
   * hoechstens {@code min(F, T) + 1} Annahmen, mit {@code F} verschiedenen Gueltig-ab- und {@code
   * T} verschiedenen Gueltig-bis-Werten. Jede Annahme liest die ausgehenden Kanten einmal, das
   * ergibt hoechstens {@code O(m * min(F, T) * log(m))}. Im ueblichen Fall offener oder gleicher
   * Enden wird jede Firma genau einmal angenommen: {@code O(m log m)}, unabhaengig von der Zahl
   * verschiedener Gueltig-ab-Werte. Die fruehere Pruefung je Stichtag kostete {@code O(F * m)}, bei
   * einer Kette oder einem Faecher mit vielen Gueltig-ab-Werten also quadratisch.
   *
   * @param edgeRefs Kanten, deren Wirkung geprueft wird
   * @return der Weg von der Tochter zur Mutter (Firmen-UUIDs; die Kante schliesst den Kreis), leer
   *     ohne Zyklus
   */
  public Optional<List<UUID>> findCycleThrough(final Set<UUID> edgeRefs) {
    Objects.requireNonNull(edgeRefs, "edgeRefs");
    final Map<UUID, List<Edge>> outgoing = new HashMap<>();
    for (final Edge edge : effective.values()) {
      if (edge.isLive()) {
        outgoing.computeIfAbsent(edge.parentRef(), key -> new ArrayList<>()).add(edge);
      }
    }
    for (final UUID edgeRef : new TreeSet<>(edgeRefs)) {
      final Edge checked = effective.get(edgeRef);
      if (checked == null || !checked.isLive()) {
        continue;
      }
      final Optional<List<UUID>> path = cycleThrough(checked, outgoing);
      if (path.isPresent()) {
        return path;
      }
    }
    return Optional.empty();
  }

  /**
   * Suche ueber Zustaende (Firma, Schnittfenster) von der Tochter zur Mutter der gepruften Kante,
   * siehe {@link #findCycleThrough}.
   */
  private static Optional<List<UUID>> cycleThrough(
      final Edge checked, final Map<UUID, List<Edge>> outgoing) {
    final LocalDate windowStart = startOf(checked);
    final LocalDate windowEnd = endOf(checked);
    if (windowStart.isAfter(windowEnd)) {
      return Optional.empty();
    }
    final UUID target = checked.parentRef();
    final Map<UUID, LocalDate> acceptedEnd = new HashMap<>();
    final PriorityQueue<PathState> queue = new PriorityQueue<>(PathState.ORDER);
    long sequence = 0;
    queue.add(new PathState(checked.childRef(), windowStart, windowEnd, null, sequence++));
    while (!queue.isEmpty()) {
      final PathState current = queue.poll();
      if (isDominated(current, acceptedEnd)) {
        continue;
      }
      acceptedEnd.put(current.firm, current.end);
      if (current.firm.equals(target)) {
        return Optional.of(current.path());
      }
      for (final Edge edge : outgoing.getOrDefault(current.firm, List.of())) {
        final LocalDate start = later(current.start, startOf(edge));
        final LocalDate end = earlier(current.end, endOf(edge));
        if (start.isAfter(end)) {
          continue;
        }
        final PathState next = new PathState(edge.childRef(), start, end, current, sequence++);
        if (!isDominated(next, acceptedEnd)) {
          queue.add(next);
        }
      }
    }
    return Optional.empty();
  }

  /**
   * Ob ein an derselben Firma angenommenes Fenster den Zustand enthaelt. Alle angenommenen Fenster
   * beginnen nicht spaeter (Abarbeitungsordnung), es genuegt also der Vergleich mit dem groessten
   * angenommenen Ende.
   */
  private static boolean isDominated(
      final PathState state, final Map<UUID, LocalDate> acceptedEnd) {
    final LocalDate end = acceptedEnd.get(state.firm);
    return end != null && !end.isBefore(state.end);
  }

  /** Beginn des Fensters einer Kante, offen = {@link LocalDate#MIN}. */
  private static LocalDate startOf(final Edge edge) {
    return edge.validFrom() == null ? LocalDate.MIN : edge.validFrom();
  }

  /** Ende des Fensters einer Kante, offen = {@link LocalDate#MAX}. */
  private static LocalDate endOf(final Edge edge) {
    return edge.validTo() == null ? LocalDate.MAX : edge.validTo();
  }

  private static LocalDate later(final LocalDate a, final LocalDate b) {
    return a.isAfter(b) ? a : b;
  }

  private static LocalDate earlier(final LocalDate a, final LocalDate b) {
    return a.isBefore(b) ? a : b;
  }

  /** Die bevorzugte von zwei Zeilen derselben Kante nach {@link #EFFECTIVE_ROW_ORDER}. */
  private static Edge preferred(final Edge current, final Edge candidate) {
    return EFFECTIVE_ROW_ORDER.compare(candidate, current) < 0 ? candidate : current;
  }

  /**
   * Zustand der Zyklussuche: Firma, Schnittfenster {@code [start, end]} des Pfads bis hierher und
   * Vorgaenger fuer den Rueckweg. Bewusst kein Record, damit {@code equals}, {@code hashCode} und
   * {@code toString} nicht rekursiv ueber lange Vorgaengerketten laufen.
   */
  private static final class PathState {

    /** Beginn aufsteigend, Ende absteigend, dann Erzeugungsreihenfolge (deterministisch). */
    static final Comparator<PathState> ORDER =
        Comparator.<PathState, LocalDate>comparing(state -> state.start)
            .thenComparing(state -> state.end, Comparator.<LocalDate>reverseOrder())
            .thenComparingLong(state -> state.sequence);

    private final UUID firm;
    private final LocalDate start;
    private final LocalDate end;
    private final PathState previous;
    private final long sequence;

    PathState(
        final UUID firm,
        final LocalDate start,
        final LocalDate end,
        final PathState previous,
        final long sequence) {
      this.firm = firm;
      this.start = start;
      this.end = end;
      this.previous = previous;
      this.sequence = sequence;
    }

    /** Die Firmen vom Startzustand bis zu diesem Zustand. */
    List<UUID> path() {
      final List<UUID> path = new ArrayList<>();
      for (PathState step = this; step != null; step = step.previous) {
        path.add(step.firm);
      }
      Collections.reverse(path);
      return List.copyOf(path);
    }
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
  }
}
