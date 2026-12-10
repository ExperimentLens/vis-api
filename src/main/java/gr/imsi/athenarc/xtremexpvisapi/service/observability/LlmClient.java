package gr.imsi.athenarc.xtremexpvisapi.service.observability;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

/**
 * Routes LLM calls (judge, replay) to a provider by the model's prefix, using the same
 * {@code <provider>/<model>} naming as the SDK (litellm): {@code anthropic/claude-sonnet-5-5},
 * {@code openai/gpt-4o-mini}, {@code ollama/llama3.2}. A bare name, as OpenAI/Anthropic wrappers
 * and OpenTelemetry instrumentation record it, is routed by {@link #resolveModel}.
 * {@code openai/} works with any OpenAI-compatible server via {@code openai.api.url}.
 */
@Component
public class LlmClient {

  private static final String ANTHROPIC_VERSION = "2023-06-01";
  // Anthropic requires max_tokens; used when the recorded call didn't set one.
  private static final int DEFAULT_MAX_TOKENS = 1024;
  private static final Set<String> PROVIDERS = Set.of("anthropic", "openai", "ollama");
  // OpenAI's hosted families. gpt-oss is an open-weights model people run on Ollama.
  private static final Pattern OPENAI_MODEL =
      Pattern.compile("^(gpt-(?!oss)|chatgpt-|o\\d|text-|davinci|babbage)", Pattern.CASE_INSENSITIVE);

  private final OllamaClient ollamaClient;
  private final RestTemplate restTemplate;
  private final String defaultJudgeModel;
  private final String anthropicUrl;
  private final String anthropicKey;
  private final String openaiUrl;
  private final String openaiKey;

  public LlmClient(
      OllamaClient ollamaClient,
      RestTemplateBuilder restTemplateBuilder,
      @Value("${llm.judge.model:}") String judgeModel,
      @Value("${ollama.api.model:llama3.2}") String ollamaModel,
      @Value("${anthropic.api.url:https://api.anthropic.com}") String anthropicUrl,
      @Value("${anthropic.api.key:${ANTHROPIC_API_KEY:}}") String anthropicKey,
      @Value("${openai.api.url:https://api.openai.com/v1}") String openaiUrl,
      @Value("${openai.api.key:${OPENAI_API_KEY:}}") String openaiKey) {
    this.ollamaClient = ollamaClient;
    this.restTemplate =
        restTemplateBuilder
            .connectTimeout(Duration.ofSeconds(5))
            .readTimeout(Duration.ofSeconds(120))
            .build();
    this.defaultJudgeModel = judgeModel.isBlank() ? "ollama/" + ollamaModel : judgeModel;
    this.anthropicUrl = stripSlash(anthropicUrl);
    this.anthropicKey = anthropicKey;
    this.openaiUrl = stripSlash(openaiUrl);
    this.openaiKey = openaiKey;
  }

  public String getDefaultJudgeModel() {
    return defaultJudgeModel;
  }

  public boolean isAnthropicConfigured() {
    return !anthropicKey.isBlank();
  }

  public boolean isOpenaiConfigured() {
    return !openaiKey.isBlank();
  }

  public String getOpenaiUrl() {
    return openaiUrl;
  }

  /**
   * The {@code <provider>/<model>} a call will run on. An explicit, known prefix wins; then the
   * provider the trace recorded (OpenTelemetry's {@code gen_ai.system}); then the model family
   * ({@code claude-*} is Anthropic, {@code gpt-4o} is OpenAI); anything else is an Ollama tag.
   */
  public String resolveModel(String model, String providerHint) {
    return resolve(model == null || model.isBlank() ? defaultJudgeModel : model.trim(), providerHint);
  }

  static String resolve(String model, String providerHint) {
    int slash = model.indexOf('/');
    if (slash > 0 && PROVIDERS.contains(model.substring(0, slash).toLowerCase())) {
      return model.substring(0, slash).toLowerCase() + model.substring(slash);
    }
    String hint = providerHint == null ? "" : providerHint.trim().toLowerCase();
    if (PROVIDERS.contains(hint)) {
      return hint + "/" + model;
    }
    // A ":tag" (llama3.2:latest, gpt-oss:20b) is Ollama's naming, whatever the family.
    if (!model.contains(":")) {
      if (model.toLowerCase().startsWith("claude")) {
        return "anthropic/" + model;
      }
      if (OPENAI_MODEL.matcher(model).find()) {
        return "openai/" + model;
      }
    }
    return "ollama/" + model;
  }

  /**
   * A chat call as an observation recorded it, for replay: {@code messages} of role and text
   * content, and the sampling {@code parameters} it was made with (temperature, top_p,
   * max_tokens or max_completion_tokens), sent to each provider in its own form.
   */
  public String chat(
      List<Map<String, Object>> messages, Map<String, Object> parameters, String model, String providerHint) {
    String resolved = resolveModel(model, providerHint);
    return switch (provider(resolved)) {
      case "anthropic" -> anthropic(anthropicBody(messages, parameters, bareName(resolved)));
      case "openai" -> openai(openaiBody(messages, parameters, bareName(resolved), false));
      default -> ollamaClient.chat(messages, ollamaOptions(parameters), bareName(resolved));
    };
  }

  /** System + user call whose reply must be one JSON object (judge-style calls). */
  public String chatJson(String systemPrompt, String userPrompt, String model) {
    String resolved = resolveModel(model, null);
    List<Map<String, Object>> messages =
        List.of(Map.of("role", "system", "content", systemPrompt), Map.of("role", "user", "content", userPrompt));
    return switch (provider(resolved)) {
      case "anthropic" -> extractJsonObject(anthropic(anthropicBody(messages, Map.of(), bareName(resolved))));
      case "openai" -> extractJsonObject(openai(openaiBody(messages, Map.of(), bareName(resolved), true)));
      default -> ollamaClient.chatJson(systemPrompt, userPrompt, bareName(resolved));
    };
  }

  /** Anthropic takes the system prompt apart from the messages and requires max_tokens. */
  static Map<String, Object> anthropicBody(
      List<Map<String, Object>> messages, Map<String, Object> parameters, String model) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("model", model);
    Object maxTokens = parameters.getOrDefault("max_tokens", parameters.get("max_completion_tokens"));
    body.put("max_tokens", maxTokens == null ? DEFAULT_MAX_TOKENS : maxTokens);
    String system =
        messages.stream()
            .filter(m -> "system".equals(m.get("role")))
            .map(m -> String.valueOf(m.get("content")))
            .collect(Collectors.joining("\n\n"));
    if (!system.isEmpty()) {
      body.put("system", system);
    }
    body.put("messages", messages.stream().filter(m -> !"system".equals(m.get("role"))).toList());
    copy(parameters, body, "temperature", "top_p");
    return body;
  }

  /** OpenAI gets the settings under the names the call recorded them with. */
  static Map<String, Object> openaiBody(
      List<Map<String, Object>> messages, Map<String, Object> parameters, String model, boolean json) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("model", model);
    body.put("messages", messages);
    copy(parameters, body, "temperature", "top_p", "max_tokens", "max_completion_tokens");
    if (json) {
      body.put("response_format", Map.of("type", "json_object"));
    }
    return body;
  }

  /** Ollama's names for the same settings. */
  static Map<String, Object> ollamaOptions(Map<String, Object> parameters) {
    Map<String, Object> options = new LinkedHashMap<>();
    copy(parameters, options, "temperature", "top_p");
    Object maxTokens = parameters.getOrDefault("max_tokens", parameters.get("max_completion_tokens"));
    if (maxTokens != null) {
      options.put("num_predict", maxTokens);
    }
    return options;
  }

  private static void copy(Map<String, Object> from, Map<String, Object> to, String... keys) {
    for (String key : keys) {
      if (from.get(key) != null) {
        to.put(key, from.get(key));
      }
    }
  }

  /** Lists models to prove the key/URL work; throws on failure. */
  public void ping(String provider) {
    switch (provider) {
      case "anthropic" -> {
        requireKey(anthropicKey, "ANTHROPIC_API_KEY");
        restTemplate.exchange(
            anthropicUrl + "/v1/models", HttpMethod.GET, new HttpEntity<>(anthropicHeaders()), Map.class);
      }
      case "openai" -> {
        requireKey(openaiKey, "OPENAI_API_KEY");
        restTemplate.exchange(
            openaiUrl + "/models", HttpMethod.GET, new HttpEntity<>(openaiHeaders()), Map.class);
      }
      default -> throw new IllegalArgumentException("Unknown provider " + provider);
    }
  }

  private String anthropic(Map<String, Object> body) {
    requireKey(anthropicKey, "ANTHROPIC_API_KEY");
    Object model = body.get("model");

    @SuppressWarnings("unchecked")
    Map<String, Object> response =
        restTemplate.postForObject(
            anthropicUrl + "/v1/messages", new HttpEntity<>(body, anthropicHeaders()), Map.class);

    Object content = response == null ? null : response.get("content");
    if (content instanceof List<?> blocks) {
      StringBuilder text = new StringBuilder();
      for (Object block : blocks) {
        if (block instanceof Map<?, ?> b && "text".equals(b.get("type"))) {
          text.append(b.get("text"));
        }
      }
      return text.toString();
    }
    throw new IllegalStateException("Anthropic returned no content for model " + model);
  }

  private String openai(Map<String, Object> body) {
    requireKey(openaiKey, "OPENAI_API_KEY");
    Object model = body.get("model");

    @SuppressWarnings("unchecked")
    Map<String, Object> response =
        restTemplate.postForObject(
            openaiUrl + "/chat/completions", new HttpEntity<>(body, openaiHeaders()), Map.class);

    if (response != null
        && response.get("choices") instanceof List<?> choices
        && !choices.isEmpty()
        && choices.get(0) instanceof Map<?, ?> choice
        && choice.get("message") instanceof Map<?, ?> message
        && message.get("content") != null) {
      return String.valueOf(message.get("content"));
    }
    throw new IllegalStateException("OpenAI-compatible server returned no message for model " + model);
  }

  private HttpHeaders anthropicHeaders() {
    HttpHeaders headers = new HttpHeaders();
    headers.set("x-api-key", anthropicKey);
    headers.set("anthropic-version", ANTHROPIC_VERSION);
    return headers;
  }

  private HttpHeaders openaiHeaders() {
    HttpHeaders headers = new HttpHeaders();
    headers.setBearerAuth(openaiKey);
    return headers;
  }

  static String provider(String model) {
    int slash = model.indexOf('/');
    return slash < 0 ? "ollama" : model.substring(0, slash).toLowerCase();
  }

  private static String bareName(String model) {
    return model.substring(model.indexOf('/') + 1);
  }

  // Hosted models without a strict JSON mode sometimes wrap the object in prose or a code fence.
  static String extractJsonObject(String text) {
    int start = text.indexOf('{');
    int end = text.lastIndexOf('}');
    return start >= 0 && end > start ? text.substring(start, end + 1) : text;
  }

  private static void requireKey(String key, String envName) {
    if (key == null || key.isBlank()) {
      throw new IllegalStateException(envName + " is not set on vis-api");
    }
  }

  private static String stripSlash(String url) {
    return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
  }
}
