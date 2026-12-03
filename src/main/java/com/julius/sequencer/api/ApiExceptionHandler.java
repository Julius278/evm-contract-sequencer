package com.julius.sequencer.api;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.julius.sequencer.chain.ChainException;

@RestControllerAdvice
public class ApiExceptionHandler {

	@ExceptionHandler(IllegalArgumentException.class)
	public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
		return error(HttpStatus.BAD_REQUEST, e.getMessage());
	}

	/** Reverts (e.g. a step the contract does not allow) and other chain errors, with the contract's reason. */
	@ExceptionHandler(ChainException.class)
	public ResponseEntity<Map<String, String>> chain(ChainException e) {
		return error(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage());
	}

	private static ResponseEntity<Map<String, String>> error(HttpStatus status, String message) {
		return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(Map.of("error", String.valueOf(message)));
	}
}
