import BatchUploadPage from '../components/batch-upload/BatchUploadPage';
import { knowledgeBaseUploadAdapter } from '../api/batchUpload';
import { KNOWLEDGE_BASE_FILE_POLICY } from '../utils/batchUpload';

export default function KnowledgeBaseUploadPage({ onBack }: { onBack: () => void }) {
  return <BatchUploadPage
    entityLabel="知识库"
    policy={KNOWLEDGE_BASE_FILE_POLICY}
    adapter={knowledgeBaseUploadAdapter}
    description="单批最多10个文件，同时上传2个。上传后保存原文件并解析正文，开启 Embedding 时自动排队向量化；可离开页面稍后查看结果。"
    customNamePlaceholder="知识库名称（可选，默认使用文件名）"
    backLabel="返回知识库"
    onBack={onBack}
  />;
}
