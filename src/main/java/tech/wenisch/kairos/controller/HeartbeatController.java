package tech.wenisch.kairos.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;
import tech.wenisch.kairos.service.HeartbeatService;

/** Endpoint the monitored jobs call. The token in the path is the only credential. */
@RestController
@RequiredArgsConstructor
public class HeartbeatController {

    private final HeartbeatService heartbeatService;

    @RequestMapping(value = "/api/heartbeat/{token}", method = {RequestMethod.GET, RequestMethod.POST})
    public ResponseEntity<String> heartbeat(@PathVariable String token) {
        return heartbeatService.receive(token)
                ? ResponseEntity.ok("OK")
                // Same answer for unknown, disabled and malformed tokens.
                : ResponseEntity.status(404).body("Not found");
    }
}
