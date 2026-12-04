package de.brasi.nova.taskmanagement.firmrelation;

/** Ergebnis von {@link FirmRelationProjectionService#apply}. */
public enum FirmRelationApplyOutcome {
  /** Kopf, Kanten oder Dienstleister-Zeitraum geschrieben. */
  UPDATED,
  /** Gespeicherter Stand ist neuer oder gleich; nichts geaendert. */
  STALE,
  /** Firma bei application nicht gefunden: Kopf deaktiviert (oder Grabstein angelegt). */
  DEACTIVATED,
  /** Der Stand haette einen Konzern-Zyklus erzeugt; nichts geschrieben, WARN geloggt. */
  CYCLE_REJECTED
}
