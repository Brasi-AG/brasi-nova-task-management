package de.brasi.nova.taskmanagement.repository;

/**
 * SQL-Bausteine der Inbox- und Archiv-Abfragen von {@link TaskKeysetQueryRepository} (Intake #153,
 * Thema 5 Teil 2).
 *
 * <p>Jede Sicht besteht aus einem eigenen Zweig (Aufgaben des Kontext-Mandanten, Praedikate wie
 * bisher) und einem fremden Zweig (Aufgaben der Eigentuemer-Mandanten, an denen der Nutzer als
 * fremder Teilnehmer beteiligt ist). Seiten verbinden beide Zweige per {@code UNION ALL} unter
 * einem gemeinsamen {@code TOP}/Keyset; Zaehler addieren beide Zweige. Die Zweige sind ueber {@code
 * t.TENANT_ID} disjunkt (der fremde Zweig schliesst den Kontext-Mandanten aus), daher kein {@code
 * DISTINCT}.
 *
 * <p>Die Mandantenlisten {@code :foreignOwnerIds} (Beziehung laeuft) und {@code :endedOwnerIds}
 * (Beziehung beendet) berechnet der Aufrufer in Java ({@code inbox.ForeignInboxScope} ueber die
 * {@code ForeignParticipantPolicy}); leer wird der Sentinel {@code -1} uebergeben (MSSQL {@code IN
 * ()}). Beendete Beziehungen zaehlen wie ein Austritt: nur in „left“ und „all“, nie aktiv, nie in
 * „done“. Der persoenliche Stand ({@code TASK_USER_STATE}) liegt in beiden Zweigen im
 * Kontext-Mandanten.
 *
 * <p>Tag-Suche im fremden Zweig (Thema 6, Paritaet mit {@code
 * TagVisibilityPolicy#isAssignmentVisible(owner, settingFirm, viewer, taskTenant)}): ein Tag
 * trifft, wenn er global ist, sein Eigentuemer fuer den Kontext-Mandanten sichtbar ist ({@code
 * :visibleTagOwnerIds}) oder der Aufgaben-Mandant ihn gesetzt hat ({@code SETZENDE_FIRMA_ID},
 * Spalte NOT NULL seit V19, {@code COALESCE} als Absicherung) und ihn sieht ({@code
 * :taskTenantOwnerPairs}, Strings {@code "D:Eigentuemer"}, leer Sentinel {@code '-1:-1'}). Der
 * eigene Zweig bleibt bei {@code :visibleTagOwnerIds} (Betrachter gleich Aufgaben-Mandant).
 *
 * <p>Namenssuche: in beiden Zweigen treffen eigene und fremde Teilnehmer der Aufgabe; der Name
 * kommt aus dem Benutzerstamm der Firma des Teilnehmers ({@code b.TENANT_ID =
 * sp.PARTICIPANT_TENANT_ID}, wie {@code UserReadRepository#findActiveForeignParticipantsForTasks}).
 * Ausgetretene Teilnehmer treffen nicht; Ausnahme ist der Ersteller ({@code CREATOR_FLAG = 1}),
 * auch ein ausgetretener fremder Ersteller trifft weiterhin ueber seinen Namen. In beiden Zweigen
 * ({@code OWN_MATCH} und {@code FOREIGN_MATCH}) zaehlt eine Zeile mit der UUID des Anfragers aus
 * einer anderen Firma als seinem Kontext-Mandanten nicht, nur seine Zeile aus dem Kontext-Mandanten
 * (wie {@code InboxSnapshotService#addForeignRows}).
 *
 * <p>{@link Std} und {@link Ms} sind textgleich bis auf die Tabellennamen ({@code [dbo].[...]} in
 * {@link Ms}); {@code TaskKeysetSqlTest} prueft das. Wer einen Baustein aendert, aendert beide.
 */
final class TaskKeysetSql {

  private TaskKeysetSql() {}

  /** Bausteine fuer die Standard-Variante ({@code value}). */
  static final class Std {

    private Std() {}

    static final String TASK = "TASK";
    static final String STATE = "TASK_USER_STATE";
    static final String PARTICIPANT = "TASK_PARTICIPANT";
    static final String TAG_ASSIGNMENT = "TASK_TAG_ASSIGNMENT";
    static final String TAG = "TASK_TAG";
    static final String USER = "PROD_BENUTZER";

    // ---- ab hier textgleich mit Ms ----

    static final String OWN_SCOPE = " t.TENANT_ID = :tenantId";
    static final String FOREIGN_SCOPE =
        " t.TENANT_ID IN (:foreignOwnerIds) AND t.TENANT_ID <> :tenantId";
    static final String FOREIGN_OR_ENDED_SCOPE =
        " (t.TENANT_ID IN (:foreignOwnerIds) OR t.TENANT_ID IN (:endedOwnerIds))"
            + " AND t.TENANT_ID <> :tenantId";
    static final String LIVE = " AND t.ENTITY_STATUS = 'ACTIVE' AND t.LAST_ACTIVITY_AT <= :asOf";
    static final String OPEN = " AND t.TASK_STATUS_ID = :openStatusId";
    static final String DONE_STATUS = " t.TASK_STATUS_ID IN (:doneId, :cancelledId)";
    static final String RUNNING = " t.TENANT_ID IN (:foreignOwnerIds) AND";
    static final String ENDED = " t.TENANT_ID IN (:endedOwnerIds)";
    static final String STATE_ACTIVE =
        " EXISTS (SELECT 1 FROM "
            + STATE
            + " s"
            + " WHERE s.TASK_ID = t.ID AND s.TENANT_ID = :tenantId AND s.USER_TENANT_ID = :tenantId"
            + " AND s.USER_REF = :userRef AND s.ANGELEGT_AM <= :asOf"
            + " AND (s.UNSUBSCRIBED_AT IS NULL OR s.UNSUBSCRIBED_AT > :asOf)"
            + " AND s.ENTITY_STATUS = 'ACTIVE')";
    static final String STATE_LEFT =
        " EXISTS (SELECT 1 FROM "
            + STATE
            + " s2"
            + " WHERE s2.TASK_ID = t.ID AND s2.TENANT_ID = :tenantId AND s2.USER_TENANT_ID = :tenantId"
            + " AND s2.USER_REF = :userRef AND s2.ANGELEGT_AM <= :asOf"
            + " AND s2.UNSUBSCRIBED_AT IS NOT NULL AND s2.UNSUBSCRIBED_AT <= :asOf"
            + " AND s2.ENTITY_STATUS = 'ACTIVE')";
    static final String OWN_EXITED =
        " EXISTS (SELECT 1 FROM "
            + PARTICIPANT
            + " p"
            + " WHERE p.TASK_ID = t.ID AND p.TENANT_ID = :tenantId"
            + " AND p.PARTICIPANT_TENANT_ID = :tenantId AND p.PARTICIPANT_KIND = 'PERSON'"
            + " AND p.PARTICIPANT_REF = :userRef AND p.EXIT_KIND IS NOT NULL"
            + " AND p.ANGELEGT_AM <= :asOf AND (p.EXIT_AT IS NULL OR p.EXIT_AT <= :asOf)"
            + " AND p.ENTITY_STATUS = 'ACTIVE')";
    static final String FOREIGN_EXITED =
        " EXISTS (SELECT 1 FROM "
            + PARTICIPANT
            + " p"
            + " WHERE p.TASK_ID = t.ID AND p.TENANT_ID = t.TENANT_ID"
            + " AND p.PARTICIPANT_TENANT_ID = :tenantId AND p.PARTICIPANT_KIND = 'PERSON'"
            + " AND p.PARTICIPANT_REF = :userRef AND p.EXIT_KIND IS NOT NULL"
            + " AND p.ANGELEGT_AM <= :asOf AND (p.EXIT_AT IS NULL OR p.EXIT_AT <= :asOf)"
            + " AND p.ENTITY_STATUS = 'ACTIVE')";
    static final String OWN_WRITE_MEMBER =
        " AND EXISTS (SELECT 1 FROM "
            + PARTICIPANT
            + " pw"
            + " WHERE pw.TASK_ID = t.ID AND pw.PARTICIPANT_REF = :userRef"
            + " AND pw.PARTICIPANT_KIND = 'PERSON' AND pw.ENTITY_STATUS = 'ACTIVE'"
            + " AND pw.EXIT_KIND IS NULL"
            + " AND pw.TENANT_ID = :tenantId AND pw.PARTICIPANT_TENANT_ID = :tenantId)";
    static final String FOREIGN_WRITE_MEMBER =
        " AND EXISTS (SELECT 1 FROM "
            + PARTICIPANT
            + " pw"
            + " WHERE pw.TASK_ID = t.ID AND pw.PARTICIPANT_REF = :userRef"
            + " AND pw.PARTICIPANT_KIND = 'PERSON' AND pw.ENTITY_STATUS = 'ACTIVE'"
            + " AND pw.EXIT_KIND IS NULL"
            + " AND pw.TENANT_ID = t.TENANT_ID AND pw.PARTICIPANT_TENANT_ID = :tenantId)";
    static final String OWN_READ_MEMBER =
        " AND EXISTS (SELECT 1 FROM "
            + PARTICIPANT
            + " pm"
            + " WHERE pm.TASK_ID = t.ID AND pm.PARTICIPANT_REF = :userRef"
            + " AND pm.PARTICIPANT_KIND = 'PERSON' AND pm.ENTITY_STATUS = 'ACTIVE'"
            + " AND pm.TENANT_ID = :tenantId AND pm.PARTICIPANT_TENANT_ID = :tenantId)";
    static final String FOREIGN_READ_MEMBER =
        " AND EXISTS (SELECT 1 FROM "
            + PARTICIPANT
            + " pm"
            + " WHERE pm.TASK_ID = t.ID AND pm.PARTICIPANT_REF = :userRef"
            + " AND pm.PARTICIPANT_KIND = 'PERSON' AND pm.ENTITY_STATUS = 'ACTIVE'"
            + " AND pm.TENANT_ID = t.TENANT_ID AND pm.PARTICIPANT_TENANT_ID = :tenantId)";
    static final String OWN_MATCH =
        " AND (LOWER(t.TITLE) LIKE :pattern ESCAPE '!'"
            + " OR LOWER(t.DESCRIPTION) LIKE :pattern ESCAPE '!'"
            + " OR EXISTS (SELECT 1 FROM "
            + TAG_ASSIGNMENT
            + " a"
            + " JOIN "
            + TAG
            + " tag ON a.TAG_ID = tag.ID AND tag.TENANT_ID IN (:visibleTagOwnerIds)"
            + " WHERE a.TASK_ID = t.ID AND a.TENANT_ID = :tenantId AND a.ENTITY_STATUS = 'ACTIVE'"
            + " AND LOWER(tag.BEZEICHNUNG) LIKE :pattern ESCAPE '!')"
            + " OR EXISTS (SELECT 1 FROM "
            + PARTICIPANT
            + " sp"
            + " JOIN "
            + USER
            + " b ON b.EXTERNALID = sp.PARTICIPANT_REF"
            + " AND b.TENANT_ID = sp.PARTICIPANT_TENANT_ID AND b.ENTITY_STATUS = 'ACTIVE'"
            + " WHERE sp.TASK_ID = t.ID AND sp.TENANT_ID = :tenantId"
            + " AND sp.PARTICIPANT_KIND = 'PERSON'"
            + " AND (sp.PARTICIPANT_REF <> :userRef OR sp.PARTICIPANT_TENANT_ID = :tenantId)"
            + " AND sp.ENTITY_STATUS = 'ACTIVE' AND (sp.EXIT_KIND IS NULL OR sp.CREATOR_FLAG = 1)"
            + " AND LOWER(b.VOLLER_NAME) LIKE :pattern ESCAPE '!'))";
    static final String FOREIGN_MATCH =
        " AND (LOWER(t.TITLE) LIKE :pattern ESCAPE '!'"
            + " OR LOWER(t.DESCRIPTION) LIKE :pattern ESCAPE '!'"
            + " OR EXISTS (SELECT 1 FROM "
            + TAG_ASSIGNMENT
            + " a"
            + " JOIN "
            + TAG
            + " tag ON a.TAG_ID = tag.ID"
            + " WHERE a.TASK_ID = t.ID AND a.TENANT_ID = t.TENANT_ID AND a.ENTITY_STATUS = 'ACTIVE'"
            + " AND (tag.TENANT_ID = 0 OR tag.TENANT_ID IN (:visibleTagOwnerIds)"
            + " OR (COALESCE(a.SETZENDE_FIRMA_ID, t.TENANT_ID) = t.TENANT_ID"
            + " AND CONCAT(t.TENANT_ID, ':', tag.TENANT_ID) IN (:taskTenantOwnerPairs)))"
            + " AND LOWER(tag.BEZEICHNUNG) LIKE :pattern ESCAPE '!')"
            + " OR EXISTS (SELECT 1 FROM "
            + PARTICIPANT
            + " sp"
            + " JOIN "
            + USER
            + " b ON b.EXTERNALID = sp.PARTICIPANT_REF"
            + " AND b.TENANT_ID = sp.PARTICIPANT_TENANT_ID AND b.ENTITY_STATUS = 'ACTIVE'"
            + " WHERE sp.TASK_ID = t.ID AND sp.TENANT_ID = t.TENANT_ID"
            + " AND sp.PARTICIPANT_KIND = 'PERSON'"
            + " AND (sp.PARTICIPANT_REF <> :userRef OR sp.PARTICIPANT_TENANT_ID = :tenantId)"
            + " AND sp.ENTITY_STATUS = 'ACTIVE' AND (sp.EXIT_KIND IS NULL OR sp.CREATOR_FLAG = 1)"
            + " AND LOWER(b.VOLLER_NAME) LIKE :pattern ESCAPE '!'))";
    static final String KEYSET =
        " AND (t.LAST_ACTIVITY_AT < :lastActivityAt"
            + " OR (t.LAST_ACTIVITY_AT = :lastActivityAt AND t.EXTERNALID < :externalId))";
    static final String ORDER_T = " ORDER BY t.LAST_ACTIVITY_AT DESC, t.EXTERNALID DESC";
    static final String ORDER_X = " ORDER BY x.LAST_ACTIVITY_AT DESC, x.EXTERNALID DESC";

    static final String OWN_ACTIVE =
        OWN_SCOPE + LIVE + OPEN + " AND" + STATE_ACTIVE + OWN_WRITE_MEMBER;
    static final String FOREIGN_ACTIVE =
        FOREIGN_SCOPE + LIVE + OPEN + " AND" + STATE_ACTIVE + FOREIGN_WRITE_MEMBER;
    static final String OWN_DONE =
        OWN_SCOPE + LIVE + " AND" + DONE_STATUS + " AND" + STATE_ACTIVE + OWN_READ_MEMBER;
    static final String FOREIGN_DONE =
        FOREIGN_SCOPE + LIVE + " AND" + DONE_STATUS + " AND" + STATE_ACTIVE + FOREIGN_READ_MEMBER;
    static final String OWN_LEFT =
        OWN_SCOPE + LIVE + " AND (" + STATE_LEFT + " OR" + OWN_EXITED + ")" + OWN_READ_MEMBER;
    static final String FOREIGN_LEFT =
        FOREIGN_OR_ENDED_SCOPE
            + LIVE
            + " AND ("
            + STATE_LEFT
            + " OR"
            + FOREIGN_EXITED
            + " OR"
            + ENDED
            + ")"
            + FOREIGN_READ_MEMBER;
    static final String OWN_ALL =
        OWN_SCOPE
            + LIVE
            + " AND (("
            + DONE_STATUS
            + " AND"
            + STATE_ACTIVE
            + ")"
            + " OR"
            + STATE_LEFT
            + " OR"
            + OWN_EXITED
            + ")"
            + OWN_READ_MEMBER;
    static final String FOREIGN_ALL =
        FOREIGN_OR_ENDED_SCOPE
            + LIVE
            + " AND (("
            + RUNNING
            + DONE_STATUS
            + " AND"
            + STATE_ACTIVE
            + ")"
            + " OR"
            + STATE_LEFT
            + " OR"
            + FOREIGN_EXITED
            + " OR"
            + ENDED
            + ")"
            + FOREIGN_READ_MEMBER;
    static final String OWN_SEARCH =
        OWN_SCOPE
            + LIVE
            + " AND ((:includeDone = 1 AND"
            + DONE_STATUS
            + " AND"
            + STATE_ACTIVE
            + ")"
            + " OR (:includeLeft = 1 AND ("
            + STATE_LEFT
            + " OR"
            + OWN_EXITED
            + ")))"
            + OWN_READ_MEMBER
            + OWN_MATCH;
    static final String FOREIGN_SEARCH =
        FOREIGN_OR_ENDED_SCOPE
            + LIVE
            + " AND ((:includeDone = 1 AND"
            + RUNNING
            + DONE_STATUS
            + " AND"
            + STATE_ACTIVE
            + ")"
            + " OR (:includeLeft = 1 AND ("
            + STATE_LEFT
            + " OR"
            + FOREIGN_EXITED
            + " OR"
            + ENDED
            + ")))"
            + FOREIGN_READ_MEMBER
            + FOREIGN_MATCH;

    static final String PAGE_HEAD =
        "SELECT TOP (:limit) x.* FROM (SELECT o.* FROM (SELECT TOP (:limit) t.* FROM "
            + TASK
            + " t WHERE";
    static final String PAGE_MIDDLE =
        KEYSET
            + ORDER_T
            + ") o UNION ALL SELECT f.* FROM (SELECT TOP (:limit) t.* FROM "
            + TASK
            + " t WHERE";
    static final String PAGE_TAIL = KEYSET + ORDER_T + ") f) x" + ORDER_X;
    static final String COUNT_HEAD = "SELECT (SELECT COUNT(*) FROM " + TASK + " t WHERE";
    static final String COUNT_MIDDLE = ") + (SELECT COUNT(*) FROM " + TASK + " t WHERE";
    static final String COUNT_TAIL = ")";

    static final String ACTIVE_PAGE =
        PAGE_HEAD + OWN_ACTIVE + PAGE_MIDDLE + FOREIGN_ACTIVE + PAGE_TAIL;
    static final String DONE_PAGE = PAGE_HEAD + OWN_DONE + PAGE_MIDDLE + FOREIGN_DONE + PAGE_TAIL;
    static final String LEFT_PAGE = PAGE_HEAD + OWN_LEFT + PAGE_MIDDLE + FOREIGN_LEFT + PAGE_TAIL;
    static final String ALL_PAGE = PAGE_HEAD + OWN_ALL + PAGE_MIDDLE + FOREIGN_ALL + PAGE_TAIL;
    static final String SEARCH_PAGE =
        PAGE_HEAD + OWN_SEARCH + PAGE_MIDDLE + FOREIGN_SEARCH + PAGE_TAIL;
    static final String COUNT_ALL = COUNT_HEAD + OWN_ALL + COUNT_MIDDLE + FOREIGN_ALL + COUNT_TAIL;
    static final String COUNT_DONE =
        COUNT_HEAD + OWN_DONE + COUNT_MIDDLE + FOREIGN_DONE + COUNT_TAIL;
    static final String COUNT_LEFT =
        COUNT_HEAD + OWN_LEFT + COUNT_MIDDLE + FOREIGN_LEFT + COUNT_TAIL;
  }

  /** Bausteine fuer die MSSQL-Variante ({@code mssql}); textgleich mit {@link Std}. */
  static final class Ms {

    private Ms() {}

    static final String TASK = "[dbo].[TASK]";
    static final String STATE = "[dbo].[TASK_USER_STATE]";
    static final String PARTICIPANT = "[dbo].[TASK_PARTICIPANT]";
    static final String TAG_ASSIGNMENT = "[dbo].[TASK_TAG_ASSIGNMENT]";
    static final String TAG = "[dbo].[TASK_TAG]";
    static final String USER = "[dbo].[PROD_BENUTZER]";

    // ---- ab hier textgleich mit Std ----

    static final String OWN_SCOPE = " t.TENANT_ID = :tenantId";
    static final String FOREIGN_SCOPE =
        " t.TENANT_ID IN (:foreignOwnerIds) AND t.TENANT_ID <> :tenantId";
    static final String FOREIGN_OR_ENDED_SCOPE =
        " (t.TENANT_ID IN (:foreignOwnerIds) OR t.TENANT_ID IN (:endedOwnerIds))"
            + " AND t.TENANT_ID <> :tenantId";
    static final String LIVE = " AND t.ENTITY_STATUS = 'ACTIVE' AND t.LAST_ACTIVITY_AT <= :asOf";
    static final String OPEN = " AND t.TASK_STATUS_ID = :openStatusId";
    static final String DONE_STATUS = " t.TASK_STATUS_ID IN (:doneId, :cancelledId)";
    static final String RUNNING = " t.TENANT_ID IN (:foreignOwnerIds) AND";
    static final String ENDED = " t.TENANT_ID IN (:endedOwnerIds)";
    static final String STATE_ACTIVE =
        " EXISTS (SELECT 1 FROM "
            + STATE
            + " s"
            + " WHERE s.TASK_ID = t.ID AND s.TENANT_ID = :tenantId AND s.USER_TENANT_ID = :tenantId"
            + " AND s.USER_REF = :userRef AND s.ANGELEGT_AM <= :asOf"
            + " AND (s.UNSUBSCRIBED_AT IS NULL OR s.UNSUBSCRIBED_AT > :asOf)"
            + " AND s.ENTITY_STATUS = 'ACTIVE')";
    static final String STATE_LEFT =
        " EXISTS (SELECT 1 FROM "
            + STATE
            + " s2"
            + " WHERE s2.TASK_ID = t.ID AND s2.TENANT_ID = :tenantId AND s2.USER_TENANT_ID = :tenantId"
            + " AND s2.USER_REF = :userRef AND s2.ANGELEGT_AM <= :asOf"
            + " AND s2.UNSUBSCRIBED_AT IS NOT NULL AND s2.UNSUBSCRIBED_AT <= :asOf"
            + " AND s2.ENTITY_STATUS = 'ACTIVE')";
    static final String OWN_EXITED =
        " EXISTS (SELECT 1 FROM "
            + PARTICIPANT
            + " p"
            + " WHERE p.TASK_ID = t.ID AND p.TENANT_ID = :tenantId"
            + " AND p.PARTICIPANT_TENANT_ID = :tenantId AND p.PARTICIPANT_KIND = 'PERSON'"
            + " AND p.PARTICIPANT_REF = :userRef AND p.EXIT_KIND IS NOT NULL"
            + " AND p.ANGELEGT_AM <= :asOf AND (p.EXIT_AT IS NULL OR p.EXIT_AT <= :asOf)"
            + " AND p.ENTITY_STATUS = 'ACTIVE')";
    static final String FOREIGN_EXITED =
        " EXISTS (SELECT 1 FROM "
            + PARTICIPANT
            + " p"
            + " WHERE p.TASK_ID = t.ID AND p.TENANT_ID = t.TENANT_ID"
            + " AND p.PARTICIPANT_TENANT_ID = :tenantId AND p.PARTICIPANT_KIND = 'PERSON'"
            + " AND p.PARTICIPANT_REF = :userRef AND p.EXIT_KIND IS NOT NULL"
            + " AND p.ANGELEGT_AM <= :asOf AND (p.EXIT_AT IS NULL OR p.EXIT_AT <= :asOf)"
            + " AND p.ENTITY_STATUS = 'ACTIVE')";
    static final String OWN_WRITE_MEMBER =
        " AND EXISTS (SELECT 1 FROM "
            + PARTICIPANT
            + " pw"
            + " WHERE pw.TASK_ID = t.ID AND pw.PARTICIPANT_REF = :userRef"
            + " AND pw.PARTICIPANT_KIND = 'PERSON' AND pw.ENTITY_STATUS = 'ACTIVE'"
            + " AND pw.EXIT_KIND IS NULL"
            + " AND pw.TENANT_ID = :tenantId AND pw.PARTICIPANT_TENANT_ID = :tenantId)";
    static final String FOREIGN_WRITE_MEMBER =
        " AND EXISTS (SELECT 1 FROM "
            + PARTICIPANT
            + " pw"
            + " WHERE pw.TASK_ID = t.ID AND pw.PARTICIPANT_REF = :userRef"
            + " AND pw.PARTICIPANT_KIND = 'PERSON' AND pw.ENTITY_STATUS = 'ACTIVE'"
            + " AND pw.EXIT_KIND IS NULL"
            + " AND pw.TENANT_ID = t.TENANT_ID AND pw.PARTICIPANT_TENANT_ID = :tenantId)";
    static final String OWN_READ_MEMBER =
        " AND EXISTS (SELECT 1 FROM "
            + PARTICIPANT
            + " pm"
            + " WHERE pm.TASK_ID = t.ID AND pm.PARTICIPANT_REF = :userRef"
            + " AND pm.PARTICIPANT_KIND = 'PERSON' AND pm.ENTITY_STATUS = 'ACTIVE'"
            + " AND pm.TENANT_ID = :tenantId AND pm.PARTICIPANT_TENANT_ID = :tenantId)";
    static final String FOREIGN_READ_MEMBER =
        " AND EXISTS (SELECT 1 FROM "
            + PARTICIPANT
            + " pm"
            + " WHERE pm.TASK_ID = t.ID AND pm.PARTICIPANT_REF = :userRef"
            + " AND pm.PARTICIPANT_KIND = 'PERSON' AND pm.ENTITY_STATUS = 'ACTIVE'"
            + " AND pm.TENANT_ID = t.TENANT_ID AND pm.PARTICIPANT_TENANT_ID = :tenantId)";
    static final String OWN_MATCH =
        " AND (LOWER(t.TITLE) LIKE :pattern ESCAPE '!'"
            + " OR LOWER(t.DESCRIPTION) LIKE :pattern ESCAPE '!'"
            + " OR EXISTS (SELECT 1 FROM "
            + TAG_ASSIGNMENT
            + " a"
            + " JOIN "
            + TAG
            + " tag ON a.TAG_ID = tag.ID AND tag.TENANT_ID IN (:visibleTagOwnerIds)"
            + " WHERE a.TASK_ID = t.ID AND a.TENANT_ID = :tenantId AND a.ENTITY_STATUS = 'ACTIVE'"
            + " AND LOWER(tag.BEZEICHNUNG) LIKE :pattern ESCAPE '!')"
            + " OR EXISTS (SELECT 1 FROM "
            + PARTICIPANT
            + " sp"
            + " JOIN "
            + USER
            + " b ON b.EXTERNALID = sp.PARTICIPANT_REF"
            + " AND b.TENANT_ID = sp.PARTICIPANT_TENANT_ID AND b.ENTITY_STATUS = 'ACTIVE'"
            + " WHERE sp.TASK_ID = t.ID AND sp.TENANT_ID = :tenantId"
            + " AND sp.PARTICIPANT_KIND = 'PERSON'"
            + " AND (sp.PARTICIPANT_REF <> :userRef OR sp.PARTICIPANT_TENANT_ID = :tenantId)"
            + " AND sp.ENTITY_STATUS = 'ACTIVE' AND (sp.EXIT_KIND IS NULL OR sp.CREATOR_FLAG = 1)"
            + " AND LOWER(b.VOLLER_NAME) LIKE :pattern ESCAPE '!'))";
    static final String FOREIGN_MATCH =
        " AND (LOWER(t.TITLE) LIKE :pattern ESCAPE '!'"
            + " OR LOWER(t.DESCRIPTION) LIKE :pattern ESCAPE '!'"
            + " OR EXISTS (SELECT 1 FROM "
            + TAG_ASSIGNMENT
            + " a"
            + " JOIN "
            + TAG
            + " tag ON a.TAG_ID = tag.ID"
            + " WHERE a.TASK_ID = t.ID AND a.TENANT_ID = t.TENANT_ID AND a.ENTITY_STATUS = 'ACTIVE'"
            + " AND (tag.TENANT_ID = 0 OR tag.TENANT_ID IN (:visibleTagOwnerIds)"
            + " OR (COALESCE(a.SETZENDE_FIRMA_ID, t.TENANT_ID) = t.TENANT_ID"
            + " AND CONCAT(t.TENANT_ID, ':', tag.TENANT_ID) IN (:taskTenantOwnerPairs)))"
            + " AND LOWER(tag.BEZEICHNUNG) LIKE :pattern ESCAPE '!')"
            + " OR EXISTS (SELECT 1 FROM "
            + PARTICIPANT
            + " sp"
            + " JOIN "
            + USER
            + " b ON b.EXTERNALID = sp.PARTICIPANT_REF"
            + " AND b.TENANT_ID = sp.PARTICIPANT_TENANT_ID AND b.ENTITY_STATUS = 'ACTIVE'"
            + " WHERE sp.TASK_ID = t.ID AND sp.TENANT_ID = t.TENANT_ID"
            + " AND sp.PARTICIPANT_KIND = 'PERSON'"
            + " AND (sp.PARTICIPANT_REF <> :userRef OR sp.PARTICIPANT_TENANT_ID = :tenantId)"
            + " AND sp.ENTITY_STATUS = 'ACTIVE' AND (sp.EXIT_KIND IS NULL OR sp.CREATOR_FLAG = 1)"
            + " AND LOWER(b.VOLLER_NAME) LIKE :pattern ESCAPE '!'))";
    static final String KEYSET =
        " AND (t.LAST_ACTIVITY_AT < :lastActivityAt"
            + " OR (t.LAST_ACTIVITY_AT = :lastActivityAt AND t.EXTERNALID < :externalId))";
    static final String ORDER_T = " ORDER BY t.LAST_ACTIVITY_AT DESC, t.EXTERNALID DESC";
    static final String ORDER_X = " ORDER BY x.LAST_ACTIVITY_AT DESC, x.EXTERNALID DESC";

    static final String OWN_ACTIVE =
        OWN_SCOPE + LIVE + OPEN + " AND" + STATE_ACTIVE + OWN_WRITE_MEMBER;
    static final String FOREIGN_ACTIVE =
        FOREIGN_SCOPE + LIVE + OPEN + " AND" + STATE_ACTIVE + FOREIGN_WRITE_MEMBER;
    static final String OWN_DONE =
        OWN_SCOPE + LIVE + " AND" + DONE_STATUS + " AND" + STATE_ACTIVE + OWN_READ_MEMBER;
    static final String FOREIGN_DONE =
        FOREIGN_SCOPE + LIVE + " AND" + DONE_STATUS + " AND" + STATE_ACTIVE + FOREIGN_READ_MEMBER;
    static final String OWN_LEFT =
        OWN_SCOPE + LIVE + " AND (" + STATE_LEFT + " OR" + OWN_EXITED + ")" + OWN_READ_MEMBER;
    static final String FOREIGN_LEFT =
        FOREIGN_OR_ENDED_SCOPE
            + LIVE
            + " AND ("
            + STATE_LEFT
            + " OR"
            + FOREIGN_EXITED
            + " OR"
            + ENDED
            + ")"
            + FOREIGN_READ_MEMBER;
    static final String OWN_ALL =
        OWN_SCOPE
            + LIVE
            + " AND (("
            + DONE_STATUS
            + " AND"
            + STATE_ACTIVE
            + ")"
            + " OR"
            + STATE_LEFT
            + " OR"
            + OWN_EXITED
            + ")"
            + OWN_READ_MEMBER;
    static final String FOREIGN_ALL =
        FOREIGN_OR_ENDED_SCOPE
            + LIVE
            + " AND (("
            + RUNNING
            + DONE_STATUS
            + " AND"
            + STATE_ACTIVE
            + ")"
            + " OR"
            + STATE_LEFT
            + " OR"
            + FOREIGN_EXITED
            + " OR"
            + ENDED
            + ")"
            + FOREIGN_READ_MEMBER;
    static final String OWN_SEARCH =
        OWN_SCOPE
            + LIVE
            + " AND ((:includeDone = 1 AND"
            + DONE_STATUS
            + " AND"
            + STATE_ACTIVE
            + ")"
            + " OR (:includeLeft = 1 AND ("
            + STATE_LEFT
            + " OR"
            + OWN_EXITED
            + ")))"
            + OWN_READ_MEMBER
            + OWN_MATCH;
    static final String FOREIGN_SEARCH =
        FOREIGN_OR_ENDED_SCOPE
            + LIVE
            + " AND ((:includeDone = 1 AND"
            + RUNNING
            + DONE_STATUS
            + " AND"
            + STATE_ACTIVE
            + ")"
            + " OR (:includeLeft = 1 AND ("
            + STATE_LEFT
            + " OR"
            + FOREIGN_EXITED
            + " OR"
            + ENDED
            + ")))"
            + FOREIGN_READ_MEMBER
            + FOREIGN_MATCH;

    static final String PAGE_HEAD =
        "SELECT TOP (:limit) x.* FROM (SELECT o.* FROM (SELECT TOP (:limit) t.* FROM "
            + TASK
            + " t WHERE";
    static final String PAGE_MIDDLE =
        KEYSET
            + ORDER_T
            + ") o UNION ALL SELECT f.* FROM (SELECT TOP (:limit) t.* FROM "
            + TASK
            + " t WHERE";
    static final String PAGE_TAIL = KEYSET + ORDER_T + ") f) x" + ORDER_X;
    static final String COUNT_HEAD = "SELECT (SELECT COUNT(*) FROM " + TASK + " t WHERE";
    static final String COUNT_MIDDLE = ") + (SELECT COUNT(*) FROM " + TASK + " t WHERE";
    static final String COUNT_TAIL = ")";

    static final String ACTIVE_PAGE =
        PAGE_HEAD + OWN_ACTIVE + PAGE_MIDDLE + FOREIGN_ACTIVE + PAGE_TAIL;
    static final String DONE_PAGE = PAGE_HEAD + OWN_DONE + PAGE_MIDDLE + FOREIGN_DONE + PAGE_TAIL;
    static final String LEFT_PAGE = PAGE_HEAD + OWN_LEFT + PAGE_MIDDLE + FOREIGN_LEFT + PAGE_TAIL;
    static final String ALL_PAGE = PAGE_HEAD + OWN_ALL + PAGE_MIDDLE + FOREIGN_ALL + PAGE_TAIL;
    static final String SEARCH_PAGE =
        PAGE_HEAD + OWN_SEARCH + PAGE_MIDDLE + FOREIGN_SEARCH + PAGE_TAIL;
    static final String COUNT_ALL = COUNT_HEAD + OWN_ALL + COUNT_MIDDLE + FOREIGN_ALL + COUNT_TAIL;
    static final String COUNT_DONE =
        COUNT_HEAD + OWN_DONE + COUNT_MIDDLE + FOREIGN_DONE + COUNT_TAIL;
    static final String COUNT_LEFT =
        COUNT_HEAD + OWN_LEFT + COUNT_MIDDLE + FOREIGN_LEFT + COUNT_TAIL;
  }
}
