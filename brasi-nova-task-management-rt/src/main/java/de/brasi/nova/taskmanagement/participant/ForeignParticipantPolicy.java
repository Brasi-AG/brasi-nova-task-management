package de.brasi.nova.taskmanagement.participant;

import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Aufnahme-Regel fuer fremde Teilnehmer (Intake #153, Thema 5).
 *
 * <p>Ein Nutzer einer fremden Firma X darf nur dann Teilnehmer einer Aufgabe werden, wenn eine der
 * austauschbaren {@link ForeignAdmissionRule Regeln} es fuer den Eigentuemer-Mandanten der Aufgabe
 * und X jetzt zulaesst. Heute gibt es die Regeln „Dienstleister“ ({@link
 * ProviderAdmissionRule}, zuerst) und „gemeinsamer Konzern“ ({@link GroupAdmissionRule}, Thema {@code
 * tm-group-participants}); ein weiterer Grund kommt als weitere Bean dazu, ohne diese Klasse
 * umzubauen. Es genuegt eine zulassende Regel: endet ein Grund, bleibt die Teilnahme ueber den
 * anderen aktiv; Grund ist der der ersten zulassenden Regel. Mandantengleiche Aufnahmen bleiben
 * unveraendert zulaessig und fragen keine Regel. Ohne zulassende Regel wird fail-closed abgelehnt.
 */
@Component
public class ForeignParticipantPolicy {

  private final List<ForeignAdmissionRule> rules;

  /**
   * Konstruktor-Injektion.
   *
   * @param rules alle Aufnahme-Regeln fuer fremde Firmen (Reihenfolge nach {@code @Order})
   */
  public ForeignParticipantPolicy(final List<ForeignAdmissionRule> rules) {
    this.rules = List.copyOf(rules);
  }

  /**
   * Aufnahme-Regel: ob ein Nutzer der Firma {@code participantTenantId} Teilnehmer einer Aufgabe
   * des Mandanten {@code ownerTenantId} werden darf.
   *
   * @param ownerTenantId Mandant der Aufgabe (Eigentuemer)
   * @param participantTenantId Firma des aufzunehmenden Nutzers ({@code PARTICIPANT_TENANT_ID})
   * @return {@code true} bei gleichem Mandanten oder wenn eine Regel jetzt zulaesst
   */
  public boolean mayAdmit(final long ownerTenantId, final long participantTenantId) {
    return ownerTenantId == participantTenantId
        || currentReason(ownerTenantId, participantTenantId).isPresent();
  }

  /**
   * Grund, aus dem die fremde Firma {@code firmTenantId} jetzt an Aufgaben des Mandanten {@code
   * ownerTenantId} teilnehmen darf: der Grund der ersten zulassenden Regel.
   *
   * @param ownerTenantId Mandant der Aufgabe (Eigentuemer)
   * @param firmTenantId fremde Firma ({@code PARTICIPANT_TENANT_ID})
   * @return der Grund, leer, wenn keine Regel zulaesst (Beziehung beendet oder nie bestanden)
   */
  public Optional<AdmissionReason> currentReason(
      final long ownerTenantId, final long firmTenantId) {
    for (final ForeignAdmissionRule rule : rules) {
      if (rule.admits(ownerTenantId, firmTenantId)) {
        return Optional.of(rule.reason());
      }
    }
    return Optional.empty();
  }
}
