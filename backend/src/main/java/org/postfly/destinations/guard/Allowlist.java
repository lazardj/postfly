package org.postfly.destinations.guard;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import org.postfly.common.Cidr;

/**
 * The destinations that Postfly is limited to, when the setting {@value #VARIABLE} names any. An
 * entry is a host name ({@code hooks.example.com}), every name under a domain ({@code
 * *.example.com}), an IP address, or a block of addresses ({@code 10.20.0.0/16}).
 */
final class Allowlist {

    static final String VARIABLE = "POSTFLY_DESTINATIONS_ALLOWLIST";

    private static final String LABEL = "[a-z0-9_]([a-z0-9_-]{0,61}[a-z0-9_])?";
    private static final Pattern HOST_NAME =
            Pattern.compile("(\\*\\.)?" + LABEL + "(\\." + LABEL + ")*");
    private static final Pattern ENDS_IN_A_NUMBER = Pattern.compile("(.*\\.)?\\d+");

    private final List<String> hosts;
    private final List<String> domains;
    private final List<Cidr> blocks;

    private Allowlist(List<String> hosts, List<String> domains, List<Cidr> blocks) {
        this.hosts = List.copyOf(hosts);
        this.domains = List.copyOf(domains);
        this.blocks = List.copyOf(blocks);
    }

    /**
     * Reads the setting: entries with commas between them. Nothing, or only spaces, is no list.
     *
     * @throws InvalidAllowlistException if an entry cannot be used
     */
    static Allowlist parse(String setting) {
        List<String> hosts = new ArrayList<>();
        List<String> domains = new ArrayList<>();
        List<Cidr> blocks = new ArrayList<>();
        for (String part : setting == null ? new String[0] : setting.split(",")) {
            String entry = part.strip();
            if (entry.isEmpty()) {
                continue;
            }
            Optional<Cidr> block = Cidr.parse(entry);
            String name = normalized(entry);
            if (block.isPresent()) {
                blocks.add(block.get());
            } else if (!isHostName(name)) {
                throw new InvalidAllowlistException(
                        VARIABLE + " has an entry that cannot be used: \"" + entry + "\".");
            } else if (name.startsWith("*.")) {
                domains.add(name.substring(1));
            } else {
                hosts.add(name);
            }
        }
        return new Allowlist(hosts, domains, blocks);
    }

    /** Whether there is no list, so that destinations are not limited by one. */
    boolean isEmpty() {
        return hosts.isEmpty() && domains.isEmpty() && blocks.isEmpty();
    }

    /**
     * Whether the list has the host. It has it by name, or by address: then every address of the
     * host must be in the list.
     *
     * @param host the host as the destination's URL names it
     * @param addresses the addresses the host has
     */
    boolean has(String host, List<InetAddress> addresses) {
        String name = normalized(host);
        if (hosts.contains(name) || domains.stream().anyMatch(name::endsWith)) {
            return true;
        }
        return !addresses.isEmpty()
                && addresses.stream()
                        .allMatch(address ->
                                blocks.stream().anyMatch(block -> block.contains(address)));
    }

    /** Lower case, and without the dot that a fully written name ends in. */
    static String normalized(String host) {
        String name = host.strip().toLowerCase(Locale.ROOT);
        return name.endsWith(".") ? name.substring(0, name.length() - 1) : name;
    }

    private static boolean isHostName(String name) {
        // A name that ends in a number is a mistyped address, such as 10.0.0 or 10.0.0.0.1.
        return name.length() <= 253
                && HOST_NAME.matcher(name).matches()
                && !ENDS_IN_A_NUMBER.matcher(name).matches();
    }
}
