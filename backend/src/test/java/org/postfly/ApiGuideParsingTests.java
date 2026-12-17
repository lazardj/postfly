package org.postfly;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;

import org.junit.jupiter.api.Test;

/** That the tests of the guide read the guide right: its tables, its sections, its examples. */
class ApiGuideParsingTests {

    private static final ApiGuide GUIDE =
            ApiGuide.of(
                    """
                    # The API

                    Text before the first section, with `GET /api/not-in-a-table` in it.

                    ## Getting in

                    | | A sign-in | An API key |
                    |---|---|---|
                    | It ends | After 30 days | When the key is revoked |

                    ```sh
                    # 1. A comment, which is no heading.
                    curl -s http://localhost:8080/api/auth/session
                    ```

                    | Request | What it does |
                    |---|---|
                    | `GET /api/auth/session` | Says who is signed in. |
                    | `POST /api/auth/login` | Signs in. |

                    ## Answers

                    | Status | Meaning |
                    |---|---|
                    | `200` | The answer has what was asked for. |

                    ## Errors

                    ```json
                    {"error": {"code": "invalid_input"}}
                    ```

                    | Status | Code | When |
                    |---|---|---|
                    | `400` | `invalid_input` | A value cannot be used. |
                    | `409` | `slug_taken` | Taken. `details.field` is `slug`. |

                    ## Sources

                    | Request | What it does |
                    |---|---|
                    | `GET /api/sources` | Lists the sources. |
                    | `POST /api/sources/{id}/rotate-secret` | Gives the source a new secret. |

                    ### The fields of a source

                    | Field | Default | Meaning |
                    |---|---|---|
                    | `name` | none, required | What the source is called. |
                    | `enabled` | `true` | See [Sources](#sources). |

                    - A point, with a block of its own:

                      ```json
                      {"enabled": false}
                      ```

                    A second table, which is not the one of the heading:

                    | Option | Default |
                    |---|---|
                    | `header` | none |

                    ### Verifiers

                    Text.
                    """);

    @Test
    void requestsAreTheOnesInTheFirstColumnOfATable() {
        assertThat(GUIDE.requests())
                .containsExactlyInAnyOrder(
                        "GET /api/auth/session",
                        "POST /api/auth/login",
                        "GET /api/sources",
                        "POST /api/sources/{id}/rotate-secret");
    }

    @Test
    void errorsAreTheRowsOfTheTableOfErrorsAndOfNoOtherTable() {
        assertThat(GUIDE.errors())
                .containsOnly(entry("invalid_input", 400), entry("slug_taken", 409));
    }

    @Test
    void errorIsHeldAgainstTheTable() {
        assertThat(GUIDE.problemWith(400, "invalid_input")).isNull();
        assertThat(GUIDE.problemWith(409, "slug_taken")).isNull();
        assertThat(GUIDE.problemWith(409, "invalid_input"))
                .contains("lists the error invalid_input with the status 400")
                .contains("answered 409");
        assertThat(GUIDE.problemWith(404, "not_found"))
                .contains("does not list the error not_found (404)");
    }

    @Test
    void tableIsTheFirstOneUnderItsHeadingWithItsSecondColumn() {
        assertThat(GUIDE.table("### The fields of a source"))
                .containsOnly(entry("name", "none, required"), entry("enabled", "`true`"));
    }

    @Test
    void meaningsAreTheLastColumn() {
        assertThat(GUIDE.meanings("### The fields of a source"))
                .containsOnly(
                        entry("name", "What the source is called."),
                        entry("enabled", "See [Sources](#sources)."));
        assertThat(GUIDE.meanings("## Errors").get("409"))
                .isEqualTo("Taken. `details.field` is `slug`.");
    }

    @Test
    void sectionEndsAtTheNextHeadingOfItsLevelOrAbove() {
        assertThat(GUIDE.section("## Sources"))
                .startsWith("## Sources\n")
                .contains("### The fields of a source")
                .endsWith("Text.\n");
        assertThat(GUIDE.section("### The fields of a source"))
                .contains("| `header` | none |")
                .doesNotContain("### Verifiers");
        assertThat(GUIDE.section("## Answers")).doesNotContain("## Errors");
    }

    /** A comment of a shell command starts like a heading, and is none. */
    @Test
    void lineOfACodeBlockThatStartsLikeAHeadingEndsNoSection() {
        assertThat(GUIDE.section("## Getting in"))
                .contains("# 1. A comment, which is no heading.")
                .contains("| `POST /api/auth/login` | Signs in. |")
                .doesNotContain("## Answers");
    }

    @Test
    void codeBlocksAreThoseOfTheirLanguageUnderTheHeading() {
        assertThat(GUIDE.codeBlocks("## Errors", "json"))
                .containsExactly("{\"error\": {\"code\": \"invalid_input\"}}\n");
        assertThat(GUIDE.codeBlocks("## Getting in", "sh")).hasSize(1);
        assertThat(GUIDE.codeBlocks("## Getting in", "json")).isEmpty();
        assertThat(GUIDE.codeBlocks("### The fields of a source", "json"))
                .as("a block inside a point, which is indented")
                .hasSize(1)
                .first()
                .asString()
                .contains("{\"enabled\": false}");
    }

    @Test
    void headingThatTheGuideDoesNotHaveIsAFailure() {
        assertThatThrownBy(() -> GUIDE.section("## Destinations"))
                .isInstanceOf(AssertionError.class)
                .hasMessage("docs/api.md has no heading: ## Destinations");
    }
}
