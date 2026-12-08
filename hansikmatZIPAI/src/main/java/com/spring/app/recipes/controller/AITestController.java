package com.spring.app.recipes.controller;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.RestController;

import lombok.extern.slf4j.Slf4j;

@RestController
@Slf4j
@RequestMapping("/recipes/test")
public class AITestController {

    private final VectorStore vectorStore;
    private final ChatClient chatClient;

    // ChatClient.Builder는 Spring AI가 자동으로 주입해 줍니다.
    public AITestController(VectorStore vectorStore, ChatClient.Builder chatClientBuilder) {
        this.vectorStore = vectorStore;
        this.chatClient = chatClientBuilder.build();
    }

    /**
     * 1단계: 샘플 한식 레시피 3개를 Ollama 임베딩으로 변환해 PGVector(recipe_jung_vector)에 저장
     * 호출 URL: http://localhost:8000/hansikmatzip/recipes/test/init
     */
    @GetMapping("/init")
    public Map<String, Object> initSampleData() {
        List<Document> sampleRecipes = List.of(
            new Document(
                "요리명: 돼지고기 김치찌개. 주재료: 돼지고기, 묵은지, 두부, 대파, 양파, 다진마늘, 고춧가루. 얼큰하고 진한 국물 요리.",
                Map.of("rcp_seq", "TEST_001", "rcp_nm", "돼지고기 김치찌개", "rcp_parts_dtls", "돼지고기 200g, 묵은지 1/4포기, 두부 1/2모, 대파 1대, 양파 1/2개")
            ),
            new Document(
                "요리명: 소고기 미역국. 주재료: 소고기, 불린 미역, 국간장, 참기름, 다진마늘. 담백하고 속이 편한 국물 요리.",
                Map.of("rcp_seq", "TEST_002", "rcp_nm", "소고기 미역국", "rcp_parts_dtls", "소고기 150g, 미역 20g, 국간장 2큰술, 참기름 1큰술, 다진마늘 1작은술")
            ),
            new Document(
                "요리명: 달걀말이. 주재료: 달걀, 당근, 대파, 소금, 식용유. 간단하고 빠르게 만드는 반찬.",
                Map.of("rcp_seq", "TEST_003", "rcp_nm", "달걀말이", "rcp_parts_dtls", "달걀 4개, 당근 1/5개, 대파 1/2대, 소금 약간")
            )
        );

        // Ollama(nomic-embed-text)가 자동으로 벡터로 변환 후 recipe_jung_vector 테이블에 INSERT
        vectorStore.add(sampleRecipes);

        return Map.of(
            "status", "success",
            "message", "샘플 레시피 3건이 recipe_jung_vector 테이블에 저장되었습니다."
        );
    }

    /**
     * 2단계: 재료로 PGVector 유사도 검색 + Ollama(qwen3.5:0.8b) 추천 코멘트 생성 테스트
     * 호출 URL: http://localhost:8000/hansikmatzip/recipes/test/search?ingredients=돼지고기,두부,대파
     */
    @GetMapping("/search")
    public Map<String, Object> testSearchAndChat(
            @RequestParam(defaultValue = "돼지고기, 두부, 대파") String ingredients) {

        // 1) PGVector 유사도 검색 (상위 2개)
        List<Document> similarDocs = vectorStore.similaritySearch(
            SearchRequest.builder()
                .query(ingredients)
                .topK(2)
                .build()
        );

        String foundRecipes = similarDocs.stream()
            .map(doc -> doc.getText())
            .collect(Collectors.joining("\n"));

        // 2) 검색된 레시피를 바탕으로 Ollama 채팅 모델에 추천 답변 요청
        String aiResponse = chatClient.prompt()
            .user("사용자가 가진 재료는 [" + ingredients + "] 입니다.\n"
                + "아래 검색된 레시피 후보 중 가장 어울리는 메뉴 1가지를 골라 2줄 이내로 친절하게 추천해 주세요.\n\n"
                + "[검색된 레시피]\n" + foundRecipes)
            .call()
            .content();

        Map<String, Object> result = new HashMap<>();
        result.put("inputIngredients", ingredients);
        result.put("matchedMetadata", similarDocs.stream().map(Document::getMetadata).toList());
        result.put("ollamaRecommendation", aiResponse);
        return result;
    }
    

}