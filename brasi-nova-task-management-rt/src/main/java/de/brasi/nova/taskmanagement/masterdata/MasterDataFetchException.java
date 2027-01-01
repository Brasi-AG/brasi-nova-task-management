package de.brasi.nova.taskmanagement.masterdata;

/** Technischer Fehlercode ohne Antwortinhalt oder Verbindungsdaten. */
public class MasterDataFetchException extends RuntimeException {
  public MasterDataFetchException(final String code) {
    super(code);
  }
}
