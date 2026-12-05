package de.brasi.nova.taskmanagement.notification;

import de.brasi.nova.taskmanagement.entity.TaskParticipant;
import de.brasi.nova.taskmanagement.entity.TaskUserState;
import de.brasi.nova.taskmanagement.participant.ForeignParticipantPolicy;
import de.brasi.nova.taskmanagement.participant.PersonalScope;
import de.brasi.nova.taskmanagement.repository.TaskParticipantQueryRepository;
import de.brasi.nova.taskmanagement.repository.TaskUserStateQueryRepository;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * Liest die fremden Empfaenger einer Aufgabe je Firma (Intake #153, Thema 5 Teil 2).
 *
 * <p>Quelle sind die fremden PERSON-Zeilen der Aufgabe in {@code TASK_PARTICIPANT} im Mandanten D
 * der Aufgabe ({@link TaskParticipantQueryRepository#findActiveForeignByTaskId}), nicht {@code
 * TASK_USER_STATE}: der State einer Person der Firma X liegt in X und ist in D nicht sichtbar. Die
 * Zeilen werden nach {@code PARTICIPANT_TENANT_ID} gruppiert; je Firma X wird genau einmal {@link
 * ForeignParticipantPolicy#currentReason} mit (D, X) gefragt. Massgeblich ist die Beziehung
 * <b>jetzt</b> (kein Stichtag): ist sie beendet oder bestand nie eine, faellt die Firma ganz heraus
 * - beendete Firmen bekommen weder Benachrichtigung noch Bump (wie Ausgetretene). Die Beziehung
 * wird nur in Java geprueft, die Policy bleibt die einzige Quelle.
 *
 * <p>Teilmengen:
 *
 * <ul>
 *   <li>{@link #readers}: alle Zeilen, auch ausgetretene (Archivleser) - fuer Bump und Signal; ohne
 *       State-Lesung;
 *   <li>{@link #members}: ohne Austritt ({@code EXIT_KIND} leer) und ohne Abmeldung ({@code
 *       UNSUBSCRIBED_AT} im State in X) - fuer DONE/CANCELLED;
 *   <li>{@link #assignees}: zusaetzlich {@code ASSIGNEE_FLAG} - fuer COMMENT/DUE.
 * </ul>
 *
 * <p><b>State in X:</b> je Firma mit mindestens einem Kandidaten genau EINE Lesung {@link
 * TaskUserStateQueryRepository#findByTaskId} unter {@link PersonalScope#inTenantOf}(X) - bindet
 * {@code TENANT_ID = USER_TENANT_ID = X} und nutzt den vollen Unique-Praefix, kein Scan ueber alle
 * States der Aufgabe. Aus derselben Lesung kommen Abmeldung und Mute ({@link ForeignRecipients}).
 * Aufrufer lesen im Lese-Block vor der ersten Schreibung (wie {@code findMutedByTaskId}); die
 * Lesungen sperren nicht, die Lock-Reihenfolge bleibt unveraendert.
 *
 * <p>Laeuft im Mandanten-Kontext D der Aufgabe ({@code :tenantId} der Teilnehmer-Abfrage).
 */
@Component
public class ForeignRecipientReader {

  private final TaskParticipantQueryRepository participantRepository;
  private final TaskUserStateQueryRepository userStateRepository;
  private final ForeignParticipantPolicy policy;
  private final PersonalScope personalScope;

  /** Konstruktor-Injektion aller Abhaengigkeiten. */
  public ForeignRecipientReader(
      final TaskParticipantQueryRepository participantRepository,
      final TaskUserStateQueryRepository userStateRepository,
      final ForeignParticipantPolicy policy,
      final PersonalScope personalScope) {
    this.participantRepository = participantRepository;
    this.userStateRepository = userStateRepository;
    this.policy = policy;
    this.personalScope = personalScope;
  }

  /**
   * Fremde Leser je Firma mit laufender Beziehung: alle Zeilen, auch ausgetretene (fuer Bump und
   * Signal). Keine State-Lesung.
   *
   * @param taskId interne Aufgaben-ID
   * @param taskTenantId Mandant D der Aufgabe
   * @return Personen je fremdem Mandanten, Mandanten aufsteigend; leere Firmen fehlen
   */
  public Map<Long, List<UUID>> readers(final long taskId, final long taskTenantId) {
    final Map<Long, List<UUID>> readers = new TreeMap<>();
    rowsByAdmittedTenant(taskId, taskTenantId)
        .forEach((tenantId, rows) -> readers.put(tenantId, refs(rows, row -> true)));
    return Collections.unmodifiableMap(readers);
  }

  /**
   * Fremde Mitglieder je Firma mit laufender Beziehung: ohne Austritt und ohne Abmeldung in X (fuer
   * DONE/CANCELLED).
   *
   * @param taskId interne Aufgaben-ID
   * @param taskTenantId Mandant D der Aufgabe
   * @return Personen je fremdem Mandanten, Mandanten aufsteigend; leere Firmen fehlen
   */
  public Map<Long, List<UUID>> members(final long taskId, final long taskTenantId) {
    return memberRecipients(taskId, taskTenantId).recipientsByTenant();
  }

  /**
   * Fremde Assignees je Firma mit laufender Beziehung: {@code ASSIGNEE_FLAG}, ohne Austritt und
   * ohne Abmeldung in X (fuer COMMENT/DUE).
   *
   * @param taskId interne Aufgaben-ID
   * @param taskTenantId Mandant D der Aufgabe
   * @return Personen je fremdem Mandanten, Mandanten aufsteigend; leere Firmen fehlen
   */
  public Map<Long, List<UUID>> assignees(final long taskId, final long taskTenantId) {
    return assigneeRecipients(taskId, taskTenantId).recipientsByTenant();
  }

  /**
   * Wie {@link #members}, mit dem Mute-Ergebnis derselben State-Lesung fuer {@link
   * NotificationMuteFilter#withoutMutedForeign}.
   *
   * @param taskId interne Aufgaben-ID
   * @param taskTenantId Mandant D der Aufgabe
   * @return Mitglieder und stumme Personen je fremdem Mandanten
   */
  public ForeignRecipients memberRecipients(final long taskId, final long taskTenantId) {
    return recipients(taskId, taskTenantId, row -> row.getExitKind() == null);
  }

  /**
   * Wie {@link #assignees}, mit dem Mute-Ergebnis derselben State-Lesung fuer {@link
   * NotificationMuteFilter#withoutMutedForeign}.
   *
   * @param taskId interne Aufgaben-ID
   * @param taskTenantId Mandant D der Aufgabe
   * @return Assignees und stumme Personen je fremdem Mandanten
   */
  public ForeignRecipients assigneeRecipients(final long taskId, final long taskTenantId) {
    return recipients(
        taskId, taskTenantId, row -> row.isAssigneeFlag() && row.getExitKind() == null);
  }

  private ForeignRecipients recipients(
      final long taskId, final long taskTenantId, final Predicate<TaskParticipant> rowFilter) {
    final Map<Long, List<UUID>> recipients = new TreeMap<>();
    final Map<Long, Set<UUID>> muted = new TreeMap<>();
    rowsByAdmittedTenant(taskId, taskTenantId)
        .forEach(
            (tenantId, rows) -> {
              final List<UUID> candidates = refs(rows, rowFilter);
              if (candidates.isEmpty()) {
                return;
              }
              final Supplier<List<TaskUserState>> readStates =
                  () -> userStateRepository.findByTaskId(taskId);
              final List<TaskUserState> states = personalScope.inTenantOf(tenantId, readStates);
              final Set<UUID> unsubscribed = new HashSet<>();
              final Set<UUID> mutedRefs = new HashSet<>();
              for (final TaskUserState state : states) {
                if (state.getUnsubscribedAt() != null) {
                  unsubscribed.add(state.getUserRef());
                }
                if (state.isMuted()) {
                  mutedRefs.add(state.getUserRef());
                }
              }
              final List<UUID> remaining =
                  candidates.stream().filter(ref -> !unsubscribed.contains(ref)).toList();
              if (!remaining.isEmpty()) {
                recipients.put(tenantId, remaining);
              }
              if (!mutedRefs.isEmpty()) {
                muted.put(tenantId, mutedRefs);
              }
            });
    return new ForeignRecipients(recipients, muted);
  }

  /**
   * Fremde PERSON-Zeilen der Aufgabe, gruppiert nach Firma; Firmen ohne laufende Beziehung (Policy
   * ohne Grund) fallen heraus. Die Policy wird je Firma genau einmal gefragt.
   */
  private Map<Long, List<TaskParticipant>> rowsByAdmittedTenant(
      final long taskId, final long taskTenantId) {
    final Map<Long, List<TaskParticipant>> byTenant = new TreeMap<>();
    for (final TaskParticipant row : participantRepository.findActiveForeignByTaskId(taskId)) {
      final Long tenantId = row.getParticipantTenantId();
      if (tenantId == null || tenantId == taskTenantId || row.getParticipantRef() == null) {
        continue;
      }
      byTenant.computeIfAbsent(tenantId, key -> new ArrayList<>()).add(row);
    }
    byTenant
        .keySet()
        .removeIf(tenantId -> policy.currentReason(taskTenantId, tenantId).isEmpty());
    return byTenant;
  }

  private static List<UUID> refs(
      final List<TaskParticipant> rows, final Predicate<TaskParticipant> rowFilter) {
    final Set<UUID> refs = new LinkedHashSet<>();
    for (final TaskParticipant row : rows) {
      if (rowFilter.test(row)) {
        refs.add(row.getParticipantRef());
      }
    }
    return List.copyOf(refs);
  }
}
