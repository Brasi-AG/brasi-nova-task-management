# Auftrag: KSF-Anhebung 2.3.40 auf 2.3.43

Thema `tm-ksf-bump-2-3-43`, Basis `developer` (b08b01ce, KSF 2.3.40).

## Ziel

task-management baut und testet grün gegen KSF 2.3.43 (GitHub-Release `v2.3.43`). Der Wechsel überspringt 2.3.41 und 2.3.42; die Brüche aller drei Versionen gelten.

## Umfang

1. `ksf.version` und `ksf-web.version` im Root-`pom.xml` auf `2.3.43`, den Kommentar darüber anpassen. Scaffold über `brain scaffold` neu erzeugen und den Diff erklären.
2. Feld `effectiveProcessorFirmIdRef` aus `refentity/Firm.java` und der Q-Klasse `QFirm` entfernen. Es ist auf die berechnete Spalte `PROD_FIRMA.EFFECTIVE_PROCESSOR_FIRM_ID_REF` gemappt (`AS (COALESCE(PROCESSING_FIRM_ID, ID)) PERSISTED`); KSF 2.3.43 bricht bei so einem Feld beim ersten Tabellenzugriff ab, auch beim Lesen. Das Feld wird nirgends benutzt; bitte bestätigen. Feststellen, ob `QFirm` erzeugt oder von Hand gepflegt ist.
3. In `RefSchemaItDb` die Spalte genauso berechnet anlegen. Prüfen, ob Testdaten die Spalte beschreiben. Ein Integrationstest muss belegen, dass `Firm` gegen dieses Schema gelesen wird (vorhandenen nennen oder einen kleinen ergänzen).
4. Alle weiteren gemappten Spalten (auch `PROD_BENUTZER`) gegen die Migrationen auf berechnete oder nicht schreibbare Spalten prüfen. Was sich im Repo nicht belegen lässt, als Frage nennen.
5. Die Brüche unten gegen den tm-Code prüfen. Je Punkt: betroffen mit Fundstelle oder nicht betroffen mit Begründung. Fundstellen klein beheben.

## Brüche

Aus 2.3.43: Metadaten und Einzel-INSERT nutzen unter SQL Server das Standardschema der Verbindung; DDL muss vor dem ersten Zugriff abgeschlossen sein (Flyway und Testaufbau prüfen).

Aus 2.3.42:
- Schreiben verlangt einen Mandanten- oder System-Kontext. Alle Schreibwege ohne Anfrage auflisten (`DivisionResyncJob`, `FirmRelationResyncJob`, `DivisionSignalProcessor`, `FirmRelationSignalProcessor`, Erinnerungen, Aufräumläufe, Listener, WebSocket) und je Stelle den Kontext nennen.
- Schreibaufrufe laufen in einer Service-Transaktion; nötig ist genau ein `PlatformTransactionManager` zur richtigen DataSource. Stellen nennen, die bewusst außerhalb einer Transaktion oder in getrennten Transaktionen schreiben.
- Fehlende oder fremde Update-Ids liefern 404 statt 409.
- `VERSION` steigt beim Statuswechsel; Weiterschreiben mit vorher geladenem Stand kann 409 liefern.
- Leeres `IN` liefert keine Treffer mehr; Stellen suchen, die es als Filterverzicht nutzen.
- Suchwerte werden nach Typ geprüft (400), Sortierfelder gegen das Metamodell.
- InfoModel-Kopien sind request-lokal; verschachtelte Vorbefüllungen prüfen.

Aus 2.3.41:
- Kind-Links bei mehreren Fremdschlüsseln zur selben Eltern-Entity haben eigene `rel`-Namen.
- HTTP 406 trägt einen JSON-`ApiError`.
- Programmatisches PATCH übergeht nicht updatebare Spalten ohne Fehler.
- `upsertByKey` weist Entitys ohne Mandantenfähigkeit zurück.
- Ungültige PATCH-Beispiele in OpenAPI brechen die Generierung ab.

## Abnahme

- `brain prove` grün, auch der Abgleich mit `openapi-baseline.json`; eine Änderung der Baseline ist zu begründen.
- `/actuator/health` antwortet als JSON mit 200. Vorhandenen Test nennen oder einen kleinen ergänzen.
- Keine neuen Fachfunktionen, keine neuen Flyway-Migrationen, keine Tests für reines KSF-Verhalten.

## Für dich als Lead

- Erste Runde: nur Entwurf mit Ergebnis zu den Punkten 2 bis 5, Dateiliste, Testliste und Fragen. Runde 1 endet mit `question`.
- Kein javac, java, JUnit-Launcher oder mvn direkt aufrufen. Kompilieren und Testen nur über `brain prove`. Kein git stash.
- Scaffold-generierte Dateien in `brasi-nova-task-management-api/` nicht von Hand ändern.
- Keine echten Daten, keine Live-Zugriffe.
- Keine Warteschleifen mit `tail -f /dev/null`.
- Fehlt ein KSF-Mittel oder bricht etwas fachlich: Halt mit Befund, keine Umgehung.
- Vor dem letzten `prove` diese Auftragsdatei per Commit entfernen.
