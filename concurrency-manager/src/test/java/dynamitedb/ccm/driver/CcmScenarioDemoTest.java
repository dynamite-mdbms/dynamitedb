package dynamitedb.ccm.driver;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class CcmScenarioDemoTest {
  @Test
  void scenarioOneRecordsTheWriteAndCommitsOnBothProtocols() {
    String result = run(1);
    assertTrue(result.contains("STRICT_2PL") && result.contains("STRICT_TIMESTAMP"), result);
    assertTrue(result.contains("BEGIN -> CHANGE -> COMMIT"), result);
    assertTrue(
        result.contains("table=demo") && result.contains("record=RecordId[tableId=2"), result);
    assertTrue(result.contains("before=[1], after=[2]"), result);
    assertTrue(
        result.contains("T1 READ A")
            && result.contains("T1 WRITE B")
            && result.contains("T1 COMMITTED"),
        result);
  }

  @Test
  void scenarioTwoResumesWaitingWriterAfterOwnerCommit() {
    String result = run(2);
    assertTrue(
        result.contains("T1 READ A GRANTED") && result.contains("T2 WRITE A WAITING"), result);
    assertTrue(result.contains("T1 COMMIT") && result.contains("T2 WRITE A GRANTED"), result);
    assertTrue(result.contains("T2 COMMIT") && result.contains("WAITING -> GRANTED"), result);
  }

  @Test
  void scenarioThreeAbortsYoungestAndResumesSurvivor() {
    String result = run(3);
    assertTrue(
        result.contains("victim T2 ABORTED") && result.contains("T1 WRITE B WAITING"), result);
    assertTrue(result.contains("T2 WRITE A") && result.contains("T1 resumed GRANTED"), result);
    assertTrue(result.contains("T1 COMMIT"), result);
  }

  @Test
  void scenarioFourUsesIncreasingTimestampsAndFreshRestart() {
    String result = run(4);
    assertTrue(result.contains("T1 READ X") && result.contains("T1 ABORTED"), result);
    assertTrue(result.contains("T2 COMMIT") && result.contains("T3"), result);
    assertTrue(result.contains("T3 READ X GRANTED") && result.contains("T3 COMMIT"), result);
    assertTrue(result.contains("timestamp(T1) < timestamp(T2) < timestamp(T3)"), result);
  }

  @Test
  void rejectsUnknownScenario() {
    assertThrows(IllegalArgumentException.class, () -> CcmScenarioDemo.runScenario(5));
  }

  private static String run(int scenario) {
    var output = new ByteArrayOutputStream();
    PrintStream previous = System.out;
    try (var capture = new PrintStream(output, true, StandardCharsets.UTF_8)) {
      System.setOut(capture);
      CcmScenarioDemo.runScenario(scenario);
    } finally {
      System.setOut(previous);
    }
    String result = output.toString(StandardCharsets.UTF_8);
    assertTrue(result.contains("Skenario " + scenario) && result.contains("BERHASIL"), result);
    return result;
  }
}
