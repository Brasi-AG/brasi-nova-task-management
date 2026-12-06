package de.brasi.nova.taskmanagement.participant;

import io.keel.framework.api.security.tenant.TenantContextHolder;
import io.keel.framework.api.security.tenant.TenantInfo;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Fuehrt Lesungen im Benutzerstamm einer fremden Firma unter deren Mandanten aus (Intake #153).
 *
 * <p>Ein Ort fuer den Mandantenwechsel per {@code runWithTenant}: die Kandidatensuche mit {@code
 * firmId} und die Namensaufloesung fremder Personen in {@link AssigneeService} nutzen ihn. Die
 * Aufrufer pruefen vorher, ob die Firma zulaessig ist, und lesen die Akteurdaten vor dem Wechsel;
 * nach dem Rumpf gilt wieder der vorige Mandant.
 */
public final class FirmTenantScope {

  private FirmTenantScope() {}

  /**
   * Fuehrt {@code work} unter dem Mandanten der Firma aus.
   *
   * @param firmUuid UUID der Firma ({@code PROD_FIRMA.EXTERNALID})
   * @param firmTenantId interne ID der Firma ({@code PROD_FIRMA.ID})
   * @param work Rumpf
   * @param <T> Ergebnistyp
   * @return Ergebnis des Rumpfs
   */
  public static <T> T call(final UUID firmUuid, final long firmTenantId, final Supplier<T> work) {
    Objects.requireNonNull(firmUuid, "firmUuid");
    Objects.requireNonNull(work, "work");
    return TenantContextHolder.runWithTenant(new TenantInfo(firmUuid, firmTenantId), work);
  }
}
