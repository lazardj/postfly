package org.postfly.sources.verify;

/**
 * What a verifier decided about a webhook.
 *
 * @param reason why the webhook was rejected, for the log, otherwise {@code null}. It must not
 *     contain the secret, the signature or the body.
 */
public record VerificationResult(Outcome outcome, String reason) {

    public enum Outcome {
        /** The signature is valid. */
        VERIFIED,
        /** The source does not verify signatures, so the webhook is accepted as it is. */
        NOT_CHECKED,
        /** The signature is missing or wrong. The webhook is refused and not stored. */
        REJECTED
    }

    public static VerificationResult verified() {
        return new VerificationResult(Outcome.VERIFIED, null);
    }

    public static VerificationResult notChecked() {
        return new VerificationResult(Outcome.NOT_CHECKED, null);
    }

    public static VerificationResult rejected(String reason) {
        return new VerificationResult(Outcome.REJECTED, reason);
    }

    /** Whether the webhook may be stored. */
    public boolean accepted() {
        return outcome != Outcome.REJECTED;
    }

    /** Whether the signature was checked and found valid. */
    public boolean isVerified() {
        return outcome == Outcome.VERIFIED;
    }
}
