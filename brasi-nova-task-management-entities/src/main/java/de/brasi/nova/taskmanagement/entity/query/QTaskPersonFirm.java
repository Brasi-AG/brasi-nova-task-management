package de.brasi.nova.taskmanagement.entity.query;

import io.keel.framework.api.query.path.DateTimeProperty;
import io.keel.framework.api.query.path.UUIDProperty;
import io.keel.framework.persistence.query.path.NovaPropertyFactory;
import io.keel.framework.persistence.query.path.QNovaEntity;

/** Metamodell der Personen-Firmen-Projektion ohne oeffentliche Route. */
public final class QTaskPersonFirm extends QNovaEntity {
  public static final QTaskPersonFirm taskPersonFirm = new QTaskPersonFirm();
  public final UUIDProperty personRef = NovaPropertyFactory.createUUID("personRef");
  public final DateTimeProperty fetchedAt = NovaPropertyFactory.createDateTime("fetchedAt");
}
