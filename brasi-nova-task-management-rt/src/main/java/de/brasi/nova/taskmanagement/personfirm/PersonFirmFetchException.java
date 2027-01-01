package de.brasi.nova.taskmanagement.personfirm;

/** Technischer Fehler ohne Antwortinhalt, Rechte, Verbindungsdaten oder Ursache. */
public final class PersonFirmFetchException extends RuntimeException {
  public PersonFirmFetchException() {
    super("Personen-Firmen-Abruf nicht vollstaendig verarbeitbar.");
  }
}
