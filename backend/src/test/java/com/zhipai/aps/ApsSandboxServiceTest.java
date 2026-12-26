package com.zhipai.aps;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipai.aps.dto.SandboxDtos.*;
import com.zhipai.aps.service.ApsCalendarService;
import com.zhipai.aps.service.ApsSandboxScenarioFactory;
import com.zhipai.aps.service.ApsSandboxService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class ApsSandboxServiceTest {

    private ApsSandboxScenarioFactory factory;
    private ApsSandboxService service;

    @BeforeEach
    void setUp() {
        factory = new ApsSandboxScenarioFactory();
        ApsCalendarService calendarService = new ApsCalendarService(new ObjectMapper());
        service = new ApsSandboxService(factory, calendarService, new ObjectMapper());
    }

    @Test
    void allThreeDenseScenariosSolveWithBavet() {
        for (String id : Arrays.asList(
                ApsSandboxScenarioFactory.SCENARIO_CNC,
                ApsSandboxScenarioFactory.SCENARIO_INJECTION,
                ApsSandboxScenarioFactory.SCENARIO_SMT
        )) {
            SandboxScenarioBundle bundle = service.getScenarioBundle(id);
            SandboxEngineResult greedy = bundle.getComparison().getGreedy();
            SandboxEngineResult opta = bundle.getComparison().getOptaplanner();

            assertTrue(opta.getMetrics().getTaskCount() >= 36);
            assertEquals(4, opta.getMetrics().getLockedTaskCount());
            assertTrue(opta.getMetrics().getScore().startsWith("0hard/"));
            assertTrue(opta.getMetrics().getEngineImpl().contains("Bavet"));
            assertEquals(0, opta.getMetrics().getMaterialViolationCount());
            assertTrue(greedy.getMetrics().getMaterialViolationCount() > 0);
        }
    }

    @Test
    void cacheHitsOnSecondIdenticalCall() {
        SandboxProblem problem = factory.buildProblem(ApsSandboxScenarioFactory.SCENARIO_CNC);
        SandboxCompareResponse first = service.compare(problem);
        SandboxCompareResponse second = service.compare(problem);
        assertFalse(first.isCacheHit());
        assertTrue(second.isCacheHit());
    }

    @Test
    void workOrderLimitEnforced() {
        SandboxProblem problem = factory.buildProblem(ApsSandboxScenarioFactory.SCENARIO_CNC);
        List<SandboxWorkOrder> tooMany = new ArrayList<>();
        for (int i = 0; i < 45; i++) tooMany.add(problem.getWorkOrders().get(0));
        problem.setWorkOrders(tooMany);
        assertThrows(IllegalArgumentException.class, () -> service.validateProblem(problem));
    }
}
