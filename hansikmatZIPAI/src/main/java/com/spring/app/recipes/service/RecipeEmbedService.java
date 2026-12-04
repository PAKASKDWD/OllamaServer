package com.spring.app.recipes.service;

import java.util.List;

import com.spring.app.recipes.domain.RecipeEmbedDto;

public interface RecipeEmbedService {

	int embedRecipes(List<RecipeEmbedDto> recipes);

}
