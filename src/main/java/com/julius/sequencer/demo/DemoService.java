package com.julius.sequencer.demo;

import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.web3j.crypto.Credentials;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.core.Request;
import org.web3j.protocol.core.Response;
import org.web3j.protocol.core.methods.response.EthSendTransaction;
import org.web3j.protocol.core.methods.response.TransactionReceipt;
import org.web3j.protocol.http.HttpService;
import org.web3j.tx.RawTransactionManager;
import org.web3j.tx.gas.ContractGasProvider;
import org.web3j.tx.response.PollingTransactionReceiptProcessor;

import com.fasterxml.jackson.databind.JsonNode;
import com.julius.sequencer.chain.TransactionEncoder;
import com.julius.sequencer.chain.ChainException;
import com.julius.sequencer.chain.SequencerContext;
import com.julius.sequencer.config.SequencerProperties;

/**
 * Demo on a local development chain (Hardhat). Stands in for the user's wallet: signs transactions
 * with development keys. Contains no product knowledge - contracts are deployed with npm run deploy:demo. Only active with sequencer.demo.enabled=true; never use real keys.
 */
@Service
public class DemoService {

	private final Web3j web3j;
	private final HttpService web3jService;
	private final ContractGasProvider gasProvider;
	private final SequencerProperties properties;
	private final SequencerContext context;
	private final TransactionEncoder encoder;
	private final Map<String, Credentials> accounts = new LinkedHashMap<>();

	public DemoService(Web3j web3j, HttpService web3jService, ContractGasProvider gasProvider, SequencerProperties properties,
			SequencerContext context, TransactionEncoder encoder) {
		this.web3j = web3j;
		this.web3jService = web3jService;
		this.gasProvider = gasProvider;
		this.properties = properties;
		this.context = context;
		this.encoder = encoder;
		properties.demo().accounts().forEach(a -> accounts.put(a.name(), Credentials.create(a.privateKey())));
	}

	public record Account(String name, String address) {
	}

	public List<Account> accounts() {
		return accounts.entrySet().stream().map(e -> new Account(e.getKey(), e.getValue().getAddress())).toList();
	}

	/** Content of target/demo-deployment.json (written by npm run deploy:demo). */
	public JsonNode deployment() {
		JsonNode deployment = context.demoDeployment();
		if (deployment == null) {
			throw new ChainException("No demo deployment found - run npm run deploy:demo");
		}
		return deployment;
	}

	public record TransactionRequest(String account, String to, String transact, List<Object> args) {
	}

	public record TransactionResult(String transactionHash, String from, String to, String transact) {
	}

	/**
	 * Stands in for the wallet: encodes the step's transact signature with the arguments (references
	 * {"evmstate:call": ...} are read from the target) and signs it with the demo account's key. Whether the step is allowed is decided by the contract (it reverts otherwise).
	 */
	public TransactionResult send(TransactionRequest request) throws Exception {
		Credentials credentials = credentials(request.account());
		String hash = send(credentials, request.to(), encoder.encode(request.to(), request.transact(), request.args()));
		return new TransactionResult(hash, credentials.getAddress(), request.to(), request.transact());
	}

	/** Moves the chain time forward (Hardhat evm_increaseTime + evm_mine). */
	public long advanceTime(long seconds) throws Exception {
		rpc("evm_increaseTime", List.of(seconds));
		rpc("evm_mine", List.of());
		return latestTimestamp();
	}

	public long latestTimestamp() throws Exception {
		return web3j.ethGetBlockByNumber(DefaultBlockParameterName.LATEST, false).send().getBlock().getTimestamp().longValue();
	}

	private String send(Credentials credentials, String to, String data) throws Exception {
		EthSendTransaction sent = new RawTransactionManager(web3j, credentials, properties.chainId())
				.sendTransaction(gasProvider.getGasPrice(), gasProvider.getGasLimit(), to, data, BigInteger.ZERO);
		if (sent.hasError()) {
			throw new ChainException("Transaction rejected: " + sent.getError().getMessage());
		}
		TransactionReceipt receipt = new PollingTransactionReceiptProcessor(web3j, 250, 40)
				.waitForTransactionReceipt(sent.getTransactionHash());
		if (!receipt.isStatusOK()) {
			throw new ChainException("Transaction reverted: " + receipt.getTransactionHash() + " " + receipt.getRevertReason());
		}
		return receipt.getTransactionHash();
	}

	private Credentials credentials(String name) {
		Credentials c = accounts.get(name);
		if (c == null) {
			throw new IllegalArgumentException("Unknown demo account '" + name + "', known: " + accounts.keySet());
		}
		return c;
	}

	private void rpc(String method, List<?> params) throws Exception {
		RpcResponse response = new Request<>(method, params, web3jService, RpcResponse.class).send();
		if (response.hasError()) {
			throw new ChainException(method + " failed: " + response.getError().getMessage());
		}
	}

	public static class RpcResponse extends Response<Object> {
	}
}
