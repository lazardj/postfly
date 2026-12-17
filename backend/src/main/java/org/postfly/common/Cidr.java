package org.postfly.common;

import java.net.InetAddress;
import java.util.Arrays;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * A block of IP addresses, written as an address and the number of its leading bits that count:
 * {@code 10.0.0.0/8} is every address that starts with 10. A single address is a block too.
 */
public final class Cidr {

    private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");
    private static final Pattern BITS = Pattern.compile("\\d{1,3}");

    private final byte[] start;
    private final int bits;

    private Cidr(byte[] start, int bits) {
        this.start = start;
        this.bits = bits;
    }

    /**
     * Reads {@code 10.0.0.0/8}, {@code fc00::/7}, or a single address such as {@code 192.0.2.7}.
     * Bits of the address after the ones that count are ignored: {@code 10.1.2.3/8} is {@code
     * 10.0.0.0/8}.
     *
     * @return the block, or empty if the text is not one. A name is never looked up.
     */
    public static Optional<Cidr> parse(String text) {
        int slash = text.indexOf('/');
        String addressPart = slash < 0 ? text : text.substring(0, slash);
        Optional<InetAddress> address = address(addressPart);
        if (address.isEmpty()) {
            return Optional.empty();
        }
        byte[] bytes = address.get().getAddress();
        int width = bytes.length * 8;
        int bits = width;
        if (slash >= 0) {
            String bitsPart = text.substring(slash + 1);
            if (!BITS.matcher(bitsPart).matches() || Integer.parseInt(bitsPart) > width) {
                return Optional.empty();
            }
            bits = Integer.parseInt(bitsPart);
        }
        return Optional.of(new Cidr(masked(bytes, bits), bits));
    }

    /** For the blocks that are written in the code. */
    public static Cidr of(String text) {
        return parse(text)
                .orElseThrow(() -> new IllegalArgumentException("Not an address block: " + text));
    }

    /**
     * The address that the text spells out, or empty if the text is not an IP address in the usual
     * form: four numbers with dots, or IPv6. A name is never looked up.
     */
    public static Optional<InetAddress> address(String text) {
        if (!text.contains(":") && !IPV4.matcher(text).matches()) {
            return Optional.empty();
        }
        try {
            return Optional.of(InetAddress.ofLiteral(text));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /**
     * Whether the address is in this block. An IPv4 block holds no IPv6 address, and vice versa.
     */
    public boolean contains(InetAddress address) {
        byte[] bytes = address.getAddress();
        return bytes.length == start.length && Arrays.equals(masked(bytes, bits), start);
    }

    private static byte[] masked(byte[] address, int bits) {
        byte[] masked = new byte[address.length];
        for (int i = 0; i < address.length; i++) {
            int bitsOfThisByte = Math.clamp(bits - i * 8, 0, 8);
            masked[i] = (byte) (address[i] & (0xFF << (8 - bitsOfThisByte)));
        }
        return masked;
    }
}
