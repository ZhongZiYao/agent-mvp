package com.example.mvp.knowledge.parser.registry;

/**
 * ★ 站 30：解析档位。
 *
 * <p>参照 ragent：同一个 MIME 在不同档位下可以走不同解析器
 * （如 Excel 默认走 POI 快速抽表，用户要"保真"才付版面解析的成本）。</p>
 */
public enum ParseProfile {

    /** 快速档：能结构化就结构化，不追求版面还原。 */
    FAST("fast"),
    /** 保真档：复杂版面走版面解析（成本更高）。 */
    FIDELITY("fidelity");

    private final String code;

    ParseProfile(String code) {
        this.code = code;
    }

    /** 对外标识（配置与 API 里用）。 */
    public String getCode() {
        return code;
    }

    /** 默认档位：快速。 */
    public static ParseProfile defaultProfile() {
        return FAST;
    }
}
