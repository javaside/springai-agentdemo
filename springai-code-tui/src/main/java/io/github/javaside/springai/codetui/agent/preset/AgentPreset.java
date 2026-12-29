package io.github.javaside.springai.codetui.agent.preset;

import io.github.javaside.springai.codetui.agent.discovery.ToolPlanner.Preferences;
import java.util.*;

/** include 缺省表示不限制；显式空集合不能退化为全量授权。 */
public record AgentPreset(String id, String name, String description, int order, String instructions,
        String environment, boolean gitStatus, boolean memory, boolean recall,
        Selection skills, Selection subagents, Selection tools, Set<String> exclude, Preferences preferences) {
    public AgentPreset { exclude = Set.copyOf(exclude); }
    public record Selection(boolean enabled, Optional<Set<String>> include) {
        public Selection { include = include.map(Set::copyOf); }
        public boolean permits(String name) { return enabled && include.map(s -> s.contains(name)).orElse(true); }
        public boolean active() { return enabled && include.map(s -> !s.isEmpty()).orElse(true); }
    }
    public boolean allows(String name) {
        if (name.equals("ToolSearch")) return true;
        if (!tools.permits(name) || exclude.contains(name)) return false;
        return switch (name) {
            case "MemoryCreate", "MemoryView", "MemoryDelete", "MemoryRename", "MemoryInsert", "MemoryStrReplace" -> memory;
            case "conversation_search" -> recall;
            case "Skill" -> skills.active();
            case "Task", "ParallelTasks", "TaskOutput", "ListTasks" -> subagents.active();
            default -> true;
        };
    }
}
