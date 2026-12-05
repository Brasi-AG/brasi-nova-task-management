package de.brasi.nova.taskmanagement.security;

import de.brasi.nova.taskmanagement.entity.Task;
import de.brasi.nova.taskmanagement.participant.ForeignParticipation;
import de.brasi.nova.taskmanagement.participant.ForeignParticipationStatus;
import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Zugang eines fremden Teilnehmers zu einer Aufgabe eines anderen Mandanten (Intake #153, Thema 5).
 * Ein Nutzer der betreuten Firma X arbeitet im Kontext X an einer Aufgabe, die im Mandanten D seines
 * Dienstleisters liegt. Entsteht ausschliesslich ueber {@link
 * TaskMembershipGuard#resolveForeign}, also nach der Pruefung „fremder Teilnehmer mit Firma ==
 * Kontext-Mandant“.
 *
 * <p>{@link #call} und {@link #run} fuehren den Rumpf unter dem Mandanten der Aufgabe (D) aus und
 * setzen dabei das Fremd-Kennzeichen ({@link #foreignScopeActive()}). Danach sind der vorige
 * Mandanten-Kontext (X) und der vorige Wert des Kennzeichens wiederhergestellt, auch bei einer
 * Exception. Akteurdaten (z. B. {@code CurrentActor}) immer VOR dem Rumpf lesen: im Rumpf ist der
 * Kontext-Mandant D.
 *
 * @param task die Aufgabe im Mandanten D
 * @param taskTenant Mandant der Aufgabe (D) mit UUID und interner ID
 * @param participation Stand der fremden Beteiligung des Akteurs
 */
public record ForeignTaskAccess(
    Task task, TenantInfo taskTenant, ForeignParticipation participation) {

  private static final ThreadLocal<Boolean> FOREIGN_SCOPE = new ThreadLocal<>();

  /** Kompakter Konstruktor: alle Bestandteile Pflicht, Mandant passt zur Aufgabe. */
  public ForeignTaskAccess {
    Objects.requireNonNull(task, "task");
    Objects.requireNonNull(taskTenant, "taskTenant");
    Objects.requireNonNull(participation, "participation");
    if (!Objects.equals(task.getTenantId(), taskTenant.id())) {
      throw new IllegalArgumentException(
          "Mandant passt nicht zur Aufgabe: " + task.getTenantId() + " != " + taskTenant.id());
    }
  }

  /**
   * Interne ID des Mandanten der Aufgabe (D).
   *
   * @return {@code TASK.TENANT_ID}
   */
  public long taskTenantId() {
    return task.getTenantId();
  }

  /**
   * Ob die Dienstleister-Beziehung beendet ist (nur noch Lesen).
   *
   * @return {@code true} bei {@link ForeignParticipationStatus#ENDED}
   */
  public boolean ended() {
    return participation.status() == ForeignParticipationStatus.ENDED;
  }

  /**
   * Fuehrt {@code work} unter dem Mandanten der Aufgabe aus, mit gesetztem Fremd-Kennzeichen.
   *
   * @param work Rumpf
   * @param <T> Ergebnistyp
   * @return Ergebnis des Rumpfs
   */
  public <T> T call(final Supplier<T> work) {
    Objects.requireNonNull(work, "work");
    final Boolean previous = FOREIGN_SCOPE.get();
    FOREIGN_SCOPE.set(Boolean.TRUE);
    try {
      return TenantContextHolder.runWithTenant(taskTenant, work);
    } finally {
      if (previous == null) {
        FOREIGN_SCOPE.remove();
      } else {
        FOREIGN_SCOPE.set(previous);
      }
    }
  }

  /**
   * Fuehrt {@code work} unter dem Mandanten der Aufgabe aus, mit gesetztem Fremd-Kennzeichen.
   *
   * @param work Rumpf ohne Ergebnis
   */
  public void run(final Runnable work) {
    Objects.requireNonNull(work, "work");
    call(
        () -> {
          work.run();
          return null;
        });
  }

  /**
   * Ob der aktuelle Thread gerade im Rumpf eines fremden Zugangs ({@link #call}/{@link #run})
   * laeuft.
   *
   * @return {@code true} innerhalb von {@link #call}/{@link #run}
   */
  public static boolean foreignScopeActive() {
    return Boolean.TRUE.equals(FOREIGN_SCOPE.get());
  }
}
