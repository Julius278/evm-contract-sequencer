package io.github.julius278.sequencer.abi;

import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.web3j.crypto.Hash;
import org.web3j.utils.Numeric;

/**
 * A function in evmstate:call notation, e.g. {@code balanceOf(address)(uint256)}, or a transaction
 * signature without outputs, e.g. {@code inceptTrade(address,string,int256,int256,string)}.
 * Tuples are not supported.
 */
public record EvmCall(String name, List<String> inputs, List<String> outputs) {

	private static final Pattern PATTERN = Pattern.compile("^(\\w+)\\(([^()]*)\\)(?:\\(([^()]*)\\))?$");

	public static EvmCall parse(String notation) {
		Matcher m = PATTERN.matcher(notation == null ? "" : notation.replace(" ", ""));
		if (!m.matches()) {
			throw new IllegalArgumentException("Invalid function notation '" + notation + "', expected name(inputs)(outputs)");
		}
		return new EvmCall(m.group(1), split(m.group(2)), split(m.group(3)));
	}

	private static List<String> split(String types) {
		return types == null || types.isEmpty() ? List.of() : Arrays.asList(types.split(","));
	}

	/** Canonical signature used for the selector, e.g. {@code balanceOf(address)}. */
	public String signature() {
		return name + "(" + String.join(",", inputs) + ")";
	}

	public byte[] selector() {
		return Arrays.copyOf(Numeric.hexStringToByteArray(Hash.sha3String(signature())), 4);
	}

	public String selectorHex() {
		return Numeric.toHexString(selector());
	}

	@Override
	public String toString() {
		return signature() + "(" + String.join(",", outputs) + ")";
	}
}
