package org.postfly.destinations.guard;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.destinations.guard.DestinationGuard.Verdict;

class DestinationGuardTests {

    /** Stands in for DNS: it knows the names it was given, and records what it was asked. */
    private static final class Names implements HostResolver {

        private final Map<String, List<InetAddress>> known = new HashMap<>();
        private final List<String> asked = new ArrayList<>();

        Names with(String host, String... addresses) {
            // A list that can be changed, as a lookup may hand one out.
            known.put(host, new ArrayList<>(DestinationGuardTests.addresses(addresses)));
            return this;
        }

        @Override
        public List<InetAddress> resolve(String host) throws UnknownHostException {
            asked.add(host);
            List<InetAddress> addresses = known.get(host);
            if (addresses == null) {
                throw new UnknownHostException(host);
            }
            return addresses;
        }
    }

    private final Names names =
            new Names()
                    .with("hooks.example.com", "93.184.216.34")
                    .with("two.example.com", "93.184.216.34", "2606:2800:220:1::1")
                    .with("billing.internal", "10.20.3.4")
                    .with("localhost", "127.0.0.1", "::1")
                    .with("metadata.google.internal", "169.254.169.254")
                    .with("rebind.example.com", "93.184.216.34", "169.254.169.254")
                    .with("mixed.example.com", "93.184.216.34", "10.0.0.5");

    @Test
    void publicHostIsAllowedAtTheAddressesItHas() {
        assertThat(open().check("hooks.example.com"))
                .isEqualTo(new Verdict.Allowed(addresses("93.184.216.34")));
        assertThat(strict().check("two.example.com"))
                .isEqualTo(new Verdict.Allowed(addresses("93.184.216.34", "2606:2800:220:1::1")));
    }

    @Test
    void publicAddressIsAllowedWithoutALookup() {
        assertThat(strict().check("93.184.216.34"))
                .isEqualTo(new Verdict.Allowed(addresses("93.184.216.34")));
        assertThat(strict().check("[2606:2800:220:1::1]"))
                .isEqualTo(new Verdict.Allowed(addresses("2606:2800:220:1::1")));
        assertThat(strict().check("2606:2800:220:1::1"))
                .isEqualTo(new Verdict.Allowed(addresses("2606:2800:220:1::1")));
        assertThat(names.asked).isEmpty();
    }

    @Test
    void hostNameIsLookedUpInLowerCaseAndWithoutAFinalDot() {
        assertThat(open().check("Hooks.Example.COM."))
                .isEqualTo(new Verdict.Allowed(addresses("93.184.216.34")));
        assertThat(names.asked).containsExactly("hooks.example.com");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "169.254.169.254",
                "169.254.170.2",
                "[fe80::1]",
                "[fd00:ec2::254]",
                "[fd20:ce::254]",
                "[fd00:c1::a9fe:a9fe]",
                "100.100.100.200",
                "168.63.129.16",
                "[::ffff:169.254.169.254]",
                "[64:ff9b::a9fe:a9fe]"
            })
    void addressOfCloudInstanceServicesIsBlockedWhateverTheSettings(String host) {
        assertThat(open().check(host)).isInstanceOf(Verdict.Blocked.class);
        assertThat(strict().check(host)).isInstanceOf(Verdict.Blocked.class);
        assertThat(guard(true, host.replace("[", "").replace("]", "")).check(host))
                .as("also when the allowlist has it")
                .isInstanceOf(Verdict.Blocked.class);
    }

    @Test
    void blockedAddressOfCloudInstanceServicesSaysWhy() {
        assertThat(open().check("169.254.169.254"))
                .isEqualTo(
                        new Verdict.Blocked(
                                "169.254.169.254 is a link-local address. Postfly never sends to"
                                        + " such addresses."));
        assertThat(open().check("[fd00:ec2::254]"))
                .isEqualTo(
                        new Verdict.Blocked(
                                "fd00:ec2::254 is an address of a cloud provider's"
                                        + " instance services. Postfly never sends to such"
                                        + " addresses."));
    }

    @Test
    void nameThatResolvesToCloudInstanceServicesIsBlockedWhateverTheSettings() {
        Verdict.Blocked expected =
                new Verdict.Blocked(
                        "metadata.google.internal resolves to 169.254.169.254, a link-local"
                                + " address. Postfly never sends to such addresses.");

        assertThat(open().check("metadata.google.internal")).isEqualTo(expected);
        assertThat(strict().check("metadata.google.internal")).isEqualTo(expected);
        assertThat(guard(true, "metadata.google.internal").check("metadata.google.internal"))
                .as("also when the allowlist has it")
                .isEqualTo(expected);
    }

    @Test
    void everyAddressOfANameIsChecked() {
        assertThat(open().check("rebind.example.com"))
                .isEqualTo(
                        new Verdict.Blocked(
                                "rebind.example.com resolves to 169.254.169.254, a link-local"
                                        + " address. Postfly never sends to such addresses."));
        assertThat(strict().check("mixed.example.com"))
                .isEqualTo(
                        new Verdict.Blocked(
                                "mixed.example.com resolves to 10.0.0.5, a private network"
                                        + " address, and POSTFLY_DESTINATIONS_ALLOW_PRIVATE is"
                                        + " false."));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "127.0.0.1",
                "[::1]",
                "10.0.0.5",
                "172.16.0.1",
                "192.168.1.1",
                "[fd12:3456::1]",
                "100.64.0.1",
                "0.0.0.0",
                "[::]",
                "192.0.2.1",
                "224.0.0.1",
                "[64:ff9b::a00:1]",
                "localhost",
                "billing.internal"
            })
    void privateDestinationIsAllowedOnlyWhenTheSettingSaysSo(String host) {
        assertThat(open().check(host)).isInstanceOf(Verdict.Allowed.class);
        assertThat(strict().check(host)).isInstanceOf(Verdict.Blocked.class);
    }

    @Test
    void blockedPrivateDestinationSaysWhy() {
        assertThat(strict().check("10.0.0.5"))
                .isEqualTo(
                        new Verdict.Blocked(
                                "10.0.0.5 is a private network address, and"
                                        + " POSTFLY_DESTINATIONS_ALLOW_PRIVATE is false."));
        assertThat(strict().check("localhost"))
                .isEqualTo(
                        new Verdict.Blocked(
                                "localhost resolves to 127.0.0.1, a loopback address, and"
                                        + " POSTFLY_DESTINATIONS_ALLOW_PRIVATE is false."));
    }

    @Test
    void nameWithoutAnAddressIsUnresolvedAndNotBlocked() {
        assertThat(open().check("gone.example.com"))
                .isEqualTo(
                        new Verdict.Unresolved(
                                "The host name gone.example.com could not be resolved."));
    }

    @Test
    void lookupThatAnswersWithNoAddressIsUnresolvedAndNotAllowed() {
        names.with("empty.example.com");
        Verdict.Unresolved expected =
                new Verdict.Unresolved("The host name empty.example.com could not be resolved.");

        assertThat(open().check("empty.example.com")).isEqualTo(expected);
        assertThat(strict().check("empty.example.com")).isEqualTo(expected);
        assertThat(guard(true, "empty.example.com").check("empty.example.com")).isEqualTo(expected);
    }

    @Test
    void addressFromDnsThatStandsForAnIpv4AddressIsJudgedByThatOne() throws Exception {
        byte[] bytes = new byte[16];
        bytes[10] = (byte) 0xFF;
        bytes[11] = (byte) 0xFF;
        System.arraycopy(InetAddress.ofLiteral("169.254.169.254").getAddress(), 0, bytes, 12, 4);
        names.known.put("mapped.example.com", List.of(Inet6Address.getByAddress(null, bytes, 0)));

        assertThat(open().check("mapped.example.com")).isInstanceOf(Verdict.Blocked.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.1", "2130706433", "0x7f000001", "0177.0.0.1"})
    void unusualSpellingOfAnAddressIsJudgedByWhatTheLookupMakesOfIt(String host) {
        names.with(host, "127.0.0.1");

        assertThat(strict().check(host)).isInstanceOf(Verdict.Blocked.class);
        assertThat(open().check(host)).isEqualTo(new Verdict.Allowed(addresses("127.0.0.1")));
        assertThat(names.asked).as("not read as an address here").contains(host);
    }

    @ParameterizedTest
    @ValueSource(strings = {"[::zz]", "[1:2:3]", "1:2:3:4:5:6:7:8:9", "[fe80::1", "a:b"})
    void brokenIpv6AddressIsBlockedWithoutALookup(String host) {
        assertThat(open().check(host)).isInstanceOf(Verdict.Blocked.class);
        assertThat(names.asked).isEmpty();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " ", ".", "[]"})
    void missingHostIsBlocked(String host) {
        assertThat(open().check(host)).isInstanceOf(Verdict.Blocked.class);
        assertThat(names.asked).isEmpty();
    }

    @Test
    void allowlistLimitsDestinationsToItsEntries() {
        DestinationGuard guard = guard(true, "hooks.example.com, 10.20.0.0/16");

        assertThat(guard.check("hooks.example.com")).isInstanceOf(Verdict.Allowed.class);
        assertThat(guard.check("billing.internal"))
                .as("by its address")
                .isInstanceOf(Verdict.Allowed.class);
        assertThat(guard.check("10.20.9.9")).isInstanceOf(Verdict.Allowed.class);
        assertThat(guard.check("two.example.com"))
                .isEqualTo(
                        new Verdict.Blocked(
                                "two.example.com is not in POSTFLY_DESTINATIONS_ALLOWLIST."));
        assertThat(guard.check("93.184.216.34"))
                .isEqualTo(
                        new Verdict.Blocked(
                                "93.184.216.34 is not in POSTFLY_DESTINATIONS_ALLOWLIST."));
        assertThat(guard.check("localhost")).isInstanceOf(Verdict.Blocked.class);
    }

    @Test
    void allowlistDoesNotOpenPrivateAddressesWhenTheyAreBlocked() {
        DestinationGuard guard = guard(false, "billing.internal, 10.20.0.0/16, hooks.example.com");

        assertThat(guard.check("billing.internal"))
                .isEqualTo(
                        new Verdict.Blocked(
                                "billing.internal resolves to 10.20.3.4, a private network"
                                        + " address, and POSTFLY_DESTINATIONS_ALLOW_PRIVATE is"
                                        + " false."));
        assertThat(guard.check("10.20.3.4")).isInstanceOf(Verdict.Blocked.class);
        assertThat(guard.check("hooks.example.com")).isInstanceOf(Verdict.Allowed.class);
    }

    @Test
    void nameOnTheAllowlistThatDoesNotResolveIsUnresolved() {
        assertThat(guard(true, "gone.example.com").check("gone.example.com"))
                .isInstanceOf(Verdict.Unresolved.class);
    }

    @Test
    void allowedAddressesCannotBeChangedByTheCaller() {
        Verdict.Allowed allowed = (Verdict.Allowed) open().check("hooks.example.com");

        assertThat(allowed.addresses()).isUnmodifiable();
    }

    /** Private destinations allowed, no allowlist: the settings as they are when nothing is set. */
    private DestinationGuard open() {
        return guard(true, "");
    }

    /** Private destinations blocked, no allowlist. */
    private DestinationGuard strict() {
        return guard(false, "");
    }

    private DestinationGuard guard(boolean allowPrivate, String allowlist) {
        return new DestinationGuard(allowPrivate, Allowlist.parse(allowlist), names);
    }

    private static List<InetAddress> addresses(String... literals) {
        return Arrays.stream(literals).map(InetAddress::ofLiteral).toList();
    }
}
