package org.postfly.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.DelegatingServletInputStream;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

class ApiBodyLimitFilterTests {

    private static final int MAX = 1024 * 1024;

    private final ApiBodyLimitFilter filter =
            new ApiBodyLimitFilter(
                    new ApiErrorResolver(new ApiErrorWriter(JsonMapper.builder().build())));

    @Test
    void limitIsOneMebibyte() {
        assertThat(ApiBodyLimitFilter.MAX_BYTES).isEqualTo(MAX);
        assertThat(ApiBodyLimitFilter.TOO_LARGE_MESSAGE).contains("1 MiB");
    }

    // A body that says how long it is

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 100, MAX - 1, MAX})
    void bodyUpToTheLimitGoesOnAsItCame(int length) throws Exception {
        MockHttpServletRequest request = post(new byte[length]);
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest())
                .as("the request itself, with nothing read")
                .isSameAs(request);
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @ParameterizedTest
    @ValueSource(longs = {MAX + 1L, 2L * MAX, 5_000_000_000L, Long.MAX_VALUE})
    void bodyThatSaysItIsLargerIsRefusedWithoutBeingRead(long length) throws Exception {
        AtomicLong read = new AtomicLong();
        MockHttpServletRequest request = ofLength(length, counting(endless(), read));
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).as("nothing behind the filter is reached").isNull();
        assertThat(read).hasValue(0);
        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(response.getContentType()).isEqualTo("application/json");
        assertThat(response.getContentAsString())
                .isEqualTo(
                        "{\"error\":{\"code\":\"body_too_large\",\"message\":\"The request body"
                                + " is too large. The API reads up to 1 MiB.\",\"details\":{}}}");
    }

    // A body that does not say how long it is

    @ParameterizedTest
    @ValueSource(ints = {1, 100, MAX - 1, MAX})
    void bodyOfUnknownLengthUpToTheLimitIsHandedOnAsItWasSent(int length) throws Exception {
        byte[] body = new byte[length];
        Arrays.fill(body, (byte) 'x');
        body[0] = '{';
        body[length - 1] = '}';
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(ofUnknownLength(body), new MockHttpServletResponse(), chain);

        assertThat(chain.getRequest().getInputStream().readAllBytes()).isEqualTo(body);
    }

    @ParameterizedTest
    @ValueSource(ints = {MAX + 1, MAX + 2, 3 * MAX})
    void bodyOfUnknownLengthOverTheLimitIsRefused(int length) throws Exception {
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(ofUnknownLength(new byte[length]), response, chain);

        assertThat(chain.getRequest()).isNull();
        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(response.getContentAsString()).contains("\"code\":\"body_too_large\"");
    }

    /** One byte more than may be is enough to know. The rest could be without end. */
    @Test
    void noMoreIsReadOfABodyThanItTakesToSeeThatItIsTooLarge() throws Exception {
        AtomicLong read = new AtomicLong();
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(ofLength(-1, counting(endless(), read)), response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(read).hasValue(MAX + 1L);
    }

    @Test
    void requestWithoutABodyGoesOn() throws Exception {
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(ofUnknownLength(new byte[0]), response, chain);

        ServletInputStream body = chain.getRequest().getInputStream();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(body.isFinished()).isTrue();
        assertThat(body.read()).isEqualTo(-1);
    }

    @Test
    void bodyThatWasReadCanBeReadByWhoeverComesNext() throws Exception {
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(ofUnknownLength(bytes("abcdef")), new MockHttpServletResponse(), chain);

        ServletInputStream body = chain.getRequest().getInputStream();
        byte[] firstThree = new byte[3];
        assertThat(body.isReady()).isTrue();
        assertThat(body.isFinished()).isFalse();
        assertThat(body.available()).isEqualTo(6);
        assertThat(body.read()).isEqualTo('a');
        assertThat(body.read(firstThree, 0, 3)).isEqualTo(3);
        assertThat(firstThree).isEqualTo(bytes("bcd"));
        assertThat(body.readAllBytes()).isEqualTo(bytes("ef"));
        assertThat(body.isFinished()).isTrue();
        assertThatThrownBy(() -> body.setReadListener(null))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void bodyThatWasReadCanBeReadAsTextInTheCharsetOfTheRequest() throws Exception {
        MockHttpServletRequest request = ofUnknownLength(bytes("{\"name\": \"Žana\"}"));
        request.setCharacterEncoding("UTF-8");
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, new MockHttpServletResponse(), chain);

        assertThat(chain.getRequest().getReader().readLine()).isEqualTo("{\"name\": \"Žana\"}");
    }

    /** As a servlet container reads it. */
    @Test
    void textOfARequestThatNamesNoCharsetIsReadAsLatin1() throws Exception {
        MockHttpServletRequest request =
                ofUnknownLength("café".getBytes(StandardCharsets.ISO_8859_1));
        request.setCharacterEncoding((String) null);
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, new MockHttpServletResponse(), chain);

        assertThat(chain.getRequest().getReader().readLine()).isEqualTo("café");
    }

    @ParameterizedTest
    @ValueSource(strings = {"no-such-charset", "not a name"})
    void charsetThatDoesNotExistIsTheFaultThatAContainerReports(String charset) throws Exception {
        MockHttpServletRequest request = ofUnknownLength(bytes("{}"));
        request.setCharacterEncoding(charset);
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, new MockHttpServletResponse(), chain);

        HttpServletRequest handedOn = (HttpServletRequest) chain.getRequest();
        assertThatThrownBy(handedOn::getReader).isInstanceOf(UnsupportedEncodingException.class);
    }

    // Helpers

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /** A request that says how long its body is, as most do. */
    private static MockHttpServletRequest post(byte[] body) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/sources");
        request.setContent(body);
        return request;
    }

    /** A request that sends its body in pieces and does not say how long it is. */
    private static MockHttpServletRequest ofUnknownLength(byte[] body) {
        return ofLength(-1, new ByteArrayInputStream(body));
    }

    private static MockHttpServletRequest ofLength(long declared, InputStream body) {
        return new MockHttpServletRequest("POST", "/api/sources") {
            @Override
            public long getContentLengthLong() {
                return declared;
            }

            @Override
            public int getContentLength() {
                return (int) Math.min(declared, Integer.MAX_VALUE);
            }

            @Override
            public ServletInputStream getInputStream() {
                return new DelegatingServletInputStream(body);
            }
        };
    }

    private static InputStream endless() {
        return new InputStream() {
            @Override
            public int read() {
                return 'x';
            }

            @Override
            public int read(byte[] target, int offset, int length) {
                Arrays.fill(target, offset, offset + length, (byte) 'x');
                return length;
            }
        };
    }

    private static InputStream counting(InputStream stream, AtomicLong read) {
        return new InputStream() {
            @Override
            public int read() throws IOException {
                read.incrementAndGet();
                return stream.read();
            }

            @Override
            public int read(byte[] target, int offset, int length) throws IOException {
                int count = stream.read(target, offset, length);
                read.addAndGet(Math.max(count, 0));
                return count;
            }
        };
    }
}
