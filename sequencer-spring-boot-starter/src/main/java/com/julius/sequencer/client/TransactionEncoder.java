package com.julius.sequencer.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.julius.sequencer.abi.CalldataEncoder;

/**
 * Encodes the calldata of a step. Arguments are plain values or references
 * {@code {"evmstate:call": "securityData()(string)"}}, which are read from the target contract just
 * before encoding - so values the workflow marks as reference (e.g. product terms) never travel
 * through the XML or the frontend.
 */
public class TransactionEncoder {

	public static final String REFERENCE_KEY = "evmstate:call";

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
				resolved.add(calls.read(to, String.valueOf(map.get(REFERENCE_KEY))));
			} else {
				resolved.add(arg);
			}
		}
		return resolved;
	}
}
