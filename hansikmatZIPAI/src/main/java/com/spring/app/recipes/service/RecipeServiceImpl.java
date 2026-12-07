package com.spring.app.recipes.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Service;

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
      일반적으로 벡터를 생성한 후 별도의 계산이나 벡터 데이터베이스 검색을 통해 유사도를 구      
*/



@Service
@RequiredArgsConstructor
@Slf4j
public class RecipeServiceImpl implements RecipeService {
	
	private final VectorStore vectorStore; // RecipeMapper, EmbeddingModel 대신 VectorStore 주입
	// EmbeddingModel 은 사용자가 선택한 재료 및 질문에 대한 원본 데이터를 벡터로 변환하는 임베딩을 위한 임베딩 모델
	
	private final ChatClient.Builder chatClientBuilder;
	private final ObjectMapper objectMapper;

	// 검색 설정 (평가 CSV에 함께 기록하기 위해 상수로 공개)
	public static final int SEARCH_TOP_K = 10;
	public static final double SIMILARITY_THRESHOLD = 0.3;

	//RecipeServiceImpl.java 내부에 추가
	public record EvalSnapshot(
	     String searchQuery,
	     List<Document> retrievedDocs,
	     List<Map<String, Object>> topRecipes,
	     Map<String, String> recipeContexts,
	     long searchMs,
	     long llmMs,
	     long totalMs,
	     String status,        // OK / NO_RESULT / ERROR
	     int fallbackCount,    // LLM 추천 이유 생성 실패로 폴백 문구가 쓰인 레시피 수
	     String errorMessage   // status 가 ERROR 일 때만 값이 있음 (그 외 빈 문자열)
	) {
	    public static final String STATUS_OK = "OK";
	    public static final String STATUS_NO_RESULT = "NO_RESULT";
	    public static final String STATUS_ERROR = "ERROR";
	}
	
	/*
	@Override
	public List<Map<String, Object>> recommendRecipes(List<String> ingredients, String question) {
		
		// 사용자가 선택한 재료들을 사용하여 만들 수 있는 레시피 검색
		try {
			String textIngredients = convertIngredients(ingredients);
			
//			System.out.println("~~~ 확인용 textIngredients: " + textIngredients);
			// ~~~ 확인용 textIngredients: 소고기 테스트 목이버섯 문어 미역 버터 치즈 다시마 조개 굴 달걀 우유 콩 콩나물 양파 당근 고추 대파 마늘 가지 애호박 오이 배추 상추 시금치 양배추 무
			
			String textQuestion = cleanQuestionForEmbedding(question);
			
			// 1. 질문 유무에 따른 검색 쿼리 조합
			String searchQuery = textQuestion.isEmpty()
					? "재료: " + textIngredients
					: textQuestion + "\n재료: " + textIngredients;
			log.info("[VectorStore 검색 쿼리] {}", searchQuery);
			
			// 2. PGVector 유사도 검색 실행 (후보 최대 15개 조회)
			List<Document> docs = vectorStore.similaritySearch(
					SearchRequest.builder()
							.query(searchQuery)
							.topK(15)
							.similarityThreshold(0.3)
							.build()
			);
			
			// PGVector 가 비어있는 경우
			if (docs == null || docs.isEmpty()) {
				return Collections.emptyList();
			}
			
			// PostgreSQL pgVector 유사 검색
//			List<Map<String, Object>> recipes = recipeMapper.findBySimilarRecipes(vectorString, 5);
			                                    // 두번째 파리미터값인 5는 LIMIT 의 값으로 PostgreSQL 에서 SELECT 조회 결과의 최대 행(row) 개수를 제한하는 구문으로 사용되어지는 값임.
			
			
			// 사용자가 보유한 재료 목록을 정규화하여 중복되지 않는 Set으로 가져오기
			// 이를 토대로 추천 레시피에 필요한 전체 재료중 존재하는 재료와 부족한 재료를 알려주기 위한 것에 사용하기 위한것임.
			Set<String> ownedIngredients = normalizeOwnedIngredients(ingredients);
			
			List<Map<String , Object>> results = new ArrayList<>();
			
			// metadata 꺼내기 + 재료 일치율 계산
			for(Document doc : docs) {
				Map<String, Object> meta = doc.getMetadata();
				
				// metadata.ingredients 는 반환형이 ? 임 아무거나 들어올 수 있음
				// List<String> 형변환 해야 한다.
				Object rawIngredients = meta.get("ingredients");
				List<String> requiredIngredients = (rawIngredients instanceof List<?> list)
						? list.stream().map(String::valueOf).collect(Collectors.toList())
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
                Map<String, Object> recipeMap = new java.util.HashMap<>();
                recipeMap.put("rcp_seq", meta.get("recipeId"));
                recipeMap.put("rcp_nm", meta.get("title"));
                recipeMap.put("rcp_pat2", typeCa);
                recipeMap.put("rcp_way2", recipeCa);
                recipeMap.put("att_file_no_main", meta.get("imageFile"));
                recipeMap.put("haveIngredients", haveIngredients);
                recipeMap.put("missingIngredients", missingIngredients);
                recipeMap.put("matchRate", matchRate);
                recipeMap.put("_content", doc.getText());
                
                results.add(recipeMap);
			}
			
			// 재료 일치율 높은 순으로 재정렬 (동점이면 벡터 유사도 순 유지) 후 상위 5건 반환
			results.sort((a, b) -> Integer.compare((int) b.get("matchRate"), (int) a.get("matchRate")));
            List<Map<String, Object>> topRecipes = results.stream().limit(5).collect(Collectors.toList());
						
         //  ChatClient(qwen2.5:3b)로 추천 이유 일괄 생성
            attachRecommendReasons(topRecipes, textQuestion);

            return topRecipes;
            
		} catch (Exception e) {
			log.info("recommendRecipes : ", e);
			
			return Collections.emptyList();
			// Collections.emptyList()는 데이터가 하나도 없는 빈 List를 반환하는 정적(static) 메서드
		}
	}
	*/
	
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
	
	// float[] -> pgvector 문자열로 변환
	// pgVector에서는 다음 형태를 사용 : [0.1,0.2,0.3,...]
	private String convertVectorToString(float[] vector) {
        String embedding = Arrays.stream(toDoubleArray(vector))  // float[]를 double[]로 변환한 후, 배열을 Stream으로 변환합니다.
        		.mapToObj(Double::toString)  // DoubleStream의 요소를 String으로 변환하려면 mapToObj()를 사용해야 합니다. 각 숫자를 문자열로 변환
        	//  또는
        	//	.mapToObj(d -> Double.toString(d))  // DoubleStream의 요소를 String으로 변환하려면 mapToObj()를 사용해야 합니다. 각 숫자를 문자열로 변환 
        		.collect(Collectors.joining(",", "[", "]")); // Stream에 있는 여러 문자열을 쉼표(,)로 연결하고, 전체 문자열의 앞에는 [를, 뒤에는 ]를 붙여 하나의 문자열로 만든다.   
        				// 첫 번째 ",": 각 값 사이에 넣을 구분자
        				// 두 번째 "[": 문자열의 시작 부분
        				// 세 번째 "]": 문자열의 끝 부분
        
        return embedding;
	}	

	private double[] toDoubleArray(float[] vector) {
		double[] result = new double[vector.length];

		for (int i = 0; i < vector.length; i++) {
			result[i] = vector[i];
		}

		return result;
	}
	
	
	// 레시피의 재료 정보에서 섹션 제목, 괄호 안의 설명, 수량 및 단위를 제거하고 재료명만 추출하여 List<String>으로 반환하는 메서드
	/*
	   >> 변환 전: 재료 원본 문자열 <<
		  [주재료]
		  소고기 200g, 양파 1개, 감자 2개
		  [양념장]
		  간장 2큰술, 설탕 1작은술, 소금 약간 

       >> 변환 후: 재료명 목록 <<
		  소고기 
		  양파 
		  감자
		  간장
		  설탕
		  소금
		
		  최종 반환 자료형은 List<String>입니다.
	 */
	private List<String> parseIngredients(String parts) {
		
		if (parts == null || parts.trim().isEmpty()) {
			return Collections.emptyList();
		}
		
		// 일반 괄호 ()와 전각 괄호 （） 안의 내용을 제거하기 위한 정규표현식 패턴을 정의
	    final Pattern PARENTHESES = Pattern.compile("\\([^)]*\\)|（[^）]*）");
	    // Pattern.compile()은 정규표현식을 컴파일하여 Pattern 객체를 생성하는 메서드입니다.
	    

	    // 재료명 뒤에 붙은 숫자와 단위를 찾아 그 이후의 내용까지 제거하기 위한 정규표현식 패턴을 정의
	    final Pattern QUANTITY = Pattern.compile(
			"\\s*\\d+(?:\\.\\d+)?(?:\\s*/\\s*\\d+)?"
			+ "[½¼¾⅓⅔⅛⅜⅝⅞]?"
			+ "\\s*(?:kg|mg|ml|g|l|개|모|컵|큰술|작은술|"
			+ "줄기|줄|쪽|장|통|cm|mm|스푼|줌|꼬집|알|"
			+ "마리|팩|봉|캔|토막|근|포기|뿌리|대|T|t|Ts)"
			+ ".*$",
			Pattern.CASE_INSENSITIVE
		);

	   // 약간, 적당량 등 숫자가 아닌 말로 표현한 수량을 제거하기 위한 정규표현식 패턴을 정의
	   final Pattern AMOUNT_WORDS = Pattern.compile("(약간|적당량|적당히|조금|취향껏)$");		
		
	   // [주재료], [양념장] 같은 섹션 제목 제거
	   String text = parts.replaceAll("\\[[^\\]]*\\]", "\n");

	   // 일반 괄호 ()와 전각 괄호 （） 안의 내용을 제거하기 위한 패턴에 일치하는 부분을 모두 빈 문자열로 변경합니다.
	   // 괄호 내용 제거. 예를 들면 소고기(불고기용) 200g → 소고기 200g 을 되어짐
	   text = PARENTHESES.matcher(text).replaceAll("");
       
	   String[] items = text.split("[,\\n\\r]+");
	   // 쉼표와 줄바꿈으로 문자열 분리
	   /*
	      예를 들어 다음 문자열이 있다면, 
	      
	      소고기 200g, 양파 1개
          감자 2개
          
          다음과 같은 배열로 분리됩니다.
          
		  String[] items = {"소고기 200g", " 양파 1개", "감자 2개"};
	    */	   
	
	   Set<String> result = new LinkedHashSet<>();
	   // LinkedHashSet 생성
	   /*
	      LinkedHashSet은 다음 두 가지 특징이 있습니다.
          - 중복 데이터를 저장하지 않습니다.
          - 데이터가 처음 추가된 순서를 유지합니다.
          
          예를 들어 다음과 같습니다.
          
          result.add("소고기");
          result.add("양파");
          result.add("소고기");

          System.out.println(result);
          [소고기, 양파]
          중복된 "소고기"는 한 번만 저장됩니다.
	   */
	   
	   for (String item : items) {
		   String name = item.trim();

		   // 건포도 5알, 호두 1/2알, 두유 50g 등의 수량 제거
		   name = QUANTITY.matcher(name).replaceFirst("");
		   /* 숫자와 단위를 제거합니다.
		      예를 들어 "소고기 200g" 은 "소고기"로 변환됩니다.
		      예를 들어 "건포도 5알" 은 "건포도"로 변환됩니다.
		      예를 들어 "호두 1/2알" 은 "호두"로 변환됩니다.
		      
		      replaceFirst("")는 정규표현식에 일치하는 첫 번째 부분만 빈 문자열로 변경합니다. 
		      현재 QUANTITY 패턴은 .*$로 문자열 끝까지 포함하므로, 수량 표현 뒤에 설명이 있으면 그 설명도 함께 제거됩니다.
           */
		   
		   
		   // 말로 수량을 나타내는 단어를 제거합니다.
		   // 예를 들어 "소금 약간" 은 "소금 "으로 변환됩니다.
		   // 예를 들어 "설탕 조금" 은 "설탕 "으로 변환됩니다.
		   name = AMOUNT_WORDS.matcher(name).replaceFirst("");
		   name = name.trim(); // trim()을 다시 적용하고

		   if (!name.isEmpty()) { // 빈 문자열이 아니라면 Set에 저장합니다.
			   result.add(name);
		   }
	   }

	   return new ArrayList<>(result); // Set을 List로 변환하여 반환
	   /*
	      result는 LinkedHashSet<String>이고 메서드의 반환 자료형은 List<String>입니다.
          따라서 new ArrayList<>(result)를 이용해 Set의 요소들을 List로 변환합니다.
          이때 중복이 제거된 상태와 입력 순서가 유지됩니다. 
	    */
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
				.filter(item -> ownedIngredients.contains(normalize(item)))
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
                .filter(item -> !ownedIngredients.contains(normalize(item)))
                .collect(Collectors.toList());
	}

	// 재료 일치율 계산 (0~100 정수 백분율)
	private int calculateMatchRate(List<String> requiredIngredients, List<String> haveIngredients) {

		if (requiredIngredients == null || requiredIngredients.isEmpty()) {
			return 0;
		}

		return (int) Math.round(haveIngredients.size() * 100.0 / requiredIngredients.size());
    }
	
	
	private int attachRecommendReasons(List<Map<String, Object>> recipes, String question) {
        if (recipes.isEmpty()) {
            return 0;
        }

        // 프롬프트용 레시피 요약 블록 조립
        StringBuilder contextBuilder = new StringBuilder();
        for (Map<String, Object> recipe : recipes) {
            contextBuilder.append("- recipeId: ").append(recipe.get("rcp_seq"))
                    .append(" | 제목: ").append(recipe.get("rcp_nm"))
                    .append(" | 일치율: ").append(recipe.get("matchRate")).append("%")
                    .append(" | 보유재료: ").append(recipe.get("haveIngredients"))
                    .append(" | 부족재료: ").append(recipe.get("missingIngredients"))
                    .append("\n  정보: ").append(String.valueOf(recipe.get("_content")).replace("\n", " / "))
                    .append("\n");
        }

        String userPrompt = String.format("""
                너는 한식맛ZIP AI 요리 도우미야.
                반드시 아래 제공된 레시피 정보와 보유/부족 재료 목록에만 근거해서 각 레시피의 추천 이유를 1~2문장(60자 내외)으로 작성해.
                제공되지 않은 재료, 조리 순서, 효능은 절대 지어내지 마.

                [사용자 질문]: %s
                [추천 후보 레시피]:
                %s
                [출력 규칙]:
                - 반드시 아래 JSON 배열 형식으로만 응답하고 다른 설명은 절대 붙이지 마.
                [{"recipeId": 1, "recommendReason": "..."}]
                """,
                question.isEmpty() ? "보유 재료로 만들 수 있는 요리 추천" : question,
                contextBuilder.toString()
        );

        Map<String, String> reasonMap = new java.util.HashMap<>();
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

        // 각 레시피에 추천 이유 주입 (실패 시 Fallback 문구) + 임시 _content 제거
        int fallbackCount = 0;
        for (Map<String, Object> recipe : recipes) {
            recipe.remove("_content");
            String id = String.valueOf(recipe.get("rcp_seq"));
            String reason = reasonMap.get(id);

            if (reason == null || reason.isBlank()) {
                fallbackCount++;
                @SuppressWarnings("unchecked")
                List<String> have = (List<String>) recipe.get("haveIngredients");
                String haveText = (have == null || have.isEmpty()) ? "선택한 재료" : String.join(", ", have);
                reason = String.format("보유하신 재료(%s)와 일치율 %s%%로 추천하는 레시피입니다.", haveText, recipe.get("matchRate"));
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
	
	
	
	
	// ===================== 평가 파이프라인 용 메서드
	
	@Override
	public List<Map<String, Object>> recommendRecipes(List<String> ingredients, String question) {
	    return recommendWithEval(ingredients, question).topRecipes();
	}

	public EvalSnapshot recommendWithEval(List<String> ingredients, String question) {
	    long totalStart = System.currentTimeMillis();
	    try {
	        String textIngredients = convertIngredients(ingredients);
	        String textQuestion = cleanQuestionForEmbedding(question);
	        String searchQuery = textQuestion.isEmpty()
	                ? "재료: " + textIngredients
	                : textQuestion + "\n재료: " + textIngredients;

	        long searchStart = System.currentTimeMillis();
	        List<Document> docs = vectorStore.similaritySearch(
	                SearchRequest.builder()
	                        .query(searchQuery)
	                        .topK(SEARCH_TOP_K)
	                        .similarityThreshold(SIMILARITY_THRESHOLD)
	                        .build()
	        );
	        long searchMs = System.currentTimeMillis() - searchStart;

	        if (docs == null || docs.isEmpty()) {
	            return new EvalSnapshot(searchQuery, Collections.emptyList(), Collections.emptyList(),
	                    Collections.emptyMap(), searchMs, 0L, System.currentTimeMillis() - totalStart,
	                    EvalSnapshot.STATUS_NO_RESULT, 0, "");
	        }

	        Set<String> ownedIngredients = normalizeOwnedIngredients(ingredients);
	        List<Map<String, Object>> results = new ArrayList<>();
	        Map<String, String> contextMap = new java.util.HashMap<>();

	        for (Document doc : docs) {
	            Map<String, Object> meta = doc.getMetadata();
	            Object rawIngredients = meta.get("ingredients");
	            List<String> requiredIngredients = (rawIngredients instanceof List<?> list)
	                    ? list.stream().map(String::valueOf).collect(Collectors.toList())
	                    : Collections.emptyList();

	            List<String> haveIngredients = calculateHaveIngredients(requiredIngredients, ownedIngredients);
	            List<String> missingIngredients = calculateMissingIngredients(requiredIngredients, ownedIngredients);
	            int matchRate = calculateMatchRate(requiredIngredients, haveIngredients);

	            String typeCa = "";
	            String recipeCa = "";
	            if (meta.get("categories") instanceof List<?> cats) {
	                if (cats.size() > 1 && cats.get(1) != null) typeCa = String.valueOf(cats.get(1));
	                if (cats.size() > 3 && cats.get(3) != null) recipeCa = String.valueOf(cats.get(3));
	            }

	            Map<String, Object> recipeMap = new java.util.HashMap<>();
	            recipeMap.put("rcp_seq", meta.get("recipeId"));
	            recipeMap.put("rcp_nm", meta.get("title"));
	            recipeMap.put("rcp_pat2", typeCa);
	            recipeMap.put("rcp_way2", recipeCa);
	            recipeMap.put("att_file_no_main", meta.get("imageFile"));
	            recipeMap.put("haveIngredients", haveIngredients);
	            recipeMap.put("missingIngredients", missingIngredients);
	            recipeMap.put("matchRate", matchRate);
	            recipeMap.put("_content", doc.getText());

	            contextMap.put(String.valueOf(meta.get("recipeId")), doc.getText());
	            results.add(recipeMap);
	        }

	        results.sort((a, b) -> Integer.compare((int) b.get("matchRate"), (int) a.get("matchRate")));
	        List<Map<String, Object>> topRecipes = results.stream().limit(5).collect(Collectors.toList());

	        long llmStart = System.currentTimeMillis();
	        int fallbackCount = attachRecommendReasons(topRecipes, textQuestion);
	        long llmMs = System.currentTimeMillis() - llmStart;

	        return new EvalSnapshot(searchQuery, docs, topRecipes, contextMap,
	                searchMs, llmMs, System.currentTimeMillis() - totalStart,
	                EvalSnapshot.STATUS_OK, fallbackCount, "");
	    } catch (Exception e) {
	        log.error("recommendWithEval 실패", e);
	        return new EvalSnapshot("", Collections.emptyList(), Collections.emptyList(),
	                Collections.emptyMap(), 0L, 0L, System.currentTimeMillis() - totalStart,
	                EvalSnapshot.STATUS_ERROR, 0, e.getClass().getSimpleName() + ": " + e.getMessage());
	    }
	}
}
