package de.brasi.nova.taskmanagement.inbox;

import de.brasi.nova.taskmanagement.participant.ForeignParticipantPolicy;
import de.brasi.nova.taskmanagement.participant.UserStateService;
import de.brasi.nova.taskmanagement.repository.TaskParticipantQueryRepository;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Ermittelt die Eigentuemer-Mandanten, deren Aufgaben im fremden Zweig der Inbox- und
 * Archiv-Abfragen erscheinen (Intake #153, Thema 5 Teil 2).
 *
 * <p>Kandidaten sind die Mandanten D, in denen der Nutzer des Kontext-Mandanten X eine aktive
 * fremde PERSON-Zeile hat ({@link TaskParticipantQueryRepository#findForeignTaskTenantIds}). Die
 * Beziehung zwischen D und X bewertet allein die {@link ForeignParticipantPolicy} in Java: liefert
 * sie jetzt einen Grund, laeuft die Beziehung (aktive Eigentuemer), sonst ist sie beendet. Beendete
 * Beziehungen erscheinen nur in den Archivsichten „left“ und „all“.
 *
 * <p>Die Listen gelten zum Stand jetzt, nicht zum {@code asOf} eines Snapshots: endet eine
 * Beziehung zwischen zwei Seiten, verschieben sich Treffer (wie bei {@code visibleTagOwnerIds}).
 *
 * <p>Selbstheilung: aktive und „done“-Sichten verlangen den State des Nutzers in X. Fremde
 * Beteiligungen, die vor dem Thema angelegt wurden, haben ihn nicht; {@link #resolve} legt ihn fuer
 * die aktiven fremden Zeilen laufender Beziehungen idempotent an, bevor die Abfragen laufen. Das
 * geschieht im Kontext-Mandanten X, schreibt nur {@code TASK_USER_STATE} und sperrt keine Aufgabe
 * (Sperrfolge: State vor Aufgabe bleibt unberuehrt).
 *
 * <p>Leere Listen werden durch den Sentinel {@link #NONE} ersetzt (MSSQL kennt kein {@code IN ()}).
 * Fail-closed: ohne Mandantenkontext oder ohne Nutzer sind beide Listen {@link #NONE}.
 */
@Component
public class ForeignInboxScope {

  /** Sentinel fuer eine leere Mandantenliste; trifft keinen Mandanten. */
  static final List<Long> NONE = List.of(-1L);

  private final TaskParticipantQueryRepository participantQueryRepository;
  private final ForeignParticipantPolicy policy;
  private final UserStateService userStateService;

  /**
   * Konstruktor-Injektion.
   *
   * @param participantQueryRepository Lesezugriff auf die fremden Teilnehmerzeilen
   * @param policy Bewertung der Beziehung zwischen Eigentuemer-Mandant und Firma
   * @param userStateService Anlage fehlender States (Selbstheilung)
   */
  public ForeignInboxScope(
      final TaskParticipantQueryRepository participantQueryRepository,
      final ForeignParticipantPolicy policy,
      final UserStateService userStateService) {
    this.participantQueryRepository = participantQueryRepository;
    this.policy = policy;
    this.userStateService = userStateService;
  }

  /**
   * Teilt die Eigentuemer-Mandanten fremder Beteiligungen des Nutzers in laufende und beendete
   * Beziehungen auf.
   *
   * @param userRef UUID des Nutzers (aus dem Security-Context)
   * @return laufende und beendete Eigentuemer-Mandanten, jeweils nie leer ({@link #NONE})
   */
  public ForeignOwners resolve(final UUID userRef) {
    final Long firmTenantId = TenantContextHolder.getTenant().map(TenantInfo::id).orElse(null);
    if (firmTenantId == null || userRef == null) {
      return new ForeignOwners(NONE, NONE);
    }
    final List<Long> active = new ArrayList<>();
    final List<Long> ended = new ArrayList<>();
    for (final Long ownerTenantId : participantQueryRepository.findForeignTaskTenantIds(userRef)) {
      if (ownerTenantId == null || ownerTenantId.longValue() == firmTenantId.longValue()) {
        continue;
      }
      if (policy.currentReason(ownerTenantId, firmTenantId).isPresent()) {
        active.add(ownerTenantId);
      } else {
        ended.add(ownerTenantId);
      }
    }
    if (!active.isEmpty()) {
      ensureMissingStates(userRef, firmTenantId, active);
    }
    return new ForeignOwners(orNone(active), orNone(ended));
  }

  /**
   * Legt fehlende States aktiver fremder Beteiligungen in der Firma des Nutzers an (Selbstheilung):
   * je Aufgabe der laufenden Eigentuemer, zu der der Nutzer aktiv beteiligt ist, aber keinen State
   * in X hat. Idempotent und nebenlaeufig sicher: {@link UserStateService#ensure} faengt eine
   * parallele Erstanlage (Unique-Key) ab. Laeuft im Kontext-Mandanten X.
   */
  private void ensureMissingStates(
      final UUID userRef, final Long firmTenantId, final List<Long> activeOwnerIds) {
    final List<Long> taskIds =
        participantQueryRepository.findForeignTaskIdsWithoutState(userRef, activeOwnerIds);
    for (final Long taskId : taskIds) {
      userStateService.ensure(taskId, userRef, firmTenantId, List.of());
    }
  }

  private static List<Long> orNone(final List<Long> ids) {
    return ids.isEmpty() ? NONE : List.copyOf(ids);
  }

  /**
   * Eigentuemer-Mandanten des fremden Zweigs.
   *
   * @param activeOwnerIds Mandanten mit laufender Beziehung ({@code :foreignOwnerIds})
   * @param endedOwnerIds Mandanten mit beendeter Beziehung ({@code :endedOwnerIds})
   */
  public record ForeignOwners(List<Long> activeOwnerIds, List<Long> endedOwnerIds) {}
}
