package io.github.julius278.sequencer.demo;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Stands in for an issuer's onboarding system (e.g. KYC) that a workflow step offers as API endpoint in
 * addition to the transaction (wf:api in smart-bond-workflow.xml). Requests are only kept in memory.
 */
@RestController
@RequestMapping("/api/demo/onboarding")
@ConditionalOnProperty(name = "sequencer.demo.enabled", havingValue = "true")
public class DemoOnboardingController {

	private final List<Map<String, Object>> requests = new CopyOnWriteArrayList<>();

	@PostMapping("/{target}/investors/{investor}/subscription-requests")
	public Map<String, Object> request(@PathVariable String target, @PathVariable String investor,
			@RequestBody Map<String, Object> body) {
		Map<String, Object> request = new LinkedHashMap<>();
		request.put("requestId", UUID.randomUUID().toString());
		request.put("status", "RECEIVED");
		request.put("target", target);
		request.put("investor", investor);
		request.put("received", Instant.now().toString());
		request.putAll(body);
		requests.add(request);
		return request;
	}

	@GetMapping("/{target}/subscription-requests")
	public List<Map<String, Object>> requests(@PathVariable String target) {
		List<Map<String, Object>> result = new ArrayList<>();
		requests.stream().filter(r -> target.equalsIgnoreCase(String.valueOf(r.get("target")))).forEach(result::add);
		return result;
	}
}
