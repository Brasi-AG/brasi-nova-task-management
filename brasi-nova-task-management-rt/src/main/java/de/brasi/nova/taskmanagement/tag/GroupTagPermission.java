package de.brasi.nova.taskmanagement.tag;

import de.brasi.nova.taskmanagement.security.TaskManagementPermissions;
import io.keel.framework.api.security.PermissionEvaluator;
import io.keel.framework.api.security.permission.PermissionDeniedException;
import org.springframework.stereotype.Component;

/**
 * Rechtepruefung fuer die Pflege von Verbund-Tags (Intake #153, Thema 4).
 *
 * <p>Erlaubt, wenn der aktive Mandant die exakte Authority {@link
 * TaskManagementPermissions#GROUP_TAG_ADMIN} traegt (vom KSF fuer den aktiven Mandanten
 * materialisiert; keine Roh-Claims) und mit dem Eigentuemer des Tags eine gemeinsame oberste Mutter
 * hat. Globale Tags (Eigentuemer 0) sind keine Verbund-Tags und werden hier immer abgelehnt; ihre
 * Pflege laeuft ueber {@code TAG_ADMIN}.
 */
@Component
public class GroupTagPermission {

  /** Verlangte Rolle in der 403-Ausnahme. */
  public static final String REQUIRED_ROLE = TaskManagementPermissions.GROUP_TAG_ADMIN;

  /** Meldung der 403-Ausnahme. */
  public static final String DENIED_MESSAGE =
      "Keine Berechtigung, Verbund-Tags dieses Verbunds zu pflegen.";

  private final PermissionEvaluator permissionEvaluator;
  private final TagVisibilityPolicy visibilityPolicy;

  /**
   * Konstruktor.
   *
   * @param permissionEvaluator Pruefung der Authorities des aktiven Mandanten
   * @param visibilityPolicy Verbund-Regel
   */
  public GroupTagPermission(
      final PermissionEvaluator permissionEvaluator, final TagVisibilityPolicy visibilityPolicy) {
    this.permissionEvaluator = permissionEvaluator;
    this.visibilityPolicy = visibilityPolicy;
  }

  /**
   * Ob der aktive Mandant Verbund-Tags dieses Eigentuemers pflegen darf.
   *
   * @param ownerTenantId Eigentuemer des Verbund-Tags ({@code TASK_TAG.TENANT_ID})
   * @param activeTenantId aktiver Mandant ({@code PROD_FIRMA.ID})
   * @return {@code true} bei Recht und gemeinsamer oberster Mutter
   */
  public boolean isGranted(final long ownerTenantId, final long activeTenantId) {
    if (ownerTenantId == TagVisibilityPolicy.GLOBAL_OWNER) {
      return false;
    }
    return permissionEvaluator.hasExactAuthority(TaskManagementPermissions.GROUP_TAG_ADMIN)
        && visibilityPolicy.isSelectable(ownerTenantId, activeTenantId);
  }

  /**
   * Verlangt das Pflegerecht fuer Verbund-Tags dieses Eigentuemers.
   *
   * @param ownerTenantId Eigentuemer des Verbund-Tags ({@code TASK_TAG.TENANT_ID})
   * @param activeTenantId aktiver Mandant ({@code PROD_FIRMA.ID})
   * @throws PermissionDeniedException ohne Recht oder ausserhalb des Verbunds (403)
   */
  public void require(final long ownerTenantId, final long activeTenantId) {
    if (!isGranted(ownerTenantId, activeTenantId)) {
      throw new PermissionDeniedException(REQUIRED_ROLE, DENIED_MESSAGE);
    }
  }
}
