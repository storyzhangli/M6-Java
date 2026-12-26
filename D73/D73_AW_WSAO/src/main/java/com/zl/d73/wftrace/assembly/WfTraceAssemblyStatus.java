package com.zl.d73.wftrace.assembly;

import java.util.Objects;

/**
 * 观测层接线自证件：把「接线是否真的生效、以什么参数生效」变成一个可读的容器对象。
 *
 * <p>本线的既有纪律是「装配结果必须可被断言」（D72 R2 的恢复接线自证件同此）。
 * 只写日志不算证据——日志会随容器关闭消失，而这个 Bean 可以被用例注入并逐项核对。
 * 尤其关键的是 {@link #productionBacked()}：它为 true 才说明四个协作者齐备、
 * 轨迹记录的是真实端口结论；为 false 说明协作者缺席，端口是 fail-closed 形态，
 * 此时链会在阶段 1 终止，轨迹里的 {@code BACKEND_FAIL} 不是业务缺陷而是接线状态。</p>
 */
public final class WfTraceAssemblyStatus {

    private final int maxRecords;
    private final long slowStepMicros;
    private final int capacity;
    private final boolean exportEnabled;
    private final String exportDir;
    private final boolean productionBacked;
    private final WfTraceRegistry registry;

    WfTraceAssemblyStatus(int maxRecords, long slowStepMicros, int capacity, boolean exportEnabled,
                          String exportDir, boolean productionBacked, WfTraceRegistry registry) {
        this.maxRecords = maxRecords;
        this.slowStepMicros = slowStepMicros;
        this.capacity = capacity;
        this.exportEnabled = exportEnabled;
        this.exportDir = Objects.requireNonNull(exportDir, "exportDir");
        this.productionBacked = productionBacked;
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    public int maxRecords() {
        return maxRecords;
    }

    public long slowStepMicros() {
        return slowStepMicros;
    }

    public int capacity() {
        return capacity;
    }

    public boolean isExportEnabled() {
        return exportEnabled;
    }

    public String exportDir() {
        return exportDir;
    }

    public boolean isProductionBacked() {
        return productionBacked;
    }

    public WfTraceRegistry registry() {
        return registry;
    }

    /** 一行摘要（不含任何标识原值，可直接进启动日志）。 */
    public String describe() {
        return "wftrace.assembly productionBacked=" + productionBacked + ",maxRecords=" + maxRecords
                + ",slowStepMicros=" + slowStepMicros + ",capacity=" + capacity
                + ",exportEnabled=" + exportEnabled + ",live=" + registry.size();
    }
}
