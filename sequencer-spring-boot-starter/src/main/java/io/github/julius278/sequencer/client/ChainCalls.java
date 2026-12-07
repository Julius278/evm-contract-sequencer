package io.github.julius278.sequencer.client;

import java.util.List;

import org.web3j.abi.FunctionEncoder;
import org.web3j.abi.FunctionReturnDecoder;
import org.web3j.abi.TypeReference;
import org.web3j.abi.datatypes.Address;
import org.web3j.abi.datatypes.Bool;
import org.web3j.abi.datatypes.Function;
import org.web3j.abi.datatypes.Type;
import org.web3j.abi.datatypes.Utf8String;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.core.methods.request.Transaction;
import org.web3j.protocol.core.methods.response.EthCall;
import org.web3j.utils.Numeric;

import io.github.julius278.sequencer.abi.EvmCall;

/** Generic read-only contract calls (eth_call) without generated wrappers. */
public class ChainCalls {

	private final Web3j web3j;

	public ChainCalls(Web3j web3j) {
		this.web3j = web3j;
	}

	/** {@code function()(address)}; null if the contract has no such function. */
	public String address(String contract, String function) {
		List<Type> result = call(contract, new Function(function, List.of(), List.of(new TypeReference<Address>() { })), false);
		return result == null || result.isEmpty() ? null : result.get(0).toString();
	}

	/** {@code function(address)(address)}, e.g. ISequencerRegistry.sequencerOf; null if the call fails. */
	public String address(String contract, String function, String argument) {
		List<Type> result = call(contract, new Function(function, List.of(new Address(argument)),
				List.of(new TypeReference<Address>() { })), false);
		return result == null || result.isEmpty() ? null : result.get(0).toString();
	}

	/** {@code evaluateXml(address,address,bool)(string)} on a sequencer; reverts are reported with their reason. */
	public String evaluateXml(String sequencer, String target, String caller, boolean onlyEnabled) {
		return xml(sequencer, new Function("evaluateXml", List.of(new Address(target), new Address(caller), new Bool(onlyEnabled)),
				List.of(new TypeReference<Utf8String>() { })));
	}

	/**
	 * {@code evaluateXmlWith(string,address,address,bool)(string)}: like {@link #evaluateXml}, with an explicitly
	 * chosen workflow, so the target needs no binding in the sequencer.
	 */
	public String evaluateXmlWith(String sequencer, String workflowId, String target, String caller, boolean onlyEnabled) {
		return xml(sequencer, new Function("evaluateXmlWith",
				List.of(new Utf8String(workflowId), new Address(target), new Address(caller), new Bool(onlyEnabled)),
				List.of(new TypeReference<Utf8String>() { })));
	}

	@SuppressWarnings("rawtypes")
	private String xml(String sequencer, Function f) {
		List<Type> result = call(sequencer, f, true);
		if (result == null || result.isEmpty()) {
			throw new ChainException(sequencer + " returned no XML");
		}
		return (String) result.get(0).getValue();
	}

	/**
	 * Reads a value referenced in evmstate:call notation without arguments, e.g. {@code securityData()(string)},
	 * and returns it as text in the form CalldataEncoder accepts (decimal numbers, 0x-hex for bytes).
	 */
	@SuppressWarnings({ "rawtypes", "unchecked" })
	public String read(String contract, String evmstateCall) {
		EvmCall call = EvmCall.parse(evmstateCall);
		if (!call.inputs().isEmpty() || call.outputs().size() != 1) {
			throw new IllegalArgumentException("References must be reads without arguments and one return value: " + evmstateCall);
		}
		try {
			TypeReference output = TypeReference.makeTypeReference(call.outputs().get(0));
			List<Type> result = call(contract, new Function(call.name(), List.of(), List.of(output)), true);
			if (result == null || result.isEmpty()) {
				throw new ChainException(contract + " returned no value for " + evmstateCall);
			}
			Type value = result.get(0);
			if (value instanceof Address) {
				return value.toString();
			}
			return value.getValue() instanceof byte[] bytes ? Numeric.toHexString(bytes) : String.valueOf(value.getValue());
		} catch (ClassNotFoundException e) {
			throw new IllegalArgumentException("Unsupported type in " + evmstateCall, e);
		}
	}

	@SuppressWarnings("rawtypes")
	private List<Type> call(String contract, Function function, boolean failOnRevert) {
		try {
			EthCall response = web3j.ethCall(Transaction.createEthCallTransaction(null, contract, FunctionEncoder.encode(function)),
					DefaultBlockParameterName.LATEST).send();
			if (response.hasError() || response.isReverted()) {
				if (!failOnRevert) {
					return null;
				}
				String reason = response.hasError() ? response.getError().getMessage() : response.getRevertReason();
				throw new ChainException(function.getName() + " on " + contract + " reverted: " + reason);
			}
			return FunctionReturnDecoder.decode(response.getValue(), function.getOutputParameters());
		} catch (ChainException e) {
			throw e;
		} catch (Exception e) {
			if (!failOnRevert) {
				return null;
			}
			throw new ChainException(function.getName() + " on " + contract + " failed: " + e.getMessage(), e);
		}
	}
}
