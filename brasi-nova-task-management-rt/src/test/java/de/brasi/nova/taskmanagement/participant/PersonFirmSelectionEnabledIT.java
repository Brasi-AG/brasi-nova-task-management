package de.brasi.nova.taskmanagement.participant;

import org.springframework.test.context.TestPropertySource;

/** Prueft alle Auswahlwege mit eingeschaltetem Abgleich. */
@TestPropertySource(properties = "task-management.person-firm-sync.enabled=true")
class PersonFirmSelectionEnabledIT extends PersonFirmSelectionITBase {
  @Override boolean syncEnabled() { return true; }
}
