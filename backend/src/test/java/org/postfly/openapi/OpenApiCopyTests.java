package org.postfly.openapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postfly.IntegrationTest;
import org.postfly.TestAdmin;
import org.postfly.TestData;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.core.util.DefaultIndenter;
import tools.jackson.core.util.DefaultPrettyPrinter;
import tools.jackson.core.util.Separators;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Keeps the copy of the OpenAPI document that the web app's client is generated from the same as
 * the document that the application serves. The copy is in the repository, so that the web app can
 * be built without a running backend.
 *
 * <p>When the API changes, this test fails until the copy is written again:
 *
 * <pre>./mvnw test -Dtest=OpenApiCopyTests -Dpostfly.openapi.write=true</pre>
 *
 * <p>and after it the client, with {@code pnpm --filter web generate:api} at the root of the
 * repository.
 */
@IntegrationTest
class OpenApiCopyTests {

    /** Set to {@code true}, the test writes the copy instead of checking it. */
    static final String WRITE = "postfly.openapi.write";

    private static final Path WEB_APP = Path.of("..", "apps", "web");
    private static final Path COPY = WEB_APP.resolve(Path.of("lib", "api", "openapi.json"));

    private static final String HOW_TO_WRITE_IT =
            "apps/web/lib/api/openapi.json is not the document that the API serves. If the API is"
                    + " as it should be, write the copy again, in backend/:\n"
                    + "  ./mvnw test -Dtest=OpenApiCopyTests -Dpostfly.openapi.write=true\n"
                    + "and then the client that is generated from it, at the root:\n"
                    + "  pnpm --filter web generate:api\n";

    private static final DefaultIndenter TWO_SPACES = new DefaultIndenter("  ", "\n");

    /**
     * Writes JSON the way most tools write it, so that a tool which formats the copy leaves it as
     * it is: two spaces, every entry of a list on a line of its own, no space before a colon.
     */
    private static final DefaultPrettyPrinter LAYOUT =
            new DefaultPrettyPrinter(
                            Separators.createDefaultInstance()
                                    .withObjectNameValueSpacing(Separators.Spacing.AFTER)
                                    .withObjectEmptySeparator("")
                                    .withArrayEmptySeparator(""))
                    .withObjectIndenter(TWO_SPACES)
                    .withArrayIndenter(TWO_SPACES);

    private final JsonMapper json = JsonMapper.builder().build();

    @Autowired private MockMvcTester mvc;

    @Autowired private TestData data;

    private Cookie session;

    @BeforeEach
    void setUpTheInstance() {
        // The web app is there in a checkout of the repository, which is where the tests run.
        assumeTrue(Files.isDirectory(WEB_APP), "apps/web is not next to the backend folder");
        data.deleteEverything();
        session = TestAdmin.setUp(mvc);
    }

    @AfterEach
    void cleanUp() {
        data.deleteEverything();
    }

    @Test
    void copyForTheWebAppIsTheDocumentThatTheApiServes() throws IOException {
        JsonNode served = ServedDocument.read(mvc, session);
        if (Boolean.getBoolean(WRITE)) {
            Files.createDirectories(COPY.getParent());
            Files.writeString(COPY, textOf(served));
        }

        assertThat(COPY).as(HOW_TO_WRITE_IT).exists();
        // Git can hand the file out with the line ends of the machine.
        String copy = Files.readString(COPY).replace("\r\n", "\n");
        assertThat(json.readTree(copy)).as(HOW_TO_WRITE_IT).isEqualTo(served);
        assertThat(copy)
                .as("the copy is written the way this test writes it. " + HOW_TO_WRITE_IT)
                .isEqualTo(textOf(served));
    }

    /** The document as the copy has it, with a line end after the last line. */
    private String textOf(JsonNode document) {
        return json.writer().with(LAYOUT).writeValueAsString(document) + "\n";
    }
}
