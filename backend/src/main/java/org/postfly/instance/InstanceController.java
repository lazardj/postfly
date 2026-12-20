package org.postfly.instance;

import org.postfly.retention.RetentionSettings;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * What the web app has to know of the instance that it runs on: its version, the address that the
 * URL of a source starts with, and how long it keeps an event. A signed-in user and an API key can
 * both read it.
 */
@RestController
@RequestMapping("/api/instance")
class InstanceController {

    private final InstanceView instance;

    InstanceController(
            @Value("${postfly.version}") String version,
            PublicUrl publicUrl,
            RetentionSettings retention) {
        this.instance = new InstanceView(version, publicUrl.value(), retention.days());
    }

    @GetMapping
    InstanceView getInstance() {
        return instance;
    }
}
