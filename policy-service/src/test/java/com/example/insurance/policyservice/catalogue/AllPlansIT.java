package com.example.insurance.policyservice.catalogue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.example.insurance.policyservice.AbstractPolicyIT;
import com.example.insurance.policyservice.support.TestTokens;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.StringNode;

/**
 * Every insurer's plans in one public list. Other tests add insurers to the same database, so these
 * look only at their own.
 */
class AllPlansIT extends AbstractPolicyIT {

  private static final String ACACIA = "acacia-standard.v1.json";

  @Autowired private JdbcTemplate jdbc;

  @Test
  void plansOfSeveralInsurersComeInOneListWithTheirOwnIdentity() throws Exception {
    String first = uniqueCode("ALL");
    String second = uniqueCode("ALL");
    UUID firstInsurer = createInsurer(first);
    UUID secondInsurer = createInsurer(second);
    // The same plan code at two insurers is two different plans.
    UUID ofFirst = publishedPlan(firstInsurer, planJson(ACACIA, first, plan("SAME", "Same")));
    UUID ofSecond = publishedPlan(secondInsurer, planJson(ACACIA, second, plan("SAME", "Same")));

    List<Map<String, Object>> listed = everyPlan(100);

    assertThat(of(listed, first))
        .singleElement()
        .satisfies(plan -> assertThat(plan).containsEntry("id", ofFirst.toString()));
    assertThat(of(listed, second))
        .singleElement()
        .satisfies(plan -> assertThat(plan).containsEntry("id", ofSecond.toString()));
    // Each entry is exactly what the insurer's own list says.
    for (String code : List.of(first, second)) {
      MvcResult own = anonymousGet("/api/v1/insurers/" + code + "/plans");
      assertThat(of(listed, code)).isEqualTo(read(own, "$.content"));
    }
  }

  @Test
  void draftRetiredEndedAndFuturePlansStayHidden() throws Exception {
    String code = uniqueCode("ALL");
    UUID insurer = createInsurer(code);
    UUID onSale = publishedPlan(insurer, planJson(ACACIA, code, plan("ON-SALE", "On sale")));
    importDraft(insurer, planJson(ACACIA, code, plan("DRAFT", "Draft")));
    UUID retired = publishedPlan(insurer, planJson(ACACIA, code, plan("RETIRED", "Retired")));
    planAction(TestTokens.platformAdmin(), retired, "retire");
    publishedPlan(
        insurer,
        planJson(ACACIA, code, plan("ENDED", "Ended").andThen(sale("2020-01-01", "2021-12-31"))));
    publishedPlan(
        insurer,
        planJson(ACACIA, code, plan("FUTURE", "Future").andThen(sale("2099-01-01", null))));

    assertThat(of(everyPlan(100), code))
        .extracting(plan -> plan.get("id"))
        .containsExactly(onSale.toString());
  }

  @Test
  void aSuspendedInsurersPlansAreHidden() throws Exception {
    String code = uniqueCode("ALL");
    UUID insurer = createInsurer(code);
    publishedPlan(insurer, planJson(ACACIA, code));
    assertThat(of(everyPlan(100), code)).hasSize(1);

    // No endpoint suspends an insurer yet.
    jdbc.update("UPDATE insurers SET status = 'SUSPENDED' WHERE id = ?", insurer);

    assertThat(of(everyPlan(100), code)).isEmpty();
  }

  @Test
  void smallPagesHoldTheSamePlansInTheSameOrderAsOneBigPage() throws Exception {
    String code = uniqueCode("ALL");
    UUID insurer = createInsurer(code);
    // Equal names, so only the id can keep the order stable from page to page.
    publishedPlan(insurer, planJson(ACACIA, code, plan("TWIN-1", "Twin")));
    publishedPlan(insurer, planJson(ACACIA, code, plan("TWIN-2", "Twin")));
    publishedPlan(insurer, planJson(ACACIA, code, plan("FIRST", "A first plan")));

    List<Map<String, Object>> big = everyPlan(100);

    assertThat(everyPlan(2)).isEqualTo(big);
    assertThat(big).extracting(plan -> plan.get("id")).doesNotHaveDuplicates();
    assertThat(of(big, code))
        .extracting(plan -> plan.get("name"))
        .containsExactly("A first plan", "Twin", "Twin");
  }

  @Test
  void aPagePastTheEndIsEmptyAndPagingIsBounded() throws Exception {
    MvcResult past = anonymousGet("/api/v1/plans?page=100000");
    assertThat(past.getResponse().getStatus()).isEqualTo(200);
    assertThat((List<?>) read(past, "$.content")).isEmpty();
    assertThat((Integer) read(past, "$.size")).isEqualTo(20);

    for (String query : List.of("?page=-1", "?size=0", "?size=101")) {
      MvcResult refused = anonymousGet("/api/v1/plans" + query);
      assertThat(refused.getResponse().getStatus()).as(query).isEqualTo(400);
      assertThat((String) read(refused, "$.code")).as(query).isEqualTo("VALIDATION_FAILED");
    }
  }

  /** Reads every page without a token, in order. */
  private List<Map<String, Object>> everyPlan(int size) throws Exception {
    List<Map<String, Object>> plans = new ArrayList<>();
    int pages = 1;
    for (int page = 0; page < pages; page++) {
      MvcResult result = anonymousGet("/api/v1/plans?size=" + size + "&page=" + page);
      assertThat(result.getResponse().getStatus()).isEqualTo(200);
      List<Map<String, Object>> content = read(result, "$.content");
      plans.addAll(content);
      pages = read(result, "$.totalPages");
      assertThat((Integer) read(result, "$.totalElements")).isGreaterThanOrEqualTo(plans.size());
    }
    return plans;
  }

  private static List<Map<String, Object>> of(List<Map<String, Object>> plans, String insurer) {
    return plans.stream().filter(plan -> insurer.equals(plan.get("insurerCode"))).toList();
  }

  private MvcResult anonymousGet(String path) throws Exception {
    return mockMvc.perform(get(path)).andReturn();
  }

  private static Consumer<JsonNode> plan(String code, String name) {
    return document -> ((ObjectNode) document.get("plan")).put("code", code).put("name", name);
  }

  private static Consumer<JsonNode> sale(String from, String to) {
    return document -> {
      ObjectNode sale = (ObjectNode) document.at("/plan/sale");
      sale.set("from", StringNode.valueOf(from));
      sale.set("to", StringNode.valueOf(to));
    };
  }
}
