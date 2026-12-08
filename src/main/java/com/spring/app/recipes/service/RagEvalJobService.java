package com.spring.app.recipes.service;


import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import com.spring.app.recipes.domain.EvalCase;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * 컨트롤러부터 tag, caseIds 를 받아 평가 파이프라인 전체 흐름
 * 케이스 로딩 -> 추천 실행 -> 채점 -> CSV 저장 을 순서대로 실행하는 중심 서비스
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RagEvalJobService {

	// 테스트 케이스(JSON 파일)를 번역하기 위한 DI
	private final ObjectMapper objectMapper;
	
	private final RecipeService recipeService;
	
	private final RagTriadEvalService ragTriadEvalService;
	
	private final RagEvalCsvWriter ragEvalCsvWriter;
	
	
	
	// 테스트 케이스 입력 -> 추천 서비스 실행 -> 결과 수집이 순차대로 되는지 확인
	public Map<String, Object> run(String tag, String caseIds){
		List<EvalCase> cases = loadCases(caseIds);
		List<Map<String, Object>> caseResults = new ArrayList<>();
		
		for(EvalCase evalCase : cases) {
			// 시작 시각
			long start = System.currentTimeMillis();
			
			// RecipeServiceimple에 있는 추천 메서드 호출
			List<Map<String, Object>> recipes = recipeService.recommendRecipes(evalCase.ingredients(), evalCase.question());
			
			long elapsedMs = System.currentTimeMillis() - start;
			
			// 추천 결과에서 바로 계산할 수 있는 기본 지표: 추천 개수, 평균 재료 일치율
			int recipeCount = recipes.size();
			double avgMatchRate = calculateAvgMatchRate(recipes);
			
			// Gemini 심판 채점 (질문 의도 적합성)
			RagTriadEvalService.JudgeResult judge =
			        ragTriadEvalService.evaluateAnswerRelevance(evalCase, recipes);

			log.info("[평가 실행] caseId={}, 추천수={}, 평균일치율={}%, 질문적합도={}, 소요시간={}ms",
			        evalCase.caseId(), recipeCount,
			        String.format("%.2f", avgMatchRate),
			        String.format("%.2f", judge.score()),
			        elapsedMs);
			
            // 케이스 1건의 실행 결과를 정리 (LinkedHashMap으로 넣은 순서 유지)
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("caseId", evalCase.caseId());             // 케이스 ID
            result.put("type", evalCase.type());                 // 테스트 유형 (CSV 분류용)
            result.put("question", evalCase.question());         // 질문
            result.put("ingredients", evalCase.ingredients());   // 보유 재료
            result.put("recipeCount", recipeCount);              // 레시피 수
            result.put("avgMatchRate", avgMatchRate);            // 평균 일치율
            result.put("answerRelevance", judge.score());        // 질문 의도 적합도 점수 (0.0~1.0)
            result.put("answerReason", judge.reason());          // 심판 평가 이유
            result.put("elapsedMs", elapsedMs);                  // 소요시간
            result.put("recipes", recipes);                      // 추천 받은 레시피들
            
            caseResults.add(result);
            
		} // end of for----------------------------------------------
		
		// [왜 try-catch로 감싸나?]
        // writeCsvFile이 IOException을 던질 수 있으므로, 저장 실패 시 원인을 명확히 로그로 남기기 위함이다.
        Map<String, String> csvFiles = new LinkedHashMap<>();
        try {
            Path summaryPath = ragEvalCsvWriter.writeSummaryCsv(tag, caseResults);
            Path detailPath  = ragEvalCsvWriter.writeDetailCsv(tag, caseResults);
            Path itemsPath   = ragEvalCsvWriter.writeItemsCsv(tag, caseResults);

            csvFiles.put("summary", summaryPath.toAbsolutePath().toString());
            csvFiles.put("detail",  detailPath.toAbsolutePath().toString());
            csvFiles.put("items",   itemsPath.toAbsolutePath().toString());

            log.info("[CSV 저장 완료] summary={}, detail={}, items={}",
                    summaryPath, detailPath, itemsPath);
        } catch (Exception e) {
            log.error("CSV 저장 실패", e);
            throw new RuntimeException("CSV 저장 실패: " + e.getMessage(), e);
        }
		
		
		Map<String, Object> summary = new LinkedHashMap<>();
		summary.put("tag", tag);
		summary.put("totalCases", cases.size());
		summary.put("results", caseResults);
		
		return summary;
	}
	
	
	// ==================================================================================
	
	
	// 추천된 레시피들의 matchRate 평균을 구한다.
	// 추천 결과가 0건일 때 0으로 나누는 오류 방지
	private double calculateAvgMatchRate(List<Map<String, Object>> recipes) {
        if (recipes == null || recipes.isEmpty()) {
            return 0.0;
        }
        return recipes.stream()
                .mapToInt(r -> ((Number) r.getOrDefault("matchRate", 0)).intValue())
                .average()
                .orElse(0.0);
    }
	
	
	// ==================================================================================

	
	// 테스트할 때 특정 케이스만 1~2개 돌려보거나 전체 세트를 한 번에 돌려보기 위한 메서드
	// json 파일을 읽어서 List<EvalCase>로 변환해줌 EvalCase는 record로 정의해놓음
	public List<EvalCase> loadCases(String caseIds) {
		try(InputStream is = new ClassPathResource("eval/eval-cases.json").getInputStream()){
			
			List<EvalCase> allCases = objectMapper.readValue(is, new TypeReference<List<EvalCase>>() {});
			
			// caseIds 파라미터가 없으면 전체 케이스 실행
            if (caseIds == null || caseIds.isBlank()) {
                return allCases;
            }
            
         // "C01, C03" -> Set("C01", "C03") 으로 변환 (대소문자 무시를 위해 대문자로 통일) 근데 이미 대문자이긴 함
            Set<String> targetIds = Arrays.stream(caseIds.split(","))
            		.map(String::trim)
            		.filter(s -> !s.isEmpty())
            		.map(String::toUpperCase)
            		.collect(Collectors.toSet());
            
            return allCases.stream()
            		.filter(c -> c.caseId() != null && targetIds.contains(c.caseId().toUpperCase()))
            		.collect(Collectors.toList());
            

            
		} catch(Exception e) {
			throw new RuntimeException("eval-cases.json 로딩 실패: " + e.getMessage(), e);
		}
	} // end of public List<EvalCase> loadCases(String caseIds)----------------------------
	
	
	
}
