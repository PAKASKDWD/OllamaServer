package com.spring.app.recipes.service;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.IntConsumer;
import java.util.function.ToDoubleFunction;
import java.util.stream.Collectors;
import java.util.stream.DoubleStream;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.spring.app.recipes.service.RecipeServiceImpl.EvalSnapshot;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Service
@RequiredArgsConstructor
@Slf4j
public class RagTriadEvalService {

    private final RecipeServiceImpl recipeService;
    private final ChatModel chatModel;
    private final EmbeddingModel embeddingModel;
    private final ObjectMapper objectMapper;

    // 심판(평가자)으로 쓸 LLM 모델명
    @Value("${eval.llm.model:qwen2.5:3b}")
    private String evalModel;

    // 생성 쪽(spring.ai.ollama.chat.options.num-ctx)과 같은 값으로 맞출 것 (다르면 Ollama가 모델을 재로드함)
    @Value("${eval.llm.num-ctx:8192}")
    private int evalNumCtx;

    // CSV 기록용 실행 설정
    // 나중에 이 점수가 어떤 모델/프롬포트 버전에서 나왔지? 추적하기 위함
    @Value("${spring.ai.ollama.chat.options.model:unknown}")
    private String genModel;

    @Value("${spring.ai.ollama.embedding.options.model:unknown}")
    private String embeddingModelName;

    // 프롬프트(생성/평가)를 바꿀 때마다 올려서 결과를 구분할 것
    @Value("${eval.prompt-version:v1}")
    private String promptVersion;

    @Value("${eval.output-dir:logs}")
    private String outputDir;

    private static final String DETAIL_FILE = "rag-triad-detail.csv";
    private static final String SUMMARY_FILE = "rag-triad-summary.csv";
    private static final String ITEMS_FILE = "rag-triad-items.csv";
    private static final DateTimeFormatter BAK_FMT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final int RAW_MAX_CHARS = 500;

    private static final String[] DETAIL_HEADER = {
            "runId", "실행일시", "tag", "caseId", "상태", "검색쿼리",
            "컨텍스트관련성", "답변충실성", "답변관련성", "평균재료일치율",
            "심판실패수", "폴백수", "추천레시피수",
            "검색시간(ms)", "LLM시간(ms)", "총소요시간(ms)", "에러메시지",
            "평가모델", "생성모델", "임베딩모델", "numCtx", "topK", "유사도임계값", "프롬프트버전",
            "컨텍스트심판원본", "충실성심판원본", "답변관련성심판원본", "심판비고"
    };

    private static final String[] SUMMARY_HEADER = {
            "runId", "실행일시", "tag",
            "평가모델", "생성모델", "임베딩모델", "numCtx", "topK", "유사도임계값", "프롬프트버전",
            "케이스수", "평균컨텍스트관련성", "평균답변충실성", "평균답변관련성",
            "유효컨텍스트수", "유효충실성수", "유효답변관련성수", "총심판실패수",
            "검색결과없음수", "에러수", "폴백비율", "평균재료일치율", "평균총소요시간(ms)"
    };

    // 케이스별 검색된 레시피 1건 = 1행 (왜 그 점수인지 추적용)
    private static final String[] ITEMS_HEADER = {
            "runId", "tag", "caseId", "검색순위", "recipeId", "레시피명", "유사도점수",
            "최종포함여부", "최종순위", "재료일치율", "컨텍스트관련플래그", "충실성플래그", "추천이유"
    };

    public record EvalCase(String caseId, List<String> ingredients, String question) {}

    /**
     * 평가 실패(심판 응답 파싱/검증 실패)인 지표는 Double.NaN 으로 기록한다.
     * NaN 은 "평가 불가"이며 0점(품질 낮음)과 구분된다.
     * judgeFailCount: 심판 실패로 NaN 이 된 지표 개수 (0~3). 파이프라인 ERROR 케이스는 심판을 호출하지 않으므로 0.
     * status: OK / NO_RESULT(검색 결과 없음, 점수 0) / ERROR(파이프라인 예외, 점수 NaN)
     * fallbackCount: LLM 추천 이유 생성 실패로 폴백 문구가 쓰인 레시피 수
     * recipeCount: 최종 추천 레시피 수 (폴백 비율 계산용)
     */
    public record CaseScore(
            String caseId,
            String query,
            double contextRelevance,
            double answerFaithfulness,
            double answerRelevance,
            double avgMatchRate,
            int judgeFailCount,
            String status,
            int fallbackCount,
            int recipeCount,
            String errorMessage,
            long searchMs,
            long llmMs,
            long totalMs
    ) {}

    /** 심판 1회의 결과. 점수 외에 원본 응답과 항목별 플래그를 보관해 CSV로 남긴다. */
    private record JudgeResult(double score, String raw, List<Integer> flags, String detail) {
        static JudgeResult trivial(double score) {
            return new JudgeResult(score, "", List.of(), "");
        }
        static JudgeResult skipped() {
            return new JudgeResult(Double.NaN, "", List.of(), "SKIPPED(pipeline error)");
        }
        static JudgeResult failed(String raw, Exception e) {
            return new JudgeResult(Double.NaN, raw == null ? "" : raw, List.of(), "FAILED: " + e.getMessage());
        }
    }

    public static String newRunId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    public Map<String, Object> runEvaluation(String tag, List<EvalCase> cases) {
        return runEvaluation(newRunId(), tag, cases, n -> {});
    }

    /**
     * @param runId      CSV/응답에 기록될 실행 ID (비동기 job 의 jobId 와 동일하게 사용)
     * @param onCaseDone 케이스 1건 완료마다 호출되는 진행 콜백 (완료된 케이스 수 전달)
     */
    public Map<String, Object> runEvaluation(String runId, String tag, List<EvalCase> cases, IntConsumer onCaseDone) {
        List<CaseScore> scores = new ArrayList<>();

        for (EvalCase c : cases) {
            EvalSnapshot snap = recipeService.recommendWithEval(c.ingredients(), c.question());
            String query = snap.searchQuery().isBlank()
                    ? String.join(" ", c.ingredients())
                    : snap.searchQuery();

            // 파이프라인 예외(ERROR)는 평가할 대상이 없으므로 심판 호출을 건너뛰고 NaN 처리
            boolean pipelineError = EvalSnapshot.STATUS_ERROR.equals(snap.status());
            JudgeResult ctxRes = pipelineError ? JudgeResult.skipped()
                    : evaluateContextRelevance(query, snap.retrievedDocs());
            JudgeResult faithRes = pipelineError ? JudgeResult.skipped()
                    : evaluateFaithfulness(snap.topRecipes(), snap.recipeContexts());
            JudgeResult ansRes = pipelineError ? JudgeResult.skipped()
                    : evaluateAnswerRelevance(query, snap.topRecipes());

            double ctxRel = ctxRes.score();
            double faith = faithRes.score();
            double ansRel = ansRes.score();

            double avgMatch = snap.topRecipes().stream()
                    .mapToInt(r -> (int) r.getOrDefault("matchRate", 0))
                    .average()
                    .orElse(0.0);

            int judgeFailCount = pipelineError ? 0 : (int) DoubleStream.of(ctxRel, faith, ansRel)
                    .filter(Double::isNaN)
                    .count();

            CaseScore cs = new CaseScore(c.caseId(), query, ctxRel, faith, ansRel, avgMatch,
                    judgeFailCount, snap.status(), snap.fallbackCount(), snap.topRecipes().size(),
                    snap.errorMessage(), snap.searchMs(), snap.llmMs(), snap.totalMs());
            scores.add(cs);

            appendDetailCsv(runId, tag, cs, ctxRes, faithRes, ansRes);
            appendItemsCsv(runId, tag, c.caseId(), snap, ctxRes, faithRes);

            log.info("[평가 {}/{}] {} | status={} | ctxRel={} | faith={} | ansRel={} | judgeFail={} | fallback={}/{} | {}ms",
                    tag, runId, c.caseId(), snap.status(), round3(ctxRel), round3(faith), round3(ansRel),
                    judgeFailCount, snap.fallbackCount(), snap.topRecipes().size(), snap.totalMs());
            if (pipelineError) {
                log.error("[평가 {}/{}] {} 파이프라인 오류: {}", tag, runId, c.caseId(), snap.errorMessage());
            }
            onCaseDone.accept(scores.size());
        }

        // NaN(평가 실패)은 평균에서 제외하고, 유효 케이스 수를 함께 기록
        double meanCtx = meanValid(scores, CaseScore::contextRelevance);
        double meanFaith = meanValid(scores, CaseScore::answerFaithfulness);
        double meanAns = meanValid(scores, CaseScore::answerRelevance);
        long validCtx = countValid(scores, CaseScore::contextRelevance);
        long validFaith = countValid(scores, CaseScore::answerFaithfulness);
        long validAns = countValid(scores, CaseScore::answerRelevance);
        int judgeFailTotal = scores.stream().mapToInt(CaseScore::judgeFailCount).sum();

        long noResultCount = scores.stream().filter(s -> EvalSnapshot.STATUS_NO_RESULT.equals(s.status())).count();
        long errorCount = scores.stream().filter(s -> EvalSnapshot.STATUS_ERROR.equals(s.status())).count();
        int fallbackTotal = scores.stream().mapToInt(CaseScore::fallbackCount).sum();
        int recipeTotal = scores.stream().mapToInt(CaseScore::recipeCount).sum();
        double fallbackRate = recipeTotal == 0 ? 0.0 : (double) fallbackTotal / recipeTotal;

        double meanMatch = scores.stream().mapToDouble(CaseScore::avgMatchRate).average().orElse(0);
        double meanTotalMs = scores.stream().mapToLong(CaseScore::totalMs).average().orElse(0);

        writeCsvRows(SUMMARY_FILE, SUMMARY_HEADER, List.of(row(
                runId, LocalDateTime.now(), tag,
                evalModel, genModel, embeddingModelName, evalNumCtx,
                RecipeServiceImpl.SEARCH_TOP_K, RecipeServiceImpl.SIMILARITY_THRESHOLD, promptVersion,
                scores.size(), meanCtx, meanFaith, meanAns,
                validCtx, validFaith, validAns, judgeFailTotal,
                noResultCount, errorCount, fallbackRate, meanMatch, Math.round(meanTotalMs))));

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("runId", runId);
        summary.put("tag", tag);
        summary.put("evalModel", evalModel);
        summary.put("genModel", genModel);
        summary.put("embeddingModel", embeddingModelName);
        summary.put("numCtx", evalNumCtx);
        summary.put("topK", RecipeServiceImpl.SEARCH_TOP_K);
        summary.put("similarityThreshold", RecipeServiceImpl.SIMILARITY_THRESHOLD);
        summary.put("promptVersion", promptVersion);
        summary.put("caseCount", scores.size());
        summary.put("avgContextRelevance", nullIfNaN(meanCtx));
        summary.put("avgAnswerFaithfulness", nullIfNaN(meanFaith));
        summary.put("avgAnswerRelevance", nullIfNaN(meanAns));
        summary.put("validCountContextRelevance", validCtx);
        summary.put("validCountFaithfulness", validFaith);
        summary.put("validCountAnswerRelevance", validAns);
        summary.put("judgeFailTotal", judgeFailTotal);
        summary.put("noResultCount", noResultCount);
        summary.put("errorCount", errorCount);
        summary.put("fallbackRate", round3(fallbackRate));
        summary.put("avgMatchRate", round3(meanMatch));
        summary.put("avgTotalMs", Math.round(meanTotalMs));
        summary.put("details", scores);
        return summary;
    }

    // 6-1. 컨텍스트 관련성: 검색된 레시피 중 질문/재료와 실제 관련 있는 비율
    private JudgeResult evaluateContextRelevance(String query, List<Document> docs) {
        if (docs == null || docs.isEmpty()) return JudgeResult.trivial(0.0); // 검색 결과 없음은 실제 0점 (평가 실패 아님)

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < docs.size(); i++) {
            Map<String, Object> m = docs.get(i).getMetadata();
            sb.append(i).append(": ").append(m.get("title"))
              .append(" / 재료: ").append(m.get("ingredients")).append("\n");
        }

        String prompt = String.format("""
                너는 RAG 검색 품질 평가자야.
                [사용자 요청]: %s
                [검색된 레시피 후보]:
                %s
                각 번호(0~%d)의 레시피가 사용자 요청(보유 재료 또는 질문)과 관련이 있으면 1, 전혀 무관하면 0으로만 판단해.
                출력은 번호 순서대로 1 또는 0만 담은, 길이가 정확히 %d인 JSON 배열 하나뿐이어야 해.
                설명, 코드블록, 다른 텍스트는 절대 붙이지 마.
                """, query, sb, docs.size() - 1, docs.size());

        String raw = null;
        try {
            raw = callJudge(prompt);
            List<Integer> flags = parseFlags(raw, docs.size());
            long relevant = flags.stream().filter(v -> v == 1).count();
            return new JudgeResult((double) relevant / docs.size(), raw, flags, "");
        } catch (Exception e) {
            logJudgeFailure("ContextRelevance", e, raw);
            return JudgeResult.failed(raw, e);
        }
    }

    // 6-2. 답변 충실성: recommendReason이 검색된 컨텍스트와 보유재료에만 근거했는지(환각 여부)
    private JudgeResult evaluateFaithfulness(List<Map<String, Object>> topRecipes, Map<String, String> contextMap) {
        if (topRecipes == null || topRecipes.isEmpty()) return JudgeResult.trivial(0.0); // 추천 결과 없음은 실제 0점

        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> r : topRecipes) {
            String id = String.valueOf(r.get("rcp_seq"));
            sb.append("- 레시피: ").append(r.get("rcp_nm"))
              .append(" | 보유재료: ").append(r.get("haveIngredients"))
              .append(" | 부족재료: ").append(r.get("missingIngredients"))
              .append("\n  원본컨텍스트: ").append(contextMap.getOrDefault(id, "").replace("\n", " "))
              .append("\n  생성된추천이유: ").append(r.get("recommendReason")).append("\n");
        }

        String prompt = String.format("""
                너는 RAG 답변 충실성(환각) 평가자야.
                아래 각 레시피의 '생성된추천이유'가 '원본컨텍스트'와 '보유/부족재료' 사실에만 근거했으면 1,
                컨텍스트에 없는 재료·조리시간·효능을 지어냈으면 0으로 평가해.
                출력은 레시피 등장 순서대로 1 또는 0만 담은, 길이가 정확히 %d인 JSON 배열 하나뿐이어야 해.
                설명, 코드블록, 다른 텍스트는 절대 붙이지 마.

                %s
                """, topRecipes.size(), sb);

        String raw = null;
        try {
            raw = callJudge(prompt);
            List<Integer> flags = parseFlags(raw, topRecipes.size());
            long faithful = flags.stream().filter(v -> v == 1).count();
            return new JudgeResult((double) faithful / topRecipes.size(), raw, flags, "");
        } catch (Exception e) {
            logJudgeFailure("Faithfulness", e, raw);
            return JudgeResult.failed(raw, e);
        }
    }

    // 6-3. 답변 관련성: 생성된 답변으로 역질문 3개 생성 후 원래 질문과 bge-m3 코사인 유사도 평균
    private JudgeResult evaluateAnswerRelevance(String originalQuery, List<Map<String, Object>> topRecipes) {
        if (topRecipes == null || topRecipes.isEmpty()) return JudgeResult.trivial(0.0); // 추천 결과 없음은 실제 0점

        String answerSummary = topRecipes.stream()
                .map(r -> r.get("rcp_nm") + ": " + r.get("recommendReason"))
                .collect(Collectors.joining("\n"));

        String prompt = String.format("""
                아래 레시피 추천 답변을 보고, 사용자가 원래 어떤 재료나 요리를 물어봤을지 역으로 질문 3개를 만들어줘.
                출력은 질문 문자열 3개만 담은 JSON 배열 하나뿐이어야 해.
                설명, 코드블록, 다른 텍스트는 절대 붙이지 마.

                [추천 답변]:
                %s
                """, answerSummary);

        String raw = null;
        try {
            raw = callJudge(prompt);
            List<String> reverseQueries = objectMapper
                    .readValue(extractArray(raw), new TypeReference<List<String>>() {})
                    .stream()
                    .filter(q -> q != null && !q.isBlank())
                    .collect(Collectors.toList());
            if (reverseQueries.isEmpty()) {
                throw new IllegalArgumentException("유효한 역질문 없음");
            }

            float[] origVec = embeddingModel.embed(originalQuery);
            double sum = 0.0;
            for (String rq : reverseQueries) {
                float[] rv = embeddingModel.embed(rq);
                sum += cosineSimilarity(origVec, rv);
            }
            return new JudgeResult(sum / reverseQueries.size(), raw, List.of(),
                    "reverseQueries=" + String.join(" | ", reverseQueries));
        } catch (Exception e) {
            logJudgeFailure("AnswerRelevance", e, raw);
            return JudgeResult.failed(raw, e);
        }
    }

    /**
     * 심판 응답에서 0/1 배열을 파싱하고 검증한다.
     * - 길이가 expected 와 다르면 실패
     * - 0/1 이외의 값(null 포함)이 있으면 실패
     */
    private List<Integer> parseFlags(String raw, int expected) {
        List<Integer> flags = objectMapper.readValue(extractArray(raw), new TypeReference<List<Integer>>() {});
        if (flags.size() != expected) {
            throw new IllegalArgumentException(
                    "배열 길이 불일치: expected=" + expected + ", actual=" + flags.size());
        }
        for (Integer v : flags) {
            if (v == null || (v != 0 && v != 1)) {
                throw new IllegalArgumentException("0/1 이외의 값 포함: " + flags);
            }
        }
        return flags;
    }

    private void logJudgeFailure(String metric, Exception e, String raw) {
        String shortRaw = raw == null ? "null"
                : raw.replace("\n", " ").substring(0, Math.min(raw.length(), 300));
        log.warn("{} 평가 실패(NaN 처리): {} | raw={}", metric, e.getMessage(), shortRaw);
    }

    private String callJudge(String prompt) {
        // ChatClient.Builder.defaultOptions() 는 Spring AI 버전에 따라 옵션이 아닌 빌더를 요구해서
        // ChatModel 을 직접 호출하고 Prompt 에 옵션을 실어 보낸다.
        OllamaChatOptions options = OllamaChatOptions.builder()
                .model(evalModel)
                .temperature(0.0)
                .numCtx(evalNumCtx)
                .build();

        ChatResponse res = chatModel.call(new Prompt(prompt, options));

        // promptTokens 가 num-ctx 에 근접하면 프롬프트가 잘렸을 가능성이 높음
        Integer promptTokens = (res.getMetadata() != null && res.getMetadata().getUsage() != null)
                ? res.getMetadata().getUsage().getPromptTokens() : null;
        log.info("[judge] promptChars={}, promptTokens={}, numCtx={}", prompt.length(), promptTokens, evalNumCtx);
        if (promptTokens != null && promptTokens >= evalNumCtx * 0.95) {
            log.warn("[judge] 프롬프트가 num-ctx({})에 근접/초과({}) - 잘렸을 가능성 있음", evalNumCtx, promptTokens);
        }

        return res.getResult().getOutput().getText();
    }

    private double cosineSimilarity(float[] a, float[] b) {
        double dot = 0, normA = 0, normB = 0;
        for (int i = 0; i < Math.min(a.length, b.length); i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        return (normA == 0 || normB == 0) ? 0.0 : dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }

    private String extractArray(String text) {
        if (text == null) throw new IllegalArgumentException("응답 없음");
        int s = text.indexOf('[');
        int e = text.lastIndexOf(']');
        if (s == -1 || e <= s) throw new IllegalArgumentException("JSON 배열 없음");
        return text.substring(s, e + 1);
    }

    // ---------- 집계 헬퍼 (NaN 제외) ----------

    private double meanValid(List<CaseScore> scores, ToDoubleFunction<CaseScore> f) {
        return scores.stream().mapToDouble(f).filter(d -> !Double.isNaN(d)).average().orElse(Double.NaN);
    }

    private long countValid(List<CaseScore> scores, ToDoubleFunction<CaseScore> f) {
        return scores.stream().mapToDouble(f).filter(d -> !Double.isNaN(d)).count();
    }

    // ---------- CSV ----------

    private void appendDetailCsv(String runId, String tag, CaseScore cs,
                                 JudgeResult ctx, JudgeResult faith, JudgeResult ans) {
        writeCsvRows(DETAIL_FILE, DETAIL_HEADER, List.of(row(
                runId, LocalDateTime.now(), tag, cs.caseId(), cs.status(), cs.query(),
                cs.contextRelevance(), cs.answerFaithfulness(), cs.answerRelevance(), cs.avgMatchRate(),
                cs.judgeFailCount(), cs.fallbackCount(), cs.recipeCount(),
                cs.searchMs(), cs.llmMs(), cs.totalMs(), cs.errorMessage(),
                evalModel, genModel, embeddingModelName, evalNumCtx,
                RecipeServiceImpl.SEARCH_TOP_K, RecipeServiceImpl.SIMILARITY_THRESHOLD, promptVersion,
                trunc(ctx.raw()), trunc(faith.raw()), trunc(ans.raw()), judgeNotes(ctx, faith, ans))));
    }

    /** 검색된 레시피 1건당 1행: 검색 순위, 유사도, 최종 포함 여부, 심판 플래그, 추천 이유 */
    private void appendItemsCsv(String runId, String tag, String caseId, EvalSnapshot snap,
                                JudgeResult ctx, JudgeResult faith) {
        List<Document> docs = snap.retrievedDocs();
        if (docs == null || docs.isEmpty()) return;

        List<Map<String, Object>> top = snap.topRecipes();
        Map<String, Integer> finalIdx = new HashMap<>();
        for (int i = 0; i < top.size(); i++) {
            finalIdx.putIfAbsent(String.valueOf(top.get(i).get("rcp_seq")), i);
        }

        List<String> rows = new ArrayList<>();
        for (int i = 0; i < docs.size(); i++) {
            Document d = docs.get(i);
            Map<String, Object> m = d.getMetadata();
            String id = String.valueOf(m.get("recipeId"));

            Integer fi = finalIdx.get(id);
            Map<String, Object> fr = fi == null ? null : top.get(fi);
            Integer ctxFlag = i < ctx.flags().size() ? ctx.flags().get(i) : null;
            Integer faithFlag = (fi != null && fi < faith.flags().size()) ? faith.flags().get(fi) : null;

            rows.add(row(runId, tag, caseId, i + 1, id, m.get("title"), d.getScore(),
                    fi != null, fi == null ? null : fi + 1,
                    fr == null ? null : fr.get("matchRate"),
                    ctxFlag, faithFlag,
                    fr == null ? null : fr.get("recommendReason")));
        }
        writeCsvRows(ITEMS_FILE, ITEMS_HEADER, rows);
    }

    private String judgeNotes(JudgeResult ctx, JudgeResult faith, JudgeResult ans) {
        List<String> notes = new ArrayList<>();
        if (!ctx.detail().isEmpty()) notes.add("ctx:" + ctx.detail());
        if (!faith.detail().isEmpty()) notes.add("faith:" + faith.detail());
        if (!ans.detail().isEmpty()) notes.add("ans:" + ans.detail());
        return String.join(" ; ", notes);
    }

    private String trunc(String s) {
        if (s == null) return "";
        return s.length() <= RAW_MAX_CHARS ? s : s.substring(0, RAW_MAX_CHARS) + "...";
    }

    /** 값 목록을 CSV 한 행으로 만든다. 각 값의 이스케이프/포맷은 cell() 이 처리한다. */
    private String row(Object... cols) {
        return Arrays.stream(cols).map(this::cell).collect(Collectors.joining(","));
    }

    private String cell(Object v) {
        if (v == null) return "";
        if (v instanceof Double d) {
            return Double.isNaN(d) ? "" : String.format(Locale.ROOT, "%.3f", d);
        }
        if (v instanceof Number || v instanceof Boolean) return String.valueOf(v);
        return quote(String.valueOf(v));
    }

    /** RFC4180 방식 이스케이프(" -> "") + 개행 제거 + Excel 수식 인젝션 방지 */
    private String quote(String s) {
        String v = s.replace("\r", " ").replace("\n", " ");
        if (!v.isEmpty() && "=+-@".indexOf(v.charAt(0)) >= 0) {
            v = "'" + v;
        }
        return "\"" + v.replace("\"", "\"\"") + "\"";
    }

    /**
     * 동시 요청 시 행이 섞이거나 헤더가 중복되지 않도록 동기화한다.
     * 기존 파일의 헤더가 현재 스키마와 다르면 .bak-타임스탬프 로 백업하고 새 파일로 시작한다.
     */
    private synchronized void writeCsvRows(String fileName, String[] header, List<String> rows) {
        try {
            Path path = Paths.get(outputDir, fileName);
            Files.createDirectories(path.getParent());
            String headerLine = String.join(",", header);

            if (Files.exists(path) && !headerLine.equals(readFirstLine(path))) {
                Path bak = path.resolveSibling(fileName + ".bak-" + LocalDateTime.now().format(BAK_FMT));
                Files.move(path, bak);
                log.warn("CSV 헤더가 달라 기존 파일을 백업했습니다: {}", bak);
            }

            boolean isNew = !Files.exists(path);
            try (BufferedWriter w = Files.newBufferedWriter(path, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                if (isNew) {
                    w.write('\uFEFF'); // Excel UTF-8 BOM
                    w.write(headerLine);
                    w.newLine();
                }
                for (String r : rows) {
                    w.write(r);
                    w.newLine();
                }
            }
        } catch (IOException e) {
            log.error("CSV 기록 실패({}): {}", fileName, e.getMessage());
        }
    }

    private String readFirstLine(Path path) throws IOException {
        try (BufferedReader r = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String line = r.readLine();
            if (line == null) return "";
            return line.startsWith("\uFEFF") ? line.substring(1) : line;
        }
    }

    /** 소수 셋째 자리 반올림. NaN 은 NaN 그대로 (Math.round(NaN) 은 0 이라 그대로 쓰면 안 됨) */
    private double round3(double v) {
        return Double.isNaN(v) ? Double.NaN : Math.round(v * 1000.0) / 1000.0;
    }

    private Double nullIfNaN(double v) {
        return Double.isNaN(v) ? null : round3(v);
    }
}
