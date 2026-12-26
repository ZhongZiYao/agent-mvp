package com.example.mvp.knowledge.parser;

import org.apache.tika.Tika;

import java.util.Locale;

/**
 * ★ 站 30：基于 Tika 的 MIME 探测器。
 *
 * <p>【实测，站 28】Tika 探测 {@code .md} 给的是 {@code text/x-web-markdown}
 * （不是 {@code text/markdown}）⇒ 解析器的认领清单里必须带上它。</p>
 */
public class TikaMimeDetector implements MimeDetector {

    private final Tika tika = new Tika();

    @Override
    public String detect(byte[] head, String filename) {
        try {
            return tika.detect(head, filename == null ? "" : filename);
        } catch (Exception e) {
            return "application/octet-stream";
        }
    }

    /** 归一：去参数、统一小写。 */
    public static String normalize(String mimeType) {
        if (mimeType == null) {
            return "";
        }
        String value = mimeType.trim().toLowerCase(Locale.ROOT);
        int semicolon = value.indexOf(';');
        return semicolon > 0 ? value.substring(0, semicolon).trim() : value;
    }
}
