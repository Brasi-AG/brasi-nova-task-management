package de.brasi.nova.taskmanagement.personfirm;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.Objects;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/** Technischer Fehler ohne Antwortinhalt, Rechte, Verbindungsdaten oder Ursache. */
public final class PersonFirmFetchException extends RuntimeException {
  private final Kind kind;
  private final Integer httpStatus;

  public PersonFirmFetchException() {
    this(Kind.FORMAT);
  }

  public PersonFirmFetchException(final Kind kind) {
    this(kind, null);
  }

  private PersonFirmFetchException(final Kind kind, final Integer httpStatus) {
    super("Personen-Firmen-Abruf nicht vollstaendig verarbeitbar.");
    this.kind = Objects.requireNonNull(kind);
    this.httpStatus = httpStatus;
  }

  public Kind kind() {
    return kind;
  }

  public Integer httpStatus() {
    return httpStatus;
  }

  static PersonFirmFetchException http(final int status) {
    return new PersonFirmFetchException(Kind.HTTP, status);
  }

  /** Nur die Fehlerart uebernehmen; Originalfehler und Antwort bleiben ausserhalb der Ausnahme. */
  static PersonFirmFetchException from(final RestClientException failure) {
    if (failure instanceof RestClientResponseException response) {
      return http(response.getStatusCode().value());
    }
    if (failure instanceof ResourceAccessException) {
      for (Throwable cause = failure.getCause(); cause != null; cause = cause.getCause()) {
        if (cause instanceof SocketTimeoutException || cause instanceof HttpTimeoutException) {
          return new PersonFirmFetchException(Kind.TIMEOUT);
        }
      }
      return new PersonFirmFetchException(Kind.CONNECTION);
    }
    return new PersonFirmFetchException(Kind.FORMAT);
  }

  static PersonFirmFetchException token(final RestClientException failure) {
    return new PersonFirmFetchException(
        Kind.TOKEN,
        failure instanceof RestClientResponseException response
            ? response.getStatusCode().value()
            : null);
  }

  /** Feste, unkritische Kategorien fuer das Warnlog. */
  public enum Kind {
    HTTP,
    TIMEOUT,
    CONNECTION,
    TOKEN,
    FORMAT
  }
}
