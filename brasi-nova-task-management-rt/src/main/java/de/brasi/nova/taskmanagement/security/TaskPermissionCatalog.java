package de.brasi.nova.taskmanagement.security;

import io.keel.framework.authz.contract.AccessLevel;
import io.keel.framework.authz.contract.Audience;
import io.keel.framework.authz.contract.GrantAuthority;
import io.keel.framework.authz.contract.PermissionArea;
import io.keel.framework.authz.contract.PermissionCatalog;
import io.keel.framework.authz.contract.PermissionDefinition;
import java.util.List;
import org.springframework.stereotype.Component;

/** Beschreibt die Rechte der Aufgabenverwaltung fuer die gemeinsame KSF-Registrierung. */
@Component
public final class TaskPermissionCatalog implements PermissionCatalog {

  private static final PermissionArea TASK_AREA = new PermissionArea("TASK", "Aufgaben");
  private static final PermissionArea NOTIFICATION_AREA =
      new PermissionArea("NOTIFICATION", "Benachrichtigungen");
  private static final PermissionArea TAG_AREA = new PermissionArea("TAG", "Schlagwörter");

  private static final List<PermissionDefinition> PERMISSIONS =
      List.of(
          permission(
              TaskManagementPermissions.TASK_READ_ACTION,
              "Aufgaben lesen",
              TASK_AREA,
              AccessLevel.READ),
          permission(
              TaskManagementPermissions.TASK_WRITE_ACTION, "Aufgaben schreiben", TASK_AREA, null),
          permission(
              TaskManagementPermissions.TASK_CREATE_ACTION,
              "Aufgaben erstellen",
              TASK_AREA,
              AccessLevel.CREATE),
          permission(
              TaskManagementPermissions.NOTIFICATION_READ_ACTION,
              "Benachrichtigungen lesen",
              NOTIFICATION_AREA,
              AccessLevel.READ),
          permission(
              TaskManagementPermissions.NOTIFICATION_WRITE_ACTION,
              "Benachrichtigungen schreiben",
              NOTIFICATION_AREA,
              null),
          permission(
              TaskManagementPermissions.TAG_ADMIN_ACTION,
              "Tags verwalten",
              TAG_AREA,
              AccessLevel.SPECIAL),
          permission(
              TaskManagementPermissions.GROUP_TAG_ADMIN_ACTION,
              "Verbund-Tags verwalten",
              TAG_AREA,
              AccessLevel.SPECIAL));

  @Override
  public String moduleName() {
    return TaskManagementPermissions.MODULE_NAME;
  }

  @Override
  public String moduleVersion() {
    return "1.1.0";
  }

  @Override
  public String displayName() {
    return "Task Management";
  }

  @Override
  public List<PermissionDefinition> permissions() {
    return PERMISSIONS;
  }

  private static PermissionDefinition permission(
      final String actionKey,
      final String displayName,
      final PermissionArea area,
      final AccessLevel level) {
    return new PermissionDefinition(
        TaskManagementPermissions.MODULE_NAME,
        actionKey,
        displayName,
        null,
        area,
        level,
        Audience.BRASI_ONLY,
        GrantAuthority.BRASI,
        false);
  }
}
