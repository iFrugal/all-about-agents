package com.lazydevs.agents.server.api;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.lazydevs.agents.server.tenancy.BrowserSignIn;

/**
 * The web UI's settings, read before anyone is signed in, so only public values belong here. Takes the place of the
 * static config.json that a UI on its own host uses.
 */
@RestController
@ConditionalOnProperty(name = "agents.ui.enabled", havingValue = "true", matchIfMissing = true)
public class UiConfigController {

    private final Map<String, Object> config = new LinkedHashMap<>();

    public UiConfigController(BrowserSignIn signIn) {
        config.put("apiBaseUrl", "");
        signIn.settings().ifPresent(s -> config.put("signIn", s));
    }

    @GetMapping("/config.json")
    ResponseEntity<Map<String, Object>> config() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(config);
    }
}
