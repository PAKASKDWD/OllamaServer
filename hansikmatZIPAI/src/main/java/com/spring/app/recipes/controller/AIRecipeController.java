package com.spring.app.recipes.controller;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import lombok.extern.slf4j.Slf4j;

@RestController
@Slf4j
@RequestMapping("/recipes") // 클래스 상단에 /recipes 필수!
public class AIRecipeController {

    @PostMapping("/recommend") // 메서드에 /recommend 필수! -> 합쳐서 /hansikmatzip/recipes/recommend
    public List<Map<String, Object>> handleRecommend(@RequestBody Map<String, Object> request) {

        @SuppressWarnings("unchecked")
        List<String> ingredients = (List<String>) request.get("ingredients");
        String question = request.get("question") == null ? "" : String.valueOf(request.get("question")).trim();

        log.info("========================================");
        log.info("[8004 AI 서버 수신 확인] ingredients : {}", ingredients);
        log.info("[8004 AI 서버 수신 확인] question    : {}", question);
        log.info("========================================");

        return Collections.emptyList();
    }
}