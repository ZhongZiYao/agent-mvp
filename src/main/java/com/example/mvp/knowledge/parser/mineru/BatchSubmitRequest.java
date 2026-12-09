package com.example.mvp.knowledge.parser.mineru;

/**
 * ★ 站 30：<b>申请上传链接的请求体</b>（单文件）。
 *
 * <p>★ 参照 ragent 的 {@code core/parser/mineru/BatchSubmitRequest.java}。
 * 真实请求 JSON 由 {@link MinerUClient#requestUpload} 构造，字段名按 MinerU 官方：</p>
 * <pre>
 * {
 *   "enable_formula": true,
 *   "enable_table":   true,
 *   "language":       "ch",
 *   "files": [
 *     {
 *       "name":     "policy.pdf",
 *       "is_ocr":   false,
 *       "data_id":  "doc-uuid"
 *     }
 *   ]
 * }
 * </pre>
 *
 * @param fileName      文件名（<b>必须带正确扩展名</b>：MinerU 靠它识别格式）
 * @param dataId        调用方业务标识（回看用）
 * @param isOcr         是否强制 OCR
 * @param enableTable   是否提取表格
 * @param enableFormula 是否提取公式
 * @param language      语言代码（PaddleOCR 规范，如 ch / en）
 */
public record BatchSubmitRequest(
        String fileName,
        String dataId,
        boolean isOcr,
        boolean enableTable,
        boolean enableFormula,
        String language
) {
}
