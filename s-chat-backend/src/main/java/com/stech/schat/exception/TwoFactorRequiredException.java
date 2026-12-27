package com.stech.schat.exception;

/** Thrown by sign-in when the password was right but an authenticator-app code is still needed. Not an error for the client. */
public class TwoFactorRequiredException extends RuntimeException {
    private final String challengeToken;

    public TwoFactorRequiredException(String challengeToken) {
        super("Two-step verification required", null, false, false); // no stack trace: this is normal control flow
        this.challengeToken = challengeToken;
    }

    public String getChallengeToken() { return challengeToken; }
}
