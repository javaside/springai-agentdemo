package io.github.javaside.springai.codetui.agent.session;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.SessionEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.List;
import java.util.Set;

/** 旧压缩可能把调用留在归档区、结果留在活动区。只借用原事件，不写入日志。 */
final class ActiveToolRepair {
    private ActiveToolRepair() {}

    static List<SessionEvent> repair(List<SessionEvent> log, List<SessionEvent> active) {
        int boundary = log.size() - 1;
        // 磁盘重载用 EventType.of 重建类型，不能按对象身份判断。
        while (boundary >= 0 && !EventType.COMPACTION.equals(log.get(boundary).getType())) boundary--;
        if (boundary < 0) return active;

        var repaired = new ArrayList<SessionEvent>();
        Set<String> pending = new HashSet<>();
        for (var event : active) {
            if (event.hasMessage() && event.getMessage() instanceof ToolResponseMessage results) {
                if (results.getResponses().isEmpty()) throw unsafe();
                if (pending.isEmpty()) {
                    var call = originalCall(log, boundary, event, results.getResponses().get(0).id());
                    if (active.contains(call) || repaired.contains(call)) throw unsafe();
                    open(call, pending);
                    repaired.add(call);
                }
                for (var result : results.getResponses()) {
                    if (!pending.remove(result.id())) throw unsafe();
                }
            } else if (event.hasMessage()) {
                if (!pending.isEmpty()) throw unsafe();
                if (event.hasToolCalls()) open(event, pending);
            }
            repaired.add(event);
        }
        // 工具续轮加载记忆时，最新调用已落盘，结果仍在本次请求中。仅放行边界后
        // 原日志末尾的在途调用；部分结果、跨边界残组仍拒绝，完整请求另由主模型入口校验。
        if (!pending.isEmpty() && (boundary == log.size() - 1
                || repaired.get(repaired.size() - 1) != log.get(log.size() - 1)
                || !log.get(log.size() - 1).hasToolCalls())) throw unsafe();
        return List.copyOf(repaired);
    }

    private static void open(SessionEvent event, Set<String> pending) {
        for (var call : ((AssistantMessage) event.getMessage()).getToolCalls()) {
            if (call.id() == null || call.id().isBlank() || !pending.add(call.id())) throw unsafe();
        }
    }

    // 仅发现孤儿时才回查全日志。不能用最近一次同名 ID 猜测归属，也不能复用已归档的结果。
    private static SessionEvent originalCall(List<SessionEvent> log, int boundary, SessionEvent first, String id) {
        // 结果可能是边界保留的原事件，也可能在边界和摘要之后才追加。
        int resultIndex = log.indexOf(first);
        // 只有合成摘要能隔开调用和结果；真实 USER 即使正文与摘要提示相同也已换轮。
        for (int i = boundary + 1; i < resultIndex; i++) {
            var between = log.get(i);
            if (between.hasMessage() && !Boolean.TRUE.equals(
                    between.getMetadata().get(SessionEvent.METADATA_SYNTHETIC))) throw unsafe();
        }
        int index = Math.min(boundary, resultIndex) - 1;
        if (index < 0 || !log.get(index).hasToolCalls()) throw unsafe();
        var original = log.get(index);
        Map<String, String> names = new HashMap<>();
        for (var call : ((AssistantMessage) original.getMessage()).getToolCalls()) {
            names.put(call.id(), call.name());
        }
        Set<String> ids = names.keySet();
        if (!ids.contains(id)) throw unsafe();
        Set<String> seen = new HashSet<>();
        for (var event : log) {
            if (!event.hasMessage()) continue;
            if (event != original && event.getMessage() instanceof AssistantMessage assistant) {
                for (var call : assistant.getToolCalls()) {
                    if (ids.contains(call.id())) throw unsafe();
                }
            } else if (event.getMessage() instanceof ToolResponseMessage results) {
                for (var result : results.getResponses()) {
                    if (ids.contains(result.id()) && (!seen.add(result.id())
                            || !Objects.equals(names.get(result.id()), result.name()))) throw unsafe();
                }
            }
        }
        return original;
    }

    private static IllegalStateException unsafe() {
        return new IllegalStateException("旧会话的工具调用与结果无法安全配对，请开启新会话。");
    }
}
