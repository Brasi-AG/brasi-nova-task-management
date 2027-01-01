package de.brasi.nova.taskmanagement.participant;

import de.brasi.nova.taskmanagement.security.it.RefSchemaItEnabled;
import org.springframework.test.context.TestPropertySource;

/** Prueft alle Auswahlwege mit ausgeschaltetem Abgleich. */
@TestPropertySource(properties = "task-management.person-firm-sync.enabled=false")
@RefSchemaItEnabled
class PersonFirmSelectionDisabledIT extends PersonFirmSelectionITBase {
  @Override
  boolean syncEnabled() {
    return false;
  }
}
