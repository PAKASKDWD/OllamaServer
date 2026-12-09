package com.spring.app.recipes.service;

import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import com.spring.app.recipes.domain.EvalCase;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.type.TypeReference;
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
    	
    	// RecipeServiceImple 에서 추가한 situationCa, cookTime, difficulty를 판단 근거에 포함
    	// 질문이 있으면 재료 일치율보다 질문 의도와 조건 충족을 우선한다.
    	// 심판이 흔들리지 않도록 1~5점 기준을 맞는 레시피 개수로 구체화
    	String prompt = String.format("""
                너는 한식 레시피 추천 품질을 평가하는 심판이야.
                아래 [사용자 질문], [보유 재료], [기대 기준]을 보고 [추천 결과] 중 실제로 어울리는 레시피가 몇 개인지 세어 1~5점 정수로 채점해.
                (질문이 구체적이면 단순 재료 일치율보다 질문 의도와 조건 충족을 더 중요하게 본다.)

                [판단 근거 - 아래 4가지를 종합해서 각 레시피가 적합한지 판단해]
                1. 요리 이름과 상황/분류/조리법이 질문의 음식 성격(예: 찌개, 반찬, 해장, 다이어트)과 맞는지
                2. 조리시간(cookTime)과 난이도(difficulty)가 질문의 조건(예: 10분 이내, 초간단, 자취생)을 충족하는지
                3. 레시피의 재료 구성(보유+부족재료)이 질문의 맛/목적(예: 얼큰함->김치·고추장·고춧가루)과 어울리는지
                4. 추천 이유가 질문과 보유 재료를 무리 없이 설명하고 있는지

                [점수 기준]
                5점: 추천 결과 중 대부분(4~5개 이상)이 질문 의도와 조건에 맞음
                4점: 추천 결과 중 과반수(3개)가 질문 의도와 조건에 맞음
                3점: 추천 결과 중 1~2개만 맞고 나머지는 의도와 거리가 있음
                2점: 대부분 의도와 맞지 않으나 재료만 일부 겹침
                1점: 질문 의도와 조건에 맞는 추천이 0개임

                [사용자 질문]: %s
                [보유 재료]: %s
                [기대 기준]: %s
                [추천 결과]:
                %s
				[출력 규칙]
				반드시 아래 JSON 한 줄만 출력하고 다른 말은 절대 붙이지 마.
				reason에는 (1) 총 몇 개 중 몇 개가 맞았는지, (2) 적합한 레시피 이름과 부적합한 레시피 이름 및 구체적 이유(분류/조리시간/재료/의도 등)를 반드시 포함해.
				{"score": 4, "reason": "5개 중 3개(김치찌개, 순두부찌개, 부대찌개)는 얼큰한 찌개 의도에 맞으나, 김치볶음과 두부조림은 국물 요리가 아니어서 부적합함"}
                """,
                question,
                evalCase.ingredients(),
                hint,
                recipeSummary
        );
    	
    	try {
    		// 위에서 만든 프롬포트를 Gemini API에 프롬프트를 보내고 원본 답변을 받는다.
    		String rawResponse = callGemini(prompt);
            log.info("[Gemini 심판 응답] caseId={}, raw={}", evalCase.caseId(), rawResponse);
            
         // 3단계에서 만든 메서드로 JSON({score, reason})을 꺼내 0.0~1.0 점수의 JudgeResult로 반환한다.
            return parseJudgeResult(rawResponse);
    	} catch(Exception e) {
    		log.warn("AnswerRelevance 채점 실패 caseId={}: {}", evalCase.caseId(), e.getMessage());
            return new JudgeResult(Double.NaN, "채점 오류: " + e.getMessage());
    	}
    	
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
    } // end of private String buildRecipeSummary(List<Map<String, Object>> recipes)-------------------------------
    

    
    // ========================================================================================
    
    
    /**
     * Spring AI 설정 충돌 없이 내장 RestClient만으로 Gemini API를 호출한다.
     * (gemini-3.6-flash 호환을 위해 temperature 같은 파라미터는 빼고 프롬프트 본문만 보낸다.)
     *
     * 1. {"contents": [{"parts": [{"text": prompt}]}]} 형태로 요청 JSON을 만든다.
     * 2. 헤더(x-goog-api-key)에 키를 넣어 POST 요청을 보낸다.
     * 3. 응답 JSON의 candidates[0].content.parts[0].text 경로에서 답변 텍스트만 꺼내 반환한다.
     */
    @SuppressWarnings("unchecked")
    private String callGemini(String prompt) {
        String url = "https://generativelanguage.googleapis.com/v1beta/models/"
                + geminiModel + ":generateContent";

        Map<String, Object> requestBody = Map.of(
                "contents", List.of(
                        Map.of("parts", List.of(
                                Map.of("text", prompt)
                        ))
                )
        );

        Map<String, Object> response = restClientBuilder.build()
                .post()
                .uri(url)
                .header("x-goog-api-key", geminiApiKey.trim())
                .header("Content-Type", "application/json")
                .body(requestBody)
                .retrieve()
                .body(Map.class);

        if (response == null) {
            throw new RuntimeException("Gemini 응답이 비어 있습니다.");
        }

        List<Map<String, Object>> candidates = (List<Map<String, Object>>) response.get("candidates");
        if (candidates == null || candidates.isEmpty()) {
            throw new RuntimeException("Gemini 응답에 candidates가 없습니다: " + response);
        }

        Map<String, Object> content = (Map<String, Object>) candidates.get(0).get("content");
        List<Map<String, Object>> parts = (List<Map<String, Object>>) content.get("parts");
        return String.valueOf(parts.get(0).get("text"));
    }

    
    // ========================================================================================
    
    
    /**
     * [Gemini 응답 글자를 JudgeResult(0.0~1.0 점수 + 이유)로 바꾸는 메서드]
     *
     * LLM은 JSON만 출력하라고 해도 앞뒤에 ```json ``` 같은 마크다운을 붙이는 경우가 많다.
     * 그래서 첫 '{'부터 마지막 '}'까지만 안전하게 잘라낸 뒤 ObjectMapper로 읽는다.
     *
     * 1. '{' ~ '}' 구간을 추출해 Map으로 변환한다.
     * 2. 1~5점 정수를 0.0~1.0 범위로 환산한다 (1점=0.0, 3점=0.5, 5점=1.0).
     */
    private JudgeResult parseJudgeResult(String raw) throws Exception {
        if (raw == null) {
            return new JudgeResult(Double.NaN, "응답이 null입니다.");
        }

        int start = raw.indexOf('{');
        int end = raw.lastIndexOf('}');
        if (start == -1 || end <= start) {
            return new JudgeResult(Double.NaN, "JSON 파싱 실패: " + raw);
        }

        String json = raw.substring(start, end + 1);
        Map<String, Object> parsed = objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {});

        int rawScore = ((Number) parsed.get("score")).intValue();
        String reason = String.valueOf(parsed.getOrDefault("reason", "")).trim();

        // 1~5점 -> 0.0~1.0 환산 (범위를 벗어나지 않게 0.0 ~ 1.0 사이로 고정)
        double normalized = Math.max(0.0, Math.min(1.0, (rawScore - 1) / 4.0));
        return new JudgeResult(normalized, reason);
    }
}