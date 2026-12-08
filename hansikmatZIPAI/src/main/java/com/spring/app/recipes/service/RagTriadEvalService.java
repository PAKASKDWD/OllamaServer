package com.spring.app.recipes.service;

import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import com.spring.app.recipes.domain.EvalCase;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

@Service
@RequiredArgsConstructor
@Slf4j
// Gemini API를 심판으로 사용해 추천 결과를 채점하는 서비스
public class RagTriadEvalService {
	
	// Gemini API가 돌려준 JSON 응답을 번역하기 위한 DI
	private final ObjectMapper objectMapper;
	
	// Spring이 기본 제공하는 HTTP 클라이언트 빌더
	private final RestClient.Builder restClientBuilder;
	
	@Value("${gemini.api-key:}")
    private String geminiApiKey;
	
	// yml에 gemini.model을 따로 안 적어도 기본값 "gemini-3.6-flash"가 들어감
    @Value("${gemini.model:gemini-3.6-flash}")
	private String geminiModel;
	
	// 심판 채점 결과 1건을 담는 상자 (점수 + 한 줄 이유)
    public record JudgeResult(double score, String reason) {}
    
    // 질문과 추천 결과를 받아 Gemini 에게 전달 
    // return 은 0.0 ~ 1.0 점수
    public JudgeResult evaluateAnswerRelevance(EvalCase evalCase, List<Map<String, Object>> recipes) {
    	
    	// 설정 & 입력 확인
    	if(geminiApiKey == null || geminiApiKey.isBlank()) {
    		return new JudgeResult(Double.NaN, "Gemini API 키가 설정되지 않았습니다.");
    	}
    	
    	if(recipes == null || recipes.isEmpty()) {
    		return new JudgeResult(0.0, "추천된 레시피가 0건입니다.");
    	}
    	
    	String question = (evalCase.question() == null || evalCase.question().isBlank())
    			        ? "보유 재료로 만들 수 있는 요리 추천"
    			        : evalCase.question();
    	
    	String hint = (evalCase.expectionHint() == null || evalCase.expectionHint().isBlank())
    			    ? "없음"
    				: evalCase.expectionHint();
    	
    	String recipeSummary = buildRecipeSummary(recipes);
    	
    	String prompt = String.format("""
                너는 한식 레시피 추천 품질을 평가하는 심판이야.
                아래 [사용자 질문], [보유 재료], [기대 기준]을 보고 [추천 결과]가 얼마나 잘 어울리는지 1~5점 정수로 채점해.

                [점수 기준]
                1점: 질문/재료와 전혀 상관없는 추천
                3점: 일부 어울리지만 핵심 의도나 재료가 부족함
                5점: 질문 의도와 기대 기준에 잘 맞는 추천

                [사용자 질문]: %s
                [보유 재료]: %s
                [기대 기준]: %s
                [추천 결과]:
                %s
                [출력 규칙]
                반드시 아래 JSON 한 줄만 출력하고 다른 말은 붙이지 마.
                {"score": 4, "reason": "한 줄 평가 이유"}
                """,
                question,
                evalCase.ingredients(),
                hint,
                recipeSummary
        );
    }
    
    
    // ========================================================================================
    

    /**
     * [왜 이렇게 바꿨나?]
     * 방금 RecipeServiceImpl에 추가한 situationCa(상황), cookTime(조리시간), difficulty(난이도)까지
     * 심판에게 전부 보여줘야 "10분 이내", "자취생/해장" 같은 조건을 정확히 채점할 수 있다.
     *
     * [어떻게 동작하나?]
     * Map에서 값을 꺼낼 때 null이면 "null" 글자 대신 "-"로 깔끔하게 표시한다.
     */
    private String buildRecipeSummary(List<Map<String, Object>> recipes) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < recipes.size(); i++) {
            Map<String, Object> r = recipes.get(i);

            String situation = String.valueOf(r.getOrDefault("situationCa", "-"));
            String type = String.valueOf(r.getOrDefault("rcp_pat2", "-"));
            String way = String.valueOf(r.getOrDefault("rcp_way2", "-"));
            String cookTime = String.valueOf(r.getOrDefault("cookTime", "-"));
            String difficulty = String.valueOf(r.getOrDefault("difficulty", "-"));

            sb.append(i + 1).append(". ")
              .append(r.get("rcp_nm"))
              .append(" [상황: ").append(situation)
              .append(" / 분류: ").append(type)
              .append(" / 조리법: ").append(way).append("]")
              .append(" (").append(cookTime).append(", ").append(difficulty)
              .append(", 일치율 ").append(r.get("matchRate")).append("%)\n")
              .append("   - 보유재료: ").append(r.get("haveIngredients"))
              .append(" | 부족재료: ").append(r.get("missingIngredients")).append("\n")
              .append("   - 추천이유: ").append(r.get("recommendReason")).append("\n");
        }
        return sb.toString();
    }
}
