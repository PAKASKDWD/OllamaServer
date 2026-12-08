package com.spring.app.recipes.domain;

import java.util.List;

public record EvalCase(	String caseId,
		String type,
		List<String> ingredients,
		String question,
		String expectionHint) {


}
