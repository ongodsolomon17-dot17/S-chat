package com.stech.schat.service;

import com.stech.schat.model.Role;
import com.stech.schat.model.User;
import com.stech.schat.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * The official "S-Chat Verify" account that delivers one-time codes as DMs. Created on first boot with a random,
 * unusable password (nobody can log in as it), and its username is reserved so no one can sign up as it first.
 */
@Component
public class SystemSender implements ApplicationRunner {

    public static final String USERNAME = "schat.verify";
    private static final Logger log = LoggerFactory.getLogger(SystemSender.class);

    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final UserService userService;
    private volatile UUID id;

    public SystemSender(UserRepository users, PasswordEncoder encoder, UserService userService) {
        this.users = users;
        this.encoder = encoder;
        this.userService = userService;
    }

    @Override
    public void run(ApplicationArguments args) { ensure(); }

    /** Returns the sender's id, creating the account if needed; null if the database can't be written right now. */
    public synchronized UUID ensure() {
        if (id != null) return id;
        try {
            User u = users.findByUsernameIgnoreCase(USERNAME).orElseGet(() -> users.save(User.builder()
                    .username(USERNAME)
                    .email("verify@system.invalid")
                    .publicId(userService.generateUniquePublicId())
                    .passwordHash(encoder.encode(UUID.randomUUID() + "-" + UUID.randomUUID()))
                    .role(Role.USER)
                    .bio("Official S-Chat verification sender. I will never ask you for your code.")
                    .chatLinkEnabled(false)
                    .addByIdOnly(true)
                    .build()));
            id = u.getId();
            log.info("S-Chat Verify sender ready");
        } catch (Exception e) {
            log.warn("Could not prepare the S-Chat Verify sender yet: {}", e.toString());
        }
        return id;
    }

    public boolean isSystem(UUID userId) { return userId != null && userId.equals(id); }
}
