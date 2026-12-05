package de.brasi.nova.taskmanagement.participant;

import de.brasi.nova.taskmanagement.firmrelation.FirmRelationReadService;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Aufnahme-Regel fuer fremde Teilnehmer (Intake #153, Thema 5).
 *
 * <p>Ein Nutzer einer fremden Firma X darf nur dann Teilnehmer einer Aufgabe werden, wenn der
 * Eigentuemer-Mandant der Aufgabe laut Dienstleister-Projektion ({@link FirmRelationReadService},
 * nur lesend) GERADE Dienstleister von X ist. Dienstleister ist jede Firma der synchronisierten
 * Beziehung, nicht fest Brasi oder Firma 1. Mandantengleiche Aufnahmen bleiben unveraendert
 * zulaessig und fragen nichts ab.
 *
 * <p>Die Projektion arbeitet mit Firmen-UUIDs ({@code PROD_FIRMA.EXTERNALID}), Aufgaben und
 * Teilnehmer mit {@code PROD_FIRMA.ID}; die Abbildung laeuft ueber {@link FirmReadRepository} unter
 * {@code runAsSystem}. Die Gueltigkeit wird beim Lesen ausgewertet: endet die Beziehung, gilt das
 * ohne neues Ereignis. Fehlt die Projektion (Bean) oder eine Firma, wird fail-closed abgelehnt.
 */
@Component
public class ForeignParticipantPolicy {

  private final ObjectProvider<FirmRelationReadService> readServiceProvider;
  private final FirmReadRepository firms;

  /**
   * Konstruktor-Injektion.
   *
   * @param readServiceProvider Dienstleister-Projektion, optional
   * @param firms Firmen fuer die Abbildung ID und UUID
   */
  public ForeignParticipantPolicy(
      final ObjectProvider<FirmRelationReadService> readServiceProvider,
      final FirmReadRepository firms) {
    this.readServiceProvider = readServiceProvider;
    this.firms = firms;
  }

  /**
   * Aufnahme-Regel: ob ein Nutzer der Firma {@code participantTenantId} Teilnehmer einer Aufgabe
   * des Mandanten {@code ownerTenantId} werden darf.
   *
   * @param ownerTenantId Mandant der Aufgabe (Eigentuemer)
   * @param participantTenantId Firma des aufzunehmenden Nutzers ({@code PARTICIPANT_TENANT_ID})
   * @return {@code true} bei gleichem Mandanten oder wenn der Eigentuemer gerade Dienstleister der
   *     Firma ist
   */
  public boolean mayAdmit(final long ownerTenantId, final long participantTenantId) {
    return ownerTenantId == participantTenantId
        || isCurrentProvider(ownerTenantId, participantTenantId);
  }

  /**
   * Ob {@code providerTenantId} jetzt Dienstleister von {@code firmTenantId} ist.
   *
   * @param providerTenantId moeglicher Dienstleister (interne Firmen-ID)
   * @param firmTenantId betreute Firma (interne Firmen-ID)
   * @return {@code true}, wenn die Projektion eine laufende Beziehung zeigt; fail-closed {@code
   *     false} ohne Projektion oder bei unbekannter Firma
   */
  public boolean isCurrentProvider(final long providerTenantId, final long firmTenantId) {
    final FirmRelationReadService readService = readServiceProvider.getIfAvailable();
    if (readService == null) {
      return false;
    }
    final Optional<UUID> providerRef = uuidOf(providerTenantId);
    final Optional<UUID> firmRef = uuidOf(firmTenantId);
    if (providerRef.isEmpty() || firmRef.isEmpty()) {
      return false;
    }
    return readService.isCurrentProvider(providerRef.get(), firmRef.get());
  }

  private Optional<UUID> uuidOf(final long firmId) {
    return TenantContextHolder.runAsSystem(() -> firms.findUuidByTenantId(firmId));
  }
}
