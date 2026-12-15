package com.example.mvp.agent.tool;

/**
 * 工具风险等级（站 51）。
 *
 * <p><b>为什么要有等级</b>：站 50 把工具面扩到 26 个，其中既有「查一眼」的只读工具，
 * 也有「登记申请」「改地址」「取消订单」这种会改变用户权益的动作。
 * 没有分级时，授权只有「全放 / 全禁」两档 —— 而真实客服系统需要的是
 * <b>按动作的风险决定授权与留痕强度</b>。</p>
 */
public enum ToolRisk {

    /** 只读查询：不改变任何状态。 */
    READ("只读"),

    /** 登记类写：只落一条申请/工单，人工可复核、可重提。 */
    WRITE_DRAFT("登记类写"),

    /** 改业务状态的写：已生效但可逆（如售中改地址）。 */
    WRITE_COMMIT("改状态的写"),

    /** 不可逆或需人工确认才能执行的动作（默认不对模型暴露）。 */
    NEEDS_HUMAN("需人工确认");

    private final String label;

    ToolRisk(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
