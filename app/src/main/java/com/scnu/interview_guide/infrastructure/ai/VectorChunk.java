package com.scnu.interview_guide.infrastructure.ai;

import java.util.Map;

/** Python 切分或检索得到的片段及来源信息。 */
public record VectorChunk(String id, String text, Map<String, Object> metadata, Double score) {}
