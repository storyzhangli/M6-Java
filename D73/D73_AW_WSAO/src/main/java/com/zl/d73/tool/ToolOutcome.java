package com.zl.d73.tool;

/**
 * 工具调用终态（D45 audit schema B 系封闭七值，实现轮加值=改契约须过评审，禁扩）。
 *
 * <p>语义映射（failure-semantics 冻结）：SUCCESS=命中投影；EMPTY=无匹配（200，成功空集，
 * 空结果≠失败）；DENIED=4030；TIMEOUT=deadline 耗尽（5002 族）；INVALID_ARGS=4001（校验前置）；
 * BACKEND_FAIL=5000/5002 族；DISABLED=默认禁用显式回断（T3/T4 位与 A5 观测面）。</p>
 */
public enum ToolOutcome {
    SUCCESS,
    EMPTY,
    DENIED,
    TIMEOUT,
    INVALID_ARGS,
    BACKEND_FAIL,
    DISABLED
}
