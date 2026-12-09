package com.example.mvp.knowledge.parser;

import com.example.mvp.knowledge.parser.registry.ParseProfile;

import java.util.Map;
import java.util.Set;

/**
 * ★ 站 30：<b>结构化解析器</b>端口 —— 「字节 + MIME ⇒ 块列表」。
 *
 * <h3>★ 为什么是端口（而不是一个具体的解析器）</h3>
 * <p>ragent 的解析层是<b>按 MIME 路由</b>的：每个格式有专属解析器，
 * 路由表由 {@code ParserRegistry} 在启动期建好。
 * 本项目照抄这个形状 ⇒ 解析器之间可以互相替换，
 * 「PDF 走 MinerU」「Markdown 走 commonmark」「长尾走 Tika」各自独立。</p>
 *
 * <h3>实现方约定</h3>
 * <ul>
 *   <li>{@link #supportedMimeTypes()} 声明自己认领哪些 (档位, MIME)；
 *       同一个键被两个解析器认领 ⇒ <b>启动期就失败</b>（不等到运行时才发现路由打架）；</li>
 *   <li>{@link #parseStructured} 只做解析，<b>不做切块</b>（切块是下一层的职责）；</li>
 *   <li>解析不出来就抛异常，<b>不产出空文本糊弄过去</b>。</li>
 * </ul>
 */
public interface StructuredDocumentParser {

    /** 解析器名（排障与留痕用，如 "markdown" / "tika" / "mineru"）。 */
    String parserType();

    /**
     * 认领清单：档位 → MIME 集合。
     *
     * <p>精确键优先于通配键（{@code text/*}）。</p>
     */
    Map<ParseProfile, Set<String>> supportedMimeTypes();

    /**
     * 结构化解析。
     *
     * @param content  文件字节
     * @param mimeType 真实 MIME（可带 {@code ;charset=}）
     * @param options  可选参数（文件名、文档 id 等）
     * @return 块列表 + 解析元信息
     */
    ParsedDocument parseStructured(byte[] content, String mimeType, Map<String, Object> options);
}
