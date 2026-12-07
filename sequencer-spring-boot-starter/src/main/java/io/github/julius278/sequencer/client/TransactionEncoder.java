package io.github.julius278.sequencer.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import io.github.julius278.sequencer.abi.CalldataEncoder;

/**
 * Encodes the calldata of a step. Arguments are plain values or references
 * {@code {"evmstate:call": "securityData()(string)"}}, which are read from the target contract just
 * before encoding - so values the workflow marks as reference (e.g. product terms) never travel
 * through the XML or the frontend. A reference may name the contract to read from with {@code "at"},
 * e.g. the product while the step is sent to another contract (step callee); default is {@code to}.
 */
public class TransactionEncoder {

	public static final String REFERENCE_KEY = "evmstate:call";
	public static final String AT_KEY = "at";

	private final ChainCalls calls;

	public TransactionEncoder(ChainCalls calls) {
		this.calls = calls;
	}

	public String encode(String to, String transact, List<Object> args) {
		return CalldataEncoder.encode(transact, resolve(to, args));
	}

	List<Object> resolve(String to, List<Object> args) {
		List<Object> resolved = new ArrayList<>();
		for (Object arg : args == null ? List.of() : args) {
			if (arg instanceof Map<?, ?> map && map.get(REFERENCE_KEY) != null) {
				Object at = map.get(AT_KEY);
				resolved.add(calls.read(at != null ? String.valueOf(at) : to, String.valueOf(map.get(REFERENCE_KEY))));
			} else {
				resolved.add(arg);
			}
		}
		return resolved;
	}
}
