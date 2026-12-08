package io.github.julius278.sequencer.workflow;

import java.math.BigInteger;
import java.util.List;

/**
 * Workflow of a state-machine contract as defined in a workflow XML file
 * (namespace {@value WorkflowXmlParser#WF_NS}). Its on-chain representation is held by the ContractSequencer.
 */
public record WorkflowDefinition(
		String id,
		String name,
		String stateCall,
		List<State> states,
		List<Role> roles,
		List<Step> steps,
		String source) {

	public record State(int index, String name, boolean finalState) {
	}

	public record Role(String name, Condition condition) {
	}

	/**
	 * @param api        optional API endpoint offered in addition to the transaction (null = none)
	 * @param calleeCall evmstate:callee: view without arguments on the product returning the contract the step is
	 *                   sent to (e.g. {@code paymentContract()(address)}); null = the product
	 */
	public record Step(String id, String label, String transact, List<Param> params, List<String> from, String to,
			List<String> roles, boolean optional, List<Condition> guards, Api api, String calleeCall) {
	}

	/**
	 * Optional API endpoint of a step.
	 *
	 * @param method HTTP method (GET, POST, PUT, PATCH, DELETE)
	 * @param url    URL template; placeholders {target}, {caller} and api parameter names
	 * @param params own parameters, may differ from those of the transaction
	 */
	public record Api(String method, String url, String description, List<Param> params) {
	}

	/**
	 * @param call        evmstate:call the suggested value is read from (null: none)
	 * @param argKind     argument of that read
	 * @param argCall     ArgKind.PRODUCT_READ: evmstate:call of the view on the product passed as argument
	 *                    (arg holds its selector); null otherwise or if unknown (read back from the chain)
	 * @param constant    suggested constant value (null: none); {@value #SELF}: the product address
	 * @param byReference only the reference (call) is returned, never the value
	 * @param required    the client must provide a value (always true for transaction parameters)
	 * @param onCallee    the read runs on the step's callee instead of the product
	 * @param readOnly    the client shows the suggested value but must not let the user change it
	 */
	public record Param(String type, String name, String description, String call, ArgKind argKind, BigInteger arg,
			String argCall, String constant, boolean byReference, boolean required, boolean onCallee, boolean readOnly) {

		/** Constant value meaning the address of the evaluated product. */
		public static final String SELF = "$self";

		Param withRequired(boolean value) {
			return new Param(type, name, description, call, argKind, arg, argCall, constant, byReference, value, onCallee, readOnly);
		}
	}

	/** {@code <call>(arg) <op> <operand>}; enum ordinals match IContractSequencer.sol. */
	public record Condition(String call, ArgKind argKind, BigInteger arg, String argCall, Op op, OperandKind operandKind,
			BigInteger operand, String description, boolean onCallee) {
	}

	/** SELF: the product address; PRODUCT_READ: the 32-byte result of a view without arguments on the product. */
	public enum ArgKind { NONE, CALLER, CONSTANT, SELF, PRODUCT_READ }

	public enum SourceKind { NONE, CONSTANT, READ, SELF }

	public enum Op {
		EQ("eq"), NEQ("neq"), GT("gt"), GTE("gte"), LT("lt"), LTE("lte");

		private final String symbol;

		Op(String symbol) {
			this.symbol = symbol;
		}

		public String symbol() {
			return symbol;
		}

		public static Op of(String symbol) {
			for (Op op : values()) {
				if (op.symbol.equals(symbol)) {
					return op;
				}
			}
			throw new IllegalArgumentException("Unknown op '" + symbol + "'");
		}
	}

	public enum OperandKind { CONSTANT, CALLER, NOW }

	public int stateIndex(String stateName) {
		return states.stream().filter(s -> s.name().equals(stateName)).findFirst()
				.orElseThrow(() -> new IllegalArgumentException("Unknown state '" + stateName + "' in workflow " + id))
				.index();
	}

	public int roleIndex(String roleName) {
		for (int i = 0; i < roles.size(); i++) {
			if (roles.get(i).name().equals(roleName)) {
				return i;
			}
		}
		throw new IllegalArgumentException("Unknown role '" + roleName + "' in workflow " + id);
	}

	public BigInteger finalStateMask() {
		BigInteger mask = BigInteger.ZERO;
		for (State s : states) {
			if (s.finalState()) {
				mask = mask.setBit(s.index());
			}
		}
		return mask;
	}

	public BigInteger fromStateMask(Step step) {
		BigInteger mask = BigInteger.ZERO;
		for (String from : step.from()) {
			mask = mask.setBit(stateIndex(from));
		}
		return mask;
	}

	public BigInteger roleMask(Step step) {
		BigInteger mask = BigInteger.ZERO;
		for (String role : step.roles()) {
			mask = mask.setBit(roleIndex(role));
		}
		return mask;
	}
}
