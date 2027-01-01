package de.brasi.nova.taskmanagement.participant;

import de.brasi.nova.taskmanagement.security.it.RefSchemaItEnabled;
import org.springframework.test.context.TestPropertySource;

/** Prueft alle Auswahlwege mit eingeschaltetem Abgleich. */
@TestPropertySource(properties = "task-management.person-firm-sync.enabled=true")
@RefSchemaItEnabled
class PersonFirmSelectionEnabledIT extends PersonFirmSelectionITBase {
  @Override
  boolean syncEnabled() {
    return true;
  }
}
