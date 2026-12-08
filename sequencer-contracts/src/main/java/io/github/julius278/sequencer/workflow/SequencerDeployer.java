package io.github.julius278.sequencer.workflow;

import java.nio.file.Path;

import org.web3j.protocol.Web3j;
import org.web3j.tx.TransactionManager;
import org.web3j.tx.gas.ContractGasProvider;

import io.github.julius278.sequencer.contracts.ContractSequencer;
import io.github.julius278.sequencer.contracts.SequencerRegistry;
import io.github.julius278.sequencer.contracts.SequencerXmlRenderer;

/**
 * Deploys a ContractSequencer with its SequencerXmlRenderer and publishes workflow definitions.
 * The transaction manager's account becomes the owner of the sequencer.
 */
public class SequencerDeployer {

	private final Web3j web3j;
	private final TransactionManager transactionManager;
	private final ContractGasProvider gasProvider;

	public SequencerDeployer(Web3j web3j, TransactionManager transactionManager, ContractGasProvider gasProvider) {
		this.web3j = web3j;
		this.transactionManager = transactionManager;
		this.gasProvider = gasProvider;
	}

	/** Deploys sequencer and XML renderer and connects them (setXmlRenderer). */
	public ContractSequencer deploy() throws Exception {
		ContractSequencer sequencer = ContractSequencer.deploy(web3j, transactionManager, gasProvider).send();
		SequencerXmlRenderer renderer = SequencerXmlRenderer.deploy(web3j, transactionManager, gasProvider).send();
		sequencer.setXmlRenderer(renderer.getContractAddress()).send();
		return sequencer;
	}

	/**
	 * Deploys a SequencerRegistry (ISequencerRegistry) with the given default sequencer. Clients find the
	 * sequencer via registry.sequencerOf(product), without any sequencer reference in products or factories.
	 */
	public SequencerRegistry deployRegistry(String defaultSequencer) throws Exception {
		return SequencerRegistry.deploy(web3j, transactionManager, gasProvider, defaultSequencer).send();
	}

	/** Loads an existing sequencer, e.g. to publish further workflows. */
	public ContractSequencer load(String sequencerAddress) {
		return ContractSequencer.load(sequencerAddress, web3j, transactionManager, gasProvider);
	}

	/**
	 * Publisher for this deployer's account, for options such as
	 * {@link WorkflowPublisher#withMaxGasPerTransaction(java.math.BigInteger)}.
	 */
	public WorkflowPublisher publisher() {
		return new WorkflowPublisher(web3j, transactionManager, gasProvider);
	}

	/**
	 * Publishes the workflow XML with as few transactions as fit into the gas budget (usually one
	 * defineWorkflow transaction; large workflows are split automatically, see {@link WorkflowPublisher}).
	 */
	public WorkflowPublisher.Result publish(ContractSequencer sequencer, Path workflowXml) throws Exception {
		return publisher().publish(sequencer.getContractAddress(), WorkflowXmlParser.parse(workflowXml));
	}

	/** All contracts with this runtime codehash (e.g. EIP-1167 clones of one implementation) follow the workflow. */
	public void bindCodehash(ContractSequencer sequencer, byte[] codehash, String workflowId) throws Exception {
		sequencer.bindCodehash(codehash, workflowId).send();
	}

	/**
	 * Workflow for every target without a contract or codehash binding (lowest precedence); empty id removes it.
	 * Only for a sequencer that serves one product type: every address is then evaluated with this workflow.
	 */
	public void setDefaultWorkflow(ContractSequencer sequencer, String workflowId) throws Exception {
		sequencer.setDefaultWorkflow(workflowId).send();
	}

	/** Binds a single existing contract to the workflow (takes precedence over the codehash binding). */
	public void bindContract(ContractSequencer sequencer, String contract, String workflowId) throws Exception {
		sequencer.bindContract(contract, workflowId).send();
	}
}
