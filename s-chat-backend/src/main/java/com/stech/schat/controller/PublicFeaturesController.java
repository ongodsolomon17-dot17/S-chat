package com.stech.schat.controller;

import com.stech.schat.service.DeveloperEmailService;
import com.stech.schat.service.PlatformSettingsService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Lets the frontends know which optional features are switched on (no secrets here). */
@RestController
@RequestMapping("/api/public")
public class PublicFeaturesController {

    private final PlatformSettingsService settings;
    private final DeveloperEmailService devEmail;

    public PublicFeaturesController(PlatformSettingsService settings, DeveloperEmailService devEmail) {
        this.settings = settings;
        this.devEmail = devEmail;
    }

    @GetMapping("/features")
    public Map<String, Boolean> features() {
        return Map.of(
                "devEmailVerification", settings.isEnabled(PlatformSettingsService.DEV_EMAIL) && devEmail.emailAvailable(),
                "authenticatorApp", settings.isEnabled(PlatformSettingsService.AUTH_APP));
    }
}
