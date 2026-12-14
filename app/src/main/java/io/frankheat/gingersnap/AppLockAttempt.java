package io.frankheat.gingersnap;

/** Retained flow state only; successful authentication is never serialized to disk or a Bundle. */
final class AppLockAttempt {
    enum Channel {
        PROMPT,
        CREDENTIAL
    }

    private enum Phase {
        IDLE,
        PROMPT,
        CREDENTIAL,
        CANCELING,
        SUCCESS
    }

    private Phase phase = Phase.IDLE;
    private long epoch, proofAt;
    private boolean canceled;
    static final long PROOF_LIFETIME = 10_000;

    boolean prompting() {
        return phase == Phase.PROMPT || phase == Phase.CANCELING;
    }

    boolean active() {
        return phase != Phase.IDLE;
    }

    long epoch() {
        return epoch;
    }

    boolean begin(Channel channel, long currentEpoch) {
        if (active()) return false;
        epoch = currentEpoch;
        canceled = false;
        phase = channel == Channel.PROMPT ? Phase.PROMPT : Phase.CREDENTIAL;
        return true;
    }

    boolean failed(long currentEpoch) {
        return phase == Phase.PROMPT && !canceled && epoch == currentEpoch;
    }

    boolean error(long currentEpoch) {
        if (phase != Phase.PROMPT && phase != Phase.CANCELING) return false;
        boolean show = phase == Phase.PROMPT && !canceled && epoch == currentEpoch;
        phase = Phase.IDLE;
        return show;
    }

    void credentialCanceled() {
        if (phase == Phase.CREDENTIAL) phase = Phase.IDLE;
    }

    boolean receive(Channel channel, long currentEpoch, long now, boolean liveOwner) {
        Phase expected = channel == Channel.PROMPT ? Phase.PROMPT : Phase.CREDENTIAL;
        if (phase != expected) return false;
        if (canceled || epoch != currentEpoch || !liveOwner) {
            phase = Phase.IDLE;
            return false;
        }
        phase = Phase.SUCCESS;
        proofAt = now;
        return true;
    }

    boolean canceling() {
        return phase == Phase.CANCELING;
    }

    boolean pending() {
        return phase == Phase.SUCCESS;
    }

    boolean canCommit(long currentEpoch, long now) {
        return pending()
                && !canceled
                && epoch == currentEpoch
                && now >= proofAt
                && now - proofAt <= PROOF_LIFETIME;
    }

    boolean cancel() {
        canceled = true;
        if (phase == Phase.PROMPT || phase == Phase.CANCELING) {
            phase = Phase.CANCELING;
            return true;
        }
        if (phase != Phase.CREDENTIAL) phase = Phase.IDLE;
        return false;
    }

    void reset() {
        phase = Phase.IDLE;
    }

    void stopped() {
        if (pending()) reset();
    }
}
