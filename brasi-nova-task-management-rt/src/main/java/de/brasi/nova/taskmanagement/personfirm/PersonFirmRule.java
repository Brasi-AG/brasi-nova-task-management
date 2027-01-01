package de.brasi.nova.taskmanagement.personfirm;

import de.brasi.nova.taskmanagement.security.TaskManagementPermissions;
import io.keel.framework.security.liveauthz.EffectivePermissions;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** Leitet ausschliesslich Zugehoerigkeiten ab; Rechte bleiben nur im Abrufergebnis im Speicher. */
public final class PersonFirmRule {
  private PersonFirmRule() {}

  /** Fehlende Felder sind ein Fehler, niemals eine vollstaendige leere Antwort. */
  public static Set<UUID> firms(final EffectivePermissions response) {
    if (response == null
        || response.userExternalId() == null
        || response.members() == null
        || response.global() == null
        || response.grantsByTenant() == null
        || response.members().stream().anyMatch(Objects::isNull)
        || response.global().stream().anyMatch(Objects::isNull)
        || response.grantsByTenant().entrySet().stream()
            .anyMatch(
                entry ->
                    entry.getKey() == null
                        || entry.getValue() == null
                        || entry.getValue().stream().anyMatch(Objects::isNull))) {
      throw new PersonFirmFetchException();
    }
    final Set<UUID> result = new TreeSet<>();
    final boolean globalRead = response.global().contains(TaskManagementPermissions.TASK_READ);
    for (final UUID member : response.members()) {
      final var grants = response.grantsByTenant().get(member);
      if (globalRead || grants != null && grants.contains(TaskManagementPermissions.TASK_READ)) {
        result.add(member);
      }
    }
    return result;
  }
}
