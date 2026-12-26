package com.zhipai.aps.constraints;

import com.zhipai.aps.domain.PlannedOperation;
import com.zhipai.aps.domain.SchedulePlan;
import org.optaplanner.core.api.domain.variable.VariableListener;
import org.optaplanner.core.api.score.director.ScoreDirector;

/**
 * 影子变量监听器：当 PlannedOperation.resourceId 或 sequenceOrder 变化时，
 * 重新计算所有工序的 startMillis 和 endMillis（含换线矩阵、工序缓冲与工时日历）
 */
public class TimingVariableListener implements VariableListener<SchedulePlan, PlannedOperation> {

    @Override
    public void beforeEntityAdded(ScoreDirector<SchedulePlan> scoreDirector, PlannedOperation entity) {
    }

    @Override
    public void afterEntityAdded(ScoreDirector<SchedulePlan> scoreDirector, PlannedOperation entity) {
        recalculate(scoreDirector);
    }

    @Override
    public void beforeVariableChanged(ScoreDirector<SchedulePlan> scoreDirector, PlannedOperation entity) {
    }

    @Override
    public void afterVariableChanged(ScoreDirector<SchedulePlan> scoreDirector, PlannedOperation entity) {
        recalculate(scoreDirector);
    }

    @Override
    public void beforeEntityRemoved(ScoreDirector<SchedulePlan> scoreDirector, PlannedOperation entity) {
    }

    @Override
    public void afterEntityRemoved(ScoreDirector<SchedulePlan> scoreDirector, PlannedOperation entity) {
        recalculate(scoreDirector);
    }

    private void recalculate(ScoreDirector<SchedulePlan> scoreDirector) {
        SchedulePlan plan = scoreDirector.getWorkingSolution();
        for (PlannedOperation op : plan.getOperations()) {
            scoreDirector.beforeVariableChanged(op, "startMillis");
            scoreDirector.beforeVariableChanged(op, "endMillis");
        }
        plan.computeTiming();
        for (PlannedOperation op : plan.getOperations()) {
            scoreDirector.afterVariableChanged(op, "startMillis");
            scoreDirector.afterVariableChanged(op, "endMillis");
        }
    }
}
