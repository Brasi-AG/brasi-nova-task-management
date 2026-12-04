package de.brasi.nova.taskmanagement.firmrelation;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * Thread-gebundener Sync-Scope (Intake #153, Thema 2): {@link FirmRelationProjectionService#apply}
 * schreibt nur innerhalb dieses Scopes. So kann die read-only Projektion nur ueber den Abgleich
 * (Signal-Verarbeitung und Resync) geschrieben werden, nie aus einem anderen Codepfad.
 */
public final class FirmRelationSyncScope {

  private static final ThreadLocal<Boolean> ACTIVE = new ThreadLocal<>();

  private FirmRelationSyncScope() {}

  /**
   * Fuehrt die Aktion im Sync-Scope aus; ein umgebender Scope bleibt danach bestehen.
   *
   * @param action Aktion
   * @param <T> Ergebnistyp
   * @return Ergebnis der Aktion
   */
  static <T> T call(final Supplier<T> action) {
    Objects.requireNonNull(action, "action");
    final Boolean previous = ACTIVE.get();
    ACTIVE.set(Boolean.TRUE);
    try {
      return action.get();
    } finally {
      if (previous == null) {
        ACTIVE.remove();
      } else {
        ACTIVE.set(previous);
      }
    }
  }

  /**
   * Ob der aktuelle Thread im Sync-Scope laeuft.
   *
   * @return {@code true} innerhalb von {@link #call}
   */
  public static boolean isActive() {
    return Boolean.TRUE.equals(ACTIVE.get());
  }
}
