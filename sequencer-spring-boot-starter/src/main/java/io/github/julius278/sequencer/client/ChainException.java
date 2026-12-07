package io.github.julius278.sequencer.client;

/** Error talking to the chain, including reverts with their reason. */
public class ChainException extends RuntimeException {

	public ChainException(String message) {
		super(message);
	}

	public ChainException(String message, Throwable cause) {
		super(message, cause);
	}
}
