package io.github.julius278.sequencer.workflow;

import java.util.List;

import org.web3j.abi.FunctionReturnDecoder;
import org.web3j.abi.TypeReference;
import org.web3j.abi.datatypes.Address;
import org.web3j.abi.datatypes.Type;
import org.web3j.utils.Numeric;

import io.github.julius278.sequencer.contracts.ContractSequencer;
import io.github.julius278.sequencer.workflow.WorkflowDefinition.ArgKind;
import io.github.julius278.sequencer.workflow.WorkflowDefinition.Param;
import io.github.julius278.sequencer.workflow.WorkflowDefinition.SourceKind;

/**
 * Converts definition parts read from a ContractSequencer back into the WorkflowDefinition model, the inverse
 * of WorkflowPublisher. Used for the API endpoint of a step (ContractSequencer.getStepApi), e.g. to load,
 * edit and write it back (setStepApi).
 */
public final class OnChainDefinitions {

	private OnChainDefinitions() {
	}

	/** API endpoint of a step as returned by getStepApi; null if the step has none. */
	public static WorkflowDefinition.Api api(ContractSequencer.ApiInput api) {
		if (api == null || api.method.isEmpty()) {
			return null;
		}
		return new WorkflowDefinition.Api(api.method, api.url, api.description, api.params.stream().map(OnChainDefinitions::param).toList());
	}

	static Param param(ContractSequencer.Param p) {
		SourceKind kind = SourceKind.values()[p.sourceKind.intValue()];
		String constant = kind == SourceKind.CONSTANT ? decodeConstant(p.paramType, p.constantValue)
				: kind == SourceKind.SELF ? Param.SELF : null;
		// the chain keeps only the selector of an argument read (ArgKind.PRODUCT_READ), not its notation
		return new Param(p.paramType, p.name, p.description, kind == SourceKind.READ ? p.call : null,
				ArgKind.values()[p.argKind.intValue()], p.arg, null, constant, p.byReference, p.required, p.onCallee, p.readOnly);
	}

	@SuppressWarnings({ "rawtypes", "unchecked" })
	static String decodeConstant(String type, byte[] encoded) {
		try {
			List<Type> values = FunctionReturnDecoder.decode(Numeric.toHexString(encoded), List.of(TypeReference.makeTypeReference(type)));
			Type value = values.get(0);
			if (value instanceof Address) {
				return value.toString();
			}
			return value.getValue() instanceof byte[] bytes ? Numeric.toHexString(bytes) : String.valueOf(value.getValue());
		} catch (Exception e) {
			return Numeric.toHexString(encoded);
		}
	}
}
