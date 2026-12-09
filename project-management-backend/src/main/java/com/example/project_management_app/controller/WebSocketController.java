package com.example.project_management_app.controller;

import org.springframework.messaging.handler.annotation.MessageMapping;
import com.example.project_management_app.dto.PresenceMessage;
import com.example.project_management_app.service.PresenceService;
import org.springframework.messaging.simp.annotation.SendToUser;
import org.springframework.stereotype.Controller;

import java.security.Principal;

@Controller
public class WebSocketController {

    private final PresenceService presenceService;

    public WebSocketController(PresenceService presenceService) {
        this.presenceService = presenceService;
    }

    @MessageMapping("/heartbeat")
    public void handleHeartbeat(Principal principal) {
        presenceService.activity(principal);
    }

    @MessageMapping("/ping")
    public void handlePing(Principal principal) {
        presenceService.activity(principal);
    }

    @MessageMapping("/presence.snapshot")
    @SendToUser(value = "/queue/presence", broadcast = false)
    public PresenceMessage snapshot(Principal principal) {
        return presenceService.snapshot(principal);
    }
}
