package io.reconcile;

import static org.junit.Assert.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.engine.executor.BuiltinRules;
import io.reconcile.engine.model.ValidationContext;
import org.junit.Test;

public class BuiltinRulesTest {
  CheckResult check(String type, String params, String value) {
    ValidationTask t = new ValidationTask();
    EvidenceEvent e = new EvidenceEvent();
    e.result = Json.read(value, JsonNode.class);
    t.results.put("CANDIDATE", e);
    CheckSpec c = new CheckSpec();
    c.checkId = "check";
    c.ruleType = type;
    c.params = Json.read(params, JsonNode.class);
    return new BuiltinRules().validate(new ValidationContext(t, c, null));
  }

  @Test
  public void decimalToleranceUsesDecimalArithmetic() {
    assertEquals(
        CheckStatus.PASS,
        check(
                "TOLERANCE",
                "{\"actualPath\":\"/results/CANDIDATE/result/amount\",\"expected\":0.3,\"tolerance\":0.01}",
                "{\"amount\":0.31}")
            .status);
  }

  @Test
  public void noStringNumberCoercion() {
    assertEquals(
        CheckStatus.UNCOMPARABLE,
        check(
                "EQ",
                "{\"actualPath\":\"/results/CANDIDATE/result/count\",\"expected\":3}",
                "{\"count\":\"3\"}")
            .status);
  }

  @Test
  public void missingIsNotZero() {
    assertEquals(
        CheckStatus.UNCOMPARABLE,
        check("EQ", "{\"actualPath\":\"/results/CANDIDATE/result/count\",\"expected\":0}", "{}")
            .status);
  }

  @Test
  public void duplicatesAreNotCollapsed() {
    assertEquals(
        CheckStatus.FAIL,
        check(
                "UNIQUE",
                "{\"actualPath\":\"/results/CANDIDATE/result/orders\",\"itemPath\":\"/id\"}",
                "{\"orders\":[{\"id\":1},{\"id\":1}]}")
            .status);
  }

  @Test
  public void orderedArrayEquality() {
    assertEquals(
        CheckStatus.FAIL,
        check(
                "EQ",
                "{\"actualPath\":\"/results/CANDIDATE/result/orders\",\"expected\":[2,1]}",
                "{\"orders\":[1,2]}")
            .status);
  }

  @Test
  public void conditionNotApplicableIsSkip() {
    assertEquals(
        CheckStatus.SKIP,
        check(
                "WHEN",
                "{\"condition\":{\"type\":\"EQ\",\"params\":{\"actualPath\":\"/results/CANDIDATE/result/exempt\",\"expected\":false}},\"assertion\":{\"type\":\"IN\",\"params\":{\"actualPath\":\"/results/CANDIDATE/result/decision\",\"expected\":[\"REJECT\"]}}}",
                "{\"exempt\":true,\"decision\":\"PASS\"}")
            .status);
  }
}
