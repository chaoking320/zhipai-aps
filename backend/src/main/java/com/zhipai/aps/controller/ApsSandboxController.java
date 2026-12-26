package com.zhipai.aps.controller;

import com.zhipai.aps.dto.SandboxDtos.*;
import com.zhipai.aps.service.ApsSandboxService;
import com.zhipai.aps.model.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 智排 APS 在线公开沙盘接口（免登录、纯内存无状态求解、带 IP 滑动窗口限流）。
 */
@Slf4j
@RestController
@RequestMapping("/api/aps/public/sandbox")
@RequiredArgsConstructor
public class ApsSandboxController {

    private final ApsSandboxService sandboxService;

    private static final long RATE_WINDOW_MS = 60_000L;
    private static final int RATE_MAX_COUNT = 25;
    private final ConcurrentHashMap<String, Deque<Long>> ipRequests = new ConcurrentHashMap<>();

    private boolean isRateLimited(HttpServletRequest request) {
        String ip = resolveClientIp(request);
        if (ip == null || ip.isEmpty()) return false;
        long now = System.currentTimeMillis();
        if (ipRequests.size() > 5000) {
            ipRequests.entrySet().removeIf(entry -> {
                Deque<Long> q = entry.getValue();
                synchronized (q) {
                    while (!q.isEmpty() && now - q.peekFirst() > RATE_WINDOW_MS) {
                        q.pollFirst();
                    }
                    return q.isEmpty();
                }
            });
        }
        Deque<Long> q = ipRequests.computeIfAbsent(ip, k -> new ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && now - q.peekFirst() > RATE_WINDOW_MS) {
                q.pollFirst();
            }
            if (q.size() >= RATE_MAX_COUNT) return true;
            q.addLast(now);
            return false;
        }
    }

    private String resolveClientIp(HttpServletRequest request) {
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            return xff.split(",")[0].trim();
        }
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        return request.getRemoteAddr();
    }

    @GetMapping("/scenarios")
    public ApiResponse<List<ScenarioMeta>> listScenarios() {
        return ApiResponse.ok(sandboxService.listScenarios());
    }

    @GetMapping("/scenario/{id}")
    public ApiResponse<SandboxScenarioBundle> getScenario(@PathVariable String id, HttpServletRequest request) {
        if (isRateLimited(request)) {
            return ApiResponse.fail("请求过于频繁，请稍后再试");
        }
        try {
            return ApiResponse.ok(sandboxService.getScenarioBundle(id));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ApiResponse.fail(e.getMessage());
        }
    }

    @PostMapping("/solve")
    public ApiResponse<SandboxEngineResult> solve(@RequestBody SandboxProblem problem,
                                        @RequestParam(defaultValue = "optaplanner") String engine,
                                        HttpServletRequest request) {
        if (isRateLimited(request)) {
            return ApiResponse.fail("请求过于频繁，请稍后再试");
        }
        try {
            return ApiResponse.ok(sandboxService.solve(problem, engine));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ApiResponse.fail(e.getMessage());
        } catch (Exception e) {
            log.error("APS 沙盘求解异常", e);
            return ApiResponse.fail("排程求解失败，请检查数据格式后重试");
        }
    }

    @PostMapping("/compare")
    public ApiResponse<SandboxCompareResponse> compare(@RequestBody SandboxProblem problem, HttpServletRequest request) {
        if (isRateLimited(request)) {
            return ApiResponse.fail("请求过于频繁，请稍后再试");
        }
        try {
            return ApiResponse.ok(sandboxService.compare(problem));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ApiResponse.fail(e.getMessage());
        } catch (Exception e) {
            log.error("APS 沙盘对比异常", e);
            return ApiResponse.fail("排程对比计算失败，请检查数据格式后重试");
        }
    }
}
