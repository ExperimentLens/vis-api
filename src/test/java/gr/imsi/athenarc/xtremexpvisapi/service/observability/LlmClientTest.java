package gr.imsi.athenarc.xtremexpvisapi.service.observability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Map;
import org.junit.jupiter.api.Test;

class LlmClientTest {

  @Test
  void explicitProviderPrefixWins() {
    assertEquals("openai/gpt-4o-mini", LlmClient.resolve("openai/gpt-4o-mini", "anthropic"));
    assertEquals("anthropic/claude-sonnet-5-5", LlmClient.resolve("Anthropic/claude-sonnet-5-5", null));
    assertEquals("ollama/llama3.2", LlmClient.resolve("ollama/llama3.2", null));
  }

  // What OpenAI/Anthropic SDK wrappers and OTel instrumentation record: no provider prefix.
  @Test
  void bareHostedModelsRouteToTheirProvider() {
    assertEquals("openai/gpt-4o-mini", LlmClient.resolve("gpt-4o-mini", null));
    assertEquals("openai/gpt-4o-mini-2024-07-18", LlmClient.resolve("gpt-4o-mini-2024-07-18", null));
    assertEquals("openai/o3-mini", LlmClient.resolve("o3-mini", null));
    assertEquals("anthropic/claude-3-5-sonnet-20241022", LlmClient.resolve("claude-3-5-sonnet-20241022", null));
  }

  @Test
  void ollamaTagsStayOnOllama() {
    assertEquals("ollama/llama3.2", LlmClient.resolve("llama3.2", null));
    assertEquals("ollama/qwen2.5:7b", LlmClient.resolve("qwen2.5:7b", null));
    assertEquals("ollama/gpt-oss:20b", LlmClient.resolve("gpt-oss:20b", null));
    assertEquals("ollama/gpt-oss", LlmClient.resolve("gpt-oss", null));
    // An unknown prefix (a HF-style repo id) is not a provider.
    assertEquals("ollama/meta-llama/Llama-3", LlmClient.resolve("meta-llama/Llama-3", null));
  }

  @Test
  void recordedProviderBeatsTheNameGuess() {
    // A fine-tune served through an OpenAI-compatible endpoint has a name no rule would recognise.
    assertEquals("openai/my-finetune", LlmClient.resolve("my-finetune", "openai"));
    assertEquals("ollama/gpt-4o-mini", LlmClient.resolve("gpt-4o-mini", "ollama"));
    // A provider we can't call is ignored, not trusted.
    assertEquals("openai/gpt-4o", LlmClient.resolve("gpt-4o", "azure.ai.openai"));
  }

  @Test
  void providerHintIsReadFromFlatOrNestedMetadata() {
    assertEquals("openai", CounterfactualReplayService.providerHint(Map.of("gen_ai.system", "openai")));
    assertEquals(
        "anthropic",
        CounterfactualReplayService.providerHint(
            Map.of("attributes", Map.of("gen_ai.provider.name", "anthropic"))));
    assertNull(CounterfactualReplayService.providerHint(Map.of("foo", "bar")));
    assertNull(CounterfactualReplayService.providerHint(null));
  }
}
