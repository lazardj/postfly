package org.postfly.instance;

/**
 * What this Postfly is, as the API shows it.
 *
 * @param version the version of the build
 * @param publicUrl the address at which Postfly is reached from outside, without a slash at its
 *     end. The webhooks of a source go to this address, {@code /in/} and the slug of the source.
 */
record InstanceView(String version, String publicUrl) {}
