package org.postfly.instance;

/**
 * What this Postfly is, as the API shows it.
 *
 * @param version the version of the build
 * @param publicUrl the address at which Postfly is reached from outside, without a slash at its
 *     end. The webhooks of a source go to this address, {@code /in/} and the slug of the source.
 * @param retentionDays how many days Postfly keeps an event, before it deletes the event with its
 *     deliveries
 */
record InstanceView(String version, String publicUrl, int retentionDays) {}
