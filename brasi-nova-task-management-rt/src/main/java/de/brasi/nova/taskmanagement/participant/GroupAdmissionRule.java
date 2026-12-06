package de.brasi.nova.taskmanagement.participant;

import de.brasi.nova.taskmanagement.firmrelation.FirmRelationReadService;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import java.time.Clock;
import java.time.ZoneId;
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
 * <p>Geruest: die Logik folgt; bis dahin lehnt die Regel immer ab.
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
   * @return vorerst immer {@code false}
   */
  @Override
  public boolean admits(final long ownerTenantId, final long firmTenantId) {
    // Geruest, Logik folgt.
    return false;
  }
}
