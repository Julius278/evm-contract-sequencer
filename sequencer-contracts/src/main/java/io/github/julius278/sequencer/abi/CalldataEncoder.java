package io.github.julius278.sequencer.abi;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

import org.web3j.abi.FunctionEncoder;
import org.web3j.abi.datatypes.AbiTypes;
import org.web3j.abi.datatypes.Address;
import org.web3j.abi.datatypes.Bool;
import org.web3j.abi.datatypes.DynamicBytes;
import org.web3j.abi.datatypes.Function;
import org.web3j.abi.datatypes.Type;
import org.web3j.abi.datatypes.Utf8String;
import org.web3j.utils.Numeric;


/** ABI-encodes the transaction of a step ("transact" signature + arguments as strings/numbers). */
public final class CalldataEncoder {

	private CalldataEncoder() {
	}

	public static String encode(String transact, List<?> args) {
		EvmCall call = EvmCall.parse(transact);
		List<?> values = args == null ? List.of() : args;
		if (values.size() != call.inputs().size()) {
			throw new IllegalArgumentException(transact + " expects " + call.inputs().size() + " arguments, got " + values.size());
		}
		List<Type> inputs = new ArrayList<>();
		for (int i = 0; i < values.size(); i++) {
			inputs.add(toType(call.inputs().get(i), values.get(i)));
		}
		return FunctionEncoder.encode(new Function(call.name(), inputs, List.of()));
	}

	@SuppressWarnings("unchecked")
	/** Converts one argument (string, number, boolean) to the web3j type of the given Solidity type. */
	public static Type toType(String type, Object value) {
		String text = String.valueOf(value).trim();
		try {
			if (type.equals("address")) {
				return new Address(text);
			}
			if (type.equals("bool")) {
				return new Bool(Boolean.parseBoolean(text));
			}
			if (type.equals("string")) {
				return new Utf8String(String.valueOf(value));
			}
			if (type.equals("bytes")) {
				return new DynamicBytes(Numeric.hexStringToByteArray(text));
			}
			Class<? extends Type> cls = (Class<? extends Type>) AbiTypes.getType(type);
			if (type.matches("u?int\\d*")) {
				BigInteger number = text.startsWith("0x") ? Numeric.toBigInt(text) : new BigInteger(text);
				return cls.getConstructor(BigInteger.class).newInstance(number);
			}
			if (type.matches("bytes\\d+")) {
				return cls.getConstructor(byte[].class).newInstance((Object) Numeric.hexStringToByteArray(text));
			}
		} catch (IllegalArgumentException e) {
			throw e;
		} catch (Exception e) {
			throw new IllegalArgumentException("Invalid value '" + text + "' for " + type + ": " + e.getMessage(), e);
		}
		throw new IllegalArgumentException("Unsupported parameter type " + type);
	}
}
