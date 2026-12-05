package de.brasi.nova.taskmanagement.firmrelation;

import de.brasi.nova.taskmanagement.entity.TaskFirmProvider;
import de.brasi.nova.taskmanagement.entity.TaskGroupEdge;
import de.brasi.nova.taskmanagement.repository.TaskFirmProviderQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskGroupEdgeQueryRepository;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Liest die read-only Verbund-Projektion (Intake #153, Thema 2): oberste Mutter im Konzern und
 * Dienstleister einer Firma. Verbuende und Dienstleister reichen ueber Mandantengrenzen, deshalb
 * lesen alle Methoden mandantenuebergreifend ({@code @GlobalQuery}) unter {@code runAsSystem}.
 *
 * <p>Konzern: Gueltigkeit wird beim Lesen ausgewertet ({@link CorporateGroupGraph}, Ende
 * eingeschlossen); eine Firma ohne gueltige Mutter ist ihre eigene oberste Mutter. Dienstleister:
 * Zeitraum mit Beginn einschliesslich und Ende ausschliesslich, denn beim Wechsel ist das Ende der
 * alten Zeile der Beginn der neuen.
 */
@Service
public class FirmRelationReadService {

  private final TaskGroupEdgeQueryRepository edges;
  private final TaskFirmProviderQueryRepository providers;
  private final Clock clock;

  /**
   * Spring-Konstruktor: Uhr der Persistenz-Zone.
   *
   * @param edges Konzern-Kanten der Projektion
   * @param providers Dienstleister-Verlauf der Projektion
   * @param persistenceZoneId {@code app.time.persistence-zone}
   */
  @Autowired
  public FirmRelationReadService(
      final TaskGroupEdgeQueryRepository edges,
      final TaskFirmProviderQueryRepository providers,
      @Value("${app.time.persistence-zone:Europe/Berlin}") final String persistenceZoneId) {
    this(edges, providers, Clock.system(ZoneId.of(persistenceZoneId)));
  }

  /**
   * Konstruktor fuer Tests mit eigener Uhr.
   *
   * @param edges Konzern-Kanten der Projektion
   * @param providers Dienstleister-Verlauf der Projektion
   * @param clock Uhr in der Persistenz-Zone
   */
  FirmRelationReadService(
      final TaskGroupEdgeQueryRepository edges,
      final TaskFirmProviderQueryRepository providers,
      final Clock clock) {
    this.edges = edges;
    this.providers = providers;
    this.clock = clock;
  }

  /**
   * Oberste Mutter(n) einer Firma am Stichtag.
   *
   * @param firmRef UUID der Firma
   * @param day Stichtag
   * @return oberste Muetter; die Firma selbst, wenn sie keine gueltige Mutter hat
   */
  public Set<UUID> topParents(final UUID firmRef, final LocalDate day) {
    Objects.requireNonNull(firmRef, "firmRef");
    Objects.requireNonNull(day, "day");
    return graph().topParents(firmRef, day);
  }

  /**
   * Ob zwei Firmen am Stichtag eine gemeinsame oberste Mutter haben.
   *
   * @param firmA erste Firma
   * @param firmB zweite Firma
   * @param day Stichtag
   * @return {@code true} bei gemeinsamer oberster Mutter
   */
  public boolean shareTopParent(final UUID firmA, final UUID firmB, final LocalDate day) {
    Objects.requireNonNull(firmA, "firmA");
    Objects.requireNonNull(firmB, "firmB");
    Objects.requireNonNull(day, "day");
    return graph().shareTopParent(firmA, firmB, day);
  }

  /**
   * Dienstleister einer Firma zum Zeitpunkt.
   *
   * @param firmRef UUID der Firma
   * @param at Zeitpunkt in der Persistenz-Zone
   * @return Dienstleister oder leer, wenn die Firma zu diesem Zeitpunkt keinen hatte
   */
  public Optional<UUID> providerAt(final UUID firmRef, final LocalDateTime at) {
    Objects.requireNonNull(firmRef, "firmRef");
    Objects.requireNonNull(at, "at");
    final List<TaskFirmProvider> periods =
        TenantContextHolder.runAsSystem(() -> providers.findPeriodsOfFirm(firmRef));
    UUID provider = null;
    // Sortiert nach BEGINN: bei unerwarteter Ueberlappung gilt der juengste Zeitraum.
    for (final TaskFirmProvider period : periods) {
      if (covers(period, at)) {
        provider = period.getProviderRef();
      }
    }
    return Optional.ofNullable(provider);
  }

  /**
   * Ob eine Firma jetzt Dienstleister einer anderen Firma ist.
   *
   * @param providerRef UUID des moeglichen Dienstleisters
   * @param firmRef UUID der betreuten Firma
   * @return {@code true}, wenn {@code providerRef} jetzt Dienstleister von {@code firmRef} ist
   */
  public boolean isCurrentProvider(final UUID providerRef, final UUID firmRef) {
    Objects.requireNonNull(providerRef, "providerRef");
    return providerAt(firmRef, LocalDateTime.now(clock)).filter(providerRef::equals).isPresent();
  }

  /**
   * Liest alle Konzern-Kanten einmal und baut den Graphen auf. Aufrufer mit mehreren Pruefungen in
   * einem Aufruf (Listen) lesen den Graphen einmal und fragen ihn dann wiederholt, statt je
   * Pruefung neu zu lesen. Kein Cache: jeder Aufruf liest frisch aus der Projektion.
   *
   * @return Graph der aktuellen Projektion
   */
  public CorporateGroupGraph graph() {
    final List<TaskGroupEdge> rows = TenantContextHolder.runAsSystem(edges::findAllForGraph);
    final List<CorporateGroupGraph.Edge> graphEdges = new ArrayList<>(rows.size());
    for (final TaskGroupEdge row : rows) {
      graphEdges.add(CorporateGroupGraph.Edge.from(row));
    }
    return CorporateGroupGraph.of(graphEdges);
  }

  private static boolean covers(final TaskFirmProvider period, final LocalDateTime at) {
    final LocalDateTime start = period.getStartsAt();
    final LocalDateTime end = period.getEndsAt();
    return (start == null || !at.isBefore(start)) && (end == null || at.isBefore(end));
  }
}
