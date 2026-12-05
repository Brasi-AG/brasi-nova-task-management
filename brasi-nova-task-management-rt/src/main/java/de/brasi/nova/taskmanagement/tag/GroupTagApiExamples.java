package de.brasi.nova.taskmanagement.tag;

import de.brasi.nova.taskmanagement.web.TranslatesLockConflicts;

/**
 * OpenAPI-Beispieltexte (JSON) der Verbund-Tag-Pflege ({@code /api/v1/group-tags}, Intake #153,
 * Thema 4).
 *
 * <p>Compile-Zeit-Konstanten, weil Annotationswerte konstant sein muessen. Die Fehlerbeispiele
 * bilden die Antwort der KSF-Fehlerbehandlung ab (Schema {@code ApiError} mit {@code errorKey},
 * Karte {@code ksf/error-format}). Die Fehlertexte sind wortgleich mit {@link GroupTagService},
 * {@link TagCatalogService} und dem KSF-Rechte-Gate; wer dort einen Text aendert, zieht das
 * Beispiel nach.
 *
 * <p>Fehlerbeispiele gibt es je Operation, weil {@code path} und beim 403 der Handler zur Route
 * passen muessen; {@code GroupTagApiExamplesTest} haelt das gegen den Controller.
 */
final class GroupTagApiExamples {

  private GroupTagApiExamples() {}

  /** Beispiel-UUID eines Verbund-Tags. */
  private static final String TAG_REF = "bb0e8400-e29b-41d4-a716-446655440020";

  /** Beispiel-UUID eines zweiten Verbund-Tags. */
  private static final String OTHER_TAG_REF = "bb0e8400-e29b-41d4-a716-446655440021";

  /** Pfad der Sammlung in den Fehlerbeispielen (Liste und Anlegen). */
  private static final String PATH_COLLECTION = "/api/v1/group-tags";

  /** Pfad eines einzelnen Verbund-Tags (Aktualisieren und Loeschen). */
  private static final String PATH_ITEM = PATH_COLLECTION + "/" + TAG_REF;

  /** Pfad des Deaktivierens. */
  private static final String PATH_DEACTIVATE = PATH_ITEM + "/deactivate";

  /** Pfad des Aktivierens. */
  private static final String PATH_ACTIVATE = PATH_ITEM + "/activate";

  /** Pfad eines Verbund-Tags mit ungueltiger UUID (Aktualisieren und Loeschen). */
  private static final String PATH_INVALID_ID = PATH_COLLECTION + "/keine-uuid";

  /** Pfad des Deaktivierens mit ungueltiger UUID. */
  private static final String PATH_INVALID_ID_DEACTIVATE = PATH_INVALID_ID + "/deactivate";

  /** Pfad des Aktivierens mit ungueltiger UUID. */
  private static final String PATH_INVALID_ID_ACTIVATE = PATH_INVALID_ID + "/activate";

  /** Kopf der Fehlerbeispiele im {@code ApiError}-Format (Zeitstempel ohne Zeitzone). */
  private static final String ERROR_HEAD = "{\"timestamp\":\"2026-12-04T10:00:00.123456\",";

  /** Trace-ID der Fehlerbeispiele, ohne folgendes Komma. */
  private static final String TRACE_ID = "\"traceId\":\"4bf92f3577b34da6a3ce929d0e0e4736\"";

  /** Trace-ID der Fehlerbeispiele, gefolgt von {@code details}. */
  private static final String TRACE = TRACE_ID + ",";

  /** Schluss der Fehlerbeispiele mit {@code details}. */
  private static final String TAIL = "\"]}";

  /** 200: Pflegeliste der im Verbund sichtbaren Verbund-Tags. */
  static final String LIST =
      "[{\"id\":\""
          + TAG_REF
          + "\",\"name\":\"Verbund-Projekt\",\"severityCode\":\"PRIMARY\","
          + "\"color\":\"#60A5FA\",\"modelState\":{\"key\":\"ACTIVE\",\"label\":\"Aktiv\","
          + "\"color\":\"#22c55e\",\"icon\":\"check_circle\"}},"
          + "{\"id\":\""
          + OTHER_TAG_REF
          + "\",\"name\":\"Konzernrevision\",\"severityCode\":null,"
          + "\"color\":null,\"modelState\":{\"key\":\"DEACTIVE\",\"label\":\"Inaktiv\","
          + "\"color\":\"#71717a\",\"icon\":\"pause_circle\"}}]";

  /** Anfrage zum Anlegen eines Verbund-Tags (Name, Schweregrad, Farbe). */
  static final String CREATE_REQUEST =
      "{\"name\":\"Verbund-Projekt\",\"severityCode\":\"PRIMARY\",\"color\":\"#60A5FA\"}";

  /** Anfrage zum Aktualisieren eines Verbund-Tags (nur Name und Farbe, Rest bleibt). */
  static final String UPDATE_REQUEST = "{\"name\":\"Verbund-Vorhaben\",\"color\":\"#F87171\"}";

  /** 401: problem+json der Security-Filterkette (kein oder ungueltiges JWT). */
  static final String UNAUTHORIZED =
      "{\"type\":\"about:blank\",\"title\":\"Unauthorized\",\"status\":401,"
          + "\"detail\":\"Authentifizierung erforderlich\"}";

  /** 201: neue externe UUID des angelegten Verbund-Tags. */
  static final String CREATED = "{\"id\":\"" + TAG_REF + "\"}";

  /** Meldung der Namenspruefung (wortgleich mit {@code TagCatalogService#requireValidName}). */
  private static final String TEXT_NAME_EMPTY = "Tag-Name darf nicht leer sein.";

  /** Kopf eines 400-Beispiels der Namenspruefung bis zum Pfad. */
  private static final String NAME_HEAD =
      ERROR_HEAD
          + "\"status\":400,\"error\":\"Bad Request\",\"message\":\""
          + TEXT_NAME_EMPTY
          + "\",\"path\":\"";

  /** Rest eines 400-Beispiels der Namenspruefung ab dem Fehlerschluessel. */
  private static final String NAME_TAIL =
      "\",\"errorKey\":\"NOVA_VALIDATION_FAILED\","
          + TRACE
          + "\"details\":[\"io.keel.framework.api.validation.EntityValidationException: "
          + TEXT_NAME_EMPTY
          + TAIL;

  /** 400 beim Anlegen: leerer Name. */
  static final String BAD_REQUEST_NAME_CREATE = NAME_HEAD + PATH_COLLECTION + NAME_TAIL;

  /** 400 beim Aktualisieren: leerer Name. */
  static final String BAD_REQUEST_NAME_UPDATE = NAME_HEAD + PATH_ITEM + NAME_TAIL;

  /** Kopf eines 400-Beispiels bei ungueltiger UUID im Pfad bis zum Pfad. */
  private static final String TYPE_MISMATCH_HEAD =
      ERROR_HEAD
          + "\"status\":400,\"error\":\"Bad Request\","
          + "\"message\":\"Der URL-Parameter 'id' hat einen ungültigen Wert. Ein Wert vom Typ"
          + " 'UUID' wird erwartet.\",\"path\":\"";

  /** Rest eines 400-Beispiels bei ungueltiger UUID im Pfad ab dem Fehlerschluessel. */
  private static final String TYPE_MISMATCH_TAIL =
      "\",\"errorKey\":\"NOVA_TYPE_MISMATCH\"," + TRACE + "\"details\":[\"Wert: 'keine-uuid'\"]}";

  /** 400 beim Aktualisieren: keine gueltige UUID im Pfad. */
  static final String BAD_REQUEST_ID_UPDATE =
      TYPE_MISMATCH_HEAD + PATH_INVALID_ID + TYPE_MISMATCH_TAIL;

  /** 400 beim Deaktivieren: keine gueltige UUID im Pfad. */
  static final String BAD_REQUEST_ID_DEACTIVATE =
      TYPE_MISMATCH_HEAD + PATH_INVALID_ID_DEACTIVATE + TYPE_MISMATCH_TAIL;

  /** 400 beim Aktivieren: keine gueltige UUID im Pfad. */
  static final String BAD_REQUEST_ID_ACTIVATE =
      TYPE_MISMATCH_HEAD + PATH_INVALID_ID_ACTIVATE + TYPE_MISMATCH_TAIL;

  /** 400 beim Loeschen: keine gueltige UUID im Pfad. */
  static final String BAD_REQUEST_ID_DELETE =
      TYPE_MISMATCH_HEAD + PATH_INVALID_ID + TYPE_MISMATCH_TAIL;

  /** Kopf eines 403-Beispiels bis zum Pfad (KSF-Rechte-Gate am Handler). */
  private static final String FORBIDDEN_HEAD =
      ERROR_HEAD
          + "\"status\":403,\"error\":\"Forbidden\",\"message\":\"Zugriff verweigert. Sie haben"
          + " nicht die erforderlichen Berechtigungen, um diese Aktion auszuführen.\",\"path\":\"";

  /** Mitte eines 403-Beispiels vom Fehlerschluessel bis zum Handler-Namen. */
  private static final String FORBIDDEN_MIDDLE =
      "\",\"errorKey\":\"NOVA_ACCESS_DENIED\","
          + TRACE
          + "\"details\":[\"io.keel.framework.api.security.permission.PermissionDeniedException:"
          + " Fehlende Permission 'task-management:GROUP_TAG_ADMIN' für GroupTagController#";

  /** 403 beim Auflisten: Berechtigung GROUP_TAG_ADMIN fehlt. */
  static final String FORBIDDEN_LIST =
      FORBIDDEN_HEAD + PATH_COLLECTION + FORBIDDEN_MIDDLE + "listGroupTags" + TAIL;

  /** 403 beim Anlegen: Berechtigung GROUP_TAG_ADMIN fehlt. */
  static final String FORBIDDEN_CREATE =
      FORBIDDEN_HEAD + PATH_COLLECTION + FORBIDDEN_MIDDLE + "createGroupTag" + TAIL;

  /** 403 beim Aktualisieren: Berechtigung GROUP_TAG_ADMIN fehlt. */
  static final String FORBIDDEN_UPDATE =
      FORBIDDEN_HEAD + PATH_ITEM + FORBIDDEN_MIDDLE + "updateGroupTag" + TAIL;

  /** 403 beim Deaktivieren: Berechtigung GROUP_TAG_ADMIN fehlt. */
  static final String FORBIDDEN_DEACTIVATE =
      FORBIDDEN_HEAD + PATH_DEACTIVATE + FORBIDDEN_MIDDLE + "deactivateGroupTag" + TAIL;

  /** 403 beim Aktivieren: Berechtigung GROUP_TAG_ADMIN fehlt. */
  static final String FORBIDDEN_ACTIVATE =
      FORBIDDEN_HEAD + PATH_ACTIVATE + FORBIDDEN_MIDDLE + "activateGroupTag" + TAIL;

  /** 403 beim Loeschen: Berechtigung GROUP_TAG_ADMIN fehlt. */
  static final String FORBIDDEN_DELETE =
      FORBIDDEN_HEAD + PATH_ITEM + FORBIDDEN_MIDDLE + "deleteGroupTag" + TAIL;

  /** Kopf eines 404-Beispiels bis zum Pfad (maskiert, siehe {@link GroupTagService}). */
  private static final String NOT_FOUND_HEAD =
      ERROR_HEAD
          + "\"status\":404,\"error\":\"Not Found\",\"message\":\""
          + GroupTagService.NOT_FOUND_MESSAGE
          + "\",\"path\":\"";

  /** Rest eines 404-Beispiels ab dem Fehlerschluessel. */
  private static final String NOT_FOUND_TAIL =
      "\",\"errorKey\":\"NOVA_NOT_FOUND\","
          + TRACE
          + "\"details\":[\"io.keel.framework.api.exception.EntityNotFoundException: "
          + GroupTagService.NOT_FOUND_MESSAGE
          + TAIL;

  /** 404 beim Aktualisieren: Verbund-Tag unbekannt, global, geloescht oder ausserhalb. */
  static final String NOT_FOUND_UPDATE = NOT_FOUND_HEAD + PATH_ITEM + NOT_FOUND_TAIL;

  /** 404 beim Deaktivieren: Verbund-Tag unbekannt, global, geloescht oder ausserhalb. */
  static final String NOT_FOUND_DEACTIVATE = NOT_FOUND_HEAD + PATH_DEACTIVATE + NOT_FOUND_TAIL;

  /** 404 beim Aktivieren: Verbund-Tag unbekannt, global, geloescht oder ausserhalb. */
  static final String NOT_FOUND_ACTIVATE = NOT_FOUND_HEAD + PATH_ACTIVATE + NOT_FOUND_TAIL;

  /** 404 beim Loeschen: Verbund-Tag unbekannt, global, geloescht oder ausserhalb. */
  static final String NOT_FOUND_DELETE = NOT_FOUND_HEAD + PATH_ITEM + NOT_FOUND_TAIL;

  /**
   * Kopf eines fachlichen 409-Beispiels bis zur Meldung. Eine {@code BusinessRuleException} ohne
   * Ursache hat kein {@code details}; das Beispiel endet mit der Trace-ID.
   */
  private static final String CONFLICT_HEAD =
      ERROR_HEAD + "\"status\":409,\"error\":\"Conflict\",\"message\":\"";

  /** Schluss eines fachlichen 409-Beispiels: Fehlerschluessel und Trace-ID, ohne details. */
  private static final String CONFLICT_TAIL =
      "\",\"errorKey\":\"NOVA_BUSINESS_RULE_VIOLATION\"," + TRACE_ID + "}";

  private static final String TEXT_NO_OWNER =
      "Verbund-Tag kann nicht angelegt werden: fuer den aktiven Mandanten ist"
          + " keine oberste Mutter als Eigentuemer ermittelbar.";

  private static final String TEXT_REFERENCED =
      "Verbund-Tag kann nicht geloescht werden: noch an 2 Aufgabe(n) referenziert. Entfernen Sie"
          + " den Tag zuerst von allen Aufgaben oder deaktivieren Sie ihn (POST .../deactivate).";

  /** 409 beim Anlegen: kein Verbund-Eigentuemer ermittelbar. */
  static final String CONFLICT_NO_OWNER =
      CONFLICT_HEAD + TEXT_NO_OWNER + "\",\"path\":\"" + PATH_COLLECTION + CONFLICT_TAIL;

  /** 409 beim Loeschen: Verbund-Tag noch an Aufgaben referenziert. */
  static final String CONFLICT_REFERENCED =
      CONFLICT_HEAD + TEXT_REFERENCED + "\",\"path\":\"" + PATH_ITEM + CONFLICT_TAIL;

  /** Kopf eines Sperrkonflikt-Beispiels (Uebersetzung durch TranslatesLockConflicts). */
  private static final String LOCK_HEAD =
      CONFLICT_HEAD + TranslatesLockConflicts.TAG + "\",\"path\":\"";

  /** Schluss eines Sperrkonflikt-Beispiels: nur Fehlerschluessel, weder Trace-ID noch details. */
  private static final String LOCK_TAIL = "\",\"errorKey\":\"NOVA_BUSINESS_RULE_VIOLATION\"}";

  /** 409 beim Anlegen: Sperrkonflikt der Datenbank. */
  static final String CONFLICT_LOCK_CREATE = LOCK_HEAD + PATH_COLLECTION + LOCK_TAIL;

  /** 409 beim Aktualisieren: Sperrkonflikt der Datenbank. */
  static final String CONFLICT_LOCK_UPDATE = LOCK_HEAD + PATH_ITEM + LOCK_TAIL;

  /** 409 beim Deaktivieren: Sperrkonflikt der Datenbank. */
  static final String CONFLICT_LOCK_DEACTIVATE = LOCK_HEAD + PATH_DEACTIVATE + LOCK_TAIL;

  /** 409 beim Aktivieren: Sperrkonflikt der Datenbank. */
  static final String CONFLICT_LOCK_ACTIVATE = LOCK_HEAD + PATH_ACTIVATE + LOCK_TAIL;

  /** 409 beim Loeschen: Sperrkonflikt der Datenbank. */
  static final String CONFLICT_LOCK_DELETE = LOCK_HEAD + PATH_ITEM + LOCK_TAIL;
}
