package com.spring.app.recipes.service;

import java.io.InputStream;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Service;

import com.spring.app.recipes.service.RagTriadEvalService.EvalCase;

import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * RAG 평가를 백그라운드(단일 스레드)로 실행하고 진행 상황/결과를 보관한다.
 * - 동시에 1개의 평가만 실행 (Ollama 부하, CSV 기록 충돌 방지)
 * - eval.enabled=true 일 때만 빈으로 등록
 */
@Service
@RequiredArgsConstructor
@Slf4j
@ConditionalOnProperty(name = "eval.enabled", havingValue = "true")
public class RagEvalJobService {

    private final RagTriadEvalService evalService;
    private final ObjectMapper objectMapper;
    private final ResourceLoader resourceLoader;

    // application.yml 에서 eval.cases-location 값을 읽어오고, 없으면 기본값 사용
    @Value("${eval.cases-location:classpath:eval/eval-cases.json}")
    private String casesLocation;

    private static final int MAX_JOBS_KEPT = 20;

    /**
     * [백그라운드 단일 스레드 실행기]
     * - 왜 스레드를 1개만 쓰는가: Ollama에 평가 요청이 동시에 여러 개 들어가면 GPU/CPU가 뻗고,
     *   CSV 파일에 여러 스레드가 동시에 쓰면 행이 섞일 수 있기 때문이다.
     */
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "rag-eval");   // 스레드 이름 지정(로그 추적 시 [reg-eval]로 찍혀서 찾기 쉬움)
        t.setDaemon(true);                      // 데몬 스레드 설정 (아래 문법 설명 참고)
        return t;
    });
    
    // 현재 평가가 실행 중인지 나타내는 스위치(true=실행 중, false=대기 중)
    private final AtomicBoolean busy = new AtomicBoolean(false);
    
    /**
     * [최근 작업 20개만 보관하는 스레드 안전 Map]
     * - 왜 20개 제한을 두는가: 평가 결과(result)까지 메모리에 계속 쌓이면 OutOfMemory가 날 수 있음
     *   오래된 기록부터 자동으로 밀어낸다.
     */
    private final Map<String, Job> jobs = Collections.synchronizedMap(new LinkedHashMap<String, Job>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Job> eldest) {
            return size() > MAX_JOBS_KEPT;
        }
    });

    /**
     * 작업 1건의 상태와 결과를 담는 객체
     * 백그라운드 스레드(rag-eval)가 값을 쓰고, 웹 요청 스레드(Tomcat)가 값을 읽는다.
     */
    public static class Job {
        final String jobId;
        final String tag;
        final int totalCases;
        final LocalDateTime createdAt = LocalDateTime.now();
        volatile String state = "QUEUED";   // QUEUED / RUNNING / DONE / FAILED
        volatile int completedCases;
        volatile Map<String, Object> result;
        volatile String error;
        volatile LocalDateTime startedAt;
        volatile LocalDateTime finishedAt;

        Job(String jobId, String tag, int totalCases) {
            this.jobId = jobId;
            this.tag = tag;
            this.totalCases = totalCases;
        }
    }

    /**
     * 평가 job 을 등록하고 즉시 반환한다.
	 *
	 *[우리가 원하는 바]
	 *1) 동시에 두 번 호출되어도 딱 한 명만 통과시키고 나머지는 409 Conflict 로 막는다.
	 *2) 케이스 파일 로딩에 실패하면 잠금(bust)을 다시 풀어서 다음 요청이 막히지 않게 한다.
	 *3) 실제 무거운 평가는 백그라운드 스레드에 던져놓고(executor.submit), 바로 상태 정보를 돌려준다.
     */
    public Map<String, Object> submit(String tag, List<String> caseIdFilter) {
      
    	// compareAndSet(기대값, 새값): 현재 값이 false일 때만 true로 바꾸고 true를 리턴한다.
    	// 이미 true(실행 중)라면 바꾸지 않고 false를 리턴 -> 예외 발생시켜 중복 실행 차단
    	if (!busy.compareAndSet(false, true)) {
            throw new IllegalStateException("이미 실행 중인 평가가 있습니다. 완료 후 다시 요청하세요.");
     
    	}
    	
        try {
            List<EvalCase> cases = loadCases(caseIdFilter);   // JSON 파일에서 테스트 케이스 읽기 및 검증
            Job job = new Job(RagTriadEvalService.newRunId(), tag, cases.size());
            jobs.put(job.jobId, job);
            
         // 백그라운드 스레드에 run() 작업 제출 (여기서 기다리지 않고 바로 다음 줄로 넘어감)
            executor.submit(() -> run(job, cases));
           
            return view(job, false);
        } catch (RuntimeException e) {
        	// 중요함: loadCases() 등에서 에러가 났을 때 busy를 false 로 안 돌려놓으면
        	// 평가가 안 도는데도 계속 "이미 실행 중"이라며 서버가 먹통이 되므로 반드시 해제해야 함.
            busy.set(false);
            throw e;
        }
    }

    /**
     * [백그라운드 스레드(rag-eval)가 실제로 실행하는 작업 본체]
     * - 동작: 상태를 RUNNING으로 바꾸고 evalService에 평가를 위임한 뒤,
     *        성공/실패 여부에 따라 DONE 또는 FALED로 마무리한다.
     * - 우리가 원하는 바: 중간에 에러가 터지더라고 서버가 멈추지 않고 실패 원인을 기록한 뒤,
     *                다음 평가를 받을 수 있게 잠금(busy)을 안전하게 풀어준다.
     */
    private void run(Job job, List<EvalCase> cases) {
        job.state = "RUNNING";
        job.startedAt = LocalDateTime.now();
        try {
            job.result = evalService.runEvaluation(job.jobId, job.tag, cases, n -> job.completedCases = n);
            job.state = "DONE";
        } catch (Exception e) {
            log.error("[평가 {}/{}] 실행 실패", job.tag, job.jobId, e);
            job.error = e.getClass().getSimpleName() + ": " + e.getMessage();
            job.state = "FAILED";
        } finally {
            job.finishedAt = LocalDateTime.now();
            busy.set(false);
        }
    }

    public Map<String, Object> get(String jobId, boolean includeResult) {
        Job job = jobs.get(jobId);
        return job == null ? null : view(job, includeResult);
    }

    /**
     * [전체 작업 목록 조회(최신순)]
     * - LinkedHashMap은 넣은 순서(오래된 순)대로 저장되므로, 마지막에 reverse()로 뒤집어 최신순으로 만든다.
     */
    public List<Map<String, Object>> list() {
        List<Map<String, Object>> out = new ArrayList<>();
        // synchronized 이라도 반복문(Iteration)으로 전체를 훑을 때는 직업 synchronized 블록을 걸어야 안전하다.
        // synchronized는 락(Lock)을 스레드가 획득해서 문을 걸어 잠구는 것임
        // 스레드 A가 열쇠를 획득해 작업을 끝내면 문을 열어주고, 그동안 작업을 진행하지 못한
        // 다음 스레드B가 작업을 이어서 할 수 있음
        // 이건 동시성 제어인데 데이터를 조회하는 순간 짧은 시간에 데이터의 변화가 있다면
        // Java에서는 조회 중에 데이터 변화가 있다고 에러를 발생시킴
        // 이걸 방지하기 위해 만들어둔 것
        synchronized (jobs) {
            for (Job j : jobs.values()) out.add(view(j, false));
        }
        Collections.reverse(out); // 최신순
        return out;
    }

    /**
     * [Job 객체를 API 응답용 Map으로 변환]
     * - 왜 includeResult 플래그를 두는가:
     *   목록(/jobs)이나 진행률(/jobs/{id}) 조회 때는 가벼운 요약만 주고,
     *   최종 결과(/jobs/{id}/result) 요청 때만 수십~수백 줄짜리 result 데이터를 실어 보내기 위함
     */
    private Map<String, Object> view(Job j, boolean includeResult) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("jobId", j.jobId);
        m.put("tag", j.tag);
        m.put("state", j.state);
        m.put("progress", j.completedCases + "/" + j.totalCases);
        m.put("createdAt", String.valueOf(j.createdAt));
        m.put("startedAt", j.startedAt == null ? null : j.startedAt.toString());
        m.put("finishedAt", j.finishedAt == null ? null : j.finishedAt.toString());
        m.put("error", j.error);
        if (includeResult && j.result != null) {
            m.put("result", j.result);
        }
        return m;
    }

    /**
     * [테스트 케이스 JSON 파일 로드 및 유효성 검증]
     * - 동작: classpath 경로에서 eval-cases.json을 읽어 List<EvalCase>로 변환
     *        평가에 들어가기 전에 데이터에 결함이 없는지(빈 값, 중복 ID 등)미리 검사.
     * - 우리가 원하는 바:
     *   20개 케이스 중 19번째에서 데이터 오류로 터져서 앞의 시간과 LLM 비용을 날리는 일을 막는 것
     *   잘못된 입력은 평가 시작 전(submit 시점)에 즉시 400 Bad Request로 걸러낸다.
     */
    private List<EvalCase> loadCases(List<String> caseIdFilter) {
    	
    	// Spring의 ResourceLoader: "classpath:..." 이든 "file:./..." 이든 똑같은 방식으로 파일을 열어줌
        Resource res = resourceLoader.getResource(casesLocation);
        if (!res.exists()) {
            throw new IllegalArgumentException("케이스 파일을 찾을 수 없습니다: " + casesLocation);
        }

        List<EvalCase> all;
        try (InputStream in = res.getInputStream()) {
            all = objectMapper.readValue(in, new TypeReference<List<EvalCase>>() {});
        } catch (Exception e) {
            throw new IllegalArgumentException("케이스 파일 파싱 실패(" + casesLocation + "): " + e.getMessage());
        }

        if (all == null || all.isEmpty()) {
            throw new IllegalArgumentException("케이스 파일이 비어 있습니다: " + casesLocation);
        }

        Set<String> seen = new HashSet<>();
        for (EvalCase c : all) {
            if (c.caseId() == null || c.caseId().isBlank()) {
                throw new IllegalArgumentException("caseId 가 비어 있는 케이스가 있습니다.");
            }
            if (!seen.add(c.caseId())) {
                throw new IllegalArgumentException("caseId 중복: " + c.caseId());
            }
            if (c.ingredients() == null || c.ingredients().isEmpty()) {
                throw new IllegalArgumentException("ingredients 가 비어 있습니다: " + c.caseId());
            }
        }

        if (caseIdFilter == null || caseIdFilter.isEmpty()) {
            return all;
        }
        List<EvalCase> filtered = all.stream().filter(c -> caseIdFilter.contains(c.caseId())).toList();
        if (filtered.isEmpty()) {
            throw new IllegalArgumentException("caseIds 와 일치하는 케이스가 없습니다: " + caseIdFilter);
        }
        return filtered;
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
