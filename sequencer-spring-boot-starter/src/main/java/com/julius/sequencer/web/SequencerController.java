package com.julius.sequencer.web;

import java.util.List;
import java.util.Map;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.julius.sequencer.client.SequencerClient;
import com.julius.sequencer.client.TransactionEncoder;

/**
 * Routes the sequencer answer of a product to the frontend. The backend does not interpret it:
 * possibilities, roles, conditions and suggested values are defined by the contracts.
 * Path prefix: {@code sequencer.api.base-path} (default /api).
 */
@RestController
@RequestMapping("${sequencer.api.base-path:/api}")
public class SequencerController {

	private final SequencerClient client;
	private final TransactionEncoder encoder;

	public SequencerController(SequencerClient client, TransactionEncoder encoder) {
		this.client = client;
		this.encoder = encoder;
	}

	/**
	 * Possible and next steps of the product for the caller: XML rendered on chain by its sequencer.
	 * onlyEnabled=true leaves out the steps the caller cannot execute now (default: all steps of the state).
	 */
	@GetMapping(value = { "/contracts/{address}/steps", "/contracts/{address}/steps.xml" }, produces = MediaType.APPLICATION_XML_VALUE)
	public String steps(@PathVariable String address, @RequestParam(required = false) String caller,
			@RequestParam(defaultValue = "false") boolean onlyEnabled) {
		return client.stepsXml(address, caller, onlyEnabled);
	}

	/** The sequencer that evaluates the product (product.sequencer(), else the configured one). */
	@GetMapping("/contracts/{address}/sequencer")
	public Map<String, String> sequencer(@PathVariable String address) {
		return Map.of("product", address, "sequencer", client.sequencerOf(address));
	}

	/** @param args values, or references {"evmstate:call": "..."} that are read from {@code to} */
	public record CalldataRequest(String to, String transact, List<Object> args) {
	}

	/** ABI-encodes a transaction from the "transact" signature of a step and its arguments (for a wallet). */
	@PostMapping("/calldata")
	public Map<String, String> calldata(@RequestBody CalldataRequest request) {
		return Map.of("to", request.to(), "transact", request.transact(),
				"data", encoder.encode(request.to(), request.transact(), request.args()));
	}
}
