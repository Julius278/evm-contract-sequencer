package com.julius.sequencer.chain;

import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.julius.sequencer.config.SequencerProperties;

/** Demo deployment written by npm run deploy:demo (contract addresses and demo targets). */
@Component
public class SequencerContext {

	private final SequencerProperties properties;
	private final ObjectMapper json = new ObjectMapper();

	public SequencerContext(SequencerProperties properties) {
		this.properties = properties;
	}

	/** Content of the demo deployment file, null if demo mode is off or the file does not exist. */
	public JsonNode demoDeployment() {
		if (!properties.demo().enabled()) {
			return null;
		}
		Path file = Path.of(properties.demo().deploymentFile());
		try {
			return Files.exists(file) ? json.readTree(file.toFile()) : null;
		} catch (Exception e) {
			throw new ChainException("Cannot read demo deployment " + file + ": " + e.getMessage(), e);
		}
	}
}
