# Auftrag für brain codex lead: tm-master-data-sync

## Ziel und Freigabe

Task-Management (tm) übernimmt Firmen (`PROD_FIRMA`) und alle aktiven Mitarbeiter (`PROD_BENUTZER`), ohne Sonderregel, laufend aus Application-Ereignissen und gleicht nachts ab. Eigener Schalter, Vorgabe **aus**; Empfang und Nachtlauf starten nur eingeschaltet.

Stefans Go vom 31.12.2026 („Ja, beginnen (Empfohlen)“) umfasst Klärung, Bau, Review, Themenbranch-Push und Entwurfs-PR. Landen, Deploy, Einschalten, Application-Änderung und Erstbefüllung brauchen jeweils ein eigenes Go. Klärung abgeschlossen, Lead noch nicht gestartet. Dieser Auftrag ist eigenständig maßgeblich; kein Brain-Zugriff erforderlich.

## Verbindliche Entscheide und Vorwissen

Grundlage: Leseläufe zu KSF 2.3.54, tm `f5d755f1`, Application `49dbfb68`; keine erneuten Betriebszugriffe nötig.

1. **Identität und Schreibweg:** Zuordnung ausschließlich über EXTERNALID, keine Application-Long-Id, auch kein `processingFirmId`. Neue Sätze erhalten tm-Sequenz-Ids; Bestands-Ids bleiben. Vorgegebene Long-Ids scheitern in KSF: `save` wählt UPDATE, `insertAll` verlangt Sequenz und verwirft gesetzte Ids, `upsertByKey` lehnt MANUAL, Systemkontext und Mandantenwurzeln ab. Der frühere Halt ist durch die Sequenzentscheidung aufgelöst; keine KSF-Anforderung nötig.

   `Firm` erhält `@NovaTenantRoot`, `User` wechselt MANUAL → SEQUENCE. EXTERNALID vorher mit `setUuid` setzen, dann `save` mit leerer Id; `SequenceIdGenerator` ersetzt nur die Long-Id. Die Schema-Validierung verlangt vor Wurzelzuweisung eine nichtleere `tenantId`: über öffentlichen globalen Kontext (`TenantInfo.global`) vorbelegen und vollständigen Proxy per IT belegen. Scheitert dies: Halt, kein JDBC-Ausweg. Audit ohne Benutzer: `SYSTEM`.

   Mitarbeiter unter `runWithTenant` mit lokaler Firmen-Id schreiben; EXTERNALID mandantenübergreifend unter `runAsSystem` in jedem Status suchen (`findByUuid`). Statusmethoden sind öffentlich. Reaktivierung über `undeleteById` beziehungsweise `activateAllById`, anschließend wegen Versionsänderung neu lesen. Prüfen, ob ein negativer Treffer im `CachingIdMappingService` eine neue Firma verdeckt; gegebenenfalls öffentliches KSF-Mittel zum Leeren nutzen, andernfalls Befund melden und halten.

   Überlieferter dev-ui-Zählerstand: Firm 1000000112, höchste Id 1000000111; User ohne Zähler. `SequenceInitializer` startet über höchster Bestands-Id; keine Sequenzmigration. In tm, KSF und geprüften Aufrufern keine Abhängigkeit von gleichen Long-Ids gefunden; Aufrufer außerhalb Application/Production ungeprüft.

2. **Nachladen:** GET `/api/v1/application/{tenantId}/masterdata/firms/{id}` und `/api/v1/application/{tenantId}/masterdata/employees/{id}`; beide Parameter UUIDs, Recht `masterdata.sync.read`. Basis-URL, Token und HTTP-Bean aus division-sync mitbenutzen; keine neuen Geheimnisse. Status aus `modelState.key`, auch inaktiv mit 200; Vollname aus Vorname und Nachname. Nur geprüfte 200 mit Pflichtfeldern und passenden UUIDs dürfen Stammdaten ändern. 404, 401, 403, 5xx und Zeitüberschreitung melden, Stammsätze unverändert lassen.

3. **Abrufstand und Sperre:** Eigene Tabelle, eine Zeile je Art (Firma/Mitarbeiter) und Application-UUID, darüber eindeutig; Mandanten-UUID, Abrufstart, letztes Ergebnis, Fehlergrund speichern. Ablage im technischen KSF-Mandanten (`ksf.sequence.default.tenant-id`), auch ohne lokale Firma. Vor Schreiben Zeile sperren, entsprechend `TaskFirmRelationQueryRepository#findByRefForUpdate`. Gleicher/älterer Abrufstart ändert nichts. HTTP vor Transaktion; Stammsatz und Abrufstand atomar in einer Transaktion. Fehlende Firma zuerst laden, in eigener Transaktion schreiben. Nur aktive unbekannte Sätze anlegen; unbekannte inaktive nicht anlegen. Application bestimmt Status; `GUELTIG_VON` ist Übernahmetag, `GUELTIG_BIS` bleibt leer und wird bei Reaktivierung geleert. Mandantenwechsel/doppelter Login verändern nichts, Fehler festhalten, ohne endlose Wiederholung.

4. **Empfang:** KSF-Resolver-Queues mit Verbraucher `task-management`:

   - `jms.queue.brasi-nova.${ksf.event.profile}.task-management.companies.CompanyChanged`
   - `jms.queue.brasi-nova.${ksf.event.profile}.task-management.employees.EmployeeChanged`

   Eigene Listener-Factory mit `pubSubDomain=false`, Start nur per Schalter. Ausschließlich Header mit `NovaEventProfileGuard` und `NovaEventHeaders` prüfen, Body nicht deserialisieren; `aggregateRefId` wirkungslos. Ungültige Nachrichten melden und bestätigen. Nach fünf Zustellungen Fehler im Abrufstand festhalten und bestätigen. Zustelllimit/Brokerrechte und OAuth-Recht auf dev-ui bleiben bis Einschalten ungeprüft.

5. **Migration:** Nächste freie Nummer nach V20. Abrufstand nach Nova-Tabellen-Template wie V18, deutsche Tabellen-/Spaltennamen. tm liest/schreibt `DIAMAND_MANDANT_NR` ebenso wenig wie Production. `UX_PF_DIAMANT_MANDANT` ist ungefiltert; eine Firma ohne Nummer existiert bereits, weitere scheiterten. Nur wenn `PROD_FIRMA` und alter Index vorhanden sind, durch eindeutigen Index ausschließlich über gesetzte Nummern ersetzen. `TASK_EREIGNIS_QUITTUNG` samt Löschregeln bleibt unberührt.

6. **Nachtlauf und Bestand:** Alle bekannten Firmen, danach alle bekannten Mitarbeiter, jeweils in jedem Status; zusätzlich Abrufstände mit Fehlern berücksichtigen. Ausfälle dürfen keine Stammsätze verändern. `PersonalScope#inTenantOf` muss auch inaktive fremde Firmen auflösen, damit bestehende Aufgaben bearbeitbar bleiben. Ausgeschiedene Personen sind nicht auswählbar; Aufgaben bleiben unverändert, Namen sichtbar. Hinweis/Übergabe sind spätere Themen. Benachrichtigungen unverändert, weiterhin ausschließlich in der App, keine Mails.

## Abnahme

Tests ausschließlich über `brain prove`:

- **Unit:** Header/Profil; Client mit Statuscodes, Pflichtfeldern, UUID-Abgleich; Verarbeitung bei fehlender Firma, Mandantenwechsel, fünf Zustellungen; vollständige Nachtlaufmenge und Ausfallschutz für 401/403/404/5xx/Zeitüberschreitung ohne Stammsatzänderung.
- **IT:** Anlegen/Ändern durch vollständigen Proxy, Audit SYSTEM, Firmenwurzel, Rollback; User-Sequenz über Bestand; sämtliche Statusübergänge einschließlich Reaktivierung und geleertem Gültigkeitsende; bewusst unterschiedliche Application-/tm-Ids, unveränderte Bestands-Ids; umgekehrte Abrufreihenfolge; zwei gleichzeitige Erstanlagen derselben UUID; doppelter Login; mehrere Firmen ohne Mandantennummer nach Migration, doppelte gesetzte Nummer weiterhin abgewiesen; Fehler ohne lokale Firma gespeichert.
- **Broker-IT:** echter KSF-Sendeweg nach `DivisionSyncBrokerTest`, Schalterwirkung belegen.
- **Bestand:** `PersonalScope` mit inaktiver fremder Firma; Name inaktiver Person an Aufgabe sichtbar, in Suche nicht auswählbar.
- **RefSchemaItDb:** Pflichtspalten und eindeutige Indexe des echten Schemas abbilden; alter ungefilterter `UX_PF_DIAMANT_MANDANT` als Migrationsausgangslage. Pflicht `PROD_FIRMA`: ID, ENTITY_STATUS, GUELTIG_VON, ANGELEGT_VON, ANGELEGT_AM, EXTERNALID, NAME, VERSION, TENANT_ID. Pflicht `PROD_BENUTZER`: ID, VOLLER_NAME, LOGIN_NAME, ENTITY_STATUS, ANGELEGT_VON, ANGELEGT_AM, EXTERNALID, VERSION, TENANT_ID. Eindeutig: `UX_PF_EXTERNALID`, `UX_PF_DIAMANT_MANDANT`, `UX_PBN_EXTERNALID`, `UX_PBN_LOGIN_NAME (TENANT_ID, LOGIN_NAME)`.

## Erlaubte Änderungspfade des Leads

- `brasi-nova-task-management-entities/src/main/java/**`: ausschließlich Firm, User, neue Abrufstand-Entity und zugehörige Q-Klassen.
- `brasi-nova-task-management-rt/src/main/java/**`: neues Paket masterdata sowie refentity, repository, participant, inbox; division ausschließlich zur Mitbenutzung.
- `brasi-nova-task-management-rt/src/main/resources/db/migration/**`
- `brasi-nova-task-management-rt/src/main/resources/application.properties`
- `brasi-nova-task-management-rt/src/test/**`

Generierte api-Module nicht von Hand ändern.

## Reihenfolge und Grenzen

Erst Entities, Migration, Client, Schreiber samt jeweiligen Tests; danach Empfänger, Nachtlauf, Bestandsanpassungen, Broker-IT. Je Schritt ein Commit, danach Review, Themenbranch-Push, Entwurfs-PR; keine Freigabe zum Landen.

Keine Änderungen an KSF, Application, Konfigurationsserver oder Quittungstabelle; kein rohes SQL/JDBC zum Schreiben an KSF vorbei. Keine Aufgabenübergabe, Oberfläche oder neuen Benachrichtigungen. Fehlt ein öffentliches KSF-Mittel: Halt mit genauem Befund und Anforderung an KSF. Unsicherheiten melden und Lauf beenden. Code/Bezeichner englisch; Javadoc, Logs, Commits deutsch, keine KI-Hinweise. Logs nur mit UUIDs, ohne Namen/Logins. Keine echten Daten, Geheimnisse, Hosts, Dienste oder Zugangsdaten lesen/ausgeben. Neue Textdateien UTF-8 ohne BOM; keine Testdatei löschen.

Kein git stash.

Kein javac, java, JUnit-Launcher oder mvn aufrufen. Kompilieren und Testen nur über brain prove.

Keine Warteschleifen.
