package io.github.julius278.sequencer.web;

import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.github.julius278.sequencer.client.TransactionEncoder;

/**
 * Generic calldata endpoint: encodes a step transaction and resolves reference arguments with eth_call on the
 * given contract. Off by default for security reasons; only registered with
 * {@code sequencer.api.calldata-enabled=true}. Applications can instead implement their own endpoint with the
 * {@link TransactionEncoder} bean.
 */
@RestController
@RequestMapping("${sequencer.api.base-path:/api}")
public class SequencerCalldataController {

	private final TransactionEncoder encoder;

	public SequencerCalldataController(TransactionEncoder encoder) {
		this.encoder = encoder;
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
