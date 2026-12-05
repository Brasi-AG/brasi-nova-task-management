package de.brasi.nova.taskmanagement.tag;

import de.brasi.nova.taskmanagement.firmrelation.CorporateGroupGraph;
import de.brasi.nova.taskmanagement.firmrelation.FirmRelationReadService;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * {@link TagVisibilityPolicy} ueber die read-only Verbund-Projektion ({@link
 * FirmRelationReadService}).
 *
 * <p>Die Projektion arbeitet mit Firmen-UUIDs ({@code PROD_FIRMA.EXTERNALID}), Tags und Mandanten
 * mit {@code PROD_FIRMA.ID}; die Abbildung laeuft ueber {@link FirmReadRepository} unter {@code
 * runAsSystem} (Firmen eines Verbunds liegen in fremden Mandanten). Stichtag ist der heutige Tag in
 * der Persistenz-Zone.
 *
 * <p>Die Projektion wird ueber {@link ObjectProvider} bezogen: fehlt der Bean (z. B. in Tests, die
 * das Paket {@code firmrelation} nicht scannen), sind Verbund-Tags unsichtbar und es gibt keinen
 * Eigentuemer (fail-closed). Globale Tags bleiben davon unberuehrt.
 */
@Component
public class GroupTagVisibilityPolicy implements TagVisibilityPolicy {

  private final ObjectProvider<FirmRelationReadService> readServiceProvider;
  private final FirmReadRepository firms;
  private final Clock clock;

  /**
   * Spring-Konstruktor: Uhr der Persistenz-Zone.
   *
   * @param readServiceProvider Verbund-Projektion, optional
   * @param firms Firmen fuer die Abbildung ID und UUID
   * @param persistenceZoneId {@code app.time.persistence-zone}
   */
  @Autowired
  public GroupTagVisibilityPolicy(
      final ObjectProvider<FirmRelationReadService> readServiceProvider,
      final FirmReadRepository firms,
      @Value("${app.time.persistence-zone:Europe/Berlin}") final String persistenceZoneId) {
    this(readServiceProvider, firms, Clock.system(ZoneId.of(persistenceZoneId)));
  }

  /**
   * Konstruktor fuer Tests mit eigener Uhr.
   *
   * @param readServiceProvider Verbund-Projektion, optional
   * @param firms Firmen fuer die Abbildung ID und UUID
   * @param clock Uhr in der Persistenz-Zone
   */
  GroupTagVisibilityPolicy(
      final ObjectProvider<FirmRelationReadService> readServiceProvider,
      final FirmReadRepository firms,
      final Clock clock) {
    this.readServiceProvider = readServiceProvider;
    this.firms = firms;
    this.clock = clock;
  }

  @Override
  public boolean isSelectable(final long ownerTenantId, final long firmId) {
    if (ownerTenantId == GLOBAL_OWNER) {
      return true;
    }
    final FirmRelationReadService readService = readServiceProvider.getIfAvailable();
    if (readService == null) {
      return false;
    }
    final Optional<UUID> ownerRef = uuidOf(ownerTenantId);
    final Optional<UUID> firmRef = uuidOf(firmId);
    if (ownerRef.isEmpty() || firmRef.isEmpty()) {
      return false;
    }
    return readService.shareTopParent(ownerRef.get(), firmRef.get(), today());
  }

  /**
   * {@inheritDoc}
   *
   * <p>Ebene 2: {@code settingFirmId} wird nicht ausgewertet (vorgesehen fuer Thema 6).
   */
  @Override
  public boolean isAssignmentVisible(
      final long ownerTenantId, final long settingFirmId, final long viewerFirmId) {
    return isSelectable(ownerTenantId, viewerFirmId);
  }

  @Override
  public Optional<Long> ownerFor(final long creatingFirmId) {
    final FirmRelationReadService readService = readServiceProvider.getIfAvailable();
    if (readService == null) {
      return Optional.empty();
    }
    final Optional<UUID> firmRef = uuidOf(creatingFirmId);
    if (firmRef.isEmpty()) {
      return Optional.empty();
    }
    final Set<UUID> topParents = readService.topParents(firmRef.get(), today());
    Long owner = null;
    for (final UUID topParent : topParents) {
      final Optional<Long> id =
          TenantContextHolder.runAsSystem(() -> firms.findTenantIdByUuid(topParent));
      if (id.isPresent() && (owner == null || id.get() < owner)) {
        owner = id.get();
      }
    }
    return Optional.ofNullable(owner);
  }

  @Override
  public TagVisibilityPolicy scoped() {
    return new ScopedPolicy();
  }

  /**
   * Regel fuer einen Aufruf: liest den Graphen der Projektion hoechstens einmal (bei der ersten
   * Verbund-Pruefung), baut daraus den Index der obersten Muetter einmal auf (ein Stichtag je
   * Aufruf) und liest die UUID je Firma hoechstens einmal, statt je Tag oder Zuordnung neu zu
   * lesen oder die Kanten neu zuzuordnen. Eine Liste kostet so {@code O(Tags + Kanten)}. Kein Cache
   * ueber den Aufruf hinaus, nicht thread-sicher.
   */
  private final class ScopedPolicy implements TagVisibilityPolicy {

    private final Map<Long, Optional<UUID>> refs = new HashMap<>();
    private CorporateGroupGraph.TopParentIndex index;

    @Override
    public boolean isSelectable(final long ownerTenantId, final long firmId) {
      if (ownerTenantId == GLOBAL_OWNER) {
        return true;
      }
      final FirmRelationReadService readService = readServiceProvider.getIfAvailable();
      if (readService == null) {
        return false;
      }
      final Optional<UUID> ownerRef = refOf(ownerTenantId);
      final Optional<UUID> firmRef = refOf(firmId);
      if (ownerRef.isEmpty() || firmRef.isEmpty()) {
        return false;
      }
      if (index == null) {
        index = readService.graph().topParentIndex(today());
      }
      return index.shareTopParent(ownerRef.get(), firmRef.get());
    }

    @Override
    public boolean isAssignmentVisible(
        final long ownerTenantId, final long settingFirmId, final long viewerFirmId) {
      return isSelectable(ownerTenantId, viewerFirmId);
    }

    @Override
    public Optional<Long> ownerFor(final long creatingFirmId) {
      return GroupTagVisibilityPolicy.this.ownerFor(creatingFirmId);
    }

    @Override
    public TagVisibilityPolicy scoped() {
      return this;
    }

    private Optional<UUID> refOf(final long firmId) {
      return refs.computeIfAbsent(firmId, GroupTagVisibilityPolicy.this::uuidOf);
    }
  }

  private Optional<UUID> uuidOf(final long firmId) {
    return TenantContextHolder.runAsSystem(() -> firms.findUuidByTenantId(firmId));
  }

  private LocalDate today() {
    return LocalDate.now(clock);
  }
}
