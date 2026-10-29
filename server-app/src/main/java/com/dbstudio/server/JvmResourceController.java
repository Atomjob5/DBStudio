package com.dbstudio.server;

import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/jvm")
public final class JvmResourceController {
    private final JvmResourceService resources;
    public JvmResourceController(JvmResourceService resources) { this.resources = resources; }
    @GetMapping("/metrics") public Map<String, Object> metrics() { return resources.metrics(); }
    @PostMapping("/gc") public ResponseEntity<Map<String, Object>> gc() {
        return ResponseEntity.accepted().body(resources.requestGc());
    }
}
