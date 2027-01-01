package de.brasi.nova.taskmanagement.entity.query;

import io.keel.framework.api.query.path.DateTimeProperty;
import io.keel.framework.api.query.path.StringProperty;
import io.keel.framework.api.query.path.UUIDProperty;
import io.keel.framework.persistence.query.path.NovaPropertyFactory;
import io.keel.framework.persistence.query.path.QNovaEntity;

/** Metamodell des technischen Abrufstands; kein Scaffold und keine oeffentliche Route. */
public final class QTaskMasterDataSyncState extends QNovaEntity {

  public static final QTaskMasterDataSyncState taskMasterDataSyncState =
      new QTaskMasterDataSyncState();

  public final StringProperty kind = NovaPropertyFactory.createString("kind");
  public final UUIDProperty sourceRef = NovaPropertyFactory.createUUID("sourceRef");
  public final UUIDProperty tenantRef = NovaPropertyFactory.createUUID("tenantRef");
  public final DateTimeProperty fetchStartedAt = NovaPropertyFactory.createDateTime("fetchStartedAt");
  public final StringProperty outcome = NovaPropertyFactory.createString("outcome");
  public final StringProperty errorReason = NovaPropertyFactory.createString("errorReason");
}
