package org.postfly.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.postfly.delivery.GuardedDnsResolver.Refused;
import org.postfly.delivery.GuardedDnsResolver.TooLate;
import org.postfly.destinations.guard.HostResolver;
import org.postfly.destinations.guard.TestGuards;

class GuardedDnsResolverTests {

    private final List<String> lookups = new ArrayList<>();

    @Test
    void addressesOfAHostThatTheGuardAllowsAreReturned() throws Exception {
        GuardedDnsResolver resolver =
                resolver(true, names("hooks.example.test", "10.0.0.5", "::1"));

        assertThat(resolver.resolve("hooks.example.test"))
                .containsExactly(address("10.0.0.5"), address("::1"));
        assertThat(resolver.resolve("hooks.example.test", 8443))
                .containsExactly(
                        new InetSocketAddress(address("10.0.0.5"), 8443),
                        new InetSocketAddress(address("::1"), 8443));
    }

    @Test
    void hostThatIsWrittenAsAnAddressIsCheckedToo() throws Exception {
        GuardedDnsResolver open = resolver(true, names());
        GuardedDnsResolver closed = resolver(false, names());

        assertThat(open.resolve("127.0.0.1", 80))
                .containsExactly(new InetSocketAddress(address("127.0.0.1"), 80));
        assertThat(open.resolve("[::1]", 80))
                .containsExactly(new InetSocketAddress(address("::1"), 80));
        assertThatThrownBy(() -> closed.resolve("127.0.0.1", 80)).isInstanceOf(Refused.class);
        assertThatThrownBy(() -> closed.resolve("[::1]")).isInstanceOf(Refused.class);
        assertThat(lookups).as("an address is not looked up").isEmpty();
    }

    @Test
    void hostThatTheGuardBlocksIsRefusedForGood() {
        GuardedDnsResolver resolver =
                resolver(true, names("metadata.example.test", "169.254.169.254"));

        for (Call call : calls(resolver, "metadata.example.test")) {
            assertThatThrownBy(call::run)
                    .isInstanceOfSatisfying(
                            Refused.class, refused -> assertThat(refused.retryable()).isFalse())
                    .isInstanceOf(UnknownHostException.class)
                    .hasMessage(
                            "metadata.example.test resolves to 169.254.169.254, a link-local"
                                    + " address. Postfly never sends to such addresses.");
        }
    }

    @Test
    void hostWithOneBlockedAddressAmongOthersIsRefused() {
        GuardedDnsResolver resolver =
                resolver(false, names("mixed.example.test", "93.184.216.34", "10.0.0.5"));

        for (Call call : calls(resolver, "mixed.example.test")) {
            assertThatThrownBy(call::run)
                    .isInstanceOfSatisfying(
                            Refused.class, refused -> assertThat(refused.retryable()).isFalse());
        }
    }

    @Test
    void hostWithoutAnAddressIsRefusedForNow() {
        GuardedDnsResolver resolver = resolver(true, names());

        for (Call call : calls(resolver, "gone.example.test")) {
            assertThatThrownBy(call::run)
                    .isInstanceOfSatisfying(
                            Refused.class, refused -> assertThat(refused.retryable()).isTrue())
                    .hasMessage("The host name gone.example.test could not be resolved.");
        }
    }

    @Test
    void everyCallAsksTheGuardAgain() throws Exception {
        GuardedDnsResolver resolver = resolver(true, names("hooks.example.test", "10.0.0.5"));

        resolver.resolve("hooks.example.test", 80);
        resolver.resolve("hooks.example.test", 80);

        assertThat(lookups).containsExactly("hooks.example.test", "hooks.example.test");
    }

    @Test
    void nameWithLettersBeyondAsciiIsLookedUpInItsAsciiForm() throws Exception {
        GuardedDnsResolver resolver =
                resolver(true, names("xn--bcher-kva.example.test", "10.0.0.5"));

        assertThat(resolver.resolve("b\u00fccher.example.test", 443))
                .containsExactly(new InetSocketAddress(address("10.0.0.5"), 443));
        assertThat(resolver.resolve("xn--bcher-kva.example.test")).hasSize(1);
        assertThat(lookups)
                .containsExactly("xn--bcher-kva.example.test", "xn--bcher-kva.example.test");
    }

    @Test
    void nameThatCannotBeANameIsRefusedForNowLikeOneWithoutAnAddress() {
        GuardedDnsResolver resolver = resolver(true, names());
        String tooLong = "a".repeat(64) + ".example.test";

        assertThatThrownBy(() -> resolver.resolve(tooLong, 443))
                .isInstanceOfSatisfying(
                        Refused.class, refused -> assertThat(refused.retryable()).isTrue());
    }

    @Test
    void noAddressesAreHandedOutOnceTheTimeOfTheAttemptIsUp() throws Exception {
        GuardedDnsResolver resolver = resolver(true, names("hooks.example.test", "10.0.0.5"));
        AtomicBoolean timeIsUp = new AtomicBoolean();

        ScopedValue.where(GuardedDnsResolver.TIME_IS_UP, timeIsUp::get)
                .run(() -> {
                    assertThatCode(() -> resolver.resolve("hooks.example.test", 443))
                            .as("there is time left")
                            .doesNotThrowAnyException();
                    timeIsUp.set(true);
                    for (Call call : calls(resolver, "hooks.example.test")) {
                        assertThatThrownBy(call::run)
                                .isInstanceOf(TooLate.class)
                                .isInstanceOf(UnknownHostException.class);
                    }
                });
        assertThat(resolver.resolve("hooks.example.test", 443))
                .as("outside of an attempt, nothing can be too late")
                .hasSize(1);
    }

    @Test
    void whatTheGuardSaysCountsMoreThanTheTime() {
        GuardedDnsResolver resolver =
                resolver(true, names("metadata.example.test", "169.254.169.254"));

        ScopedValue.where(GuardedDnsResolver.TIME_IS_UP, () -> true)
                .run(() -> {
                    assertThatThrownBy(() -> resolver.resolve("metadata.example.test"))
                            .isInstanceOf(Refused.class);
                    assertThatThrownBy(() -> resolver.resolve("gone.example.test"))
                            .isInstanceOf(Refused.class);
                });
    }

    @Test
    void canonicalNameIsGivenWithoutALookup() {
        GuardedDnsResolver resolver = resolver(true, names("hooks.example.test", "10.0.0.5"));

        assertThat(resolver.resolveCanonicalHostname("hooks.example.test"))
                .isEqualTo("hooks.example.test");
        assertThat(lookups).isEmpty();
    }

    private interface Call {
        void run() throws Exception;
    }

    /** Both ways the HTTP client can ask. */
    private static List<Call> calls(GuardedDnsResolver resolver, String host) {
        return List.of(() -> resolver.resolve(host), () -> resolver.resolve(host, 443));
    }

    private GuardedDnsResolver resolver(boolean allowPrivate, HostResolver names) {
        return new GuardedDnsResolver(
                TestGuards.guard(
                        allowPrivate,
                        host -> {
                            lookups.add(host);
                            return names.resolve(host);
                        }));
    }

    /** Knows one name, or none. */
    private static HostResolver names(String... nameAndAddresses) {
        return host -> {
            if (nameAndAddresses.length == 0 || !host.equals(nameAndAddresses[0])) {
                throw new UnknownHostException(host);
            }
            List<InetAddress> addresses = new ArrayList<>();
            for (int i = 1; i < nameAndAddresses.length; i++) {
                addresses.add(address(nameAndAddresses[i]));
            }
            return addresses;
        };
    }

    private static InetAddress address(String literal) throws UnknownHostException {
        return InetAddress.getByName(literal);
    }
}
