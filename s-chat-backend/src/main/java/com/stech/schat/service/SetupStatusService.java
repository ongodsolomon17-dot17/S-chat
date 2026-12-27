package com.stech.schat.service;

import com.stech.schat.model.RecoveryChannel;
import com.stech.schat.service.recovery.RecoverySender;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * Powers the super-admin "Setup" tab: what is configured, what isn't, and how to fix it. Every optional feature in the app stays
 * dormant (never crashes) when its settings are missing; this is where an admin finds out it is dormant.
 */
@Service
public class SetupStatusService {

    public record Check(String id, String title, String severity, boolean ok, String detail, String fix) {}
    public record Overview(int needsAttention, int critical, List<Check> checks) {}

    private final Environment env;
    private final List<RecoverySender> senders;
    private final PlatformSettingsService settings;
    private final WebPushService push;

    public SetupStatusService(Environment env, List<RecoverySender> senders, PlatformSettingsService settings, WebPushService push) {
        this.env = env;
        this.senders = senders;
        this.settings = settings;
        this.push = push;
    }

    public Overview overview() {
        List<Check> c = new ArrayList<>();
        boolean emailOk = senderOk(RecoveryChannel.EMAIL);
        boolean emailNeeded = settings.isEnabled(PlatformSettingsService.DEV_EMAIL);

        c.add(new Check("email", "Email delivery", emailOk ? "INFO" : emailNeeded ? "CRITICAL" : "WARNING", emailOk,
                emailOk ? "Resend is configured."
                        : emailNeeded ? "Developer email verification is switched ON but emails can't be sent, so no codes arrive and nothing is enforced."
                        : "Verification codes, password resets and suspension notices can't be emailed.",
                "Add RESEND_API_KEY and RESEND_FROM_ADDRESS (a sender verified in Resend) under Render → Environment, then redeploy."));

        boolean push = this.push.isConfigured();
        c.add(new Check("push", "Closed-app notifications (Web Push)", "WARNING", push,
                push ? "Users can turn on notifications in Settings." : "Off: people only get alerts while S-Chat is open.",
                "Click “Generate keys” below, paste PUSH_VAPID_PUBLIC and PUSH_VAPID_PRIVATE into Render → Environment, redeploy. Optional: PUSH_SUBJECT (a contact URL or mailto:)."));

        boolean origins = !blank("app.otp.ui-origins");
        c.add(new Check("portal-origin", "Developer portal address", "WARNING", origins,
                origins ? "The portal's origin is allowed to call the API."
                        : "OTP_UI_ORIGINS is empty. If you host the developer portal on its own domain, the browser will block its requests.",
                "Set OTP_UI_ORIGINS to the portal's address, e.g. https://developers.yourdomain.com (skip only if the portal is served from the app's own domain)."));

        boolean secrets = !blank("app.dev.hmac-secret") && !blank("app.otp.hmac-secret");
        c.add(new Check("hmac", "Dedicated signing secrets", "WARNING", secrets,
                secrets ? "DEV_HMAC_SECRET and OTP_HMAC_SECRET are set." : "Missing: codes and webhook secrets are protected with a key derived from JWT_SECRET instead of their own.",
                "Set DEV_HMAC_SECRET and OTP_HMAC_SECRET to long random values (openssl rand -base64 48). Don't change them later without a plan: existing webhook secrets depend on DEV_HMAC_SECRET."));

        boolean totpOn = settings.isEnabled(PlatformSettingsService.AUTH_APP), totp = !blank("app.auth.totp-key");
        c.add(new Check("totp-key", "Authenticator-app encryption key", totpOn ? "WARNING" : "INFO", totp,
                totp ? "AUTH_TOTP_KEY is set." : "Not set: authenticator secrets are encrypted with a key derived from JWT_SECRET" + (totpOn ? ", and the authenticator feature is ON." : "."),
                "Set AUTH_TOTP_KEY to a long random value BEFORE users enroll (changing it later locks enrolled users out)."));

        boolean cookie = !"none".equalsIgnoreCase(env.getProperty("app.auth.cookie.same-site", "None"));
        c.add(new Check("cookie", "Sign-in cookie (Safari / iPhone)", "WARNING", cookie,
                cookie ? "The refresh cookie is first-party." : "The refresh cookie is cross-site (SameSite=None). Safari and privacy browsers block it, so those users get signed out on reload.",
                "Serve the app and API from one domain (app.yourdomain.com + api.yourdomain.com), then set AUTH_COOKIE_SAMESITE=Lax. See docs/H3-SAME-SITE-COOKIES.md."));

        boolean turn = !blank("app.turn.urls");
        c.add(new Check("turn", "Calls behind strict networks (TURN)", "WARNING", turn,
                turn ? "A TURN server is configured." : "No TURN server: voice/video calls can fail on many mobile networks.",
                "Run a TURN server (e.g. coturn) and set TURN_URLS and TURN_SHARED_SECRET."));

        boolean ddl = !"update".equalsIgnoreCase(env.getProperty("spring.jpa.hibernate.ddl-auto", "update"));
        c.add(new Check("ddl", "Database schema safety", "WARNING", ddl,
                ddl ? "Schema changes only come from migrations." : "JPA_DDL_AUTO is 'update': Hibernate may alter your production tables on startup.",
                "Once the database is up to date, set JPA_DDL_AUTO=validate."));

        boolean sms = senderOk(RecoveryChannel.SMS);
        c.add(new Check("sms", "SMS / WhatsApp recovery", "INFO", sms,
                sms ? "Twilio is configured." : "Optional: account recovery by SMS or WhatsApp is unavailable.",
                "Add the TWILIO_* variables if you want it."));

        c.add(new Check("single-instance", "Running on one server", "INFO", true,
                "Rate limits and instant session revocation are held in memory, which is correct for a single backend instance.",
                "If you ever run more than one instance, move these to Redis first."));

        int attention = (int) c.stream().filter(x -> !x.ok() && !"INFO".equals(x.severity())).count();
        int critical = (int) c.stream().filter(x -> !x.ok() && "CRITICAL".equals(x.severity())).count();
        return new Overview(attention, critical, c);
    }

    private boolean senderOk(RecoveryChannel ch) { return senders.stream().anyMatch(s -> s.channel() == ch && s.isConfigured()); }
    private boolean blank(String prop) { String v = env.getProperty(prop); return v == null || v.isBlank(); }
}
