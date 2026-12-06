package de.brasi.nova.taskmanagement.participant;

import de.brasi.nova.taskmanagement.participant.model.ParticipantFirmSummary;
import de.brasi.nova.taskmanagement.refentity.Firm;
import de.brasi.nova.taskmanagement.refentity.FirmReadRepository;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Liste der fremden Firmen, deren aktive Nutzer der eigene Mandant jetzt an Aufgaben beteiligen
 * darf (Intake #153, Thema {@code tm-foreign-participant-picker}, {@code GET
 * /api/v1/tasks/participant-firms}).
 *
 * <p>Keine zweite Regel: die Firmen kommen aus {@link ForeignParticipantPolicy#admittedFirms}, also
 * aus denselben {@link ForeignAdmissionRule Regeln} und derselben Projektion wie die Aufnahme.
 * Namen liest der Dienst unter {@code runAsSystem} aus {@code PROD_FIRMA}, weil die Firmen in
 * fremden Mandanten liegen. Firmen ohne aktiven Stammsatz und der eigene Mandant fallen weg. Kein
 * Cache und keine Seiten: die Mengen sind klein, jeder Aufruf liest frisch.
 */
@Service
public class ParticipantFirmService {

  /** Hoechstens so viele UUIDs je {@code IN}-Abfrage (Parametergrenze von SQL Server: 2100). */
  static final int CHUNK_SIZE = 1000;

  /** Anzeige-Reihenfolge: Name ohne Gross-/Kleinschreibung, leerer Name zuletzt, dann UUID. */
  private static final Comparator<ParticipantFirmSummary> ORDER =
      Comparator.comparing(
              ParticipantFirmSummary::name, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
          .thenComparing(ParticipantFirmSummary::firmId);

  private final ForeignParticipantPolicy policy;
  private final FirmReadRepository firms;

  /**
   * Konstruktor-Injektion.
   *
   * @param policy Aufnahme-Regel fuer fremde Teilnehmer
   * @param firms Firmen ({@code PROD_FIRMA}), nur lesend
   */
  public ParticipantFirmService(
      final ForeignParticipantPolicy policy, final FirmReadRepository firms) {
    this.policy = policy;
    this.firms = firms;
  }

  /**
   * Zulaessige fremde Firmen fuer Aufgaben des Mandanten {@code ownerTenantId}.
   *
   * @param ownerTenantId eigener Mandant (interne Firmen-ID)
   * @return die Firmen nach Name und UUID sortiert, leer ohne zulaessige Firma
   */
  public List<ParticipantFirmSummary> list(final long ownerTenantId) {
    final Map<UUID, Set<AdmissionReason>> admitted = policy.admittedFirms(ownerTenantId);
    if (admitted.isEmpty()) {
      return List.of();
    }
    final List<UUID> refs = new ArrayList<>(admitted.keySet());
    final List<Firm> loaded = new ArrayList<>();
    for (int from = 0; from < refs.size(); from += CHUNK_SIZE) {
      final List<UUID> chunk = refs.subList(from, Math.min(from + CHUNK_SIZE, refs.size()));
      loaded.addAll(
          TenantContextHolder.runAsSystem(() -> firms.findActiveFirmsByUuids(List.copyOf(chunk))));
    }
    final List<ParticipantFirmSummary> result = new ArrayList<>(loaded.size());
    for (final Firm firm : loaded) {
      final Set<AdmissionReason> reasons = admitted.get(firm.getUuid());
      if (reasons == null || reasons.isEmpty() || isOwner(firm, ownerTenantId)) {
        continue;
      }
      result.add(
          new ParticipantFirmSummary(firm.getUuid(), firm.getName(), sortedReasons(reasons)));
    }
    result.sort(ORDER);
    return List.copyOf(result);
  }

  private static boolean isOwner(final Firm firm, final long ownerTenantId) {
    return firm.getId() != null && firm.getId() == ownerTenantId;
  }

  private static List<AdmissionReason> sortedReasons(final Set<AdmissionReason> reasons) {
    final List<AdmissionReason> sorted = new ArrayList<>(reasons);
    sorted.sort(Comparator.naturalOrder());
    return List.copyOf(sorted);
  }
}
