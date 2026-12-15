package com.spring.app.recipes.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Service;
import org.springframework.ai.vectorstore.filter.Filter;	
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/*
  ## EmbeddingModel
    - 텍스트를 숫자 벡터로 변환하는 기능을 정의한 인터페이스
    - 텍스트를 임베딩(Embedding) 벡터로 변환하는 모델 객체
    - 텍스트를 숫자 벡터로 변환
      [0.12, -0.35, 0.87, 0.21, ...]
    - EmbeddingModel 자체가 유사도 계산까지 수행하는 것은 아니며, 
      일반적으로 벡터를 생성한 후 별도의 계산이나 벡터 데이터베이스 검색을 통해 유사도를 구축      
*/



@Service
@RequiredArgsConstructor
@Slf4j
public class RecipeServiceImpl implements RecipeService {
	
	private final VectorStore vectorStore; // RecipeMapper, EmbeddingModel 대신 VectorStore 주입
	// EmbeddingModel 은 사용자가 선택한 재료 및 질문에 대한 원본 데이터를 벡터로 변환하는 임베딩을 위한 임베딩 모델
	
	private final ChatClient.Builder chatClientBuilder;
	private final ObjectMapper objectMapper;

	private static final Pattern TIME_LIMIT = Pattern.compile(
	        "(?:(\\d+)\\s*시간\\s*(?:(\\d+)\\s*분|(반))?|(\\d+)\\s*분)\\s*(?:이내|이하|미만|안|내|만에|컷)");

	// 클래스 필드
	private static final List<String> COOK_TIMES = List.of(
	        "5분이내", "10분이내", "15분이내", "20분이내",
	        "30분이내", "60분이내", "90분이내", "2시간이내", "2시간이상");
	
	@Override
	public List<Map<String, Object>> recommendRecipes(List<String> ingredients, String question) {
		
		// 사용자가 선택한 재료들을 사용하여 만들 수 있는 레시피 검색
		try {
			String textIngredients = convertIngredients(ingredients);
			
//			System.out.println("~~~ 확인용 textIngredients: " + textIngredients);
			// ~~~ 확인용 textIngredients: 소고기 테스트 목이버섯 문어 미역 버터 치즈 다시마 조개 굴 달걀 우유 콩 콩나물 양파 당근 고추 대파 마늘 가지 애호박 오이 배추 상추 시금치 양배추 무
			
			// 데이터 정제 질문에 대해서 여러 공백이나 특수문자 자음만 있는 경우 제거
			String textQuestion = cleanQuestionForEmbedding(question);
			
			// 1. 질문 유무에 따른 검색 쿼리 조합
			String searchQuery = textQuestion.isEmpty()
					? "재료: " + textIngredients
					: textQuestion + "\n재료: " + textIngredients;
			
			
			log.info("[VectorStore 검색 쿼리] {}", searchQuery);
			
			
			// 질문에 "10분 이내", "1시간" 같은 시간 조건이 있으면 최대 허용 분(minute) 추출 (없으면 null)
			// 파라미터를 Object로 줬는데 왜냐하면 다른 시간들도 사용하기 때문임
			Integer maxMinutes = parseMaxMinutes(question);
			
			Filter.Expression timeFilter = null;
			if (maxMinutes != null) {
			    List<Object> allowed = COOK_TIMES.stream()
			            .filter(t -> !t.contains("이상"))
			            .filter(t -> parseMinutes(t) <= maxMinutes)
			            .collect(Collectors.toList());

			    if (allowed.isEmpty()) return Collections.emptyList();
			    timeFilter = new FilterExpressionBuilder().in("cookTime", allowed).build();
			}
			log.info("[시간 필터] maxMinutes={}, filter={}", maxMinutes, timeFilter);
			
			
			// PGVector 유사도 검색 시간 측정용
			long totalStart = System.currentTimeMillis();

			
			// 질문 + 재료로 유사도 검색 진행 이걸 재료로 유사도 검색해서 15개로 줄이고
			// 2차로 질문이 존재한다면 이걸로 유사도 검색하는 방법은 어떤가
			
			// 2. PGVector 유사도 검색 실행 (후보 최대 15개 조회)
			List<Document> docs = vectorStore.similaritySearch(
					SearchRequest.builder()
							.query(searchQuery)
							.topK(15)
							.similarityThreshold(0.3)
			                .filterExpression(timeFilter)
							.build()
			);
			
			
			// why: 질문과 재료를 함께 검색하면 재료 10개에 질문 1단어가 묻히므로, 질문 단독 유사도(qScore)를 별도 측정해 실제 관련성 확인
			// how: textQuestion이 비어있지 않을 때만 질문 단독으로 vectorStore를 조회해 recipeId별 질문 유사도 맵 생성
			// what we want: 없는 요리('미역국') vs 있는 요리('해장국') vs 일반 질문의 qScore 분포 비교
			Map<String, Double> questionScoreMap = new HashMap<>();
			if (!textQuestion.isEmpty()) {
				List<Document> qDocs = vectorStore.similaritySearch(
						SearchRequest.builder()
								.query(textQuestion)
								.topK(50)
								.similarityThreshold(0.2)
				                .filterExpression(timeFilter)
								.build()
				);
				if (qDocs != null) {
					for (Document qDoc : qDocs) {
						Object rid = qDoc.getMetadata().get("recipeId");
						if (rid != null && qDoc.getScore() != null) {
							questionScoreMap.put(String.valueOf(rid), qDoc.getScore());
						}
					}
				}
			}
			
			

			// PGVector 유사도 검색 시간 측정 끝
			long searchEnd = System.currentTimeMillis();
			
			
			
			// PGVector 가 비어있는 경우
			if (docs == null || docs.isEmpty()) {
				return Collections.emptyList();
			}
			
			// PostgreSQL pgVector 유사 검색
			// 이 유사도 검색과 위의 유사도 검색은 무엇인 다른가?
//			List<Map<String, Object>> recipes = recipeMapper.findBySimilarRecipes(vectorString, 5);
			                                    // 두번째 파리미터값인 5는 LIMIT 의 값으로 PostgreSQL 에서 SELECT 조회 결과의 최대 행(row) 개수를 제한하는 구문으로 사용되어지는 값임.
			
			
			// 사용자가 보유한 재료 목록을 정규화하여 중복되지 않는 Set으로 가져오기
			// 이를 토대로 추천 레시피에 필요한 전체 재료중 존재하는 재료와 부족한 재료를 알려주기 위한 것에 사용하기 위한것임.
			Set<String> ownedIngredients = normalizeOwnedIngredients(ingredients);
			
			// js에 보내주기 위한 결과 List
			List<Map<String , Object>> results = new ArrayList<>();
			
			// metadata 꺼내기 + 재료 일치율 계산
			for(Document doc : docs) {
				Map<String, Object> meta = doc.getMetadata();
				String rid = String.valueOf(meta.get("recipeId"));
			    double qScore = questionScoreMap.getOrDefault(rid, 0.0);

//				// PGVector가 질문과 어울리는 레시피를 잘 찾아왔는지(title),
//			    // 그리고 DB에 저장된 재료명 형태가 사용자 입력("돼지고기", "김치", "두부")과 어떻게 다른지(ingredients) 눈으로 확인한다.
//			    log.info("[검색결과 확인] score={}, title={}, ingredients={}",
//			            doc.getScore(), meta.get("title"), meta.get("ingredients"));
				

			    log.info("[검색결과 확인] score={}, qScore={}, title={}, ingredients={}",
			            doc.getScore(), qScore, meta.get("title"), meta.get("ingredients"));
				
			    
				// metadata.ingredients 는 반환형이 ? 임 아무거나 들어올 수 있음
				// List<String> 형변환 해야 한다.
				
				Object rawIngredients = meta.get("ingredients");
				
				// 튜닝 1
				List<String> requiredIngredients = (rawIngredients instanceof List<?> list)
				        ? list.stream()
				                .map(String::valueOf)
				                .map(String::trim)
				                .filter(s -> !s.isEmpty())
				                .distinct() // 같은 레시피 안에 "양파"가 2번 들어있을 때 중복 카운트 방지
				                .collect(Collectors.toList())
				        : Collections.emptyList();
				
				List<String> haveIngredients = calculateHaveIngredients(requiredIngredients, ownedIngredients);
				List<String> missingIngredients = calculateMissingIngredients(requiredIngredients, ownedIngredients);
                int matchRate = calculateMatchRate(requiredIngredients, haveIngredients);			
			
                // metadata.categories 
                String typeCa = "";
                String recipeCa = "";
                if (meta.get("categories") instanceof List<?> cats) {
                    if (cats.size() > 1 && cats.get(1) != null) typeCa = String.valueOf(cats.get(1));
                    if (cats.size() > 3 && cats.get(3) != null) recipeCa = String.valueOf(cats.get(3));
                }
                
             // 8000번 JS(renderRecipes)가 기대하는 키 이름에 맞춰 조립
                Map<String, Object> recipeMap = new HashMap<>();
                recipeMap.put("rcp_seq", meta.get("recipeId"));
                recipeMap.put("rcp_nm", meta.get("title"));
                recipeMap.put("rcp_pat2", typeCa);
                recipeMap.put("rcp_way2", recipeCa);
                recipeMap.put("att_file_no_main", meta.get("imageFile"));
                recipeMap.put("haveIngredients", haveIngredients);
                recipeMap.put("missingIngredients", missingIngredients);
                recipeMap.put("matchRate", matchRate);
                recipeMap.put("content", doc.getText());
                recipeMap.put("cookTime", meta.get("cookTime"));
                recipeMap.put("difficulty", meta.get("difficulty"));
                recipeMap.put("vectorScore", doc.getScore() != null ? doc.getScore() : 0.0); // 질문 유사도 점수 보관
                recipeMap.put("questionScore", qScore); // 질문 단독 유사도 점수 보관
                
                if (meta.get("categories") instanceof List<?> cats && !cats.isEmpty()) {
                    recipeMap.put("situationCa", cats.get(0));
                }
                
                results.add(recipeMap);
			}
			

			if (maxMinutes != null) {
			    List<Object> allowed = COOK_TIMES.stream()
			            .filter(t -> !t.contains("이상"))
			            .filter(t -> parseMinutes(t) <= maxMinutes)
			            .collect(Collectors.toList());

			    if (allowed.isEmpty()) return Collections.emptyList();
			    timeFilter = new FilterExpressionBuilder().in("cookTime", allowed).build();
			}
			log.info("[시간 필터] maxMinutes={}, filter={}", maxMinutes, timeFilter);
			
			// 튜닝 4
			// 임베딩 모델은 10 20 30 등 숫자가 서로 다른 숫자임을 구분할 수 있지만
			// 10 <= 30 이라는 크기 단위 계산은 불가능하다
			// 그래서 DB나 자바 코드에서 숫자/조건 필터를 먼저 거치고 통과한 문서만 LLM에 넘기는 것이 효과적이다.

			
			// 1차 필터: 보유 재료 일치율 1% 이상만 남김
			List<Map<String, Object>> candidates = results.stream()
					 								      .filter(r -> (int)r.get("matchRate") > 0)
					 								      .collect(Collectors.toList());
			
			
			// why: 시간 조건("15분 안에" 등)이 있는 질문은 qScore가 0.45대로 낮게 나와도 실제로는 조건에 맞는 10~15분 요리가 탈락할 수 있음
			// how: 시간 조건이 없을 때(maxMinutes == null)만 qScore >= 0.48 필터를 적용하고, 시간 조건이 있을 때는 아래 timeMatched에 맡김
			// what we want: "15분 이내" 질문에서 양배추두부찜(10분이내) 등 조건 충족 레시피가 누락 없이 전부 살아남음
			if (!textQuestion.isEmpty() && maxMinutes == null) {
				candidates = candidates.stream()
						.filter(r -> ((Number) r.getOrDefault("questionScore", 0.0)).doubleValue() >= 0.48)
						.collect(Collectors.toList());
			}
			
			
			List<Map<String, Object>> topRecipes = candidates.stream()
					.sorted((a, b) -> Double.compare(
							calculateSortScore(b, textQuestion, maxMinutes),
			                calculateSortScore(a, textQuestion, maxMinutes)
			        ))
					.limit(5)
					.collect(Collectors.toList());
			
			// 재료 일치율 높은 순으로 재정렬 (동점이면 벡터 유사도 순 유지) 후 상위 5건 반환
			// 단 0%인 레시피는 제외함 최대 5개 반환
			// 튜닝 2
			
			// 튜닝 3
			// 재료 일치율 0%는 제외하고, 질문 유무/조건을 반영한 종합 점수로 정렬 후 최대 5건 반환
//			results.sort((a, b) -> Integer.compare((int) b.get("matchRate"), (int) a.get("matchRate")));
//            List<Map<String, Object>> topRecipes = results.stream()
//									                      .filter(r -> (int) r.get("matchRate") > 0)
//									                      .sorted((a, b) -> Double.compare(
//									                              calculateSortScore(b, textQuestion, maxMinutes),
//									                              calculateSortScore(a, textQuestion, maxMinutes)
//									                      ))
//									                      .limit(5)
//									                      .collect(Collectors.toList());
			
			
			long reasonStart = System.currentTimeMillis();
			

			
            //  ChatClient(qwen2.5:3b)로 추천 이유 일괄 생성
            attachRecommendReasons(topRecipes, textQuestion);

            
            long end = System.currentTimeMillis();
            
            log.info("[성능측정] 벡터검색={}ms, LLM추천이유={}ms, AI서버합계={}ms, 추천수={}",
                    (searchEnd - totalStart), (end - reasonStart), (end - totalStart), topRecipes.size());
            
            return topRecipes;
            
		} catch (Exception e) {
			log.info("recommendRecipes : ", e);
			
			return Collections.emptyList();
			// Collections.emptyList()는 데이터가 하나도 없는 빈 List를 반환하는 정적(static) 메서드
		}
	}
	
	/**
	 * [정렬 점수 계산]
	 * 왜: 질문이 없을 때는 재료 일치율이 최우선이지만, 질문이 있을 때는 질문 의도(유사도·조리시간)가
	 *     단순 재료 일치율보다 밀리지 않도록 함께 반영해야 합니다.
	 * 어떻게:
	 *   1) 질문이 비어 있으면: matchRate 최우선 (동점이면 vectorScore 높은 순)
	 *   2) 질문이 있으면: vectorScore(60%) + matchRate(40%)로 합산하고,
	 *      질문에 시간 제한(예: 10분 이내)이 있는데 그 안에 조리 가능하면 +100점 가산
	 * 기대 결과: "10분 이내" 질문에는 10분이내 요리가 1등으로 올라오고, 재료만 넣었을 땐 일치율 순 유지
	 */
	private double calculateSortScore(Map<String, Object> recipe, String textQuestion, Integer maxMinutes) {
	    int matchRate = ((Number) recipe.getOrDefault("matchRate", 0)).intValue();
	    double vectorScore = ((Number) recipe.getOrDefault("vectorScore", 0.0)).doubleValue();

	    // 질문이 없으면 재료 일치율 우선 (동점 시 벡터 유사도 순)
	    if (textQuestion == null || textQuestion.isBlank()) {
	        return matchRate * 100.0 + vectorScore;
	    }

	    // 질문이 있으면 벡터 유사도(질문 의도)와 재료 일치율을 함께 반영
	    double score = (vectorScore * 100.0) * 0.6 + matchRate * 0.4;

	    // 질문에 시간 제한("10분 이내" 등)이 있을 때, 조리시간이 그 이하인 레시피에 우선순위 부여
	    if (maxMinutes != null) {
	        Integer cookMin = parseMinutes(recipe.get("cookTime"));
	        if (cookMin != null && cookMin <= maxMinutes) {
	            score += 100.0;
	        }
	    }

	    return score;
	}

	
	// why: 제외 표현(이상/넘는 등)을 일일이 나열하는 블랙리스트 방식은 누락이 생기기 쉬워, 상한선 표현만 허용하는 화이트리스트 방식으로 전환
	// how: 숫자+시간/분 뒤에 (이내|이하|미만|안에|안으로|내로|만에|컷)이 붙은 경우에만 최대 시간 추출
	// what we want: "15분 이내/안에/만에"만 <=15 필터를 적용하고, "15분 이상/정도/걸리는" 등은 역방향 필터가 절대 걸리지 않게 보호
	private Integer parseMaxMinutes(String question) {
	    if (question == null) return null;

	    Matcher m = TIME_LIMIT.matcher(question);
	    if (!m.find()) return null;

	    if (m.group(4) != null) return Integer.parseInt(m.group(4));

	    int minutes = Integer.parseInt(m.group(1)) * 60;
	    if (m.group(2) != null) minutes += Integer.parseInt(m.group(2));
	    else if (m.group(3) != null) minutes += 30;
	    return minutes;
	}
		
	/**
	 * [조리시간/질문 시간 추출 도우미]
	 * 왜: "10분 이내 초간단 요리"나 DB의 "10분이내", "1시간이내" 문자열을 숫자(분)로 비교하기 위함입니다.
	 */
	private Integer parseMinutes(Object textObj) {
	    if (textObj == null) {
	        return null;
	    }

	    String text = String.valueOf(textObj);
	    
	    Matcher hourMatcher = Pattern.compile("(\\d+)\\s*시간").matcher(text);
	    if (hourMatcher.find()) {
	        return Integer.parseInt(hourMatcher.group(1)) * 60;
	    }

	    Matcher minMatcher = Pattern.compile("(\\d+)\\s*분").matcher(text);
	    if (minMatcher.find()) {
	        return Integer.parseInt(minMatcher.group(1));
	    }

	    return null;
	}
	
	
	/**
	 * 리스트에 있는 여러 개의 재료를 공백을 기준으로 나눔, 데이터 정제과정
	 * 하나의 문자열로 합치는 메서드
	 * 
	 * @param ingredients
	 * @return 소고기 돼지고기 양파 감자 대파
	 */
	private String convertIngredients(List<String> ingredients) {
		// Arrays.stream() : 배열을 Stream으로 변환
		// flatMap() : 여러 Stream을 하나의 Stream 으로 만든다.
		// map(String::trim) : 각 재료의 앞뒤 공백 제거
		return ingredients.stream()  // List<String>을 Stream으로 변환합니다. Stream은 컬렉션의 데이터를 순차적으로 가공하거나 필터링할 때 사용하는 Java API입니다. 
				.flatMap(s -> Arrays.stream(s.split("\\|")))   // 문자열을 | 기호를 기준으로 분리하여 배열로 만들고, 만들어진 문자열 배열을 Stream으로 변환한 후, 여러 Stream을 하나의 Stream 으로 만든다.  
				.map(s -> s.trim())  // 앞뒤 공백을 제거한다. 예를 들어 " 소고기 "는 "소고기"로 변환됩니다.
				.filter(s -> !s.isEmpty()) // |로 분리하고 trim()을 적용한 후 빈 문자열이 된 요소를 제거합니다. 예를 들어 "소고기|   |양파"를 분리하면 가운데 공백만 있는 항목이 생깁니다. trim() 이후 빈 문자열이 되므로 이 단계에서 제외됩니다.
				.map(s -> s.replaceAll("\\s+", "")) // 문자열 내부에 존재하는 공백 문자까지 제거합니다. \\s+는 정규표현식으로, 하나 이상의 공백 문자를 의미합니다 
				.collect(Collectors.joining(" "));  // Collectors.joining(" ") 은 Stream에 남아 있는 모든 문자열을 공백 한 칸으로 연결하는 것이고, .collect(Collectors.joining(" ")) 은 이것을 하나의 String으로 반환해주는 것이다.
		                                            // 예를 들어 "소고기", "돼지고기", "양파", "감자", "대파" 와 같은 요소들이 있다면, 소고기 돼지고기 양파 감자 대파 으로 만들어주는 것이다. 
	}	
	
	/**
	 * 질문 String 을 임베딩용 데이터로 바꾸기 위한 메서드
	 * 
	 * @param question
	 * @return 임베딩용으로 정제된 데이터
	 */
	private String cleanQuestionForEmbedding(String question) {
	    if (question == null || question.isBlank()) {
	        return "";
	    }

	    String cleaned = question
	            .replaceAll("[ㄱ-ㅎㅏ-ㅣ]+", "")          // ㅋㅋㅋ, ㅠㅠ 같은 단독 자음/모음 제거
	            .replaceAll("[^가-힣a-zA-Z0-9\\s]", " ")  // 특수문자는 공백으로 치환 (문맥 유지)
	            .replaceAll("\\s+", " ")                 // 여러 칸 공백/줄바꿈 → 공백 1칸으로 통일
	            .trim();

	    return cleaned;
	}
	
	
	
	/**
	 * 보유 재료 목록에서 각 재료명을 하나하나 비교하기 쉽도록 공백 제거 및 소문자 변환 하여 중복되지 않는 Set으로 변환
	 * - | 기호로 구분된 재료를 각각 분리
	 * - null 및 빈 문자열 제거
	 * - 재료명의 공백 제거 및 소문자 변환
	 * - 중복 제거 및 입력 순서 유지
	 */
	private Set<String> normalizeOwnedIngredients(List<String> ingredients) {

		if (ingredients == null || ingredients.isEmpty()) {
			return Collections.emptySet();
			// 재료 목록이 null이거나 비어 있으면 빈 Set 반환
		}

		return ingredients.stream()
				// null인 재료 문자열 제외
	            .filter(Objects::nonNull)

	            // | 기호로 구분된 재료를 분리하여 하나의 Stream으로 합침
	            .flatMap(s -> Arrays.stream(s.split("\\|")))

	            // 각 재료명을 normalize() 메서드를 실행하여 재료 이름을 비교하기 쉽도록 공백 제거 및 소문자 변환
	            .map(this::normalize)

	            // 정규화 후 빈 문자열이 된 재료 제외
	            .filter(s -> !s.isEmpty())

	            // 중복을 제거하고 입력 순서를 유지하는 LinkedHashSet 생성
	            .collect(Collectors.toCollection(LinkedHashSet::new));
    }
	
	
	// 재료 이름을 비교하기 쉽도록 공백 제거 및 소문자 변환
    private String normalize(String ingredient) {
    	if (ingredient == null) {
    		return "";
    	}

    	return ingredient.replaceAll("\\s+", "").toLowerCase();
	}
    /*
		예를 들어 다음과 같이 변환됩니다.
		-------------------------------
		 원래 재료 		이름	변환 결과
		-------------------------------
		 "대 파"			"대파"
		 "소 고 기"		"소고기"
		 " Apple "		"apple"
		 "MILK"			"milk" 
     */
	
    
    // 레시피에 필요한 재료 중 내가 가지고 있는 재료만 추출해주는 메서드
    /*
       레시피에 필요한 재료( List<String> requiredIngredients ) : 소고기, 양파, 감자, 당근, 오렌지, 마늘, 콩나물 
       내가 가지고 있는 재료( Set<String> ownedIngredients ) : 소고기, 감자, 계란, 오렌지즙 
       메서드 실행 결과 : 소고기, 감자
     */
	private List<String> calculateHaveIngredients(List<String> requiredIngredients,	Set<String> ownedIngredients) {

		return requiredIngredients.stream()
	            .filter(item -> isIngredientMatched(item, ownedIngredients))
	            .collect(Collectors.toList());
		/*
		     String의 contains()와 Set의 contains()는 동작 방식이 다르다.
		     
		     String.contains()는 문자열 안에 특정 문자열이 포함되어 있는지 검사하는 것입니다.
		     String str = "오렌지즙";
             System.out.println(str.contains("오렌지")); // true
             
             Set.contains()는 Set에 해당 요소가 존재하는지 검사하는 것입니다.
             문자열의 일부가 포함되어 있는지를 검사하는 것이 아닙니다.
		     Set<String> ownedIngredients = Set.of("소고기", "감자", "계란", "오렌지즙");
			 System.out.println(ownedIngredients.contains("오렌지"));   // false
			 System.out.println(ownedIngredients.contains("오렌지즙"));  // true 
		 */
    }

	
	// 레시피에 필요한 재료 중 내가 가지고 있지 않는 재료만 추출해주는 메서드
	/*
       레시피에 필요한 재료( List<String> requiredIngredients ) : 소고기, 양파, 감자, 당근, 오렌지, 마늘, 콩나물 
       내가 가지고 있는 재료( Set<String> ownedIngredients ) : 소고기, 감자, 계란, 오렌지즙
       메서드 실행 결과 : 양파, 당근, 오렌지, 마늘, 콩나물
    */
	private List<String> calculateMissingIngredients(List<String> requiredIngredients, Set<String> ownedIngredients) {

		return requiredIngredients.stream()
	            .filter(item -> !isIngredientMatched(item, ownedIngredients))
	            .collect(Collectors.toList());
	}

	// 재료 일치율 계산 (0~100 정수 백분율)
	private int calculateMatchRate(List<String> requiredIngredients, List<String> haveIngredients) {

		if (requiredIngredients == null || requiredIngredients.isEmpty()) {
			return 0;
		}

		return (int) Math.round(haveIngredients.size() * 100.0 / requiredIngredients.size());
    }
	
	
	// 추천 이유 생성
	// 예전: 일치율 n% 같은 숫자보다 내 질문/재료에 왜 이요리가 맞는지 근거가 중요함
	
	// 질문 유무에 따라 작성 기준을 다르게 지시 
	private int attachRecommendReasons(List<Map<String, Object>> recipes, String question) {
        if (recipes.isEmpty()) {
            return 0;
        }
        
        boolean hasQuestion = question != null && !question.isBlank();

        // 프롬프트용 레시피 요약 블록 조립
        StringBuilder contextBuilder = new StringBuilder();
        for (Map<String, Object> recipe : recipes) {
            
            
            contextBuilder.append("- recipeId: ").append(recipe.get("rcp_seq"))
			              .append(" | 제목: ").append(recipe.get("rcp_nm"))
			              .append(" | 상황: ").append(recipe.get("situationCa"))
			              .append(" | 분류: ").append(recipe.get("rcp_pat2"))
			              .append(" | 조리시간: ").append(recipe.get("cookTime"))
			              .append(" | 난이도: ").append(recipe.get("difficulty"))
			              .append(" | 보유재료: ").append(recipe.get("haveIngredients"))
//   모델이 이미 받은 제목·분류를 '요약'으로 중복 읽거나, 쓰지도 못할 '부족재료'까지 읽느라 Prefill 시간이 늘어나는 것을 방지
//			              .append(" | 부족재료: ").append(recipe.get("missingIngredients"))
//			              .append("\n  요약: ").append(shortContent)
			              .append("\n");
        }

     // 질문 유무에 따라 추천 이유 작성 초점을 분리
//        String focusRule = hasQuestion
//                ? "사용자의 질문 조건(원하는 요리 종류, 조리시간, 상황 등)에 이 레시피가 왜 잘 맞는지와 보유 재료 활용을 중심으로 작성해."
//                : "보유 재료가 이 요리의 주재료/양념으로 어떻게 쓰이는지와 조리시간·난이도·부족 재료 부담이 어떤지 중심으로 작성해.";

        // why: 2.4B 한국어 모델이 영어 예시('Yet')를 보면 영어를 떠올리거나, 어미가 '~다'(해라체)로 흔들리는 현상을 방지하기 위함
        // how: 영어 예시를 제거하고 순수 한글 + 존댓말('~습니다/~해요') 고정 규칙을 명시 (포맷 인자 4개는 기존과 동일)
        // what we want: 영어/한자/반말 없이 일관된 존댓말의 순수 한국어 추천 이유 생성
//        String userPrompt = String.format("""
//                너는 한식맛ZIP AI 요리 도우미야.
//                반드시 아래 제공된 레시피 정보에만 근거해서 각 레시피의 추천 이유를 자연스러운 한국어 한 문장(50~60자)으로 작성해.
//                %s
//                - '부족재료'에 있는 재료는 아예 문장에 언급하지 말고, 오직 '보유재료'와 레시피 제목·상황·조리시간만 활용해.
//                - "~만드는 건 ~한 조리입니다" 같은 어색한 번역투를 쓰지 마.
//                - 일치율(%%) 숫자는 문장에 쓰지 말고, 제공되지 않은 재료나 효능은 지어내지 마.
//                - 아래 %d개 레시피 모두에 대해 하나도 빠짐없이 응답해.
//                - 반드시 '~습니다/~해요' 존댓말과 순수 한글로만 작성하고, 영어·한자·'~다' 말투는 절대 쓰지 마.
//
//                [사용자 질문]: %s
//                [추천 후보 레시피]:
//                %s
//                [출력 규칙]:
//                - 반드시 하나의 JSON 배열([...])로만 응답하고, 레시피마다 []를 따로 열지 마.
//                - 다른 설명은 절대 붙이지 마.
//                [{"recipeId": 위 목록의 recipeId 숫자, "recommendReason": "..."}]
//                """,
//                focusRule,
//                recipes.size(),
//                hasQuestion ? question : "질문 없음 (보유 재료 기반 추천)",
//                contextBuilder.toString()
//        );
        
        // 프롬포트 수정
//        String userPrompt = String.format("""
//                너는 한식맛ZIP AI 요리 도우미야.
//                반드시 아래 레시피 정보에만 근거해 각 추천 이유를 ***40~50자 내외의 간결한 한국어 단문 한 문장**으로 작성해.
//                %s
//				- 반드시 '보유재료' 중 1~2개 이름과 조리시간·질문 의도를 문장에 포함해.
//				- '부족재료'는 절대 언급하지 말고, 쉼표(,)로 문장을 길게 이어붙이지 마.
//				- 일치율(%%) 숫자나 없는 재료·효능은 지어내지 마.
//				- 아래 %d개 레시피 모두 빠짐없이 응답해.
//				- 반드시 '~습니다/~해요' 존댓말과 순수 한글로만 작성하고, 영어·한자·'~다' 말투는 절대 쓰지 마.
//
//                [사용자 질문]: %s
//                [추천 후보 레시피]:
//                %s
//                [출력 규칙]:
//        		- 코드블록(```)이나 줄바꿈 설명 없이 아래 형태의 한 줄 JSON 배열로만 응답해.
//                [{"recipeId": 위 목록의 recipeId 숫자, "recommendReason": "..."}]
//                """,
//                focusRule,
//                recipes.size(),
//                hasQuestion ? question : "질문 없음 (보유 재료 기반 추천)",
//                contextBuilder.toString()
//        );
//        
// 
        
        // 3차 수정
     // why: 질문이 있을 때는 '질문과 무관한 레시피 제외'를, 질문이 없을 때는 '모든 후보 응답'을 지시해 규칙 충돌 방지
        // how: hasQuestion 여부에 따라 focusRule을 분기
        // what we want: DB에 없는 요리('미역국' 등)를 물으면 억지 추천 대신 빈 배열([]) 반환
        String focusRule = hasQuestion
                ? "사용자의 질문 조건(요리명, 종류, 조리시간, 상황 등)에 실제로 맞는 레시피만 골라 작성해. 특히 사용자가 특정 음식 이름을 요청했는데 목록에 그 음식이 없으면 비슷한 상황의 다른 음식으로 절대 대체하지 말고 반드시 []만 응답해."
                  + " 조리시간 조건은 이미 검증했으니 시간을 이유로 레시피를 제외하지 마."
                : "보유 재료가 이 요리에 어떻게 쓰이는지 중심으로 아래 " + recipes.size() + "개 레시피 모두 빠짐없이 응답해.";
        
        String userPrompt = String.format("""
                너는 한식맛ZIP AI 요리 도우미야.
                반드시 아래 레시피 정보에만 근거해 각 추천 이유를 40~50자 내외의 한국어 한 문장으로 작성해.
                %s
- 반드시 '보유재료' 중 1~2개 이름과 조리시간·질문 의도를 문장에 포함해.
- '부족재료'는 절대 언급하지 말고, 쉼표(,)로 문장을 길게 이어붙이지 마.
- 일치율(%%) 숫자나 없는 재료·효능은 지어내지 마.
- 반드시 '~습니다/~해요' 존댓말과 순수 한글로만 작성하고, 영어·한자·'~다' 말투는 절대 쓰지 마.

                [사용자 질문]: %s
                [추천 후보 레시피]:
                %s
                [출력 규칙]:
- 코드블록(```)이나 설명 없이 아래 형태의 한 줄 JSON 배열로만 응답해.
                [{"recipeId": 위 목록의 recipeId 숫자, "recommendReason": "..."}]
                """,
                focusRule,
                hasQuestion ? question : "질문 없음 (보유 재료 기반 추천)",
                contextBuilder.toString()
        );
        
        
        
        
        
        Map<String, String> reasonMap = new HashMap<>();
        boolean llmParsed = false;
        try {
            ChatClient chatClient = chatClientBuilder.build();
            String rawResponse = chatClient.prompt()
                    .user(userPrompt)
                    .call()
                    .content();

            log.info("LLM 추천 이유 원본 응답: {}", rawResponse);

            String jsonArray = extractFirstJsonArray(rawResponse);
            if (jsonArray != null) {
            	List<Map<String, Object>> parsed = objectMapper.readValue(
                        jsonArray,
                        new TypeReference<List<Map<String, Object>>>() {}
                );
            	llmParsed = true;
                for (Map<String, Object> item : parsed) {
                    String id = String.valueOf(item.get("recipeId"));
                    String reason = item.get("recommendReason") == null ? "" : String.valueOf(item.get("recommendReason")).trim();
                    if (!reason.isEmpty()) {
                        reasonMap.put(id, reason);
                    }
                }
            }
        } catch (Exception e) {
            log.warn("추천 이유 LLM 생성/파싱 실패 (기본 문구로 대체) : {}", e.getMessage());
        }

     // 각 레시피에 추천 이유 주입 (누락 시 메타데이터 기반 자연어 폴백)
//        int fallbackCount = 0;
//        
//        for (Map<String, Object> recipe : recipes) {
//            String id = String.valueOf(recipe.get("rcp_seq"));
//            String reason = reasonMap.get(id);
//
//            if (reason == null || reason.isBlank()) {
//                fallbackCount++;
//                @SuppressWarnings("unchecked")
//                List<String> have = (List<String>) recipe.get("haveIngredients");
//                String haveText = (have == null || have.isEmpty()) ? "선택한 재료" : String.join(", ", have);
//                String cookTime = recipe.get("cookTime") == null ? "간단하게" : String.valueOf(recipe.get("cookTime"));
//                String category = recipe.get("rcp_pat2") == null ? "한식" : String.valueOf(recipe.get("rcp_pat2"));
//
//                reason = hasQuestion
//                        ? String.format("보유하신 %s를 활용해 %s로 완성할 수 있는 %s 요리입니다.", haveText, cookTime, category)
//                        : String.format("보유하신 %s로 %s로 부담 없이 만들기 좋은 %s 요리입니다.", haveText, cookTime, category);
//            }
//            recipe.put("recommendReason", reason);
//        }
//        return fallbackCount;
        
     // why: 질문이 있고 LLM이 정상적으로 JSON 필터링을 마쳤다면, 제외된 레시피를 폴백으로 다시 살리지 않기 위함
        // how: hasQuestion && llmParsed인 경우 reasonMap에 없는 레시피를 리스트에서 제거하고, 파싱 실패나 질문 없을 때만 폴백 동작
        // what we want: '미역국' 같은 무관한 질문 시 0건 반환, 일반/실패 시 안전한 폴백 유지
        int fallbackCount = 0;
        Iterator<Map<String, Object>> it = recipes.iterator();
        while (it.hasNext()) {
            Map<String, Object> recipe = it.next();
            String id = String.valueOf(recipe.get("rcp_seq"));
            String reason = reasonMap.get(id);

            if (reason == null || reason.isBlank()) {
                if (hasQuestion && llmParsed) {
                    it.remove();
                    continue;
                }
                fallbackCount++;
                @SuppressWarnings("unchecked")
                List<String> have = (List<String>) recipe.get("haveIngredients");
                String haveText = (have == null || have.isEmpty()) ? "선택한 재료" : String.join(", ", have);
                String cookTime = recipe.get("cookTime") == null ? "간단하게" : String.valueOf(recipe.get("cookTime"));
                String category = recipe.get("rcp_pat2") == null ? "한식" : String.valueOf(recipe.get("rcp_pat2"));

                reason = hasQuestion
                        ? String.format("보유하신 %s를 활용해 %s로 완성할 수 있는 %s 요리입니다.", haveText, cookTime, category)
                        : String.format("보유하신 %s로 %s로 부담 없이 만들기 좋은 %s 요리입니다.", haveText, cookTime, category);
            }
            recipe.put("recommendReason", reason);
        }
        return fallbackCount;
    }	
	
	
	private String extractFirstJsonArray(String text) {
        if (text == null) return null;

        int start = text.indexOf('[');
        if (start == -1) return null;

        int depth = 0;
        boolean inString = false;
        boolean escaped = false;

        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (c == '\\') {
                escaped = true;
                continue;
            }
            if (c == '"') {
                inString = !inString;
                continue;
            }
            if (!inString) {
                if (c == '[') depth++;
                else if (c == ']') {
                    depth--;
                    if (depth == 0) {
                        return text.substring(start, i + 1);
                    }
                }
            }
        }
        return null;
    }
	
	
	/**
	 * [왜 이렇게 구현했나?]
	 * DB 재료명에는 "다진마늘", "부침용 두부", "소고기(불고기용)"처럼 수식어나 괄호가 붙어 있는 경우가 많아
	 * 단순 Set.contains()만 쓰면 실제 가진 재료도 부족 재료로 빠진다.
	 *
	 * [어떻게 동작하나?]
	 * 1. 비교 전 괄호 안 내용("소고기(불고기용)" -> "소고기")과 공백을 제거한다.
	 * 2. 정확히 같은 이름이면 바로 매칭(true)한다.
	 * 3. 이름이 다르면 보유 재료가 2글자 이상일 때만 끝부분 일치(endsWith)를 허용한다.
	 *    (1글자 재료 "무"가 "열무"에 잘못 매칭되는 함정을 막기 위함)
	 *
	 * [우리가 원하는 바]
	 * "다진마늘" <-> "마늘" : 매칭 O
	 * "파프리카" <-> "파"   : 매칭 X
	 * "열무"     <-> "무"   : 매칭 X
	 */
	private boolean isIngredientMatched(String requiredItem, Set<String> ownedIngredients) {
	    // 괄호 제거 + 공백 제거 + 소문자 변환
	    String req = normalizeForMatch(requiredItem);
	    if (req.isEmpty()) {
	        return false;
	    }

	    // 1순위: 완전히 똑같은 재료가 있으면 바로 매칭
	    if (ownedIngredients.contains(req)) {
	        return true;
	    }

	    // 2순위: 보유 재료가 2글자 이상이고, DB 재료명이 그 이름으로 끝나면 매칭
	    // 예: req="다진마늘", owned="마늘" -> "다진마늘".endsWith("마늘") == true
	    for (String owned : ownedIngredients) {
	        if (owned.length() >= 2 && req.endsWith(owned)) {
	            return true;
	        }
	    }

	    return false;
	}

	// 괄호 내용("소고기(불고기용)" -> "소고기")까지 함께 정리하는 정규화 메서드
	private String normalizeForMatch(String ingredient) {
	    if (ingredient == null) {
	        return "";
	    }
	    return ingredient
	            .replaceAll("\\([^)]*\\)", "") // 괄호와 괄호 안 설명 제거
	            .replaceAll("\\s+", "")         // 모든 공백 제거
	            .toLowerCase();
	}
	

}
