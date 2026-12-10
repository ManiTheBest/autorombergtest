package com.autoromberg.backend.web;

import com.autoromberg.backend.dto.LiveStatusResponse;
import com.autoromberg.backend.service.LiveTestService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/live")
public class LiveTestController {

	private final LiveTestService service;

	public LiveTestController(LiveTestService service) {
		this.service = service;
	}

	@GetMapping("/status")
	public LiveStatusResponse status() {
		return service.status();
	}

	@PostMapping("/{testId}/predict")
	public LiveStatusResponse predict(@PathVariable Long testId) throws Exception {
		return service.predict(testId);
	}

	@PostMapping("/{testId}/feedback")
	public LiveStatusResponse feedback(@PathVariable Long testId, @RequestBody FeedbackRequest request) {
		return service.feedback(testId, request.correct());
	}

	public record FeedbackRequest(boolean correct) {
	}
}
