package org.postfly.connections.filter;

import io.swagger.v3.oas.models.media.Schema;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.postfly.openapi.ApiSchema;
import tools.jackson.databind.JsonNode;

/**
 * The filter rules of a connection: the conditions a webhook must meet to be delivered through it.
 * A webhook matches when every rule matches. No rules match every webhook.
 *
 * <p>The JSON form is a list of rules. A rule looks at a value in the JSON body ({@code path}) or
 * at a header ({@code header}), and compares it with an operator ({@code op}) and a value:
 *
 * <pre>{@code
 * [
 *   {"path": "$.type", "op": "eq", "value": "invoice.paid"},
 *   {"path": "$.data.object.amount", "op": "gte", "value": 1000},
 *   {"header": "X-GitHub-Event", "op": "in", "value": ["push", "release"]}
 * ]
 * }</pre>
 *
 * <p>{@code docs/filters.md} describes every operator.
 */
public final class FilterRules {

    private static final FilterRules MATCH_ALL = new FilterRules(List.of());

    private final List<FilterRule> rules;

    private FilterRules(List<FilterRule> rules) {
        this.rules = rules;
    }

    /**
     * One rule, for the OpenAPI document. It says which fields a rule has. That a rule has either
     * {@code path} or {@code header}, and which value goes with which operator, is checked when the
     * rules are read ({@link #parse}).
     */
    public static Schema<?> ruleSchema() {
        return ApiSchema.fields()
                .optional(FilterRule.PATH, ApiSchema.text())
                .optional(FilterRule.HEADER, ApiSchema.text())
                .required(
                        FilterRule.OP,
                        ApiSchema.oneOf(
                                Arrays.stream(Operator.values()).map(Operator::jsonName).toList()))
                .optional(FilterRule.VALUE, ApiSchema.anything())
                .schema();
    }

    /** No rules: every webhook matches. */
    public static FilterRules matchAll() {
        return MATCH_ALL;
    }

    /**
     * Reads rules from their JSON form and checks that they can be used.
     *
     * @param json a JSON list of rules. {@code null}, JSON null and an empty list mean no rules.
     * @throws InvalidFilterRulesException if the rules cannot be used
     */
    public static FilterRules parse(JsonNode json) {
        if (json == null || json.isNull()) {
            return MATCH_ALL;
        }
        if (!json.isArray()) {
            throw new InvalidFilterRulesException("Filter rules must be a JSON list of rules.");
        }
        List<FilterRule> rules = new ArrayList<>();
        int number = 0;
        for (JsonNode rule : json) {
            number++;
            try {
                rules.add(FilterRule.parse(rule));
            } catch (IllegalArgumentException e) {
                throw new InvalidFilterRulesException(
                        "Rule " + number + ": " + e.getMessage() + ".");
            }
        }
        return rules.isEmpty() ? MATCH_ALL : new FilterRules(List.copyOf(rules));
    }

    /** Whether every rule matches the webhook. */
    public boolean matches(FilterSubject subject) {
        for (FilterRule rule : rules) {
            if (!rule.matches(subject)) {
                return false;
            }
        }
        return true;
    }

    /** Whether there are no rules. */
    public boolean isEmpty() {
        return rules.isEmpty();
    }

    public int size() {
        return rules.size();
    }
}
