package io.github.julius278.sequencer.demo;

import java.util.List;
import java.util.Map;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.github.julius278.sequencer.client.ChainException;
import io.github.julius278.sequencer.web.SequencerApiExceptionHandler;

import tools.jackson.databind.JsonNode;

/** Local development chain only (sequencer.demo.enabled=true). */
@RestController
@RequestMapping("/api/demo")
@ConditionalOnProperty(name = "sequencer.demo.enabled", havingValue = "true")
public class DemoController {

	private final DemoService demo;

	public DemoController(DemoService demo) {
		this.demo = demo;
	}

	@GetMapping("/accounts")
	public List<DemoService.Account> accounts() {
		return demo.accounts();
	}

	@GetMapping("/deployment")
	public JsonNode deployment() {
		return demo.deployment();
	}

	/** Signs and sends a transaction as a demo account (stands in for the user's wallet). */
	@PostMapping("/transactions")
	public DemoService.TransactionResult send(@RequestBody DemoService.TransactionRequest request) throws Exception {
		return demo.send(request);
	}

	@PostMapping("/advance-time")
	public Map<String, Long> advanceTime(@RequestParam long seconds) throws Exception {
		return Map.of("timestamp", demo.advanceTime(seconds));
	}

	@GetMapping("/time")
	public Map<String, Long> time() throws Exception {
		return Map.of("timestamp", demo.latestTimestamp());
	}

	@ExceptionHandler(ChainException.class)
	public ResponseEntity<Map<String, String>> chain(ChainException e) {
		return SequencerApiExceptionHandler.error(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
	}

	@ExceptionHandler(IllegalArgumentException.class)
	public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
		return SequencerApiExceptionHandler.error(HttpStatus.BAD_REQUEST, e.getMessage());
	}
}
