package io.frankheat.gingersnap;

import org.junit.Test;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.AppLockAttempt.Channel.*;

public class AppLockAttemptTest {
    @Test
    public void failedFingerDoesNotEndTheCurrentPrompt() {
        var a = new AppLockAttempt();
        assertTrue(a.begin(PROMPT, 1));
        assertTrue(a.failed(1));
        assertTrue(a.active());
        assertFalse(a.begin(PROMPT, 1));
        assertTrue(a.receive(PROMPT, 1, 100, true));
        assertTrue(a.canCommit(1, 100));
    }

    @Test
    public void canceledPromptRejectsSuccessAndWaitsForTheTerminalCallbackBeforeRetry() {
        var a = new AppLockAttempt();
        a.begin(PROMPT, 1);
        assertTrue(a.cancel());
        assertFalse(a.begin(PROMPT, 1));
        assertFalse(a.receive(PROMPT, 1, 100, true));
        assertFalse(a.canCommit(1, 100));
        assertFalse(a.begin(PROMPT, 2));
        assertFalse(a.error(1));
        assertTrue(a.begin(PROMPT, 2));
    }

    @Test
    public void cancellationErrorDoesNotTriggerCredentialFallback() {
        var a = new AppLockAttempt();
        a.begin(PROMPT, 1);
        a.cancel();
        assertFalse(a.error(1));
        assertFalse(a.active());
        assertTrue(a.begin(PROMPT, 2));
    }

    @Test
    public void screenOffRejectsAnOldSuccessfulCallback() {
        var a = new AppLockAttempt();
        a.begin(PROMPT, 1);
        assertFalse(a.receive(PROMPT, 2, 100, true));
        assertFalse(a.active());
        assertTrue(a.begin(PROMPT, 2));
        assertTrue(a.receive(PROMPT, 2, 101, true));
    }

    @Test
    public void staleNegativeButtonCannotStartAFallback() {
        var a = new AppLockAttempt();
        a.begin(PROMPT, 1);
        assertFalse(a.error(2));
        assertFalse(a.active());
    }

    @Test
    public void oldPromptErrorsDoNotClearTheCredentialIntent() {
        var a = new AppLockAttempt();
        a.begin(PROMPT, 1);
        assertTrue(a.error(1));
        assertTrue(a.begin(CREDENTIAL, 1));
        assertFalse(a.error(1));
        assertTrue(a.active());
        assertTrue(a.receive(CREDENTIAL, 1, 100, true));
    }

    @Test
    public void canceledCredentialCannotAuthenticate() {
        var a = new AppLockAttempt();
        a.begin(CREDENTIAL, 1);
        assertFalse(a.cancel());
        assertFalse(a.receive(CREDENTIAL, 1, 100, true));
        assertFalse(a.active());
    }

    @Test
    public void credentialResultWaitsBrieflyForResumeWithoutIssuingAnotherPrompt() {
        var a = new AppLockAttempt();
        a.begin(CREDENTIAL, 1);
        assertTrue(a.receive(CREDENTIAL, 1, 100, true));
        assertFalse(a.begin(PROMPT, 1));
        assertTrue(a.canCommit(1, 101));
        assertFalse(a.canCommit(1, 100 + AppLockAttempt.PROOF_LIFETIME + 1));
    }

    @Test
    public void proofIsRejectedWhenTheGateNoLongerOwnsTheSession() {
        var a = new AppLockAttempt();
        a.begin(PROMPT, 1);
        assertFalse(a.receive(PROMPT, 1, 100, false));
        assertFalse(a.pending());
    }

    @Test
    public void duplicateCallbackDoesNotReplaceThePendingProof() {
        var a = new AppLockAttempt();
        a.begin(PROMPT, 1);
        assertTrue(a.receive(PROMPT, 1, 100, true));
        assertFalse(a.receive(PROMPT, 1, 999, true));
        assertTrue(a.canCommit(1, 101));
        assertFalse(a.canCommit(1, 100 + AppLockAttempt.PROOF_LIFETIME + 1));
    }

    @Test
    public void leavingTheAppOrScreenOffDiscardsAnUncommittedProof() {
        var a = new AppLockAttempt();
        a.begin(PROMPT, 1);
        a.receive(PROMPT, 1, 100, true);
        a.stopped();
        assertFalse(a.canCommit(1, 101));
        a.begin(PROMPT, 1);
        a.receive(PROMPT, 1, 102, true);
        assertFalse(a.canCommit(2, 102));
        a.cancel();
        assertFalse(a.pending());
    }

    @Test
    public void processRestartCannotRestoreAProof() {
        var a = new AppLockAttempt();
        assertFalse(a.active());
        assertFalse(a.canCommit(0, 100));
        assertFalse(a.receive(CREDENTIAL, 0, 100, true));
    }
}
