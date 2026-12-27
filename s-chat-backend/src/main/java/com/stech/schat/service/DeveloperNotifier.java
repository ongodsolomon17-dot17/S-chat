package com.stech.schat.service;

import com.stech.schat.model.RecoveryChannel;
import com.stech.schat.service.recovery.RecoverySender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;

/** Emails developers about account decisions. If no email provider is configured it quietly does nothing (and the Setup tab says so). */
@Service
public class DeveloperNotifier {
    private static final Logger log = LoggerFactory.getLogger(DeveloperNotifier.class);
    private final RecoverySender email;

    public DeveloperNotifier(List<RecoverySender> senders) {
        this.email = senders.stream().filter(s -> s.channel() == RecoveryChannel.EMAIL).findFirst().orElse(null);
    }

    public void suspended(String to, String name, String reason) {
        send(to, "Your S-Chat developer account has been suspended",
                "Hi " + name + ",\n\nYour S-Chat developer account was suspended, so your API keys have stopped working.\n\nReason: "
                        + (reason == null || reason.isBlank() ? "not specified" : reason)
                        + "\n\nIf you think this is a mistake, reply to this email or contact S-Chat support and we'll take another look.\n\n— The S-Chat team");
    }

    public void restored(String to, String name) {
        send(to, "Your S-Chat developer account is active again",
                "Hi " + name + ",\n\nGood news: your S-Chat developer account has been restored. Your API keys and the developer portal work again.\n\n— The S-Chat team");
    }

    private void send(String to, String subject, String text) {
        if (email == null || !email.isConfigured()) { log.info("Developer not emailed ({}): email provider isn't configured", subject); return; }
        try { email.sendNotice(to, subject, text); }
        catch (Exception e) { log.warn("Could not email developer: {}", e.toString()); }
    }
}
