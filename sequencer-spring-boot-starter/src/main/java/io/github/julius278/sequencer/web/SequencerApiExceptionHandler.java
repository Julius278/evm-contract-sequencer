package io.github.julius278.sequencer.web;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import io.github.julius278.sequencer.client.ChainException;

/** Error responses of the sequencer endpoints only; does not affect the rest of the application. */
@RestControllerAdvice(assignableTypes = { SequencerController.class, SequencerCalldataController.class })
public class SequencerApiExceptionHandler {

	@ExceptionHandler(IllegalArgumentException.class)
	public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
		return error(HttpStatus.BAD_REQUEST, e.getMessage());
	}

	/** Reverts and other chain errors, with the contract's reason. */
	@ExceptionHandler(ChainException.class)
	public ResponseEntity<Map<String, String>> chain(ChainException e) {
		return error(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
	}

	public static ResponseEntity<Map<String, String>> error(HttpStatus status, String message) {
		return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(Map.of("error", String.valueOf(message)));
	}
}
