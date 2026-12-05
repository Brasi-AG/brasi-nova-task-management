package de.brasi.nova.taskmanagement.attachment;

import de.brasi.nova.taskmanagement.entity.Task;
import de.brasi.nova.taskmanagement.repository.BaseTaskRepository;
import de.brasi.nova.taskmanagement.security.CurrentActor;
import de.brasi.nova.taskmanagement.security.ForeignTaskAccess;
import de.brasi.nova.taskmanagement.security.TaskMembershipGuard;
import de.brasi.nova.taskmanagement.security.TaskMembershipGuard.Mode;
import io.keel.framework.api.exception.EntityNotFoundException;
import io.keel.framework.api.model.EntityState;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import org.springframework.stereotype.Component;

/**
 * Zugriff auf die Aufgabe eines Anhang-Endpunkts mit Mitgliedschaftspruefung (Intake #152).
 *
 * <p>Laedt die Aufgabe per externer UUID und maskiert eine unbekannte, mandantenfremde oder
 * deaktivierte Aufgabe neutral als 404 (wie {@code CommentService#requireTask}); erst danach prueft
 * der {@link TaskMembershipGuard} die Mitgliedschaft (Nicht- oder Ex-Mitglied ebenfalls neutrale
 * 404). Alle Anhang-Endpunkte gehen ueber diese Klasse, damit Lesen (READ-Mitglied, auch
 * Ausgetretene) und Schreiben (WRITE-Mitglied) ueberall gleich geprueft werden.
 *
 * <p>Fremde Teilnehmer (Intake #153, Thema 5): {@link #withReadMember} und {@link #withWriteMember}
 * suchen die Aufgabe zuerst unveraendert im Kontext-Mandanten. Nur wenn sie dort fehlt, fragen sie
 * {@link TaskMembershipGuard#resolveForeign} und fuehren den Rumpf im Mandanten der Aufgabe (D) aus
 * ({@link ForeignTaskAccess#call}); ohne passende fremde Beteiligung bleibt es bei der neutralen
 * 404. Schreiben verlangt {@link Mode#WRITE}: eine beendete Beziehung ergibt 404.
 */
@Component
public class AttachmentTaskAccess {

  private static final String TASK_NOT_FOUND = "Aufgabe nicht gefunden.";

  private final BaseTaskRepository taskRepository;
  private final TaskMembershipGuard membershipGuard;

  /**
   * Konstruktor-Injektion.
   *
   * @param taskRepository Repository der Aufgaben
   * @param membershipGuard Pruefung der Mitgliedschaft
   */
  public AttachmentTaskAccess(
      final BaseTaskRepository taskRepository, final TaskMembershipGuard membershipGuard) {
    this.taskRepository = taskRepository;
    this.membershipGuard = membershipGuard;
  }

  /**
   * Laedt die Aufgabe und verlangt, dass der Akteur READ-Mitglied ist (auch Ausgetretene).
   *
   * @param taskExternalId externe UUID der Aufgabe
   * @param actor aktueller Akteur
   * @return die sichtbare Aufgabe
   * @throws EntityNotFoundException wenn die Aufgabe unbekannt, mandantenfremd oder deaktiviert ist
   *     oder der Akteur kein Mitglied ist (HTTP 404)
   */
  public Task requireReadMember(final UUID taskExternalId, final CurrentActor actor) {
    final Task task = requireVisibleTask(taskExternalId, actor.tenant().id());
    membershipGuard.requireReadMember(task.getId(), actor.user().id(), actor.tenant().id());
    return task;
  }

  /**
   * Laedt die Aufgabe und verlangt, dass der Akteur WRITE-Mitglied ist (aktiv, nicht ausgetreten).
   *
   * @param taskExternalId externe UUID der Aufgabe
   * @param actor aktueller Akteur
   * @return die sichtbare Aufgabe
   * @throws EntityNotFoundException wenn die Aufgabe unbekannt, mandantenfremd oder deaktiviert ist
   *     oder der Akteur kein aktives Mitglied ist (HTTP 404)
   */
  public Task requireWriteMember(final UUID taskExternalId, final CurrentActor actor) {
    final Task task = requireVisibleTask(taskExternalId, actor.tenant().id());
    membershipGuard.requireWriteMember(task.getId(), actor.user().id(), actor.tenant().id());
    return task;
  }

  /**
   * Fuehrt {@code body} fuer ein READ-Mitglied aus (auch Ausgetretene), auch fuer einen fremden
   * Teilnehmer (aktive oder beendete Beziehung).
   *
   * @param taskExternalId externe UUID der Aufgabe
   * @param actor aktueller Akteur (vor dem Rumpf gelesen, Kontext-Mandant)
   * @param body Rumpf mit der Aufgabe und dem Fremd-Kennzeichen ({@code true}: laeuft unter dem
   *     Mandanten der Aufgabe)
   * @param <T> Ergebnistyp
   * @return Ergebnis des Rumpfs
   * @throws EntityNotFoundException wenn die Aufgabe weder eigen noch fremd sichtbar ist oder der
   *     Akteur kein Mitglied ist (HTTP 404)
   */
  public <T> T withReadMember(
      final UUID taskExternalId,
      final CurrentActor actor,
      final BiFunction<Task, Boolean, T> body) {
    return withReadAccess(
        taskExternalId, actor, (task, foreign) -> body.apply(task, foreign != null));
  }

  /**
   * Fuehrt {@code body} fuer ein WRITE-Mitglied aus (aktiv, nicht ausgetreten), auch fuer einen
   * fremden Teilnehmer mit laufender Beziehung; eine beendete Beziehung ergibt 404.
   *
   * @param taskExternalId externe UUID der Aufgabe
   * @param actor aktueller Akteur (vor dem Rumpf gelesen, Kontext-Mandant)
   * @param body Rumpf mit der Aufgabe und dem Fremd-Kennzeichen ({@code true}: laeuft unter dem
   *     Mandanten der Aufgabe)
   * @param <T> Ergebnistyp
   * @return Ergebnis des Rumpfs
   * @throws EntityNotFoundException wenn die Aufgabe weder eigen noch fremd sichtbar ist oder der
   *     Akteur kein aktives Mitglied ist (HTTP 404)
   */
  public <T> T withWriteMember(
      final UUID taskExternalId,
      final CurrentActor actor,
      final BiFunction<Task, Boolean, T> body) {
    return withMember(
        taskExternalId, actor, Mode.WRITE, (task, foreign) -> body.apply(task, foreign != null));
  }

  /**
   * Wie {@link #withReadMember}, reicht dem Rumpf aber den fremden Zugang selbst durch ({@code
   * null} im eigenen Pfad), z. B. fuer {@code removable} nur bei laufender Beziehung.
   */
  <T> T withReadAccess(
      final UUID taskExternalId,
      final CurrentActor actor,
      final BiFunction<Task, ForeignTaskAccess, T> body) {
    return withMember(taskExternalId, actor, Mode.READ, body);
  }

  /**
   * Eigene Lesung unveraendert zuerst; nur wenn die Aufgabe im Kontext-Mandanten fehlt, der
   * Fremdpfad. Akteurdaten werden vor dem Kontextwechsel gelesen.
   */
  private <T> T withMember(
      final UUID taskExternalId,
      final CurrentActor actor,
      final Mode mode,
      final BiFunction<Task, ForeignTaskAccess, T> body) {
    final long tenantId = actor.tenant().id();
    final UUID actorRef = actor.user().id();
    final Optional<Task> found = taskRepository.findByUuid(taskExternalId.toString());
    if (found.isPresent()) {
      final Task task = requireVisible(found.get(), tenantId);
      if (mode == Mode.WRITE) {
        membershipGuard.requireWriteMember(task.getId(), actorRef, tenantId);
      } else {
        membershipGuard.requireReadMember(task.getId(), actorRef, tenantId);
      }
      return body.apply(task, null);
    }
    final ForeignTaskAccess foreign =
        membershipGuard
            .resolveForeign(taskExternalId, tenantId, actorRef, mode)
            .orElseThrow(() -> new EntityNotFoundException(TASK_NOT_FOUND));
    return foreign.call(() -> body.apply(foreign.task(), foreign));
  }

  /**
   * Laedt die Aufgabe des Kontext-Mandanten; jede andere Lage ergibt dieselbe neutrale 404, ohne
   * dass der Guard gefragt wird.
   */
  private Task requireVisibleTask(final UUID taskExternalId, final long tenantId) {
    final Optional<Task> found = taskRepository.findByUuid(taskExternalId.toString());
    if (found.isEmpty()) {
      throw new EntityNotFoundException(TASK_NOT_FOUND);
    }
    return requireVisible(found.get(), tenantId);
  }

  /** Mandantenfremde oder deaktivierte Aufgabe ergibt die neutrale 404. */
  private static Task requireVisible(final Task task, final long tenantId) {
    if (!Objects.equals(tenantId, task.getTenantId())
        || task.getEntityState() != EntityState.ACTIVE) {
      throw new EntityNotFoundException(TASK_NOT_FOUND);
    }
    return task;
  }
}
