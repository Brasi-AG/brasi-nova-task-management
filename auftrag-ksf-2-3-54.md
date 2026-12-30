# Auftrag: KSF-Wechsel von 2.3.43 auf 2.3.54

## Ziel

Task-Management baut und startet mit KSF 2.3.54. Das Verhalten nach außen bleibt gleich. Der Wechsel umfasst alle Änderungen aus 2.3.44 bis 2.3.54. Den KSF-Quellcode zum Nachschlagen (Tag `v2.3.54`) nennt die Umgebungsvariable `KSF_MIRROR`.

## Umfang

1. **Pins.** Im Root-`pom.xml` `ksf.version` und `ksf-web.version` auf 2.3.54 setzen und den Kommentar darüber nachziehen.
2. **Tote Zeile.** `nova.search.default-page-size` aus `application.properties` in `-rt` entfernen. Kein Ersatzwert unter `ksf.search`, sonst ändert sich die Seitengröße.
3. **415-Beispiele.** KSF liefert das Beispiel seit 2.3.45 selbst als Inline-`example` mit `status`, `error` und `errorKey`.
   - `OpenApiConfig#unsupportedMediaTypeExamples` samt nur dafür genutzten Helfern, Konstanten und Importen entfernen. Andere Customizer bleiben unverändert.
   - `OpenApiExportTest` und `SpringDocApiDocsIT` prüfen danach das KSF-Beispiel (`example` statt `examples` mit Namen) gleich streng: alle drei Felder je Operation mit 415, die Anzahl der Operationen wie bisher, in `SpringDocApiDocsIT` weiter der Vergleich der drei Felder mit der echten HTTP-Antwort für beide Pfade.
   - Beispielname und Feld `path` entfallen; sie standen nur in der Doku.
   - `openapi-baseline.json` bekommt keine neue Ausnahme.
4. **Affordance-Proben.** `AffordanceMechanicsProbeIT` und `AffordanceWireShapeProbeIT` starten mit `ddl-auto=none` und ohne Flyway. Seit 2.3.50 prüft der Start alle `@NovaTable`-Klassen. Flyway in beiden Proben einschalten, damit die echten Tabellen vor dem Sequenzstart stehen; `ddl-auto=none` bleibt. Vorhandene Muster der übrigen Integrationstests in `-rt` für Flyway und die Tabellen `PROD_FIRMA` und `PROD_BENUTZER` übernehmen.
5. **Weitere Brüche.** Zeigt der Bau einen weiteren Bruch durch KSF 2.3.44 bis 2.3.54, klein innerhalb der erlaubten Pfade beheben. Liegt er außerhalb, mit `question` anhalten und Fundstelle und Vorschlag nennen.

## Grenzen

- Generierten Code nicht ändern und den Scaffold-Regen nicht ausführen. Den Regen macht der Controller nach `ready`; veraltete `Base*Repository.java` sind bis dahin erwartet und kein Befund.
- Den strengeren Start nicht umgehen: kein Entity-Ausschluss, keine vorab gesetzten Einträge in `SYS_SEQUENCE`, kein Abschalten von Prüfungen.
- Keine neuen Flyway-Migrationen, keine neuen Routen oder Controller, keine Opt-in-Neuerungen von KSF, keine Datenänderungen.
- Keine Tests löschen, abschalten oder abschwächen.
- Bezeichner englisch; Kommentare, Javadocs und Logs deutsch.
- Kein Maven an der Sperre vorbei. Kein `git stash`. Keine Warteschleifen auf Logdateien.

## Abnahme

- Bau und Unit-Tests sind grün, darunter `OpenApiExportTest`.
- `SpringDocApiDocsIT` und beide Affordance-Proben sind angepasst. Die Integrationstests laufen vollständig nach dem Regen beim Controller.
- Die Schlussmeldung nennt je Punkt des Umfangs die Änderung, dazu alles, was nicht geprüft werden konnte.
