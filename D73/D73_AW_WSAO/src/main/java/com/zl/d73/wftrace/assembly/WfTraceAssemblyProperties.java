package com.zl.d73.wftrace.assembly;

import com.zl.d73.wftrace.WfTraceBudget;

/**
 * 观测层接线参数（配置键前缀见 {@link WfTraceAssemblySupport#CONFIG_PREFIX}）。
 *
 * <p>绑定入口在 {@link WfTraceAssemblyConfiguration#wfTraceAssemblyProperties}（用 {@code Binder}
 * 显式绑定，因此本件不需要 {@code @ConfigurationProperties} 注解，轻量测试上下文也能复现同一条路径）。
 * 本件遵循本线既有属性件纪律：<b>校验即构造</b>——取值越界时在装配期抛错，
 * 不给「可能与 yml 漂移的隐性默认」留位置。缺省值一律写成「不产生盘上副作用」的方向：
 * {@code enabled=false}、{@code exportEnabled=false}，于是主 profile 的容器内容与 R1 逐位一致。</p>
 */
public class WfTraceAssemblyProperties {

    /** 总开关（缺省关）。关闭时本包不产生任何 Bean，链路与未接线时完全一致。 */
    private boolean enabled = false;

    /** 单实例轨迹行数上限（对应 {@link WfTraceBudget#maxRecords()}）。 */
    private int maxRecords = WfTraceBudget.DEFAULT_MAX_RECORDS;

    /** 慢步阈值（微秒）。0 表示关闭慢步判定。 */
    private long slowStepMicros = WfTraceBudget.DEFAULT_SLOW_STEP_MICROS;

    /** 容器内同时保活的轨迹实例数上限。 */
    private int capacity = DEFAULT_CAPACITY;

    /** 是否在 {@code finish} 时自动导出到盘（缺省 false：装配不等于往盘上写）。 */
    private boolean exportEnabled = false;

    /** 导出目录。 */
    private String exportDir = WfTraceAssemblySupport.DEFAULT_EXPORT_DIR;

    /** 保活上限的在册默认值（守卫件引用同一常量，禁两处写数）。 */
    public static final int DEFAULT_CAPACITY = 256;

    /** 保活上限硬边界：再多也只是把内存交给未知流量，不是把风险交给人。 */
    public static final int MAX_CAPACITY = 4_096;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getMaxRecords() {
        return maxRecords;
    }

    public void setMaxRecords(int maxRecords) {
        this.maxRecords = maxRecords;
    }

    public long getSlowStepMicros() {
        return slowStepMicros;
    }

    public void setSlowStepMicros(long slowStepMicros) {
        this.slowStepMicros = slowStepMicros;
    }

    public int getCapacity() {
        return capacity;
    }

    public void setCapacity(int capacity) {
        this.capacity = capacity;
    }

    public boolean isExportEnabled() {
        return exportEnabled;
    }

    public void setExportEnabled(boolean exportEnabled) {
        this.exportEnabled = exportEnabled;
    }

    public String getExportDir() {
        return exportDir;
    }

    public void setExportDir(String exportDir) {
        this.exportDir = exportDir;
    }

    /** 取值并校验：越界即抛，禁静默回落。 */
    public WfTraceAssemblyProperties validate() {
        if (maxRecords < 1 || maxRecords > WfTraceBudget.MAX_RECORDS_CEILING) {
            throw new IllegalStateException(WfTraceAssemblySupport.MAX_RECORDS_KEY + " 越界：" + maxRecords
                    + "，允许 1.." + WfTraceBudget.MAX_RECORDS_CEILING);
        }
        if (slowStepMicros < 0L) {
            throw new IllegalStateException(WfTraceAssemblySupport.SLOW_STEP_MICROS_KEY + " 禁为负："
                    + slowStepMicros);
        }
        if (capacity < 1 || capacity > MAX_CAPACITY) {
            throw new IllegalStateException(WfTraceAssemblySupport.CAPACITY_KEY + " 越界：" + capacity
                    + "，允许 1.." + MAX_CAPACITY);
        }
        if (exportDir == null || exportDir.isBlank()) {
            throw new IllegalStateException(WfTraceAssemblySupport.EXPORT_DIR_KEY + " 不得为空");
        }
        return this;
    }

    /** 预算视图（每次调用都出新建件，与 {@code WfTraceAssemblySupport.budgetFrom} 同口径）。 */
    public WfTraceBudget toBudget() {
        return WfTraceAssemblySupport.budgetFrom(this);
    }

    /** 一行自述（禁含任何标识原值，可直接进启动日志）。 */
    public String describe() {
        return "enabled=" + enabled + ",maxRecords=" + maxRecords
                + ",slowStepMicros=" + slowStepMicros + ",capacity=" + capacity
                + ",exportEnabled=" + exportEnabled + ",exportDir=" + exportDir;
    }
}
