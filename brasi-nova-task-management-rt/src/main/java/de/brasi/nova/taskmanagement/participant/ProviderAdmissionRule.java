package de.brasi.nova.taskmanagement.participant;

import de.brasi.nova.taskmanagement.firmrelation.FirmRelationReadService;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import java.util.Collections;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Aufnahme-Regel „Dienstleister“ (Intake #153, Thema 5): der Eigentuemer-Mandant der Aufgabe ist
 * laut Dienstleister-Projektion ({@link FirmRelationReadService}, nur lesend) GERADE Dienstleister
 * der fremden Firma. Dienstleister ist jede Firma der synchronisierten Beziehung, nicht fest Brasi
 * oder Firma 1.
 *
 * <p>Die Projektion arbeitet mit Firmen-UUIDs ({@code PROD_FIRMA.EXTERNALID}), Aufgaben und
 * Teilnehmer mit {@code PROD_FIRMA.ID}; die Abbildung laeuft ueber {@link FirmReadRepository} unter
 * {@code runAsSystem}. Die Gueltigkeit wird beim Lesen ausgewertet: endet die Beziehung, gilt das
 * ohne neues Ereignis. Fehlt die Projektion (Bean) oder eine Firma, lehnt die Regel fail-closed ab.
 */
@Component
@Order(10)
public class ProviderAdmissionRule implements ForeignAdmissionRule {

  private final ObjectProvider<FirmRelationReadService> readServiceProvider;
  private final FirmReadRepository firms;

  /**
   * Konstruktor-Injektion.
   *
   * @param readServiceProvider Dienstleister-Projektion, optional
   * @param firms Firmen fuer die Abbildung ID und UUID
   */
  public ProviderAdmissionRule(
      final ObjectProvider<FirmRelationReadService> readServiceProvider,
      final FirmReadRepository firms) {
    this.readServiceProvider = readServiceProvider;
    this.firms = firms;
  }

  @Override
  public AdmissionReason reason() {
    return AdmissionReason.PROVIDER;
  }

  /**
   * Ob {@code ownerTenantId} jetzt Dienstleister von {@code firmTenantId} ist.
   *
   * @param ownerTenantId moeglicher Dienstleister (interne Firmen-ID)
   * @param firmTenantId betreute Firma (interne Firmen-ID)
   * @return {@code true}, wenn die Projektion eine laufende Beziehung zeigt; fail-closed {@code
   *     false} ohne Projektion oder bei unbekannter Firma
   */
  @Override
  public boolean admits(final long ownerTenantId, final long firmTenantId) {
    final FirmRelationReadService readService = readServiceProvider.getIfAvailable();
    if (readService == null) {
      return false;
    }
    final Optional<UUID> providerRef = uuidOf(ownerTenantId);
    final Optional<UUID> firmRef = uuidOf(firmTenantId);
    if (providerRef.isEmpty() || firmRef.isEmpty()) {
      return false;
    }
    return readService.isCurrentProvider(providerRef.get(), firmRef.get());
  }

  /**
   * Firmen, deren Dienstleister jetzt {@code ownerTenantId} ist; dieselbe Projektion wie {@link
   * #admits}.
   *
   * @param ownerTenantId moeglicher Dienstleister (interne Firmen-ID)
   * @return UUIDs der betreuten Firmen ohne den Eigentuemer; fail-closed leer ohne Projektion oder
   *     bei unbekannter Firma
   */
  @Override
  public Set<UUID> admittedFirmRefs(final long ownerTenantId) {
    final FirmRelationReadService readService = readServiceProvider.getIfAvailable();
    if (readService == null) {
      return Set.of();
    }
    final Optional<UUID> providerRef = uuidOf(ownerTenantId);
    if (providerRef.isEmpty()) {
      return Set.of();
    }
    final Set<UUID> served = new TreeSet<>(readService.currentlyServedFirms(providerRef.get()));
    served.remove(providerRef.get());
    return Collections.unmodifiableSet(served);
  }

  private Optional<UUID> uuidOf(final long firmId) {
    return TenantContextHolder.runAsSystem(() -> firms.findUuidByTenantId(firmId));
  }
}
