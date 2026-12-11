package com.spring.app.recipes.controller;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.spring.app.recipes.domain.RecipeEmbedDto;
import com.spring.app.recipes.service.RecipeEmbedService;
import com.spring.app.recipes.service.RecipeService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@RestController
@Slf4j
@RequestMapping("/recipes") // 클래스 상단에 /recipes 필수!
@RequiredArgsConstructor
public class AIRecipeController {
	
	private final RecipeEmbedService recipeEmbedService;
	private final RecipeService recipeService;

    @PostMapping("/recommend") // 메서드에 /recommend 필수! -> 합쳐서 /hansikmatzip/recipes/recommend
    public List<Map<String, Object>> handleRecommend(@RequestBody Map<String, Object> request) {

        @SuppressWarnings("unchecked")   
        // 이미 List로 넘겨줬는데 이걸 굳이 또 형변환 함?
        // 변수에 저장할 때 List<String>을 두어서 이걸 강제 형변환 해줘야 저장이 될 수 있음
        // 왜냐하면 파라미터는 Map<String, Object> Object 이기 떄문임
        List<String> ingredients = (List<String>) request.get("ingredients");
        String question = request.get("question") == null ? "" : String.valueOf(request.get("question")).trim();

        log.info("========================================");
        log.info("[8004 AI 서버 수신 확인] ingredients : {}", ingredients);
        log.info("[8004 AI 서버 수신 확인] question    : {}", question);
        log.info("========================================");

        // 재료 리스트와 질문 넘겨줌
        return recipeService.recommendRecipes(ingredients, question);
    }
    
    @PostMapping("/embed")
    @ResponseBody
    public String handleEmbed(@RequestBody List<RecipeEmbedDto> recipes) {
    	try {
            int count = recipeEmbedService.embedRecipes(recipes);
            return "PGVector 적재 완료: " + count + "건";
        } catch (Exception e) {
            log.error("PGVector 레시피 적재 실패 : " + e);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "PGVector 레시피 적재 중 오류가 발생했습니다.", e);
        }
    }
}