package com.spring.app.recipes.controller;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.spring.app.recipes.service.RagEvalJobService;

import lombok.RequiredArgsConstructor;

/**
 * RAG 평가 실행/조회 API.
 * 
 * [우리의 목표]
 * 코드나 프롬포트, 검색 파라미터를 수정할 때마다 동일한 테스트 케이스로 RAG 품질을 측정하고
 *  실험 태그(tag)별로 결과를 CSV에 누적해 전후 성능을 비교하기 위한 진입점이다.
 *  
 * [운영 안정장치]
 * application.yml 에 eval.enabled=true 일 때만 활성화된다 (운영 환경에서는 꺼 둘 것).
 * eval.api-token 이 설정되어 있으면 모든 요청에 X-Eval-Token 헤더가 필요하다.
 *
 *
 *[실제 호출 경로]
 * server.servlet.context-path=/hansikmatzip 이므로 실제 URL 은 /hansikmatzip/eval/... 이다.
 *
 *   실행:  POST /hansikmatzip/eval/run?tag=baseline[&caseIds=C01,C02]
 *   진행:  GET  /hansikmatzip/eval/jobs/{jobId}
 *   결과:  GET  /hansikmatzip/eval/jobs/{jobId}/result
 *   목록:  GET  /hansikmatzip/eval/jobs
 */
@RestController
@RequestMapping("/eval")
@RequiredArgsConstructor
@ConditionalOnProperty(name = "eval.enabled", havingValue = "true")
public class RagEvalController {

	/**
	 * 실험 태그 허용 형식(영문, 숫자, ., _, - 만 허용, 최대 50자).
	 * 왜 제한하는가? CSV 파일이나 로그에 기록된 실험 이름이므로 쉼표(,), 줄바꿈, 공백 등
	 * 포맷을 깨뜨리거나 보안상 위험한 문자가 들어오는 것을 사전에 차단한다.
	 */
    private static final Pattern TAG_PATTERN = Pattern.compile("[A-Za-z0-9._-]{1,50}");

    private final RagEvalJobService jobService;

    // 토큰이 비어 있으면 로컬 개발 편의상 인증을 건너뛰고, 값이 있으면 헤더 검사를 강제한다.
    @Value("${eval.api-token:}")
    private String apiToken;

    /**
     * [평가 실행 요청]
     * - 왜 비동기(202 Accepted)로 구현했는가:
     *   케이스 1건당 벡터 검색 + 생성 LLM + 심판 LLM 3회 호출이 일어나므로 전체 평가에 수십 초~수 분이 걸린다.
     *   동기 처리 시 HTTP  타임아웃이 발생하므로, 백그라운드 작업(Job)만 등록하고 즉시 jobId를 반환한다.
     *   
     * - 우리가 원하는 바:
     *   "tag=prompt-v2"처럼 실험 이름을 붙여 평가를 트리거하고, 필요 시 caseIds로 특정 케이스만 빠르게 재검증한다.
     * 
     */
    @PostMapping("/run")
    public ResponseEntity<Map<String, Object>> run(
            @RequestParam(name = "tag", defaultValue = "baseline") String tag,
            @RequestParam(name = "caseIds", required = false) List<String> caseIds,
            @RequestHeader(name = "X-Eval-Token", required = false) String token) {

        if (isUnauthorized(token)) return unauthorized();
        if (!TAG_PATTERN.matcher(tag).matches()) {
            return error(HttpStatus.BAD_REQUEST, "tag 는 영문/숫자/._- 만 사용 가능하며 50자 이하여야 합니다.");
        }

        try {
        	// 작업 큐에 등록 후 즉시 202(ACCEPTED) + jobId 등 초기 상태 반환
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(jobService.submit(tag, caseIds));
        } catch (IllegalArgumentException e) {
        	// 케이스 JSON 파일이 없거나, 잘못된 caseIds가 들어온 경우 -> 400 Bad Request
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (IllegalStateException e) {
        	// 이미 다른 평가가 돌고 있는 경우(Ollama 과부하 및 CSV 동시 쓰기 방지) -> 409 Conflict
            return error(HttpStatus.CONFLICT, e.getMessage());
        }
    }

    /**
     * [최근 평가 작업 목록 조회]
     * - 동작: 메모리에 보관된 최근 작업 목록(최대 20건, 최신순)을 결과 상세 데이터 없이 가볍게 반환한다.(가볍게 반환한다는 것이 무슨 뜻?)
     * - 우리가 원하는 바: 이전 실험들의 jobId, tag, 성공/실패 여부, 소요 시간을 한눈에 확인한다.
     */
    @GetMapping("/jobs")
    public ResponseEntity<?> jobs(@RequestHeader(name = "X-Eval-Token", required = false) String token) {
        if (isUnauthorized(token)) return unauthorized();
        return ResponseEntity.ok(jobService.list());
    }

    /**
     * [특정 작업 진행 상태 조회]
     * - 왜 /result 와 분리했는가:
     * 	 평가 중에는 아직 result가 없고, 완료 후에도 상세 결과 JSON이 클 수 있어
     *   진행률("3/20")만 가볍게 확인(includeResult=false)하는 엔드포인트르 따로 두었다.
     * 
     * @param jobId
     * @param token
     * @return
     */
    @GetMapping("/jobs/{jobId}")
    public ResponseEntity<Map<String, Object>> status(
            @PathVariable("jobId") String jobId,
            @RequestHeader(name = "X-Eval-Token", required = false) String token) {

        if (isUnauthorized(token)) return unauthorized();
        Map<String, Object> job = jobService.get(jobId, false);
        return job == null ? error(HttpStatus.NOT_FOUND, "존재하지 않는 jobId 입니다: " + jobId)
                           : ResponseEntity.ok(job);
    }

    /**
     * [특정 작업 최종 결과 조회]
     * - 동작: includeResult=true 로 상세 요약/케이스별 점수까지 함께 조회한다.
     * - 상태 코드 분기 의도:
     *   아직 실행 중(QUEUED/RUNNING)이면 202 ACCEPTED + 현재 진행 상태를 반환해 클라이언트가 계속 기다리게 하고,
     *   완료(DONE)되었을 때만 200 OK + 전체 평가 결과를 반환한다. (FALED여도 현재는 202가 내려감에 유의)
     * @param jobId
     * @param token
     * @return
     */
    @GetMapping("/jobs/{jobId}/result")
    public ResponseEntity<Map<String, Object>> result(
            @PathVariable("jobId") String jobId,
            @RequestHeader(name = "X-Eval-Token", required = false) String token) {

        if (isUnauthorized(token)) return unauthorized();
        Map<String, Object> job = jobService.get(jobId, true);
        if (job == null) return error(HttpStatus.NOT_FOUND, "존재하지 않는 jobId 입니다: " + jobId);

        // 완료 전이면 202 + 현재 상태, 완료되면 200 + 결과
        boolean done = "DONE".equals(job.get("state"));
        return ResponseEntity.status(done ? HttpStatus.OK : HttpStatus.ACCEPTED).body(job);
    }

    // 토큰검증
    private boolean isUnauthorized(String token) {
        if (apiToken == null || apiToken.isBlank()) return false; // 토큰 미설정 시 검사 안 함
        if (token == null) return true;
        return !MessageDigest.isEqual(
                apiToken.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8));
    }

    private <T> ResponseEntity<T> unauthorized() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
    }

    private ResponseEntity<Map<String, Object>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("error", message));
    }
}
