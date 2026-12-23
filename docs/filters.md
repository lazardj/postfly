---
title: Filters
description: Filter rules decide which events of a source a connection sends to its destination, by
  what is in the body or in a header.
---

# Filters

A connection sends the events of a source to a destination. With filter rules, it sends only
the events that match.

Filter rules are a JSON list. An event matches when **every** rule in the list matches. A
connection without rules, or with an empty list, matches every event.

```json
[
  {"path": "$.type", "op": "eq", "value": "invoice.paid"},
  {"path": "$.data.object.amount", "op": "gte", "value": 1000},
  {"header": "X-GitHub-Event", "op": "in", "value": ["push", "release"]}
]
```

On the page of a connection in the web UI, each rule is a row of fields: where it looks, the
condition, the type of the value and the value. A rule that the fields cannot show, such as
`in` with a list of texts and numbers, is shown as JSON and kept as it is.

## A rule

| Field | Meaning |
|---|---|
| `path` | Where to look in the JSON body. |
| `header` | The name of the request header to look at. |
| `op` | The operator: how to compare. |
| `value` | What to compare with. `exists` works without it. |

A rule has either `path` or `header`, never both. It has no other fields.

A connection can have up to 100 rules. Written as JSON, the list can have up to 65536 bytes.
The rules cannot have a NUL character, which JSON writes as `\u0000`: PostgreSQL does not store
it.

## Looking at the body: `path`

A path starts with `$`, which stands for the whole body, and names the way to one value.

| Path | Selects |
|---|---|
| `$.type` | The property `type`. |
| `$.data.object.amount` | A property inside other objects. |
| `$['content-type']`, `$["a.b"]` | A property whose name has other characters, such as a dot or a space. |
| `$.items[0]` | The first entry of a list. |
| `$.items[-1]` | The last entry of a list. |
| `$.items[0].sku` | A property of the first entry. |
| `$` | The whole body. |

A name after a dot can have letters, digits, `_` and `-`, and does not start with a digit.
Write any other name in brackets and quotes.

Paths are written in JSONPath, but only the part of it that leads to a single value. These are
not supported, because they can select several values: wildcards (`*`), recursive descent
(`..`), filter expressions (`?()`), slices (`[0:2]`) and lists of names or positions
(`[0,1]`). Functions such as `length()` are not supported either.

**If the body is not valid JSON, no rule with a `path` matches.** That holds for every
operator, also for `neq` and for `exists` with `false`.

## Looking at a header: `header`

- The case of the name does not matter: `x-github-event` finds `X-GitHub-Event`.
- The value of a header is text.
- When a header is sent several times, its first value counts.

## Operators

| `op` | `value` | The rule matches when |
|---|---|---|
| `eq` | text, a number, `true`, `false` or `null` | There is a value and it equals `value`. |
| `neq` | the same | `eq` would not match. That includes the case that there is no value. |
| `in` | a list with at least one entry | There is a value and it equals one of the entries. |
| `contains` | text, a number, `true`, `false` or `null` | The value is text and `value` is a part of it, or the value is a list and `value` is one of its entries. |
| `exists` | `true` or `false`; `true` if left out | With `true`: there is a value, even if it is `null`. With `false`: there is none. |
| `gt`, `gte`, `lt`, `lte` | a number | The value is a number and is greater than, at least, less than, or at most `value`. |

For a rule about a header, `value` must be text for `eq`, `neq` and `contains`, and a list of
texts for `in`.

### How values are compared

- **Types matter.** The number `1000` never equals the text `"1000"`, and `true` never equals
  `"true"`.
- **Numbers are compared by their value.** `1000`, `1000.0` and `1e3` are equal.
- **Text is compared exactly.** `Push` does not equal `push`.
- **`null` is a value.** `{"path": "$.note", "op": "eq", "value": null}` matches the body
  `{"note": null}`, but not `{}`, where there is no `note` at all.
- **Objects and lists equal nothing.** Use `contains` for a list, or a longer path that leads
  to a value inside.
- **`gt`, `gte`, `lt` and `lte` need numbers.** In the body, only a JSON number counts:
  `"1000"` in quotes is text and never matches. A header is always text, so there the text is
  read as a number. If it is not written as a number, the rule does not match.

### When there is no value

The path leads nowhere, or the request does not have the header:

| `op` | Matches |
|---|---|
| `eq`, `in`, `contains`, `gt`, `gte`, `lt`, `lte` | no |
| `neq` | yes |
| `exists` with `true` | no |
| `exists` with `false` | yes |

A position outside a list counts as no value: `$.items[5]` for a list of two entries.

## Events that do not match

Postfly checks an event against the rules once, when it receives the event. For each enabled
connection of the source it stores one delivery:

- The event matches: the delivery is sent to the destination.
- The event does not match: the delivery is stored with the state `FILTERED`. That state is
  final. Nothing is sent to the destination, and nothing is retried.

A filtered delivery is kept so that you can see what happened: the event arrived, and this
connection did not pass it on. The event itself is always stored, whatever the rules say.

The rules that count are those of the moment the event arrives. Changing the rules of a
connection does not change the deliveries of events that were received before.

A disabled connection gets no delivery at all, filtered or not.

## When a rule is wrong

Rules are checked when a connection is saved. A list that cannot be used is refused, and the
message names the rule and the problem:

```text
Rule 2: "op" must be one of eq, neq, in, contains, exists, gt, gte, lt, lte.
```

## Examples

Pushes to the main branch of a GitHub repository:

```json
[
  {"header": "X-GitHub-Event", "op": "eq", "value": "push"},
  {"path": "$.ref", "op": "eq", "value": "refs/heads/main"}
]
```

Stripe payments of at least 10.00, in an amount given in cents:

```json
[
  {"path": "$.type", "op": "eq", "value": "payment_intent.succeeded"},
  {"path": "$.data.object.amount", "op": "gte", "value": 1000}
]
```

Every GitHub event except the ping that GitHub sends when a webhook is created:

```json
[{"header": "X-GitHub-Event", "op": "neq", "value": "ping"}]
```

Orders that carry the tag `wholesale` and have a customer:

```json
[
  {"path": "$.tags", "op": "contains", "value": "wholesale"},
  {"path": "$.customer.id", "op": "exists"}
]
```
