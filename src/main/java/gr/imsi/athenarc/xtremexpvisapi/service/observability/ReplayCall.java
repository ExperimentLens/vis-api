package gr.imsi.athenarc.xtremexpvisapi.service.observability;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The LLM call a replay sends: the observation's messages (or its prompt, as one user message)
 * with the user's edits applied, and the sampling settings the original call recorded. What
 * can't be resent as it was (tool definitions, tool results, images) is reported in {@code
 * warnings} rather than silently dropped.
 *
 * <p>Inputs seen in practice: the SDK's {@code {"prompt": ..., "model": ..., "temperature": ...}},
 * optionally with {@code "messages"}; and a bare list of {@code {"role", "content"}} messages, as
 * the OpenAI/Anthropic wrappers and OpenTelemetry instrumentation record it.
 */
public record ReplayCall(List<Map<String, Object>> messages, Map<String, Object> parameters, List<String> warnings) {

  // Sampling settings a replay resends, under the name the call recorded (an OpenAI call that
  // used max_completion_tokens gets max_completion_tokens back).
  private static final List<String> SAMPLING_KEYS =
      List.of("temperature", "top_p", "max_tokens", "max_completion_tokens");
  private static final Map<String, String> SAMPLING_ALIASES =
      Map.of("maxTokens", "max_tokens", "topP", "top_p", "max_output_tokens", "max_tokens", "num_predict", "max_tokens");
  // The SDK's messages_to_prompt: "system: ...\n\nuser: ...", one block per message.
  private static final Pattern FLATTENED_ROLE =
      Pattern.compile("(?:^|\n\n)(system|developer|user|assistant|tool): ");
  // Recorded settings that change what the model returns but that a text replay can't resend.
  private static final List<String> NOT_RESENT = List.of("tools", "functions", "tool_choice", "response_format");

  /** Builds the call for {@code observationInput}, with the {@code overrides} the user made. */
  @SuppressWarnings("unchecked")
  public static ReplayCall of(Object observationInput, Object modelParameters, Map<String, Object> overrides) {
    Map<String, Object> edits = overrides == null ? Map.of() : overrides;
    Set<String> warnings = new LinkedHashSet<>();

    List<?> rawMessages;
    if (edits.get("messages") instanceof List<?> edited) {
      rawMessages = edited;
    } else if (edits.get("prompt") instanceof String edited) {
      rawMessages = List.of(Map.of("role", "user", "content", edited));
    } else {
      rawMessages = messagesOf(observationInput);
      if (rawMessages == null) {
        String prompt = promptOf(observationInput);
        if (prompt == null) {
          throw new IllegalArgumentException(
              "The observation's input has neither messages nor a prompt to replay");
        }
        rawMessages = splitFlattened(prompt);
      }
    }

    List<Map<String, Object>> messages = new ArrayList<>();
    for (Object raw : rawMessages) {
      if (!(raw instanceof Map<?, ?> message)) {
        throw new IllegalArgumentException("Every message needs a role and content");
      }
      messages.add(normalize((Map<String, Object>) message, warnings));
    }
    if (messages.isEmpty()) {
      throw new IllegalArgumentException("There are no messages to replay");
    }

    Map<String, Object> inputMap = observationInput instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    Map<String, Object> recorded = modelParameters instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    Map<String, Object> parameters = new LinkedHashMap<>();
    // Langfuse's modelParameters is the instrumentation's own record; the SDK puts the same
    // settings in the input.
    for (Map<String, Object> source : List.of(recorded, inputMap)) {
      for (Map.Entry<String, Object> e : source.entrySet()) {
        String key = SAMPLING_ALIASES.getOrDefault(e.getKey(), e.getKey());
        Double value = number(e.getValue());
        if (SAMPLING_KEYS.contains(key) && value != null && !parameters.containsKey(key)) {
          parameters.put(key, key.contains("tokens") ? (Object) value.intValue() : value);
        }
      }
      for (String key : NOT_RESENT) {
        if (source.get(key) != null) {
          warnings.add("Not resent: the original call's " + key + ". The replay can only answer in text.");
        }
      }
    }
    return new ReplayCall(messages, parameters, new ArrayList<>(warnings));
  }

  @SuppressWarnings("unchecked")
  static List<?> messagesOf(Object input) {
    Object candidate = input instanceof Map<?, ?> m ? ((Map<String, Object>) m).get("messages") : input;
    if (candidate instanceof List<?> list
        && !list.isEmpty()
        && list.stream().allMatch(item -> item instanceof Map<?, ?> msg && msg.get("role") instanceof String)) {
      return list;
    }
    return null;
  }

  /**
   * The messages behind a prompt the SDK flattened with messages_to_prompt, so the replay sends
   * the system prompt as a system message again; any other prompt is one user message.
   */
  static List<Map<String, Object>> splitFlattened(String prompt) {
    Matcher m = FLATTENED_ROLE.matcher(prompt);
    List<Map<String, Object>> messages = new ArrayList<>();
    if (!m.find() || m.start() != 0) {
      return List.of(Map.of("role", "user", "content", prompt));
    }
    String role = m.group(1);
    int contentStart = m.end();
    while (m.find()) {
      messages.add(Map.of("role", role, "content", prompt.substring(contentStart, m.start())));
      role = m.group(1);
      contentStart = m.end();
    }
    messages.add(Map.of("role", role, "content", prompt.substring(contentStart)));
    return messages;
  }

  @SuppressWarnings("unchecked")
  private static String promptOf(Object input) {
    if (input instanceof String s && !s.isBlank()) {
      return s;
    }
    if (input instanceof Map<?, ?> m && ((Map<String, Object>) m).get("prompt") instanceof String s && !s.isBlank()) {
      return s;
    }
    return null;
  }

  private static Map<String, Object> normalize(Map<String, Object> message, Set<String> warnings) {
    String role = message.get("role") instanceof String r ? r.toLowerCase() : "user";
    String content = text(message.get("content"), warnings);

    switch (role) {
      case "system", "user", "assistant" -> {}
      // OpenAI's newer name for the system prompt.
      case "developer" -> role = "system";
      // A tool's result only makes sense to the model next to the call that asked for it, which a
      // text replay can't resend; keep the result as text so the model still sees it.
      case "tool", "function", "ipython" -> {
        warnings.add("Tool results were sent as user messages, without the tool calls that produced them.");
        String name = message.get("name") instanceof String n ? " (" + n + ")" : "";
        content = "Tool result" + name + ":\n" + content;
        role = "user";
      }
      default -> {
        warnings.add("Messages with role '" + role + "' were sent as user messages.");
        role = "user";
      }
    }
    if (message.get("tool_calls") != null) {
      warnings.add("The assistant's tool calls weren't resent; only their text was.");
    }
    return Map.of("role", role, "content", content);
  }

  /** Message content as text: a string, or the text parts of a content-part list. */
  @SuppressWarnings("unchecked")
  static String text(Object content, Set<String> warnings) {
    if (content == null) {
      return "";
    }
    if (content instanceof String s) {
      return s;
    }
    if (content instanceof List<?> parts) {
      StringBuilder text = new StringBuilder();
      for (Object part : parts) {
        if (part instanceof String s) {
          text.append(s);
        } else if (part instanceof Map<?, ?> p && ((Map<String, Object>) p).get("text") instanceof String s) {
          text.append(text.isEmpty() ? "" : "\n").append(s);
        } else {
          warnings.add("Images and other non-text parts of the messages weren't resent.");
        }
      }
      return text.toString();
    }
    return String.valueOf(content);
  }

  private static Double number(Object value) {
    if (value instanceof Number n) {
      return n.doubleValue();
    }
    if (value instanceof String s) {
      try {
        return Double.parseDouble(s.trim());
      } catch (NumberFormatException e) {
        return null;
      }
    }
    return null;
  }
}
