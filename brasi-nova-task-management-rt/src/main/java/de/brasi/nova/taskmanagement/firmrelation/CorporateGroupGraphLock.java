package de.brasi.nova.taskmanagement.firmrelation;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Serialisiert die Zykluspruefung des Konzern-Graphen ueber einen SQL-Server-Applock (Intake #153,
 * Thema 2).
 *
 * <p>Zwei Abrufe an verschiedenen Firmen sperren verschiedene Firmenkoepfe und Kanten. Pruefen beide
 * gegenlaeufige Kanten (A ueber B und B ueber A) gleichzeitig, saehe jeder den Graphen ohne die Kante
 * des anderen, und beide wuerden committen. Der exklusive Applock {@value #RESOURCE} mit {@code
 * @LockOwner = 'Transaction'} wird deshalb VOR dem Lesen des Graphen genommen und bis zum Ende der
 * laufenden Transaktion gehalten. Die zweite Transaktion wartet am Lock, bis die erste committet
 * hat, und liest danach den committeten Stand (READ COMMITTED).
 *
 * <p>Der Lock gilt nur in einer aktiven Schreib-Transaktion ({@link IllegalStateException}
 * sonst). Wird er innerhalb des Timeouts nicht erworben (Rueckgabewert {@code < 0}), wirft {@link
 * #acquireExclusive()} eine {@link IllegalStateException}; der Abgleich stellt das Signal dann neu
 * zu, am Zustelllimit wird es als {@code DEAD} quittiert.
 */
@Component
public class CorporateGroupGraphLock {

  private static final Logger log = LoggerFactory.getLogger(CorporateGroupGraphLock.class);

  /** Name der Applock-Ressource: eine einzige fuer den gesamten Konzern-Graphen. */
  static final String RESOURCE = "TASK_KONZERN_GRAPH";

  /**
   * Der Rueckgabewert wird per SELECT gelesen. Das vorangestellte SELECT auf eine Tabelle oeffnet bei
   * {@code IMPLICIT_TRANSACTIONS} (JDBC mit autoCommit=false) die DB-Transaktion; {@code
   * sp_getapplock} mit {@code @LockOwner = 'Transaction'} liefert sonst als erste Anweisung der
   * Transaktion -999. Muster wie der Menue-Umhaengelock in application.
   */
  static final String APPLOCK_SQL =
      "DECLARE @r int, @anchor int;"
          + " SELECT @anchor = COUNT(*) FROM [dbo].[TASK_KONZERN_KANTE] WHERE 1 = 0;"
          + " EXEC @r = sp_getapplock @Resource = N'"
          + RESOURCE
          + "', @LockMode = 'Exclusive', @LockOwner = 'Transaction', @LockTimeout = ?;"
          + " SELECT @r;";

  private final JdbcTemplate jdbcTemplate;
  private final long timeoutMs;

  /**
   * Konstruktor-Injektion.
   *
   * @param jdbcTemplate bindet sich ueber die DataSource an die laufende Transaktion
   * @param timeoutMs Wartezeit auf den Lock in Millisekunden ({@code
   *     task-management.firm-relation.graph-lock-timeout-ms}, Vorgabe 10000)
   */
  public CorporateGroupGraphLock(
      final JdbcTemplate jdbcTemplate,
      @Value("${task-management.firm-relation.graph-lock-timeout-ms:10000}")
          final long timeoutMs) {
    this.jdbcTemplate = jdbcTemplate;
    this.timeoutMs = timeoutMs;
  }

  /**
   * Nimmt den exklusiven Lock bis zum Ende der laufenden Transaktion; ein erneuter Aufruf in
   * derselben Transaktion ist unschaedlich.
   *
   * @throws IllegalStateException ohne aktive Schreib-Transaktion oder wenn der Lock innerhalb des
   *     Timeouts nicht erworben wurde
   */
  public void acquireExclusive() {
    if (!TransactionSynchronizationManager.isActualTransactionActive()
        || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
      throw new IllegalStateException(
          "CorporateGroupGraphLock: der Graph-Lock braucht eine aktive Schreib-Transaktion.");
    }
    final Integer result = jdbcTemplate.queryForObject(APPLOCK_SQL, Integer.class, timeoutMs);
    if (result == null || result < 0) {
      log.warn(
          "Applock {} nicht erworben (sp_getapplock={}, Timeout {} ms): Zykluspruefung nicht"
              + " moeglich.",
          RESOURCE,
          result,
          timeoutMs);
      throw new IllegalStateException(
          "CorporateGroupGraphLock: Applock " + RESOURCE + " nicht erworben (" + result + ").");
    }
    log.debug("Applock {} erworben (sp_getapplock={}).", RESOURCE, result);
  }
}
