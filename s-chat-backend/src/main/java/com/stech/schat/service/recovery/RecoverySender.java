package com.stech.schat.service.recovery;

import com.stech.schat.model.RecoveryChannel;

/** One delivery channel for recovery codes. A channel is offered to users only if {@link #isConfigured()}. */
public interface RecoverySender {
    RecoveryChannel channel();

    boolean isConfigured();

    /** Sends the code. Must never log the code itself. Throws on provider failure. */
    void send(String destination, String code) throws Exception;

    /** A plain notice (not a code). Only channels that can carry free text implement it. */
    default void sendNotice(String destination, String subject, String text) throws Exception {
        throw new UnsupportedOperationException("This channel can't send notices");
    }

    /** OTP-provider delivery with a generic message. Channels without a custom text fall back to {@link #send}. */
    default void sendOtp(String destination, String code, String purpose, int ttlMinutes) throws Exception {
        send(destination, code);
    }
}
