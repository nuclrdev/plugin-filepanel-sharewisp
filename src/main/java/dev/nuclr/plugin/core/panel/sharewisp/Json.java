package dev.nuclr.plugin.core.panel.sharewisp;

import java.io.IOException;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** The API's JSON: unknown fields ignored, so a newer server never breaks an older Commander. */
final class Json {

	private static final ObjectMapper MAPPER = JsonMapper.builder()
			.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

	private Json() {
	}

	static String write(Object value) {
		return MAPPER.writeValueAsString(value);
	}

	static <T> T read(String json, Class<T> type) throws IOException {
		try {
			return MAPPER.readValue(json, type);
		} catch (RuntimeException e) {
			throw new IOException(e.getMessage(), e);
		}
	}
}
