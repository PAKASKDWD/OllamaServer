package com.spring.app.recipes.service;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;

// 평가 결과를 CSV 파일로 저장하는 클래스
@Component
public class RagEvalCsvWriter {


	// 저장할 파일의 전체 경로(폴더 + 파일명)를 만들어 주는 메서드
	// 매번 같은 이름으로 저장하면 이전 실험 결과가 덮어씌워져 사라진다.
	public Path prepareFilePath(String tag) throws IOException {
		Path dir = Paths.get("eval-results");
		
		// 폴더가 아직 없으면 자동으로 생성
		if (!Files.exists(dir)) {
	        Files.createDirectories(dir);
	    }
		
		// 현재 시각 문자열
		String timestamp = LocalDateTime.now()
				.format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));
		
		// tag 가 비어있으면 "eval"로, 파일명에 못 쓰는 특수문자는 "_"로 정리
		String safeTag = (tag == null || tag.isBlank())
                ? "eval"
                : tag.replaceAll("[^a-zA-Z0-9가-힣_-]", "_");

		return dir.resolve(timestamp + "_" + safeTag + ".xlsx");
		// 폴더명 : eval-results 파일명: 20261208_test_detail.xlsx
		// 결과: eval-results/20261208_test_detail.xlsx
	}
	
	
	private void saveWorkbook(Path filePath, XSSFWorkbook workbook) throws IOException {
	    OutputStream out = null;
	    try {
	    	// new 로 만든 객체는 Spring IoC가 관리하지 않음
	    	// Spring IoC는 @Component, @Service 등 같은 Bean(부품)을 관리함
	    	// API가 호출될 때마다 잠깐 만들고 버리는 일회용 객체이기 때문임
	        out = Files.newOutputStream(filePath);
	        workbook.write(out);
	    } finally {
	        if (out != null) {
	            out.close();
	        }
	    }
	}

	
	//===================================================================================================

	
	/**
	 * [헤더 스타일]
	 * 왜: 3개 시트(summary, detail, items)의 첫 줄 제목 행이 한눈에 구분되도록 통일된 서식을 적용합니다.
	 * 어떻게: 굵은 글씨 + 연한 파란 배경 + 가운데 정렬 + 얇은 테두리를 조합한 CellStyle을 만듭니다.
	 * 기대 결과: 시트 헤더에 재사용할 수 있는 CellStyle 객체 1개 반환
	 */
	private CellStyle createHeaderStyle(XSSFWorkbook workbook) {
	    CellStyle style = workbook.createCellStyle();

	    Font font = workbook.createFont();
	    font.setBold(true);
	    style.setFont(font);

	    style.setFillForegroundColor(IndexedColors.PALE_BLUE.getIndex());
	    style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
	    style.setAlignment(HorizontalAlignment.CENTER);
	    style.setVerticalAlignment(VerticalAlignment.CENTER);
	    applyThinBorders(style);

	    return style;
	}
	
	
	//===================================================================================================


	/**
	 * [본문 스타일]
	 * 왜: 심판이유, 추천이유처럼 긴 문장이 들어있는 칸도 엑셀에서 잘리지 않고 읽히게 하기 위함입니다.
	 * 어떻게: 얇은 테두리 + 위쪽 정렬 + 자동 줄바꿈(setWrapText(true))을 설정합니다.
	 * 기대 결과: 데이터 셀에 재사용할 수 있는 CellStyle 객체 1개 반환
	 */
	private CellStyle createBodyStyle(XSSFWorkbook workbook) {
	    CellStyle style = workbook.createCellStyle();
	    style.setAlignment(HorizontalAlignment.CENTER);       // 가로(왼쪽/오른쪽) 가운데
	    style.setVerticalAlignment(VerticalAlignment.CENTER); // 세로(위/아래) 가운데
	    style.setWrapText(true);
	    applyThinBorders(style);
	    return style;
	}
	
	
	//===================================================================================================


	/**
	 * [테두리 공통]
	 * 왜: 헤더와 본문 스타일 양쪽에서 상하좌우 얇은 테두리 코드를 중복 작성하지 않기 위함입니다.
	 */
	private void applyThinBorders(CellStyle style) {
	    style.setBorderTop(BorderStyle.THIN);
	    style.setBorderBottom(BorderStyle.THIN);
	    style.setBorderLeft(BorderStyle.THIN);
	    style.setBorderRight(BorderStyle.THIN);
	}
	
	
	//===================================================================================================


	/**
	 * [헤더 행 작성]
	 * 왜: 시트마다 0번 행(첫 줄)을 만들고 컬럼명을 채우는 반복 코드를 한 곳으로 모읍니다.
	 * 어떻게: sheet.createRow(0)에 headers 배열을 순서대로 채우고 headerStyle을 입힙니다.
	 * 기대 결과: 0번 행에 제목 컬럼들이 들어간 상태의 시트
	 */
	private void writeHeaderRow(Sheet sheet, String[] headers, CellStyle headerStyle) {
	    Row headerRow = sheet.createRow(0);
	    for (int i = 0; i < headers.length; i++) {
	        Cell cell = headerRow.createCell(i);
	        cell.setCellValue(headers[i]);
	        cell.setCellStyle(headerStyle);
	    }
	}
	
	
	//===================================================================================================
	
	
	/**
	 * [셀 작성 도우미 (문자열)]
	 * 왜: 칸마다 row.createCell -> setCellValue -> setCellStyle을 반복 작성하면 코드가 길어지고 스타일 누락 실수가 생깁니다.
	 * 어떻게: null이면 빈 문자열("")로 안전하게 변환해 문자열 셀을 만들고 bodyStyle을 입힙니다.
	 */
	private void setTextCell(Row row, int colIdx, Object value, CellStyle style) {
	    Cell cell = row.createCell(colIdx);
	    cell.setCellValue(value == null ? "" : String.valueOf(value));
	    cell.setCellStyle(style);
	}

	/**
	 * [셀 작성 도우미 (숫자)]
	 * 왜: 추천수, 일치율, 소요시간 같은 수치를 문자열이 아닌 숫자로 저장해야 엑셀에서 정렬·평균 계산이 됩니다.
	 */
	private void setNumberCell(Row row, int colIdx, double value, CellStyle style) {
	    Cell cell = row.createCell(colIdx);
	    cell.setCellValue(value);
	    cell.setCellStyle(style);
	}
	
	
	//===================================================================================================
	
	
	/**
	 * 테스트 케이스별(C01, C02...) 추천 수, 평균 일치율, Gemini 심판 점수와 이유를
	 * 한 줄씩 표로 정리해 "어느 케이스가 약한지" 한눈에 파악하기 위함
	 */
	public void writeDetailSheet(XSSFWorkbook workbook,
					             List<Map<String, Object>> caseResults,
					             CellStyle headerStyle,
					             CellStyle bodyStyle){
		
		Sheet sheet = workbook.createSheet("detail");
		
		String[] headers = {
	            "케이스ID", "유형", "질문", "보유재료",
	            "추천수", "평균일치율(%)", "질문적합도", "심판이유", "소요시간(ms)"
	    };
		
		writeHeaderRow(sheet, headers, headerStyle);
		
		int rowIdx = 1;
		
        for(Map<String, Object> r : caseResults) {
        	Row row = sheet.createRow(rowIdx++);
        	
        	// 각 행에 계산해서 들어가야 함
        	// 이전에는 Text를 그대로 삽입
        	String ingredientsText = joinList(r.get("ingredients"));
        	int recipeCount = ((Number) r.getOrDefault("recipeCount", 0)).intValue();
            double relevance = ((Number) r.getOrDefault("answerRelevance", Double.NaN)).doubleValue();
            long elapsedMs = ((Number) r.getOrDefault("elapsedMs", 0L)).longValue();
            double avgMatch = ((Number) r.getOrDefault("avgMatchRate", 0.0)).doubleValue();
            
            setTextCell(row, 0, r.get("caseId"), bodyStyle);
            setTextCell(row, 1, r.get("type"), bodyStyle);
            setTextCell(row, 2, r.get("question"), bodyStyle);
            setTextCell(row, 3, ingredientsText, bodyStyle);
            setNumberCell(row, 4, recipeCount, bodyStyle);
            setNumberCell(row, 5, Math.round(avgMatch * 100.0) / 100.0, bodyStyle);
            
         // NaN(평가 실패)이면 문자열 "NaN"으로, 정상 점수면 소수 둘째 자리 숫자로 기록
            if (Double.isNaN(relevance)) {
                setTextCell(row, 6, "NaN", bodyStyle);
            } else {
                setNumberCell(row, 6, Math.round(relevance * 100.0) / 100.0, bodyStyle);
            }
            
            setTextCell(row, 7, r.get("answerReason"), bodyStyle);
            setNumberCell(row, 8, elapsedMs, bodyStyle);
         } // end of for------------------------------------------
     
        
        // POI에서 열 너비 단위는 "1글자 너비 = 256"
        int[] colWidths = {10, 16, 32, 24, 10, 14, 12, 50, 14};
        for (int i = 0; i < colWidths.length; i++) {
            sheet.setColumnWidth(i, colWidths[i] * 256);
        }
	}

	// ==================================================================
	
	// 케이스마다 추천된 개별 레시피(최대 5건)의 순위, 일치율, 조리시간, 추천 이유 등을
	// 레시피 1개당 1줄씩 펼쳐서 저장한다. (추천 품질 튜닝할 때 가장 많이 열어보는 파일)
	// 안쪽 for문: 해당 케이스에서 추천된 recipes 리스트를 1등부터 순서대로 꺼낸다.
	public void writeItemsSheet(XSSFWorkbook workbook,
					          List<Map<String, Object>> caseResults,
					          CellStyle headerStyle,
					          CellStyle bodyStyle){
		Sheet sheet = workbook.createSheet("items");
		
		String[] headers = {
	            "케이스ID", "순위", "레시피ID", "레시피명", "상황", "분류",
	            "조리시간", "난이도", "일치율(%)", "보유재료", "부족재료", "추천이유"
	    };
		
		writeHeaderRow(sheet, headers, headerStyle);
		
		int rowIdx = 1;
		
        for(Map<String, Object> caseResult : caseResults) {
        	String caseId = String.valueOf(caseResult.get("caseId"));
        	
        	@SuppressWarnings("unchecked")
            List<Map<String, Object>> recipes = (List<Map<String, Object>>) caseResult.get("recipes");
            if (recipes == null || recipes.isEmpty()) {
                continue; // 추천된 레시피가 없으면 이 케이스는 건너뜀
            }
            
            for (int i = 0; i < recipes.size(); i++) {
                Map<String, Object> recipe = recipes.get(i);
                Row row = sheet.createRow(rowIdx++);
                
                int rank = i + 1;
                //                                                    Number 는 Integer and double 둘 다 허용하는 자료형
                double matchRate = (recipe.get("matchRate") instanceof Number n) ? n.doubleValue() : 0.0;
            
                setTextCell(row, 0, caseId, bodyStyle);
                setNumberCell(row, 1, rank, bodyStyle);
                setTextCell(row, 2, recipe.get("rcp_seq"), bodyStyle);
                setTextCell(row, 3, recipe.get("rcp_nm"), bodyStyle);
                setTextCell(row, 4, recipe.get("situationCa"), bodyStyle);
                setTextCell(row, 5, recipe.get("rcp_pat2"), bodyStyle);
                setTextCell(row, 6, recipe.get("cookTime"), bodyStyle);
                setTextCell(row, 7, recipe.get("difficulty"), bodyStyle);
                setNumberCell(row, 8, Math.round(matchRate * 100.0) / 100.0, bodyStyle);
                setTextCell(row, 9, joinList(recipe.get("haveIngredients")), bodyStyle);
                setTextCell(row, 10, joinList(recipe.get("missingIngredients")), bodyStyle);
                setTextCell(row, 11, recipe.get("recommendReason"), bodyStyle);
            } // end of for(int i = 0; i < recipes.size(); i++)----------------------
            
         } // end of for------------------------------------------
     
        
        // POI에서 열 너비 단위는 "1글자 너비 = 256"
        int[] colWidths = {10, 16, 32, 24, 10, 14, 12, 50, 14};
        for (int i = 0; i < colWidths.length; i++) {
            sheet.setColumnWidth(i, colWidths[i] * 256);
        }		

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
    
    public void writeSummarySheet(XSSFWorkbook workbook,
					            String tag,
					            List<Map<String, Object>> caseResults,
					            CellStyle headerStyle,
					            CellStyle bodyStyle) {
    	Sheet sheet = workbook.createSheet("summary");
    	
    	
    	String[] headers = {
                "실험태그", "실행시각", "케이스수", "평균추천수",
                "평균일치율(%)", "평균질문적합도", "총소요시간(ms)"
        };
    	
    	writeHeaderRow(sheet, headers, headerStyle);
    	
    	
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
        String nowText = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));

        
        Row row = sheet.createRow(1);
        setTextCell(row, 0, tag, bodyStyle);
        setTextCell(row, 1, nowText, bodyStyle);
        setNumberCell(row, 2, totalCases, bodyStyle);
        setNumberCell(row, 3, Math.round(avgRecipeCount * 100.0) / 100.0, bodyStyle);
        setNumberCell(row, 4, Math.round(avgMatchRate * 100.0) / 100.0, bodyStyle);
    
        if (validRelevanceCount == 0) {
            setTextCell(row, 5, "NaN", bodyStyle);
        } else {
            double avgRel = sumRelevance / validRelevanceCount;
            setNumberCell(row, 5, Math.round(avgRel * 100.0) / 100.0, bodyStyle);
        }
        
        setNumberCell(row, 6, sumElapsedMs, bodyStyle);

        int[] colWidths = {18, 22, 12, 14, 16, 16, 16};
        for (int i = 0; i < colWidths.length; i++) {
            sheet.setColumnWidth(i, colWidths[i] * 256);
        }
    }
    
    
    /**
     * [6단계 - 엑셀 파일 생성 진입점]
     * 왜: 기존처럼 CSV 3개를 따로 만들지 않고, 3개 시트(summary, detail, items)가 담긴 .xlsx 1개로 저장하기 위함입니다.
     * 어떻게:
     *   1) XSSFWorkbook(빈 엑셀 파일)을 메모리에 만들고 공통 스타일(headerStyle, bodyStyle)을 1번씩 생성합니다.
     *   2) summary -> detail -> items 순서로 시트를 채웁니다.
     *   3) prepareFilePath(tag)로 경로를 만들고 saveWorkbook으로 디스크에 기록합니다.
     *   4) finally에서 workbook.close()를 호출해 메모리 자원을 정리합니다.
     * 기대 결과: eval-results/yyyyMMdd_HHmmss_{tag}.xlsx 파일 생성 및 Path 반환
     */
    public Path writeExcel(String tag, List<Map<String, Object>> caseResults) throws IOException {
        XSSFWorkbook workbook = new XSSFWorkbook();
        try {
            CellStyle headerStyle = createHeaderStyle(workbook);
            CellStyle bodyStyle = createBodyStyle(workbook);

            writeSummarySheet(workbook, tag, caseResults, headerStyle, bodyStyle);
            writeDetailSheet(workbook, caseResults, headerStyle, bodyStyle);
            writeItemsSheet(workbook, caseResults, headerStyle, bodyStyle);

            Path filePath = prepareFilePath(tag);
            saveWorkbook(filePath, workbook);
            return filePath;
        } finally {
            workbook.close();
        }
    }
    
    
    
    
    
    
}
