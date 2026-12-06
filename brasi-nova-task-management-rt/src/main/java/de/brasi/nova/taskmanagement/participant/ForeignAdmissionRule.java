package de.brasi.nova.taskmanagement.participant;

import java.util.Set;
import java.util.UUID;

/**
 * Austauschbare Aufnahme-Regel fuer fremde Teilnehmer (Intake #153, Thema 5).
 *
 * <p>{@link ForeignParticipantPolicy} fragt alle Regeln (Spring-Beans dieses Typs) der Reihe nach;
 * die erste, die zulaesst, liefert den Grund der Beteiligung. Heute: Dienstleister ({@link
 * ProviderAdmissionRule}) und Konzern ({@link GroupAdmissionRule}, Thema {@code
 * tm-group-participants}). Eine neue Regel ist eine weitere Bean mit eigenem {@link
 * AdmissionReason}; Policy und Aufrufer bleiben unveraendert. Regeln entscheiden nur ueber fremde
 * Firmen; mandantengleiche Aufnahmen prueft die Policy selbst und fragt keine Regel.
 */
public interface ForeignAdmissionRule {

  /**
   * Grund, den diese Regel liefert, wenn sie zulaesst.
   *
   * @return der Grund, nie {@code null}
   */
  AdmissionReason reason();

  /**
   * Ob ein Nutzer der Firma {@code firmTenantId} jetzt Teilnehmer einer Aufgabe des Mandanten
   * {@code ownerTenantId} sein darf. Die Gueltigkeit wird beim Aufruf ausgewertet; fehlt eine
   * Grundlage, muss die Regel fail-closed {@code false} liefern.
   *
   * @param ownerTenantId Mandant der Aufgabe (Eigentuemer)
   * @param firmTenantId fremde Firma des Nutzers ({@code PARTICIPANT_TENANT_ID})
   * @return {@code true}, wenn die Regel zulaesst
   */
  boolean admits(long ownerTenantId, long firmTenantId);

  /**
   * Alle fremden Firmen, fuer die diese Regel jetzt zulaesst (Aufzaehlung zu {@link #admits}, Thema
   * {@code tm-foreign-participant-picker}). Muss dieselbe Grundlage wie {@link #admits} nutzen,
   * damit Liste und Aufnahme uebereinstimmen; die Firma des Eigentuemers ist nie enthalten. Fehlt
   * eine Grundlage, liefert die Regel fail-closed eine leere Menge.
   *
   * @param ownerTenantId Mandant der Aufgabe (Eigentuemer)
   * @return UUIDs der zulaessigen Firmen ({@code PROD_FIRMA.EXTERNALID}), nie {@code null}
   */
  Set<UUID> admittedFirmRefs(long ownerTenantId);
}
