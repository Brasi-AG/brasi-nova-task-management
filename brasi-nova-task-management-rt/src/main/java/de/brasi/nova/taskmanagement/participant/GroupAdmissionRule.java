package de.brasi.nova.taskmanagement.participant;

import de.brasi.nova.taskmanagement.firmrelation.FirmRelationReadService;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Aufnahme-Regel „gemeinsamer Konzern“ (Intake #153, Thema {@code tm-group-participants}): der
 * Eigentuemer-Mandant der Aufgabe und die fremde Firma haben heute laut Verbund-Projektion ({@link
 * FirmRelationReadService}, nur lesend) eine gemeinsame oberste Konzernmutter.
 *
 * <p>Fachlich nach Entscheid Punkt 26: es zaehlt nur der Konzern (Beteiligung und Kammer filtert
 * schon application, tm filtert nichts); die Zugehoerigkeit ist transitiv (Enkelin derselben
 * obersten Mutter genuegt); eine Firma mit zwei Konzernmuettern teilt mit beiden Verbuenden, die
 * Verbuende untereinander nicht. Austritt: ergibt keine wirksame Kante mehr eine gemeinsame oberste
 * Mutter (Tag nach {@code GUELTIG_BIS}, Kantenstatus nicht aktiv, Kante beim Resync entfallen),
 * liefert die Regel {@code false}; ohne weiteren Grund wird die Teilnahme damit ENDED. Ausgewertet
 * wird beim Lesen ohne Ereignis und ohne Cache, Stichtag ist der heutige Tag der Persistenz-Zone.
 *
 * <p>Die Projektion arbeitet mit Firmen-UUIDs ({@code PROD_FIRMA.EXTERNALID}), Aufgaben und
 * Teilnehmer mit {@code PROD_FIRMA.ID}; die Abbildung laeuft ueber {@link FirmReadRepository} unter
 * {@code runAsSystem}. Fehlt die Projektion (Bean) oder eine Firma, oder sind beide Mandanten
 * gleich, lehnt die Regel fail-closed ab.
 */
@Component
@Order(20)
public class GroupAdmissionRule implements ForeignAdmissionRule {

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
  public GroupAdmissionRule(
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
  GroupAdmissionRule(
      final ObjectProvider<FirmRelationReadService> readServiceProvider,
      final FirmReadRepository firms,
      final Clock clock) {
    this.readServiceProvider = readServiceProvider;
    this.firms = firms;
    this.clock = clock;
  }

  @Override
  public AdmissionReason reason() {
    return AdmissionReason.GROUP;
  }

  /**
   * Ob {@code ownerTenantId} und {@code firmTenantId} heute eine gemeinsame oberste Konzernmutter
   * haben.
   *
   * @param ownerTenantId Mandant der Aufgabe (interne Firmen-ID)
   * @param firmTenantId fremde Firma (interne Firmen-ID)
   * @return {@code true}, wenn die Projektion heute eine gemeinsame oberste Mutter zeigt;
   *     fail-closed {@code false} ohne Projektion, bei unbekannter Firma oder gleichem Mandanten
   */
  @Override
  public boolean admits(final long ownerTenantId, final long firmTenantId) {
    if (ownerTenantId == firmTenantId) {
      return false;
    }
    final FirmRelationReadService readService = readServiceProvider.getIfAvailable();
    if (readService == null) {
      return false;
    }
    final Optional<UUID> ownerRef = uuidOf(ownerTenantId);
    final Optional<UUID> firmRef = uuidOf(firmTenantId);
    if (ownerRef.isEmpty() || firmRef.isEmpty()) {
      return false;
    }
    return readService.shareTopParent(ownerRef.get(), firmRef.get(), today());
  }

  /**
   * Firmen, die heute eine gemeinsame oberste Konzernmutter mit {@code ownerTenantId} haben;
   * dieselbe Projektion und derselbe Stichtag wie {@link #admits}. Der Graph wird einmal gelesen.
   *
   * @param ownerTenantId Mandant der Aufgabe (interne Firmen-ID)
   * @return UUIDs der Verbundfirmen ohne den Eigentuemer; fail-closed leer ohne Projektion oder bei
   *     unbekannter Firma
   */
  @Override
  public Set<UUID> admittedFirmRefs(final long ownerTenantId) {
    final FirmRelationReadService readService = readServiceProvider.getIfAvailable();
    if (readService == null) {
      return Set.of();
    }
    final Optional<UUID> ownerRef = uuidOf(ownerTenantId);
    if (ownerRef.isEmpty()) {
      return Set.of();
    }
    return readService.graph().firmsSharingTopParent(ownerRef.get(), today());
  }

  private Optional<UUID> uuidOf(final long firmId) {
    return TenantContextHolder.runAsSystem(() -> firms.findUuidByTenantId(firmId));
  }

  private LocalDate today() {
    return LocalDate.now(clock);
  }
}
