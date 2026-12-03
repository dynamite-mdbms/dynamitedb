package dynamitedb.ccm.driver;

import dynamitedb.ccm.ConcurrencyManagerImpl;
import dynamitedb.ccm.lifecycle.TransactionRegistry;
import dynamitedb.ccm.protocol.LockManager;
import dynamitedb.ccm.protocol.Strict2PLProtocol;
import dynamitedb.ccm.recovery.MaintenanceController;
import dynamitedb.ccm.recovery.TransactionRecoveryBridge;
import dynamitedb.ccm.timestamp.StrictWriteIntentTable;
import dynamitedb.ccm.timestamp.TimestampOrderingProtocol;
import dynamitedb.ccm.timestamp.TimestampRegistry;
import dynamitedb.contracts.api.TransactionWal;
import dynamitedb.contracts.recovery.ChangeRecord;
import dynamitedb.contracts.recovery.LogSequenceNumber;
import dynamitedb.contracts.recovery.RecoveryHighWater;
import dynamitedb.contracts.storage.ImmutableBytes;
import dynamitedb.contracts.storage.PreparedWrite;
import dynamitedb.contracts.storage.RecordId;
import dynamitedb.contracts.storage.RecordImage;
import dynamitedb.contracts.storage.WriteReservationId;
import dynamitedb.contracts.transaction.AccessMode;
import dynamitedb.contracts.transaction.AccessRequest;
import dynamitedb.contracts.transaction.AccessState;
import dynamitedb.contracts.transaction.ProtocolType;
import dynamitedb.contracts.transaction.ResourceId;
import dynamitedb.contracts.transaction.TransactionId;
import dynamitedb.contracts.transaction.TransactionStatus;
import dynamitedb.contracts.transaction.WaitToken;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Executable, in-memory CCM scenarios. */
public final class CcmScenarioDemo {
  private static final ResourceId A = ResourceId.table(1);
  private static final ResourceId B = ResourceId.table(2);
  private static final ResourceId X = ResourceId.table(3);

  private CcmScenarioDemo() {}

  public static void main(String[] args) {
    if (args.length != 1 || !List.of("1", "2", "3", "4").contains(args[0])) {
      System.err.println("Usage: CcmScenarioDemo <1|2|3|4>");
      System.exit(2);
    }
    try {
      runScenario(Integer.parseInt(args[0]));
    } catch (RuntimeException failure) {
      System.err.println("GAGAL: " + failure.getMessage());
      System.exit(1);
    }
  }

  public static void runScenario(int scenario) {
    if (scenario < 1 || scenario > 4) {
      throw new IllegalArgumentException("Nomor skenario harus 1 sampai 4");
    }
    System.out.println("=== Skenario " + scenario + " ===");
    switch (scenario) {
      case 1 -> scenarioOne();
      case 2 -> scenarioTwo();
      case 3 -> scenarioThree();
      case 4 -> scenarioFour();
      default -> throw new IllegalStateException("Unreachable scenario");
    }
    System.out.println("BERHASIL: skenario " + scenario);
  }

  private static void scenarioOne() {
    for (ProtocolType type : List.of(ProtocolType.STRICT_2PL, ProtocolType.STRICT_TIMESTAMP)) {
      Harness h = new Harness(type);
      TransactionId tx = h.ccm.begin();
      System.out.println(type + ": BEGIN " + name(tx) + " timestamp=" + h.timestamp(tx));
      System.out.println(name(tx) + " READ A");
      granted(h, tx, A, AccessMode.READ);
      System.out.println(name(tx) + " READ A GRANTED");
      System.out.println(name(tx) + " WRITE B");
      granted(h, tx, B, AccessMode.WRITE);
      System.out.println(name(tx) + " WRITE B GRANTED");
      RecordImage before = new RecordImage(true, ImmutableBytes.copyOf(new byte[] {1}));
      RecordImage after = new RecordImage(true, ImmutableBytes.copyOf(new byte[] {2}));
      h.ccm.recordChange(
          tx,
          new PreparedWrite(
              tx,
              "demo",
              new RecordId(2, 0, 0, 0),
              before,
              after,
              new WriteReservationId(UUID.randomUUID())));
      System.out.println("FRM CHANGE recorded: " + describe(h.changes.get(0)));
      System.out.println(name(tx) + " COMMIT");
      h.ccm.commit(tx);
      check(h.ccm.status(tx) == TransactionStatus.COMMITTED, "T1 harus COMMITTED");
      check(h.events.equals(List.of("BEGIN", "CHANGE", "COMMIT")), "Urutan FRM salah: " + h.events);
      ChangeRecord change = h.changes.get(0);
      check(
          change.tx().equals(tx)
              && change.table().equals("demo")
              && change.rid().equals(new RecordId(2, 0, 0, 0))
              && change.before().equals(before)
              && change.after().equals(after),
          "ChangeRecord salah: " + change);
      check(
          h.begins.equals(List.of(tx)) && h.commits.equals(List.of(tx)),
          "Identitas BEGIN/COMMIT salah");
      System.out.println("FRM: " + String.join(" -> ", h.events));
      System.out.println(name(tx) + " COMMITTED");
    }
  }

  private static void scenarioTwo() {
    Harness h = new Harness(ProtocolType.STRICT_2PL);
    TransactionId one = h.ccm.begin();
    TransactionId two = h.ccm.begin();
    System.out.println("BEGIN " + name(one) + "; BEGIN " + name(two));
    granted(h, one, A, AccessMode.READ);
    System.out.println(name(one) + " READ A GRANTED");
    var queued = h.ccm.requestAccess(new AccessRequest(two, A, AccessMode.WRITE));
    check(queued.state() == AccessState.WAITING, "T2 harus WAITING");
    System.out.println(name(two) + " WRITE A WAITING; status=" + h.ccm.status(two));
    check(h.ccm.status(two) == TransactionStatus.ACTIVE, "T2 harus tetap ACTIVE");
    h.ccm.commit(one);
    System.out.println(name(one) + " COMMIT");
    AccessState resumed = boundedAwait(h, queued.ticket().orElseThrow()).state();
    check(resumed == AccessState.GRANTED, "T2 harus GRANTED");
    System.out.println(name(two) + " WRITE A GRANTED (resumed)");
    h.ccm.commit(two);
    System.out.println(name(two) + " COMMIT");
    check(
        h.ccm.status(one) == TransactionStatus.COMMITTED
            && h.ccm.status(two) == TransactionStatus.COMMITTED,
        "Kedua transaksi harus COMMITTED");
    System.out.println(
        "T1 READ A GRANTED; T2 WRITE A WAITING -> GRANTED (ACTIVE saat menunggu); keduanya COMMITTED");
  }

  private static void scenarioThree() {
    Harness h = new Harness(ProtocolType.STRICT_2PL);
    TransactionId one = h.ccm.begin();
    TransactionId two = h.ccm.begin();
    System.out.println("BEGIN " + name(one) + "; BEGIN " + name(two));
    granted(h, one, A, AccessMode.WRITE);
    System.out.println(name(one) + " WRITE A GRANTED");
    granted(h, two, B, AccessMode.WRITE);
    System.out.println(name(two) + " WRITE B GRANTED");
    System.out.println(name(one) + " WRITE B");
    var waiting = h.ccm.requestAccess(new AccessRequest(one, B, AccessMode.WRITE));
    check(waiting.state() == AccessState.WAITING, "T1 harus WAITING");
    System.out.println(name(one) + " WRITE B WAITING");
    System.out.println(name(two) + " WRITE A (menutup deadlock cycle)");
    h.ccm.requestAccess(new AccessRequest(two, A, AccessMode.WRITE));
    check(h.ccm.status(two) == TransactionStatus.ABORTED, "T2 (youngest) harus ABORTED");
    check(h.rollbacks.contains(two), "Rollback T2 harus dijalankan");
    System.out.println(name(two) + " ABORTED; rollback=" + h.rollbacks.contains(two));
    check(
        boundedAwait(h, waiting.ticket().orElseThrow()).state() == AccessState.GRANTED,
        "T1 harus GRANTED");
    System.out.println(name(one) + " resumed GRANTED");
    h.ccm.commit(one);
    check(h.ccm.status(one) == TransactionStatus.COMMITTED, "T1 harus COMMITTED");
    System.out.println(name(one) + " COMMIT");
    System.out.println(
        "Deadlock: victim " + name(two) + " ABORTED; " + name(one) + " GRANTED then COMMITTED");
  }

  private static void scenarioFour() {
    Harness h = new Harness(ProtocolType.STRICT_TIMESTAMP);
    TransactionId one = h.ccm.begin();
    TransactionId two = h.ccm.begin();
    System.out.println("BEGIN " + name(one) + " timestamp=" + h.timestamp(one));
    System.out.println("BEGIN " + name(two) + " timestamp=" + h.timestamp(two));
    long timestampOne = h.timestamp(one);
    long timestampTwo = h.timestamp(two);
    check(timestampOne < timestampTwo, "T1 harus lebih tua dari T2");
    System.out.println(name(two) + " WRITE X");
    granted(h, two, X, AccessMode.WRITE);
    System.out.println(name(two) + " WRITE X GRANTED");
    System.out.println(name(one) + " READ X");
    var rejected = h.ccm.requestAccess(new AccessRequest(one, X, AccessMode.READ));
    check(rejected.state() == AccessState.ABORTED, "T1 read harus ditolak");
    check(
        h.ccm.status(one) == TransactionStatus.ABORTED && h.rollbacks.contains(one),
        "T1 harus rollback/ABORTED");
    System.out.println(name(one) + " ABORTED; rollback=" + h.rollbacks.contains(one));
    h.ccm.commit(two);
    check(h.ccm.status(two) == TransactionStatus.COMMITTED, "T2 harus COMMITTED");
    System.out.println(name(two) + " COMMIT; status=" + h.ccm.status(two));
    TransactionId three = h.ccm.begin();
    System.out.println("BEGIN " + name(three) + " timestamp=" + h.timestamp(three));
    long timestampThree = h.timestamp(three);
    check(
        !three.equals(one) && timestampTwo < timestampThree,
        "T3 harus baru dengan timestamp terbaru");
    System.out.println("timestamp(T1) < timestamp(T2) < timestamp(T3)");
    System.out.println(name(three) + " READ X");
    granted(h, three, X, AccessMode.READ);
    System.out.println(name(three) + " READ X GRANTED");
    h.ccm.commit(three);
    System.out.println(name(three) + " COMMIT");
    check(
        h.ccm.status(one) == TransactionStatus.ABORTED
            && h.ccm.status(three) == TransactionStatus.COMMITTED,
        "Restart T3 harus sukses tanpa menghidupkan T1 lama");
  }

  private static void granted(Harness h, TransactionId tx, ResourceId resource, AccessMode mode) {
    check(
        h.ccm.requestAccess(new AccessRequest(tx, resource, mode)).state() == AccessState.GRANTED,
        "Akses " + mode + " harus GRANTED");
  }

  private static dynamitedb.contracts.transaction.AccessDecision boundedAwait(
      Harness h, WaitToken ticket) {
    FutureTask<dynamitedb.contracts.transaction.AccessDecision> task =
        new FutureTask<>(() -> h.ccm.awaitAccess(ticket));
    Thread thread = new Thread(task, "ccm-demo-wait");
    thread.setDaemon(true);
    thread.start();
    try {
      return task.get(5, TimeUnit.SECONDS);
    } catch (TimeoutException | InterruptedException | ExecutionException failure) {
      task.cancel(true);
      if (failure instanceof InterruptedException) {
        Thread.currentThread().interrupt();
      }
      throw new IllegalStateException("Menunggu tiket CCM gagal/timeout", failure);
    }
  }

  private static void check(boolean condition, String message) {
    if (!condition) {
      throw new IllegalStateException(message);
    }
  }

  private static String name(TransactionId tx) {
    return "T" + tx.value();
  }

  private static String describe(ChangeRecord change) {
    return "tx="
        + change.tx()
        + ", table="
        + change.table()
        + ", record="
        + change.rid()
        + ", before="
        + java.util.Arrays.toString(change.before().encoded().copy())
        + ", after="
        + java.util.Arrays.toString(change.after().encoded().copy());
  }

  private static final class Harness {
    final List<String> events = new ArrayList<>();
    final List<ChangeRecord> changes = new ArrayList<>();
    final List<TransactionId> rollbacks = new ArrayList<>();
    final List<TransactionId> begins = new ArrayList<>();
    final List<TransactionId> commits = new ArrayList<>();
    final Map<TransactionId, Long> timestamps = new HashMap<>();
    final TransactionRegistry registry = new TransactionRegistry();
    final ConcurrencyManagerImpl ccm;

    Harness(ProtocolType type) {
      TransactionWal wal =
          new TransactionWal() {
            @Override
            public void begin(TransactionId tx, long timestamp) {
              begins.add(tx);
              timestamps.put(tx, timestamp);
              events.add("BEGIN");
            }

            @Override
            public LogSequenceNumber appendChange(ChangeRecord change) {
              events.add("CHANGE");
              changes.add(change);
              return new LogSequenceNumber(events.size());
            }

            @Override
            public void commitDurably(TransactionId tx) {
              commits.add(tx);
              events.add("COMMIT");
            }
          };
      var locks = new LockManager();
      var protocols =
          Map.of(
              ProtocolType.STRICT_2PL,
              new Strict2PLProtocol(locks),
              ProtocolType.STRICT_TIMESTAMP,
              new TimestampOrderingProtocol(
                  new TimestampRegistry(), new StrictWriteIntentTable(), registry));
      ccm =
          new ConcurrencyManagerImpl(
              registry,
              protocols,
              type,
              new TransactionRecoveryBridge(wal, rollbacks::add),
              new MaintenanceController(registry),
              ignored -> {});
      ccm.initializeRecoveredState(
          new RecoveryHighWater(
              new LogSequenceNumber(0), new TransactionId(0), 0, Optional.empty()));
    }

    long timestamp(TransactionId tx) {
      return timestamps.get(tx);
    }
  }
}
