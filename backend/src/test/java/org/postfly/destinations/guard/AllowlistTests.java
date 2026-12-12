package org.postfly.destinations.guard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class AllowlistTests {

    private static final List<InetAddress> PUBLIC = addresses("93.184.216.34");

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " ", ",", " , ,, ", "\t"})
    void nothingIsNoList(String setting) {
        assertThat(Allowlist.parse(setting).isEmpty()).isTrue();
    }

    @Test
    void listWithAnEntryIsNotEmpty() {
        assertThat(Allowlist.parse("hooks.example.com").isEmpty()).isFalse();
        assertThat(Allowlist.parse("*.example.com").isEmpty()).isFalse();
        assertThat(Allowlist.parse("10.0.0.0/8").isEmpty()).isFalse();
    }

    @Test
    void hasAHostByItsName() {
        Allowlist list = Allowlist.parse("hooks.example.com");

        assertThat(list.has("hooks.example.com", PUBLIC)).isTrue();
        assertThat(list.has("other.example.com", PUBLIC)).isFalse();
        assertThat(list.has("example.com", PUBLIC)).isFalse();
        assertThat(list.has("hooks.example.com.evil.test", PUBLIC)).isFalse();
        assertThat(list.has("evilhooks.example.com", PUBLIC)).isFalse();
        assertThat(list.has("a.hooks.example.com", PUBLIC)).isFalse();
    }

    @Test
    void nameIsComparedWithoutRegardToCaseOrAFinalDot() {
        Allowlist list = Allowlist.parse("Hooks.Example.COM., billing");

        assertThat(list.has("hooks.example.com", PUBLIC)).isTrue();
        assertThat(list.has("HOOKS.example.com.", PUBLIC)).isTrue();
        assertThat(list.has("Billing", PUBLIC)).isTrue();
    }

    @Test
    void hasEveryNameUnderADomain() {
        Allowlist list = Allowlist.parse("*.example.com");

        assertThat(list.has("hooks.example.com", PUBLIC)).isTrue();
        assertThat(list.has("a.b.example.com", PUBLIC)).isTrue();
        assertThat(list.has("A.B.Example.com.", PUBLIC)).isTrue();
        assertThat(list.has("example.com", PUBLIC))
                .as("the domain itself is not under it")
                .isFalse();
        assertThat(list.has("evilexample.com", PUBLIC)).isFalse();
        assertThat(list.has("example.com.evil.test", PUBLIC)).isFalse();
        assertThat(list.has("hooks.example.org", PUBLIC)).isFalse();
    }

    @Test
    void hasAHostByItsAddressWhenEveryAddressIsListed() {
        Allowlist list = Allowlist.parse("10.20.0.0/16, 192.0.2.7, 2001:db8:5::/48");

        assertThat(list.has("billing.internal", addresses("10.20.3.4"))).isTrue();
        assertThat(list.has("billing.internal", addresses("10.20.3.4", "192.0.2.7"))).isTrue();
        assertThat(list.has("billing.internal", addresses("2001:db8:5::9"))).isTrue();
        assertThat(list.has("10.20.255.255", addresses("10.20.255.255"))).isTrue();
        assertThat(list.has("billing.internal", addresses("10.21.0.1"))).isFalse();
        assertThat(list.has("billing.internal", addresses("192.0.2.8"))).isFalse();
        assertThat(list.has("billing.internal", addresses("10.20.3.4", "10.21.0.1")))
                .as("one address outside the list is enough")
                .isFalse();
        assertThat(list.has("billing.internal", List.of())).isFalse();
    }

    @Test
    void hostListedByNameNeedsNoListedAddress() {
        Allowlist list = Allowlist.parse("billing.internal, 192.0.2.0/24");

        assertThat(list.has("billing.internal", addresses("10.9.9.9"))).isTrue();
        assertThat(list.has("other.internal", addresses("192.0.2.50"))).isTrue();
        assertThat(list.has("other.internal", addresses("10.9.9.9"))).isFalse();
    }

    @Test
    void entriesCanHaveSpacesAroundThemAndEmptyOnesAreSkipped() {
        Allowlist list = Allowlist.parse("  hooks.example.com ,,\t10.0.0.0/8 , ");

        assertThat(list.has("hooks.example.com", PUBLIC)).isTrue();
        assertThat(list.has("x", addresses("10.1.1.1"))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "billing",
                "my_service",
                "hooks.example.com",
                "xn--bcher-kva.example",
                "a-b.c-d.example",
                "1password.com",
                "host1",
                "*.internal",
                "*.a.b.example.com",
                "localhost"
            })
    void acceptsHostNames(String entry) {
        assertThat(Allowlist.parse(entry).isEmpty()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://hooks.example.com",
                "hooks.example.com/path",
                "hooks.example.com:8443",
                "user@hooks.example.com",
                "hooks..example.com",
                ".example.com",
                "-hooks.example.com",
                "hooks-.example.com",
                "hooks.example.com-",
                "*",
                "*.",
                "*example.com",
                "hooks.*.example.com",
                "*.*.example.com",
                "bücher.example",
                "hooks example.com",
                "10.0.0",
                "10.0.0.0.1",
                "10.0.0.256",
                "10",
                "10.0.0.0/33",
                "10.0.0.0/",
                "2001:db8::/129",
                "[2001:db8::1]:443",
                "host.123",
                "a/b"
            })
    void refusesAnEntryThatCannotBeUsedAndNamesIt(String entry) {
        assertThatThrownBy(() -> Allowlist.parse("hooks.example.com, " + entry + ", 10.0.0.0/8"))
                .isInstanceOf(InvalidAllowlistException.class)
                .hasMessage(
                        "POSTFLY_DESTINATIONS_ALLOWLIST has an entry that cannot be used: \""
                                + entry
                                + "\".");
    }

    @Test
    void refusesANameThatIsTooLong() {
        String label = "a".repeat(63);
        String tooLong = String.join(".", label, label, label, label);

        assertThat(Allowlist.parse(String.join(".", label, label, label)).isEmpty()).isFalse();
        assertThatThrownBy(() -> Allowlist.parse(tooLong))
                .isInstanceOf(InvalidAllowlistException.class);
        assertThatThrownBy(() -> Allowlist.parse("a".repeat(64) + ".example.com"))
                .isInstanceOf(InvalidAllowlistException.class);
    }

    private static List<InetAddress> addresses(String... literals) {
        return Arrays.stream(literals).map(InetAddress::ofLiteral).toList();
    }
}
