# Auftrag: tm-permission-catalog – Rechtekatalog über den gemeinsamen KSF-Weg

## Ziel

task-management beschreibt seine Rechte in einer Katalogklasse (`PermissionCatalog` aus KSF) und meldet sie über den gemeinsamen KSF-Weg. Die eigene `TaskModuleRegistrationConfig` entfällt.

## Freigabe

Stefans Go vom 01.01.2027 gilt für Beginn, Bau, lokale Tests und Review. Nicht für Push, Merge, Deploy oder Einschalten der Registrierung.

## Ablauf in Runden

Jede Runde endet mit „fertig“. Der Lead committet, prüft und gibt das Ergebnis zurück. Die nächste Runde beginnt erst mit dem Folgeauftrag des Controllers.

### Runde 1 (jetzt, sonst nichts)

- In `pom.xml` `ksf.version` von 2.3.54 auf 2.3.56 heben. Keine weitere Änderung, auch keine Vorbereitung für den Katalog.
- Bricht die Kompilierung oder ein Test wegen des Bumps: mit Befund und Frage halten, nicht umgehen und keinen Test ändern.

### Runde 2 (erst mit Folgeauftrag)

- Zuerst Bestandstest: die sieben gemeldeten Paare aus Aktion und Anzeigename bleiben gleich (`TASK_READ`, `TASK_WRITE`, `TASK_CREATE`, `NOTIFICATION_READ`, `NOTIFICATION_WRITE`, `TAG_ADMIN`, `GROUP_TAG_ADMIN`).
- Neue Klasse `TaskPermissionCatalog` im Paket `security` als Bean. Bereiche: `TASK` „Aufgaben“ (`TASK_READ` Stufe `READ`, `TASK_CREATE` Stufe `CREATE`, `TASK_WRITE` ohne Stufe), `NOTIFICATION` „Benachrichtigungen“ (`NOTIFICATION_READ` Stufe `READ`, `NOTIFICATION_WRITE` ohne Stufe), `TAG` „Schlagwörter“ (`TAG_ADMIN`, `GROUP_TAG_ADMIN` Stufe `SPECIAL`).
- Für alle Rechte `Audience.BRASI_ONLY`, `GrantAuthority.BRASI`, kein zweiter Faktor. Modulname und Modul-Anzeigename wie heute, Modulversion 1.1.0.
- `TaskModuleRegistrationConfig` entfernen, ihren Test auf den KSF-Weg umstellen, ohne eine Zusicherung abzuschwächen.
- `ksf-authz-contract` als direkte Abhängigkeit im rt-Modul.

### Runde 3 (erst mit Folgeauftrag)

- Katalogtest aus `ksf-security-web-tck` mit `src/test/resources/authz/routes-without-rule.txt` und den 23 Wegen ohne Recht am Controller. Beginnt erst, wenn KSF Test-Controller vom Scan ausnehmen kann. Test-Controller nie als Ausnahme eintragen.

## Grenzen

- `ksf.module-registration.enabled=false` bleibt ausdrücklich stehen.
- Namen und Werte der Konstanten in `TaskManagementPermissions` bleiben. Keine Änderung an Pfaden, Feldern, Rechteprüfungen, OpenAPI-Baseline oder generierten api-Klassen.
- Kein Test wird abgeschwächt oder gelöscht, um grün zu werden. Fehlt ein KSF-Mittel, mit Frage halten, nicht vorbeibauen.

## Regeln

- Code englisch; Javadoc, Kommentare und Logs deutsch. Java-Dateien mit ae, oe, ue wie im Bestand; Anzeigenamen behalten ihre heutige Schreibweise.
- Kein `mvn`, `java`, `javac` oder JUnit-Starter, auch nicht an der Sperre vorbei. Kompilieren und Testen macht ausschließlich der Lead über `brain prove` und `brain it`; eigene Nachweise sind nicht verlangt.
- Kein git commit, push, stash oder reset, kein Branchwechsel. Keine Warteschleifen mit tail.
- Keine Geheimnisse, Hosts oder echten Daten lesen oder ausgeben. Neue Textdateien als UTF-8 ohne BOM.

## Abnahme

Je Runde: nur die genannten Dateien geändert, `brain prove` ohne roten Schritt, Bericht mit geänderten Dateien und offenen Punkten.
