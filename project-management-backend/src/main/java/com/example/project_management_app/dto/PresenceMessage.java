package com.example.project_management_app.dto;

import java.util.List;

public record PresenceMessage(String type, long revision, List<UserPresence> users) {
    public record UserPresence(Long userId, boolean isOnline, String lastActivity) {}
}
