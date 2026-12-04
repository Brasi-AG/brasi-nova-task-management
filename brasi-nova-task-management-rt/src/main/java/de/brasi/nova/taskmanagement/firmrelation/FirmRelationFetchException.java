package de.brasi.nova.taskmanagement.firmrelation;

/**
 * Technischer Fehler beim Abruf der Firmenbeziehungen (HTTP 401, 403, 5xx, Zeitueberschreitung,
 * I/O, unbrauchbare Antwort). Die Meldung nennt den Status, nie Token oder Secret.
 */
public class FirmRelationFetchException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /**
   * Fehler ohne Ursache.
   *
   * @param message deutsche Meldung ohne Token oder Secret
   */
  public FirmRelationFetchException(final String message) {
    super(message);
  }

  /**
   * Fehler mit Ursache.
   *
   * @param message deutsche Meldung ohne Token oder Secret
   * @param cause ausloesende Ausnahme
   */
  public FirmRelationFetchException(final String message, final Throwable cause) {
    super(message, cause);
  }
}
