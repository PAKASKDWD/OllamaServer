package com.spring.app.recipes.service;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

// 평가 결과를 CSV 파일로 저장하는 클래스
@Component
public class RagEvalCsvWriter {

	// 저장할 폴더 경로
	private static final Path OUTPUT_DIR = Paths.get("eval-results");

	// 저장할 파일의 전체 경로(폴더 + 파일명)를 만들어 주는 메서드
	// 매번 같은 이름을 ㅗ저장하면 이전 실험 결과가 덮어씌워져 사라진다.
	public Path prepareFilePath(String tag, String suffix) throws IOException {
		// 폴더가 아직 없으면 자동으로 생성
		Files.createDirectories(OUTPUT_DIR);
		
		// 현재 시각 문자열
		String timestamp = LocalDateTime.now()
				.format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));
		
		// tag 가 비어있으면 "eval"로, 파일명에 못 쓰는 특수문자는 "_"로 정리
		String safeTag = (tag == null || tag.isBlank())
                ? "eval"
                : tag.replaceAll("[^a-zA-Z0-9가-힣_-]", "_");

        String fileName = timestamp + "_" + safeTag + "_" + suffix + ".csv";
		
		
		return OUTPUT_DIR.resolve(fileName);
		// 폴더명 : eval-results 파일명: 20261208_test_detail.csv
		// 결과: eval-results/20261208_test_detail.csv
	}
	
	// CSV 파일 1개를 디스크에 써주는 메서드
	/**
	 *  Files.newBufferdWriter()로 파일을 UTF-8 모드로 연다
	 *  맨 앞에 UTF-8 BOM 을 써서 한글이 안 깨지게 함
	 *  첫 줄을 쓰고 엔터
	 *  데이터 줄 리스트를 하나씩 돌면서 쓰고 엔터(행이 새로 생김)를 친다
	 *  try 가 끝나면 자바가 writer를 자동으로 닫아줌
	 */
	private void writeCsvFile(Path filePath, String headerLine, List<String> dataLines) throws IOException {
		BufferedWriter writer = null;
		try {
			// filePath 위치에 UTF-8 모드로 파일을 실제로 연다
            writer = Files.newBufferedWriter(filePath, StandardCharsets.UTF_8);
            
            writer.write('\uFEFF'); // 엑셀 한글 깨짐 방지용 1글자
            writer.write(headerLine);
            writer.newLine();

            for (String line : dataLines) {
                writer.write(line);
                writer.newLine();
            }
        } finally {
            if (writer != null) {
                writer.close(); // 에러가 나든 안 나든 무조건 닫기
            }
        }
	}
	
	// CSV 한 칸의 값을 안전하게 감싸주는 메서드
	// 문장 안에 쉼표(,)가 있으면 엑셀이 칸을 쪼개버림
	// 줄바꿈(\n)이 있으면 다음 줄로 넘어가고, 큰따옴표가 있으면 감싸기가 풀린다.
	private String escapeCsv(Object value) {
        if (value == null) {
            return "\"\"";
        }
        String text = String.valueOf(value)
                .replace("\r\n", " ")
                .replace("\n", " ")
                .replace("\r", " ")
                .replace("\"", "\"\"");
        return "\"" + text + "\"";
    }
	
	
	//===================================================================================================
	
	/**
	 * 테스트 케이스별(C01, C02...) 추천 수, 평균 일치율, Gemini 심판 점수와 이유를
	 * 한 줄씩 표로 정리해 "어느 케이스가 약한지" 한눈에 파악하기 위함
	 */
	public Path writeDetailCsv(String tag, List<Map<String, Object>> caseResults) throws IOException{
		String header = "케이스ID,유형,질문,보유재료,추천수,평균일치율(%),질문적합도,심판이유,소요시간(ms)";
        List<String> lines = new ArrayList<>();
		
        for(Map<String, Object> r : caseResults) {
        	// 보유 재료 List를 "황태, 콩나물, 무" 형태의 문자열로 반환
        	@SuppressWarnings("unchecked")
        	List<String> ingList = (List<String>) r.get("ingredients");
        	String ingredientsText = (ingList == null) ? "" : String.join(", ", ingList);
        	
        	// 소수점 2자리 포맷 (NaN이면 그대로 "NaN" 표기)
            double avgMatch = ((Number) r.getOrDefault("avgMatchRate", 0.0)).doubleValue();
            double relevance = ((Number) r.getOrDefault("answerRelevance", Double.NaN)).doubleValue();
            String relevanceText = Double.isNaN(relevance) ? "NaN" : String.format("%.2f", relevance);
        	
            // 9개 컬럼을 순서대로 쉼표(,)로 이어 한 줄 완성
            String line = String.join(",", 
            		escapeCsv(r.get("caseId")),
            		escapeCsv(r.get("type")),
            		escapeCsv(r.get("question")),
            		escapeCsv(ingredientsText),
            		escapeCsv(r.get("recipeCount")),
            		escapeCsv(String.format("%.2f", avgMatch)),
            		escapeCsv(relevanceText),
            		escapeCsv(r.get("answerReason")),
            		escapeCsv(r.get("elapsedMs"))
            		);
        	lines.add(line);
        	
        } // end of for------------------------------------------
		
		Path filePath = prepareFilePath(tag, "detail");
        writeCsvFile(filePath, header, lines);
		return filePath;
	}

	// ==================================================================
	
	// 케이스마다 추천된 개별 레시피(최대 5건)의 순위, 일치율, 조리시간, 추천 이유 등을
	// 레시피 1개당 1줄씩 펼쳐서 저장한다. (추천 품질 튜닝할 때 가장 많이 열어보는 파일)
	// 바깥 for문: 테스트 케이스 1개 씩 꺼냄
	// 안쪽 for문: 해당 케이스에서 추천된 recipes 리스트를 1등부터 순서대로 꺼낸다.
	public Path writeItemsCsv(String tag, List<Map<String, Object>> caseResults) throws IOException{
		String header = "케이스ID,순위,레시피ID,레시피명,상황,분류,조리시간,난이도,일치율(%),보유재료,부족재료,추천이유";
        List<String> lines = new ArrayList<>();

        for (Map<String, Object> caseResult : caseResults) {
            String caseId = String.valueOf(caseResult.get("caseId"));

            @SuppressWarnings("unchecked")
            List<Map<String, Object>> recipes = (List<Map<String, Object>>) caseResult.get("recipes");
            if (recipes == null || recipes.isEmpty()) {
                continue; // 추천된 레시피가 없으면 이 케이스는 건너뜀
            }

            for (int i = 0; i < recipes.size(); i++) {
                Map<String, Object> recipe = recipes.get(i);
                int rank = i + 1; // 1등, 2등, 3등...

                String haveText = joinList(recipe.get("haveIngredients"));
                String missingText = joinList(recipe.get("missingIngredients"));

                String line = String.join(",",
                        escapeCsv(caseId),
                        escapeCsv(rank),
                        escapeCsv(recipe.get("rcp_seq")),
                        escapeCsv(recipe.get("rcp_nm")),
                        escapeCsv(recipe.get("situationCa")),
                        escapeCsv(recipe.get("rcp_pat2")),
                        escapeCsv(recipe.get("cookTime")),
                        escapeCsv(recipe.get("difficulty")),
                        escapeCsv(recipe.get("matchRate")),
                        escapeCsv(haveText),
                        escapeCsv(missingText),
                        escapeCsv(recipe.get("recommendReason"))
                );
                lines.add(line);
            }
        }
		
		Path filePath = prepareFilePath(tag, "items");
        writeCsvFile(filePath, header, lines);
        return filePath;
	}
	
	// List<String>을 "황태, 콩나물, 무" 문자열로 깔끔하게 이어주는 도우미 (writeDetailCsv에서도 같이 쓰면 좋음)
    private String joinList(Object listObj) {
        if (!(listObj instanceof List<?> list) || list.isEmpty()) {
            return "";
        }
        return list.stream()
                .map(String::valueOf)
                .collect(java.util.stream.Collectors.joining(", "));
    }
    
    // ==========================================================================================================
    
    // 이번 실험(tag)의 전체 평균 지표를 딱 1줄로 요약해 summary.csv로 저장한다.
    // 실험 전후 점수를 한눈에 비교하기 위한 파일
    
    public Path writeSummaryCsv(String tag, List<Map<String, Object>> caseResults) throws IOException {
        String header = "실험태그,실행시각,케이스수,평균추천수,평균일치율(%),평균질문적합도,총소요시간(ms)";

        int totalCases = caseResults.size();
        double sumRecipeCount = 0.0;
        double sumMatchRate = 0.0;
        long sumElapsedMs = 0L;

        // 질문적합도는 NaN(에러) 제외하고 정상 점수만 평균 내기 위해 따로 집계
        double sumRelevance = 0.0;
        int validRelevanceCount = 0;

        for (Map<String, Object> r : caseResults) {
            sumRecipeCount += ((Number) r.getOrDefault("recipeCount", 0)).doubleValue();
            sumMatchRate += ((Number) r.getOrDefault("avgMatchRate", 0.0)).doubleValue();
            sumElapsedMs += ((Number) r.getOrDefault("elapsedMs", 0L)).longValue();

            double rel = ((Number) r.getOrDefault("answerRelevance", Double.NaN)).doubleValue();
            if (!Double.isNaN(rel)) {
                sumRelevance += rel;
                validRelevanceCount++;
            }
        }

        double avgRecipeCount = (totalCases == 0) ? 0.0 : sumRecipeCount / totalCases;
        double avgMatchRate = (totalCases == 0) ? 0.0 : sumMatchRate / totalCases;
        String avgRelevanceText = (validRelevanceCount == 0)
                ? "NaN"
                : String.format("%.2f", sumRelevance / validRelevanceCount);

        String nowText = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));

        String line = String.join(",",
                escapeCsv(tag),
                escapeCsv(nowText),
                escapeCsv(totalCases),
                escapeCsv(String.format("%.2f", avgRecipeCount)),
                escapeCsv(String.format("%.2f", avgMatchRate)),
                escapeCsv(avgRelevanceText),
                escapeCsv(sumElapsedMs)
        );

        Path filePath = prepareFilePath(tag, "summary");
        writeCsvFile(filePath, header, List.of(line));
        return filePath;
    }
}
