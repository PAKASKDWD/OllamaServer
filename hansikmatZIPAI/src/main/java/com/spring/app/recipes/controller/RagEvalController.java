package com.spring.app.recipes.controller;

import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.spring.app.recipes.service.RagEvalJobService;

import lombok.RequiredArgsConstructor;


@RestController
@RequestMapping("/eval")
@RequiredArgsConstructor

// RAG 평가 파이프라인을 실행시키는 HTTP API 진입점
public class RagEvalController{
	
	private final RagEvalJobService evalService;
	
	@PostMapping("/run")
	public <T>ResponseEntity<Map> runEval( @RequestParam(defaultValue = "baseline") String tag,
			                          @RequestParam(required = false) String caseIds
										){
		// TODO: 다음 단계에서 서비스 메서드를 연결할 자리
        Map<String, Object> result = evalService.run(tag, caseIds);
		
		
		return ResponseEntity.ok(Map.of(
				"tag", tag,
				"caseIds", caseIds == null ? "ALL" : caseIds,
				"status", "READY"
				));
	}
	
}