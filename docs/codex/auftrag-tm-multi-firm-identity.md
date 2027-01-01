# Auftrag: tm-multi-firm-identity – Zugehörigkeit zu weiteren Firmen übernehmen und in der Auswahl nutzen

## Ziel

Eine Person hat genau eine Stammfirma (`PROD_BENUTZER.TENANT_ID`) und kann zusätzlich für weitere Firmen arbeiten. tm übernimmt diese Zugehörigkeiten nur lesend aus Identity. Bei eingeschaltetem Schalter ist die Person auch in den weiteren Firmen auswählbar. Die Eindeutigkeit der Personen-UUID (`UX_PBN_EXTERNALID`) bleibt.

## Auftragsrahmen und Freigabe

- Ein Thema, zwei aufeinanderfolgende Stufen: erst Übernahme, dann Umstellung der Auswahl. Das Modell ist „eine Stammfirma“ (Weg C); Weg A und B entfallen. Die Personen-UUID bleibt auch in der Application eindeutig.
- Die Freigabe vom 01.01.2027 gilt für Beginn, Bau und Review. `brain begin` deshalb ohne `--go`. Kein Go für Landen, Deploy, Einschalten oder Änderungen in Identity und Application; dafür ist jeweils ein eigenes Go nötig.
- Die Wartebedingung ist erfüllt: `tm-master-data-sync` ist seit dem 01.01.2027 gelandet (Merge `d9026b7c0f8b`).
- Identity führt die Zugehörigkeiten. Die Application kennt nur die Stammfirma und Menü-Zuweisungen und ist dafür keine Quelle. Rohe Identity-Mitgliedschaft allein bedeutet keinen Aufgaben-Zugang.
- Ein eigener OAuth-Client mit dem benötigten Scope wird erst zum Einschalten benötigt. Das ist kein Halt für den Bau bei ausgeschaltetem Schalter. Keine Signalzustellung und keine Broker-Rechte vorsehen.

## Entscheide (verbindlich)

1. Regel: Person P gehört zusätzlich zu Firma X, wenn X in `members` steht UND `task-management:TASK_READ` in `grantsByTenant[X]` oder in `global` steht. Vergleich zeichengenau, Konstante aus `TaskManagementPermissions` verwenden. Mitgliedschaft ohne dieses Recht zählt nicht, ein globales Recht ohne Mitgliedschaft in X ebenfalls nicht.
2. Quelle: Identity, `GET {identity-base-url}/api/v1/security/effective-permissions?page=&size=` (Standard 50, höchstens 200, stabil nach UUID sortiert, hinter dem Ende leere Seite) und `GET .../effective-permissions/{userExternalId}` (404 = unbekannt). OAuth Client-Credentials, Scope `identity:effective-permissions:read`. Keine Änderung an Identity oder Application.
3. KSF: Abhängigkeit `ksf-live-authz-core` (Version aus dem KSF-BOM) nur für das Antwortformat `EffectivePermissions`. `MutableTenantGrantMirror`, `ReconcileEngine`, `PermissionVersionEventHandler` und `TenantAuthorityResolver` NICHT verwenden; die Rechteprüfung am Token bleibt unverändert. Passt das nicht, mit Frage halten, nicht vorbeibauen.
4. Kein Broker, kein Signal, kein JMS. Ein geplanter Abruf im festen Abstand, Vorgabe 10 Minuten, konfigurierbar, nur bei eingeschaltetem Schalter. Ein neuer oder entzogener Zugang wirkt in der Auswahl spätestens nach einem erfolgreichen vollständigen Takt.
5. Eigener Schalter `task-management.person-firm-sync.enabled`, Vorgabe `false`. Eigene Einstellungen für Basis-URL, Token-URL, Client-ID, Secret, Scope, Abstand und Seitengröße. Eingeschaltet und unvollständig: Start bricht mit klarer Meldung ab. Ausgeschaltet: kein Abruf, und die Auswahl verhält sich genau wie heute, auch wenn in der Tabelle noch Zeilen stehen. Connect- und Read-Timeout sind Pflicht. Kein Geheimnis im Repo.
6. Tabelle `TASK_PERSON_FIRMA` (Migration V22): unveränderte Nova-Basisspalten, `PERSON_REF uniqueidentifier`, Abrufzeitpunkt. `TENANT_ID` = Firma X (FK auf `PROD_FIRMA` wie bei vergleichbaren Projektionen). Eindeutig `(PERSON_REF, TENANT_ID)`, Leseindex `(TENANT_ID, PERSON_REF)`. Kein Kopf, keine zweite Tabelle. Entity und Q-Klasse nach dem Muster `TaskMasterDataSyncState`.
7. Gespeichert werden nur Person, Firma und Abrufzeitpunkt. Rechte nie speichern und nie loggen, auch nicht in Fehlermeldungen; Antwortkörper nie loggen.
8. Schreiben: HTTP vor der Transaktion, je Person eine kurze Transaktion, Firmen in fester Reihenfolge, Zeile wiederverwenden statt doppelt anlegen. Firma in tm unbekannt: Paar überspringen und zählen, der nächste Lauf holt es nach. Person in tm unbekannt: Paar trotzdem speichern. Überholt ein älterer Lauf einen neueren, heilt das der nächste Takt; kein eigener Kopf dafür.
9. Entzug nur aus einer vollständigen Antwort zur Person. Person mit gespeicherten Paaren fehlt im vollständig gelesenen Bulk: Einzelabruf, 404 entzieht alle Paare, 200 wird übernommen, jeder Fehler ändert nichts. Bricht der Bulk ab, gibt es in diesem Lauf keinen Entzug wegen Fehlens.
10. Ein Fehler bei einer Person bricht den Lauf nicht ab. Am Ende eine Logzeile mit Zählwerten (gelesen, gesetzt, entzogen, übersprungen, Fehler). Bei unerwarteten Ausnahmen die Klasse loggen, nie den Meldungstext.

## Stufe 1: Übernahme

Migration, Entity, Repository, Einstellungen, Leser, geplanter Lauf, Schreibweg, Tests. Muster: `DivisionHttpConfig`, `DivisionSyncTokenProvider`, `DivisionProjectionService`, `MasterDataClient`, `MasterDataResyncJob`. Den HTTP-Leser schreibt tm selbst; KSF liefert das Antwortformat. Eigener OAuth-Client mit eigenem Token, nicht den Zugang des Abteilungs-Abgleichs mitnutzen.

## Stufe 2: Auswahl umstellen

Erst beginnen, wenn Stufe 1 steht. Eine gemeinsame Regel „Stammfirma oder aktives Paar in `TASK_PERSON_FIRMA`“, abhängig vom Schalter, an allen Stellen:

- Suche: `UserReadRepository#findFirstPage` und `#findPage` (Keyset und Sortierung unverändert).
- Zielprüfung: `#findActiveByUuids` für Anlegen, Zuständige, Hinzufügen, fremde Ziele, Übergabe und Erwähnung.
- Abteilungen: Zählung und Auflösung in `TaskDivisionQueryRepository` und `TaskDivisionMemberQueryRepository` nach derselben Regel, damit Vorschau, Größengrenze und Empfänger übereinstimmen.
- Namen: `#findByUuidsAnyStatus`, `#findActiveParticipantsForTasks`, `#findActiveForeignParticipantsForTasks` und die Namenssuche im Archiv (`TaskKeysetSql`) lesen die Stammzeile über die eindeutige Personen-UUID statt über die Beteiligungsfirma; auch nach Entzug und für inaktive Personen. Nur Namen von Personen, die an der Aufgabe beteiligt sind oder waren; keine neue Suche über Firmengrenzen.
- Weitere Stellen mit demselben Muster suchen und im Bericht nennen.

Unverändert bleiben: `TaskMembershipGuard`, Inbox- und Archivzugang, Benachrichtigungen und Erinnerungen, `ForeignParticipantPolicy` und die Schlüssel `(TASK_ID, PARTICIPANT_TENANT_ID, PARTICIPANT_REF)`. `PARTICIPANT_TENANT_ID` bleibt die Firma der Beteiligung. Übergabe ohne Firmenangabe meint weiter die Firma der Aufgabe. Keine Änderung an Pfaden, Feldern oder der OpenAPI-Baseline.

Den Zugang zu Firma X gibt allein das Token; ohne Zugang zu X kommt niemand an Aufgaben in X. Bestehende Beteiligungen und der Verlauf bleiben erhalten. Die Namen kommen auch nach Entzug aus der Stammzeile über die eindeutige Personen-UUID.

## Bekannte Grenze

Der Identity-Vertrag meldet nicht, ob ein Konto deaktiviert ist; der Bulk liefert auch deaktivierte Konten und Rechte aller Module. Solche Personen bleiben auswählbar, solange ihr Benutzersatz in tm aktiv ist, wie heute in der Stammfirma. Die Übernahme erweitert diese bestehende Aktivitätsregel nicht.

## Tests

- Unit: Regel in allen Kombinationen (Mitglied ohne Recht, Recht je Firma, Recht global, global ohne Mitgliedschaft), Schalter aus, unvollständige Einstellungen, leere, fehlerhafte und abgebrochene Abrufe, Person fehlt im Bulk mit 404, 200 und Fehler, unbekannte Firma, Entzug, Wiederholung ohne doppelte Zeile, keine Rechte und keine Antwortkörper im Log.
- IT gegen SQL Server: V22 samt Indizes; Suche, Zuständige, Hinzufügen, Übergabe, Erwähnung und Abteilung je mit Schalter an und aus und nach Entzug; Namen nach Entzug und bei inaktiver Person; Zugang mit Token für X unverändert.
- `ParticipantRemoveByFirmIT`, `ForeignProviderTagIT` und `InboxArchiveSearchIT` verwenden eine Personenzeile mit Stammfirma plus Paare; `RefSchemaItDb#allowSharedUserUuidsForMultiFirmTests` entfällt ersatzlos. Keine Prüfung abschwächen oder löschen, um grün zu werden.

## Regeln

- Code englisch; Javadoc, Kommentare und Logs deutsch; Tabellen und Spalten deutsch. Java-Dateien mit ae, oe, ue wie im Bestand.
- Kein `mvn`, `javac`, `java` oder JUnit-Launcher an der Sperre vorbei; Prüfen übernimmt der Lead über `brain prove` und `brain it`.
- Kein git commit, push, stash oder reset, kein Branchwechsel. Keine Testdatei löschen. Keine Warteschleifen mit tail.
- Keine echten Personen-, Firmen-, Host-, Dienst- oder Zugangsdaten und keine Geheimnisse lesen oder ausgeben; keine echten Personen-, Firmen- oder Zugangsdaten in Code, Tests oder Logs.
- Neue Textdateien als UTF-8 ohne BOM schreiben. In Windows PowerShell schreibt `-Encoding utf8` ein BOM.
- Api-Module nicht von Hand ändern.
- Kein Landen, Deploy oder Einschalten. Fachliche Fragen als Frage zurückgeben. Bei Unsicherheiten diese melden und den Lauf beenden.

## Abnahme

Beide Stufen fertig, `brain prove` und betroffene ITs über `brain it` grün, Schalter aus zeigt das heutige Verhalten, Bericht nennt jede geänderte Prüfstelle und offene Punkte.
