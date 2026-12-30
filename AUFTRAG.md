# Auftrag an brain codex lead: Sonden-Pool für MembershipConcurrencyIT

## Ziel und Freigabe

`MembershipConcurrencyIT` lokal verlässlich machen. Stefans Go vom 2026-12-30 („Ja, beginnen“) gilt für Bau und Review des kleinen Testthemas. Landen und Deploy benötigen ein eigenes Go.

## Geklärte Ursache und Entscheidung

Die offene Frage aus der Themenkarte ist geklärt: Spring bindet die Sondenverbindung aus dem master-Pool an die laufende Transaktion. Bei Poolgröße 1 hält die Verliererin diese Verbindung und wartet auf das Ende der Gewinnerin. Die Gewinnerin wartet auf dieselbe Verbindung für ihre Abfrage von `sys.dm_exec_requests` in `Gates#awaitOrObserveBlock`. Die Verbindung wird erst am Transaktionsende freigegeben; Hikari kann sie deshalb während dieses Wartezyklus nicht an die Gewinnerin weiterreichen.

Für die zwei Transaktionen von `MembershipConcurrencyIT` werden zwei Sondenverbindungen benötigt. Der Standard-Pool bleibt bei Größe 1: Rund 70 ITs verwenden `masterDataSource()` nur zum Anlegen und Löschen der Wegwerf-Datenbank; `AttachmentCountConcurrencyIT` und `TaskRowLockIT` fragen nur aus einem Thread ab.

## Implementierungsumfang

Ausschließlich diese zwei Java-Dateien ändern:

1. `brasi-nova-task-management-rt/src/test/java/de/brasi/nova/taskmanagement/security/it/RefSchemaItDb.java`
   - Überladung `masterDataSource(int maxPoolSize)` hinzufügen und den Parameter als maximale Poolgröße verwenden.
   - Deutsches Javadoc für die Überladung schreiben.
   - `masterDataSource()` an die Überladung mit dem Wert `1` delegieren lassen.
2. `brasi-nova-task-management-rt/src/test/java/de/brasi/nova/taskmanagement/participant/MembershipConcurrencyIT.java`
   - `master` mit `masterDataSource(2)` erzeugen.
   - Kurzen deutschen Kommentar ergänzen: Jede der zwei Transaktionen hält ihre Sondenverbindung bis zum Ende und benötigt deshalb eine eigene Verbindung.

## Grenzen

- Nur Testcode; kein Produktivcode und keine KSF-Änderungen.
- Keine anderen Tests ändern und keine Testdatei löschen.
- Keine Zeitlimits ändern, Prüfungen abschwächen, Tests abschalten oder Wiederholungen einführen.
- Keinen neuen Test für den Pool hinzufügen und den Standard-Pool nicht pauschal vergrößern.
- Java-Bezeichner englisch, Kommentare und Javadoc deutsch.
- Neue Textdateien als UTF-8 ohne BOM schreiben.
- Kein Maven ausführen. Keine echten Daten, Geheimnisse, Hosts, Dienste oder Zugangsdaten lesen oder ausgeben.
- Bei Unsicherheiten diese melden und den Lauf beenden.

## Abnahme und Abschluss

Der Lead prüft die Formatierung und übersetzt die Tests, ohne Maven auszuführen. Er startet keine Integrationstests gegen die Datenbank. Diese führt anschließend der Controller selbst aus.

Vor dem letzten `prove` ist `AUFTRAG.md` per Commit zu entfernen. Diese Vorgabe betrifft den späteren Lead-Lauf; dieser Entwurfslauf erstellt ausschließlich die Auftragsdatei und führt keinen Commit, Push, Stash oder Reset aus.
