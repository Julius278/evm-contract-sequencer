package com.julius.sequencer.demo;

import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.julius.sequencer.client.ChainException;

/** Demo deployment written by npm run deploy:demo (contract addresses and demo products). */
@Component
public class DemoDeployment {

	private final DemoProperties properties;
	private final ObjectMapper json = new ObjectMapper();

	public DemoDeployment(DemoProperties properties) {
		this.properties = properties;
	}

	/** Content of the deployment file, null if the file does not exist. */
	public JsonNode read() {
		Path file = Path.of(properties.deploymentFile());
		try {
			return Files.exists(file) ? json.readTree(file.toFile()) : null;
		} catch (Exception e) {
			throw new ChainException("Cannot read demo deployment " + file + ": " + e.getMessage(), e);
		}
	}
}
