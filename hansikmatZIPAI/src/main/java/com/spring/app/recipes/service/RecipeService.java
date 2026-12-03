package com.spring.app.recipes.service;

import java.util.List;
import java.util.Map;

import com.spring.app.recipes.domain.RecipeDto;

public interface RecipeService {
	// AI에게 추천 레시피를 받기 위한 메서드
	public List<Map<String, Object>> recommendRecipes(List<String> ingredients, String question);
	
	public List<Map<String, Object>> recommendRecipes(String keyword);
}
