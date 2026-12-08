package com.spring.app.recipes.service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Service;

import com.spring.app.recipes.domain.RecipeEmbedDto;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@RequiredArgsConstructor
@Slf4j
public class RecipeEmbedService_imple implements RecipeEmbedService {

	private final VectorStore vectorStore;    // VectorStoreConfig 에 등록된 PgVectorStore
	
	public int embedRecipes(List<RecipeEmbedDto> recipes) {
		
		// 레시피 테이블이 비어있는 경우
		if(recipes == null || recipes.isEmpty()) {
			return 0;
		}
		
		// 다른 서버에 보내줄 content + metadata
		List<Document> documents = new ArrayList<>();	
	
		for(RecipeEmbedDto dto : recipes) {
			
			// 레시피 번호(같은 레시피 재적재 시 덮어쓰기)
			String docId = UUID.nameUUIDFromBytes(
					("recipe:" + dto.getRecipeSeq()).getBytes(StandardCharsets.UTF_8)
			).toString();
			
			// 검색용 content 조립 (Key-Value 구조, 공백 항목 생략)
			String content = buildContent(dto);
			
			// 출력/일치율 계산용 metadata 조립
			Map<String, Object> metadata = buildMetadata(dto);
			
			documents.add(new Document(docId, content, metadata));
			
			
		} // end of for------------------------------------
	
		// bge-m3 임베딩 생성 + PGVector(recipe_jung_vector) 저장
		vectorStore.add(documents);
		log.info("PGVector 레시피 적재 완료: {}건", documents.size());
		
		return documents.size();
		
		
	}
	
	// ======================== service 내에서 사용하는 메서드 ====================================
	
	// 데이터 로딩 후 검색 가능한 단위로 분할하기 위한 청킹
	// 레시피 1건에 대한 정보 + 단순 텍스트
	private String buildContent(RecipeEmbedDto dto) {
        StringBuilder sb = new StringBuilder();
        sb.append("제목: ").append(nullSafe(dto.getSubject())).append("\n");
        sb.append("소개: ").append(nullSafe(dto.getIntro())).append("\n");
        sb.append("카테고리: ")
          .append(String.join(", ",
                  nullSafe(dto.getSituationCa()),
                  nullSafe(dto.getTypeCa()),
                  nullSafe(dto.getMainCa()),
                  nullSafe(dto.getRecipeCa())))
          .append("\n");
        sb.append("조리정보: ")
          .append(nullSafe(dto.getCookTime())).append(", ")
          .append(nullSafe(dto.getCookLevel())).append(", ")
          .append(nullSafe(dto.getPeople())).append("\n");

        if (dto.getIngredients() != null && !dto.getIngredients().isEmpty()) {
            sb.append("재료: ").append(String.join(", ", dto.getIngredients())).append("\n");
        }
        if (dto.getTags() != null && !dto.getTags().isEmpty()) {
            sb.append("태그: ").append(String.join(", ", dto.getTags())).append("\n");
        }
        if (dto.getTipCaution() != null && !dto.getTipCaution().isBlank()) {
            sb.append("팁: ").append(dto.getTipCaution().trim()).append("\n");
        }

        return sb.toString().trim();
    }

	// 메타데이터
	// 레시피 번호, 제목, 대표사진, 조리 시간, 난이도, 인원수, 카테고리 4종, 재료명 목록을 반환
    private Map<String, Object> buildMetadata(RecipeEmbedDto dto) {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("recipeId", dto.getRecipeSeq());
        metadata.put("title", nullSafe(dto.getSubject()));
        metadata.put("imageFile", nullSafe(dto.getImgName()));
        metadata.put("cookTime", nullSafe(dto.getCookTime()));
        metadata.put("difficulty", nullSafe(dto.getCookLevel()));
        metadata.put("servings", nullSafe(dto.getPeople()));
        metadata.put("categories", List.of(
                nullSafe(dto.getSituationCa()),
                nullSafe(dto.getTypeCa()),
                nullSafe(dto.getMainCa()),
                nullSafe(dto.getRecipeCa())
        ));
        metadata.put("ingredients", dto.getIngredients() != null ? dto.getIngredients() : List.of());
        return metadata;
    }

    // 값이 null 이면 공백 아니라면 좌우 공백 제거
    private String nullSafe(String value) {
        return value == null ? "" : value.trim();
    }
	
}
