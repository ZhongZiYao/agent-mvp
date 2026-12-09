package com.example.mvp.knowledge.parser.mineru;

import com.example.mvp.knowledge.block.Block;
import com.example.mvp.knowledge.block.Provenance;
import com.example.mvp.knowledge.parser.MarkdownDocumentParser;
import com.example.mvp.knowledge.parser.ParsedDocument;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * ★ 站 30：<b>MinerU 结果解包器</b>（zip 字节 ⇒ 块列表）。
 *
 * <p>★ 参照 ragent 的
 * {@code rag/src/main/java/com/nageoffer/ai/ragent/core/parser/mineru/MinerUResultUnpacker.java}。</p>
 *
 * <h3>zip 里是什么</h3>
 * <p>一份 markdown（版面对还原后的正文）+ 若干图片（版面上的插图）。</p>
 *
 * <h3>★ 与 ragent 的差异（本项目<b>两件事都不做</b>）</h3>
 * <ul>
 *   <li><b>不上传资产桶</b>：ragent 会把 zip 里的图片逐个上传到自己的资产桶、
 *       换成公开 URL 再改写 markdown 里的图片地址。本项目<b>没有资产桶改写这一层</b>
 *       ⇒ 图片块的 url 就是 <b>zip 内路径</b>（如 {@code images/abc.jpg}）。
 *       代价要说清楚：<b>这个 URL 只在本次解析的上下文里有意义</b>，
 *       出了这份文档就取不到图；但换来的是「不引入对象存储依赖、不改写正文」。</li>
 *   <li><b>不调 VLM 图生文</b>：ragent 会顺带把图片字节送去 VLM 生成描述，
 *       让内嵌图的向量文本不止一条 URL。本项目<b>没有图生文</b>
 *       ⇒ 图片块的 {@code description} 恒为空，向量文本回落到图注或链接本身。</li>
 * </ul>
 *
 * <p>★ markdown 的解析<b>复用 {@link MarkdownDocumentParser}</b> 的 visitor
 * （不是另写一份）：MinerU 交回来的就是一份 markdown，
 * 两处各写一套必然漂移 —— 一边支持 GFM 表格、另一边不支持，
 * 同一份文档在不同链路上切出的块就不一样。</p>
 */
public class MinerUResultUnpacker {

    /**
     * 解包 zip。
     *
     * @param zipBytes   结果 zip 的字节
     * @param sourceFile 来源文件名（写进 Provenance.sourceFile）
     * @return 块列表 + 元信息
     */
    /**
     * ★ 站 30：<b>Agent 轻量 API 的结果解包</b>（它给的就是一份 Markdown 文本，没有 zip）。
     *
     * <p>★ 与 {@link #unpack(byte[], String)} <b>共用同一个 visitor</b>
     * （{@code MarkdownDocumentParser.parseMarkdownBlocks}）⇒
     * 两条 MinerU 通路切出来的块完全一致（不然同一个 PDF 走不同模式会切出不同的块）。</p>
     */
    public ParsedDocument unpackMarkdown(String markdown, String sourceFile) {
        if (markdown == null || markdown.isBlank()) {
            throw new IllegalStateException("MinerU 轻量 API 返回的 Markdown 为空");
        }
        Provenance provenance = Provenance.ofFile(sourceFile == null ? "" : sourceFile);
        List<Block> blocks = MarkdownDocumentParser.parseMarkdownBlocks(markdown, provenance);
        return ParsedDocument.of(blocks, Map.of(
                "parser", "mineru-agent",
                "blocks", blocks.size()));
    }

    public ParsedDocument unpack(byte[] zipBytes, String sourceFile) {
        if (zipBytes == null || zipBytes.length == 0) {
            throw new IllegalStateException("MinerU zip 字节为空");
        }
        ZipContents contents = readZip(zipBytes);
        if (contents.markdown() == null) {
            throw new IllegalStateException("MinerU zip 中未找到 markdown 文件");
        }

        Provenance provenance = Provenance.ofFile(sourceFile == null ? "" : sourceFile);
        List<Block> blocks = MarkdownDocumentParser.parseMarkdownBlocks(contents.markdown(), provenance);

        return ParsedDocument.of(blocks, Map.of(
                "parser", "mineru",
                "markdownEntry", contents.markdownEntry(),
                "images", contents.images().size(),
                "blocks", blocks.size()));
    }

    /** 单文件 zip 的内容快照。 */
    private record ZipContents(String markdown, String markdownEntry, List<String> images) {
    }

    /** 读 zip：取第一份 markdown，并记下图片条目（只记路径，不改写）。 */
    private ZipContents readZip(byte[] zipBytes) {
        String markdown = null;
        String markdownEntry = null;
        List<String> images = new ArrayList<>();

        try (ZipInputStream zipInput = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zipInput.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName();
                byte[] data = readAll(zipInput);
                if (name.toLowerCase(Locale.ROOT).endsWith(".md") && markdown == null) {
                    markdown = new String(data, StandardCharsets.UTF_8);
                    markdownEntry = name;
                } else if (isImage(name)) {
                    images.add(name);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("MinerU zip 解压失败：" + e.getMessage(), e);
        }
        return new ZipContents(markdown, markdownEntry == null ? "" : markdownEntry, images);
    }

    private static byte[] readAll(ZipInputStream zipInput) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = zipInput.read(buffer)) != -1) {
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static boolean isImage(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg")
                || lower.endsWith(".webp") || lower.endsWith(".gif") || lower.endsWith(".bmp");
    }
}
