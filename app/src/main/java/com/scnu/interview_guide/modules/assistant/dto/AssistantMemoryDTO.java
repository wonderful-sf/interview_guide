package com.scnu.interview_guide.modules.assistant.dto;

import java.util.List;

public record AssistantMemoryDTO(boolean enabled, List<Item> items) {
    public record Item(String key, String text) {}
}
