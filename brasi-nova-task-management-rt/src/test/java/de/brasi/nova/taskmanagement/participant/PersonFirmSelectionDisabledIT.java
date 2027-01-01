package de.brasi.nova.taskmanagement.participant;

import org.springframework.test.context.TestPropertySource;

/** Prueft alle Auswahlwege mit ausgeschaltetem Abgleich. */
@TestPropertySource(properties = "task-management.person-firm-sync.enabled=false")
class PersonFirmSelectionDisabledIT extends PersonFirmSelectionITBase {
  @Override boolean syncEnabled() { return false; }
}
