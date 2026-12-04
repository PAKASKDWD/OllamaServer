package com.spring.app.recipes.domain;

import java.util.List;

import lombok.Data;

@Data
public class RecipeEmbedDto {

	private Long recipeSeq;
    private String subject;
    private String imgName;
    private String intro;
    private String cookTime;
    private String cookLevel;
    private String people;
    private String tipCaution;
    private String situationCa;
    private String typeCa;
    private String mainCa;
    private String recipeCa;

    // MyBatis 매핑용 원본 문자열 (8004 전송 전 List로 변환하거나 8004에서 split)
    private String ingredientsRaw;
    private String tagsRaw;

    private List<String> ingredients;
    private List<String> tags;
	
}
