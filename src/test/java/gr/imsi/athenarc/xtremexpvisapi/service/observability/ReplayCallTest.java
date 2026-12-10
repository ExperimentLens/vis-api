package gr.imsi.athenarc.xtremexpvisapi.service.observability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ReplayCallTest {

  private static Map<String, Object> msg(String role, Object content) {
    return Map.of("role", role, "content", content);
  }

  @Test
  void sdkPromptBecomesOneUserMessageWithItsTemperature() {
    ReplayCall call =
        ReplayCall.of(Map.of("prompt", "Capital of France?", "model", "ollama/qwen2.5:7b", "temperature", 0.2), null, null);

    assertEquals(List.of(msg("user", "Capital of France?")), call.messages());
    assertEquals(Map.of("temperature", 0.2), call.parameters());
    assertTrue(call.warnings().isEmpty());
  }

  // The SDK's chat examples record both: the real messages win over the flattened prompt.
  @Test
  void recordedMessagesAndAllSettingsAreKept() {
    Map<String, Object> input =
        Map.of(
            "prompt", "System: be brief\nUser: hi",
            "messages", List.of(msg("system", "be brief"), msg("user", "hi")),
            "temperature", 0.0, "max_tokens", 256, "top_p", "0.9");
    ReplayCall call = ReplayCall.of(input, null, null);

    assertEquals(List.of(msg("system", "be brief"), msg("user", "hi")), call.messages());
    assertEquals(Map.of("temperature", 0.0, "max_tokens", 256, "top_p", 0.9), call.parameters());
  }

  // What OpenAI/Anthropic wrappers and OTel record: a bare message list, settings in modelParameters.
  @Test
  void bareMessageListWithLangfuseModelParameters() {
    List<Object> input =
        List.of(msg("developer", "be brief"), msg("user", List.of(Map.of("type", "text", "text", "hi"))));
    ReplayCall call =
        ReplayCall.of(input, Map.of("temperature", "0.7", "max_completion_tokens", "512", "seed", "3"), null);

    assertEquals(List.of(msg("system", "be brief"), msg("user", "hi")), call.messages());
    assertEquals(Map.of("temperature", 0.7, "max_completion_tokens", 512), call.parameters());
  }

  @Test
  void editsReplaceTheRecordedMessagesButKeepTheSettings() {
    Map<String, Object> input = Map.of("messages", List.of(msg("user", "hi")), "temperature", 0.3);

    ReplayCall edited =
        ReplayCall.of(input, null, Map.of("messages", List.of(msg("system", "be formal"), msg("user", "hello"))));
    assertEquals(List.of(msg("system", "be formal"), msg("user", "hello")), edited.messages());
    assertEquals(Map.of("temperature", 0.3), edited.parameters());

    ReplayCall prompt = ReplayCall.of(input, null, Map.of("prompt", "hey"));
    assertEquals(List.of(msg("user", "hey")), prompt.messages());
  }

  @Test
  void whatCantBeResentIsReportedNotDropped() {
    List<Object> messages =
        List.of(
            msg("user", "weather in Paris?"),
            Map.of("role", "assistant", "content", "", "tool_calls", List.of(Map.of("id", "c1"))),
            Map.of("role", "tool", "name", "get_weather", "content", "18C, sunny"),
            msg("user", List.of(Map.of("type", "image_url", "image_url", Map.of("url", "x")))));
    ReplayCall call = ReplayCall.of(Map.of("messages", messages, "tools", List.of(Map.of("name", "get_weather"))), null, null);

    assertEquals(msg("user", "Tool result (get_weather):\n18C, sunny"), call.messages().get(2));
    assertEquals(4, call.warnings().size(), String.join(" | ", call.warnings()));
    assertTrue(call.warnings().stream().anyMatch(w -> w.contains("tools")));
    assertTrue(call.warnings().stream().anyMatch(w -> w.contains("Images")));
  }

  // What the SDK records: messages flattened by messages_to_prompt, sent as separate messages.
  @Test
  void sdkFlattenedPromptIsSplitBackIntoItsMessages() {
    ReplayCall call =
        ReplayCall.of(Map.of("prompt", "system: Be grounded.\n\nuser: Sources:\n\n[1] a\n\nQuestion: x?"), null, null);

    assertEquals(List.of(msg("system", "Be grounded."), msg("user", "Sources:\n\n[1] a\n\nQuestion: x?")), call.messages());
    // A prompt that merely mentions a role later on stays one message.
    assertEquals(
        List.of(msg("user", "Summarise.\n\nuser: said hi")),
        ReplayCall.splitFlattened("Summarise.\n\nuser: said hi"));
  }

  @Test
  void nothingToReplayFailsClearly() {
    assertThrows(IllegalArgumentException.class, () -> ReplayCall.of(null, null, null));
    assertThrows(IllegalArgumentException.class, () -> ReplayCall.of(Map.of("model", "x"), null, null));
  }

  @Test
  void providerBodiesUseEachProvidersNames() {
    List<Map<String, Object>> messages = List.of(msg("system", "be brief"), msg("user", "hi"));

    Map<String, Object> anthropic = LlmClient.anthropicBody(messages, Map.of("temperature", 0.2), "claude-x");
    assertEquals("be brief", anthropic.get("system"));
    assertEquals(List.of(msg("user", "hi")), anthropic.get("messages"));
    assertEquals(1024, anthropic.get("max_tokens"));
    assertEquals(0.2, anthropic.get("temperature"));

    Map<String, Object> openai =
        LlmClient.openaiBody(messages, Map.of("max_completion_tokens", 64, "top_p", 0.9), "gpt-x", false);
    assertEquals(messages, openai.get("messages"));
    assertEquals(64, openai.get("max_completion_tokens"));
    assertEquals(0.9, openai.get("top_p"));

    assertEquals(
        Map.of("temperature", 0.0, "num_predict", 128),
        LlmClient.ollamaOptions(Map.of("temperature", 0.0, "max_tokens", 128)));
  }

  @Test
  void diffUsesTheOutputsText() {
    assertEquals("Paris.", CounterfactualReplayService.outputText(Map.of("role", "assistant", "content", "Paris.")));
    assertEquals("Paris.", CounterfactualReplayService.outputText(Map.of("answer", "Paris.")));
    assertEquals("Paris.", CounterfactualReplayService.outputText("Paris."));
  }
}
