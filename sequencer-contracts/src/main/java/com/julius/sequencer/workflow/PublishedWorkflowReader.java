package com.julius.sequencer.workflow;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

import org.web3j.abi.EventEncoder;
import org.web3j.abi.FunctionReturnDecoder;
import org.web3j.abi.TypeReference;
import org.web3j.abi.datatypes.Address;
import org.web3j.abi.datatypes.DynamicArray;
import org.web3j.abi.datatypes.DynamicBytes;
import org.web3j.abi.datatypes.Event;
import org.web3j.abi.datatypes.Type;
import org.web3j.abi.datatypes.Utf8String;
import org.web3j.abi.datatypes.generated.Bytes32;
import org.web3j.crypto.Hash;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.core.methods.request.EthFilter;
import org.web3j.protocol.core.methods.response.EthLog;
import org.web3j.protocol.core.methods.response.Log;
import org.web3j.utils.Numeric;

import com.julius.sequencer.contracts.ContractSequencer;
import com.julius.sequencer.workflow.WorkflowDefinition.ArgKind;
import com.julius.sequencer.workflow.WorkflowDefinition.Condition;
import com.julius.sequencer.workflow.WorkflowDefinition.Op;
import com.julius.sequencer.workflow.WorkflowDefinition.OperandKind;
import com.julius.sequencer.workflow.WorkflowDefinition.Param;
import com.julius.sequencer.workflow.WorkflowDefinition.SourceKind;
import com.julius.sequencer.workflow.WorkflowDefinition.Step;

/**
 * Reads the workflow definition as currently published in a ContractSequencer, rebuilt from its
 * WorkflowDefinitionChanged events: the last defineWorkflow, then the later addSteps and setStepApi.
 * The events also give the history of changes (e.g. for an admin UI).
 */
public class PublishedWorkflowReader {

	static final Event WORKFLOW_DEFINITION_CHANGED = new Event("WorkflowDefinitionChanged", List.of(
			new TypeReference<Bytes32>(true) { }, new TypeReference<Utf8String>() { }, new TypeReference<DynamicBytes>() { }));

	private static final String DEFINE = selector("defineWorkflow((string,string,bytes4,string,string[],uint256,"
			+ "(string,(bytes4,uint8,uint256,uint8,uint8,uint256,string,string))[],"
			+ "(string,string,string,uint256,uint8,uint256,bool,(string,string,string,uint8,bytes4,uint8,uint256,string,bytes,bool,bool)[],"
			+ "(bytes4,uint8,uint256,uint8,uint8,uint256,string,string)[],"
			+ "(string,string,string,(string,string,string,uint8,bytes4,uint8,uint256,string,bytes,bool,bool)[]))[]))");
	private static final String ADD_STEPS = selector("addSteps(string,"
			+ "(string,string,string,uint256,uint8,uint256,bool,(string,string,string,uint8,bytes4,uint8,uint256,string,bytes,bool,bool)[],"
			+ "(bytes4,uint8,uint256,uint8,uint8,uint256,string,string)[],"
			+ "(string,string,string,(string,string,string,uint8,bytes4,uint8,uint256,string,bytes,bool,bool)[]))[])");
	private static final String SET_STEP_API = selector("setStepApi(string,string,"
			+ "(string,string,string,(string,string,string,uint8,bytes4,uint8,uint256,string,bytes,bool,bool)[]))");

	private final Web3j web3j;

	public PublishedWorkflowReader(Web3j web3j) {
		this.web3j = web3j;
	}

	/** One definition change: block, transaction and the function (defineWorkflow, addSteps, setStepApi). */
	public record Change(BigInteger blockNumber, String transactionHash, String function, String detail) {
	}

	/**
	 * @param workflow the current definition
	 * @param history  the changes it was built from
	 * @param versions the definition after each change (same order as history), to step through and compare
	 */
	public record Published(WorkflowDefinition workflow, List<Change> history, List<WorkflowDefinition> versions) {
	}

	@SuppressWarnings({ "rawtypes", "unchecked" })
	public Published read(String sequencerAddress, String workflowId) throws Exception {
		EthFilter filter = new EthFilter(DefaultBlockParameterName.EARLIEST, DefaultBlockParameterName.LATEST, sequencerAddress);
		filter.addSingleTopic(EventEncoder.encode(WORKFLOW_DEFINITION_CHANGED));
		filter.addSingleTopic(Hash.sha3String(workflowId));
		EthLog logs = web3j.ethGetLogs(filter).send();
		if (logs.hasError()) {
			throw new IllegalStateException("eth_getLogs failed: " + logs.getError().getMessage());
		}
		ContractSequencer.WorkflowInput current = null;
		List<ContractSequencer.StepInput> steps = new ArrayList<>();
		List<Change> history = new ArrayList<>();
		List<WorkflowDefinition> versions = new ArrayList<>();
		for (EthLog.LogResult<?> result : logs.getLogs()) {
			Log log = (Log) result.get();
			List<Type> eventData = FunctionReturnDecoder.decode(log.getData(), WORKFLOW_DEFINITION_CHANGED.getNonIndexedParameters());
			String call = Numeric.toHexString((byte[]) eventData.get(1).getValue());
			String selector = call.substring(0, 10);
			String arguments = "0x" + call.substring(10);
			if (selector.equals(DEFINE)) {
				current = (ContractSequencer.WorkflowInput) FunctionReturnDecoder.decode(arguments,
						List.of((TypeReference) new TypeReference<ContractSequencer.WorkflowInput>() { })).get(0);
				steps = new ArrayList<>(current.steps);
				history.add(new Change(log.getBlockNumber(), log.getTransactionHash(), "defineWorkflow", current.steps.size() + " steps"));
			} else if (selector.equals(ADD_STEPS)) {
				List<Type> args = FunctionReturnDecoder.decode(arguments, List.of((TypeReference) new TypeReference<Utf8String>() { },
						(TypeReference) new TypeReference<DynamicArray<ContractSequencer.StepInput>>() { }));
				List<ContractSequencer.StepInput> added = ((DynamicArray<ContractSequencer.StepInput>) args.get(1)).getValue();
				steps.addAll(added);
				history.add(new Change(log.getBlockNumber(), log.getTransactionHash(), "addSteps", added.size() + " steps"));
			} else if (selector.equals(SET_STEP_API)) {
				List<Type> args = FunctionReturnDecoder.decode(arguments, List.of((TypeReference) new TypeReference<Utf8String>() { },
						(TypeReference) new TypeReference<Utf8String>() { },
						(TypeReference) new TypeReference<ContractSequencer.ApiInput>() { }));
				String stepId = (String) args.get(1).getValue();
				ContractSequencer.ApiInput api = (ContractSequencer.ApiInput) args.get(2);
				for (int i = 0; i < steps.size(); i++) {
					ContractSequencer.StepInput s = steps.get(i);
					if (s.id.equals(stepId)) {
						steps.set(i, new ContractSequencer.StepInput(s.id, s.label, s.transact, s.fromStateMask, s.toState,
								s.roleMask, s.optional, s.params, s.guards, api));
					}
				}
				history.add(new Change(log.getBlockNumber(), log.getTransactionHash(), "setStepApi", stepId));
			}
			if (current != null && versions.size() < history.size()) {
				versions.add(toDefinition(current, steps, "sequencer " + sequencerAddress + " after " + log.getTransactionHash()));
			}
		}
		if (current == null) {
			throw new IllegalArgumentException("Workflow '" + workflowId + "' was not published by " + sequencerAddress);
		}
		return new Published(toDefinition(current, steps, "sequencer " + sequencerAddress), history, versions);
	}

	/** On-chain definition (WorkflowInput) as WorkflowDefinition, the inverse of WorkflowPublisher. */
	static WorkflowDefinition toDefinition(ContractSequencer.WorkflowInput w, List<ContractSequencer.StepInput> steps, String source) {
		List<WorkflowDefinition.State> states = new ArrayList<>();
		for (int i = 0; i < w.stateNames.size(); i++) {
			states.add(new WorkflowDefinition.State(i, w.stateNames.get(i), w.finalStateMask.testBit(i)));
		}
		List<WorkflowDefinition.Role> roles = w.roles.stream()
				.map(r -> new WorkflowDefinition.Role(r.name, condition(r.condition))).toList();
		List<Step> result = new ArrayList<>();
		for (ContractSequencer.StepInput s : steps) {
			List<String> from = new ArrayList<>();
			for (int i = 0; i < states.size(); i++) {
				if (s.fromStateMask.testBit(i)) {
					from.add(states.get(i).name());
				}
			}
			List<String> roleNames = new ArrayList<>();
			for (int i = 0; i < roles.size(); i++) {
				if (s.roleMask.testBit(i)) {
					roleNames.add(roles.get(i).name());
				}
			}
			WorkflowDefinition.Api api = s.api.method.isEmpty() ? null
					: new WorkflowDefinition.Api(s.api.method, s.api.url, s.api.description,
							s.api.params.stream().map(PublishedWorkflowReader::param).toList());
			result.add(new Step(s.id, s.label, s.transact, s.params.stream().map(PublishedWorkflowReader::param).toList(), from,
					states.get(s.toState.intValue()).name(), roleNames, s.optional,
					s.guards.stream().map(PublishedWorkflowReader::condition).toList(), api));
		}
		return new WorkflowDefinition(w.id, w.name, w.stateCall, List.copyOf(states), roles, List.copyOf(result), source);
	}

	static Condition condition(ContractSequencer.Condition c) {
		return new Condition(c.call, ArgKind.values()[c.argKind.intValue()], c.arg, Op.values()[c.op.intValue()],
				OperandKind.values()[c.operandKind.intValue()], c.operand, c.description);
	}

	static Param param(ContractSequencer.Param p) {
		SourceKind kind = SourceKind.values()[p.sourceKind.intValue()];
		String constant = kind == SourceKind.CONSTANT ? decodeConstant(p.paramType, p.constantValue) : null;
		return new Param(p.paramType, p.name, p.description, kind == SourceKind.READ ? p.call : null,
				ArgKind.values()[p.argKind.intValue()], p.arg, constant, p.byReference, p.required);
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

	private static String selector(String signature) {
		return Hash.sha3String(signature).substring(0, 10);
	}
}
