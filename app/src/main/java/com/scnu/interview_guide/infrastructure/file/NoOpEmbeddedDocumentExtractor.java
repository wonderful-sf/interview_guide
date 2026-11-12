package com.scnu.interview_guide.infrastructure.file;

import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.metadata.Metadata;
import org.xml.sax.ContentHandler;

import java.io.InputStream;

/**
 * 禁用嵌入图片、附件的解析，避免将资源路径混入正文
 */
public class NoOpEmbeddedDocumentExtractor implements EmbeddedDocumentExtractor {

    /**
     * 始终跳过嵌入资源
     */
    @Override
    public boolean shouldParseEmbedded(Metadata metadata) {
        return false;
    }

    /**
     * 不提取嵌入资源的内容
     */
    @Override
    public void parseEmbedded(InputStream stream, ContentHandler handler,
                              Metadata metadata, boolean outputHtml) {
        // shouldParseEmbedded 返回 false，此方法不执行解析。
    }
}
